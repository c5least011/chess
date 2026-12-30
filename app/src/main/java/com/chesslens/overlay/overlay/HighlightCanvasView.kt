package com.chesslens.overlay.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import com.chesslens.overlay.model.ArrowKind
import com.chesslens.overlay.model.MoveArrow
import com.chesslens.overlay.model.MoveQuality
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

class HighlightCanvasView(context: Context) : View(context) {

    private var boardBounds: RectF? = null
    private var cols: Int = 8
    private var rows: Int = 8
    private var bestArrow: MoveArrow? = null
    private var threatArrow: MoveArrow? = null
    private var psychArrow: MoveArrow? = null
    private var badgeSquare: Pair<Int, Int>? = null
    private var badgeQuality: MoveQuality? = null

    private val iconCache = mutableMapOf<MoveQuality, Bitmap?>()

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.5f
        color = Color.argb(120, 0, 230, 118)
    }

    private val bestPaint = arrowPaint(Color.argb(220, 0, 200, 83), dashed = false)
    private val threatPaint = arrowPaint(Color.argb(220, 255, 45, 85), dashed = false)
    private val psychPaint = arrowPaint(Color.argb(220, 255, 190, 0), dashed = true)

    private fun arrowPaint(color: Int, dashed: Boolean) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = 10f
        strokeCap = Paint.Cap.ROUND
        if (dashed) pathEffect = DashPathEffect(floatArrayOf(18f, 12f), 0f)
    }

    private fun getBadgeBitmap(quality: MoveQuality): Bitmap? {
        if (iconCache.containsKey(quality)) return iconCache[quality]
        val resId = context.resources.getIdentifier(quality.drawableName, "drawable", context.packageName)
        val bmp = if (resId != 0) BitmapFactory.decodeResource(context.resources, resId) else null
        iconCache[quality] = bmp
        return bmp
    }

    fun showBadge(bounds: RectF, cols: Int, rows: Int, square: Pair<Int, Int>?, quality: MoveQuality) {
        boardBounds = bounds
        this.cols = cols
        this.rows = rows
        badgeSquare = square
        badgeQuality = quality
        postInvalidate()
    }

    fun showSuggestion(bounds: RectF, cols: Int, rows: Int, best: MoveArrow?, psych: MoveArrow?) {
        boardBounds = bounds
        this.cols = cols
        this.rows = rows
        bestArrow = best
        psychArrow = psych
        postInvalidate()
    }

    fun showThreat(bounds: RectF, cols: Int, rows: Int, threat: MoveArrow?) {
        boardBounds = bounds
        this.cols = cols
        this.rows = rows
        threatArrow = threat
        postInvalidate()
    }

    fun clearHighlights() {
        bestArrow = null
        threatArrow = null
        psychArrow = null
        badgeSquare = null
        badgeQuality = null
        boardBounds = null
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val rect = boardBounds ?: return
        canvas.drawRect(rect, borderPaint)

        val cellW = rect.width() / cols
        val cellH = rect.height() / rows

        bestArrow?.let { drawArrow(canvas, rect, cellW, cellH, it, bestPaint) }
        threatArrow?.let { drawArrow(canvas, rect, cellW, cellH, it, threatPaint) }
        psychArrow?.let { drawArrow(canvas, rect, cellW, cellH, it, psychPaint) }

        val sq = badgeSquare
        val q = badgeQuality
        if (sq != null && q != null) {
            val bmp = getBadgeBitmap(q)
            if (bmp != null) {
                val badgeSize = (cellW * 0.44f).coerceIn(28f, 68f)
                val bx = rect.left + (sq.first + 1f) * cellW - badgeSize * 0.85f
                val by = rect.top + sq.second * cellH - badgeSize * 0.15f
                val dst = RectF(bx, by, bx + badgeSize, by + badgeSize)
                canvas.drawBitmap(bmp, null, dst, null)
            }
        }
    }

    private fun drawArrow(
        canvas: Canvas,
        rect: RectF,
        cellW: Float,
        cellH: Float,
        a: MoveArrow,
        paint: Paint
    ) {
        val sx = rect.left + (a.fromFile + 0.5f) * cellW
        val sy = rect.top + (a.fromRank + 0.5f) * cellH
        val ex = rect.left + (a.toFile + 0.5f) * cellW
        val ey = rect.top + (a.toRank + 0.5f) * cellH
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
