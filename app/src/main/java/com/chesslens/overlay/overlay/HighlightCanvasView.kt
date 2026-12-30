package com.chesslens.overlay.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import com.chesslens.overlay.model.ArrowKind
import com.chesslens.overlay.model.MoveArrow
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

class HighlightCanvasView(context: Context) : View(context) {

    private var boardBounds: RectF? = null
    private var cols: Int = 8
    private var rows: Int = 8
    private var arrows: List<MoveArrow> = emptyList()

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
        color = Color.argb(140, 0, 230, 118)
    }

    private val bestPaint = arrowPaint(Color.argb(215, 0, 200, 83), dashed = false)
    private val threatPaint = arrowPaint(Color.argb(215, 255, 23, 68), dashed = false)
    private val psychPaint = arrowPaint(Color.argb(215, 255, 171, 0), dashed = true)

    private fun arrowPaint(color: Int, dashed: Boolean) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = 10f
        strokeCap = Paint.Cap.ROUND
        if (dashed) pathEffect = DashPathEffect(floatArrayOf(18f, 12f), 0f)
    }

    fun update(bounds: RectF, cols: Int, rows: Int, newArrows: List<MoveArrow>) {
        boardBounds = bounds
        this.cols = cols
        this.rows = rows
        arrows = newArrows
        postInvalidate()
    }

    fun clearHighlights() {
        arrows = emptyList()
        boardBounds = null
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val rect = boardBounds ?: return
        canvas.drawRect(rect, borderPaint)

        val cellW = rect.width() / cols
        val cellH = rect.height() / rows

        for (a in arrows) {
            val sx = rect.left + (a.fromFile + 0.5f) * cellW
            val sy = rect.top + (a.fromRank + 0.5f) * cellH
            val ex = rect.left + (a.toFile + 0.5f) * cellW
            val ey = rect.top + (a.toRank + 0.5f) * cellH
            val paint = when (a.kind) {
                ArrowKind.BEST_MOVE -> bestPaint
                ArrowKind.THREAT -> threatPaint
                ArrowKind.PSYCH_TRAP -> psychPaint
            }
            drawArrow(canvas, sx, sy, ex, ey, paint)
        }
    }

    private fun drawArrow(canvas: Canvas, sx: Float, sy: Float, ex: Float, ey: Float, paint: Paint) {
        canvas.drawLine(sx, sy, ex, ey, paint)
        val angle = atan2((ey - sy).toDouble(), (ex - sx).toDouble())
        val headLen = 28.0
        val headAngle = Math.toRadians(28.0)

        val x1 = ex - headLen * cos(angle - headAngle)
        val y1 = ey - headLen * sin(angle - headAngle)
        val x2 = ex - headLen * cos(angle + headAngle)
        val y2 = ey - headLen * sin(angle + headAngle)

        val headPaint = Paint(paint).apply {
            pathEffect = null
            style = Paint.Style.FILL
        }
        val path = Path().apply {
            moveTo(ex, ey)
            lineTo(x1.toFloat(), y1.toFloat())
            lineTo(x2.toFloat(), y2.toFloat())
            close()
        }
        canvas.drawPath(path, headPaint)
    }
}
