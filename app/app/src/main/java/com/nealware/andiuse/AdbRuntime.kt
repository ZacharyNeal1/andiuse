package com.nealware.andiuse

import agent.brain.DeviceCapabilities
import agent.brain.DeviceCapabilityDetector
import agent.brain.LfmModelSpec
import agent.brain.LocalAgentLlmClient
import agent.brain.LocalBenchmarkResult
import agent.brain.LocalModelBenchmark
import agent.brain.ModelDownloadProgress
import agent.brain.ModelManager
import agent.decision.ActionConfirmationGate
import agent.decision.ConfirmationOutcome
import agent.decision.DecisionEngineFactory
import agent.decision.DecisionModelManager
import agent.decision.DecisionModelSpec
import agent.decision.SafetyCheckRequest
import agent.decision.TwoTierActionController
import agent.logging.TaskFileLogger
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
    val downloadedModels: Set<String> = emptySet(),
    val selectedModel: LfmModelSpec = LfmModelSpec.LFM25_1_2B_INSTRUCT,
    val recommendedModel: LfmModelSpec = LfmModelSpec.LFM25_1_2B_INSTRUCT,
    val recommendationReason: String = "",
    val verifiedByBenchmark: Boolean = false,
    val deviceCapabilities: DeviceCapabilities? = null,
    val downloadProgress: ModelDownloadProgress = ModelDownloadProgress(),
    val benchmarkRunning: Boolean = false,
    val benchmarkResults: Map<LfmModelSpec, LocalBenchmarkResult> = emptyMap(),
    val message: String = "Complete setup to begin.",
    val step: Int = 0,
    val result: String = "",
    val notification: String = "Press either volume button or Stop to cancel.",
    val taskStatus: String = "",
    val taskLog: List<TaskLogEntry> = emptyList(),
    val twoTierEnabled: Boolean = true,
    val selectedDecisionModel: DecisionModelSpec = DecisionModelSpec.D1_2B,
    val downloadedDecisionModels: Set<String> = emptySet(),
    val decisionConfidenceThreshold: Float = 0.75f,
    val pendingSafetyConfirmation: SafetyCheckRequest? = null
)

