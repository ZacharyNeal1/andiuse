package com.nealware.andiuse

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
        val ready = state.consent && state.accessibilityReady && state.overlayReady
        var showSetup by rememberSaveable { mutableStateOf(!ready) }
        val keyboard = LocalSoftwareKeyboardController.current

        LaunchedEffect(ready, state.active) {
            if (ready && !state.active) showSetup = false
        }

        Home(
            state = state,
            prompt = prompt,
            onPrompt = { prompt = it.take(4000) },
            ready = ready,
            onSend = {
                if (!ready) showSetup = true
                else {
                    keyboard?.hide()
                    requestNotifications {
                        runtime.start(prompt)
                        moveTaskToBack(true)
                    }
                }
            },
            onSetup = { showSetup = true }
        )

        if (showSetup && !state.active) {
            ModalBottomSheet(
                onDismissRequest = { showSetup = false },
                containerColor = AdbBackground,
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ) {
                SetupPanel(state = state, ready = ready, onDone = { showSetup = false })
            }
        }
    }

    @Composable
    private fun Home(
        state: AdbUiState,
        prompt: String,
        onPrompt: (String) -> Unit,
        ready: Boolean,
        onSend: () -> Unit,
        onSetup: () -> Unit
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
                            val activeModel = agent.brain.LocalGemmaLlmClient.getActiveModelDisplayName(context)
                            Text("100% Local Agent · $activeModel", fontSize = 13.sp, color = AdbPrimary, fontWeight = FontWeight.Medium)
                            Spacer(Modifier.width(12.dp))
                            Text("v${BuildConfig.VERSION_NAME.substringBefore('-')}", fontSize = 12.sp, color = AdbMuted)
                            Spacer(Modifier.weight(1f))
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
                            val activeModel = agent.brain.LocalGemmaLlmClient.getActiveModelDisplayName(context)
                            Text(
                                if (state.modelReady) "100% Local Agent: $activeModel Ready (Offline)"
                                else "100% Local Agent: Model Missing",
                                color = if (state.modelReady) AdbSuccess else Color(0xFFFFB74D),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                if (state.modelReady) "Runs on-device without cloud or accounts"
                                else "Place .task model file in assets or storage",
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
                    val activeModel = agent.brain.LocalGemmaLlmClient.getActiveModelDisplayName(context)
                    Text(
                        if (state.modelReady) "100% Local Agent: $activeModel Ready (Offline)"
                        else "100% Local Agent: Model File Missing",
                        color = if (state.modelReady) AdbSuccess else Color(0xFFFFB74D),
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(6.dp))
                }
                TextButton(
                    onClick = onSetup,
                    enabled = !state.active,
                    modifier = Modifier.height(48.dp).widthIn(min = 100.dp)
                ) {
                    Text("Setup", color = if (state.active) AdbMuted else AdbPrimary, fontSize = 14.sp)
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
    private fun SetupPanel(state: AdbUiState, ready: Boolean, onDone: () -> Unit) {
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
                Text("Autonomous Phone Agent", fontSize = 18.sp, fontWeight = FontWeight.Medium)
                Text(
                    "Andiuse helps you accomplish tasks across apps by observing screen controls and interacting on your behalf.",
                    color = AdbMuted, fontSize = 15.sp, lineHeight = 22.sp
                )
                Text(
                    "Prominent Disclosure: When you start a task, Andiuse uses Android's Accessibility Service API to read controls, capture in-memory visual state, and perform actions (taps, swipes, text entry, system navigation). Physical volume buttons act as an instant emergency stop. 100% on-device inference runs locally. No passwords or private credentials are sent or stored.",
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
                    "Two simple permissions are required to automate actions on your phone without computer or developer settings.",
                    color = AdbMuted, fontSize = 14.sp, lineHeight = 20.sp
                )

                // Card 1: Accessibility Service
                PermissionCard(
                    title = "1. Accessibility Service",
                    description = "Required to read screen controls, take in-memory screenshots, and perform native gestures (taps and swipes). Hardware volume buttons provide an instant emergency cancel.",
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
