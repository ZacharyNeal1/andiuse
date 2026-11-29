package agent.model

import org.junit.Assert.*
import org.junit.Test

class AgentModelsTest {

    @Test
    fun testParseAgentDecisionValidJson() {
        val json = """
        {
          "checkpoints": [
            {"id": 1, "goal": "Open Roblox App Info screen in Android Settings", "status": "DONE"},
            {"id": 2, "goal": "Trigger Force stop and confirm the modal dialog", "status": "IN_PROGRESS"},
            {"id": 3, "goal": "Verify Force stop button is disabled", "status": "PENDING"}
          ],
          "scratchpad": "Opened App Info for com.roblox.client. Force stop button [ID: 14] is enabled. Tapping [ID: 14] now.",
          "task_status": "IN_PROGRESS",
          "status_reason": "Navigating to confirmation dialog",
          "request_screenshot": false,
          "action_chain": [
            {
              "pre_condition": "NONE",
              "action_type": "TAP",
              "target_id": 14,
              "x_norm": null,
              "y_norm": null,
              "text": null,
              "submit_enter": false,
              "scroll_direction": null,
              "app_query": null,
              "system_panel": null
            }
          ]
        }
        """.trimIndent()

        val decision = AgentDecision.fromJson(json)

        assertEquals(3, decision.checkpoints.size)
        assertEquals("Open Roblox App Info screen in Android Settings", decision.checkpoints[0].goal)
        assertEquals("DONE", decision.checkpoints[0].status)
        assertEquals("Trigger Force stop and confirm the modal dialog", decision.checkpoints[1].goal)
        assertEquals("IN_PROGRESS", decision.checkpoints[1].status)
        assertEquals("Verify Force stop button is disabled", decision.checkpoints[2].goal)
        assertEquals("PENDING", decision.checkpoints[2].status)

        assertEquals("Opened App Info for com.roblox.client. Force stop button [ID: 14] is enabled. Tapping [ID: 14] now.", decision.scratchpad)
        assertEquals(TaskStatus.IN_PROGRESS, decision.taskStatus)
        assertEquals("Navigating to confirmation dialog", decision.statusReason)
        assertFalse(decision.requestScreenshot)

        assertEquals(1, decision.actionChain.size)
        val action = decision.actionChain[0]
        assertEquals("NONE", action.preCondition)
        assertEquals(ActionType.TAP, action.actionType)
        assertEquals(14, action.targetId)
        assertNull(action.xNorm)
        assertNull(action.yNorm)
        assertNull(action.text)
        assertFalse(action.submitEnter)
    }

    @Test
    fun testParseMarkdownWrappedJson() {
        val markdownJson = """
        Here is my response:
        ```json
        {
          "checkpoints": [
            {"id": 1, "goal": "Search contact", "status": "DONE"}
          ],
          "scratchpad": "Found search box",
          "task_status": "COMPLETE",
          "status_reason": "Contact found",
          "request_screenshot": true,
          "action_chain": []
        }
        ```
        Hope this helps!
        """.trimIndent()

        val decision = AgentDecision.fromJson(markdownJson)
        assertEquals(1, decision.checkpoints.size)
        assertEquals(TaskStatus.COMPLETE, decision.taskStatus)
        assertEquals("Contact found", decision.statusReason)
        assertTrue(decision.requestScreenshot)
        assertTrue(decision.actionChain.isEmpty())
    }

    @Test
    fun testActionStepParsing() {
        val typeAction = """
        {
          "pre_condition": "FOCUSED_EDITABLE",
          "action_type": "TYPE_TEXT",
          "target_id": 5,
          "text": "Hello World",
          "submit_enter": true
        }
        """.trimIndent()

        val step = ActionStep.fromJson(org.json.JSONObject(typeAction))
        assertEquals("FOCUSED_EDITABLE", step.preCondition)
        assertEquals(ActionType.TYPE_TEXT, step.actionType)
        assertEquals(5, step.targetId)
        assertEquals("Hello World", step.text)
        assertTrue(step.submitEnter)

        val scrollAction = """
        {
          "action_type": "SCROLL",
          "scroll_direction": "DOWN",
          "target_id": 10
        }
        """.trimIndent()
        val scrollStep = ActionStep.fromJson(org.json.JSONObject(scrollAction))
        assertEquals(ActionType.SCROLL, scrollStep.actionType)
        assertEquals(ScrollDirection.DOWN, scrollStep.scrollDirection)
        assertEquals(10, scrollStep.targetId)
    }

    @Test
    fun testSelectGear() {
        // Turn 0: Must use DEEP_REASONING
        assertEquals(
            AgentGear.DEEP_REASONING,
            selectGear(
                turnIndex = 0,
                hasScreenshot = false,
                readabilityScore = 1.0f,
                lastActionFailed = false,
                isFinalVerificationCandidate = false
            )
        )

        // Turn 1, clean screen: FAST (thinking off by default)
        assertEquals(
            AgentGear.FAST,
            selectGear(
                turnIndex = 1,
                hasScreenshot = false,
                readabilityScore = 0.85f,
                lastActionFailed = false,
                isFinalVerificationCandidate = false
            )
        )

        // Turn 1, screenshot attached: DEEP_REASONING
        assertEquals(
            AgentGear.DEEP_REASONING,
            selectGear(
                turnIndex = 1,
                hasScreenshot = true,
                readabilityScore = 0.85f,
                lastActionFailed = false,
                isFinalVerificationCandidate = false
            )
        )

        // Turn 1, low readability: DEEP_REASONING
        assertEquals(
            AgentGear.DEEP_REASONING,
            selectGear(
                turnIndex = 1,
                hasScreenshot = false,
                readabilityScore = 0.5f,
                lastActionFailed = false,
                isFinalVerificationCandidate = false
            )
        )

        // Turn 1, last action failed: DEEP_REASONING
        assertEquals(
            AgentGear.DEEP_REASONING,
            selectGear(
                turnIndex = 1,
                hasScreenshot = false,
                readabilityScore = 0.9f,
                lastActionFailed = true,
                isFinalVerificationCandidate = false
            )
        )

        // Turn 1, final verification candidate: DEEP_REASONING
        assertEquals(
            AgentGear.DEEP_REASONING,
            selectGear(
                turnIndex = 1,
                hasScreenshot = false,
                readabilityScore = 0.9f,
                lastActionFailed = false,
                isFinalVerificationCandidate = true
            )
        )
    }
}
