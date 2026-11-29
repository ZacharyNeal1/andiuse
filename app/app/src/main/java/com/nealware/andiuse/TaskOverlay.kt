package com.nealware.andiuse

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Shader
import android.hardware.input.InputManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import kotlin.math.ceil

data class UiBounds(val left: Int, val top: Int, val right: Int, val bottom: Int)

/** One noninteractive task window. Its display animation never changes planner input. */
internal class TaskOverlay(context: Context) {
    companion object {
        /** Code-only toggle: set true to stream raw model thinking/output in the yellow vignette. */
        const val SHOW_MODEL_THINKING = true
    }

    private val context = context.applicationContext
    private val windows = this.context.getSystemService(WindowManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val state = OverlayState()
    private var view: StatusView? = null
    private var windowAdded = false
    @Volatile private var regions = emptyList<UiBounds>()

    /** Comparison-only exclusions. The actual screenshot keeps the visible task indicator. */
    fun fingerprintRegions(): List<UiBounds> = if (state.snapshot().visible) regions else emptyList()

    fun start(taskId: String, status: String) {
        checkMainThread()
        state.start(taskId, concise(status))
        try { render() } catch (error: RuntimeException) {
            state.stop(taskId)
            removeQuietly()
            throw error
        }
    }

    fun update(taskId: String, status: String) {
        checkMainThread()
        state.update(taskId, concise(status))
        render(immediate = false)
    }

    /** Thread-safe live model token stream update for the vignette when [SHOW_MODEL_THINKING] is true. */
    fun updateStream(taskId: String, rawOutput: String) {
        if (!SHOW_MODEL_THINKING) return
        val formatted = tailForStream(rawOutput)
        if (formatted.isEmpty()) return
        state.update(taskId, formatted)
        main.post {
            if (state.snapshot().taskId == taskId) render(immediate = true)
        }
    }

    /** Safe on the hardware monitor thread; cleanup errors must never interrupt task Stop. */
    fun stop(taskId: String) {
        if (!state.stop(taskId)) return
        runCatching {
            if (Looper.myLooper() == Looper.getMainLooper()) removeQuietly()
            else main.post {
                // A delayed removal from a previous task cannot remove a newer task's window.
                if (state.snapshot().taskId == null) removeQuietly()
            }
        }
    }

    private fun render(immediate: Boolean = false) {
        checkMainThread()
        val current = state.snapshot()
        if (!current.visible) { removeWindow(); return }
        check(Settings.canDrawOverlays(context)) { "Allow Andiuse to display task progress over other apps." }
        val display = view ?: StatusView(context) { regions = it }.also { view = it }
        display.setStatus(current.status, immediate = immediate)
        display.visibility = View.VISIBLE
        if (!windowAdded) {
            val opacity = if (Build.VERSION.SDK_INT >= 31) {
                minOf(.75f, context.getSystemService(InputManager::class.java).maximumObscuringOpacityForTouch)
            } else .75f
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                alpha = opacity
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                setFitInsetsTypes(0)
                setTitle("Andiuse task progress")
            }
            try {
                windows.addView(display, params)
                windowAdded = true
            } catch (error: RuntimeException) {
                // addView may fail after partially creating a root. Best-effort cleanup;
                // propagate the original failure so the runtime stops the task.
                runCatching { windows.removeViewImmediate(display) }
                throw error
            }
        }
        // Hardware Stop can invalidate state while addView is crossing into WindowManager.
        // Remove in this same Main turn before a stale restoration can draw a frame.
        val latest = state.snapshot()
        if (!latest.visible || latest.generation != current.generation) removeWindow()
    }

    private fun removeWindow() {
        checkMainThread()
        if (!windowAdded) return
        val display = checkNotNull(view)
        display.visibility = View.GONE
        try {
            windows.removeViewImmediate(display)
            windowAdded = false
        } finally {
            // Android may already have detached the window after permission revocation.
            // Do not retain a phantom attachment that prevents a later permitted start.
            if (!display.isAttachedToWindow) windowAdded = false
        }
    }

    private fun removeQuietly() { runCatching { removeWindow() } }
    private fun checkMainThread() = check(Looper.myLooper() == Looper.getMainLooper()) { "Overlay views require the main thread" }

    private fun concise(status: String): String {
        val text = status.replace(Regex("\\s+"), " ").trim().ifEmpty { "Working…" }
        return if (text.codePointCount(0, text.length) <= 140) text else text.substring(0, text.offsetByCodePoints(0, 139)) + "…"
    }

