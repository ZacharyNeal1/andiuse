package agent.decision

import agent.action.ActionExecutor
import agent.brain.LlmClient
import agent.model.ActionStep
import agent.model.ActionType
import agent.model.AgentDecision
import agent.model.AgentGear
import agent.model.NavType
import agent.model.PerceptionSnapshot
import agent.model.ScrollDirection
import agent.model.SemanticNode
import agent.model.StateCheckpoint
import agent.model.TaskStatus
import agent.perception.ScreenParser
import agent.perception.VisionCapturer
import agent.stabilizer.UiStabilizer
import agent.supervisor.SelfHealingSupervisor
import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.os.SystemClock
import com.nealware.andiuse.AndiuseAccessibilityService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

enum class Tier1Action(val id: String, val label: String) {
    TAP_ELEMENT("TAP_ELEMENT", "Tap an indexed accessibility element"),
    TAP_DIFFERENT_ELEMENT("TAP_DIFFERENT_ELEMENT", "Retry by tapping a different accessibility element"),
    TOUCH("TOUCH", "Raw coordinate/gesture touch on screen"),
    SCROLL("SCROLL", "Scroll screen or scrollable container"),
    BACK("BACK", "System Back navigation"),
    HOME("HOME", "System Home navigation"),
    REQUEST_SCREENSHOT("REQUEST_SCREENSHOT", "Capture screenshot to inspect visually"),
    DEFER_TO_BIGGER_MODEL("DEFER_TO_BIGGER_MODEL", "Hand off to System 2 LLM/VLM (text entry, planning, or ambiguity)"),
    DONE("DONE", "Current sub-goal is achieved");

    companion object {
        val universalOptions: List<DecisionOption> = entries.map { DecisionOption(it.id, it.label) }
        fun fromId(id: String): Tier1Action = entries.firstOrNull { it.id == id } ?: DEFER_TO_BIGGER_MODEL
    }
}

sealed class System2BridgeResult {
    data class Continue(
        val updatedSubGoal: String? = null,
        val actionSummary: String = "System 2 step completed"
    ) : System2BridgeResult()

    data class Finished(val message: String, val success: Boolean) : System2BridgeResult()
}

fun interface System2Bridge {
    suspend fun invokeSystem2(
        goal: String,
        compactHistory: List<String>,
        prunedTree: PrunedUiTree,
        snapshot: PerceptionSnapshot,
        screenshotWebP: ByteArray?
    ): System2BridgeResult
}

/**
 * 2-Tier Offline Decision Model Action Loop.
 *
 * - No screenshots by default (purely pruned `AccessibilityNodeInfo` `[1..N]`).
 * - Tier 1 evaluates universal base choices every step.
 * - Tier 2 runs only when Tier 1 selects a parameterized action (`TAP_*`, `SCROLL`, `TOUCH`).
 * - Confidence gate (`< confidenceThreshold`) triggers lazy screenshot or System 2 deferral.
 * - Pre-commit `noul` safety check gates destructive/external actions via [confirmationGate].
 * - Event-driven settle via [UiStabilizer.waitForIdle] + pre/post `structuralHash` comparison.
 * - Mid-step interruptibility via [bargeIn] / coroutine cancellation.
 */
