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
    private var showBorder = false

    private var flagShowBadge = true
    private var flagShowSuggestion = true
    private var flagShowThreat = true

    private val iconCache = mutableMapOf<MoveQuality, Bitmap?>()

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = Color.argb(110, 0, 230, 118)
    }

    private val bestPaint = arrowPaint(Color.argb(230, 0, 210, 90), dashed = false)
    private val threatPaint = arrowPaint(Color.argb(230, 255, 45, 85), dashed = false)
    private val psychPaint = arrowPaint(Color.argb(225, 255, 195, 0), dashed = true)

    private fun arrowPaint(color: Int, dashed: Boolean) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeWidth = 11f
        strokeCap = Paint.Cap.ROUND
        if (dashed) pathEffect = DashPathEffect(floatArrayOf(18f, 12f), 0f)
    }

    private fun fillPaint(baseColor: Int, alpha: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(alpha, Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor))
        style = Paint.Style.FILL
    }

    private fun strokePaint(baseColor: Int, alpha: Int, width: Float = 4f) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(alpha, Color.red(baseColor), Color.green(baseColor), Color.blue(baseColor))
        style = Paint.Style.STROKE
        strokeWidth = width
    }

    private fun getBadgeBitmap(quality: MoveQuality): Bitmap? {
        if (iconCache.containsKey(quality)) return iconCache[quality]
        val resId = context.resources.getIdentifier(quality.drawableName, "drawable", context.packageName)
        val bmp = if (resId != 0) BitmapFactory.decodeResource(context.resources, resId) else null
        iconCache[quality] = bmp
        return bmp
    }

    fun updateLayerState(
        bounds: RectF?,
        cols: Int,
        rows: Int,
        best: MoveArrow?,
        psych: MoveArrow?,
        threat: MoveArrow?,
        badgeSq: Pair<Int, Int>?,
        quality: MoveQuality?,
        showBadge: Boolean,
        showSuggestion: Boolean,
        showThreat: Boolean,
        drawBoardBorder: Boolean = false
    ) {
        boardBounds = bounds
        this.cols = cols
        this.rows = rows
        bestArrow = best
        psychArrow = psych
        threatArrow = threat
        badgeSquare = badgeSq
        badgeQuality = quality
        flagShowBadge = showBadge
        flagShowSuggestion = showSuggestion
        flagShowThreat = showThreat
        showBorder = drawBoardBorder
        postInvalidate()
    }

    fun setVisibilityFlags(showBadge: Boolean, showSuggestion: Boolean, showThreat: Boolean) {
        flagShowBadge = showBadge
        flagShowSuggestion = showSuggestion
        flagShowThreat = showThreat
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

    private fun squareRect(rect: RectF, cellW: Float, cellH: Float, file: Int, rank: Int): RectF {
        val l = rect.left + file * cellW
        val t = rect.top + rank * cellH
        return RectF(l, t, l + cellW, t + cellH)
    }

    private fun tintSquare(canvas: Canvas, sqRect: RectF, color: Int, fillAlpha: Int, borderAlpha: Int) {
        canvas.drawRect(sqRect, fillPaint(color, fillAlpha))
        canvas.drawRect(sqRect, strokePaint(color, borderAlpha, 3.5f))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val rect = boardBounds ?: return
        if (showBorder) {
            canvas.drawRect(rect, borderPaint)
        }

        val cellW = rect.width() / cols
        val cellH = rect.height() / rows

        // 1. Highlight squares under Suggestion / Threat arrows
        if (flagShowSuggestion) {
            bestArrow?.let {
                val c = Color.rgb(0, 210, 90)
                tintSquare(canvas, squareRect(rect, cellW, cellH, it.fromFile, it.fromRank), c, 55, 160)
                tintSquare(canvas, squareRect(rect, cellW, cellH, it.toFile, it.toRank), c, 80, 200)
            }
            psychArrow?.let {
                val c = Color.rgb(255, 195, 0)
                tintSquare(canvas, squareRect(rect, cellW, cellH, it.toFile, it.toRank), c, 60, 170)
            }
        }

        if (flagShowThreat) {
            threatArrow?.let {
                val c = Color.rgb(255, 45, 85)
                tintSquare(canvas, squareRect(rect, cellW, cellH, it.toFile, it.toRank), c, 70, 190)
            }
        }

        // 2. Highlight evaluated square with its MoveQuality color
        if (flagShowBadge) {
            val sq = badgeSquare
            val q = badgeQuality
            if (sq != null && q != null) {
                val sqRect = squareRect(rect, cellW, cellH, sq.first, sq.second)
                tintSquare(canvas, sqRect, q.colorInt, 95, 230)
            }
        }

        // 3. Draw arrows above square fills
        if (flagShowSuggestion) {
            bestArrow?.let { drawArrow(canvas, rect, cellW, cellH, it, bestPaint) }
            psychArrow?.let { drawArrow(canvas, rect, cellW, cellH, it, psychPaint) }
        }
        if (flagShowThreat) {
            threatArrow?.let { drawArrow(canvas, rect, cellW, cellH, it, threatPaint) }
        }

        // 4. Draw MoveQuality icon badge at the top-right edge of the square
        if (flagShowBadge) {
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
