package agent.decision

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Build
import java.io.ByteArrayOutputStream

data class GridCell(
    val id: String,
    val label: String,
    val xNorm: Float,
    val yNorm: Float
)

/**
 * Coarse numbered overlay grid for `TOUCH` fallback when accessibility bounds
 * are unavailable or non-clickable (e.g. WebViews / custom canvases).
 */
object TouchGridOverlay {
    const val DEFAULT_COLS = 3
    const val DEFAULT_ROWS = 4

    fun buildCells(cols: Int = DEFAULT_COLS, rows: Int = DEFAULT_ROWS): List<GridCell> {
        val cells = ArrayList<GridCell>(cols * rows)
        var idx = 1
        for (r in 0 until rows) {
            val yNorm = (r + 0.5f) / rows.toFloat()
            for (c in 0 until cols) {
                val xNorm = (c + 0.5f) / cols.toFloat()
                cells.add(
                    GridCell(
                        id = "GRID_$idx",
                        label = "Cell $idx (row ${r + 1}, col ${c + 1})",
                        xNorm = xNorm,
                        yNorm = yNorm
                    )
                )
                idx++
            }
        }
        return cells
    }

    fun renderGridOnWebP(
        screenshotBytes: ByteArray,
        cols: Int = DEFAULT_COLS,
        rows: Int = DEFAULT_ROWS
    ): ByteArray {
        val decoded = BitmapFactory.decodeByteArray(screenshotBytes, 0, screenshotBytes.size)
            ?: return screenshotBytes
        val mutable = decoded.copy(Bitmap.Config.ARGB_8888, true)
        decoded.recycle()

        val canvas = Canvas(mutable)
        val w = mutable.width.toFloat()
        val h = mutable.height.toFloat()

        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(180, 255, 234, 0)
            strokeWidth = 3f
            style = Paint.Style.STROKE
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.YELLOW
            textSize = (w / 18f).coerceIn(24f, 48f)
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
        }
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(160, 0, 0, 0)
            style = Paint.Style.FILL
        }

        for (c in 1 until cols) {
            val x = w * c / cols
            canvas.drawLine(x, 0f, x, h, linePaint)
        }
        for (r in 1 until rows) {
            val y = h * r / rows
            canvas.drawLine(0f, y, w, y, linePaint)
        }

        var idx = 1
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val cx = w * (c + 0.5f) / cols
                val cy = h * (r + 0.5f) / rows
                canvas.drawCircle(cx, cy, textPaint.textSize * 0.85f, bgPaint)
                canvas.drawText(idx.toString(), cx, cy + textPaint.textSize * 0.35f, textPaint)
                idx++
            }
        }

        val out = ByteArrayOutputStream()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            mutable.compress(Bitmap.CompressFormat.WEBP_LOSSY, 75, out)
        } else {
            @Suppress("DEPRECATION")
            mutable.compress(Bitmap.CompressFormat.WEBP, 75, out)
        }
        mutable.recycle()
        return out.toByteArray()
    }
}