class TwoTierActionController(
    private val decisionEngine: DecisionEngine,
    private val confidenceThreshold: Float = 0.75f,
    private val safetyRiskThreshold: Float = 0.60f,
    private val maxSteps: Int = 25,
    private val snapshotProvider: () -> PerceptionSnapshot,
    private val screenshotProvider: suspend (PerceptionSnapshot) -> ByteArray?,
    private val tapExecutor: suspend (nodeId: Int?, xNorm: Float?, yNorm: Float?, snapshot: PerceptionSnapshot) -> Boolean,
    private val scrollExecutor: suspend (direction: ScrollDirection, targetNodeId: Int?, snapshot: PerceptionSnapshot) -> Boolean,
    private val navExecutor: (NavType) -> Boolean,
    private val settleWaiter: suspend () -> Boolean,
    private val system2Bridge: System2Bridge,
    private val confirmationGate: ActionConfirmationGate
) {
    private val bargeInRequested = AtomicBoolean(false)

    fun bargeIn() {
        bargeInRequested.set(true)
        decisionEngine.cancel()
    }

    suspend fun run(
        userGoal: String,
        onLog: (category: String, message: String, elapsedMs: Long) -> Unit,
        onStatusUpdate: (status: String) -> Unit,
        onTelemetry: (StepTelemetry) -> Unit = {},
        onFinished: (result: String, success: Boolean) -> Unit
    ) {
        bargeInRequested.set(false)
        val tStart = SystemClock.elapsedRealtime()
        fun elapsed() = SystemClock.elapsedRealtime() - tStart

        var currentSubGoal = userGoal
        val compactHistory = mutableListOf<String>()
        var lastAttemptedNodeId: Int? = null
        var pendingScreenshot: ByteArray? = null
        var step = 0

        onLog("decision", "Starting 2-Tier Decision Loop (${decisionEngine.modelSpec.displayName}, thresh=$confidenceThreshold)", elapsed())
        onStatusUpdate("Observing screen")

        try {
            while (step < maxSteps) {
                checkCancelled()
                step++

                settleWaiter()
                checkCancelled()

                val snapshot = snapshotProvider()
                val pruned = AccessibilityTreePruner.prune(snapshot, lastAttemptedNodeId)
                val stateText = buildTier1State(currentSubGoal, compactHistory, pruned, lastAttemptedNodeId)

                val tStep0 = SystemClock.elapsedRealtime()
                var screenshotUsedThisStep = pendingScreenshot != null

                // Tier 1: Universal Action Decision
                var tier1Result = decisionEngine.choose(
                    state = stateText,
                    question = "Choose the next action for the current sub-goal.",
                    options = Tier1Action.universalOptions,
                    image = pendingScreenshot
                )
                checkCancelled()

                var tier1Action = Tier1Action.fromId(tier1Result.optionId)

                // Calibrated Confidence Gate on Tier 1
                if (tier1Result.confidence < confidenceThreshold &&
                    tier1Action != Tier1Action.DEFER_TO_BIGGER_MODEL &&
                    tier1Action != Tier1Action.REQUEST_SCREENSHOT
                ) {
                    if (pendingScreenshot == null) {
                        onLog("decision", "Tier 1 low confidence (${"%.2f".format(tier1Result.confidence)} < $confidenceThreshold); capturing lazy screenshot", elapsed())
                        pendingScreenshot = screenshotProvider(snapshot)
                        screenshotUsedThisStep = pendingScreenshot != null
                        if (pendingScreenshot != null) {
                            tier1Result = decisionEngine.choose(
                                state = stateText,
                                question = "Re-evaluate with screenshot: choose the next action.",
                                options = Tier1Action.universalOptions,
                                image = pendingScreenshot
                            )
                            checkCancelled()
                            tier1Action = Tier1Action.fromId(tier1Result.optionId)
                        }
                    }
                    if (tier1Result.confidence < confidenceThreshold) {
                        onLog("decision", "Still below confidence threshold (${"%.2f".format(tier1Result.confidence)}); escalating to System 2", elapsed())
                        tier1Action = Tier1Action.DEFER_TO_BIGGER_MODEL
                    }
                }

                // Handle REQUEST_SCREENSHOT directly before Tier 2
                if (tier1Action == Tier1Action.REQUEST_SCREENSHOT) {
                    onLog("vision", "Decision model requested lazy screenshot", elapsed())
                    pendingScreenshot = screenshotProvider(snapshot)
                    val latency = SystemClock.elapsedRealtime() - tStep0
                    val tele = StepTelemetry(
                        step = step,
                        modelUsed = decisionEngine.modelSpec.id,
                        tier1Choice = tier1Action.id,
                        tier1Confidence = tier1Result.confidence,
                        latencyMs = latency,
                        screenshotTaken = pendingScreenshot != null,
                        preHash = snapshot.structuralHash,
                        postHash = snapshot.structuralHash
                    )
                    onTelemetry(tele)
                    onLog("telemetry", tele.toCompactLogLine(), elapsed())
                    compactHistory.add("Step $step: REQUEST_SCREENSHOT (captured=${pendingScreenshot != null})")
                    trimHistory(compactHistory)
                    continue
                }

                // Handle DONE
                if (tier1Action == Tier1Action.DONE) {
                    val latency = SystemClock.elapsedRealtime() - tStep0
                    val tele = StepTelemetry(
                        step = step,
                        modelUsed = decisionEngine.modelSpec.id,
                        tier1Choice = tier1Action.id,
                        tier1Confidence = tier1Result.confidence,
                        latencyMs = latency,
                        screenshotTaken = screenshotUsedThisStep,
                        preHash = snapshot.structuralHash,
                        postHash = snapshot.structuralHash
                    )
                    onTelemetry(tele)
                    onLog("telemetry", tele.toCompactLogLine(), elapsed())
                    onFinished("Goal completed.", true)
                    return
                }

                // Tier 2 + Execution
                var tier2Choice: String? = null
                var tier2Conf: Float? = null
                var safetyProb: Float? = null
                var deferred = false
                val preHash = snapshot.structuralHash

                when (tier1Action) {
                    Tier1Action.TAP_ELEMENT, Tier1Action.TAP_DIFFERENT_ELEMENT -> {
                        val excludeId = if (tier1Action == Tier1Action.TAP_DIFFERENT_ELEMENT) lastAttemptedNodeId else null
                        val candidates = pruned.indexedNodes.filter { it.id != excludeId && !it.isDeadNode }
                        if (candidates.isEmpty()) {
                            deferred = true
                        } else {
                            val opts = candidates.map { node ->
                                val idx = pruned.nodeIdToCompactIndex[node.id] ?: node.id
                                val lbl = node.effectiveLabel.ifBlank { node.resId ?: "element" }.take(36)
                                DecisionOption("NODE_${node.id}", "[$idx] $lbl")
                            } + DecisionOption("NONE_DEFER", "None of these / Defer to System 2")

                            val t2 = decisionEngine.choose(
                                state = stateText,
                                question = "Which element should be tapped?",
                                options = opts,
                                image = pendingScreenshot
                            )
                            checkCancelled()
                            tier2Choice = t2.optionId
                            tier2Conf = t2.confidence

                            if (t2.optionId == "NONE_DEFER" || t2.confidence < confidenceThreshold) {
                                deferred = true
                            } else {
                                val targetNodeId = t2.optionId.removePrefix("NODE_").toIntOrNull()
                                val targetNode = targetNodeId?.let { snapshot.nodeMap[it] }
                                if (targetNode == null) {
                                    deferred = true
                                } else {
                                    // Pre-commit safety gate for destructive/external actions
                                    val gateResult = runSafetyGateIfNeeded(
                                        stateText = stateText,
                                        node = targetNode,
                                        subGoal = currentSubGoal,
                                        image = pendingScreenshot,
                                        onSafetyProb = { safetyProb = it }
                                    )
                                    when (gateResult) {
                                        ConfirmationOutcome.CONFIRM -> {
                                            onStatusUpdate("Tapping ${targetNode.effectiveLabel.ifBlank { "element" }}")
                                            tapExecutor(targetNode.id, null, null, snapshot)
                                            lastAttemptedNodeId = targetNode.id
                                            compactHistory.add("Step $step: TAP [${pruned.nodeIdToCompactIndex[targetNode.id] ?: targetNode.id}] \"${targetNode.effectiveLabel.take(24)}\"")
                                        }
                                        ConfirmationOutcome.EDIT -> {
                                            deferred = true
                                        }
                                        ConfirmationOutcome.CANCEL -> {
                                            onFinished("Action cancelled by user safety gate.", false)
                                            return
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Tier1Action.SCROLL -> {
                        val dirOptions = listOf(
                            DecisionOption(ScrollDirection.DOWN.name, "SCROLL_DOWN"),
                            DecisionOption(ScrollDirection.UP.name, "SCROLL_UP"),
                            DecisionOption(ScrollDirection.LEFT.name, "SCROLL_LEFT"),
                            DecisionOption(ScrollDirection.RIGHT.name, "SCROLL_RIGHT")
                        )
                        val t2Dir = decisionEngine.choose(
                            state = stateText,
                            question = "Choose scroll direction.",
                            options = dirOptions,
                            image = pendingScreenshot
                        )
                        checkCancelled()
                        val dir = runCatching { ScrollDirection.valueOf(t2Dir.optionId) }.getOrDefault(ScrollDirection.DOWN)
                        var targetScrollId: Int? = pruned.scrollableNodes.firstOrNull()?.id
                        if (pruned.scrollableNodes.size > 1) {
                            val containerOpts = pruned.scrollableNodes.map { node ->
                                val idx = pruned.nodeIdToCompactIndex[node.id] ?: node.id
                                DecisionOption("SCROLL_${node.id}", "Container [$idx] ${node.effectiveLabel.take(28)}")
                            }
                            val t2Container = decisionEngine.choose(
                                state = stateText,
                                question = "Choose scrollable container.",
                                options = containerOpts,
                                image = pendingScreenshot
                            )
                            checkCancelled()
                            targetScrollId = t2Container.optionId.removePrefix("SCROLL_").toIntOrNull() ?: targetScrollId
                        }
                        tier2Choice = "${dir.name}${targetScrollId?.let { "@$it" } ?: ""}"
                        tier2Conf = t2Dir.confidence

                        if (t2Dir.confidence < confidenceThreshold) {
                            deferred = true
                        } else {
                            onStatusUpdate("Scrolling ${dir.name.lowercase()}")
                            scrollExecutor(dir, targetScrollId, snapshot)
                            compactHistory.add("Step $step: SCROLL ${dir.name}")
                        }
                    }

                    Tier1Action.TOUCH -> {
                        val boundedNodes = pruned.indexedNodes.filter {
                            it.bounds.width() > 0 && it.bounds.height() > 0 && !it.isDeadNode
                        }
                        if (boundedNodes.isNotEmpty()) {
                            val opts = boundedNodes.map { node ->
                                val idx = pruned.nodeIdToCompactIndex[node.id] ?: node.id
                                DecisionOption("NODE_${node.id}", "[$idx] ${node.effectiveLabel.ifBlank { "region" }.take(32)}")
                            } + DecisionOption("USE_GRID", "Visual grid touch")
                            val t2 = decisionEngine.choose(stateText, "Select touch target.", opts, pendingScreenshot)
                            checkCancelled()
                            tier2Choice = t2.optionId
                            tier2Conf = t2.confidence
                            if (t2.optionId != "USE_GRID" && t2.confidence >= confidenceThreshold) {
                                val nid = t2.optionId.removePrefix("NODE_").toIntOrNull()
                                val node = nid?.let { snapshot.nodeMap[it] }
                                if (node != null) {
                                    tapExecutor(node.id, null, null, snapshot)
                                    lastAttemptedNodeId = node.id
                                    compactHistory.add("Step $step: TOUCH node [$nid]")
                                } else {
                                    deferred = true
                                }
                            } else {
                                val gridResult = runGridTouch(stateText, snapshot, pendingScreenshot, step, compactHistory)
                                if (gridResult == null) {
                                    deferred = true
                                } else {
                                    tier2Choice = gridResult.first
                                    tier2Conf = gridResult.second
                                    screenshotUsedThisStep = true
                                }
                            }
                        } else {
                            val gridResult = runGridTouch(stateText, snapshot, pendingScreenshot, step, compactHistory)
                            if (gridResult == null) {
                                deferred = true
                            } else {
                                tier2Choice = gridResult.first
                                tier2Conf = gridResult.second
                                screenshotUsedThisStep = true
                            }
                        }
                    }

                    Tier1Action.BACK -> {
                        onStatusUpdate("Navigating back")
                        navExecutor(NavType.BACK)
                        compactHistory.add("Step $step: BACK")
                    }

                    Tier1Action.HOME -> {
                        onStatusUpdate("Navigating home")
                        navExecutor(NavType.HOME)
                        compactHistory.add("Step $step: HOME")
                    }

                    Tier1Action.DEFER_TO_BIGGER_MODEL -> {
                        deferred = true
                    }

                    Tier1Action.REQUEST_SCREENSHOT, Tier1Action.DONE -> {
                        // Handled above
                    }
                }

                if (deferred) {
                    onLog("system2", "Deferring step $step to System 2 LLM/VLM", elapsed())
                    onStatusUpdate("Escalating to System 2...")
                    val s2Result = system2Bridge.invokeSystem2(
                        goal = currentSubGoal,
                        compactHistory = compactHistory.toList(),
                        prunedTree = pruned,
                        snapshot = snapshot,
                        screenshotWebP = pendingScreenshot
                    )
                    checkCancelled()
                    when (s2Result) {
                        is System2BridgeResult.Finished -> {
                            val latency = SystemClock.elapsedRealtime() - tStep0
                            val tele = StepTelemetry(
                                step = step,
                                modelUsed = decisionEngine.modelSpec.id,
                                tier1Choice = tier1Action.id,
                                tier1Confidence = tier1Result.confidence,
                                tier2Choice = tier2Choice,
                                tier2Confidence = tier2Conf,
                                latencyMs = latency,
                                screenshotTaken = screenshotUsedThisStep,
                                safetyCheckProb = safetyProb,
                                deferredToSystem2 = true,
                                preHash = preHash,
                                postHash = preHash
                            )
                            onTelemetry(tele)
                            onLog("telemetry", tele.toCompactLogLine(), elapsed())
                            onFinished(s2Result.message, s2Result.success)
                            return
                        }
                        is System2BridgeResult.Continue -> {
                            if (!s2Result.updatedSubGoal.isNullOrBlank()) {
                                currentSubGoal = s2Result.updatedSubGoal
                            }
                            compactHistory.add("Step $step (System2): ${s2Result.actionSummary}")
                        }
                    }
                }

                // Event-driven settle + post-action hash check
                val settled = settleWaiter()
                checkCancelled()
                val postSnapshot = snapshotProvider()
                val postHash = postSnapshot.structuralHash

                // Clear one-shot screenshot after action unless hash did not change
                pendingScreenshot = null

                val latency = SystemClock.elapsedRealtime() - tStep0
                val tele = StepTelemetry(
                    step = step,
                    modelUsed = decisionEngine.modelSpec.id,
                    tier1Choice = tier1Action.id,
                    tier1Confidence = tier1Result.confidence,
                    tier2Choice = tier2Choice,
                    tier2Confidence = tier2Conf,
                    latencyMs = latency,
                    screenshotTaken = screenshotUsedThisStep,
                    safetyCheckProb = safetyProb,
                    deferredToSystem2 = deferred,
                    preHash = preHash,
                    postHash = postHash,
                    settled = settled
                )
                onTelemetry(tele)
                onLog("telemetry", tele.toCompactLogLine(), elapsed())
                trimHistory(compactHistory)
            }

            onFinished("Reached max steps ($maxSteps) without completion.", false)
        } catch (e: CancellationException) {
            decisionEngine.cancel()
            throw e
        }
    }

    private suspend fun runGridTouch(
        stateText: String,
        snapshot: PerceptionSnapshot,
        existingScreenshot: ByteArray?,
        step: Int,
        compactHistory: MutableList<String>
    ): Pair<String, Float>? {
        val rawShot = existingScreenshot ?: screenshotProvider(snapshot) ?: return null
        val gridShot = TouchGridOverlay.renderGridOnWebP(rawShot)
        val cells = TouchGridOverlay.buildCells()
        val cellOpts = cells.map { DecisionOption(it.id, it.label) } +
            DecisionOption("NONE_DEFER", "Defer to System 2 VLM")
        val t2 = decisionEngine.choose(
            state = stateText,
            question = "Select the numbered grid cell covering the target.",
            options = cellOpts,
            image = gridShot
        )
        checkCancelled()
        if (t2.optionId == "NONE_DEFER" || t2.confidence < confidenceThreshold) {
            return null
        }
        val cell = cells.firstOrNull { it.id == t2.optionId } ?: return null
        tapExecutor(null, cell.xNorm, cell.yNorm, snapshot)
        compactHistory.add("Step $step: TOUCH ${cell.id} (${"%.2f".format(cell.xNorm)},${"%.2f".format(cell.yNorm)})")
        return cell.id to t2.confidence
    }

    private suspend fun runSafetyGateIfNeeded(
        stateText: String,
        node: SemanticNode,
        subGoal: String,
        image: ByteArray?,
        onSafetyProb: (Float) -> Unit
    ): ConfirmationOutcome {
        if (!SafetyActionDetector.isPotentiallyDestructiveOrExternal(node, subGoal)) {
            return ConfirmationOutcome.CONFIRM
        }
        val label = node.effectiveLabel.ifBlank { node.resId ?: "this control" }
        val riskProb = decisionEngine.check(
            state = stateText,
            question = "Is tapping \"$label\" an irreversible, destructive, or external action (e.g. Send, Share, Delete, Pay, Call, Permission)?",
            image = image
        )
        checkCancelled()
        onSafetyProb(riskProb)
        if (riskProb < safetyRiskThreshold) {
            return ConfirmationOutcome.CONFIRM
        }
        return confirmationGate.requestConfirmation(
            SafetyCheckRequest(
                actionDescription = "Tap \"$label\"",
                targetLabel = label,
                riskProbability = riskProb
            )
        )
    }

    private suspend fun checkCancelled() {
        coroutineContext.ensureActive()
        if (bargeInRequested.get()) {
            throw CancellationException("Interrupted by barge-in")
        }
    }

    private fun buildTier1State(
        subGoal: String,
        history: List<String>,
        pruned: PrunedUiTree,
        lastAttemptedNodeId: Int?
    ): String {
        val sb = StringBuilder()
        sb.append("SUB_GOAL: ").append(subGoal).append("\n")
        if (lastAttemptedNodeId != null) {
            val idx = pruned.nodeIdToCompactIndex[lastAttemptedNodeId]
            sb.append("LAST_ATTEMPTED: ").append(idx?.let { "[$it]" } ?: "node#$lastAttemptedNodeId").append("\n")
        }
        if (history.isNotEmpty()) {
            sb.append("HISTORY:\n")
            history.takeLast(4).forEach { sb.append("- ").append(it).append("\n") }
        }
        sb.append("UI_TREE:\n").append(pruned.compactText)
        return sb.toString()
    }

    private fun trimHistory(history: MutableList<String>) {
        while (history.size > 6) {
            history.removeAt(0)
        }
    }

    companion object {
        fun createForService(
            service: AndiuseAccessibilityService,
            decisionEngine: DecisionEngine,
            llmClient: LlmClient,
            confidenceThreshold: Float,
            confirmationGate: ActionConfirmationGate
        ): TwoTierActionController {
            val supervisor = SelfHealingSupervisor()
            return TwoTierActionController(
                decisionEngine = decisionEngine,
                confidenceThreshold = confidenceThreshold,
                snapshotProvider = { ScreenParser.parse(service, supervisor) },
                screenshotProvider = { snap ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        val unlabeled = snap.nodes.filter { !it.isDeadNode && it.isInteractive && it.effectiveLabel.isBlank() }
                        VisionCapturer.captureAnnotatedWebP(service, unlabeled)
                    } else null
                },
                tapExecutor = { nodeId, xNorm, yNorm, snap ->
                    ActionExecutor.executeTap(service, nodeId, xNorm, yNorm, snap, supervisor)
                },
                scrollExecutor = { dir, targetId, snap ->
                    val dm = service.resources.displayMetrics
                    val bounds = targetId?.let { snap.nodeMap[it]?.bounds }
                        ?: android.graphics.Rect(0, 0, dm.widthPixels, dm.heightPixels)
                    ActionExecutor.executeDragAndBrakeScroll(service, bounds, dir)
                },
                navExecutor = { navType ->
                    ActionExecutor.executeGlobalNav(service, navType)
                },
                settleWaiter = {
                    UiStabilizer.waitForIdle(timeoutMs = 1200L, quietPeriodMs = 200L)
                },
                system2Bridge = createLlmSystem2Bridge(service, llmClient, supervisor),
                confirmationGate = confirmationGate
            )
        }

        private fun createLlmSystem2Bridge(
            service: AndiuseAccessibilityService,
            llmClient: LlmClient,
            supervisor: SelfHealingSupervisor
        ): System2Bridge = System2Bridge { goal, compactHistory, prunedTree, snapshot, screenshotWebP ->
            val decision = llmClient.decide(
                systemInstruction = agent.brain.AgentOrchestrator.SYSTEM_PROMPT,
                userPrompt = "USER REQUEST: \"$goal\"\n\nPruned UI:\n${prunedTree.compactText}",
                annotatedScreenshotWebP = screenshotWebP,
                perceptionTree = snapshot.promptRepresentation,
                gear = AgentGear.DEEP_REASONING,
                actionHistory = compactHistory
            )
            if (decision.taskStatus == TaskStatus.COMPLETE) {
                return@System2Bridge System2BridgeResult.Finished(
                    decision.statusReason.ifBlank { "Completed by System 2." },
                    true
                )
            }
            if (decision.taskStatus == TaskStatus.FAILED) {
                return@System2Bridge System2BridgeResult.Finished(
                    decision.statusReason.ifBlank { "Failed in System 2." },
                    false
                )
            }
            val executedLabels = mutableListOf<String>()
            for (action in decision.actionChain) {
                when (action.actionType) {
                    ActionType.LAUNCH_APP -> {
                        val q = action.appQuery ?: continue
                        ActionExecutor.launchApp(service, q)
                        executedLabels.add("LAUNCH($q)")
                    }
                    ActionType.TYPE_TEXT -> {
                        val txt = action.text ?: continue
                        val target = action.targetId?.let { snapshot.nodeMap[it] }
                        ActionExecutor.executeInputText(service, target, txt, action.submitEnter, supervisor)
                        executedLabels.add("TYPE(${txt.take(16)})")
                    }
                    ActionType.TAP, ActionType.TAP_XY -> {
                        ActionExecutor.executeTap(service, action.targetId, action.xNorm, action.yNorm, snapshot, supervisor)
                        executedLabels.add("TAP(${action.targetId ?: "xy"})")
                    }
                    ActionType.SCROLL -> {
                        val dm = service.resources.displayMetrics
                        val bounds = action.targetId?.let { snapshot.nodeMap[it]?.bounds }
                            ?: android.graphics.Rect(0, 0, dm.widthPixels, dm.heightPixels)
                        ActionExecutor.executeDragAndBrakeScroll(service, bounds, action.scrollDirection ?: ScrollDirection.DOWN)
                        executedLabels.add("SCROLL(${action.scrollDirection})")
                    }
                    ActionType.GLOBAL_NAV -> {
                        ActionExecutor.executeGlobalNav(service, action.navType ?: NavType.BACK)
                        executedLabels.add("NAV(${action.navType})")
                    }
                    ActionType.PRESS_IME_ACTION -> {
                        ActionExecutor.executeInputText(service, null, "", submitEnter = true, supervisor = supervisor)
                        executedLabels.add("IME_ENTER")
                    }
                    else -> {}
                }
                UiStabilizer.waitForIdle(timeoutMs = 1000L, quietPeriodMs = 200L)
            }
            val nextGoal = decision.checkpoints.firstOrNull { it.status == "IN_PROGRESS" }?.goal
                ?: decision.checkpoints.firstOrNull { it.status == "PENDING" }?.goal
            System2BridgeResult.Continue(
                updatedSubGoal = nextGoal,
                actionSummary = executedLabels.joinToString(", ").ifBlank { decision.statusReason.ifBlank { "System 2 replanned" } }
            )
        }
    }
}
