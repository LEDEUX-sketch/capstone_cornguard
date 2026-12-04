package com.cornguard.app.ui.scan

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.cornguard.app.R

/**
 * Drawn over the camera preview: dims everything outside the fixed leaf box ([LeafBox]), draws the
 * box (white, or green when every check passes) and shades the grid cells whose part of the photo
 * is unclear (blurry, dark or glare: [CellFlag]). The shading is about photo quality only, never
 * where a disease is.
 */
class LeafBoxOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var boxFraction: Float = 0.8f
        set(value) { field = value; invalidate() }
    var boxCenterY: Float = 0.5f
        set(value) { field = value; invalidate() }

    private var cells: List<CellFlag> = emptyList()
    private var ready = false

    private val density = resources.displayMetrics.density
    private val corner = 16f * density
    private val scrimPaint = Paint().apply { color = Color.argb(140, 0, 0, 0) }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
        color = Color.WHITE
    }
    private val cellPaint = Paint().apply {
        color = ContextCompat.getColor(context, R.color.cg_warning)
        alpha = 110
    }
    private val gridPaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = Color.argb(70, 255, 255, 255)
    }
    private val green = ContextCompat.getColor(context, R.color.cg_accent_green)
    private val box = RectF()
    private val boxPath = Path()

    fun show(cells: List<CellFlag>, ready: Boolean) {
        this.cells = cells
        this.ready = ready
        invalidate()
    }

    fun clear() = show(emptyList(), ready = false)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val b = LeafBox.boxInView(width.toFloat(), height.toFloat(), boxFraction, boxCenterY)
        box.set(b[0], b[1], b[2], b[3])

        boxPath.reset()
        boxPath.fillType = Path.FillType.EVEN_ODD
        boxPath.addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
        boxPath.addRoundRect(box, corner, corner, Path.Direction.CW)
        canvas.drawPath(boxPath, scrimPaint)

        val n = kotlin.math.sqrt(cells.size.toDouble()).toInt()
        if (n > 0 && n * n == cells.size) {
            val cell = box.width() / n
            canvas.save()
            canvas.clipPath(Path().apply { addRoundRect(box, corner, corner, Path.Direction.CW) })
            for (i in cells.indices) {
                if (cells[i] == CellFlag.OK) continue
                val left = box.left + (i % n) * cell
                val top = box.top + (i / n) * cell
                canvas.drawRect(left, top, left + cell, top + cell, cellPaint)
            }
            for (k in 1 until n) {
                canvas.drawLine(box.left + k * cell, box.top, box.left + k * cell, box.bottom, gridPaint)
                canvas.drawLine(box.left, box.top + k * cell, box.right, box.top + k * cell, gridPaint)
            }
            canvas.restore()
        }

        borderPaint.color = if (ready) green else Color.WHITE
        borderPaint.strokeWidth = (if (ready) 5f else 3f) * density
        canvas.drawRoundRect(box, corner, corner, borderPaint)
    }
}
