package agent.supervisor

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import agent.model.ActionStep
import agent.model.ActionType
import agent.model.AgentDecision
import agent.model.PerceptionSnapshot
import agent.model.SemanticNode
import agent.model.TaskStatus

class SelfHealingSupervisor {

    private val deadNodes = mutableSetOf<String>()

    fun recordDeadNode(preHash: String, node: SemanticNode) {
        val key = "$preHash:${node.signature}"
        deadNodes.add(key)
    }

    fun isDeadNode(currentHash: String, node: SemanticNode): Boolean {
        val key = "$currentHash:${node.signature}"
        return key in deadNodes
    }

    fun clear() {
        deadNodes.clear()
    }

    fun verifyPrecondition(
        preCondition: String,
        service: AccessibilityService,
        snapshot: PerceptionSnapshot
    ): Boolean {
        val cond = preCondition.trim().uppercase()
        return when (cond) {
            "NONE", "" -> true
            "FOCUSED_EDITABLE" -> {
                val focused = try {
                    service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                } catch (_: Exception) {
                    null
                }
                if (focused != null && focused.isEditable) {
                    return true
                }
                snapshot.nodes.any { it.isFocused && it.isEditable }
            }
            "KEYBOARD_VISIBLE" -> {
                if (snapshot.imeActive) return true
                try {
                    service.windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
                } catch (_: Exception) {
                    false
                }
            }
            else -> true
        }
    }

    fun validateDecision(
        decision: AgentDecision,
        step: Int = 1,
        totalActionsExecuted: Int = 0,
        hasInteracted: Boolean = false,
        userGoal: String = "",
        currentPackage: String = "",
        hasInteractiveElements: Boolean = false,
        lastExecutedAction: ActionStep? = null,
        validNodeIds: Set<Int> = emptySet(),
        deletionsCompleted: Int = 0,
        hasSentText: Boolean = false
    ): AgentDecision {
        var actions = decision.actionChain
        // Micro-chaining rule: at most 2 actions
        if (actions.size > 2) {
            actions = actions.take(2)
        }

        var status = decision.taskStatus
        // Strict anti-hallucination rule: reject COMPLETE or FAILED emitted on multi-step chains
        if (actions.size > 1 && status != TaskStatus.IN_PROGRESS) {
            status = TaskStatus.IN_PROGRESS
        }

        // Anti-hallucination rule 1: reject premature COMPLETE on step 1 if no actions have ever been executed
        if (step == 1 && totalActionsExecuted == 0 && status == TaskStatus.COMPLETE && actions.isEmpty()) {
            return decision.copy(
                taskStatus = TaskStatus.IN_PROGRESS,
                statusReason = "Premature finish rejected (no actions executed yet). Execute an action on screen first!",
                actionChain = emptyList()
            )
        }

        // Anti-hallucination rule 2: reject premature COMPLETE if goal requires modification but no interactive UI action has occurred
        val isActionGoal = listOf("delete", "remove", "clear", "text", "send", "type", "set", "turn", "disable", "enable")
            .any { userGoal.contains(it, ignoreCase = true) }
        if (!hasInteracted && isActionGoal && status == TaskStatus.COMPLETE && actions.isEmpty()) {
            return decision.copy(
                taskStatus = TaskStatus.IN_PROGRESS,
                statusReason = "Premature finish rejected (action goal requires UI changes, but no actions executed yet). Execute an action on screen first!",
                actionChain = emptyList()
            )
        }

        // Anti-hallucination rule 2a: verify deletion goal has actually completed required deletions
        val isDeleteGoal = userGoal.contains("delete", ignoreCase = true) || userGoal.contains("remove", ignoreCase = true)
        if (isDeleteGoal && status == TaskStatus.COMPLETE && actions.isEmpty()) {
            val targetDeletions = if (Regex("""\b(?:2|two)\b""", RegexOption.IGNORE_CASE).containsMatchIn(userGoal)) 2 else 1
            if (deletionsCompleted < targetDeletions) {
                return decision.copy(
                    taskStatus = TaskStatus.IN_PROGRESS,
                    statusReason = "Premature finish rejected ($deletionsCompleted of $targetDeletions deletions executed). Expand the next target item and tap Delete!",
                    actionChain = emptyList()
                )
            }
        }

        // Anti-hallucination rule 2b: verify text/message goal has actually typed or sent text
        val isTextGoal = userGoal.contains("text ", ignoreCase = true) || userGoal.contains("send ", ignoreCase = true)
        if (isTextGoal && status == TaskStatus.COMPLETE && actions.isEmpty() && !hasSentText) {
            return decision.copy(
                taskStatus = TaskStatus.IN_PROGRESS,
                statusReason = "Premature finish rejected (message text has not been typed/sent yet). Locate the recipient, type the message, and send!",
                actionChain = emptyList()
            )
        }

        // Anti-loop rule 3: suppress LAUNCH_APP if current app already matches user goal or app is already in foreground
        var suppressedLaunchReason: String? = null
        if (hasInteractiveElements && actions.size == 1 && actions[0].actionType == ActionType.LAUNCH_APP) {
            val query = actions[0].appQuery?.trim()?.lowercase().orEmpty()
            val curPkg = currentPackage.lowercase()
            val isAlreadyOpen = when {
                userGoal.contains("alarm", ignoreCase = true) && curPkg.contains("deskclock") -> true
                userGoal.contains("clock", ignoreCase = true) && curPkg.contains("deskclock") -> true
                userGoal.contains("message", ignoreCase = true) && curPkg.contains("messaging") -> true
                userGoal.contains("instagram", ignoreCase = true) && curPkg.contains("instagram") -> true
                query == "clock" && curPkg.contains("deskclock") -> true
                query == "messages" && curPkg.contains("messaging") -> true
                query == "instagram" && curPkg.contains("instagram") -> true
                query.isNotBlank() && curPkg.contains(query) -> true
                else -> false
            }
            if (isAlreadyOpen) {
                suppressedLaunchReason = "launch_app(\"${actions[0].appQuery ?: query}\") skipped (matching app already in foreground)"
                actions = emptyList()
            }
        }

        // Anti-loop rule 4: suppress immediate consecutive duplicate tap on the exact same node
        if (actions.size == 1 && actions[0].actionType == ActionType.TAP && actions[0].targetId != null) {
            val lastTap = lastExecutedAction
            if (lastTap != null && lastTap.actionType == ActionType.TAP && lastTap.targetId == actions[0].targetId) {
                suppressedLaunchReason = "tap(ID: ${actions[0].targetId}) skipped (repeated consecutive tap on same element)"
                actions = emptyList()
            }
        }

        // Anti-hallucination rule 5: reject actions targeting node IDs that do not exist on the current screen
        if (validNodeIds.isNotEmpty() && actions.isNotEmpty()) {
            val invalidAction = actions.firstOrNull { act ->
                (act.actionType == ActionType.TAP || act.actionType == ActionType.TYPE_TEXT) &&
                act.targetId != null && act.targetId !in validNodeIds
            }
            if (invalidAction != null) {
                suppressedLaunchReason = "tap(ID: ${invalidAction.targetId}) skipped (Node ID ${invalidAction.targetId} does not exist on screen)"
                actions = emptyList()
            }
        }

        return decision.copy(
            taskStatus = status,
            statusReason = suppressedLaunchReason ?: decision.statusReason,
            actionChain = actions
        )
    }
}
