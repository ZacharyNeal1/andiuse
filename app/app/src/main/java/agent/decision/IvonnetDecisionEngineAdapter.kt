package agent.decision

import agent.brain.LlamaConfig
import agent.brain.LlamaModel
import android.content.Context
import android.os.SystemClock
import com.nealware.andiuse.AndiuseLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Adapter for Illuin `Ivonnet-0.8B` (`Hansda/Ivonnet-0.8B-GGUF` / `illuin/Ivonnet-0.8B`).
 *
 * Inspects `readout-Ivonnet-0.8B-F32.gguf` and `Ivonnet-0.8B-Q4_K_M.gguf` manifests.
 * Because standard bundled `libllama.so` may lack custom non-causal attention + readout
 * head ops, this adapter reports exact diagnostics in [capabilities] and falls back
 * gracefully to single-pass logit scoring (or `DEFER_TO_BIGGER_MODEL` with zero confidence
 * if the base GGUF architecture is unsupported by the local runtime).
 */
class IvonnetDecisionEngineAdapter(
    private val context: Context,
    override val modelSpec: DecisionModelSpec = DecisionModelSpec.IVONNET_0_8B,
    private val scoreHook: ((prompt: String, candidateTokens: List<String>) -> FloatArray?)? = null
) : DecisionEngine {

    private val mutex = Mutex()
    private val cancelled = AtomicBoolean(false)

    @Volatile
    private var loadedModel: LlamaModel? = null

    @Volatile
    private var cachedDiagnostic: String = ""

    @Volatile
    private var readoutHeadValid: Boolean = false

    init {
        inspectLocalManifests()
    }

    private fun inspectLocalManifests() {
        val weightsFile = DecisionModelManager.getWeightsFile(context, modelSpec)
        val readoutFile = DecisionModelManager.getReadoutFile(context, modelSpec)
        val weightsInfo = GgufManifestInspector.inspect(weightsFile)
        val readoutInfo = readoutFile?.let { GgufManifestInspector.inspect(it) }
        readoutHeadValid = readoutInfo?.validMagic == true
        cachedDiagnostic = buildString {
            append(weightsInfo.diagnostic)
            if (readoutInfo != null) {
                append(" | Readout: ").append(readoutInfo.diagnostic)
            }
            if (readoutHeadValid) {
                append(" | Note: Bundled llama.cpp JNI lacks custom non-causal readout ops; using logit fallback or System 2 deferral.")
            }
        }
        AndiuseLog.i("IvonnetAdapter", cachedDiagnostic)
    }

    override val capabilities: DecisionEngineCapabilities
        get() = DecisionEngineCapabilities(
            supportsVision = false,
            supportsSystemOneNative = false,
            supportsReadoutHead = false, // Custom non-causal readout ops not in bundled libllama.so
            diagnosticNote = cachedDiagnostic
        )

    override suspend fun choose(
        state: String,
        question: String,
        options: List<DecisionOption>,
        image: ByteArray?
    ): ChoiceResult = withContext(Dispatchers.Default) {
        require(options.isNotEmpty()) { "Decision options must not be empty" }
        cancelled.set(false)
        val t0 = SystemClock.elapsedRealtime()

        val prompt = buildChoicePrompt(state, question, options)
        val tokens = options.indices.map { ('A'.code + it).toChar().toString() }
        val probs = scoreViaJniOrHook(prompt, tokens)
        val latency = SystemClock.elapsedRealtime() - t0

        if (probs == null || probs.size != options.size) {
            val map = options.associate { it.id to (1f / options.size.toFloat()) }
            val fallbackId = options.firstOrNull { it.id == "DEFER_TO_BIGGER_MODEL" || it.id == "NONE_DEFER" }?.id
                ?: options.first().id
            return@withContext ChoiceResult(
                optionId = fallbackId,
                confidence = 0f,
                probabilities = map,
                latencyMs = latency,
                rawNote = "Ivonnet runtime fallback: $cachedDiagnostic"
            )
        }

        val probMap = LinkedHashMap<String, Float>(options.size)
        var bestIdx = 0
        var bestProb = -1f
        for (i in options.indices) {
            val p = probs[i].coerceIn(0f, 1f)
            probMap[options[i].id] = p
            if (p > bestProb) {
                bestProb = p
                bestIdx = i
            }
        }
        ChoiceResult(
            optionId = options[bestIdx].id,
            confidence = bestProb.coerceIn(0f, 1f),
            probabilities = probMap,
            latencyMs = latency,
            rawNote = if (!readoutHeadValid) "Missing/invalid readout head" else "Logit fallback (no native non-causal readout)"
        )
    }

    override suspend fun check(
        state: String,
        question: String,
        image: ByteArray?
    ): Float = withContext(Dispatchers.Default) {
        cancelled.set(false)
        val prompt = "State:\n$state\n\nAnswer YES or NO: $question\nAnswer: "
        val probs = scoreViaJniOrHook(prompt, listOf("YES", "NO"))
        if (probs != null && probs.size >= 2) {
            probs[0].coerceIn(0f, 1f)
        } else {
            // Conservative fallback: uncertain safety check returns 0.5f so gate triggers
            0.5f
        }
    }

    override fun cancel() {
        cancelled.set(true)
        loadedModel?.cancelGeneration()
    }

    override fun close() {
        loadedModel?.close()
        loadedModel = null
    }

    private suspend fun scoreViaJniOrHook(
        prompt: String,
        candidateTokens: List<String>
    ): FloatArray? = mutex.withLock {
        if (cancelled.get()) return@withLock null
        scoreHook?.let { return@withLock it.invoke(prompt, candidateTokens) }

        val weightsFile = DecisionModelManager.getWeightsFile(context, modelSpec)
        if (!weightsFile.exists()) return@withLock null

        val model = loadedModel ?: runCatching {
            val nativeDir = context.applicationInfo?.nativeLibraryDir
            val cfg = LlamaConfig(
                contextSize = 2048,
                batchSize = 1024,
                threads = 4,
                threadsBatch = 4,
                maxTokens = 1
            )
            LlamaModel.load(weightsFile.absolutePath, cfg, nativeDir)
        }.onFailure { err ->
            cachedDiagnostic = "Ivonnet GGUF load unsupported by bundled llama.cpp: ${err.message}"
            AndiuseLog.e("IvonnetAdapter", cachedDiagnostic)
        }.getOrNull()?.also { loadedModel = it } ?: return@withLock null

        if (cancelled.get()) return@withLock null
        return@withLock runCatching { model.scoreOptions(prompt, candidateTokens) }.getOrNull()
    }

    private fun buildChoicePrompt(
        state: String,
        question: String,
        options: List<DecisionOption>
    ): String {
        val sb = StringBuilder()
        sb.append("State:\n").append(state).append("\n\n")
        sb.append("Question: ").append(question).append("\n")
        options.forEachIndexed { idx, opt ->
            sb.append(('A'.code + idx).toChar()).append(") ").append(opt.label).append("\n")
        }
        sb.append("Choice: ")
        return sb.toString()
    }
}
