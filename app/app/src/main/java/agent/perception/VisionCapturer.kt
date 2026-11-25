package agent.perception

import android.accessibilityservice.AccessibilityService
import android.graphics.*
import android.os.Build
import android.view.Display
import androidx.annotation.RequiresApi
import agent.model.SemanticNode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

object VisionCapturer {

    @RequiresApi(Build.VERSION_CODES.R)
    suspend fun captureAnnotatedWebP(
        service: AccessibilityService,
        unlabeledNodes: List<SemanticNode>
    ): ByteArray? = withContext(Dispatchers.Default) {
        val rawResult = takeScreenshotSuspend(service) ?: return@withContext null
        val hwBuffer = rawResult.hardwareBuffer
        val colorSpace = rawResult.colorSpace

        val mutableBitmap = try {
            val hwBitmap = Bitmap.wrapHardwareBuffer(hwBuffer, colorSpace) ?: return@withContext null
            // MUST copy to ARGB_8888 before creating a Canvas; HARDWARE bitmaps crash on Canvas init
            val copy = hwBitmap.copy(Bitmap.Config.ARGB_8888, true)
            hwBitmap.recycle()
            copy
        } finally {
            hwBuffer.close()
        }

        // Draw thin 2px bounding outlines + corner ID tags ONLY on unlabeled/ambiguous nodes
        // so we never occlude tiny icons with massive solid badges
        val canvas = Canvas(mutableBitmap)
        val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FFEA00")
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }
        val tagBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#CC000000")
            style = Paint.Style.FILL
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FFEA00")
            textSize = 26f
            typeface = Typeface.DEFAULT_BOLD
        }

        for (node in unlabeledNodes) {
            val r = node.bounds
            canvas.drawRect(r, boxPaint)
            val label = "${node.id}"
            val textWidth = textPaint.measureText(label)
            val tagRect = RectF(
                r.left.toFloat(),
                (r.top - 32f).coerceAtLeast(0f),
                r.left + textWidth + 12f,
                r.top.toFloat().coerceAtLeast(32f)
            )
            canvas.drawRoundRect(tagRect, 4f, 4f, tagBgPaint)
            canvas.drawText(label, tagRect.left + 6f, tagRect.bottom - 6f, textPaint)
        }

        // Downscale so longest edge is at most 1080px (e.g. 480x1080) and compress as WEBP_LOSSY at quality = 70 (<60KB)
        val maxDim = maxOf(mutableBitmap.width, mutableBitmap.height)
        val scale = (1080f / maxDim.toFloat()).coerceAtMost(1f)
        val targetW = (mutableBitmap.width * scale).toInt()
        val targetH = (mutableBitmap.height * scale).toInt()
        val scaled = Bitmap.createScaledBitmap(mutableBitmap, targetW, targetH, true)
        if (scaled != mutableBitmap) mutableBitmap.recycle()

        val out = ByteArrayOutputStream()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            scaled.compress(Bitmap.CompressFormat.WEBP_LOSSY, 70, out)
        } else {
            @Suppress("DEPRECATION")
            scaled.compress(Bitmap.CompressFormat.WEBP, 70, out)
        }
        scaled.recycle()
        out.toByteArray()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun takeScreenshotSuspend(
        service: AccessibilityService
    ): AccessibilityService.ScreenshotResult? = suspendCancellableCoroutine { cont ->
        service.takeScreenshot(
            Display.DEFAULT_DISPLAY,
            service.mainExecutor,
            object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                    if (cont.isActive) cont.resume(screenshot)
                }
                override fun onFailure(errorCode: Int) {
                    if (cont.isActive) cont.resume(null)
                }
            }
        )
    }
}
