package com.nealware.andiuse

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID

internal data class AdbUiState(
    val consent: Boolean = false,
    val busy: Boolean = false,
    val active: Boolean = false,
    val accessibilityReady: Boolean = false,
    val overlayReady: Boolean = false,
    val modelReady: Boolean = false,
    val message: String = "Complete setup to begin.",
    val step: Int = 0,
    val result: String = "",
    val notification: String = "Press either volume button or Stop to cancel.",
    val taskStatus: String = "",
    val taskLog: List<TaskLogEntry> = emptyList()
)

internal class AdbRuntime(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val overlay = TaskOverlay(context)
    private val consent = AccessibilityConsentStore(context)

    private val mutable = MutableStateFlow(
        AdbUiState(
            consent = consent.isAccepted(),
            accessibilityReady = AndiuseAccessibilityService.isEnabled(context),
            overlayReady = Settings.canDrawOverlays(context),
            modelReady = agent.brain.LocalGemmaLlmClient.isModelAvailable(context)
        )
    )
    val state = mutable.asStateFlow()

    @Volatile
    var taskId: String? = null
        private set

    @Volatile
    private var currentPrompt: String = ""

    private var executionJob: Job? = null
    private var logSequence = 1
    private var volumeStopMonitor: HardwareVolumeStopMonitor? = null

    fun updatePermissions() {
        val a11y = AndiuseAccessibilityService.isEnabled(context)
        val ovl = Settings.canDrawOverlays(context)
        val model = agent.brain.LocalGemmaLlmClient.isModelAvailable(context)
        mutable.update { it.copy(accessibilityReady = a11y, overlayReady = ovl, modelReady = model) }
    }

    fun acceptConsent() {
        consent.accept()
        mutable.update {
            it.copy(
                consent = true,
                message = "Enable permissions to begin."
            )
        }
        updatePermissions()
    }

    fun withdrawConsent() {
        stop("Consent withdrawn.")
        consent.withdraw()
        mutable.update { it.copy(consent = false) }
    }

    fun addLog(category: String, message: String, elapsedMs: Long = 0L) {
        if (category == "error") {
            AndiuseLog.e(category, message, elapsedMs)
        } else {
            AndiuseLog.i(category, message, elapsedMs)
        }
        val entry = TaskLogEntry(
            sequence = logSequence++,
            elapsedMs = elapsedMs,
            category = category,
            message = message
        )
        mutable.update { it.copy(taskLog = it.taskLog + entry) }
    }

    fun start(prompt: String) {
        if (taskId != null) return
        try {
            updatePermissions()
            check(consent.isAccepted()) { "Review the disclosure first" }
            check(state.value.accessibilityReady) { "Enable Andiuse in Accessibility Settings first." }
            check(state.value.overlayReady) { "Allow display over other apps first." }
            check(state.value.modelReady || BuildConfig.DEBUG) {
                "FunctionGemma model file '${agent.brain.LocalGemmaLlmClient.MODEL_FILE_NAME}' not found in assets or app storage."
            }
            require(prompt.isNotBlank() && prompt.length <= 4000) { "Enter a task of up to 4,000 characters" }

            val service = AndiuseAccessibilityService.instance
                ?: error("Andiuse Accessibility Service is enabled in Settings but not connected. Re-toggle in Accessibility Settings.")

            val currentId = UUID.randomUUID().toString()
            taskId = currentId
            currentPrompt = prompt
            logSequence = 1

            AndiuseLog.i("TASK", "[TASK:START] id=$currentId prompt=\"$prompt\"")

            // Hardware emergency panic stop listener (primary: accessibility key filtering)
            service.panicStopListener = {
                stop("Task cancelled by volume button.", currentId)
            }

            // Redundant hardware volume observer (secondary: fallback for hardware changes)
            volumeStopMonitor?.stop()
            volumeStopMonitor = HardwareVolumeStopMonitor(context) {
                stop("Task cancelled by volume button.", currentId)
            }.also { it.start() }

            mutable.update {
                it.copy(
                    active = true,
                    step = 0,
                    result = "",
                    message = "Starting. Press either volume button to stop.",
                    notification = "Starting · Press either volume button to stop",
                    taskStatus = "Starting task",
                    taskLog = emptyList()
                )
            }

            addLog("task", "Request: ${prompt.trim()}")
            addLog("task", "Started. 100% Local Native accessibility agent active.")

            overlay.start(currentId, "Starting task")

            if (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
            ) {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, AdbControlService::class.java)
                        .setAction(AdbControlService.START)
                        .putExtra("taskId", currentId)
                )
            }
        } catch (error: Exception) {
            android.util.Log.e("AdbRuntime", "start failed", error)
            stop(error.message ?: "Could not start")
        }
    }

    fun execute(id: String) {
        if (taskId != id || executionJob != null) return
        val service = AndiuseAccessibilityService.instance ?: run {
            stop("Accessibility service not connected", id, failed = true)
            return
        }
        val prompt = currentPrompt
        executionJob = scope.launch {
            val startTime = SystemClock.elapsedRealtime()
            try {
                overlay.update(id, "Agent ready")
                addLog("agent", "Agent orchestrator starting", SystemClock.elapsedRealtime() - startTime)
                val llmClient = agent.brain.createDefaultLlmClient(context)
                val orchestrator = agent.brain.AgentOrchestrator(
                    context = context,
                    service = service,
                    llmClient = llmClient
                )
                orchestrator.run(
                    taskId = id,
                    userPrompt = prompt,
                    onLog = { cat, msg, el ->
                        addLog(cat, msg, el)
                    },
                    onStatusUpdate = { status ->
                        overlay.update(id, status)
                        mutable.update { it.copy(taskStatus = status, message = status) }
                    },
                    onFinished = { result, success ->
                        stop(result, id, failed = !success)
                    }
                )
            } catch (e: CancellationException) {
                // Task cancelled
            } catch (e: Exception) {
                addLog("error", "Execution error: ${e.message}", SystemClock.elapsedRealtime() - startTime)
                stop("Error: ${e.message}", id, failed = true)
            }
        }
    }

    fun stop(message: String = "Stopped", expectedId: String? = null, failed: Boolean = false) {
        val currentId = taskId ?: return
        if (expectedId != null && expectedId != currentId) return

        executionJob?.cancel()
        executionJob = null
        taskId = null

        overlay.stop(currentId)

        AndiuseAccessibilityService.instance?.panicStopListener = null
        volumeStopMonitor?.stop()
        volumeStopMonitor = null

        val statusTag = if (failed) "[TASK:FAIL]" else "[TASK:STOP]"
        AndiuseLog.i("TASK", "$statusTag id=$currentId: $message")

        addLog(if (failed) "error" else "task", message)

        mutable.update {
            it.copy(
                active = false,
                busy = false,
                result = message,
                message = message,
                taskStatus = if (failed) "Failed" else "Stopped"
            )
        }

        try {
            context.stopService(Intent(context, AdbControlService::class.java))
        } catch (_: Exception) {}
    }
}
