package agent.brain

import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import agent.action.ActionExecutor
import agent.model.*
import agent.perception.ScreenParser
import agent.perception.VisionCapturer
import agent.stabilizer.UiStabilizer
import agent.supervisor.SelfHealingSupervisor
import com.nealware.andiuse.AndiuseAccessibilityService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

interface LlmClient {
    suspend fun decide(
        systemInstruction: String,
        userPrompt: String,
        annotatedScreenshotWebP: ByteArray?,
        taskId: String = "",
        step: Int = 1,
        checkpoints: List<StateCheckpoint> = emptyList(),
        scratchpad: String = "",
        perceptionTree: String = "",
        gear: AgentGear = AgentGear.FAST,
        actionHistory: List<String> = emptyList()
    ): AgentDecision

    suspend fun decideStreaming(
        systemInstruction: String,
        userPrompt: String,
        annotatedScreenshotWebP: ByteArray?,
        taskId: String = "",
        step: Int = 1,
        checkpoints: List<StateCheckpoint> = emptyList(),
        scratchpad: String = "",
        perceptionTree: String = "",
        gear: AgentGear = AgentGear.FAST,
        actionHistory: List<String> = emptyList(),
        onModelOutput: (String) -> Unit
    ): AgentDecision = decide(
        systemInstruction = systemInstruction,
        userPrompt = userPrompt,
        annotatedScreenshotWebP = annotatedScreenshotWebP,
        taskId = taskId,
        step = step,
        checkpoints = checkpoints,
        scratchpad = scratchpad,
        perceptionTree = perceptionTree,
        gear = gear,
        actionHistory = actionHistory
    )
}

fun createDefaultLlmClient(
    context: Context,
    intentEnricher: IntentEnricher = IntentEnricherModule.current
): LlmClient {
    return LocalAgentLlmClient(context, intentEnricher = intentEnricher)
}

