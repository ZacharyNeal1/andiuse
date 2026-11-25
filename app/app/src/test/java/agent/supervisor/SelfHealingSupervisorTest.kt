package agent.supervisor

import agent.model.*
import android.graphics.Rect
import org.junit.Assert.*
import org.junit.Test

class SelfHealingSupervisorTest {

    @Test
    fun testAntiHallucinationOnMultiStepChains() {
        val supervisor = SelfHealingSupervisor()

        val multiStepComplete = AgentDecision(
            checkpoints = listOf(StateCheckpoint(1, "Goal", "DONE")),
            scratchpad = "Done",
            taskStatus = TaskStatus.COMPLETE,
            statusReason = "Claiming complete prematurely in chain",
            requestScreenshot = false,
            actionChain = listOf(
                ActionStep(actionType = ActionType.TAP, targetId = 1),
                ActionStep(actionType = ActionType.TYPE_TEXT, targetId = 2, text = "test")
            )
        )

        val validated = supervisor.validateDecision(multiStepComplete)
        // Must reject COMPLETE on multi-step chains
        assertEquals(TaskStatus.IN_PROGRESS, validated.taskStatus)
        assertEquals(2, validated.actionChain.size)

        // Single-step completion must be preserved
        val singleStepComplete = multiStepComplete.copy(
            actionChain = listOf(ActionStep(actionType = ActionType.TAP, targetId = 1))
        )
        val validatedSingle = supervisor.validateDecision(singleStepComplete)
        assertEquals(TaskStatus.COMPLETE, validatedSingle.taskStatus)
    }

    @Test
    fun testActionChainLengthBoundedToTwo() {
        val supervisor = SelfHealingSupervisor()

        val longChain = AgentDecision(
            checkpoints = emptyList(),
            scratchpad = "Long chain",
            taskStatus = TaskStatus.IN_PROGRESS,
            statusReason = "Executing",
            requestScreenshot = false,
            actionChain = listOf(
                ActionStep(actionType = ActionType.TAP, targetId = 1),
                ActionStep(actionType = ActionType.TYPE_TEXT, targetId = 2, text = "a"),
                ActionStep(actionType = ActionType.TAP, targetId = 3),
                ActionStep(actionType = ActionType.TAP, targetId = 4)
            )
        )

        val validated = supervisor.validateDecision(longChain)
        assertEquals(2, validated.actionChain.size)
        assertEquals(1, validated.actionChain[0].targetId)
        assertEquals(2, validated.actionChain[1].targetId)
    }

    @Test
    fun testDeadNodeBlacklisting() {
        val supervisor = SelfHealingSupervisor()

        val nodeSignature = "btn_submit:android.widget.Button:5,10,15,12"
        val preHash = "hash12345"

        // Create a dummy SemanticNode mock/stub by wrapping a dummy signature test
        assertFalse(supervisor.isDeadNode(preHash, createDummyNode(nodeSignature)))

        val node = createDummyNode(nodeSignature)
        supervisor.recordDeadNode(preHash, node)

        // Same preHash and signature should be marked dead
        assertTrue(supervisor.isDeadNode(preHash, node))

        // Different hash should not be dead
        assertFalse(supervisor.isDeadNode("differentHash", node))

        // Different signature should not be dead
        val otherNode = createDummyNode("other_id:android.widget.TextView:0,0,5,5")
        assertFalse(supervisor.isDeadNode(preHash, otherNode))

        // After clear, no longer dead
        supervisor.clear()
        assertFalse(supervisor.isDeadNode(preHash, node))
    }

    private fun createDummyNode(sig: String): SemanticNode {
        val parts = sig.split(":")
        val resId = parts.getOrNull(0)
        val className = parts.getOrNull(1)
        val coords = parts.getOrNull(2)?.split(",") ?: listOf("0", "0", "0", "0")
        val left = coords.getOrElse(0) { "0" }.toInt() * 20
        val top = coords.getOrElse(1) { "0" }.toInt() * 20
        val right = coords.getOrElse(2) { "0" }.toInt() * 20
        val bottom = coords.getOrElse(3) { "0" }.toInt() * 20

        val bounds = Rect()
        bounds.left = left
        bounds.top = top
        bounds.right = right
        bounds.bottom = bottom
        // For testing signature without needing live AccessibilityNodeInfo:
        // SemanticNode signature is "${resId.orEmpty()}:${className.orEmpty()}:${bounds.left / 20},${bounds.top / 20},${bounds.right / 20},${bounds.bottom / 20}"
        return SemanticNode(
            id = 1,
            rawNode = null,
            resId = resId,
            className = className,
            text = "Button",
            contentDescription = null,
            bounds = bounds,
            isClickable = true,
            isEditable = false,
            isCheckable = false,
            isChecked = false,
            isScrollable = false,
            isEnabled = true,
            isFocused = false,
            packageName = "com.test"
        )
    }
}
