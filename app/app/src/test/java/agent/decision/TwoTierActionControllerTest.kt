package agent.decision

import agent.model.NavType
import agent.model.PerceptionSnapshot
import agent.model.ScrollDirection
import agent.model.SemanticNode
import android.graphics.Rect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TwoTierActionControllerTest {

    private class FakeDecisionEngine(
        private val onChoose: (state: String, question: String, options: List<DecisionOption>, image: ByteArray?) -> ChoiceResult,
        private val onCheck: (state: String, question: String, image: ByteArray?) -> Float = { _, _, _ -> 0.1f }
    ) : DecisionEngine {
        override val modelSpec = DecisionModelSpec.D1_2B
        override val capabilities = DecisionEngineCapabilities(
            supportsVision = true,
            supportsSystemOneNative = true,
            supportsReadoutHead = false
        )
        var cancelled = false

        override suspend fun choose(
            state: String,
            question: String,
            options: List<DecisionOption>,
            image: ByteArray?
        ): ChoiceResult = onChoose(state, question, options, image)

        override suspend fun check(state: String, question: String, image: ByteArray?): Float =
            onCheck(state, question, image)

        override fun cancel() {
            cancelled = true
        }

        override fun close() {}
    }

    private fun makeSnapshot(nodes: List<SemanticNode>, hash: String = "h1"): PerceptionSnapshot {
        return PerceptionSnapshot(
            windowPackageName = "com.example.app",
            windowTitle = "Example",
            readabilityScore = 1.0f,
            totalInteractiveNodes = nodes.size,
            labeledInteractiveNodes = nodes.size,
            nodes = nodes,
            nodeMap = nodes.associateBy { it.id },
            rowContainers = emptyList(),
            imeActive = false,
            imeBounds = null,
            structuralHash = hash,
            promptRepresentation = ""
        )
    }

    private fun makeNode(id: Int, label: String, scrollable: Boolean = false): SemanticNode = SemanticNode(
        id = id,
        rawNode = null,
        resId = "id_$id",
        className = "android.widget.Button",
        text = label,
        contentDescription = null,
        bounds = Rect(10, id * 60, 210, id * 60 + 50),
        isClickable = true,
        isEditable = false,
        isCheckable = false,
        isChecked = false,
        isScrollable = scrollable,
        isEnabled = true,
        isFocused = false,
        packageName = "com.example.app"
    )

    @Test
    fun `tier1 tap then done executes without screenshots and emits telemetry`() = runTest {
        val node1 = makeNode(101, "Clock")
        var stepIdx = 0
        var tappedId: Int? = null
        val telemetryList = mutableListOf<StepTelemetry>()
        var finishedSuccess = false

        val engine = FakeDecisionEngine(
            onChoose = { _, question, options, _ ->
                if (question.contains("next action")) {
                    stepIdx++
                    if (stepIdx == 1) ChoiceResult("TAP_ELEMENT", 0.92f, mapOf("TAP_ELEMENT" to 0.92f))
                    else ChoiceResult("DONE", 0.95f, mapOf("DONE" to 0.95f))
                } else {
                    ChoiceResult(options.first().id, 0.90f, mapOf(options.first().id to 0.90f))
                }
            }
        )

        val controller = TwoTierActionController(
            decisionEngine = engine,
            confidenceThreshold = 0.75f,
            snapshotProvider = { makeSnapshot(listOf(node1), hash = "h$stepIdx") },
            screenshotProvider = { error("Should not capture screenshot by default") },
            tapExecutor = { id, _, _, _ -> tappedId = id; true },
            scrollExecutor = { _, _, _ -> true },
            navExecutor = { true },
            settleWaiter = { true },
            system2Bridge = { _, _, _, _, _ -> System2BridgeResult.Continue() },
            confirmationGate = { ConfirmationOutcome.CONFIRM }
        )

        controller.run(
            userGoal = "Open Clock",
            onLog = { _, _, _ -> },
            onStatusUpdate = {},
            onTelemetry = { telemetryList.add(it) },
            onFinished = { _, ok -> finishedSuccess = ok }
        )

        assertTrue(finishedSuccess)
        assertEquals(101, tappedId)
        assertEquals(2, telemetryList.size)
        assertFalse(telemetryList[0].screenshotTaken)
        assertEquals("TAP_ELEMENT", telemetryList[0].tier1Choice)
        assertEquals("NODE_101", telemetryList[0].tier2Choice)
        assertEquals("DONE", telemetryList[1].tier1Choice)
    }

    @Test
    fun `low confidence triggers lazy screenshot then defers to system 2 if still below threshold`() = runTest {
        val node1 = makeNode(1, "Ambiguous")
        var screenshotCalls = 0
        var system2Called = false
        val telemetryList = mutableListOf<StepTelemetry>()

        val engine = FakeDecisionEngine(
            onChoose = { _, _, _, _ ->
                ChoiceResult("TAP_ELEMENT", 0.40f, mapOf("TAP_ELEMENT" to 0.40f))
            }
        )

        val controller = TwoTierActionController(
            decisionEngine = engine,
            confidenceThreshold = 0.75f,
            snapshotProvider = { makeSnapshot(listOf(node1)) },
            screenshotProvider = { screenshotCalls++; byteArrayOf(1, 2, 3) },
            tapExecutor = { _, _, _, _ -> error("Should not tap blindly on low confidence") },
            scrollExecutor = { _, _, _ -> true },
            navExecutor = { true },
            settleWaiter = { true },
            system2Bridge = { _, _, _, _, shot ->
                system2Called = true
                assertTrue(shot != null && shot.isNotEmpty())
                System2BridgeResult.Finished("Handled by System 2", true)
            },
            confirmationGate = { ConfirmationOutcome.CONFIRM }
        )

        var ok = false
        controller.run(
            userGoal = "Reply to message",
            onLog = { _, _, _ -> },
            onStatusUpdate = {},
            onTelemetry = { telemetryList.add(it) },
            onFinished = { _, success -> ok = success }
        )

        assertTrue(ok)
        assertEquals(1, screenshotCalls)
        assertTrue(system2Called)
        assertTrue(telemetryList.single().deferredToSystem2)
        assertTrue(telemetryList.single().screenshotTaken)
    }

    @Test
    fun `safety gate cancels destructive action when user declines`() = runTest {
        val sendNode = makeNode(55, "Send")
        var tapped = false
        var gatePrompted = false

        val engine = FakeDecisionEngine(
            onChoose = { _, question, options, _ ->
                if (question.contains("next action")) {
                    ChoiceResult("TAP_ELEMENT", 0.90f, mapOf("TAP_ELEMENT" to 0.90f))
                } else {
                    ChoiceResult("NODE_55", 0.91f, mapOf("NODE_55" to 0.91f))
                }
            },
            onCheck = { _, _, _ -> 0.88f }
        )

        val controller = TwoTierActionController(
            decisionEngine = engine,
            confidenceThreshold = 0.75f,
            snapshotProvider = { makeSnapshot(listOf(sendNode)) },
            screenshotProvider = { null },
            tapExecutor = { _, _, _, _ -> tapped = true; true },
            scrollExecutor = { _, _, _ -> true },
            navExecutor = { true },
            settleWaiter = { true },
            system2Bridge = { _, _, _, _, _ -> System2BridgeResult.Continue() },
            confirmationGate = {
                gatePrompted = true
                ConfirmationOutcome.CANCEL
            }
        )

        var success = true
        controller.run(
            userGoal = "Send message",
            onLog = { _, _, _ -> },
            onStatusUpdate = {},
            onFinished = { _, ok -> success = ok }
        )

        assertTrue(gatePrompted)
        assertFalse(tapped)
        assertFalse(success)
    }

    @Test
    fun `tap different element filters out lastAttemptedNodeId`() = runTest {
        val n1 = makeNode(1, "First")
        val n2 = makeNode(2, "Second")
        var step = 0
        val tappedIds = mutableListOf<Int?>()

        val engine = FakeDecisionEngine(
            onChoose = { _, question, options, _ ->
                if (question.contains("next action")) {
                    step++
                    when (step) {
                        1 -> ChoiceResult("TAP_ELEMENT", 0.9f, mapOf("TAP_ELEMENT" to 0.9f))
                        2 -> ChoiceResult("TAP_DIFFERENT_ELEMENT", 0.9f, mapOf("TAP_DIFFERENT_ELEMENT" to 0.9f))
                        else -> ChoiceResult("DONE", 0.95f, mapOf("DONE" to 0.95f))
                    }
                } else {
                    if (step == 2) {
                        assertFalse(options.any { it.id == "NODE_1" })
                    }
                    ChoiceResult(options.first().id, 0.9f, mapOf(options.first().id to 0.9f))
                }
            }
        )

        val controller = TwoTierActionController(
            decisionEngine = engine,
            confidenceThreshold = 0.75f,
            snapshotProvider = { makeSnapshot(listOf(n1, n2)) },
            screenshotProvider = { null },
            tapExecutor = { id, _, _, _ -> tappedIds.add(id); true },
            scrollExecutor = { _, _, _ -> true },
            navExecutor = { true },
            settleWaiter = { true },
            system2Bridge = { _, _, _, _, _ -> System2BridgeResult.Continue() },
            confirmationGate = { ConfirmationOutcome.CONFIRM }
        )

        controller.run("Test retry", { _, _, _ -> }, {}, onFinished = { _, _ -> })
        assertEquals(listOf(1, 2), tappedIds)
    }

    @Test
    fun `bargeIn aborts loop cleanly`() = runTest {
        val n1 = makeNode(1, "Item")
        lateinit var controller: TwoTierActionController
        val engine = FakeDecisionEngine(
            onChoose = { _, _, _, _ ->
                controller.bargeIn()
                ChoiceResult("TAP_ELEMENT", 0.9f, mapOf("TAP_ELEMENT" to 0.9f))
            }
        )
        controller = TwoTierActionController(
            decisionEngine = engine,
            snapshotProvider = { makeSnapshot(listOf(n1)) },
            screenshotProvider = { null },
            tapExecutor = { _, _, _, _ -> true },
            scrollExecutor = { _, _, _ -> true },
            navExecutor = { true },
            settleWaiter = { true },
            system2Bridge = { _, _, _, _, _ -> System2BridgeResult.Continue() },
            confirmationGate = { ConfirmationOutcome.CONFIRM }
        )

        var threwCancel = false
        try {
            controller.run("Open", { _, _, _ -> }, {}, onFinished = { _, _ -> })
        } catch (_: CancellationException) {
            threwCancel = true
        }
        assertTrue(threwCancel)
        assertTrue(engine.cancelled)
    }
}
