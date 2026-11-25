package agent.model

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject

enum class ActionType {
    LAUNCH_APP,
    OPEN_SYSTEM_PANEL,
    TAP,
    TAP_XY,
    TYPE_TEXT,
    SCROLL,
    GLOBAL_NAV,
    WAIT,
    PRESS_IME_ACTION
}

enum class ScrollDirection {
    DOWN,
    UP,
    LEFT,
    RIGHT
}

enum class SystemPanel {
    APP_INFO,
    ALARMS,
    SETTINGS_MAIN,
    WIFI,
    BLUETOOTH,
    NOTIFICATIONS,
    QUICK_SETTINGS
}

enum class NavType {
    BACK,
    HOME,
    RECENTS
}

enum class TaskStatus {
    IN_PROGRESS,
    COMPLETE,
    FAILED
}

data class SemanticNode(
    val id: Int,
    val rawNode: AccessibilityNodeInfo? = null,
    val resId: String?,
    val className: String?,
    val text: String?,
    val contentDescription: String?,
    var absorbedText: String? = null,
    val bounds: Rect,
    val isClickable: Boolean,
    val isEditable: Boolean,
    val isCheckable: Boolean,
    val isChecked: Boolean,
    val isScrollable: Boolean,
    val isEnabled: Boolean,
    val isFocused: Boolean,
    val packageName: String?,
    var isDeadNode: Boolean = false,
    val children: MutableList<SemanticNode> = mutableListOf(),
    var parent: SemanticNode? = null
) {
    val isInteractive: Boolean
        get() = isClickable || isEditable || isCheckable || isScrollable

    val effectiveLabel: String
        get() = when {
            !text.isNullOrBlank() -> text.trim()
            !contentDescription.isNullOrBlank() -> contentDescription.trim()
            !absorbedText.isNullOrBlank() -> absorbedText!!.trim()
            else -> ""
        }

    val signature: String
        get() = "${resId.orEmpty()}:${className.orEmpty()}:${bounds.left / 20},${bounds.top / 20},${bounds.right / 20},${bounds.bottom / 20}"
}

data class RowContainer(
    val id: Int,
    val label: String,
    val bounds: Rect,
    val rowNode: SemanticNode?,
    val interactiveChildren: List<SemanticNode>
)

data class PerceptionSnapshot(
    val windowPackageName: String,
    val windowTitle: String,
    val readabilityScore: Float,
    val totalInteractiveNodes: Int,
    val labeledInteractiveNodes: Int,
    val nodes: List<SemanticNode>,
    val nodeMap: Map<Int, SemanticNode>,
    val rowContainers: List<RowContainer>,
    val imeActive: Boolean,
    val imeBounds: Rect?,
    val structuralHash: String,
    val promptRepresentation: String,
    val annotatedScreenshotWebP: ByteArray? = null,
    val isModalDialog: Boolean = false,
    val timestamp: Long = System.currentTimeMillis()
) {
    val foregroundPackage: String get() = windowPackageName
    val interactiveNodes: List<SemanticNode> get() = nodes.filter { it.isInteractive }
    val isImeVisible: Boolean get() = imeActive

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PerceptionSnapshot) return false
        return structuralHash == other.structuralHash && timestamp == other.timestamp
    }

    override fun hashCode(): Int {
        var result = structuralHash.hashCode()
        result = 31 * result + timestamp.hashCode()
        return result
    }
}

data class StateCheckpoint(
    val id: Int,
    val goal: String,
    val status: String // "PENDING", "IN_PROGRESS", "DONE"
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("goal", goal)
        put("status", status)
    }

    companion object {
        fun fromJson(obj: JSONObject): StateCheckpoint {
            return StateCheckpoint(
                id = obj.optInt("id", 1),
                goal = obj.optString("goal", ""),
                status = obj.optString("status", "PENDING").uppercase()
            )
        }
    }
}