    private fun tailForStream(rawOutput: String): String {
        val text = rawOutput
            .replace("<|im_end|>", "")
            .replace("<think>", "")
            .replace("</think>", " → ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (text.isEmpty()) return ""
        val maxChars = 240
        val count = text.codePointCount(0, text.length)
        return if (count <= maxChars) text
        else "…" + text.substring(text.offsetByCodePoints(0, count - (maxChars - 1)))
    }

    private class StatusView(context: Context, private val updateRegions: (List<UiBounds>) -> Unit) : View(context) {
        private val density = resources.displayMetrics.density
        private val band = 14 * density
        private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
        private var leftGlow: Shader? = null
        private var rightGlow: Shader? = null
        private var topGlow: Shader? = null
        private var bottomGlow: Shader? = null
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(255, 221, 51)
            style = Paint.Style.STROKE
            strokeWidth = density
        }
        private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(255, 241, 170)
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 15f, resources.displayMetrics)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setShadowLayer(2 * density, 0f, density, Color.BLACK)
        }
        private var status = ""
        private var revealed = 0
        private var statusTop = 0
        private var layout: StaticLayout? = null
        private val reveal = object : Runnable {
            override fun run() {
                if (!isAttachedToWindow || revealed >= status.length) return
                revealed += Character.charCount(status.codePointAt(revealed))
                rebuildText()
                invalidate()
                if (revealed < status.length) postDelayed(this, 18)
            }
        }

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            isClickable = false
            isFocusable = false
            setWillNotDraw(false)
        }

        fun setStatus(value: String, immediate: Boolean = false) {
            if (value == status) return
            status = value
            removeCallbacks(reveal)
            if (immediate) {
                revealed = status.length
                rebuildText()
                invalidate()
            } else {
                revealed = 0
                rebuildText()
                invalidate()
                if (isAttachedToWindow) post(reveal)
            }
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            requestApplyInsets()
            if (revealed < status.length) post(reveal)
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(reveal)
            super.onDetachedFromWindow()
        }

        override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
            statusTop = insets.getInsets(WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()).top
            updateComparisonRegions()
            invalidate()
            return insets
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            val yellow = Color.argb(115, 255, 221, 51)
            val clear = Color.argb(0, 255, 221, 51)
            leftGlow = LinearGradient(0f, 0f, band, 0f, yellow, clear, Shader.TileMode.CLAMP)
            rightGlow = LinearGradient(w.toFloat(), 0f, w - band, 0f, yellow, clear, Shader.TileMode.CLAMP)
            topGlow = LinearGradient(0f, 0f, 0f, band, yellow, clear, Shader.TileMode.CLAMP)
            bottomGlow = LinearGradient(0f, h.toFloat(), 0f, h - band, yellow, clear, Shader.TileMode.CLAMP)
            updateComparisonRegions()
            rebuildText()
        }

        private fun updateComparisonRegions() {
            if (width <= 0 || height <= 0) return
            val edgeSize = ceil(band.toDouble()).toInt().coerceAtMost(minOf(width, height))
            val textWidth = minOf((width - 40 * density).toInt(), (480 * density).toInt()).coerceAtLeast(0)
            val textLeft = ((width - textWidth) / 2 - 3 * density).toInt().coerceAtLeast(0)
            val textTop = (statusTop + 7 * density).toInt().coerceIn(0, height - 1)
            val maxLines = if (SHOW_MODEL_THINKING) 4 else 2
            val textBottom = ceil(statusTop + 13 * density + maxLines * textPaint.fontSpacing.toDouble()).toInt().coerceIn(textTop + 1, height)
            updateRegions(listOf(UiBounds(0, 0, edgeSize, height), UiBounds(width - edgeSize, 0, width, height),
                UiBounds(0, 0, width, edgeSize), UiBounds(0, height - edgeSize, width, height),
                UiBounds(textLeft, textTop, (width - textLeft).coerceAtMost(width), textBottom)))
        }

        private fun rebuildText() {
            val textWidth = minOf((width - 40 * density).toInt(), (480 * density).toInt())
            val maxLines = if (SHOW_MODEL_THINKING) 4 else 2
            layout = if (textWidth > 0 && revealed > 0) StaticLayout.Builder.obtain(status, 0, revealed, textPaint, textWidth)
                .setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(false).setMaxLines(maxLines)
                .setEllipsize(TextUtils.TruncateAt.END).build() else null
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            glow.shader = leftGlow
            canvas.drawRect(0f, 0f, band, h, glow)
            glow.shader = rightGlow
            canvas.drawRect(w - band, 0f, w, h, glow)
            glow.shader = topGlow
            canvas.drawRect(0f, 0f, w, band, glow)
            glow.shader = bottomGlow
            canvas.drawRect(0f, h - band, w, h, glow)
            canvas.drawRect(density / 2, density / 2, w - density / 2, h - density / 2, edge)
            layout?.let {
                canvas.save()
                canvas.translate((w - it.width) / 2, statusTop + 10 * density)
                it.draw(canvas)
                canvas.restore()
            }
        }
    }
}
