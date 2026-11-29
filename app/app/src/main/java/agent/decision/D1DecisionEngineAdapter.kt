package agent.decision

import agent.brain.LlamaConfig
import agent.brain.LlamaModel
import android.content.Context
import android.os.SystemClock
import android.util.Base64
import com.nealware.andiuse.AndiuseLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Adapter for Liquid AI `d1-2B` (`LiquidAI/d1-2B-GGUF`).
 *
 * Execution modes:
 * 1. When a local `llama.cpp >= b11960` (v0.8.0+) `/v1/systemone` server URL is configured,
 *    uses `/v1/systemone` (`choice`, `noul`, `score`) over text + optional base64 image,
 *    with `n_batch`/`n_ubatch` sized to fit the full prompt + image in a single forward pass.
 * 2. Otherwise, loads the local `d1-2B-Q4_K_M.gguf` via in-process `LlamaModel` JNI
 *    with `batchSize >= 1024` and scores options in a single prefill pass via logit softmax.
 */
class D1DecisionEngineAdapter(
    private val context: Context,
    override val modelSpec: DecisionModelSpec = DecisionModelSpec.D1_2B,
    private val systemOneServerUrl: String? = DecisionModelManager.getSystemOneServerUrl(context),
    private val scoreHook: ((prompt: String, candidateTokens: List<String>) -> FloatArray?)? = null
) : DecisionEngine {

    private val mutex = Mutex()
    private val cancelled = AtomicBoolean(false)

    @Volatile
    private var loadedModel: LlamaModel? = null

    private val hasMmproj: Boolean
        get() = DecisionModelManager.isMmprojDownloaded(context, modelSpec)

    override val capabilities: DecisionEngineCapabilities
        get() = DecisionEngineCapabilities(
            supportsVision = !systemOneServerUrl.isNullOrBlank() && hasMmproj,
            supportsSystemOneNative = !systemOneServerUrl.isNullOrBlank(),
            supportsReadoutHead = false,
            diagnosticNote = when {
                !systemOneServerUrl.isNullOrBlank() -> "Using llama.cpp /v1/systemone at $systemOneServerUrl"
                scoreHook != null -> "Using injected test scoring hook"
                else -> "Using in-process JNI single-pass logit scoring (n_batch=1024)"
            }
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

        if (!systemOneServerUrl.isNullOrBlank()) {
            val serverResult = runCatching {
                callSystemOneChoice(systemOneServerUrl, state, question, options, image)
            }.getOrNull()
            if (serverResult != null) {
                return@withContext serverResult.copy(latencyMs = SystemClock.elapsedRealtime() - t0)
            }
        }

        val prompt = buildChoicePrompt(state, question, options)
        val labels = options.indices.map { indexToOptionToken(it) }
        val probs = scoreViaJniOrHook(prompt, labels)
        val latency = SystemClock.elapsedRealtime() - t0

        if (probs == null || probs.size != options.size) {
            return@withContext uniformFallback(options, latency, "Model unavailable or cancelled")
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
            latencyMs = latency
        )
    }

    override suspend fun check(
        state: String,
        question: String,
        image: ByteArray?
    ): Float = withContext(Dispatchers.Default) {
        cancelled.set(false)

        if (!systemOneServerUrl.isNullOrBlank()) {
            val serverProb = runCatching {
                callSystemOneNoul(systemOneServerUrl, state, question, image)
            }.getOrNull()
            if (serverProb != null) return@withContext serverProb.coerceIn(0f, 1f)
        }

        val prompt = buildCheckPrompt(state, question)
        val probs = scoreViaJniOrHook(prompt, listOf("YES", "NO"))
        if (probs != null && probs.size >= 2) {
            probs[0].coerceIn(0f, 1f)
        } else {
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
        if (!weightsFile.exists()) {
            AndiuseLog.e("D1Adapter", "Missing weights file: ${weightsFile.absolutePath}")
            return@withLock null
        }

        val model = loadedModel ?: run {
            val nativeDir = context.applicationInfo?.nativeLibraryDir
            // Ensure batch/ubatch sizes fit full prompt (+ optional image tokens) in a single pass
            val cfg = LlamaConfig(
                contextSize = 2048,
                batchSize = 1024,
                threads = 4,
                threadsBatch = 4,
                maxTokens = 1
            )
            LlamaModel.load(weightsFile.absolutePath, cfg, nativeDir).also { loadedModel = it }
        }

        if (cancelled.get()) return@withLock null
        return@withLock runCatching { model.scoreOptions(prompt, candidateTokens) }.getOrNull()
    }

    private fun callSystemOneChoice(
        baseUrl: String,
        state: String,
        question: String,
        options: List<DecisionOption>,
        image: ByteArray?
    ): ChoiceResult? {
        val url = URL("${baseUrl.trimEnd('/')}/v1/systemone")
        val payload = JSONObject().apply {
            put("mode", "choice")
            put("model", modelSpec.id)
            put("n_batch", 2048)
            put("n_ubatch", 2048)
            put("prompt", "$state\n\nQuestion: $question")
            put("choices", JSONArray().apply {
                options.forEach { opt ->
                    put(JSONObject().apply {
                        put("id", opt.id)
                        put("label", opt.label)
                    })
                }
            })
            if (image != null && image.isNotEmpty()) {
                put("images", JSONArray().put(Base64.encodeToString(image, Base64.NO_WRAP)))
            }
        }
        val response = postJson(url, payload) ?: return null
        val probsObj = response.optJSONObject("probabilities") ?: return null
        val probMap = LinkedHashMap<String, Float>(options.size)
        var bestId = response.optString("choice", options.first().id)
        var bestProb = -1f
        for (opt in options) {
            val p = probsObj.optDouble(opt.id, 0.0).toFloat().coerceIn(0f, 1f)
            probMap[opt.id] = p
            if (p > bestProb) {
                bestProb = p
                bestId = opt.id
            }
        }
        return ChoiceResult(
            optionId = bestId,
            confidence = bestProb.coerceIn(0f, 1f),
            probabilities = probMap
        )
    }

    private fun callSystemOneNoul(
        baseUrl: String,
        state: String,
        question: String,
        image: ByteArray?
    ): Float? {
        val url = URL("${baseUrl.trimEnd('/')}/v1/systemone")
        val payload = JSONObject().apply {
            put("mode", "noul")
            put("model", modelSpec.id)
            put("n_batch", 2048)
            put("n_ubatch", 2048)
            put("prompt", "$state\n\nQuestion: $question")
            if (image != null && image.isNotEmpty()) {
                put("images", JSONArray().put(Base64.encodeToString(image, Base64.NO_WRAP)))
            }
        }
        val response = postJson(url, payload) ?: return null
        return if (response.has("probability")) {
            response.optDouble("probability", 0.5).toFloat()
        } else {
            response.optDouble("yes", 0.5).toFloat()
        }
    }

    private fun postJson(url: URL, body: JSONObject): JSONObject? {
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 2000
            readTimeout = 5000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
        }
        return try {
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode !in 200..299) return null
            val raw = conn.inputStream.bufferedReader().readText()
            JSONObject(raw)
        } finally {
            conn.disconnect()
        }
    }

    private fun buildChoicePrompt(
        state: String,
        question: String,
        options: List<DecisionOption>
    ): String {
        val sb = StringBuilder()
        sb.append("<|im_start|>system\nSelect the single best option token.<|im_end|>\n")
        sb.append("<|im_start|>user\n")
        sb.append(state).append("\n\n")
        sb.append("Question: ").append(question).append("\n")
        sb.append("Options:\n")
        options.forEachIndexed { idx, opt ->
            sb.append(indexToOptionToken(idx)).append(": ").append(opt.label).append("\n")
        }
        sb.append("<|im_end|>\n<|im_start|>assistant\n")
        return sb.toString()
    }

    private fun buildCheckPrompt(state: String, question: String): String {
        return "<|im_start|>system\nAnswer YES or NO.<|im_end|>\n" +
            "<|im_start|>user\n$state\n\nQuestion: $question<|im_end|>\n" +
            "<|im_start|>assistant\n"
    }

    private fun indexToOptionToken(index: Int): String {
        return ('A'.code + index).toChar().toString()
    }

    private fun uniformFallback(
        options: List<DecisionOption>,
        latencyMs: Long,
        note: String
    ): ChoiceResult {
        val p = 1f / options.size.toFloat()
        val map = options.associate { it.id to p }
        val fallbackId = options.firstOrNull { it.id == "DEFER_TO_BIGGER_MODEL" || it.id == "NONE_DEFER" }?.id
            ?: options.first().id
        return ChoiceResult(
            optionId = fallbackId,
            confidence = 0f,
            probabilities = map,
            latencyMs = latencyMs,
            rawNote = note
        )
    }
}
