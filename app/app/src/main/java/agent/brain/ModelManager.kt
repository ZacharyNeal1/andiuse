package agent.brain

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class ModelDownloadProgress(
    val isDownloading: Boolean = false,
    val currentLabel: String = "",
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val overallProgress: Float = 0f,
    val errorMessage: String? = null
)

object ModelManager {
    private const val PREFS_NAME = "andiuse_models"
    private const val KEY_SELECTED_LFM_ID = "selected_lfm_id"
    private const val KEY_HAS_USER_SELECTED = "has_user_selected"

    fun modelsDir(context: Context): File {
        return File(context.filesDir, "models").apply { mkdirs() }
    }

    fun getLfmFile(context: Context, spec: LfmModelSpec = getSelectedLfmModel(context)): File {
        return File(modelsDir(context), spec.fileName)
    }

    fun hasUserSelectedModel(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_HAS_USER_SELECTED, false)
    }

    fun getSelectedLfmModel(context: Context): LfmModelSpec {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedId = prefs.getString(KEY_SELECTED_LFM_ID, null)
        val saved = LfmModelSpec.fromId(savedId)
        if (saved != null) return saved
        val caps = DeviceCapabilityDetector.detect(context)
        val benchmarks = LocalModelBenchmark.loadResults(context)
        return DeviceCapabilityDetector.recommend(caps, benchmarks).recommended
    }

    fun setSelectedLfmModel(
        context: Context,
        spec: LfmModelSpec,
        deleteUnusedOthers: Boolean = false
    ) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SELECTED_LFM_ID, spec.id)
            .putBoolean(KEY_HAS_USER_SELECTED, true)
            .apply()
        if (deleteUnusedOthers) {
            deleteUnusedLfmModels(context, keepSpec = spec)
        }
    }

    fun isLfmDownloaded(context: Context, spec: LfmModelSpec = getSelectedLfmModel(context)): Boolean {
        val f = getLfmFile(context, spec)
        return f.exists() && f.length() >= (spec.sizeBytes * 0.90).toLong()
    }

    fun isReady(context: Context): Boolean {
        return isLfmDownloaded(context, getSelectedLfmModel(context))
    }

    fun downloadedLfmModelIds(context: Context): Set<String> {
        return LfmModelSpec.entries.filter { isLfmDownloaded(context, it) }.map { it.id }.toSet()
    }

    fun deleteLfmModel(context: Context, spec: LfmModelSpec) {
        val dir = modelsDir(context)
        val f = File(dir, spec.fileName)
        if (f.exists()) f.delete()
        val tmp = File(dir, "${spec.fileName}.tmp")
        if (tmp.exists()) tmp.delete()
    }

    fun deleteUnusedLfmModels(context: Context, keepSpec: LfmModelSpec) {
        for (spec in LfmModelSpec.entries) {
            if (spec != keepSpec) {
                deleteLfmModel(context, spec)
            }
        }
    }

    suspend fun downloadSelectedModels(
        context: Context,
        spec: LfmModelSpec,
        onProgress: (ModelDownloadProgress) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val needLfm = !isLfmDownloaded(context, spec)
            val totalExpected = if (needLfm) spec.sizeBytes else 0L

            if (needLfm) {
                downloadFileWithProgress(
                    urlStr = spec.downloadUrl,
                    targetFile = getLfmFile(context, spec),
                    expectedBytes = spec.sizeBytes
                ) { downloaded, fileTotal ->
                    val denom = totalExpected.coerceAtLeast(1L)
                    val overall = (downloaded.toFloat() / denom).coerceIn(0f, 1f)
                    onProgress(
                        ModelDownloadProgress(
                            isDownloading = true,
                            currentLabel = "Downloading ${spec.displayName}",
                            downloadedBytes = downloaded,
                            totalBytes = fileTotal,
                            overallProgress = overall
                        )
                    )
                }
            }

            setSelectedLfmModel(context, spec, deleteUnusedOthers = false)
            onProgress(
                ModelDownloadProgress(
                    isDownloading = false,
                    currentLabel = "Ready",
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
            if (downloaded < (expectedBytes * 0.50).toLong()) {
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
