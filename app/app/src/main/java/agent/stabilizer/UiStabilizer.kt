package agent.stabilizer

import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import agent.model.SemanticNode
import kotlinx.coroutines.delay
import java.security.MessageDigest

object UiStabilizer {

    @Volatile
    private var lastSignificantEventTime: Long = SystemClock.elapsedRealtime()

    fun notifyActionDispatched() {
        lastSignificantEventTime = SystemClock.elapsedRealtime()
    }

    fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return

        val className = event.className?.toString().orEmpty()
        if (className == "android.widget.ProgressBar" || className == "android.widget.SeekBar") {
            return
        }

        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> {
                lastSignificantEventTime = SystemClock.elapsedRealtime()
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                val types = event.contentChangeTypes
                // Structural subtree changes
                if ((types and AccessibilityEvent.CONTENT_CHANGE_TYPE_SUBTREE) != 0) {
                    lastSignificantEventTime = SystemClock.elapsedRealtime()
                } else if (types == AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT) {
                    // Check if on editable view
                    val isEditable = try {
                        event.source?.isEditable == true
                    } catch (_: Exception) {
                        false
                    }
                    if (isEditable) {
                        lastSignificantEventTime = SystemClock.elapsedRealtime()
                    }
                }
            }
        }
    }

    suspend fun waitForIdle(timeoutMs: Long = 1500L, quietPeriodMs: Long = 200L): Boolean {
        val start = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime() - start < timeoutMs) {
            val quietDuration = SystemClock.elapsedRealtime() - lastSignificantEventTime
            if (quietDuration >= quietPeriodMs) {
                return true
            }
            val remainingInQuiet = quietPeriodMs - quietDuration
            delay(remainingInQuiet.coerceIn(25L, 100L))
        }
        return false
    }

    fun computeStructuralHash(
        packageName: String,
        windowTitle: String,
        interactiveNodes: List<SemanticNode>
    ): String {
        val sortedNodes = interactiveNodes.sortedWith(
            compareBy<SemanticNode> { it.bounds.top / 20 }
                .thenBy { it.bounds.left / 20 }
                .thenBy { it.resId.orEmpty() }
                .thenBy { it.className.orEmpty() }
        )

        val sb = StringBuilder()
        sb.append(packageName).append("|").append(windowTitle).append("|").append(sortedNodes.size).append("\n")
        for (node in sortedNodes) {
            val qLeft = node.bounds.left / 20
            val qTop = node.bounds.top / 20
            val qRight = node.bounds.right / 20
            val qBottom = node.bounds.bottom / 20
            sb.append("${node.resId}:${node.className}:${node.isChecked}:${node.isEnabled}:$qLeft,$qTop,$qRight,$qBottom\n")
        }
        val md = MessageDigest.getInstance("SHA-256")
        val hashBytes = md.digest(sb.toString().toByteArray(Charsets.UTF_8))
        return hashBytes.joinToString("") { "%02x".format(it) }
    }
}
