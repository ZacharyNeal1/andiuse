package agent.action

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.Settings
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import androidx.annotation.RequiresApi
import agent.model.*
import agent.perception.ScreenParser
import agent.stabilizer.UiStabilizer
import agent.supervisor.SelfHealingSupervisor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

object ActionExecutor {

    // Active Window Settle Poll for App Launch
    suspend fun launchAppAndAwaitSurface(
        service: AccessibilityService,
        packageName: String,
        timeoutMs: Long = 1200L
    ): Boolean = withContext(Dispatchers.Default) {
        val pm = service.packageManager
        val intent = pm.getLaunchIntentForPackage(packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        } ?: Intent(Intent.ACTION_MAIN).apply {
            setPackage(packageName)
            addCategory(Intent.CATEGORY_LAUNCHER)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }

        service.startActivity(intent)

        val start = SystemClock.uptimeMillis()
        while (SystemClock.uptimeMillis() - start < timeoutMs) {
            val root = service.rootInActiveWindow
            if (root != null && root.packageName == packageName) {
                // Target package is in foreground. Wait 200ms for child views to render.
                delay(200)
                return@withContext true
            }
            delay(50)
        }
        true
    }

    // 1. Universal OS Primitives: LAUNCH_APP
    suspend fun launchApp(service: AccessibilityService, appQuery: String): Boolean {
        val pm = service.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val resolveInfos = pm.queryIntentActivities(mainIntent, 0)
        if (resolveInfos.isEmpty()) return false

        val query = appQuery.trim().lowercase()

        // Match candidates
        var bestPkg: String? = null
        var bestScore = 0

        for (info in resolveInfos) {
            val pkg = info.activityInfo.packageName
            val label = info.loadLabel(pm).toString().trim().lowercase()

            val score = when {
                label == query -> 100
                pkg == query -> 90
                label.contains(query) -> 70
                query.contains(label) -> 60
                pkg.contains(query) -> 50
                else -> {
                    val sim = stringSimilarity(query, label)
                    if (sim > 0.6f) (sim * 50).toInt() else 0
                }
            }

            if (score > bestScore) {
                bestScore = score
                bestPkg = pkg
            }
        }

        if (bestPkg == null) {
            val systemAlias = when (query) {
                "alarm", "alarms", "timer", "timers", "stopwatch" -> "clock"
                "sms", "text", "texts", "texting" -> "messages"
                "internet", "web", "browser" -> "chrome"
                else -> null
            }
            if (systemAlias != null) {
                for (info in resolveInfos) {
                    val label = info.loadLabel(pm).toString().trim().lowercase()
                    if (label.contains(systemAlias) || info.activityInfo.packageName.lowercase().contains(systemAlias)) {
                        bestPkg = info.activityInfo.packageName
                        break
                    }
                }
            }
        }

        val targetPkg = bestPkg ?: return false
        return launchAppAndAwaitSurface(service, targetPkg)
    }

