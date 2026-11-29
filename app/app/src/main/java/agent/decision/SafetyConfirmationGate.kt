package agent.decision

import agent.model.SemanticNode

enum class ConfirmationOutcome {
    CONFIRM,
    EDIT,
    CANCEL
}

data class SafetyCheckRequest(
    val actionDescription: String,
    val targetLabel: String,
    val riskProbability: Float
)

/**
 * Bridge to the app's voice/UI confirmation gate (Confirm / Edit / Cancel)
 * for destructive or external actions (Send, Share, Delete, Pay, Call, Permissions).
 */
fun interface ActionConfirmationGate {
    suspend fun requestConfirmation(request: SafetyCheckRequest): ConfirmationOutcome
}

object SafetyActionDetector {
    private val destructiveKeywords = listOf(
        "send", "share", "delete", "remove", "erase", "clear all",
        "pay", "purchase", "buy", "checkout", "transfer", "confirm order",
        "call", "dial", "allow", "grant", "uninstall", "reset", "force stop"
    )

    fun isPotentiallyDestructiveOrExternal(
        node: SemanticNode?,
        subGoal: String
    ): Boolean {
        val label = node?.effectiveLabel?.lowercase().orEmpty()
        val resId = node?.resId?.lowercase().orEmpty()
        if (label.isBlank() && resId.isBlank()) return false
        return destructiveKeywords.any { kw ->
            label.contains(kw) || resId.contains(kw.replace(" ", "_"))
        }
    }
}
