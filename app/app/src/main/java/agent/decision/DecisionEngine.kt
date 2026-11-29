package agent.decision

/**
 * A discrete option presented to a [DecisionEngine] in Tier 1 or Tier 2.
 */
data class DecisionOption(
    val id: String,
    val label: String
)

/**
 * Calibrated probability distribution over candidate [DecisionOption]s.
 */
data class ChoiceResult(
    val optionId: String,
    val confidence: Float,
    val probabilities: Map<String, Float>,
    val latencyMs: Long = 0L,
    val rawNote: String? = null
)

/**
 * Runtime capabilities reported by a [DecisionEngine] adapter.
 */
data class DecisionEngineCapabilities(
    val supportsVision: Boolean,
    val supportsSystemOneNative: Boolean,
    val supportsReadoutHead: Boolean,
    val diagnosticNote: String = ""
)

/**
 * Unified, swappable interface for on-device decision models (e.g. Liquid AI d1-2B,
 * Illuin Ivonnet-0.8B, or future Android-tuned decision fine-tunes).
 */
interface DecisionEngine {
    val modelSpec: DecisionModelSpec
    val capabilities: DecisionEngineCapabilities

    /**
     * Scores [options] given the current [state] and [question] (plus optional [image]
     * when lazy screenshot mode is triggered).
     */
    suspend fun choose(
        state: String,
        question: String,
        options: List<DecisionOption>,
        image: ByteArray? = null
    ): ChoiceResult

    /**
     * Evaluates a binary `noul` / yes-no safety or verification [question] over [state]
     * and returns the "YES" probability in [0f, 1f].
     */
    suspend fun check(
        state: String,
        question: String,
        image: ByteArray? = null
    ): Float

    /**
     * Cancels any in-flight forward pass immediately (for voice barge-in / panic stop).
     */
    fun cancel()

    /**
     * Releases native model/context resources.
     */
    fun close()
}
