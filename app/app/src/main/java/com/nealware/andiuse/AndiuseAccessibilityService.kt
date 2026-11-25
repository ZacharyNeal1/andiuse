package com.nealware.andiuse

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class UiSelector(val resourceId: String? = null, val text: String? = null, val description: String? = null)

class AndiuseAccessibilityService : AccessibilityService() {

    @Volatile
    var panicStopListener: (() -> Unit)? = null

    @Volatile
    var currentPackage: String = ""
        private set

    @Volatile
    var lastWindowStateChangeTime: Long = 0L
        private set

    @Volatile
    private var lastEmergencyStopTimestamp = 0L

    private val settleWaiters = CopyOnWriteArrayList<CompletableDeferred<Unit>>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        val info = serviceInfo ?: AccessibilityServiceInfo()
        info.flags = info.flags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        serviceInfo = info
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (instance === this) instance = null
        settleWaiters.forEach { it.cancel() }
        settleWaiters.clear()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        settleWaiters.forEach { it.cancel() }
        settleWaiters.clear()
        super.onDestroy()
    }

    override fun onInterrupt() {
        // Accessibility service interrupted
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        agent.stabilizer.UiStabilizer.onAccessibilityEvent(event)
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                event.packageName?.let { currentPackage = it.toString() }
                lastWindowStateChangeTime = SystemClock.elapsedRealtime()
                val waiters = ArrayList(settleWaiters)
                settleWaiters.clear()
                waiters.forEach { it.complete(Unit) }
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                event.packageName?.let { currentPackage = it.toString() }
            }
        }
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            val listener = panicStopListener
            if (listener != null) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    lastEmergencyStopTimestamp = SystemClock.elapsedRealtime()
                    listener.invoke()
                }
                return true // Consume key event to abort the task immediately
            } else if (SystemClock.elapsedRealtime() - lastEmergencyStopTimestamp < 1500L) {
                // Consume trailing key event (e.g. ACTION_UP) right after emergency stop
                return true
            }
        }
        return super.onKeyEvent(event)
    }

    suspend fun waitForWindowState(timeoutMs: Long = 1500L): Boolean {
        if (SystemClock.elapsedRealtime() - lastWindowStateChangeTime < 300L) {
            delay(100)
            return true
        }
        val deferred = CompletableDeferred<Unit>()
        settleWaiters.add(deferred)
        val settled = withTimeoutOrNull(timeoutMs) {
            deferred.await()
            true
        } ?: false
        settleWaiters.remove(deferred)
        delay(100) // Brief frame render settle
        return settled
    }

    suspend fun dispatchTap(x: Float, y: Float): Boolean = suspendCancellableCoroutine { cont ->
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 50)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                if (cont.isActive) cont.resume(true)
            }
            override fun onCancelled(gestureDescription: GestureDescription?) {
                if (cont.isActive) cont.resume(false)
            }
        }, null)
        if (!dispatched && cont.isActive) {
            cont.resume(false)
        }
    }

    suspend fun dispatchSwipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean =
        suspendCancellableCoroutine { cont ->
            val path = Path().apply {
                moveTo(x1, y1)
                lineTo(x2, y2)
            }
            val stroke = GestureDescription.StrokeDescription(path, 0, durationMs.coerceIn(50, 3000))
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            }, null)
            if (!dispatched && cont.isActive) {
                cont.resume(false)
            }
        }

    suspend fun dispatchTapNode(node: AccessibilityNodeInfo): Boolean {
        // Bubble up to clickable parent if the target node itself is not clickable
        val target = findClickableTarget(node)
        val bounds = Rect().also(target::getBoundsInScreen)
        if (bounds.width() > 0 && bounds.height() > 0) {
            return dispatchTap(bounds.exactCenterX(), bounds.exactCenterY())
        }
        return target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    fun setNodeText(node: AccessibilityNodeInfo, text: String): Boolean {
        val target = if (node.isEditable) node else findEditableTarget(node) ?: node
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            return true
        }
        // Fallback: clipboard paste
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("andiuse", text))
            target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            return target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }
        return false
    }

    fun performBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)
    fun performHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)
    fun performRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)

    @RequiresApi(Build.VERSION_CODES.R)
    suspend fun takeScreenshotBitmap(): Bitmap {
        var lastError: Exception? = null
        for (attempt in 0 until 4) {
            try {
                return suspendCancellableCoroutine { cont ->
                    takeScreenshot(
                        Display.DEFAULT_DISPLAY,
                        ContextCompat.getMainExecutor(this),
                        object : TakeScreenshotCallback {
                            override fun onSuccess(screenshotResult: ScreenshotResult) {
                                try {
                                    val hardwareBuffer = screenshotResult.hardwareBuffer
                                    val colorSpace = screenshotResult.colorSpace
                                    val bitmap = Bitmap.wrapHardwareBuffer(hardwareBuffer, colorSpace)
                                        ?.copy(Bitmap.Config.ARGB_8888, false)
                                    hardwareBuffer.close()
                                    if (bitmap != null && cont.isActive) {
                                        cont.resume(bitmap)
                                    } else if (cont.isActive) {
                                        cont.resumeWithException(IllegalStateException("Failed to wrap hardware buffer into bitmap"))
                                    }
                                } catch (e: Exception) {
                                    if (cont.isActive) cont.resumeWithException(e)
                                }
                            }

                            override fun onFailure(errorCode: Int) {
                                if (cont.isActive) {
                                    cont.resumeWithException(IllegalStateException("Accessibility takeScreenshot failed with code $errorCode"))
                                }
                            }
                        }
                    )
                }
            } catch (e: Exception) {
                lastError = e
                delay(600L * (attempt + 1))
            }
        }
        throw lastError ?: IllegalStateException("Failed to take screenshot")
    }

    /**
     * Resolves live node by selector at the exact moment of action dispatch.
     * Evaluates live bounds on screen and bubbles up to clickable parent.
     */
    fun findLiveNode(selector: UiSelector, expectedPackage: String): Pair<AccessibilityNodeInfo, Rect>? {
        fun clean(s: String?) = s?.trim('"', '\'', '“', '”', '‘', '’')
        val targetText = clean(selector.text)
        val targetDesc = clean(selector.description)
        val targetId = clean(selector.resourceId)
        fun searchRoot(root: AccessibilityNodeInfo): Pair<AccessibilityNodeInfo, Rect>? {
            val matches = mutableListOf<AccessibilityNodeInfo>()
            fun matchStr(actual: String, target: String?): Boolean {
                if (target == null) return true
                if (actual.equals(target, ignoreCase = true)) return true
                if (target.length >= 3 && (actual.contains(target, ignoreCase = true) || target.contains(actual, ignoreCase = true))) return true
                return false
            }
            fun matchId(resId: String, target: String?): Boolean {
                if (target == null) return true
                return resId == target || resId.endsWith("/$target") || resId.endsWith(":id/$target") || resId.endsWith(target)
            }

            // 1. Exact node match on all specified fields
            fun searchExact(node: AccessibilityNodeInfo) {
                val resId = node.viewIdResourceName?.toString().orEmpty()
                val text = node.text?.toString().orEmpty()
                val desc = node.contentDescription?.toString().orEmpty()

                val mId = matchId(resId, targetId)
                val mText = targetText == null || text.equals(targetText, ignoreCase = true) || text.equals(selector.text, ignoreCase = true)
                val mDesc = targetDesc == null || desc.equals(targetDesc, ignoreCase = true) || desc.equals(selector.description, ignoreCase = true)
                val hasAny = selector.resourceId != null || selector.text != null || selector.description != null

                if (hasAny && mId && mText && mDesc) {
                    matches.add(node)
                }
                for (i in 0 until node.childCount) {
                    val child = node.getChild(i) ?: continue
                    searchExact(child)
                }
            }
            searchExact(root)

            // 2. Compound view match: ancestor or descendant has targetId, while node has text/desc
            if (matches.isEmpty() && targetId != null && (targetText != null || targetDesc != null)) {
                fun hasIdInFamily(n: AccessibilityNodeInfo): Boolean {
                    var parent = n.parent
                    while (parent != null) {
                        if (matchId(parent.viewIdResourceName?.toString().orEmpty(), targetId)) return true
                        parent = parent.parent
                    }
                    return false
                }
                fun searchCompound(node: AccessibilityNodeInfo) {
                    val text = node.text?.toString().orEmpty()
                    val desc = node.contentDescription?.toString().orEmpty()
                    val mText = targetText == null || matchStr(text, targetText)
                    val mDesc = targetDesc == null || matchStr(desc, targetDesc)
                    if (mText && mDesc && (targetText != null || targetDesc != null)) {
                        if (hasIdInFamily(node) || matchId(node.viewIdResourceName?.toString().orEmpty(), targetId)) {
                            matches.add(node)
                        }
                    }
                    for (i in 0 until node.childCount) {
                        val child = node.getChild(i) ?: continue
                        searchCompound(child)
                    }
                }
                searchCompound(root)
            }

            // 3. Flexible text/desc match if still empty
            if (matches.isEmpty() && (targetText != null || targetDesc != null)) {
                fun searchFlexible(node: AccessibilityNodeInfo) {
                    val text = node.text?.toString().orEmpty()
                    val desc = node.contentDescription?.toString().orEmpty()
                    val mText = targetText == null || matchStr(text, targetText)
                    val mDesc = targetDesc == null || matchStr(desc, targetDesc)
                    if (mText && mDesc) {
                        matches.add(node)
                    }
                    for (i in 0 until node.childCount) {
                        val child = node.getChild(i) ?: continue
                        searchFlexible(child)
                    }
                }
                searchFlexible(root)
            }

            // 4. Flexible math operator fallback if no exact match (e.g. "+" vs "plus" or "op_add")
            if (matches.isEmpty() && selector.text != null) {
                fun searchFuzzy(node: AccessibilityNodeInfo) {
                    val text = node.text?.toString().orEmpty()
                    val desc = node.contentDescription?.toString().orEmpty()
                    val resId = node.viewIdResourceName?.toString().orEmpty()
                    val target = selector.text.lowercase()
                    val isOp = when (target) {
                        "+" -> desc.equals("plus", ignoreCase = true) || resId.endsWith("op_add") || resId.endsWith("add")
                        "-" -> desc.equals("minus", ignoreCase = true) || resId.endsWith("op_sub") || resId.endsWith("sub")
                        "*", "×" -> desc.equals("multiply", ignoreCase = true) || resId.endsWith("op_mul") || resId.endsWith("mul")
                        "/", "÷" -> desc.equals("divide", ignoreCase = true) || resId.endsWith("op_div") || resId.endsWith("div")
                        "=" -> desc.equals("equals", ignoreCase = true) || resId.endsWith("eq") || resId.endsWith("equal")
                        else -> desc.equals(target, ignoreCase = true) || text.equals(target, ignoreCase = true)
                    }
                    if (isOp) matches.add(node)
                    for (i in 0 until node.childCount) {
                        val child = node.getChild(i) ?: continue
                        searchFuzzy(child)
                    }
                }
                searchFuzzy(root)
            }

            // 5. Fallback to resourceId alone if text/desc had no match
            if (matches.isEmpty() && targetId != null) {
                fun searchIdOnly(node: AccessibilityNodeInfo) {
                    val resId = node.viewIdResourceName?.toString().orEmpty()
                    if (matchId(resId, targetId)) {
                        matches.add(node)
                    }
                    for (i in 0 until node.childCount) {
                        val child = node.getChild(i) ?: continue
                        searchIdOnly(child)
                    }
                }
                searchIdOnly(root)
            }

            val target = matches.firstOrNull() ?: return null
            val clickable = findClickableTarget(target)
            val bounds = Rect().also(clickable::getBoundsInScreen)
            return Pair(clickable, bounds)
        }

        val active = rootInActiveWindow
        if (active != null && (expectedPackage.isBlank() || active.packageName?.toString() == expectedPackage || active.packageName?.toString() == "android")) {
            val found = searchRoot(active)
            if (found != null) return found
        }

        for (window in windows) {
            val root = window.root ?: continue
            if (expectedPackage.isNotBlank() && root.packageName?.toString() != expectedPackage && root.packageName?.toString() != "android") continue
            val found = searchRoot(root)
            if (found != null) return found
        }
        return null
    }

    fun readResultText(selector: UiSelector?, expectedPackage: String): String? {
        val root = rootInActiveWindow ?: return null
        if (selector != null) {
            val (node, _) = findLiveNode(selector, expectedPackage) ?: return null
            return node.text?.toString()?.takeIf { it.isNotBlank() }
                ?: node.contentDescription?.toString()?.takeIf { it.isNotBlank() }
        }
        var found: String? = null
        fun search(node: AccessibilityNodeInfo) {
            if (found != null) return
            val id = node.viewIdResourceName?.toString().orEmpty().lowercase()
            val text = node.text?.toString().orEmpty().trim()
            if (text.isNotBlank() && (id.contains("result") || id.contains("display") || id.contains("formula") || id.contains("output"))) {
                found = text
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

    private fun findClickableTarget(node: AccessibilityNodeInfo): AccessibilityNodeInfo {
        if (node.isClickable) return node
        var parent = node.parent
        while (parent != null) {
            if (parent.isClickable) return parent
            parent = parent.parent
        }
        return node
    }

    private fun findEditableTarget(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable) return node
        var parent = node.parent
        while (parent != null) {
            if (parent.isEditable) return parent
            parent = parent.parent
        }
        return null
    }

    companion object {
        @Volatile
        var instance: AndiuseAccessibilityService? = null
            private set

        fun isEnabled(context: Context): Boolean {
            val component = ComponentName(context, AndiuseAccessibilityService::class.java)
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            return enabledServices.split(':').any {
                ComponentName.unflattenFromString(it) == component
            }
        }
    }
}
