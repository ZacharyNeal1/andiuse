package agent.brain

import agent.model.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class LocalAgentLlmClientTest {

    @After
    fun tearDown() {
        IntentEnricherModule.reset()
    }

    @Test
    fun testParseFinishTool() {
        val outputWithSummary = "finish(summary: \"Morning alarm deleted\")"
        val decision = LocalAgentLlmClient.parseResponse(outputWithSummary)
        assertEquals(TaskStatus.COMPLETE, decision.taskStatus)
        assertEquals("Morning alarm deleted", decision.statusReason)
        assertTrue(decision.actionChain.isEmpty())

        val outputPositional = "finish(\"Task finished\")"
        val decisionPos = LocalAgentLlmClient.parseResponse(outputPositional)
        assertEquals(TaskStatus.COMPLETE, decisionPos.taskStatus)
        assertEquals("Task finished", decisionPos.statusReason)
    }

    @Test
    fun testParseTapTypeScrollNavLaunchTools() {
        val tap = LocalAgentLlmClient.parseResponse("tap(node_id: 42)")
        assertEquals(ActionType.TAP, tap.actionChain[0].actionType)
        assertEquals(42, tap.actionChain[0].targetId)

        val type = LocalAgentLlmClient.parseResponse("type_text(node_id: 15, text: \"hello\", submit: true)")
        assertEquals(ActionType.TYPE_TEXT, type.actionChain[0].actionType)
        assertEquals(15, type.actionChain[0].targetId)
        assertEquals("hello", type.actionChain[0].text)
        assertTrue(type.actionChain[0].submitEnter)

        val scroll = LocalAgentLlmClient.parseResponse("scroll(direction: \"DOWN\")")
        assertEquals(ActionType.SCROLL, scroll.actionChain[0].actionType)
        assertEquals(ScrollDirection.DOWN, scroll.actionChain[0].scrollDirection)

        val nav = LocalAgentLlmClient.parseResponse("global_nav(action: \"BACK\")")
        assertEquals(ActionType.GLOBAL_NAV, nav.actionChain[0].actionType)
        assertEquals(NavType.BACK, nav.actionChain[0].navType)

        val launch = LocalAgentLlmClient.parseResponse("launch_app(app_name: \"Clock\")")
        assertEquals(ActionType.LAUNCH_APP, launch.actionChain[0].actionType)
        assertEquals("Clock", launch.actionChain[0].appQuery)
    }

    @Test
    fun testStripThinkingTrace() {
        val withThink = "<think>Let me analyze the screen...</think>\ntap(node_id: 7)"
        assertEquals("tap(node_id: 7)", LocalAgentLlmClient.stripThinkingTrace(withThink))

        val decision = LocalAgentLlmClient.parseResponse(withThink)
        assertEquals(1, decision.actionChain.size)
        assertEquals(7, decision.actionChain[0].targetId)
    }

    @Test
    fun testLfm3ThinkingDisabledByDefaultAndEnabledSelectively() {
        val offPrompt = LocalAgentLlmClient.formatLfmPrompt(
            perceptionTree = "[Node 1] 'Alarms'",
            userGoal = "Turn off alarm",
            spec = LfmModelSpec.LFM3_1_7B,
            enableThinking = false
        )
        assertTrue(offPrompt.endsWith("<|im_start|>assistant\n<think></think>"))

        val onPrompt = LocalAgentLlmClient.formatLfmPrompt(
            perceptionTree = "[Node 1] 'Alarms'",
            userGoal = "Turn off alarm",
            spec = LfmModelSpec.LFM3_1_7B,
            enableThinking = true
        )
        assertTrue(onPrompt.endsWith("<|im_start|>assistant\n<think>"))
        assertFalse(onPrompt.endsWith("<think></think>"))
    }

    @Test
    fun testDirectLfmOrchestrationParsesAction() = runBlocking {
        val fastClient = LocalAgentLlmClient(
            lfmEngine = { _, _ -> "tap(node_id: 14)" }
        )
        val fastDecision = fastClient.decide("", "tap alarm", null)
        assertEquals(14, fastDecision.actionChain[0].targetId)
    }

    @Test
    fun testModelCatalogQadQ4AndUrls() {
        assertTrue(LfmModelSpec.LFM25_1_2B_INSTRUCT.fileName.contains("QAD-Q4_0"))
        assertTrue(LfmModelSpec.LFM3_1_7B.fileName.contains("QAD-Q4_0"))
        assertTrue(LfmModelSpec.LFM2_700M.fileName.contains("Q4_0"))

        val addedModels = listOf(
            LfmModelSpec.MINICPM5_2B,
            LfmModelSpec.QWEN35_2B,
            LfmModelSpec.QWEN35_4B,
            LfmModelSpec.GRANITE_4_2_3B,
            LfmModelSpec.HAMMER_2_1_1_5B,
            LfmModelSpec.XLAM_2_1B_FC_R
        )
        for (spec in addedModels) {
            assertTrue("${spec.id} should be gguf", spec.fileName.endsWith(".gguf"))
            assertTrue("${spec.id} should point to huggingface", spec.downloadUrl.startsWith("https://huggingface.co/"))
            assertTrue("${spec.id} should have positive size", spec.sizeBytes > 0L)
        }
    }

    @Test
    fun testDeviceCapabilityRecommendationAndBenchmarkOverride() {
        val highEnd = DeviceCapabilities(
            totalRamMb = 8192L,
            availableRamMb = 4096L,
            availableStorageMb = 10_000L,
            cpuCores = 8,
            isArm64 = true
        )
        val recHigh = DeviceCapabilityDetector.recommend(highEnd)
        assertEquals(LfmModelSpec.LFM25_1_2B_INSTRUCT, recHigh.recommended)
        assertFalse(recHigh.verifiedByBenchmark)

        // If local benchmark shows LFM2.5 is too slow (< 4 tok/s), recommender steps down to LFM2 700M
        val slowLfm25Bench = LocalBenchmarkResult(
            modelId = LfmModelSpec.LFM25_1_2B_INSTRUCT.id,
            lfmLoadTimeMs = 4000L,
            lfmGenerateTimeMs = 5000L,
            lfmTokensGenerated = 10,
            lfmTokensPerSec = 2.0,
            peakHeapDeltaMb = 900L,
            success = true
        )
        val recAfterBench = DeviceCapabilityDetector.recommend(
            highEnd,
            mapOf(LfmModelSpec.LFM25_1_2B_INSTRUCT to slowLfm25Bench)
        )
        assertEquals(LfmModelSpec.LFM2_700M, recAfterBench.recommended)
        assertTrue(recAfterBench.verifiedByBenchmark)

        val lowRam = DeviceCapabilities(
            totalRamMb = 3072L,
            availableRamMb = 1200L,
            availableStorageMb = 4000L,
            cpuCores = 4,
            isArm64 = true
        )
        assertEquals(LfmModelSpec.LFM2_700M, DeviceCapabilityDetector.recommend(lowRam).recommended)
    }

    @Test
    fun testOptimalThreadCountCapsToBigCores() {
        assertEquals(4, LocalAgentLlmClient.optimalThreadCount(8))
        assertEquals(4, LocalAgentLlmClient.optimalThreadCount(10))
        assertEquals(3, LocalAgentLlmClient.optimalThreadCount(6))
        assertEquals(3, LocalAgentLlmClient.optimalThreadCount(4))
        assertEquals(2, LocalAgentLlmClient.optimalThreadCount(2))
        assertEquals(1, LocalAgentLlmClient.optimalThreadCount(0))
        assertEquals(1536, LocalAgentLlmClient.LFM_CONTEXT_LENGTH)
    }

    @Test
    fun testEarlyStopDetection() {
        assertFalse(LocalAgentLlmClient.hasCompleteToolCallForEarlyStop("<think>thinking...", true))
        assertTrue(LocalAgentLlmClient.hasCompleteToolCallForEarlyStop("<think>ok</think>tap(node_id: 8)", true))
        assertTrue(LocalAgentLlmClient.hasCompleteToolCallForEarlyStop("launch_app(app_name=\"Settings\")", false))
        assertFalse(LocalAgentLlmClient.hasCompleteToolCallForEarlyStop("I am going to tap", false))
    }
}