internal class AdbRuntime(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val overlay = TaskOverlay(context)
    private val consent = AccessibilityConsentStore(context)

    private val mutable = MutableStateFlow(buildInitialState())
    val state = mutable.asStateFlow()

    private fun buildInitialState(): AdbUiState {
        val caps = DeviceCapabilityDetector.detect(context)
        val benchmarks = LocalModelBenchmark.loadResults(context)
        val rec = DeviceCapabilityDetector.recommend(caps, benchmarks)
        val selected = ModelManager.getSelectedLfmModel(context)
        return AdbUiState(
            consent = consent.isAccepted(),
            accessibilityReady = AndiuseAccessibilityService.isEnabled(context),
            overlayReady = Settings.canDrawOverlays(context),
            modelReady = ModelManager.isReady(context),
            downloadedModels = ModelManager.downloadedLfmModelIds(context),
            selectedModel = selected,
            recommendedModel = rec.recommended,
            recommendationReason = rec.reason,
            verifiedByBenchmark = rec.verifiedByBenchmark,
            deviceCapabilities = caps,
            benchmarkResults = benchmarks,
            twoTierEnabled = DecisionModelManager.isTwoTierEnabled(context),
            selectedDecisionModel = DecisionModelManager.getSelectedModel(context),
            downloadedDecisionModels = DecisionModelManager.downloadedModelIds(context),
            decisionConfidenceThreshold = DecisionModelManager.getConfidenceThreshold(context)
        )
    }

    @Volatile
    var taskId: String? = null
        private set

    @Volatile
    private var currentPrompt: String = ""

    private var executionJob: Job? = null
    private var downloadJob: Job? = null
    private var benchmarkJob: Job? = null
    private var logSequence = 1
    private var volumeStopMonitor: HardwareVolumeStopMonitor? = null
    @Volatile
    private var activeTwoTierController: TwoTierActionController? = null
    private var pendingConfirmationDeferred: CompletableDeferred<ConfirmationOutcome>? = null

    fun updatePermissions() {
        val a11y = AndiuseAccessibilityService.isEnabled(context)
        val ovl = Settings.canDrawOverlays(context)
        val caps = DeviceCapabilityDetector.detect(context)
        val benchmarks = LocalModelBenchmark.loadResults(context)
        val rec = DeviceCapabilityDetector.recommend(caps, benchmarks)
        val selected = ModelManager.getSelectedLfmModel(context)
        val model = ModelManager.isReady(context)
        val downloaded = ModelManager.downloadedLfmModelIds(context)
        val allReady = consent.isAccepted() && a11y && ovl && model
        mutable.update {
            it.copy(
                accessibilityReady = a11y,
                overlayReady = ovl,
                modelReady = model,
                downloadedModels = downloaded,
                selectedModel = selected,
                recommendedModel = rec.recommended,
                recommendationReason = rec.reason,
                verifiedByBenchmark = rec.verifiedByBenchmark,
                deviceCapabilities = caps,
                benchmarkResults = benchmarks,
                twoTierEnabled = DecisionModelManager.isTwoTierEnabled(context),
                selectedDecisionModel = DecisionModelManager.getSelectedModel(context),
                downloadedDecisionModels = DecisionModelManager.downloadedModelIds(context),
                decisionConfidenceThreshold = DecisionModelManager.getConfidenceThreshold(context),
                message = if (allReady && (it.message == "Complete setup to begin." || it.message == "Enable permissions to begin.")) {
                    "Ready. Enter a task above and tap Start."
                } else it.message
            )
        }
    }

    fun selectModel(spec: LfmModelSpec) {
        if (state.value.active || state.value.downloadProgress.isDownloading) return
        LocalAgentLlmClient.releaseModels()
        ModelManager.setSelectedLfmModel(context, spec, deleteUnusedOthers = false)
        updatePermissions()
    }

    fun deleteModel(spec: LfmModelSpec) {
        if (state.value.active || state.value.downloadProgress.isDownloading || state.value.benchmarkRunning) return
        LocalAgentLlmClient.releaseModels()
        ModelManager.deleteLfmModel(context, spec)
        updatePermissions()
    }

    fun downloadModels(spec: LfmModelSpec) {
        if (downloadJob?.isActive == true || state.value.active) return
        LocalAgentLlmClient.releaseModels()
        downloadJob = scope.launch {
            mutable.update {
                it.copy(
                    busy = true,
                    selectedModel = spec,
                    downloadProgress = ModelDownloadProgress(
                        isDownloading = true,
                        currentLabel = "Preparing download..."
                    )
                )
            }
            ModelManager.downloadSelectedModels(context, spec) { progress ->
                mutable.update { it.copy(downloadProgress = progress) }
            }
            mutable.update { it.copy(busy = false) }
            updatePermissions()
        }
    }

    fun runLocalBenchmark(spec: LfmModelSpec = state.value.selectedModel) {
        if (benchmarkJob?.isActive == true || state.value.active || state.value.downloadProgress.isDownloading) return
        benchmarkJob = scope.launch {
            mutable.update { it.copy(busy = true, benchmarkRunning = true) }
            LocalModelBenchmark.runOnDevice(context, spec)
            mutable.update { it.copy(busy = false, benchmarkRunning = false) }
            updatePermissions()
        }
    }

    fun selectDecisionModel(spec: DecisionModelSpec) {
        if (state.value.downloadProgress.isDownloading) return
        DecisionEngineFactory.release()
        DecisionModelManager.setSelectedModel(context, spec)
        updatePermissions()
    }

    fun downloadDecisionModel(spec: DecisionModelSpec, includeMmproj: Boolean = false) {
        if (downloadJob?.isActive == true || state.value.active) return
        DecisionEngineFactory.release()
        downloadJob = scope.launch {
            mutable.update {
                it.copy(
                    busy = true,
                    selectedDecisionModel = spec,
                    downloadProgress = ModelDownloadProgress(
                        isDownloading = true,
                        currentLabel = "Preparing ${spec.displayName} download..."
                    )
                )
            }
            DecisionModelManager.downloadModel(context, spec, includeMmproj = includeMmproj) { progress ->
                mutable.update { it.copy(downloadProgress = progress) }
            }
            mutable.update { it.copy(busy = false) }
            updatePermissions()
        }
    }

    fun deleteDecisionModel(spec: DecisionModelSpec) {
        if (state.value.active || state.value.downloadProgress.isDownloading) return
        DecisionEngineFactory.release()
        DecisionModelManager.deleteModel(context, spec)
        updatePermissions()
    }

    fun setTwoTierEnabled(enabled: Boolean) {
        DecisionModelManager.setTwoTierEnabled(context, enabled)
        updatePermissions()
    }

    fun setDecisionConfidenceThreshold(threshold: Float) {
        DecisionModelManager.setConfidenceThreshold(context, threshold)
        updatePermissions()
    }

    fun resolveSafetyConfirmation(outcome: ConfirmationOutcome) {
        mutable.update { it.copy(pendingSafetyConfirmation = null) }
        pendingConfirmationDeferred?.complete(outcome)
        pendingConfirmationDeferred = null
    }

    fun bargeIn(reason: String = "Interrupted by voice barge-in.") {
        activeTwoTierController?.bargeIn()
        pendingConfirmationDeferred?.complete(ConfirmationOutcome.CANCEL)
        pendingConfirmationDeferred = null
        mutable.update { it.copy(pendingSafetyConfirmation = null) }
        stop(reason)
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
            check(state.value.modelReady) {
                "Download ${state.value.selectedModel.displayName} in Models first."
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
                val selectedDecision = DecisionModelManager.getSelectedModel(context)
                val useTwoTier = DecisionModelManager.isTwoTierEnabled(context) &&
                    DecisionModelManager.isModelReady(context, selectedDecision)

                if (useTwoTier) {
                    val engine = DecisionEngineFactory.getOrCreate(context, selectedDecision)
                    val fileLogger = TaskFileLogger(context, id, prompt)
                    val gate = ActionConfirmationGate { req ->
                        val deferred = CompletableDeferred<ConfirmationOutcome>()
                        pendingConfirmationDeferred = deferred
                        mutable.update { it.copy(pendingSafetyConfirmation = req) }
                        deferred.await()
                    }
                    val controller = TwoTierActionController.createForService(
                        service = service,
                        decisionEngine = engine,
                        llmClient = llmClient,
                        confidenceThreshold = DecisionModelManager.getConfidenceThreshold(context),
                        confirmationGate = gate
                    )
                    activeTwoTierController = controller
                    controller.run(
                        userGoal = prompt,
                        onLog = { cat, msg, el -> addLog(cat, msg, el) },
                        onStatusUpdate = { status ->
                            overlay.update(id, status)
                            mutable.update { it.copy(taskStatus = status, message = status) }
                        },
                        onTelemetry = { telemetry ->
                            fileLogger.recordDecisionTelemetry(telemetry)
                        },
                        onFinished = { result, success ->
                            fileLogger.finishAndSave(if (success) "COMPLETE" else "FAILED", result, state.value.taskLog)
                            stop(result, id, failed = !success)
                        }
                    )
                } else {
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
                        },
                        onModelOutput = { rawOutput ->
                            overlay.updateStream(id, rawOutput)
                        }
                    )
                }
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

        activeTwoTierController?.bargeIn()
        activeTwoTierController = null
        pendingConfirmationDeferred?.complete(ConfirmationOutcome.CANCEL)
        pendingConfirmationDeferred = null
        mutable.update { it.copy(pendingSafetyConfirmation = null) }

        executionJob?.cancel()
        executionJob = null
        taskId = null

        overlay.stop(currentId)

        AndiuseAccessibilityService.instance?.panicStopListener = null
        volumeStopMonitor?.stop()
        volumeStopMonitor = null

        // Unload heavy LFM model on task completion on <= 4.5 GB devices to keep background RAM low
        val totalRamMb = state.value.deviceCapabilities?.totalRamMb ?: 0L
        if (totalRamMb in 1L..4608L) {
            LocalAgentLlmClient.releaseLfmModel()
        }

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
