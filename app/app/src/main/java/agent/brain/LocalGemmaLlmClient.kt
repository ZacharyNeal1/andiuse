package agent.brain

import android.content.Context
import agent.model.*
import com.google.mediapipe.tasks.genai.llminference.LlmInference
import com.google.mediapipe.tasks.genai.llminference.LlmInferenceSession
import com.nealware.andiuse.AndiuseLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

class LocalGemmaLlmClient(
    private val context: Context? = null,
    private val inferenceEngine: ((String) -> String)? = null,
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
    ): AgentDecision = withContext(Dispatchers.Default) {
        // If userPrompt is wrapped in multi-turn instruction scaffolding, extract the clean userGoal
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
        val apps = context?.let { AgentOrchestrator.getLaunchableAppNames(it) } ?: emptyList()
        val prompt = formatPrompt(
            perceptionTree = perceptionTree,
            userGoal = enrichedGoal,
            step = step,
            actionHistory = actionHistory,
            appsCatalog = apps
        )
        AndiuseLog.i("LLM", "Local model prompt:\n$prompt")
        val rawOutput = if (inferenceEngine != null) {
            inferenceEngine.invoke(prompt)
        } else {
            val inference = getOrInitInference(context ?: throw IllegalStateException("Context required when inferenceEngine is null"))
            val sessionOptions = LlmInferenceSession.LlmInferenceSessionOptions.builder()
                .setTemperature(0.1f)
                .setTopK(40)
                .build()
            val session = LlmInferenceSession.createFromOptions(inference, sessionOptions)
            try {
                session.addQueryChunk(prompt)
                session.generateResponse()
            } finally {
                session.close()
            }
        }
        AndiuseLog.i("LLM", "Local model raw response: $rawOutput")
        parseResponse(rawOutput, checkpoints, scratchpad)
    }

    companion object {
        const val MODEL_FILE_NAME = "gemma3-1B-it-int4.task"

        val CANDIDATE_MODEL_NAMES = listOf(
            "gemma3-1B-it-int4.task",
            "gemma3-1b.task",
            "gemma-3-1b.task",
            "gemma-1b.task",
            "gemma-2b-it-cpu-int4.bin",
            "gemma2-2b-it-cpu-int8.task",
            "gemma2-2b.task",
            "gemma-2-2b.task",
            "functiongemma-270m.task",
            "functiongemma-270M-it.task"
        )

        @Volatile
        private var instance: LlmInference? = null
        private val initLock = Any()

        fun findModelFile(context: Context): File? {
            val extDir = context.getExternalFilesDir(null)
            if (extDir != null && extDir.exists()) {
                for (name in CANDIDATE_MODEL_NAMES) {
                    val f = File(extDir, name)
                    if (f.exists() && f.length() > 0) return f
                }
                val anyTask = extDir.listFiles { _, name -> name.endsWith(".task") || name.endsWith(".bin") }?.maxByOrNull { it.length() }
                if (anyTask != null && anyTask.length() > 0) return anyTask
            }
            val intDir = context.filesDir
            for (name in CANDIDATE_MODEL_NAMES) {
                val f = File(intDir, name)
                if (f.exists() && f.length() > 0) return f
            }
            val anyIntTask = intDir.listFiles { _, name -> name.endsWith(".task") || name.endsWith(".bin") }?.maxByOrNull { it.length() }
            if (anyIntTask != null && anyIntTask.length() > 0) return anyIntTask

            return try {
                val assetList = context.assets.list("").orEmpty()
                for (name in CANDIDATE_MODEL_NAMES) {
                    if (assetList.contains(name)) {
                        return extractAssetModel(context, name)
                    }
                }
                null
            } catch (_: Exception) {
                null
            }
        }

        private fun extractAssetModel(context: Context, assetName: String): File? {
            val targetFile = File(context.filesDir, assetName)
            if (targetFile.exists() && targetFile.length() > 0) return targetFile
            return try {
                context.assets.open(assetName).use { input ->
                    val tempFile = File(context.filesDir, "$assetName.tmp")
                    tempFile.outputStream().use { output ->
                        input.copyTo(output)
                    }
                    if (tempFile.renameTo(targetFile)) targetFile else tempFile
                }
            } catch (_: Exception) {
                if (targetFile.exists() && targetFile.length() > 0) targetFile else null
            }
        }

        fun getModelFile(context: Context): File {
            return findModelFile(context) ?: File(context.filesDir, MODEL_FILE_NAME)
        }

        fun isModelAvailable(context: Context): Boolean {
            return findModelFile(context) != null
        }

        fun getOrExtractModel(context: Context): File? {
            return findModelFile(context)
        }

        fun getActiveModelDisplayName(context: Context): String {
            val file = findModelFile(context) ?: return "Offline Model"
            val name = file.name.lowercase()
            return when {
                name.contains("gemma3") || name.contains("gemma-3") -> "Gemma 3 1B"
                name.contains("gemma2") || name.contains("gemma-2") -> "Gemma 2 2B"
                name.contains("gemma") && name.contains("1b") -> "Gemma 1B"
                name.contains("functiongemma") -> "FunctionGemma 270M"
                else -> file.nameWithoutExtension
            }
        }

        private fun getOrInitInference(context: Context): LlmInference {
            return instance ?: synchronized(initLock) {
                instance ?: run {
                    val modelFile = getOrExtractModel(context)
                        ?: throw IllegalStateException("Model file '$MODEL_FILE_NAME' not found in assets or app storage.")
                    val options = LlmInference.LlmInferenceOptions.builder()
                        .setModelPath(modelFile.absolutePath)
                        .setMaxTokens(2048)
                        .setPreferredBackend(LlmInference.Backend.CPU)
                        .build()
                    LlmInference.createFromOptions(context, options).also {
                        instance = it
                    }
                }
            }
        }

        fun formatPrompt(
            perceptionTree: String,
            userGoal: String,
            step: Int = 1,
            actionHistory: List<String> = emptyList(),
            appsCatalog: List<String> = emptyList()
        ): String {
            val hasExecutedAction = actionHistory.any {
                !it.contains("skipped") && !it.contains("None") && !it.contains("rejected") && !it.contains("Premature")
            }
            return buildString {
                append("<start_of_turn>user\n")
                append("You are Andiuse, an autonomous Android assistive agent.\n\n")
                append("Available Tools:\n")
                append("  launch_app(app_name: String)\n")
                append("  tap(node_id: Int)\n")
                append("  type_text(node_id: Int, text: String, submit: Boolean)\n")
                append("  scroll(direction: \"UP\"|\"DOWN\")\n")
                append("  global_nav(action: \"BACK\"|\"HOME\"|\"RECENTS\")\n")
                if (hasExecutedAction) {
                    append("  finish(summary: String)\n")
                }
                append("\n")

                if (!hasExecutedAction) {
                    append("NOTE: The finish() tool is DISABLED because no actions have been executed yet. You MUST choose a screen action (tap, scroll, launch_app, etc.).\n\n")
                }

                val isLauncherOrSystem = perceptionTree.contains("com.google.android.apps.nexuslauncher") ||
                        perceptionTree.contains("com.android.systemui") ||
                        perceptionTree.contains("com.nealware.andiuse")
                if (isLauncherOrSystem && appsCatalog.isNotEmpty()) {
                    append("LAUNCHABLE APPS CATALOG:\n")
                    append(appsCatalog.joinToString(", ")).append("\n\n")
                }

                if (actionHistory.isNotEmpty()) {
                    append("RECENT ACTIONS:\n")
                    for (act in actionHistory.takeLast(5)) {
                        append("  - ").append(act).append("\n")
                    }
                    append("\n")
                }

                append("RULES & INSTRUCTIONS:\n")
                append("1. APP STATE: Check 'Active Package' in CURRENT PERCEPTION TREE. If the required app or section is already open, DO NOT call launch_app! The app is ALREADY open. Interact directly with Interactive Elements.\n")
                append("2. APP SECTIONS & TABS: If 'Active Package' already shows the target section, STAY in that section and choose from 'Interactive Elements:'. DO NOT tap Navigation Tabs to switch away to other sections unless the user explicitly requested that section.\n")
                append("3. EXPAND BEFORE ACTION: In list-based apps (alarms, emails, files, settings, messages), action buttons (such as Delete, Edit, Reply, Share) are hidden while items are collapsed. If you need to delete, edit, or configure an item and its action button (e.g. Button \"Delete\") is NOT visible on screen, you MUST FIRST tap that item's Row ID to open/expand it and reveal its action buttons! DO NOT tap 'More options', overflow menus, or navigation tabs.\n")
                append("4. REVEALING ACTION BUTTONS: In expanded item views (e.g. an expanded alarm or details card), action buttons like 'Delete' and 'Save' are located at the bottom of the card. If you have expanded an item to delete or configure it, but Button \"Delete\" is not yet visible in Interactive Elements, you MUST call scroll(\"DOWN\") to bring it into view! NEVER tap 'Edit', time numbers, checkboxes, or switches when your goal is to delete or save.\n")
                append("5. ACTION TARGETING: Once Button \"Delete\" (or \"Send\" or \"Save\") is visible in Interactive Elements, tap its ID immediately.\n")
                append("6. TEXT ENTRY: To type into an input field or search bar, call type_text(node_id, text, submit).\n")
                append("7. MULTI-STEP TASKS: If the goal requires acting on multiple items (e.g. delete 2 items), repeat the expand and action steps for each item until all requested items are handled.\n")
                if (hasExecutedAction) {
                    append("8. FINISH: If the full user goal has been completely achieved on screen, call finish(\"done\").\n\n")
                } else {
                    append("8. FINISH: The finish tool is disabled until you have performed actions on screen. NEVER attempt to finish without executing actions.\n\n")
                }

                append("USER GOAL:\n")
                append(userGoal).append("\n\n")

                append("CURRENT PERCEPTION TREE:\n")
                append(perceptionTree).append("\n\n")

                append("Respond with ONLY the single next action tool call to execute (e.g. tap(ID), scroll(\"DOWN\"), or launch_app(\"...\")):\n")
                append("<end_of_turn>\n")
                append("<start_of_turn>model\n")
            }.trimIndent()
        }

        fun parseResponse(
            rawOutput: String,
            checkpoints: List<StateCheckpoint> = emptyList(),
            scratchpad: String = ""
        ): AgentDecision {
            val trimmed = rawOutput.trim()

            // Strip turn markers and code fences
            val cleaned = trimmed
                .replace("<start_of_turn>model", "")
                .replace("<end_of_turn>", "")
                .replace("<start_of_turn>user", "")
                .replace("<start_function_call>", "")
                .replace("<end_function_call>", "")
                .replace("<escape>", "\"")
                .replace(Regex("```(?:json|tool_code|kotlin)?"), "")
                .replace("```", "")
                .trim()

            // 1. JSON parsing support (handles raw JSON, code-fenced JSON, or embedded JSON blocks)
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
                            // Map node_id to target_id if present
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
                            // Map node_id to target_id for FunctionGemma parameters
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
                }.onFailure {
                    it.printStackTrace()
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

            // 3. Match standard tool calls (parentheses and curly braces, with or without quotes, with optional 'call:' prefix)
            val launchRegex = Regex("""(?:call:)?(?:launch_app|open_app)\s*[\(\{]\s*(?:app_name\s*[:=]\s*)?["']?([^"'\)\}\r\n]+?)["']?\s*[\)\}]""", RegexOption.IGNORE_CASE)
            val tapRegex = Regex("""(?:call:)?tap\s*[\(\{]\s*(?:(?:node_id|target_id|id)\s*[:=]\s*|\s*id\s*:\s*)?(\d+)[^\)\}]*[\)\}]""", RegexOption.IGNORE_CASE)
            val typeRegex = Regex("""(?:call:)?type_text\s*[\(\{]\s*(?:(?:node_id|target_id|id)\s*[:=]\s*)?(\d+)\s*,\s*(?:text\s*[:=]\s*)?["']([^"']*)["'](?:\s*,\s*(?:submit\s*[:=]\s*)?(true|false))?\s*[\)\}]""", RegexOption.IGNORE_CASE)
            val scrollRegex = Regex("""(?:call:)?scroll\s*[\(\{]\s*(?:direction\s*[:=]\s*)?["']?(UP|DOWN|LEFT|RIGHT)["']?\s*[\)\}]""", RegexOption.IGNORE_CASE)
            val navRegex = Regex("""(?:call:)?global_nav\s*[\(\{]\s*(?:action\s*[:=]\s*)?["']?(BACK|HOME|RECENTS)["']?\s*[\)\}]""", RegexOption.IGNORE_CASE)

            for (match in launchRegex.findAll(cleaned)) {
                val app = match.groupValues[1]
                actions.add(ActionStep(actionType = ActionType.LAUNCH_APP, appQuery = app))
            }
            for (match in tapRegex.findAll(cleaned)) {
                val nodeId = match.groupValues[1].toIntOrNull()
                if (nodeId != null) {
                    actions.add(ActionStep(actionType = ActionType.TAP, targetId = nodeId))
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

            // Fallback for conversational complete: require explicit complete phrase, not just the substring 'complete'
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