    // 2. Universal OS Primitives: OPEN_SYSTEM_PANEL
    fun openSystemPanel(
        service: AccessibilityService,
        panel: SystemPanel,
        targetAppName: String? = null
    ): Boolean {
        if (panel == SystemPanel.QUICK_SETTINGS) {
            return service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
        }

        val intent = when (panel) {
            SystemPanel.APP_INFO -> {
                val pkg = if (!targetAppName.isNullOrBlank()) {
                    resolvePackageName(service, targetAppName) ?: targetAppName.trim()
                } else {
                    service.packageName
                }
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", pkg, null)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            SystemPanel.ALARMS -> {
                Intent(AlarmClock.ACTION_SHOW_ALARMS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            SystemPanel.SETTINGS_MAIN -> {
                Intent(Settings.ACTION_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            SystemPanel.WIFI -> {
                Intent(Settings.ACTION_WIFI_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            SystemPanel.BLUETOOTH -> {
                Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            SystemPanel.NOTIFICATIONS -> {
                Intent(Settings.ACTION_ALL_APPS_NOTIFICATION_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            SystemPanel.QUICK_SETTINGS -> error("Handled above")
        }

        return try {
            service.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    // 3. Universal OS Primitives: GLOBAL_NAV
    fun executeGlobalNav(service: AccessibilityService, navType: NavType): Boolean {
        val action = when (navType) {
            NavType.BACK -> AccessibilityService.GLOBAL_ACTION_BACK
            NavType.HOME -> AccessibilityService.GLOBAL_ACTION_HOME
            NavType.RECENTS -> AccessibilityService.GLOBAL_ACTION_RECENTS
        }
        return service.performGlobalAction(action)
    }

    // 4. Tap Escalation Ladder
    suspend fun executeTap(
        service: AccessibilityService,
        targetId: Int?,
        xNorm: Float?,
        yNorm: Float?,
        snapshot: PerceptionSnapshot,
        supervisor: SelfHealingSupervisor
    ): Boolean {
        UiStabilizer.notifyActionDispatched()

        // Coordinate tap if xNorm and yNorm are provided
        if (targetId == null && xNorm != null && yNorm != null) {
            val metrics = service.resources.displayMetrics
            val px = (xNorm * metrics.widthPixels).coerceIn(0f, metrics.widthPixels.toFloat())
            val py = (yNorm * metrics.heightPixels).coerceIn(0f, metrics.heightPixels.toFloat())
            val tapped = dispatchSingleTap(service, px, py, 65L)
            UiStabilizer.waitForIdle(timeoutMs = 350L, quietPeriodMs = 150L)
            return tapped
        }

        var targetNode = targetId?.let { snapshot.nodeMap[it] } ?: return false

        // Guard: Keyboard Occlusion Guard
        if (snapshot.imeActive && snapshot.imeBounds != null) {
            val centerY = targetNode.bounds.centerY()
            val isOccluded = snapshot.imeBounds.contains(targetNode.bounds.centerX(), centerY) ||
                    (targetNode.bounds.bottom > snapshot.imeBounds.top && targetNode.bounds.top < snapshot.imeBounds.bottom)

            val isInImeWindow = targetNode.packageName?.contains("inputmethod", ignoreCase = true) == true ||
                    targetNode.packageName?.contains("latin", ignoreCase = true) == true ||
                    targetNode.packageName?.contains("keyboard", ignoreCase = true) == true

            if (isOccluded && !isInImeWindow) {
                // Dismiss keyboard
                service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                delay(250L)
                UiStabilizer.waitForIdle(timeoutMs = 500L, quietPeriodMs = 200L)

                // Re-resolve targetNode bounds from updated perception
                val freshSnapshot = ScreenParser.parse(service, supervisor)
                targetNode = targetId.let { freshSnapshot.nodeMap[it] } ?: targetNode
            }
        }

        val preHash = snapshot.structuralHash

        // Tier 1 (Semantic Click)
        targetNode.rawNode?.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        UiStabilizer.waitForIdle(timeoutMs = 350L, quietPeriodMs = 150L)
        val postHashTier1 = ScreenParser.parse(service, supervisor).structuralHash
        if (postHashTier1 != preHash) {
            return true
        }

        // Tier 2 (Parent Click Escalation)
        var parent = targetNode.rawNode?.parent
        var levels = 0
        while (parent != null && levels < 2) {
            if (parent.isClickable) {
                parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                UiStabilizer.waitForIdle(timeoutMs = 350L, quietPeriodMs = 150L)
                val postHashTier2 = ScreenParser.parse(service, supervisor).structuralHash
                if (postHashTier2 != preHash) {
                    return true
                }
                break
            }
            parent = parent.parent
            levels++
        }

        // Tier 3 (Physical Coordinate Gesture)
        val cx = targetNode.bounds.exactCenterX()
        val cy = targetNode.bounds.exactCenterY()
        dispatchSingleTap(service, cx, cy, 65L)
        UiStabilizer.waitForIdle(timeoutMs = 350L, quietPeriodMs = 150L)

        val postHashTier3 = ScreenParser.parse(service, supervisor).structuralHash
        if (postHashTier3 != preHash) {
            return true
        }

        // Silent swallow: screen hash did not change across all 3 tiers
        supervisor.recordDeadNode(preHash, targetNode)
        return false
    }

    // 5. 3-Tier Text Input Escalation Ladder
    suspend fun executeInputText(
        service: AccessibilityService,
        targetNode: SemanticNode?,
        text: String,
        submitEnter: Boolean,
        supervisor: SelfHealingSupervisor
    ): Boolean {
        UiStabilizer.notifyActionDispatched()
        val node = targetNode?.rawNode ?: service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)

        var inputSuccessful = false

        if (node != null) {
            // Tier 1 (Direct Accessibility SetText)
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            val setResult = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            delay(200L)

            val currentText = node.text?.toString().orEmpty()
            if (setResult && (currentText.contains(text) || currentText.isNotBlank())) {
                inputSuccessful = true
            }

            // Tier 2 (Clipboard Paste Fallback)
            if (!inputSuccessful) {
                val cm = service.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("andiuse", text))
                    node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                    val pasteResult = node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                    delay(200L)
                    val afterPaste = node.text?.toString().orEmpty()
                    if (pasteResult && (afterPaste.contains(text) || afterPaste.isNotBlank())) {
                        inputSuccessful = true
                    }
                }
            }
        }

        // Tier 3 (Virtual Keyboard Coordinate Tapper — Unstoppable Fallback)
        if (!inputSuccessful) {
            val imeWindow = service.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            val imeRoot = imeWindow?.root
            if (imeRoot != null) {
                val keyMap = buildImeKeyMap(imeRoot)
                for (ch in text) {
                    val keyCenter = keyMap[ch.lowercaseChar()]
                    if (keyCenter != null) {
                        dispatchSingleTap(service, keyCenter.x, keyCenter.y, 45L)
                        delay(55L)
                    }
                }
                inputSuccessful = true
            }
        }

        // Submit / Enter Handling
        if (submitEnter) {
            var enterTriggered = node?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id) ?: false
            if (!enterTriggered) {
                val imeWindow = service.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
                val imeRoot = imeWindow?.root
                if (imeRoot != null) {
                    val actionKey = findImeActionKey(imeRoot)
                    if (actionKey != null) {
                        val bounds = Rect()
                        actionKey.getBoundsInScreen(bounds)
                        if (bounds.width() > 0 && bounds.height() > 0) {
                            dispatchSingleTap(service, bounds.exactCenterX(), bounds.exactCenterY(), 45L)
                            enterTriggered = true
                        }
                    }
                }
            }
        }

        UiStabilizer.waitForIdle(timeoutMs = 350L, quietPeriodMs = 150L)
        return inputSuccessful
    }

    suspend fun pressImeAction(service: AccessibilityService): Boolean = withContext(Dispatchers.Default) {
        UiStabilizer.notifyActionDispatched()
        val focused = service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        var enterTriggered = focused?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id) ?: false
        if (!enterTriggered) {
            val imeWindow = service.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            val imeRoot = imeWindow?.root
            if (imeRoot != null) {
                val actionKey = findImeActionKey(imeRoot)
                if (actionKey != null) {
                    val bounds = Rect()
                    actionKey.getBoundsInScreen(bounds)
                    if (bounds.width() > 0 && bounds.height() > 0) {
                        dispatchSingleTap(service, bounds.exactCenterX(), bounds.exactCenterY(), 45L)
                        enterTriggered = true
                    }
                }
            }
        }
        UiStabilizer.waitForIdle(timeoutMs = 350L, quietPeriodMs = 150L)
        enterTriggered
    }

    // 6. Reference Implementation: "Drag-and-Brake" Scroll
    @RequiresApi(Build.VERSION_CODES.O)
    suspend fun executeDragAndBrakeScroll(
        service: AccessibilityService,
        bounds: Rect,
        direction: ScrollDirection
    ): Boolean = suspendCancellableCoroutine { cont ->
        UiStabilizer.notifyActionDispatched()
        val cx = bounds.exactCenterX()
        val cy = bounds.exactCenterY()
        val heightSpan = bounds.height() * 0.55f
        val widthSpan = bounds.width() * 0.55f

        val (startX, startY, endX, endY) = when (direction) {
            ScrollDirection.DOWN  -> listOf(cx, cy + heightSpan / 2f, cx, cy - heightSpan / 2f)
            ScrollDirection.UP    -> listOf(cx, cy - heightSpan / 2f, cx, cy + heightSpan / 2f)
            ScrollDirection.RIGHT -> listOf(cx + widthSpan / 2f, cy, cx - widthSpan / 2f, cy)
            ScrollDirection.LEFT  -> listOf(cx - widthSpan / 2f, cy, cx + widthSpan / 2f, cy)
        }

        // Segment 1: Drag from start to end over 280ms, keeping finger down (willContinue = true)
        val dragPath = Path().apply {
            moveTo(startX, startY)
            lineTo(endX, endY)
        }
        val dragStroke = GestureDescription.StrokeDescription(dragPath, 0L, 280L, true)

        // Segment 2: Hold finger effectively stationary at (endX, endY) for 120ms to kill fling inertia
        val brakePath = Path().apply {
            moveTo(endX, endY)
            lineTo(endX, endY + 0.5f)
        }
        val brakeStroke = dragStroke.continueStroke(brakePath, 0L, 120L, false)

        val gesture = GestureDescription.Builder()
            .addStroke(dragStroke)
            .addStroke(brakeStroke)
            .build()

        val dispatched = service.dispatchGesture(
            gesture,
            object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            },
            null
        )
        if (!dispatched && cont.isActive) cont.resume(false)
    }

    private suspend fun dispatchSingleTap(
        service: AccessibilityService,
        x: Float,
        y: Float,
        durationMs: Long = 65L
    ): Boolean = suspendCancellableCoroutine { cont ->
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val dispatched = service.dispatchGesture(
            gesture,
            object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            },
            null
        )
        if (!dispatched && cont.isActive) cont.resume(false)
    }

    private fun buildImeKeyMap(root: AccessibilityNodeInfo): Map<Char, PointF> {
        val map = mutableMapOf<Char, PointF>()
        fun search(node: AccessibilityNodeInfo) {
            val text = node.text?.toString()?.trim()
            val desc = node.contentDescription?.toString()?.trim()
            val candidate = if (!text.isNullOrBlank() && text.length == 1) text
            else if (!desc.isNullOrBlank() && desc.length == 1) desc
            else null

            if (candidate != null) {
                val r = Rect()
                node.getBoundsInScreen(r)
                if (r.width() > 0 && r.height() > 0) {
                    val ch = candidate[0].lowercaseChar()
                    map[ch] = PointF(r.exactCenterX(), r.exactCenterY())
                }
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                search(child)
            }
        }
        search(root)
        return map
    }

    private fun findImeActionKey(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var found: AccessibilityNodeInfo? = null
        val keywords = listOf("search", "send", "done", "enter", "go")
        fun search(node: AccessibilityNodeInfo) {
            if (found != null) return
            val resId = node.viewIdResourceName?.toString().orEmpty().lowercase()
            val text = node.text?.toString().orEmpty().trim().lowercase()
            val desc = node.contentDescription?.toString().orEmpty().trim().lowercase()

            if (resId.contains("key_pos_ime_action") || keywords.any { it == text || it == desc }) {
                found = node
                return
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                search(child)
            }
        }
        search(root)
        return found
    }

    private fun resolvePackageName(service: AccessibilityService, appQuery: String): String? {
        val pm = service.packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
        val resolveInfos = pm.queryIntentActivities(mainIntent, 0)
        val query = appQuery.trim().lowercase()
        return resolveInfos.firstOrNull {
            it.activityInfo.packageName.lowercase() == query ||
                    it.loadLabel(pm).toString().trim().lowercase() == query
        }?.activityInfo?.packageName
    }

    private fun stringSimilarity(s1: String, s2: String): Float {
        val longer = if (s1.length > s2.length) s1 else s2
        val shorter = if (s1.length > s2.length) s2 else s1
        if (longer.isEmpty()) return 1.0f
        val distance = levenshteinDistance(longer, shorter)
        return (longer.length - distance).toFloat() / longer.length.toFloat()
    }

    private fun levenshteinDistance(s1: String, s2: String): Int {
        val dp = Array(s1.length + 1) { IntArray(s2.length + 1) }
        for (i in 0..s1.length) dp[i][0] = i
        for (j in 0..s2.length) dp[0][j] = j
        for (i in 1..s1.length) {
            for (j in 1..s2.length) {
                val cost = if (s1[i - 1] == s2[j - 1]) 0 else 1
                dp[i][j] = minOf(
                    dp[i - 1][j] + 1,
                    dp[i][j - 1] + 1,
                    dp[i - 1][j - 1] + cost
                )
            }
        }
        return dp[s1.length][s2.length]
    }
}