open class ActionStep(
    open val preCondition: String = "NONE",
    open val actionType: ActionType,
    open val targetId: Int? = null,
    open val xNorm: Float? = null,
    open val yNorm: Float? = null,
    open val text: String? = null,
    open val submitEnter: Boolean = false,
    open val scrollDirection: ScrollDirection? = null,
    open val appQuery: String? = null,
    open val systemPanel: SystemPanel? = null,
    open val navType: NavType? = null
) {
    class LaunchApp(val packageName: String) : ActionStep(
        actionType = ActionType.LAUNCH_APP,
        appQuery = packageName
    )

    class Tap(val id: Int) : ActionStep(
        actionType = ActionType.TAP,
        targetId = id
    )

    class TypeText(
        override val text: String,
        override val submitEnter: Boolean = false
    ) : ActionStep(
        actionType = ActionType.TYPE_TEXT,
        text = text,
        submitEnter = submitEnter
    )

    class Wait(val durationMs: Long) : ActionStep(
        actionType = ActionType.WAIT,
        targetId = durationMs.toInt()
    )

    object PressImeAction : ActionStep(
        actionType = ActionType.PRESS_IME_ACTION
    )

    fun copy(
        preCondition: String = this.preCondition,
        actionType: ActionType = this.actionType,
        targetId: Int? = this.targetId,
        xNorm: Float? = this.xNorm,
        yNorm: Float? = this.yNorm,
        text: String? = this.text,
        submitEnter: Boolean = this.submitEnter,
        scrollDirection: ScrollDirection? = this.scrollDirection,
        appQuery: String? = this.appQuery,
        systemPanel: SystemPanel? = this.systemPanel,
        navType: NavType? = this.navType
    ): ActionStep = ActionStep(
        preCondition, actionType, targetId, xNorm, yNorm, text, submitEnter, scrollDirection, appQuery, systemPanel, navType
    )

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ActionStep) return false
        return preCondition == other.preCondition &&
                actionType == other.actionType &&
                targetId == other.targetId &&
                xNorm == other.xNorm &&
                yNorm == other.yNorm &&
                text == other.text &&
                submitEnter == other.submitEnter &&
                scrollDirection == other.scrollDirection &&
                appQuery == other.appQuery &&
                systemPanel == other.systemPanel &&
                navType == other.navType
    }

    override fun hashCode(): Int {
        var result = preCondition.hashCode()
        result = 31 * result + actionType.hashCode()
        result = 31 * result + (targetId ?: 0)
        result = 31 * result + (xNorm?.hashCode() ?: 0)
        result = 31 * result + (yNorm?.hashCode() ?: 0)
        result = 31 * result + (text?.hashCode() ?: 0)
        result = 31 * result + submitEnter.hashCode()
        result = 31 * result + (scrollDirection?.hashCode() ?: 0)
        result = 31 * result + (appQuery?.hashCode() ?: 0)
        result = 31 * result + (systemPanel?.hashCode() ?: 0)
        result = 31 * result + (navType?.hashCode() ?: 0)
        return result
    }

    override fun toString(): String {
        return "ActionStep(actionType=$actionType, targetId=$targetId, text=$text, appQuery=$appQuery, submitEnter=$submitEnter)"
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("pre_condition", preCondition)
        put("action_type", actionType.name)
        put("target_id", targetId?.let { JSONObject.wrap(it) } ?: JSONObject.NULL)
        put("x_norm", xNorm?.toDouble()?.let { JSONObject.wrap(it) } ?: JSONObject.NULL)
        put("y_norm", yNorm?.toDouble()?.let { JSONObject.wrap(it) } ?: JSONObject.NULL)
        put("text", text ?: JSONObject.NULL)
        put("submit_enter", submitEnter)
        put("scroll_direction", scrollDirection?.name ?: JSONObject.NULL)
        put("app_query", appQuery ?: JSONObject.NULL)
        put("system_panel", systemPanel?.name ?: JSONObject.NULL)
        val nav = navType
        if (nav != null) {
            put("nav_type", nav.name)
        }
    }

    companion object {
        fun fromJson(obj: JSONObject): ActionStep {
            val preCond = obj.optString("pre_condition", "NONE").ifBlank { "NONE" }
            val rawType = obj.optString("action_type", "TAP").uppercase()
            val actionType = try {
                ActionType.valueOf(rawType)
            } catch (_: Exception) {
                ActionType.TAP
            }

            val targetId = if (obj.has("target_id") && !obj.isNull("target_id")) obj.optInt("target_id") else null
            val xNorm = if (obj.has("x_norm") && !obj.isNull("x_norm")) obj.optDouble("x_norm").toFloat() else null
            val yNorm = if (obj.has("y_norm") && !obj.isNull("y_norm")) obj.optDouble("y_norm").toFloat() else null
            val text = if (obj.has("text") && !obj.isNull("text")) obj.optString("text") else null
            val submitEnter = obj.optBoolean("submit_enter", false)

            val scrollDirection = if (obj.has("scroll_direction") && !obj.isNull("scroll_direction")) {
                try {
                    ScrollDirection.valueOf(obj.optString("scroll_direction").uppercase())
                } catch (_: Exception) {
                    null
                }
            } else null

            val appQuery = if (obj.has("app_query") && !obj.isNull("app_query")) {
                obj.optString("app_query")
            } else if (obj.has("app_name") && !obj.isNull("app_name")) {
                obj.optString("app_name")
            } else null

            val systemPanel = if (obj.has("system_panel") && !obj.isNull("system_panel")) {
                try {
                    SystemPanel.valueOf(obj.optString("system_panel").uppercase())
                } catch (_: Exception) {
                    null
                }
            } else if (obj.has("panel") && !obj.isNull("panel")) {
                try {
                    SystemPanel.valueOf(obj.optString("panel").uppercase())
                } catch (_: Exception) {
                    null
                }
            } else null

            val navType = if (obj.has("nav_type") && !obj.isNull("nav_type")) {
                try {
                    NavType.valueOf(obj.optString("nav_type").uppercase())
                } catch (_: Exception) {
                    null
                }
            } else if (actionType == ActionType.GLOBAL_NAV) {
                val candidate = text ?: systemPanel?.name ?: "BACK"
                try {
                    NavType.valueOf(candidate.uppercase())
                } catch (_: Exception) {
                    NavType.BACK
                }
            } else null

            return when (actionType) {
                ActionType.LAUNCH_APP -> LaunchApp(appQuery ?: text ?: "")
                ActionType.TAP -> if (targetId != null && xNorm == null && yNorm == null && preCond == "NONE") Tap(targetId) else ActionStep(preCond, actionType, targetId, xNorm, yNorm, text, submitEnter, scrollDirection, appQuery, systemPanel, navType)
                ActionType.TYPE_TEXT -> if (text != null && targetId == null && preCond == "NONE") TypeText(text, submitEnter) else ActionStep(preCond, actionType, targetId, xNorm, yNorm, text, submitEnter, scrollDirection, appQuery, systemPanel, navType)
                ActionType.WAIT -> Wait(targetId?.toLong() ?: 300L)
                ActionType.PRESS_IME_ACTION -> PressImeAction
                else -> ActionStep(
                    preCondition = preCond,
                    actionType = actionType,
                    targetId = targetId,
                    xNorm = xNorm,
                    yNorm = yNorm,
                    text = text,
                    submitEnter = submitEnter,
                    scrollDirection = scrollDirection,
                    appQuery = appQuery,
                    systemPanel = systemPanel,
                    navType = navType
                )
            }
        }
    }
}

