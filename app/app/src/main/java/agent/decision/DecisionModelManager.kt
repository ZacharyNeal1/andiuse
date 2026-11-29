package agent.decision

import agent.brain.ModelDownloadProgress
import agent.brain.ModelManager
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

object DecisionModelManager {
    private const val PREFS_NAME = "andiuse_models"
    private const val KEY_SELECTED_DECISION_ID = "selected_decision_model_id"
    private const val KEY_TWO_TIER_ENABLED = "two_tier_action_layer_enabled"
    private const val KEY_CONFIDENCE_THRESHOLD = "decision_confidence_threshold"
    private const val KEY_SYSTEM_ONE_URL = "decision_system_one_server_url"
    private const val DEFAULT_CONFIDENCE_THRESHOLD = 0.75f

    fun decisionModelsDir(context: Context): File {
        return File(ModelManager.modelsDir(context), "decision").apply { mkdirs() }
    }

    fun getWeightsFile(context: Context, spec: DecisionModelSpec): File {
        return File(decisionModelsDir(context), spec.weightsFileName)
    }

    fun getReadoutFile(context: Context, spec: DecisionModelSpec): File? {
        val name = spec.readoutFileName ?: return null
        return File(decisionModelsDir(context), name)
    }

    fun getMmprojFile(context: Context, spec: DecisionModelSpec): File? {
        val name = spec.mmprojFileName ?: return null
        return File(decisionModelsDir(context), name)
    }

    fun getSelectedModel(context: Context): DecisionModelSpec {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedId = prefs.getString(KEY_SELECTED_DECISION_ID, null)
        return DecisionModelSpec.fromId(savedId) ?: DecisionModelSpec.D1_2B
    }