class AgentOrchestrator(
    private val context: Context,
    private val service: AndiuseAccessibilityService,
    llmClient: LlmClient? = null,
    val maxSteps: Int = 25,
    val intentEnricher: IntentEnricher = IntentEnricherModule.current
) {
    val llmClient: LlmClient = llmClient ?: createDefaultLlmClient(context, intentEnricher)

    constructor(
        context: Context,
        service: AndiuseAccessibilityService,
        intentEnricher: IntentEnricher,
        maxSteps: Int = 25
    ) : this(
        context = context,
        service = service,
        llmClient = null,
        maxSteps = maxSteps,
        intentEnricher = intentEnricher
    )

    companion object {
        const val SYSTEM_PROMPT = """You are Andiuse, an autonomous Android OS execution agent running via AccessibilityService.

CORE OPERATING LAWS:
1. PLAN IN STATES, ACT ON CURRENT PERCEPTION:
   - On Turn 1, decompose the user's request into 2-4 high-level `checkpoints` (states of the world, NOT guesses about unseen buttons) AND emit your immediate first `action_chain` (e.g. LAUNCH_APP) simultaneously. Never wait for a second turn just to start navigating.
   - Update `checkpoints` and `scratchpad` on every turn. Use `scratchpad` to remember items seen across scrolls or summarize extracted information.
2. NEVER HALLUCINATE UNSEEN SCREENS:
   - You may ONLY set `task_status` to "COMPLETE" or "IMPOSSIBLE" based on evidence visible in the CURRENT screen tree/screenshot.
   - Never assume an action succeeded until you see the resulting screen on the next turn.
3. MICRO-CHAINING RULES:
   - `action_chain` may contain at most 2 actions, and ONLY for focusing an input field (`TAP`) followed immediately by typing (`TYPE_TEXT` with `pre_condition: "FOCUSED_EDITABLE"`).
   - Never chain across dynamic search result lists or unrendered screens.
4. SELF-HEALING & DEAD NODES:
   - Any node marked `[DEAD_NODE_DO_NOT_TAP]` failed to change the screen on a previous attempt. Do NOT tap it again; try scrolling, tapping a sibling/parent, or using `GLOBAL_NAV(BACK)`.
   - If you opened the wrong screen or contact (Checkpoint mismatch), emit `GLOBAL_NAV(BACK)` and record the wrong target ID in `scratchpad`."""

        fun getLaunchableAppNames(context: Context): List<String> {
            return try {
                val pm = context.packageManager
                val ourPkg = context.packageName
                val intent = Intent(Intent.ACTION_MAIN, null).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                }
                pm.queryIntentActivities(intent, 0)
                    .filter { it.activityInfo?.packageName != ourPkg }
                    .mapNotNull { it.loadLabel(pm)?.toString() }
                    .filter { it.isNotBlank() }
                    .distinct()
                    .sorted()
            } catch (_: Exception) {
                emptyList()
            }
        }
    }

    suspend fun run(
        taskId: String,
        userPrompt: String,
        onLog: (category: String, message: String, elapsedMs: Long) -> Unit,
        onStatusUpdate: (status: String) -> Unit,
        onFinished: (result: String, success: Boolean) -> Unit,
        onModelOutput: (rawOutput: String) -> Unit = {}
    ) {
        val startTime = SystemClock.elapsedRealtime()
        fun elapsed() = SystemClock.elapsedRealtime() - startTime

        val supervisor = SelfHealingSupervisor()
        val enrichedPrompt = intentEnricher.enrich(userPrompt, context)
        val fileLogger = agent.logging.TaskFileLogger(context, taskId, enrichedPrompt)
        val reflexEngine = agent.reflex.DeterministicReflexEngine()
        var checkpoints = mutableListOf<StateCheckpoint>()
        var scratchpad = ""
        var stepCount = 0
        var lastActionSilentSwallow = false
        var lastDecisionRequestedScreenshot = false
        var lastExecutedAction: ActionStep? = null
        var reflexHitCount = 0
        var totalActionsExecuted = 0
        var hasInteracted = false
        var deletionsCompleted = 0
        var hasSentText = false
        val actionHistory = mutableListOf<String>()

        onLog("agent", "Starting agent orchestrator loop for task: $taskId", elapsed())
        if (enrichedPrompt != userPrompt) {
            onLog("enricher", "Grounding enriched user intent:\n$enrichedPrompt", elapsed())
        }
        onStatusUpdate("Analyzing screen")

        // Allow any background activity launch or window transition to settle before first capture
        kotlinx.coroutines.delay(400L)

        try {
            while (coroutineContext.isActive && stepCount < maxSteps) {
                coroutineContext.ensureActive()
                stepCount++

                onLog("step", "--- Step $stepCount of $maxSteps ---", elapsed())

                // 1. Frame settling
                val tSettle0 = SystemClock.elapsedRealtime()
                UiStabilizer.waitForIdle(timeoutMs = 1200L, quietPeriodMs = 200L)
                val settleMs = SystemClock.elapsedRealtime() - tSettle0

                // 2. Perception: Parse live screen
                val tPercept0 = SystemClock.elapsedRealtime()
                var snapshot = ScreenParser.parse(service, supervisor)

                // 3. Vision-On-Demand Trigger (Strict Screenshot Gating)
                val allowScreenshot = (snapshot.readabilityScore < 0.75f) ||
                        lastActionSilentSwallow ||
                        (snapshot.interactiveNodes.size < 4 && !snapshot.isModalDialog)

                val shouldCaptureScreenshot = allowScreenshot && (lastDecisionRequestedScreenshot || allowScreenshot)

                if (shouldCaptureScreenshot && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    onLog("vision", "Triggering VisionCapturer (readability=${"%.2f".format(snapshot.readabilityScore)}, silentSwallow=$lastActionSilentSwallow, req=$lastDecisionRequestedScreenshot)", elapsed())
                    val unlabeledNodes = snapshot.nodes.filter {
                        !it.isDeadNode && it.isInteractive && it.effectiveLabel.isBlank()
                    }
                    val webp = VisionCapturer.captureAnnotatedWebP(service, unlabeledNodes)
                    if (webp != null) {
                        snapshot = snapshot.copy(annotatedScreenshotWebP = webp)
                        onLog("vision", "Annotated screenshot captured: ${webp.size} bytes", elapsed())
                    }
                }
                val perceptionMs = SystemClock.elapsedRealtime() - tPercept0
                onLog("perception", "Parsed screen in ${perceptionMs}ms (readability=${"%.2f".format(snapshot.readabilityScore)}, interactiveNodes=${snapshot.totalInteractiveNodes})", elapsed())

                // 4. Deterministic Reflex Engine Evaluation (Zero-Latency Local Reflexes)
                val activeCheckpoint = checkpoints.firstOrNull { it.status == "IN_PROGRESS" }
                    ?: checkpoints.firstOrNull { it.status == "PENDING" }
                val reflexResult = reflexEngine.evaluate(
                    snapshot = snapshot,
                    currentCheckpoint = activeCheckpoint,
                    lastAction = lastExecutedAction
                )

                if (reflexResult is agent.reflex.ReflexResult.ExecuteImmediately) {
                    reflexHitCount++
                    onLog("reflex", "Reflex triggered (#$reflexHitCount): ${reflexResult.reason}", elapsed())
                    onStatusUpdate("Reflex: ${reflexResult.reason}")

                    val reflexAction = reflexResult.action
                    val tAction0 = SystemClock.elapsedRealtime()
                    val preHash = snapshot.structuralHash

                    executePrimitive(reflexAction, snapshot, supervisor)
                    UiStabilizer.waitForIdle(timeoutMs = 600L, quietPeriodMs = 200L)

                    val postActionSnapshot = ScreenParser.parse(service, supervisor)
                    val postHash = postActionSnapshot.structuralHash
                    val silentSwallow = (reflexAction.actionType == ActionType.TAP && preHash == postHash)

                    val actionMs = SystemClock.elapsedRealtime() - tAction0
                    lastActionSilentSwallow = silentSwallow
                    lastExecutedAction = reflexAction
                    totalActionsExecuted++
                    if (reflexAction.actionType != ActionType.LAUNCH_APP && reflexAction.actionType != ActionType.WAIT) {
                        hasInteracted = true
                    }

                    val stepSummary = formatActionChainSummary(listOf(reflexAction), snapshot, silentSwallow)
                    actionHistory.add("Step $stepCount (REFLEX): $stepSummary")
                    if (actionHistory.size > 5) {
                        actionHistory.removeAt(0)
                    }

                    fileLogger.recordTurn(
                        step = stepCount,
                        settleMs = settleMs,
                        perceptionMs = perceptionMs,
                        llmMs = 0L,
                        actionMs = actionMs,
                        checkpoints = checkpoints,
                        scratchpad = "Reflex executed: ${reflexResult.reason}",
                        perceptionTree = snapshot.promptRepresentation,
                        screenshotWebP = snapshot.annotatedScreenshotWebP,
                        decision = AgentDecision(
                            checkpoints = checkpoints,
                            scratchpad = "Reflex executed: ${reflexResult.reason}",
                            taskStatus = TaskStatus.IN_PROGRESS,
                            statusReason = reflexResult.reason,
                            requestScreenshot = false,
                            actionChain = listOf(reflexAction)
                        )
                    )
                    continue
                }

                // 5. Build prompt for this turn (Fix 2: Merge planning + step 1 apps catalog; Fix 4: Rolling context)
                val userTurnPrompt = buildTurnPrompt(
                    userGoal = enrichedPrompt,
                    step = stepCount,
                    maxSteps = maxSteps,
                    checkpoints = checkpoints,
                    scratchpad = scratchpad,
                    actionHistory = actionHistory,
                    snapshot = snapshot
                )

                // 6. Gear Selection & LLM Call
                val gear = selectGear(
                    turnIndex = stepCount - 1,
                    hasScreenshot = snapshot.annotatedScreenshotWebP != null && snapshot.annotatedScreenshotWebP.isNotEmpty(),
                    readabilityScore = snapshot.readabilityScore,
                    lastActionFailed = lastActionSilentSwallow,
                    isFinalVerificationCandidate = isFinalVerificationCandidate(userPrompt, checkpoints, snapshot)
                )

                val modelName = LocalAgentLlmClient.getActiveModelDisplayName(context)
                onLog("gear", "Selected Local $modelName (mode=${gear.label}, thinking=${gear.enableThinking})", elapsed())
                onStatusUpdate("Thinking ($modelName)...")
                onLog("llm", "Requesting decision from local $modelName...", elapsed())

                val effectiveUserPrompt = userTurnPrompt
                val tLlm0 = SystemClock.elapsedRealtime()
                val rawDecision = try {
                    llmClient.decideStreaming(
                        systemInstruction = SYSTEM_PROMPT,
                        userPrompt = effectiveUserPrompt,
                        annotatedScreenshotWebP = snapshot.annotatedScreenshotWebP,
                        taskId = taskId,
                        step = stepCount,
                        checkpoints = checkpoints,
                        scratchpad = scratchpad,
                        perceptionTree = snapshot.promptRepresentation,
                        gear = gear,
                        actionHistory = actionHistory.takeLast(5),
                        onModelOutput = onModelOutput
                    )
                } catch (e: Exception) {
                    val llmFailMs = SystemClock.elapsedRealtime() - tLlm0
                    fileLogger.recordTurn(
                        step = stepCount,
                        settleMs = settleMs,
                        perceptionMs = perceptionMs,
                        llmMs = llmFailMs,
                        actionMs = 0L,
                        checkpoints = checkpoints,
                        scratchpad = scratchpad,
                        perceptionTree = snapshot.promptRepresentation,
                        screenshotWebP = snapshot.annotatedScreenshotWebP,
                        decision = null,
                        error = e.message
                    )
                    fileLogger.finishAndSave("FAILED", "LLM call failed: ${e.message}")
                    throw e
                }
                val llmMs = SystemClock.elapsedRealtime() - tLlm0
                onLog("llm", "Decision received from LLM in ${llmMs}ms", elapsed())

                // 6. Supervisor Validation
                val decision = supervisor.validateDecision(
                    decision = rawDecision,
                    step = stepCount,
                    totalActionsExecuted = totalActionsExecuted,
                    hasInteracted = hasInteracted,
                    userGoal = userPrompt,
                    currentPackage = snapshot.windowPackageName,
                    hasInteractiveElements = snapshot.totalInteractiveNodes > 0,
                    lastExecutedAction = lastExecutedAction,
                    validNodeIds = snapshot.nodeMap.keys,
                    deletionsCompleted = deletionsCompleted,
                    hasSentText = hasSentText
                )

                // Update persistent state
                if (decision.checkpoints.isNotEmpty()) {
                    checkpoints = decision.checkpoints.toMutableList()
                }
                scratchpad = decision.scratchpad
                lastDecisionRequestedScreenshot = decision.requestScreenshot

                val currentGoal = checkpoints.firstOrNull { it.status == "IN_PROGRESS" }?.goal
                    ?: checkpoints.firstOrNull { it.status == "PENDING" }?.goal
                    ?: decision.statusReason.ifBlank { "Executing step $stepCount" }
                if (!com.nealware.andiuse.TaskOverlay.SHOW_MODEL_THINKING) {
                    onStatusUpdate(currentGoal)
                }
                onLog("plan", "Status: ${decision.taskStatus}. Reason: ${decision.statusReason}", elapsed())
                if (scratchpad.isNotBlank()) {
                    onLog("scratchpad", scratchpad, elapsed())
                }

                // 7. Check Task Completion / Failure
                if (decision.taskStatus == TaskStatus.COMPLETE) {
                    fileLogger.recordTurn(
                        step = stepCount,
                        settleMs = settleMs,
                        perceptionMs = perceptionMs,
                        llmMs = llmMs,
                        actionMs = 0L,
                        checkpoints = checkpoints,
                        scratchpad = scratchpad,
                        perceptionTree = snapshot.promptRepresentation,
                        screenshotWebP = snapshot.annotatedScreenshotWebP,
                        decision = decision
                    )
                    val resultMessage = decision.statusReason.ifBlank { "Task completed successfully." }
                    onLog("task", "COMPLETED: $resultMessage", elapsed())
                    fileLogger.finishAndSave("COMPLETE", resultMessage)
                    onFinished(resultMessage, true)
                    return
                }

                if (decision.taskStatus == TaskStatus.FAILED) {
                    fileLogger.recordTurn(
                        step = stepCount,
                        settleMs = settleMs,
                        perceptionMs = perceptionMs,
                        llmMs = llmMs,
                        actionMs = 0L,
                        checkpoints = checkpoints,
                        scratchpad = scratchpad,
                        perceptionTree = snapshot.promptRepresentation,
                        screenshotWebP = snapshot.annotatedScreenshotWebP,
                        decision = decision
                    )
                    val failMessage = decision.statusReason.ifBlank { "Task declared impossible or failed." }
                    onLog("task", "FAILED: $failMessage", elapsed())
                    fileLogger.finishAndSave("FAILED", failMessage)
                    onFinished(failMessage, false)
                    return
                }

                // 8. Execute Action Chain (max 2 steps)
                val tAction0 = SystemClock.elapsedRealtime()
                var chainSilentSwallow = false
                for ((idx, actionStep) in decision.actionChain.withIndex()) {
                    coroutineContext.ensureActive()

                    // Precondition check for macro chaining
                    if (idx > 0) {
                        val freshSnap = ScreenParser.parse(service, supervisor)
                        val passed = supervisor.verifyPrecondition(actionStep.preCondition, service, freshSnap)
                        if (!passed) {
                            onLog("supervisor", "Precondition '${actionStep.preCondition}' failed for chained action $idx. Aborting macro to re-perceive.", elapsed())
                            break
                        }
                    }

                    val preActionSnapshot = ScreenParser.parse(service, supervisor)
                    val preHash = preActionSnapshot.structuralHash

                    onLog("action", "Executing action [${actionStep.actionType}] target=${actionStep.targetId} text='${actionStep.text.orEmpty()}'", elapsed())

                    lastExecutedAction = actionStep
                    totalActionsExecuted++
                    if (actionStep.actionType != ActionType.LAUNCH_APP && actionStep.actionType != ActionType.WAIT) {
                        hasInteracted = true
                    }
                    val executed = executePrimitive(actionStep, preActionSnapshot, supervisor)
                    UiStabilizer.waitForIdle(timeoutMs = 600L, quietPeriodMs = 200L)

                    val postActionSnapshot = ScreenParser.parse(service, supervisor)
                    val postHash = postActionSnapshot.structuralHash

                    val targetNode = preActionSnapshot.nodeMap[actionStep.targetId]
                    val isDeleteTap = actionStep.actionType == ActionType.TAP && targetNode != null &&
                        (targetNode.effectiveLabel.contains("Delete", ignoreCase = true) ||
                         targetNode.resId?.contains("delete", ignoreCase = true) == true)
                    val hasDeleteSnackbar = postActionSnapshot.nodes.any {
                        it.effectiveLabel.contains("deleted", ignoreCase = true) ||
                        (it.resId?.contains("snackbar", ignoreCase = true) == true && it.effectiveLabel.contains("deleted", ignoreCase = true))
                    }
                    if (isDeleteTap || hasDeleteSnackbar) {
                        deletionsCompleted++
                        onLog("supervisor", "Verified deletion event #$deletionsCompleted executed", elapsed())
                    }
                    if (actionStep.actionType == ActionType.TYPE_TEXT ||
                        (actionStep.actionType == ActionType.TAP && targetNode?.effectiveLabel?.contains("Send", ignoreCase = true) == true)) {
                        hasSentText = true
                    }

                    if (actionStep.actionType == ActionType.TAP && preHash == postHash) {
                        chainSilentSwallow = true
                    }
                }

                val actionMs = SystemClock.elapsedRealtime() - tAction0
                onLog("action", "Action chain execution took ${actionMs}ms", elapsed())
                lastActionSilentSwallow = chainSilentSwallow

                // Append rolling compact action history (Fix 4: Strict Rolling Context Window)
                val stepSummary = if (decision.actionChain.isEmpty() && decision.statusReason?.isNotBlank() == true && decision.statusReason != "Executing") {
                    decision.statusReason
                } else {
                    formatActionChainSummary(decision.actionChain, snapshot, chainSilentSwallow)
                }
                actionHistory.add("Step $stepCount: $stepSummary")
                if (actionHistory.size > 5) {
                    actionHistory.removeAt(0)
                }

                fileLogger.recordTurn(
                    step = stepCount,
                    settleMs = settleMs,
                    perceptionMs = perceptionMs,
                    llmMs = llmMs,
                    actionMs = actionMs,
                    checkpoints = checkpoints,
                    scratchpad = scratchpad,
                    perceptionTree = snapshot.promptRepresentation,
                    screenshotWebP = snapshot.annotatedScreenshotWebP,
                    decision = decision
                )
            }

            if (stepCount >= maxSteps) {
                val timeoutMsg = "Task reached maximum step limit of $maxSteps turns."
                onLog("task", timeoutMsg, elapsed())
                fileLogger.finishAndSave("TIMEOUT", timeoutMsg)
                onFinished(timeoutMsg, false)
            }
        } catch (e: Exception) {
            onLog("error", "Exception in agent loop: ${e.message}", elapsed())
            fileLogger.finishAndSave("ERROR", e.message ?: "Unknown agent error")
            onFinished("Agent error: ${e.message}", false)
        } finally {
            fileLogger.finishAndSave("STOPPED", "Task ended")
        }
    }

    private suspend fun executePrimitive(
        step: ActionStep,
        snapshot: PerceptionSnapshot,
        supervisor: SelfHealingSupervisor
    ): Boolean {
        return when (step.actionType) {
            ActionType.LAUNCH_APP -> {
                val app = step.appQuery ?: step.text.orEmpty()
                ActionExecutor.launchApp(service, app)
            }
            ActionType.OPEN_SYSTEM_PANEL -> {
                val panel = step.systemPanel ?: SystemPanel.SETTINGS_MAIN
                ActionExecutor.openSystemPanel(service, panel, step.appQuery)
            }
            ActionType.GLOBAL_NAV -> {
                val nav = step.navType ?: NavType.BACK
                ActionExecutor.executeGlobalNav(service, nav)
            }
            ActionType.TAP, ActionType.TAP_XY -> {
                ActionExecutor.executeTap(
                    service = service,
                    targetId = step.targetId,
                    xNorm = step.xNorm,
                    yNorm = step.yNorm,
                    snapshot = snapshot,
                    supervisor = supervisor
                )
            }
            ActionType.TYPE_TEXT -> {
                val target = step.targetId?.let { snapshot.nodeMap[it] }
                ActionExecutor.executeInputText(
                    service = service,
                    targetNode = target,
                    text = step.text.orEmpty(),
                    submitEnter = step.submitEnter,
                    supervisor = supervisor
                )
            }
            ActionType.SCROLL -> {
                val containerBounds = step.targetId?.let { snapshot.nodeMap[it]?.bounds }
                    ?: run {
                        val metrics = service.resources.displayMetrics
                        Rect(0, 160, metrics.widthPixels, metrics.heightPixels - 160)
                    }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    ActionExecutor.executeDragAndBrakeScroll(
                        service = service,
                        bounds = containerBounds,
                        direction = step.scrollDirection ?: ScrollDirection.DOWN
                    )
                } else {
                    false
                }
            }
            ActionType.WAIT -> {
                val duration = step.targetId?.toLong() ?: 300L
                kotlinx.coroutines.delay(duration)
                true
            }
            ActionType.PRESS_IME_ACTION -> {
                ActionExecutor.pressImeAction(service)
            }
        }
    }

    private fun buildTurnPrompt(
        userGoal: String,
        step: Int,
        maxSteps: Int,
        checkpoints: List<StateCheckpoint>,
        scratchpad: String,
        actionHistory: List<String>,
        snapshot: PerceptionSnapshot
    ): String {
        val sb = StringBuilder()
        sb.append("USER REQUEST: \"$userGoal\"\n\n")
        sb.append("TURN: $step of $maxSteps\n\n")

        if (step == 1) {
            val apps = getLaunchableAppNames(context)
            if (apps.isNotEmpty()) {
                sb.append("LAUNCHABLE APPS CATALOG:\n")
                sb.append(apps.joinToString(", ")).append("\n\n")
            }
            sb.append("TURN 1 INSTRUCTION: In this turn, output BOTH your 2-4 state checkpoints AND your immediate first action_chain (e.g. LAUNCH_APP with app_query). Do not wait for turn 2 to start acting.\n\n")
        }

        sb.append("CHECKPOINTS:\n")
        if (checkpoints.isEmpty()) {
            sb.append("None yet. On Turn 1, decompose the user request into 2-4 checkpoints.\n")
        } else {
            for (cp in checkpoints) {
                sb.append("  [ID: ${cp.id}] [${cp.status}] ${cp.goal}\n")
            }
        }
        sb.append("\n")

        sb.append("WORKING MEMORY (scratchpad):\n")
        sb.append(if (scratchpad.isNotBlank()) scratchpad else "None").append("\n\n")

        if (actionHistory.isNotEmpty()) {
            sb.append("RECENT ACTIONS (last 5 steps):\n")
            for (act in actionHistory.takeLast(5)) {
                sb.append("  ").append(act).append("\n")
            }
            sb.append("\n")
        }

        sb.append("CURRENT PERCEPTION TREE:\n")
        sb.append(snapshot.promptRepresentation)

        return sb.toString()
    }

    private fun isFinalVerificationCandidate(
        userPrompt: String,
        checkpoints: List<StateCheckpoint>,
        snapshot: PerceptionSnapshot
    ): Boolean {
        val isDataExtraction = listOf("tell me", "who", "what", "find", "list", "read", "check", "summarize", "unread", "respond")
            .any { userPrompt.contains(it, ignoreCase = true) }
        val inDataScreen = snapshot.rowContainers.isNotEmpty() || snapshot.totalInteractiveNodes > 0
        val checkpointsNearEnd = checkpoints.isNotEmpty() && checkpoints.dropLast(1).all { it.status == "DONE" }
        return (isDataExtraction && inDataScreen) || checkpointsNearEnd
    }

    private fun formatActionChainSummary(
        actions: List<ActionStep>,
        snapshot: PerceptionSnapshot? = null,
        silentSwallow: Boolean = false
    ): String {
        if (actions.isEmpty()) return "None"
        val acts = actions.joinToString("; ") { act ->
            when (act.actionType) {
                ActionType.LAUNCH_APP -> "open_app(\"${act.appQuery ?: act.text.orEmpty()}\")"
                ActionType.TAP -> {
                    val label = act.targetId?.let { id ->
                        snapshot?.rowContainers?.firstOrNull { it.id == id }?.label?.take(25)
                            ?: snapshot?.nodeMap?.get(id)?.effectiveLabel?.take(25)
                    }?.takeIf { it.isNotBlank() }?.let { " \"$it\"" } ?: ""
                    "tap(ID: ${act.targetId}$label)"
                }
                ActionType.TAP_XY -> "tap_xy(${act.xNorm}, ${act.yNorm})"
                ActionType.TYPE_TEXT -> "type(\"${act.text.orEmpty()}\")"
                ActionType.SCROLL -> "scroll(${act.scrollDirection?.name ?: "DOWN"})"
                ActionType.GLOBAL_NAV -> "nav(${act.navType?.name ?: "BACK"})"
                ActionType.OPEN_SYSTEM_PANEL -> "panel(${act.systemPanel?.name ?: "SETTINGS"})"
                ActionType.WAIT -> "wait(${act.targetId ?: 300}ms)"
                ActionType.PRESS_IME_ACTION -> "press_ime_action"
            }
        }
        val result = if (silentSwallow) "Hash unchanged" else "Hash changed"
        return "$acts -> $result"
    }
}
