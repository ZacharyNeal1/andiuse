package com.nealware.andiuse

import agent.brain.LfmModelSpec
import agent.brain.ModelCatalog
import agent.brain.ModelManager
import agent.decision.ConfirmationOutcome
import agent.decision.DecisionModelManager
import agent.decision.DecisionModelSpec
import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import java.util.Locale

private val AdbBackground = Color(0xFF101010)
private val AdbPanel = Color(0xFF1C1C1E)
private val AdbMuted = Color(0xFF939395)
private val AdbPrimary = Color(0xFFF1F1F1)
private val AdbSuccess = Color(0xFF7CD9A0)

private enum class BottomSheetTab { SETUP, MODELS }

class AdbMainActivity : ComponentActivity() {
    private val runtime get() = (application as AdbApplication).runtime
    private var afterNotifications: (() -> Unit)? = null

    @SuppressLint("InvalidFragmentVersionForActivityResult")
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        val continuation = afterNotifications
        afterNotifications = null
        continuation?.invoke()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = AdbPrimary,
                    onPrimary = AdbBackground,
                    background = AdbBackground,
                    surface = AdbBackground,
                    surfaceVariant = AdbPanel,
                    onSurface = AdbPrimary,
                    onSurfaceVariant = AdbMuted,
                    outline = Color(0xFF363638),
                    secondary = AdbPrimary
                )
            ) {
                Surface(Modifier.fillMaxSize()) { Screen() }
            }
        }
        handleTaskIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleTaskIntent(intent)
    }

    private fun handleTaskIntent(intent: Intent?) {
        val task = intent?.getStringExtra("prompt") ?: intent?.getStringExtra("task")
        AndiuseLog.i("ACTIVITY", "handleTaskIntent: intent=$intent, task=$task")
        if (!task.isNullOrBlank()) {
            intent?.removeExtra("prompt")
            intent?.removeExtra("task")
            requestNotifications {
                AndiuseLog.i("ACTIVITY", "Calling runtime.start: task=$task")
                runtime.start(task)
                moveTaskToBack(true)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        runtime.updatePermissions()
    }

    private fun openOverlaySettings() {
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
            } catch (_: Exception) { }
        }
    }

    private fun openAccessibilitySettings() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (_: Exception) { }
    }

    private fun requestNotifications(continuation: () -> Unit = {}) {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            afterNotifications = continuation
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else continuation()
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun Screen() {
        val state by runtime.state.collectAsState()
        var prompt by rememberSaveable { mutableStateOf("") }
        val ready = state.consent && state.accessibilityReady && state.overlayReady && state.modelReady
        var activeSheet by rememberSaveable { mutableStateOf(if (!ready) BottomSheetTab.SETUP else null) }
        val keyboard = LocalSoftwareKeyboardController.current

        LaunchedEffect(ready, state.active) {
            if (ready && !state.active) activeSheet = null
        }

        Home(
            state = state,
            prompt = prompt,
            onPrompt = { prompt = it.take(4000) },
            ready = ready,
            onSend = {
                if (!ready) activeSheet = BottomSheetTab.SETUP
                else {
                    keyboard?.hide()
                    requestNotifications {
                        runtime.start(prompt)
                        moveTaskToBack(true)
                    }
                }
            },
            onSetup = { activeSheet = BottomSheetTab.SETUP },
            onModels = { activeSheet = BottomSheetTab.MODELS }
        )

        activeSheet?.takeIf { !state.active }?.let { sheet ->
            ModalBottomSheet(
                onDismissRequest = { activeSheet = null },
                containerColor = AdbBackground,
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ) {
                when (sheet) {
                    BottomSheetTab.SETUP -> SetupPanel(
                        state = state,
                        ready = ready,
                        onOpenModels = { activeSheet = BottomSheetTab.MODELS },
                        onDone = { activeSheet = null }
                    )
                    BottomSheetTab.MODELS -> ModelsPanel(
                        state = state,
                        ready = ready,
                        onDone = { activeSheet = null }
                    )
                }
            }
        }

        state.pendingSafetyConfirmation?.let { req ->
            AlertDialog(
                onDismissRequest = { runtime.resolveSafetyConfirmation(ConfirmationOutcome.CANCEL) },
                title = { Text("Confirm Sensitive Action") },
                text = {
                    Text(
                        "${req.actionDescription}\nRisk confidence: ${(req.riskProbability * 100).toInt()}%. Proceed?",
                        color = AdbMuted
                    )
                },
                confirmButton = {
                    Button(onClick = { runtime.resolveSafetyConfirmation(ConfirmationOutcome.CONFIRM) }) {
                        Text("Confirm")
                    }
                },
                dismissButton = {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { runtime.resolveSafetyConfirmation(ConfirmationOutcome.EDIT) }) {
                            Text("Edit")
                        }
                        TextButton(onClick = { runtime.resolveSafetyConfirmation(ConfirmationOutcome.CANCEL) }) {
                            Text("Cancel")
                        }
                    }
                }
            )
        }
    }

    @Composable
    private fun Home(
        state: AdbUiState,
        prompt: String,
        onPrompt: (String) -> Unit,
        ready: Boolean,
        onSend: () -> Unit,
        onSetup: () -> Unit,
        onModels: () -> Unit
    ) {
        val context = LocalContext.current
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .background(AdbBackground)
                .safeDrawingPadding()
                .imePadding()
        ) {
            val compact = maxHeight < 520.dp
            val welcomeSpacing = if (compact || state.taskLog.isNotEmpty()) 26.dp else (maxHeight * .10f).coerceAtMost(96.dp)

            Column(
                Modifier
                    .fillMaxSize()
                    .padding(bottom = if (ready) 104.dp else 64.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 22.dp)
            ) {
                Spacer(Modifier.height(68.dp + welcomeSpacing))
                Text(
                    "What do you want to\ndo today?",
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center,
                    color = AdbPrimary,
                    fontSize = 28.sp,
                    lineHeight = 34.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = (-.6).sp
                )
                Spacer(Modifier.height(30.dp))
                Surface(
                    shape = RoundedCornerShape(26.dp),
                    color = AdbPanel,
                    border = BorderStroke(1.dp, Color(0xFF343436)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(start = 20.dp, end = 12.dp, top = 19.dp, bottom = 12.dp)) {
                        BasicTextField(
                            value = prompt,
                            onValueChange = onPrompt,
                            enabled = !state.active,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 79.dp, max = 170.dp)
                                .padding(end = 8.dp)
                                .semantics { contentDescription = "What should Andiuse do?" },
                            textStyle = TextStyle(color = AdbPrimary, fontSize = 17.sp, lineHeight = 24.sp),
                            cursorBrush = SolidColor(AdbPrimary),
                            maxLines = 6,
                            decorationBox = { inner ->
                                Box {
                                    if (prompt.isEmpty()) Text("Ask anything", color = AdbMuted, fontSize = 17.sp)
                                    inner()
                                }
                            }
                        )
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            val activeModel = if (state.twoTierEnabled && state.selectedDecisionModel.id in state.downloadedDecisionModels) {
                                "${state.selectedDecisionModel.displayName} + ${state.selectedModel.displayName}"
                            } else {
                                state.selectedModel.displayName
                            }
                            Text(
                                text = activeModel,
                                fontSize = 13.sp,
                                color = AdbPrimary,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "v${BuildConfig.VERSION_NAME.substringBefore('-')}",
                                fontSize = 12.sp,
                                color = AdbMuted,
                                softWrap = false,
                                maxLines = 1
                            )
                            Spacer(Modifier.width(10.dp))
                            FilledIconButton(
                                onClick = if (state.active) ({ runtime.stop() }) else onSend,
                                enabled = state.active || (prompt.isNotBlank() && !state.busy),
                                shape = CircleShape,
                                modifier = Modifier
                                    .size(48.dp)
                                    .semantics { contentDescription = if (state.active) "Stop task" else "Start task" },
                                colors = IconButtonDefaults.filledIconButtonColors(
                                    containerColor = AdbPrimary,
                                    contentColor = AdbBackground,
                                    disabledContainerColor = Color(0xFF353537),
                                    disabledContentColor = AdbMuted
                                )
                            ) {
                                if (state.active) Text("■", fontSize = 25.sp, fontWeight = FontWeight.Medium)
                                else {
                                    val arrowColor = LocalContentColor.current
                                    Canvas(Modifier.size(24.dp)) {
                                        val scale = size.width / 24f
                                        val stroke = 2.4f * scale
                                        drawLine(arrowColor, Offset(12f * scale, 19f * scale), Offset(12f * scale, 5f * scale), strokeWidth = stroke, cap = StrokeCap.Round)
                                        drawLine(arrowColor, Offset(5.5f * scale, 11.5f * scale), Offset(12f * scale, 5f * scale), strokeWidth = stroke, cap = StrokeCap.Round)
                                        drawLine(arrowColor, Offset(18.5f * scale, 11.5f * scale), Offset(12f * scale, 5f * scale), strokeWidth = stroke, cap = StrokeCap.Round)
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(18.dp))

                // Assistive Mode Banner: 100% Local Agent & Accessibility Pill
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (state.modelReady) Color(0xFF1B231D) else Color(0xFF261E14),
                    border = BorderStroke(1.dp, if (state.modelReady) Color(0xFF2E4D36) else Color(0xFF5A3E1F)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            val activeModel = if (state.twoTierEnabled && state.selectedDecisionModel.id in state.downloadedDecisionModels) {
                                "${state.selectedDecisionModel.displayName} + ${state.selectedModel.displayName}"
                            } else {
                                state.selectedModel.displayName
                            }
                            Text(
                                if (state.modelReady) "Offline Assistive Agent: $activeModel Ready"
                                else "Offline Assistive Agent: Download Models",
                                color = if (state.modelReady) AdbSuccess else Color(0xFFFFB74D),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                if (state.modelReady) "Free disability assistance · 100% offline"
                                else "Downloads selected decision model & LLM",
                                color = AdbMuted,
                                fontSize = 11.sp
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (state.accessibilityReady) Color(0xFF22432C) else Color(0xFF432D1C)
                        ) {
                            Text(
                                if (state.accessibilityReady) "Active" else "Enable in Settings",
                                color = if (state.accessibilityReady) AdbSuccess else Color(0xFFFFB74D),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))
                TaskLogPanel(state, ready)
                if (state.active) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "Press either volume button to stop",
                        color = AdbMuted,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 5.dp)
                    )
                }
                Spacer(Modifier.height(32.dp))
            }
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(AdbBackground)
                    .padding(horizontal = 22.dp)
                    .padding(bottom = 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (ready) {
                    val activeModel = if (state.twoTierEnabled && state.selectedDecisionModel.id in state.downloadedDecisionModels) {
                        "${state.selectedDecisionModel.displayName} + ${state.selectedModel.displayName}"
                    } else {
                        state.selectedModel.displayName
                    }
                    Text(
                        "100% Offline: $activeModel Ready",
                        color = AdbSuccess,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(6.dp))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(
                        onClick = onSetup,
                        enabled = !state.active,
                        modifier = Modifier.height(48.dp).widthIn(min = 100.dp)
                    ) {
                        Text("Setup", color = if (state.active) AdbMuted else AdbPrimary, fontSize = 14.sp)
                    }
                    TextButton(
                        onClick = onModels,
                        enabled = !state.active,
                        modifier = Modifier.height(48.dp).widthIn(min = 100.dp)
                    ) {
                        Text("Models", color = if (state.active) AdbMuted else AdbPrimary, fontSize = 14.sp)
                    }
                }
            }
        }
    }

    @Composable
    private fun TaskLogPanel(state: AdbUiState, ready: Boolean) {
        val list = rememberLazyListState()
        var followLatest by remember { mutableStateOf(true) }
        var previousCount by remember { mutableIntStateOf(0) }

        LaunchedEffect(list) {
            snapshotFlow { list.isScrollInProgress to list.canScrollForward }.collect { (scrolling, canScroll) ->
                if (scrolling) followLatest = !canScroll
            }
        }
        LaunchedEffect(state.taskLog.size, followLatest) {
            if (state.taskLog.size < previousCount) followLatest = true
            previousCount = state.taskLog.size
            if (followLatest && state.taskLog.isNotEmpty()) list.scrollToItem(state.taskLog.lastIndex)
        }

        Surface(
            shape = RoundedCornerShape(20.dp),
            color = Color(0xFF151517),
            border = BorderStroke(1.dp, Color(0xFF2C2C2E)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Box(Modifier.padding(12.dp)) {
                LazyColumn(
                    state = list,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(if (state.taskLog.isEmpty()) 148.dp else 218.dp)
                        .semantics { contentDescription = "Task log" },
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (state.taskLog.isEmpty()) item {
                        val message = when {
                            state.result.isNotBlank() -> state.result
                            ready && state.message.isNotBlank() -> state.message
                            else -> "Observations, planned actions, results, timing, and local model steps will appear here."
                        }
                        Text(message, color = AdbMuted, fontSize = 12.sp, lineHeight = 16.sp)
                    }
                    items(state.taskLog, key = { it.sequence }) { entry ->
                        val seconds = entry.elapsedMs.coerceAtLeast(0) / 1000
                        val elapsed = String.format(
                            Locale.US,
                            "%02d:%02d.%01d",
                            seconds / 60,
                            seconds % 60,
                            (entry.elapsedMs.coerceAtLeast(0) % 1000) / 100
                        )
                        Text(
                            buildAnnotatedString {
                                withStyle(SpanStyle(color = AdbMuted)) {
                                    append("$elapsed ${entry.category.lowercase(Locale.US)}  ")
                                }
                                append(entry.message)
                            },
                            color = AdbPrimary,
                            fontSize = 12.sp,
                            lineHeight = 16.sp
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun SetupPanel(
        state: AdbUiState,
        ready: Boolean,
        onOpenModels: () -> Unit,
        onDone: () -> Unit
    ) {
        val idle = !state.active && !state.busy

        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text("Setup", fontSize = 28.sp, fontWeight = FontWeight.Medium)

            if (!state.consent) {
                Text("Free Disability Assistance App", fontSize = 18.sp, fontWeight = FontWeight.Medium)
                Text(
                    "Andiuse helps users with motor, visual, and cognitive impairments operate their Android device through natural-language requests.",
                    color = AdbMuted, fontSize = 15.sp, lineHeight = 22.sp
                )
                Text(
                    "Prominent Accessibility Disclosure: Only when you explicitly start a task, Andiuse uses Android's AccessibilityService API to read on-screen UI controls and perform user-requested actions (taps, swipes, text entry, and system navigation). Physical volume buttons act as an instant emergency stop. All AI inference runs 100% offline on-device after initial model downloads; no screen content, passwords, or personal data ever leave your phone.",
                    color = AdbMuted, fontSize = 13.sp, lineHeight = 20.sp
                )
                Button(
                    onClick = {
                        runtime.acceptConsent()
                        requestNotifications()
                    },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Text("Agree and continue")
                }
            } else {
                Text(
                    "Enable Accessibility & Overlay permissions to operate your device offline.",
                    color = AdbMuted, fontSize = 14.sp, lineHeight = 20.sp
                )

                // Card 1: Accessibility Service
                PermissionCard(
                    title = "1. Accessibility Service",
                    description = "Required to observe screen controls and perform user-requested native gestures (taps, swipes, text entry). Hardware volume buttons provide an instant emergency cancel.",
                    isGranted = state.accessibilityReady,
                    actionLabel = if (state.accessibilityReady) "Accessibility Active" else "Enable Accessibility",
                    onAction = ::openAccessibilitySettings
                )

                // Card 2: Display Over Other Apps
                PermissionCard(
                    title = "2. Display Over Other Apps",
                    description = "Displays the yellow edge vignette overlay and live task status during active tasks so you always know when Andiuse is operating.",
                    isGranted = state.overlayReady,
                    actionLabel = if (state.overlayReady) "Overlay Allowed" else "Allow Overlay",
                    onAction = ::openOverlaySettings
                )

                if (!state.modelReady) {
                    OutlinedButton(
                        onClick = onOpenModels,
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) {
                        Text("Continue to Models")
                    }
                }

                if (ready) {
                    Button(onClick = onDone, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                        Text("Done")
                    }
                }

                TextButton(onClick = { runtime.withdrawConsent() }, enabled = idle) {
                    Text("Withdraw consent")
                }
                TextButton(onClick = onDone) {
                    Text("Back to home")
                }
            }
        }
    }

    @Composable
    private fun ModelsPanel(state: AdbUiState, ready: Boolean, onDone: () -> Unit) {
        val context = LocalContext.current
        val idle = !state.active && !state.busy

        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp)
                .padding(top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text("Models", fontSize = 28.sp, fontWeight = FontWeight.Medium)

            Text(
                "Download and switch your offline System 2 reasoning model and fast 2-Tier decision model.",
                color = AdbMuted, fontSize = 14.sp, lineHeight = 20.sp
            )

            // Card 3: Offline System 2 LLM
            ModelSelectionCard(state = state, idle = idle, context = context)

            // Card 4: Fast 2-Tier Decision Models (d1-2B & Ivonnet-0.8B)
            DecisionModelSelectionCard(state = state, idle = idle, context = context)

            if (ready) {
                Button(onClick = onDone, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                    Text("Done")
                }
            }

            TextButton(onClick = onDone) {
                Text("Back to home")
            }
        }
    }

    @Composable
    private fun DecisionModelSelectionCard(
        state: AdbUiState,
        idle: Boolean,
        context: android.content.Context
    ) {
        val selected = state.selectedDecisionModel
        val selectedReady = selected.id in state.downloadedDecisionModels ||
            DecisionModelManager.isModelReady(context, selected)

        Surface(
            color = Color(0xFF1B1B1D),
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, if (selectedReady && state.twoTierEnabled) Color(0xFF355E3B) else Color(0xFF303032)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "4. 2-Tier Decision Engine",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = state.twoTierEnabled,
                        onCheckedChange = { if (idle) runtime.setTwoTierEnabled(it) },
                        enabled = idle
                    )
                }

                Text(
                    "Fast offline Tier-1/Tier-2 action selector (no screenshots by default; defers text input & complex reasoning to System 2).",
                    color = AdbMuted,
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )

                Column {
                    Text(
                        "Confidence threshold: ${"%.2f".format(state.decisionConfidenceThreshold)}",
                        color = AdbPrimary,
                        fontSize = 12.sp
                    )
                    Slider(
                        value = state.decisionConfidenceThreshold,
                        onValueChange = { if (idle) runtime.setDecisionConfidenceThreshold(it) },
                        valueRange = 0.50f..0.95f,
                        enabled = idle
                    )
                }

                for (spec in DecisionModelSpec.entries) {
                    val isSelected = spec == selected
                    val isReady = spec.id in state.downloadedDecisionModels ||
                        DecisionModelManager.isModelReady(context, spec)

                    Surface(
                        onClick = { if (idle) runtime.selectDecisionModel(spec) },
                        enabled = idle,
                        shape = RoundedCornerShape(14.dp),
                        color = if (isSelected) Color(0xFF252529) else Color(0xFF151517),
                        border = BorderStroke(1.dp, if (isSelected) AdbPrimary else Color(0xFF2C2C2E)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(
                                    selected = isSelected,
                                    onClick = { if (idle) runtime.selectDecisionModel(spec) },
                                    enabled = idle
                                )
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        buildString {
                                            append(spec.displayName)
                                            if (isReady) append(" · Ready")
                                        },
                                        color = AdbPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        "${spec.quantizationLabel} · ~${spec.weightsSizeMb + spec.readoutSizeMb} MB · ${spec.repoId}",
                                        color = AdbMuted,
                                        fontSize = 11.sp
                                    )
                                }
                                if (isReady) {
                                    TextButton(
                                        onClick = { runtime.deleteDecisionModel(spec) },
                                        enabled = idle && !state.downloadProgress.isDownloading,
                                        colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFFFF8A65))
                                    ) {
                                        Text("Remove", fontSize = 12.sp)
                                    }
                                } else {
                                    OutlinedButton(
                                        onClick = { runtime.downloadDecisionModel(spec) },
                                        enabled = idle && !state.downloadProgress.isDownloading,
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                                    ) {
                                        Text("Download", fontSize = 12.sp)
                                    }
                                }
                            }
                            Text(
                                spec.description,
                                color = AdbMuted,
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                                modifier = Modifier.padding(start = 12.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun ModelSelectionCard(
        state: AdbUiState,
        idle: Boolean,
        context: android.content.Context
    ) {
        val selected = state.selectedModel
        val lfmDone = selected.id in state.downloadedModels || ModelManager.isLfmDownloaded(context, selected)
        val selectedDownloaded = lfmDone

        Surface(
            color = Color(0xFF1B1B1D),
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, if (selectedDownloaded) Color(0xFF355E3B) else Color(0xFF303032)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("3. Offline AI Models", fontSize = 16.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    if (selectedDownloaded) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFF1B3B2B),
                            modifier = Modifier.padding(start = 8.dp)
                        ) {
                            Text(
                                "✓ Ready",
                                color = AdbSuccess,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }

                Text(
                    "System 2 LLM (used for text entry, complex planning, and fallback). Choose one reasoning model below:",
                    color = AdbMuted,
                    fontSize = 13.sp,
                    lineHeight = 18.sp
                )

                state.deviceCapabilities?.let { caps ->
                    Text(
                        "Device: ${caps.totalRamMb} MB RAM · ${caps.cpuCores} CPU cores · ${caps.availableStorageMb} MB free storage",
                        color = AdbMuted,
                        fontSize = 11.sp
                    )
                }
                if (state.recommendationReason.isNotBlank()) {
                    Text(
                        "Recommended (${state.recommendedModel.displayName}): ${state.recommendationReason}",
                        color = if (state.verifiedByBenchmark) AdbSuccess else Color(0xFFFFD54F),
                        fontSize = 12.sp,
                        lineHeight = 17.sp
                    )
                }

                for (spec in LfmModelSpec.entries) {
                    val isSelected = spec == selected
                    val isRecommended = spec == state.recommendedModel
                    val isLfmDownloaded = spec.id in state.downloadedModels || ModelManager.isLfmDownloaded(context, spec)
                    val isDownloaded = isLfmDownloaded
                    val bench = state.benchmarkResults[spec]

                    Surface(
                        onClick = { if (idle) runtime.selectModel(spec) },
                        enabled = idle,
                        shape = RoundedCornerShape(14.dp),
                        color = if (isSelected) Color(0xFF252529) else Color(0xFF151517),
                        border = BorderStroke(1.dp, if (isSelected) AdbPrimary else Color(0xFF2C2C2E)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(
                                    selected = isSelected,
                                    onClick = { if (idle) runtime.selectModel(spec) },
                                    enabled = idle
                                )
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        buildString {
                                            append(spec.displayName)
                                            if (isRecommended) append(" · Recommended")
                                            if (isDownloaded) append(" · Downloaded")
                                        },
                                        color = AdbPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium
                                    )
                                    Text(
                                        "${spec.quantizationLabel} · ${spec.sizeMb} MB · ~${spec.estimatedRamMb} MB RAM · ${spec.speedLabel}",
                                        color = AdbMuted,
                                        fontSize = 11.sp
                                    )
                                }
                                if (isDownloaded) {
                                    TextButton(
                                        onClick = { runtime.deleteModel(spec) },
                                        enabled = idle && !state.downloadProgress.isDownloading && !state.benchmarkRunning,
                                        colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFFFF8A65))
                                    ) {
                                        Text("Remove", fontSize = 12.sp)
                                    }
                                } else {
                                    OutlinedButton(
                                        onClick = { runtime.downloadModels(spec) },
                                        enabled = idle && !state.downloadProgress.isDownloading,
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                                    ) {
                                        Text("Download", fontSize = 12.sp)
                                    }
                                }
                            }
                            Text(
                                "${spec.intelligenceLabel}. ${spec.tradeOffSummary}",
                                color = AdbMuted,
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                                modifier = Modifier.padding(start = 12.dp)
                            )
                            if (bench != null) {
                                Text(
                                    if (bench.success) {
                                        "Local benchmark: ${"%.1f".format(bench.lfmTokensPerSec)} tok/s · load ${bench.lfmLoadTimeMs}ms"
                                    } else {
                                        "Local benchmark failed: ${bench.errorMessage ?: "error"}"
                                    },
                                    color = if (bench.success) AdbSuccess else Color(0xFFFF8A65),
                                    fontSize = 11.sp,
                                    modifier = Modifier.padding(start = 12.dp)
                                )
                            }
                        }
                    }
                }

                if (state.downloadProgress.isDownloading) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "${state.downloadProgress.currentLabel} (${(state.downloadProgress.overallProgress * 100).toInt()}%)",
                            color = AdbPrimary,
                            fontSize = 12.sp
                        )
                        LinearProgressIndicator(
                            progress = { state.downloadProgress.overallProgress },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                } else if (state.downloadProgress.errorMessage != null) {
                    Text(
                        "Download error: ${state.downloadProgress.errorMessage}",
                        color = Color(0xFFFF8A65),
                        fontSize = 12.sp
                    )
                }

                if (!selectedDownloaded) {
                    Button(
                        onClick = { runtime.downloadModels(selected) },
                        enabled = idle && !state.downloadProgress.isDownloading,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)
                    ) {
                        Text("Download ${selected.displayName} (~${selected.sizeMb} MB)")
                    }
                } else {
                    OutlinedButton(
                        onClick = { runtime.runLocalBenchmark(selected) },
                        enabled = idle && !state.benchmarkRunning,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)
                    ) {
                        Text(if (state.benchmarkRunning) "Running Local Benchmark..." else "Verify with Local Benchmark")
                    }
                }
            }
        }
    }

    @Composable
    private fun PermissionCard(
        title: String,
        description: String,
        isGranted: Boolean,
        actionLabel: String,
        onAction: () -> Unit
    ) {
        Surface(
            color = Color(0xFF1B1B1D),
            shape = RoundedCornerShape(20.dp),
            border = BorderStroke(1.dp, if (isGranted) Color(0xFF355E3B) else Color(0xFF303032)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, fontSize = 16.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    if (isGranted) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = Color(0xFF1B3B2B),
                            modifier = Modifier.padding(start = 8.dp)
                        ) {
                            Text(
                                "✓ Granted",
                                color = AdbSuccess,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
                Text(description, color = AdbMuted, fontSize = 13.sp, lineHeight = 20.sp)
                OutlinedButton(
                    onClick = onAction,
                    colors = if (isGranted) ButtonDefaults.outlinedButtonColors(contentColor = AdbSuccess)
                    else ButtonDefaults.outlinedButtonColors(contentColor = AdbPrimary),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)
                ) {
                    Text(actionLabel)
                }
            }
        }
    }
}
