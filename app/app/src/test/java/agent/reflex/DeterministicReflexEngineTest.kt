package agent.reflex

import agent.model.*
import android.graphics.Rect
import org.junit.Assert.*
import org.junit.Test

class DeterministicReflexEngineTest {

    private val engine = DeterministicReflexEngine()

    private fun createSnapshot(
        pkg: String = "com.google.android.deskclock",
        title: String = "Clock",
        interactiveNodes: List<SemanticNode> = emptyList(),
        isModal: Boolean = false,
        imeActive: Boolean = false
    ): PerceptionSnapshot {
        return PerceptionSnapshot(
            windowPackageName = pkg,
            windowTitle = title,
            readabilityScore = 1.0f,
            totalInteractiveNodes = interactiveNodes.size,
            labeledInteractiveNodes = interactiveNodes.size,
            nodes = interactiveNodes,
            nodeMap = interactiveNodes.associateBy { it.id },
            rowContainers = emptyList(),
            imeActive = imeActive,
            imeBounds = if (imeActive) Rect(0, 500, 1080, 1000) else null,
            structuralHash = "dummy_hash",
            promptRepresentation = "Dummy Prompt Tree",
            isModalDialog = isModal
        )
    }

    private fun createNode(
        id: Int,
        text: String? = null,
        desc: String? = null,
        resId: String? = null,
        isClickable: Boolean = true
    ): SemanticNode {
        return SemanticNode(
            id = id,
            resId = resId,
            className = "android.widget.Button",
            text = text,
            contentDescription = desc,
            bounds = Rect(10, 10, 100, 100),
            isClickable = isClickable,
            isEditable = false,
            isCheckable = false,
            isChecked = false,
            isScrollable = false,
            isEnabled = true,
            isFocused = false,
            packageName = "com.example.app"
        )
    }

    @Test
    fun testReflex1_appLaunchSettleGuard_triggersOnSystemUi() {
        val snapshot = createSnapshot(pkg = "com.android.systemui", interactiveNodes = emptyList())
        val lastAction = ActionStep.LaunchApp("com.instagram.android")
        val result = engine.evaluate(snapshot, null, lastAction)

        assertTrue(result is ReflexResult.ExecuteImmediately)
        val exec = result as ReflexResult.ExecuteImmediately
        assertEquals(ActionType.WAIT, exec.action.actionType)
        assertTrue(exec.reason.contains("App launch in transit"))
    }

    @Test
    fun testReflex1_appLaunchSettleGuard_triggersOnEmptyNodes() {
        val snapshot = createSnapshot(pkg = "com.instagram.android", interactiveNodes = emptyList())
        val lastAction = ActionStep.LaunchApp("com.instagram.android")
        val result = engine.evaluate(snapshot, null, lastAction)

        assertTrue(result is ReflexResult.ExecuteImmediately)
        val exec = result as ReflexResult.ExecuteImmediately
        assertEquals(ActionType.WAIT, exec.action.actionType)
    }

    @Test
    fun testReflex2_escapeDetailViewToInbox() {
        val backNode = createNode(id = 42, desc = "Navigate up")
        val snapshot = createSnapshot(
            pkg = "com.google.android.apps.messaging",
            interactiveNodes = listOf(backNode)
        )
        val checkpoint = StateCheckpoint(id = 1, goal = "Open conversation list / inbox", status = "IN_PROGRESS")
        val result = engine.evaluate(snapshot, checkpoint, null)

        assertTrue(result is ReflexResult.ExecuteImmediately)
        val exec = result as ReflexResult.ExecuteImmediately
        assertEquals(ActionType.TAP, exec.action.actionType)
        assertEquals(42, exec.action.targetId)
    }

    @Test
    fun testReflex3_confirmModalDeleteDialog() {
        val okNode = createNode(id = 10, text = "Delete")
        val cancelNode = createNode(id = 11, text = "Cancel")
        val snapshot = createSnapshot(
            interactiveNodes = listOf(okNode, cancelNode),
            isModal = true
        )
        val checkpoint = StateCheckpoint(id = 2, goal = "delete 2 of my earliest inactive alarms", status = "IN_PROGRESS")
        val result = engine.evaluate(snapshot, checkpoint, null)

        assertTrue(result is ReflexResult.ExecuteImmediately)
        val exec = result as ReflexResult.ExecuteImmediately
        assertEquals(ActionType.TAP, exec.action.actionType)
        assertEquals(10, exec.action.targetId)
    }

    @Test
    fun testReflex3_confirmModalForceStopDialog() {
        val okNode = createNode(id = 7, text = "OK")
        val snapshot = createSnapshot(
            interactiveNodes = listOf(okNode),
            isModal = true
        )
        val checkpoint = StateCheckpoint(id = 2, goal = "Trigger Force stop and confirm the modal dialog", status = "IN_PROGRESS")
        val result = engine.evaluate(snapshot, checkpoint, null)

        assertTrue(result is ReflexResult.ExecuteImmediately)
        val exec = result as ReflexResult.ExecuteImmediately
        assertEquals(ActionType.TAP, exec.action.actionType)
        assertEquals(7, exec.action.targetId)
    }

    @Test
    fun testReflex4_searchBoxSubmit() {
        val snapshot = createSnapshot(imeActive = true)
        val lastAction = ActionStep.TypeText("josh", submitEnter = true)
        val result = engine.evaluate(snapshot, null, lastAction)

        assertTrue(result is ReflexResult.ExecuteImmediately)
        val exec = result as ReflexResult.ExecuteImmediately
        assertEquals(ActionType.PRESS_IME_ACTION, exec.action.actionType)
    }

    @Test
    fun testDeferToBrain_whenNoReflexMatches() {
        val node = createNode(id = 5, text = "Search")
        val snapshot = createSnapshot(interactiveNodes = listOf(node))
        val checkpoint = StateCheckpoint(id = 1, goal = "Find josh", status = "IN_PROGRESS")
        val result = engine.evaluate(snapshot, checkpoint, null)

        assertEquals(ReflexResult.DeferToBrain, result)
    }
}