    fun setSelectedModel(context: Context, spec: DecisionModelSpec) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SELECTED_DECISION_ID, spec.id)
            .apply()
    }

    fun isTwoTierEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_TWO_TIER_ENABLED, true)
    }

    fun setTwoTierEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_TWO_TIER_ENABLED, enabled)
            .apply()
    }

    fun getConfidenceThreshold(context: Context): Float {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getFloat(KEY_CONFIDENCE_THRESHOLD, DEFAULT_CONFIDENCE_THRESHOLD)
            .coerceIn(0.30f, 0.95f)
    }

    fun setConfidenceThreshold(context: Context, threshold: Float) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putFloat(KEY_CONFIDENCE_THRESHOLD, threshold.coerceIn(0.30f, 0.95f))
            .apply()
    }

    fun getSystemOneServerUrl(context: Context): String? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_SYSTEM_ONE_URL, null)?.takeIf { it.isNotBlank() }
    }

    fun setSystemOneServerUrl(context: Context, url: String?) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SYSTEM_ONE_URL, url?.trim().orEmpty())
            .apply()
    }

    fun isWeightsDownloaded(context: Context, spec: DecisionModelSpec): Boolean {
        val f = getWeightsFile(context, spec)
        return f.exists() && f.length() >= 1_048_576L
    }

    fun isReadoutDownloaded(context: Context, spec: DecisionModelSpec): Boolean {
        val f = getReadoutFile(context, spec) ?: return true
        return f.exists() && f.length() >= 65_536L
    }

    fun isMmprojDownloaded(context: Context, spec: DecisionModelSpec): Boolean {
        val f = getMmprojFile(context, spec) ?: return false
        return f.exists() && f.length() >= 1_048_576L
    }

    fun isModelReady(context: Context, spec: DecisionModelSpec): Boolean {
        return isWeightsDownloaded(context, spec) && isReadoutDownloaded(context, spec)
    }

    fun downloadedModelIds(context: Context): Set<String> {
        return DecisionModelSpec.entries.filter { isModelReady(context, it) }.map { it.id }.toSet()
    }

    fun deleteModel(context: Context, spec: DecisionModelSpec) {
        listOfNotNull(
            getWeightsFile(context, spec),
            getReadoutFile(context, spec),
            getMmprojFile(context, spec)
        ).forEach { file ->
            if (file.exists()) file.delete()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            if (tmp.exists()) tmp.delete()
        }
    }

    suspend fun downloadModel(
        context: Context,
        spec: DecisionModelSpec,
        includeMmproj: Boolean = false,
        onProgress: (ModelDownloadProgress) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val tasks = mutableListOf<Triple<String, File, Long>>()
            if (!isWeightsDownloaded(context, spec)) {
                tasks.add(Triple(spec.weightsUrl, getWeightsFile(context, spec), spec.weightsSizeBytes))
            }
            if (spec.readoutUrl != null && !isReadoutDownloaded(context, spec)) {
                val readoutFile = getReadoutFile(context, spec)
                if (readoutFile != null) {
                    tasks.add(Triple(spec.readoutUrl, readoutFile, spec.readoutSizeBytes))
                }
            }

            val mmprojFile = getMmprojFile(context, spec)
            val needMmproj = includeMmproj && spec.mmprojUrl != null && mmprojFile != null && !isMmprojDownloaded(context, spec)

            val totalExpected = tasks.sumOf { it.third } + (if (needMmproj) spec.mmprojSizeBytes else 0L)
            var completedBefore = 0L

            for ((url, target, expected) in tasks) {
                downloadFileWithProgress(url, target, expected) { downloaded, fileTotal ->
                    val denom = totalExpected.coerceAtLeast(1L)
                    val overall = ((completedBefore + downloaded).toFloat() / denom).coerceIn(0f, 1f)
                    onProgress(
                        ModelDownloadProgress(
                            isDownloading = true,
                            currentLabel = "Downloading ${target.name}",
                            downloadedBytes = downloaded,
                            totalBytes = fileTotal,
                            overallProgress = overall
                        )
                    )
                }
                completedBefore += expected
            }

            if (needMmproj && spec.mmprojUrl != null && mmprojFile != null) {
                runCatching {
                    downloadFileWithProgress(spec.mmprojUrl, mmprojFile, spec.mmprojSizeBytes) { downloaded, fileTotal ->
                        val denom = totalExpected.coerceAtLeast(1L)
                        val overall = ((completedBefore + downloaded).toFloat() / denom).coerceIn(0f, 1f)
                        onProgress(
                            ModelDownloadProgress(
                                isDownloading = true,
                                currentLabel = "Downloading ${mmprojFile.name} (optional vision)",
                                downloadedBytes = downloaded,
                                totalBytes = fileTotal,
                                overallProgress = overall
                            )
                        )
                    }
                }
            }

            setSelectedModel(context, spec)
            onProgress(
                ModelDownloadProgress(
                    isDownloading = false,
                    currentLabel = "${spec.displayName} Ready",
                    downloadedBytes = totalExpected,
                    totalBytes = totalExpected,
                    overallProgress = 1f
                )
            )
            Result.success(Unit)
        } catch (e: Exception) {
            onProgress(
                ModelDownloadProgress(
                    isDownloading = false,
                    errorMessage = e.message ?: "Download failed"
                )
            )
            Result.failure(e)
        }
    }

    private suspend fun downloadFileWithProgress(
        urlStr: String,
        targetFile: File,
        expectedBytes: Long,
        onChunk: (downloaded: Long, total: Long) -> Unit
    ) {
        val tmpFile = File(targetFile.parentFile, "${targetFile.name}.tmp")
        var currentUrl = urlStr
        var conn: HttpURLConnection? = null
        var redirects = 0
        while (redirects < 6) {
            val url = URL(currentUrl)
            conn = (url.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 20_000
                readTimeout = 60_000
                setRequestProperty("User-Agent", "Andiuse-Android/0.7.0")
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location") ?: break
                conn.disconnect()
                currentUrl = URL(url, loc).toString()
                redirects++
            } else {
                break
            }
        }
        val activeConn = conn ?: throw IllegalStateException("Failed to open connection")
        try {
            val status = activeConn.responseCode
            if (status !in 200..299) {
                throw IllegalStateException("HTTP $status downloading ${targetFile.name}")
            }
            val contentLength = activeConn.contentLengthLong.takeIf { it > 0 } ?: expectedBytes
            val buffer = ByteArray(64 * 1024)
            var downloaded = 0L
            var lastNotify = 0L
            activeConn.inputStream.use { input ->
                FileOutputStream(tmpFile, false).use { output ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastNotify >= 120L) {
                            onChunk(downloaded, contentLength)
                            lastNotify = now
                        }
                    }
                    output.flush()
                }
            }
            onChunk(downloaded, contentLength)
            if (downloaded < 65_536L) {
                tmpFile.delete()
                throw IllegalStateException("Incomplete download for ${targetFile.name} ($downloaded bytes)")
            }
            if (targetFile.exists()) targetFile.delete()
            if (!tmpFile.renameTo(targetFile)) {
                throw IllegalStateException("Failed to save ${targetFile.name}")
            }
        } finally {
            activeConn.disconnect()
        }
    }
}