data class AgentDecision(
    val checkpoints: List<StateCheckpoint>,
    val scratchpad: String,
    val taskStatus: TaskStatus,
    val statusReason: String,
    val requestScreenshot: Boolean,
    val actionChain: List<ActionStep>
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("checkpoints", JSONArray().apply { checkpoints.forEach { put(it.toJson()) } })
        put("scratchpad", scratchpad)
        put("task_status", taskStatus.name)
        put("status_reason", statusReason)
        put("request_screenshot", requestScreenshot)
        put("action_chain", JSONArray().apply { actionChain.forEach { put(it.toJson()) } })
    }

    companion object {
        fun fromJson(rawJson: String): AgentDecision {
            val clean = extractJsonBlock(rawJson)
            val obj = JSONObject(clean)

            val checkpoints = mutableListOf<StateCheckpoint>()
            val cpArray = obj.optJSONArray("checkpoints")
            if (cpArray != null) {
                for (i in 0 until cpArray.length()) {
                    val item = cpArray.optJSONObject(i) ?: continue
                    checkpoints.add(StateCheckpoint.fromJson(item))
                }
            }

            val scratchpad = obj.optString("scratchpad", "")
            val rawStatus = obj.optString("task_status", "IN_PROGRESS").uppercase()
            val taskStatus = when (rawStatus) {
                "COMPLETE", "DONE", "FINISHED", "SUCCESS" -> TaskStatus.COMPLETE
                "FAILED", "FAIL", "IMPOSSIBLE", "ABORT" -> TaskStatus.FAILED
                else -> TaskStatus.IN_PROGRESS
            }

            val statusReason = obj.optString("status_reason", "")
            val requestScreenshot = obj.optBoolean("request_screenshot", false)

            val actionChain = mutableListOf<ActionStep>()
            val actionArray = obj.optJSONArray("action_chain")
            if (actionArray != null) {
                for (i in 0 until actionArray.length()) {
                    val item = actionArray.optJSONObject(i) ?: continue
                    actionChain.add(ActionStep.fromJson(item))
                }
            }

            return AgentDecision(
                checkpoints = checkpoints,
                scratchpad = scratchpad,
                taskStatus = taskStatus,
                statusReason = statusReason,
                requestScreenshot = requestScreenshot,
                actionChain = actionChain
            )
        }

        private fun extractJsonBlock(input: String): String {
            val trimmed = input.trim()
            if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
                return trimmed
            }
            val match = Regex("""```(?:json)?\s*([\s\S]*?)\s*```""").find(input)
            if (match != null) {
                return match.groupValues[1].trim()
            }
            val firstBrace = input.indexOf('{')
            val lastBrace = input.lastIndexOf('}')
            if (firstBrace != -1 && lastBrace > firstBrace) {
                return input.substring(firstBrace, lastBrace + 1)
            }
            return input
        }
    }
}

enum class AgentGear(val modelId: String, val thinkingBudget: Int) {
    FAST_LITE("gemini-3.5-flash-lite", 0),
    SMART_FLASH("gemini-3.5-flash", 128)
}

fun selectGear(
    turnIndex: Int,
    hasScreenshot: Boolean,
    readabilityScore: Float,
    lastActionFailed: Boolean,
    isFinalVerificationCandidate: Boolean
): AgentGear {
    return if (
        turnIndex == 0 ||
        hasScreenshot ||
        readabilityScore < 0.75f ||
        lastActionFailed ||
        isFinalVerificationCandidate
    ) {
        AgentGear.SMART_FLASH
    } else {
        AgentGear.FAST_LITE
    }
}

