package agent.brain

import com.nealware.andiuse.AndiuseAccessibilityService
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class AgentOrchestratorTest {

    private class FakeContext : android.content.ContextWrapper(null) {
        override fun getSharedPreferences(name: String?, mode: Int): android.content.SharedPreferences? = null
    }

    @After
    fun tearDown() {
        IntentEnricherModule.reset()
    }

    @Test
    fun testCreateDefaultLlmClientWithDefaultEnricher() {
        val context = FakeContext()
        val client = createDefaultLlmClient(context)
        assertTrue(client is LocalAgentLlmClient)
        val localClient = client as LocalAgentLlmClient
        assertTrue(localClient.intentEnricher is RuleBasedIntentEnricher)
    }

    @Test
    fun testCreateDefaultLlmClientWithNoOpEnricher() {
        val context = FakeContext()
        val noOp = NoOpIntentEnricher()
        val client = createDefaultLlmClient(context, intentEnricher = noOp)
        assertTrue(client is LocalAgentLlmClient)
        val localClient = client as LocalAgentLlmClient
        assertSame(noOp, localClient.intentEnricher)
    }

    @Test
    fun testCreateDefaultLlmClientWithCustomEnricher() {
        val context = FakeContext()
        val custom = object : IntentEnricher {
            override fun enrich(userPrompt: String, context: android.content.Context?): String {
                return "$userPrompt [Enterprise]"
            }
        }
        val client = createDefaultLlmClient(context, intentEnricher = custom)
        assertTrue(client is LocalAgentLlmClient)
        val localClient = client as LocalAgentLlmClient
        assertSame(custom, localClient.intentEnricher)
    }

    @Test
    fun testAgentOrchestratorDefaultWiring() {
        val context = FakeContext()
        val service = AndiuseAccessibilityService()
        val orchestrator = AgentOrchestrator(context, service)

        assertTrue(orchestrator.intentEnricher is RuleBasedIntentEnricher)
        assertTrue(orchestrator.llmClient is LocalAgentLlmClient)
        val localClient = orchestrator.llmClient as LocalAgentLlmClient
        assertSame(orchestrator.intentEnricher, localClient.intentEnricher)
    }

    @Test
    fun testAgentOrchestratorInjectableNoOpEnricherWiresDownToLlmClient() {
        val context = FakeContext()
        val service = AndiuseAccessibilityService()
        val noOp = NoOpIntentEnricher()
        val orchestrator = AgentOrchestrator(context, service, intentEnricher = noOp)

        assertSame(noOp, orchestrator.intentEnricher)
        assertTrue(orchestrator.llmClient is LocalAgentLlmClient)
        val localClient = orchestrator.llmClient as LocalAgentLlmClient
        assertSame(noOp, localClient.intentEnricher)
    }

    @Test
    fun testAgentOrchestratorInjectableCustomEnricherWiresDownToLlmClient() {
        val context = FakeContext()
        val service = AndiuseAccessibilityService()
        val custom = object : IntentEnricher {
            override fun enrich(userPrompt: String, context: android.content.Context?): String {
                return "$userPrompt [Custom]"
            }
        }
        val orchestrator = AgentOrchestrator(context, service, intentEnricher = custom)

        assertSame(custom, orchestrator.intentEnricher)
        val localClient = orchestrator.llmClient as LocalAgentLlmClient
        assertSame(custom, localClient.intentEnricher)
    }

    @Test
    fun testAgentOrchestratorSecondaryConstructorWithIntentEnricher() {
        val context = FakeContext()
        val service = AndiuseAccessibilityService()
        val noOp = NoOpIntentEnricher()
        val orchestrator = AgentOrchestrator(context, service, noOp)

        assertSame(noOp, orchestrator.intentEnricher)
        val localClient = orchestrator.llmClient as LocalAgentLlmClient
        assertSame(noOp, localClient.intentEnricher)
    }

    @Test
    fun testAgentOrchestratorSecondaryConstructorWithExplicitLlmClient() {
        val context = FakeContext()
        val service = AndiuseAccessibilityService()
        val customLlm = object : LlmClient {
            override suspend fun decide(
                systemInstruction: String,
                userPrompt: String,
                annotatedScreenshotWebP: ByteArray?,
                taskId: String,
                step: Int,
                checkpoints: List<agent.model.StateCheckpoint>,
                scratchpad: String,
                perceptionTree: String,
                gear: agent.model.AgentGear,
                actionHistory: List<String>
            ): agent.model.AgentDecision {
                return agent.model.AgentDecision(
                    checkpoints = emptyList(),
                    scratchpad = "",
                    taskStatus = agent.model.TaskStatus.COMPLETE,
                    statusReason = "Done",
                    requestScreenshot = false,
                    actionChain = emptyList()
                )
            }
        }
        val orchestrator = AgentOrchestrator(context, service, customLlm)

        assertSame(customLlm, orchestrator.llmClient)
        assertTrue(orchestrator.intentEnricher is RuleBasedIntentEnricher)
    }

    @Test
    fun testAgentOrchestratorGlobalRegistryRespect() {
        IntentEnricherModule.current = NoOpIntentEnricher()
        val context = FakeContext()
        val service = AndiuseAccessibilityService()
        val orchestrator = AgentOrchestrator(context, service)

        assertTrue(orchestrator.intentEnricher is NoOpIntentEnricher)
        val localClient = orchestrator.llmClient as LocalAgentLlmClient
        assertTrue(localClient.intentEnricher is NoOpIntentEnricher)
    }
}
