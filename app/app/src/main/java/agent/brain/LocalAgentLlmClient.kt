package agent.brain

import android.content.Context
import agent.model.*
import com.nealware.andiuse.AndiuseLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

class LocalAgentLlmClient(
    private val context: Context? = null,
    private val lfmEngine: ((prompt: String, enableThinking: Boolean) -> String)? = null,
    val intentEnricher: IntentEnricher = IntentEnricherModule.current
) : LlmClient {

    @Volatile
    private var lastGoal: String? = null
    @Volatile
    private var lastEnrichedGoal: String? = null

    override suspend fun decide(
        systemInstruction: String,
        userPrompt: String,
        annotatedScreenshotWebP: ByteArray?,
        taskId: String,
        step: Int,
        checkpoints: List<StateCheckpoint>,
        scratchpad: String,
        perceptionTree: String,
        gear: AgentGear,
        actionHistory: List<String>
    ): AgentDecision = decideInternal(
        systemInstruction = systemInstruction,
        userPrompt = userPrompt,
        annotatedScreenshotWebP = annotatedScreenshotWebP,
        taskId = taskId,
        step = step,
        checkpoints = checkpoints,
        scratchpad = scratchpad,
        perceptionTree = perceptionTree,
        gear = gear,
        actionHistory = actionHistory,
        onTokenStream = null
    )

    override suspend fun decideStreaming(
        systemInstruction: String,
        userPrompt: String,
        annotatedScreenshotWebP: ByteArray?,
        taskId: String,
        step: Int,
        checkpoints: List<StateCheckpoint>,
        scratchpad: String,
        perceptionTree: String,
        gear: AgentGear,
        actionHistory: List<String>,
        onModelOutput: (String) -> Unit
    ): AgentDecision = decideInternal(
        systemInstruction = systemInstruction,
        userPrompt = userPrompt,
        annotatedScreenshotWebP = annotatedScreenshotWebP,
        taskId = taskId,
        step = step,
        checkpoints = checkpoints,
        scratchpad = scratchpad,
        perceptionTree = perceptionTree,
        gear = gear,
        actionHistory = actionHistory,
        onTokenStream = onModelOutput
    )

    private suspend fun decideInternal(
        systemInstruction: String,
        userPrompt: String,
        annotatedScreenshotWebP: ByteArray?,
        taskId: String,
        step: Int,
        checkpoints: List<StateCheckpoint>,
        scratchpad: String,
        perceptionTree: String,
        gear: AgentGear,
        actionHistory: List<String>,
        onTokenStream: ((String) -> Unit)?
    ): AgentDecision = withContext(Dispatchers.Default) {
        val cleanGoal = if (userPrompt.contains("USER REQUEST: \"")) {
            userPrompt.substringAfter("USER REQUEST: \"").substringBefore("\"\n\n")
        } else {
            userPrompt
        }
        val enrichedGoal = synchronized(this) {
            if (cleanGoal == lastGoal && lastEnrichedGoal != null) {
                lastEnrichedGoal!!
            } else {
                val enriched = if (cleanGoal.contains("Grounding Constraints:")) {
                    cleanGoal
                } else {
                    intentEnricher.enrich(cleanGoal, context)
                }
                lastGoal = cleanGoal
                lastEnrichedGoal = enriched
                enriched
            }
        }

        val activeSpec = context?.let { ModelManager.getSelectedLfmModel(it) } ?: LfmModelSpec.LFM25_1_2B_INSTRUCT
        // Disable LFM3 thinking by default; enable selectively when gear.enableThinking is true
        val enableThinking = activeSpec.supportsThinkingToggle && gear.enableThinking
        val apps = context?.let { AgentOrchestrator.getLaunchableAppNames(it) } ?: emptyList()

        val lfmPrompt = formatLfmPrompt(
            perceptionTree = perceptionTree,
            userGoal = enrichedGoal,
            step = step,
            actionHistory = actionHistory,
            appsCatalog = apps,
            spec = activeSpec,
            enableThinking = enableThinking
        )

        AndiuseLog.i("LLM", "Stage 1 (${activeSpec.displayName}, thinking=$enableThinking) prompt:\n$lfmPrompt")
        val rawLfmOutput = if (lfmEngine != null) {
            lfmEngine.invoke(lfmPrompt, enableThinking).also { onTokenStream?.invoke(it) }
        } else {
            runLfmInference(
                context = context ?: throw IllegalStateException("Context required when lfmEngine is null"),
                spec = activeSpec,
                prompt = lfmPrompt,
                enableThinking = enableThinking,
                onTokenStream = onTokenStream
            )
        }
        val cleanedReasoning = stripThinkingTrace(rawLfmOutput)
        AndiuseLog.i("LLM", "LLM (${activeSpec.displayName}) cleaned output: $cleanedReasoning")
        parseResponse(cleanedReasoning, checkpoints, scratchpad)
    }

    companion object {
        const val LFM_CONTEXT_LENGTH = 1536
        const val LFM_BATCH_SIZE = 512

        @Volatile
        private var loadedLfmPath: String? = null
        @Volatile
        private var loadedLfmModel: LlamaModel? = null
        private val modelLock = Any()
        private val lfmMutex = Mutex()

        /**
         * Cap threads to Prime+Performance cores on big.LITTLE Android SoCs.
         * Using all 8+ cores (including efficiency cores) causes barrier contention and slows token decode.
         */
        fun optimalThreadCount(cpuCores: Int = Runtime.getRuntime().availableProcessors()): Int {
            return when {
                cpuCores >= 8 -> 4
                cpuCores >= 6 -> 3
                cpuCores >= 4 -> 3
                else -> cpuCores.coerceAtLeast(1)
            }
        }

        fun buildLfmConfig(maxTokens: Int, cpuCores: Int = Runtime.getRuntime().availableProcessors()): LlamaConfig {
            val t = optimalThreadCount(cpuCores)
            return LlamaConfig(
                contextSize = LFM_CONTEXT_LENGTH,
                batchSize = LFM_BATCH_SIZE,
                threads = t,
                threadsBatch = t,
                temperature = 0.1f,
                topP = 0.95f,
                topK = 50,
                repeatPenalty = 1.1f,
                maxTokens = maxTokens,
                stopSequences = listOf("<|im_end|>"),
                useMmap = true,
                useMlock = false,
                gpuLayers = 0
            )
        }

        fun isModelAvailable(context: Context): Boolean {
            return ModelManager.isReady(context)
        }

        fun getActiveModelDisplayName(context: Context): String {
            return ModelManager.getSelectedLfmModel(context).displayName
        }

        fun releaseLfmModel() {
            synchronized(modelLock) {
                loadedLfmModel?.let { runCatching { it.close() } }
                loadedLfmModel = null
                loadedLfmPath = null
            }
        }

        fun releaseModels() {
            releaseLfmModel()
        }

        private suspend fun runLfmInference(
            context: Context,
            spec: LfmModelSpec,
            prompt: String,
            enableThinking: Boolean,
            onTokenStream: ((String) -> Unit)? = null
        ): String {
            val lfmFile = ModelManager.getLfmFile(context, spec)
            if (!lfmFile.exists() || lfmFile.length() == 0L) {
                throw IllegalStateException("${spec.displayName} is not downloaded. Open Setup to download models.")
            }
            val maxTokens = if (enableThinking) 256 else 48
            val config = buildLfmConfig(maxTokens = maxTokens)
            return lfmMutex.withLock {
                val model = if (loadedLfmPath == lfmFile.absolutePath && loadedLfmModel?.isLoaded == true) {
                    loadedLfmModel!!
                } else {
                    releaseLfmModel()
                    val loaded = LlamaModel.load(
                        modelPath = lfmFile.absolutePath,
                        config = config,
                        nativeLibDir = context.applicationInfo.nativeLibraryDir
                    )
                    synchronized(modelLock) {
                        loadedLfmModel = loaded
                        loadedLfmPath = lfmFile.absolutePath
                    }
                    loaded
                }
                val sb = StringBuilder()
                var cancelledEarly = false
                model.generateStream(prompt, config)
                    .catch { e ->
                        if (!cancelledEarly) throw e
                    }
                    .collect { delta ->
                        sb.append(delta)
                        val currentText = sb.toString()
                        onTokenStream?.invoke(currentText)
                        if (!cancelledEarly && hasCompleteToolCallForEarlyStop(currentText, enableThinking)) {
                            cancelledEarly = true
                            runCatching { model.cancelGeneration() }
                        }
                    }
                sb.toString()
            }
        }

        fun hasCompleteToolCallForEarlyStop(rawOutput: String, enableThinking: Boolean): Boolean {
            if (enableThinking && rawOutput.contains("<think>") && !rawOutput.contains("</think>")) {
                return false
            }
            val cleaned = stripThinkingTrace(rawOutput)
            if (cleaned.isBlank()) return false
            // Stop as soon as a complete tool call is closed and followed by newline, end-of-turn, or closing bracket
            val endsCleanly = cleaned.endsWith("\n") ||
                cleaned.contains("<|im_end|>") ||
                cleaned.endsWith(")") ||
                cleaned.endsWith("]")
            if (!endsCleanly) return false
            val parsed = parseResponse(cleaned)
            return parsed.taskStatus == TaskStatus.COMPLETE || parsed.actionChain.isNotEmpty()
        }

        fun stripThinkingTrace(rawOutput: String): String {
            var s = rawOutput.trim()
            if (s.contains("</think>")) {
                s = s.substringAfterLast("</think>").trim()
            } else if (s.startsWith("<think>")) {
                // Unclosed think block: drop <think> tag if nothing else remains
                s = s.removePrefix("<think>").trim()
            }
            return s
        }

        fun formatLfmPrompt(
            perceptionTree: String,
            userGoal: String,
            step: Int = 1,
            actionHistory: List<String> = emptyList(),
            appsCatalog: List<String> = emptyList(),
            spec: LfmModelSpec = LfmModelSpec.LFM25_1_2B_INSTRUCT,
            enableThinking: Boolean = false
        ): String {
            val hasExecutedAction = actionHistory.any {
                !it.contains("skipped") && !it.contains("None") && !it.contains("rejected") && !it.contains("Premature")
            }
            val systemPrompt = buildString {
                append("You are Andiuse, an offline Android assistive agent helping users with disabilities.\n")
                append("Available Tools:\n")
                append("  launch_app(app_name: String)\n")
                append("  tap(node_id: Int)\n")
                append("  type_text(node_id: Int, text: String, submit: Boolean)\n")
                append("  scroll(direction: \"UP\"|\"DOWN\")\n")
                append("  global_nav(action: \"BACK\"|\"HOME\"|\"RECENTS\")\n")
                if (hasExecutedAction) {
                    append("  finish(summary: String)\n")
                }
                append("\nRules:\n")
                append("1. If the target app is already open in Active Package, do NOT call launch_app; interact with Interactive Elements.\n")
                append("2. In list-based apps, tap an item's Row ID to expand it before looking for Delete/Edit/Save buttons, and scroll(\"DOWN\") if needed.\n")
                if (!hasExecutedAction) {
                    append("3. finish() is disabled until at least one screen action has executed.\n")
                } else {
                    append("3. Call finish(\"done\") only when the full goal is achieved on screen.\n")
                }
                append("Respond with ONLY the single next tool call.")
            }

            val userContent = buildString {
                val isLauncherOrSystem = perceptionTree.contains("com.google.android.apps.nexuslauncher") ||
                    perceptionTree.contains("com.android.systemui") ||
                    perceptionTree.contains("com.nealware.andiuse")
                if (isLauncherOrSystem && appsCatalog.isNotEmpty()) {
                    val goalWords = userGoal.lowercase().split(Regex("\\W+")).filter { it.length >= 3 }.toSet()
                    val prioritized = appsCatalog.sortedByDescending { app ->
                        goalWords.any { w -> app.lowercase().contains(w) }
                    }.take(12)
                    append("LAUNCHABLE APPS:\n")
                    append(prioritized.joinToString(", ")).append("\n\n")
                }
                if (actionHistory.isNotEmpty()) {
                    append("RECENT ACTIONS:\n")
                    for (act in actionHistory.takeLast(3)) {
                        append("  - ").append(act).append("\n")
                    }
                    append("\n")
                }
                val treeCap = if (isLauncherOrSystem) 600 else 1400
                append("USER GOAL:\n").append(userGoal).append("\n\n")
                append("CURRENT PERCEPTION TREE (Step $step):\n").append(perceptionTree.take(treeCap))
            }

            return buildString {
                append("<|im_start|>system\n")
                append(systemPrompt)
                append("<|im_end|>\n")
                append("<|im_start|>user\n")
                append(userContent)
                append("<|im_end|>\n")
                append("<|im_start|>assistant\n")
                if (spec.supportsThinkingToggle) {
                    if (enableThinking) {
                        append("<think>")
                    } else {
                        append("<think></think>")
                    }
                }
            }
        }

        fun parseResponse(
            rawOutput: String,
            checkpoints: List<StateCheckpoint> = emptyList(),
            scratchpad: String = ""
        ): AgentDecision {
            val cleaned = stripThinkingTrace(rawOutput)
                .replace("<|im_end|>", "")
                .replace("<|im_start|>assistant", "")
                .replace("<|tool_call_start|>", "")
                .replace("<|tool_call_end|>", "")
                .replace(Regex("```(?:json|tool_code|kotlin)?"), "")
                .replace("```", "")
                .trim()

            // 1. JSON parsing support
            val jsonCandidate = if (cleaned.contains("{") && cleaned.contains("}")) {
                val start = cleaned.indexOf('{')
                val end = cleaned.lastIndexOf('}')
                if (end > start) cleaned.substring(start, end + 1) else null
            } else null

            if (jsonCandidate != null) {
                val jsonDecision = runCatching {
                    val json = JSONObject(jsonCandidate)
                    val statusStr = if (json.has("task_status")) json.getString("task_status").uppercase() else ""
                    val taskStatus = when (statusStr) {
                        "COMPLETE", "DONE" -> TaskStatus.COMPLETE
                        "FAILED", "FAIL" -> TaskStatus.FAILED
                        else -> {
                            val action = if (json.has("action")) json.getString("action").lowercase()
                            else if (json.has("name")) json.getString("name").lowercase()
                            else ""
                            if (action == "finish") TaskStatus.COMPLETE else TaskStatus.IN_PROGRESS
                        }
                    }
                    val argsObj = if (json.has("arguments")) json.optJSONObject("arguments")
                    else if (json.has("args")) json.optJSONObject("args")
                    else null
                    val defaultSummary = if (argsObj != null && argsObj.has("summary")) argsObj.getString("summary") else "Executing"
                    val summary = when {
                        json.has("status_reason") -> json.getString("status_reason")
                        json.has("summary") -> json.getString("summary")
                        else -> defaultSummary
                    }
                    val actionList = mutableListOf<ActionStep>()
                    val chainArray = if (json.has("action_chain")) json.optJSONArray("action_chain")
                    else if (json.has("actions")) json.optJSONArray("actions")
                    else null
                    if (chainArray != null) {
                        for (i in 0 until chainArray.length()) {
                            val item = chainArray.optJSONObject(i) ?: continue
                            if (item.has("node_id") && !item.has("target_id")) {
                                item.put("target_id", item.optInt("node_id"))
                            }
                            actionList.add(ActionStep.fromJson(item))
                        }
                    } else if (json.has("action") || json.has("name") || json.has("action_type")) {
                        val act = if (json.has("action")) json.getString("action")
                        else if (json.has("name")) json.getString("name")
                        else json.getString("action_type")
                        if (!act.equals("finish", ignoreCase = true)) {
                            val args = argsObj ?: json
                            if (!args.has("action_type")) {
                                args.put("action_type", act.uppercase())
                            }
                            if (args.has("node_id") && !args.has("target_id")) {
                                args.put("target_id", args.optInt("node_id"))
                            }
                            actionList.add(ActionStep.fromJson(args))
                        }
                    }
                    if (taskStatus == TaskStatus.COMPLETE || actionList.isNotEmpty()) {
                        AgentDecision(
                            checkpoints = checkpoints,
                            scratchpad = scratchpad,
                            taskStatus = taskStatus,
                            statusReason = summary,
                            requestScreenshot = json.optBoolean("request_screenshot", false),
                            actionChain = actionList
                        )
                    } else null
                }.getOrNull()

                if (jsonDecision != null) return jsonDecision
            }

            // 2. Check for finish(...) or finish{...}
            val finishRegex = Regex("""(?:call:)?finish\s*[\(\{]\s*(?:summary\s*[:=]\s*)?["']?([^"'\)\}\r\n]*)["']?\s*[\)\}]""", RegexOption.IGNORE_CASE)
            val finishMatch = finishRegex.find(cleaned)
            if (finishMatch != null) {
                val summary = finishMatch.groupValues[1].trim().ifBlank { "Task completed" }
                return AgentDecision(
                    checkpoints = checkpoints,
                    scratchpad = scratchpad,
                    taskStatus = TaskStatus.COMPLETE,
                    statusReason = summary,
                    requestScreenshot = false,
                    actionChain = emptyList()
                )
            }

            val actions = mutableListOf<ActionStep>()

            val launchRegex = Regex("""(?:call:)?(?:launch_app|open_app)\s*[\(\{]\s*(?:app_name\s*[:=]\s*)?["']?([^"'\)\}\r\n]+?)["']?\s*[\)\}]""", RegexOption.IGNORE_CASE)
            val tapRegex = Regex("""(?:call:)?tap\s*[\(\{]\s*(?:(?:node_id|target_id|id)\s*[:=]\s*|\s*id\s*:\s*)?(\d+)[^\)\}]*[\)\}]""", RegexOption.IGNORE_CASE)
            val typeRegex = Regex("""(?:call:)?type_text\s*[\(\{]\s*(?:(?:node_id|target_id|id)\s*[:=]\s*)?(\d+)\s*,\s*(?:text\s*[:=]\s*)?["']([^"']*)["'](?:\s*,\s*(?:submit\s*[:=]\s*)?(true|false))?\s*[\)\}]""", RegexOption.IGNORE_CASE)
            val scrollRegex = Regex("""(?:call:)?scroll\s*[\(\{]\s*(?:direction\s*[:=]\s*)?["']?(UP|DOWN|LEFT|RIGHT)["']?\s*[\)\}]""", RegexOption.IGNORE_CASE)
            val navRegex = Regex("""(?:call:)?global_nav\s*[\(\{]\s*(?:action\s*[:=]\s*)?["']?(BACK|HOME|RECENTS)["']?\s*[\)\}]""", RegexOption.IGNORE_CASE)

            for (match in launchRegex.findAll(cleaned)) {
                actions.add(ActionStep(actionType = ActionType.LAUNCH_APP, appQuery = match.groupValues[1]))
            }
            for (match in tapRegex.findAll(cleaned)) {
                match.groupValues[1].toIntOrNull()?.let {
                    actions.add(ActionStep(actionType = ActionType.TAP, targetId = it))
                }
            }
            for (match in typeRegex.findAll(cleaned)) {
                val nodeId = match.groupValues[1].toIntOrNull()
                val text = match.groupValues[2]
                val submit = match.groupValues[3].toBoolean()
                actions.add(ActionStep(actionType = ActionType.TYPE_TEXT, targetId = nodeId, text = text, submitEnter = submit))
            }
            for (match in scrollRegex.findAll(cleaned)) {
                val dir = match.groupValues[1].uppercase()
                val scrollDir = runCatching { ScrollDirection.valueOf(dir) }.getOrDefault(ScrollDirection.DOWN)
                actions.add(ActionStep(actionType = ActionType.SCROLL, scrollDirection = scrollDir))
            }
            for (match in navRegex.findAll(cleaned)) {
                val action = match.groupValues[1].uppercase()
                val navType = runCatching { NavType.valueOf(action) }.getOrDefault(NavType.BACK)
                actions.add(ActionStep(actionType = ActionType.GLOBAL_NAV, navType = navType))
            }

            if (actions.isNotEmpty()) {
                return AgentDecision(
                    checkpoints = checkpoints,
                    scratchpad = scratchpad,
                    taskStatus = TaskStatus.IN_PROGRESS,
                    statusReason = "Executing ${actions.size} action(s)",
                    requestScreenshot = false,
                    actionChain = actions
                )
            }

            val explicitCompleteRegex = Regex("""\b(?:task\s+(?:is\s+)?complete|task\s+finished|goal\s+achieved|all\s+done)\b""", RegexOption.IGNORE_CASE)
            if (explicitCompleteRegex.containsMatchIn(cleaned)) {
                return AgentDecision(
                    checkpoints = checkpoints,
                    scratchpad = scratchpad,
                    taskStatus = TaskStatus.COMPLETE,
                    statusReason = cleaned.take(100),
                    requestScreenshot = false,
                    actionChain = emptyList()
                )
            }

            return AgentDecision(
                checkpoints = checkpoints,
                scratchpad = scratchpad,
                taskStatus = TaskStatus.IN_PROGRESS,
                statusReason = "No tools recognized: ${cleaned.take(60)}",
                requestScreenshot = false,
                actionChain = emptyList()
            )
        }
    }
}
