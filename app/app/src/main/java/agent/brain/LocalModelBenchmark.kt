package agent.brain

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class LocalBenchmarkResult(
    val modelId: String,
    val lfmLoadTimeMs: Long,
    val lfmGenerateTimeMs: Long,
    val lfmTokensGenerated: Int,
    val lfmTokensPerSec: Double,
    val peakHeapDeltaMb: Long,
    val success: Boolean,
    val errorMessage: String? = null,
    val timestampMs: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("modelId", modelId)
        put("lfmLoadTimeMs", lfmLoadTimeMs)
        put("lfmGenerateTimeMs", lfmGenerateTimeMs)
        put("lfmTokensGenerated", lfmTokensGenerated)
        put("lfmTokensPerSec", lfmTokensPerSec)
        put("peakHeapDeltaMb", peakHeapDeltaMb)
        put("success", success)
        put("errorMessage", errorMessage ?: JSONObject.NULL)
        put("timestampMs", timestampMs)
    }

    companion object {
        fun fromJson(obj: JSONObject): LocalBenchmarkResult? {
            val modelId = obj.optString("modelId", "")
            if (modelId.isBlank()) return null
            return LocalBenchmarkResult(
                modelId = modelId,
                lfmLoadTimeMs = obj.optLong("lfmLoadTimeMs", 0L),
                lfmGenerateTimeMs = obj.optLong("lfmGenerateTimeMs", 0L),
                lfmTokensGenerated = obj.optInt("lfmTokensGenerated", 0),
                lfmTokensPerSec = obj.optDouble("lfmTokensPerSec", 0.0),
                peakHeapDeltaMb = obj.optLong("peakHeapDeltaMb", 0L),
                success = obj.optBoolean("success", false),
                errorMessage = if (obj.isNull("errorMessage")) null else obj.optString("errorMessage"),
                timestampMs = obj.optLong("timestampMs", 0L)
            )
        }
    }
}

object LocalModelBenchmark {
    private const val PREFS_NAME = "andiuse_benchmarks"

    fun saveResult(context: Context, result: LocalBenchmarkResult) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString("bench_${result.modelId}", result.toJson().toString())
            .apply()
    }

    fun loadResult(context: Context, spec: LfmModelSpec): LocalBenchmarkResult? {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString("bench_${spec.id}", null) ?: return null
        return runCatching { LocalBenchmarkResult.fromJson(JSONObject(raw)) }.getOrNull()
    }

    fun loadResults(context: Context): Map<LfmModelSpec, LocalBenchmarkResult> {
        val map = mutableMapOf<LfmModelSpec, LocalBenchmarkResult>()
        for (spec in LfmModelSpec.entries) {
            loadResult(context, spec)?.let { map[spec] = it }
        }
        return map
    }

    suspend fun runOnDevice(
        context: Context,
        spec: LfmModelSpec = ModelManager.getSelectedLfmModel(context)
    ): LocalBenchmarkResult = withContext(Dispatchers.Default) {
        val lfmFile = ModelManager.getLfmFile(context, spec)
        if (!lfmFile.exists()) {
            return@withContext LocalBenchmarkResult(
                modelId = spec.id,
                lfmLoadTimeMs = 0L,
                lfmGenerateTimeMs = 0L,
                lfmTokensGenerated = 0,
                lfmTokensPerSec = 0.0,
                peakHeapDeltaMb = 0L,
                success = false,
                errorMessage = "Required model file not downloaded yet."
            )
        }

        val runtime = Runtime.getRuntime()
        val heapBeforeMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024L * 1024L)

        var lfmLoadMs = 0L
        var lfmGenMs = 0L
        var lfmTokens = 0
        var lfmTps = 0.0

        var lfmModel: LlamaModel? = null
        try {
            // Unload any active models before benchmarking to measure cold load cleanly
            LocalAgentLlmClient.releaseModels()
            val config = LocalAgentLlmClient.buildLfmConfig(maxTokens = 64)

            val tLfmLoad0 = SystemClock.elapsedRealtime()
            lfmModel = LlamaModel.load(
                modelPath = lfmFile.absolutePath,
                config = config,
                nativeLibDir = context.applicationInfo.nativeLibraryDir
            )
            lfmLoadMs = (SystemClock.elapsedRealtime() - tLfmLoad0).coerceAtLeast(1L)

            val testPrompt = LocalAgentLlmClient.formatLfmPrompt(
                perceptionTree = "Active Package: com.android.deskclock\nInteractive Elements:\n  [12] Button \"Alarm\"\n  [14] Switch \"07:00 AM\" (checked=true)",
                userGoal = "Turn off the 7 AM alarm",
                step = 1,
                actionHistory = emptyList(),
                appsCatalog = emptyList(),
                spec = spec,
                enableThinking = false
            )
            val tLfmGen0 = SystemClock.elapsedRealtime()
            val lfmOut = lfmModel.generate(testPrompt, config)
            lfmGenMs = (SystemClock.elapsedRealtime() - tLfmGen0).coerceAtLeast(1L)
            val stats = lfmModel.lastStats
            if (stats != null && stats.generatedTokens > 0) {
                lfmTokens = stats.generatedTokens
                lfmTps = stats.decodeTokensPerSec
            } else {
                // Approximate token count (~4 chars/token) when raw tokenizer count isn't exposed
                lfmTokens = (lfmOut.trim().length / 4).coerceAtLeast(1)
                lfmTps = (lfmTokens * 1000.0) / lfmGenMs.toDouble()
            }
            lfmModel.close()
            lfmModel = null

            val heapAfterMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024L * 1024L)
            val result = LocalBenchmarkResult(
                modelId = spec.id,
                lfmLoadTimeMs = lfmLoadMs,
                lfmGenerateTimeMs = lfmGenMs,
                lfmTokensGenerated = lfmTokens,
                lfmTokensPerSec = lfmTps,
                peakHeapDeltaMb = (heapAfterMb - heapBeforeMb).coerceAtLeast(0L),
                success = true
            )
            saveResult(context, result)
            result
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            runCatching { lfmModel?.close() }
            val failResult = LocalBenchmarkResult(
                modelId = spec.id,
                lfmLoadTimeMs = lfmLoadMs,
                lfmGenerateTimeMs = lfmGenMs,
                lfmTokensGenerated = lfmTokens,
                lfmTokensPerSec = lfmTps,
                peakHeapDeltaMb = 0L,
                success = false,
                errorMessage = t.message ?: "Benchmark failed"
            )
            saveResult(context, failResult)
            failResult
        }
    }
}
