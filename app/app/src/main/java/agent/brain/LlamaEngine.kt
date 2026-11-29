package agent.brain

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn

data class LlamaConfig(
    val contextSize: Int = 1536,
    val batchSize: Int = 256,
    val threads: Int = 4,
    val threadsBatch: Int = 4,
    val temperature: Float = 0.1f,
    val topP: Float = 0.95f,
    val topK: Int = 50,
    val repeatPenalty: Float = 1.1f,
    val maxTokens: Int = 48,
    val stopSequences: List<String> = listOf("<|im_end|>"),
    val useMmap: Boolean = true,
    val useMlock: Boolean = false,
    val gpuLayers: Int = 0
)

data class LlamaGenerationStats(
    val promptTokens: Int,
    val promptEvalMs: Int,
    val generatedTokens: Int,
    val evalMs: Int
) {
    val prefillTokensPerSec: Double
        get() = if (promptEvalMs > 0) (promptTokens * 1000.0) / promptEvalMs else 0.0
    val decodeTokensPerSec: Double
        get() = if (evalMs > 0) (generatedTokens * 1000.0) / evalMs else 0.0
}

class LlamaModel private constructor(
    private var handle: Long
) {
    fun interface TokenCallback {
        fun onToken(piece: String)
    }

    @Volatile
    var lastStats: LlamaGenerationStats? = null
        private set

    val isLoaded: Boolean
        get() = handle != 0L

    fun generate(prompt: String, config: LlamaConfig): String {
        val h = handle
        check(h != 0L) { "LlamaModel is closed" }
        val sb = StringBuilder()
        val raw = nativeGenerate(
            handle = h,
            prompt = prompt,
            maxTokens = config.maxTokens,
            temp = config.temperature,
            topP = config.topP,
            topK = config.topK,
            repeatPenalty = config.repeatPenalty,
            stopSequences = config.stopSequences.toTypedArray(),
            callback = TokenCallback { sb.append(it) }
        )
        if (raw != null && raw.size == 4) {
            lastStats = LlamaGenerationStats(raw[0], raw[1], raw[2], raw[3])
        }
        return sb.toString()
    }

    fun generateStream(prompt: String, config: LlamaConfig): Flow<String> = callbackFlow {
        val h = handle
        check(h != 0L) { "LlamaModel is closed" }
        val raw = nativeGenerate(
            handle = h,
            prompt = prompt,
            maxTokens = config.maxTokens,
            temp = config.temperature,
            topP = config.topP,
            topK = config.topK,
            repeatPenalty = config.repeatPenalty,
            stopSequences = config.stopSequences.toTypedArray(),
            callback = TokenCallback { trySend(it) }
        )
        if (raw != null && raw.size == 4) {
            lastStats = LlamaGenerationStats(raw[0], raw[1], raw[2], raw[3])
        }
        close()
        awaitClose { nativeCancel(h) }
    }.flowOn(Dispatchers.Default)

    fun cancelGeneration() {
        val h = handle
        if (h != 0L) {
            nativeCancel(h)
        }
    }

    /**
     * Evaluates [prompt] in a single prefill pass and returns softmax probabilities
     * over the first token of each string in [candidateTokens].
     */
    fun scoreOptions(prompt: String, candidateTokens: List<String>): FloatArray? {
        val h = handle
        check(h != 0L) { "LlamaModel is closed" }
        if (candidateTokens.isEmpty()) return FloatArray(0)
        return nativeScoreOptions(h, prompt, candidateTokens.toTypedArray())
    }

    fun close() {
        val h = handle
        if (h != 0L) {
            handle = 0L
            nativeFreeModel(h)
        }
    }

    companion object {
        init {
            System.loadLibrary("ggml-base")
            System.loadLibrary("ggml")
            System.loadLibrary("llama")
            System.loadLibrary("andiuse_llama_jni")
        }

        fun load(modelPath: String, config: LlamaConfig, nativeLibDir: String? = null): LlamaModel {
            nativeInitBackend(nativeLibDir)
            val handle = nativeLoadModel(
                modelPath = modelPath,
                nCtx = config.contextSize,
                nBatch = config.batchSize,
                nThreads = config.threads,
                nThreadsBatch = config.threadsBatch,
                useMmap = config.useMmap,
                useMlock = config.useMlock,
                gpuLayers = config.gpuLayers
            )
            check(handle != 0L) { "Failed to load GGUF model from $modelPath" }
            return LlamaModel(handle)
        }

        @JvmStatic
        private external fun nativeInitBackend(nativeLibDir: String?)

        @JvmStatic
        private external fun nativeLoadModel(
            modelPath: String,
            nCtx: Int,
            nBatch: Int,
            nThreads: Int,
            nThreadsBatch: Int,
            useMmap: Boolean,
            useMlock: Boolean,
            gpuLayers: Int
        ): Long

        @JvmStatic
        private external fun nativeFreeModel(handle: Long)

        @JvmStatic
        private external fun nativeCancel(handle: Long)

        @JvmStatic
        private external fun nativeGenerate(
            handle: Long,
            prompt: String,
            maxTokens: Int,
            temp: Float,
            topP: Float,
            topK: Int,
            repeatPenalty: Float,
            stopSequences: Array<String>,
            callback: TokenCallback?
        ): IntArray?

        @JvmStatic
        private external fun nativeScoreOptions(
            handle: Long,
            prompt: String,
            options: Array<String>
        ): FloatArray?
    }
}
