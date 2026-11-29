package agent.logging

import android.content.Context
import android.util.Base64
import agent.decision.StepTelemetry
import agent.model.AgentDecision
import agent.model.StateCheckpoint
import com.nealware.andiuse.AndiuseLog
import com.nealware.andiuse.TaskLogEntry
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class TaskFileLogger(
    private val context: Context,
    val taskId: String,
    val userPrompt: String
) {
    private val startedAt = System.currentTimeMillis()
    private val turns = JSONArray()
    private val decisionTelemetry = JSONArray()

    private var totalPerceptionMs = 0L
    private var totalLlmMs = 0L
    private var totalActionMs = 0L
    private var totalStabilizeMs = 0L
    private var isFinished = false

    fun recordTurn(
        step: Int,
        settleMs: Long,
        perceptionMs: Long,
        llmMs: Long,
        actionMs: Long,
        checkpoints: List<StateCheckpoint>,
        scratchpad: String,
        perceptionTree: String,
        screenshotWebP: ByteArray?,
        decision: AgentDecision?,
        error: String? = null
    ) {
        totalStabilizeMs += settleMs
        totalPerceptionMs += perceptionMs
        totalLlmMs += llmMs
        totalActionMs += actionMs

        val turnObj = JSONObject().apply {
            put("step", step)
            put("timestamp", System.currentTimeMillis())
            put("timings", JSONObject().apply {
                put("settleMs", settleMs)
                put("perceptionMs", perceptionMs)
                put("llmMs", llmMs)
                put("actionMs", actionMs)
                put("turnTotalMs", settleMs + perceptionMs + llmMs + actionMs)
            })

            val cpArr = JSONArray()
            checkpoints.forEach { cpArr.put(it.toJson()) }
            put("checkpoints", cpArr)

            put("scratchpad", scratchpad)
            put("perceptionTree", perceptionTree)

            if (screenshotWebP != null && screenshotWebP.isNotEmpty()) {
                val base64 = Base64.encodeToString(screenshotWebP, Base64.NO_WRAP)
                put("screenshotBase64", base64)
            }

            if (decision != null) {
                put("decision", decision.toJson())
            }

            if (!error.isNullOrBlank()) {
                put("error", error)
            }
        }

        turns.put(turnObj)
    }

    fun recordDecisionTelemetry(telemetry: StepTelemetry) {
        totalLlmMs += telemetry.latencyMs
        decisionTelemetry.put(telemetry.toJson())
    }

    @Synchronized
    fun finishAndSave(
        finalStatus: String, // "COMPLETE", "FAILED", "STOPPED", etc.
        resultMessage: String,
        taskLogs: List<TaskLogEntry> = emptyList()
    ): File? {
        if (isFinished) return null
        isFinished = true

        val endedAt = System.currentTimeMillis()
        val totalDurationMs = endedAt - startedAt

        val timingsSummary = JSONObject().apply {
            put("totalDurationMs", totalDurationMs)
            put("totalPerceptionMs", totalPerceptionMs)
            put("totalLlmMs", totalLlmMs)
            put("totalActionMs", totalActionMs)
            put("totalStabilizeMs", totalStabilizeMs)
            if (totalDurationMs > 0) {
                put("perceptionPct", "%.1f%%".format(Locale.US, (totalPerceptionMs * 100.0) / totalDurationMs))
                put("llmPct", "%.1f%%".format(Locale.US, (totalLlmMs * 100.0) / totalDurationMs))
                put("actionPct", "%.1f%%".format(Locale.US, (totalActionMs * 100.0) / totalDurationMs))
                put("stabilizePct", "%.1f%%".format(Locale.US, (totalStabilizeMs * 100.0) / totalDurationMs))
            }
        }

        val logsArr = JSONArray()
        taskLogs.forEach { entry ->
            logsArr.put(JSONObject().apply {
                put("seq", entry.sequence)
                put("elapsedMs", entry.elapsedMs)
                put("category", entry.category)
                put("message", entry.message)
            })
        }

        val root = JSONObject().apply {
            put("taskId", taskId)
            put("userPrompt", userPrompt)
            put("startedAtIso", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US).format(Date(startedAt)))
            put("endedAtIso", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US).format(Date(endedAt)))
            put("durationMs", totalDurationMs)
            put("finalStatus", finalStatus)
            put("resultMessage", resultMessage)
            put("totalSteps", maxOf(turns.length(), decisionTelemetry.length()))
            put("timingsSummary", timingsSummary)
            put("turns", turns)
            put("decisionTelemetry", decisionTelemetry)
            put("taskLogs", logsArr)
        }

        return try {
            val externalDir = context.getExternalFilesDir(null)?.let { File(it, "tasks") }
            val targetDir = if (externalDir != null && (externalDir.exists() || externalDir.mkdirs())) {
                externalDir
            } else {
                File(context.filesDir, "tasks").also { it.mkdirs() }
            }

            val file = File(targetDir, "$taskId.json")
            file.writeText(root.toString(2), Charsets.UTF_8)

            AndiuseLog.i("JOURNAL", "Task trace saved: ${file.absolutePath} (${file.length()} bytes)")
            AndiuseLog.i(
                "TIMING",
                "Total: ${totalDurationMs}ms | LLM: ${totalLlmMs}ms (${timingsSummary.optString("llmPct", "0%")}) | " +
                    "UI Perception: ${totalPerceptionMs}ms (${timingsSummary.optString("perceptionPct", "0%")}) | " +
                    "Actions: ${totalActionMs}ms (${timingsSummary.optString("actionPct", "0%")})"
            )
            file
        } catch (e: Exception) {
            AndiuseLog.e("JOURNAL", "Failed to save task trace to disk: ${e.message}", e)
            null
        }
    }
}
