package agent.decision

import org.json.JSONObject
import java.util.Locale

/**
 * Lightweight per-step telemetry for benchmarking `d1-2B` vs `Ivonnet-0.8B` on-device.
 */
data class StepTelemetry(
    val step: Int,
    val modelUsed: String,
    val tier1Choice: String,
    val tier1Confidence: Float,
    val tier2Choice: String? = null,
    val tier2Confidence: Float? = null,
    val latencyMs: Long,
    val screenshotTaken: Boolean,
    val safetyCheckProb: Float? = null,
    val deferredToSystem2: Boolean = false,
    val preHash: String = "",
    val postHash: String = "",
    val settled: Boolean = true
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("step", step)
        put("modelUsed", modelUsed)
        put("tier1Choice", tier1Choice)
        put("tier1Confidence", tier1Confidence.toDouble())
        put("tier2Choice", tier2Choice ?: JSONObject.NULL)
        put("tier2Confidence", tier2Confidence?.toDouble() ?: JSONObject.NULL)
        put("latencyMs", latencyMs)
        put("screenshotTaken", screenshotTaken)
        put("safetyCheckProb", safetyCheckProb?.toDouble() ?: JSONObject.NULL)
        put("deferredToSystem2", deferredToSystem2)
        put("preHash", preHash)
        put("postHash", postHash)
        put("settled", settled)
    }

    fun toCompactLogLine(): String {
        val t2 = if (tier2Choice != null) {
            " -> $tier2Choice (${String.format(Locale.US, "%.2f", tier2Confidence ?: 0f)})"
        } else ""
        val safety = safetyCheckProb?.let {
            " safety=${String.format(Locale.US, "%.2f", it)}"
        } ?: ""
        return "[$modelUsed] T1=$tier1Choice (${String.format(Locale.US, "%.2f", tier1Confidence)})$t2 | ${latencyMs}ms | img=$screenshotTaken$safety"
    }
}
