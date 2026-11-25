package agent.brain

import agent.model.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class LocalGemmaLlmClientTest {

    @After
    fun tearDown() {
        IntentEnricherModule.reset()
    }

    @Test
    fun testParseFinishTool() {
        val outputWithSummary = "finish(summary: \"Morning alarm deleted\")"
        val decision = LocalGemmaLlmClient.parseResponse(outputWithSummary)
        assertEquals(TaskStatus.COMPLETE, decision.taskStatus)
        assertEquals("Morning alarm deleted", decision.statusReason)
        assertTrue(decision.actionChain.isEmpty())

        val outputPositional = "finish(\"Task finished\")"
        val decisionPos = LocalGemmaLlmClient.parseResponse(outputPositional)
        assertEquals(TaskStatus.COMPLETE, decisionPos.taskStatus)
        assertEquals("Task finished", decisionPos.statusReason)
    }

    @Test
    fun testParseTapTool() {
        val output = "tap(node_id: 42)"
        val decision = LocalGemmaLlmClient.parseResponse(output)
        assertEquals(TaskStatus.IN_PROGRESS, decision.taskStatus)
        assertEquals(1, decision.actionChain.size)
        val step = decision.actionChain[0]
        assertEquals(ActionType.TAP, step.actionType)
        assertEquals(42, step.targetId)

        val outputPositional = "tap(99)"
        val decisionPos = LocalGemmaLlmClient.parseResponse(outputPositional)
        assertEquals(1, decisionPos.actionChain.size)
        assertEquals(99, decisionPos.actionChain[0].targetId)
    }

    @Test
    fun testParseTypeTextTool() {
        val output = "type_text(node_id: 15, text: \"hello world\", submit: true)"
        val decision = LocalGemmaLlmClient.parseResponse(output)
        assertEquals(TaskStatus.IN_PROGRESS, decision.taskStatus)
        assertEquals(1, decision.actionChain.size)
        val step = decision.actionChain[0]
        assertEquals(ActionType.TYPE_TEXT, step.actionType)
        assertEquals(15, step.targetId)
        assertEquals("hello world", step.text)
        assertTrue(step.submitEnter)
    }

    @Test
    fun testParseScrollTool() {
        val outputDown = "scroll(direction: \"DOWN\")"
        val decisionDown = LocalGemmaLlmClient.parseResponse(outputDown)
        assertEquals(1, decisionDown.actionChain.size)
        assertEquals(ActionType.SCROLL, decisionDown.actionChain[0].actionType)
        assertEquals(ScrollDirection.DOWN, decisionDown.actionChain[0].scrollDirection)

        val outputUp = "scroll(direction: \"UP\")"
        val decisionUp = LocalGemmaLlmClient.parseResponse(outputUp)
        assertEquals(ScrollDirection.UP, decisionUp.actionChain[0].scrollDirection)
    }

    @Test
    fun testParseGlobalNavTool() {
        val output = "global_nav(action: \"BACK\")"
        val decision = LocalGemmaLlmClient.parseResponse(output)
        assertEquals(1, decision.actionChain.size)
        assertEquals(ActionType.GLOBAL_NAV, decision.actionChain[0].actionType)
        assertEquals(NavType.BACK, decision.actionChain[0].navType)

        val outputHome = "global_nav(action: \"HOME\")"
        val decisionHome = LocalGemmaLlmClient.parseResponse(outputHome)
        assertEquals(NavType.HOME, decisionHome.actionChain[0].navType)
    }

    @Test
    fun testParseLaunchAppTool() {
        val output = "launch_app(app_name: \"Clock\")"
        val decision = LocalGemmaLlmClient.parseResponse(output)
        assertEquals(1, decision.actionChain.size)
        assertEquals(ActionType.LAUNCH_APP, decision.actionChain[0].actionType)
        assertEquals("Clock", decision.actionChain[0].appQuery)
    }

    @Test
    fun testParseMultipleToolCalls() {
        val multiTurn = """
            tap(node_id: 12)
            type_text(node_id: 15, text: "search query", submit: true)
        """.trimIndent()
        val decision = LocalGemmaLlmClient.parseResponse(multiTurn)
        assertEquals(2, decision.actionChain.size)
        assertEquals(ActionType.TAP, decision.actionChain[0].actionType)
        assertEquals(12, decision.actionChain[0].targetId)
        assertEquals(ActionType.TYPE_TEXT, decision.actionChain[1].actionType)
        assertEquals("search query", decision.actionChain[1].text)
        assertTrue(decision.actionChain[1].submitEnter)
    }

    @Test
    fun testParseJsonFormat() {
        val jsonOutput = """
            {
                "task_status": "IN_PROGRESS",
                "action_chain": [
                    { "action_type": "TAP", "target_id": 7 }
                ]
            }
        """.trimIndent()
        val decision = LocalGemmaLlmClient.parseResponse(jsonOutput)
        assertEquals(TaskStatus.IN_PROGRESS, decision.taskStatus)
        assertEquals(1, decision.actionChain.size)
        assertEquals(ActionType.TAP, decision.actionChain[0].actionType)
        assertEquals(7, decision.actionChain[0].targetId)
    }

    @Test
    fun testParseJsonWithFencesAndNodeId() {
        val jsonOutput = """
            ```json
            {
                "action": "tap",
                "node_id": 42
            }
            ```
        """.trimIndent()
        val decision = LocalGemmaLlmClient.parseResponse(jsonOutput)
        assertEquals(TaskStatus.IN_PROGRESS, decision.taskStatus)
        assertEquals(1, decision.actionChain.size)
        assertEquals(ActionType.TAP, decision.actionChain[0].actionType)
        assertEquals(42, decision.actionChain[0].targetId)
    }

    @Test
    fun testParseUnquotedToolCalls() {
        val output = "launch_app(Clock)"
        val decision = LocalGemmaLlmClient.parseResponse(output)
        assertEquals(1, decision.actionChain.size)
        assertEquals(ActionType.LAUNCH_APP, decision.actionChain[0].actionType)
        assertEquals("Clock", decision.actionChain[0].appQuery)
    }

    @Test
    fun testParseCurlyBracesAndCallPrefix() {
        val output = "call:tap{node_id: 88}"
        val decision = LocalGemmaLlmClient.parseResponse(output)
        assertEquals(1, decision.actionChain.size)
        assertEquals(ActionType.TAP, decision.actionChain[0].actionType)
        assertEquals(88, decision.actionChain[0].targetId)
    }

    @Test
    fun testConversationalCompleteSafety() {
        val outputSearching = "Looking for completed tasks in the list"
        val decisionSearching = LocalGemmaLlmClient.parseResponse(outputSearching)
        assertNotEquals(TaskStatus.COMPLETE, decisionSearching.taskStatus)

        val outputFinished = "Task is complete."
        val decisionFinished = LocalGemmaLlmClient.parseResponse(outputFinished)
        assertEquals(TaskStatus.COMPLETE, decisionFinished.taskStatus)
    }

    @Test
    fun testFinishVariations() {
        val decisionEmpty = LocalGemmaLlmClient.parseResponse("finish()")
        assertEquals(TaskStatus.COMPLETE, decisionEmpty.taskStatus)
        assertEquals("Task completed", decisionEmpty.statusReason)

        val decisionCurly = LocalGemmaLlmClient.parseResponse("finish{summary: 'Alarm deleted'}")
        assertEquals(TaskStatus.COMPLETE, decisionCurly.taskStatus)
        assertEquals("Alarm deleted", decisionCurly.statusReason)
    }

    @Test
    fun testFormatPromptStructure() {
        val perceptionTree = "[Node 1] (clickable) 'Alarms'"
        val userGoal = "Turn off morning alarm"
        val prompt = LocalGemmaLlmClient.formatPrompt(perceptionTree, userGoal)

        assertTrue(prompt.contains("You are Andiuse, an autonomous Android assistive agent."))
        assertTrue(prompt.contains("tap(node_id: Int)"))
        assertTrue(prompt.contains("CURRENT PERCEPTION TREE:\n$perceptionTree"))
        assertTrue(prompt.contains("USER GOAL:\n$userGoal"))
    }

    @Test
    fun testLocalGemmaLlmClientDefaultEnricher() = runBlocking {
        var capturedPrompt = ""
        val client = LocalGemmaLlmClient(
            inferenceEngine = { prompt ->
                capturedPrompt = prompt
                "finish()"
            }
        )
        val decision = client.decide(
            systemInstruction = "",
            userPrompt = "turn off morning alarm",
            annotatedScreenshotWebP = null
        )
        assertEquals(TaskStatus.COMPLETE, decision.taskStatus)
        assertTrue(capturedPrompt.contains("USER GOAL:"))
        assertTrue(capturedPrompt.contains("[Grounding: Time window between 05:00 AM and 11:59 AM]"))
        assertTrue(capturedPrompt.contains("[Grounding: Target elements with checked=true or toggle=on to switch off]"))
    }

    @Test
    fun testLocalGemmaLlmClientPluggableNoOpEnricher() = runBlocking {
        var capturedPrompt = ""
        val client = LocalGemmaLlmClient(
            inferenceEngine = { prompt ->
                capturedPrompt = prompt
                "finish()"
            },
            intentEnricher = NoOpIntentEnricher()
        )
        val decision = client.decide(
            systemInstruction = "",
            userPrompt = "turn off morning alarm",
            annotatedScreenshotWebP = null
        )
        assertEquals(TaskStatus.COMPLETE, decision.taskStatus)
        assertTrue(capturedPrompt.contains("USER GOAL:\nturn off morning alarm"))
        assertFalse(capturedPrompt.contains("Grounding Constraints"))
    }

    @Test
    fun testLocalGemmaLlmClientPluggableCustomEnricher() = runBlocking {
        var capturedPrompt = ""
        val customEnricher = object : IntentEnricher {
            override fun enrich(userPrompt: String, context: android.content.Context?): String {
                return "$userPrompt [CustomGrounding: EnterprisePolicy]"
            }
        }
        val client = LocalGemmaLlmClient(
            inferenceEngine = { prompt ->
                capturedPrompt = prompt
                "finish()"
            },
            intentEnricher = customEnricher
        )
        val decision = client.decide(
            systemInstruction = "",
            userPrompt = "open settings",
            annotatedScreenshotWebP = null
        )
        assertEquals(TaskStatus.COMPLETE, decision.taskStatus)
        assertTrue(capturedPrompt.contains("USER GOAL:\nopen settings [CustomGrounding: EnterprisePolicy]"))
    }

    @Test
    fun testLocalGemmaLlmClientRespectsIntentEnricherModuleCurrent() = runBlocking {
        IntentEnricherModule.current = NoOpIntentEnricher()
        var capturedPrompt = ""
        val client = LocalGemmaLlmClient(
            inferenceEngine = { prompt ->
                capturedPrompt = prompt
                "finish()"
            }
        )
        client.decide(
            systemInstruction = "",
            userPrompt = "turn off morning alarm",
            annotatedScreenshotWebP = null
        )
        assertFalse(capturedPrompt.contains("Grounding Constraints"))
        assertTrue(capturedPrompt.contains("USER GOAL:\nturn off morning alarm"))
    }

    @Test
    fun testLocalGemmaLlmClientDoesNotDuplicateAlreadyEnrichedPrompt() = runBlocking {
        var capturedPrompt = ""
        val client = LocalGemmaLlmClient(
            inferenceEngine = { prompt ->
                capturedPrompt = prompt
                "finish()"
            },
            intentEnricher = RuleBasedIntentEnricher()
        )
        val alreadyEnriched = "turn off morning alarm\n\nGrounding Constraints:\n- [Grounding: Time window between 05:00 AM and 11:59 AM]"
        client.decide(
            systemInstruction = "",
            userPrompt = alreadyEnriched,
            annotatedScreenshotWebP = null
        )
        val occurrences = capturedPrompt.split("Grounding Constraints:").size - 1
        assertEquals(1, occurrences)
    }

    @Test
    fun testLocalGemmaLlmClientMultiTurnCaching() = runBlocking {
        var enrichCount = 0
        val trackingEnricher = object : IntentEnricher {
            override fun enrich(userPrompt: String, context: android.content.Context?): String {
                enrichCount++
                return "$userPrompt [Tracked]"
            }
        }
        var capturedPrompt = ""
        val client = LocalGemmaLlmClient(
            inferenceEngine = { prompt ->
                capturedPrompt = prompt
                "finish()"
            },
            intentEnricher = trackingEnricher
        )

        // Turn 1
        client.decide(
            systemInstruction = "",
            userPrompt = "turn off morning alarm",
            annotatedScreenshotWebP = null,
            step = 1
        )
        assertEquals(1, enrichCount)
        assertTrue(capturedPrompt.contains("USER GOAL:\nturn off morning alarm [Tracked]"))

        // Turn 2 with identical goal - must hit cache and NOT call enrich again
        client.decide(
            systemInstruction = "",
            userPrompt = "turn off morning alarm",
            annotatedScreenshotWebP = null,
            step = 2
        )
        assertEquals(1, enrichCount)

        // Turn 3 with new goal - should invoke enrich again
        client.decide(
            systemInstruction = "",
            userPrompt = "open settings",
            annotatedScreenshotWebP = null,
            step = 3
        )
        assertEquals(2, enrichCount)
        assertTrue(capturedPrompt.contains("USER GOAL:\nopen settings [Tracked]"))
    }
}
