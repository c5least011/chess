package com.chesshint

import android.content.Context
import android.graphics.*
import android.view.View
import kotlin.math.*

class ArrowOverlayView(context: Context) : View(context) {
    @Volatile var boardRect = RectF()
    @Volatile var flipped = false
    @Volatile private var move: String? = null

    @Volatile private var red = emptyList<String>()
    @Volatile private var cyan = emptyList<String>()

    fun setThreats(theirs: List<String>, ours: List<String>) {
        red = theirs
        cyan = ours
        postInvalidate()
    }

    private val pThreat = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 9f; strokeCap = Paint.Cap.ROUND }

    private val pFrom = Paint().apply { color = Color.argb(110, 255, 235, 59) }
    private val pTo = Paint().apply { color = Color.argb(115, 0, 230, 118) }
    private val pLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(230, 0, 230, 118)
        strokeWidth = 18f
        strokeCap = Paint.Cap.ROUND
    }
    private val pHead = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(230, 0, 230, 118)
        style = Paint.Style.FILL
    }

    fun setMove(uci: String?) {
        move = uci
        postInvalidate()
    }

    fun updateBoardRect(rect: RectF) {
        boardRect = RectF(rect)
        postInvalidate()
    }

    private fun sqToCell(sq: String): Pair<Int, Int> {
        val f = sq[0] - 'a'
        val r = sq[1] - '1'
        return (if (flipped) 7 - f else f) to (if (flipped) r else 7 - r)
    }

    override fun onDraw(canvas: Canvas) {
        val rect = boardRect
        if (rect.isEmpty) return
        // toa do man hinh -> toa do view (xoay ngang co the lech notch)
        val off = IntArray(2)
        getLocationOnScreen(off)
        canvas.translate(-off[0].toFloat(), -off[1].toFloat())
        val cw = rect.width() / 8f
        val ch = rect.height() / 8f
        for ((list, color) in listOf(red to Color.argb(220, 244, 67, 54), cyan to Color.argb(200, 0, 188, 212))) {
            pThreat.color = color
            for (t in list) {
                val (a, b) = sqToCell(t.substring(0, 2))
                val (c, d) = sqToCell(t.substring(2, 4))
                val x = rect.left + (c + 0.5f) * cw
                val y = rect.top + (d + 0.5f) * ch
                canvas.drawLine(rect.left + (a + 0.5f) * cw, rect.top + (b + 0.5f) * ch, x, y, pThreat)
                canvas.drawCircle(x, y, cw * 0.13f, pThreat)
            }
        }
        val mv = move ?: return
        if (mv.length < 4) return
        val (fc, fr) = sqToCell(mv.substring(0, 2))
        val (tc, tr) = sqToCell(mv.substring(2, 4))

        canvas.drawRect(
            rect.left + fc * cw, rect.top + fr * ch,
            rect.left + (fc + 1) * cw, rect.top + (fr + 1) * ch, pFrom
        )
        canvas.drawRect(
            rect.left + tc * cw, rect.top + tr * ch,
            rect.left + (tc + 1) * cw, rect.top + (tr + 1) * ch, pTo
        )

        val fx = rect.left + (fc + 0.5f) * cw
        val fy = rect.top + (fr + 0.5f) * ch
        val tx = rect.left + (tc + 0.5f) * cw
        val ty = rect.top + (tr + 0.5f) * ch
        val ang = atan2((ty - fy).toDouble(), (tx - fx).toDouble())
        val head = cw * 0.36f
        canvas.drawLine(
            fx, fy,
            tx - head * 0.7f * cos(ang).toFloat(),
            ty - head * 0.7f * sin(ang).toFloat(),
            pLine
        )

        val path = Path().apply {
            moveTo(tx, ty)
            lineTo(tx - head * cos(ang - 0.5).toFloat(), ty - head * sin(ang - 0.5).toFloat())
            lineTo(tx - head * cos(ang + 0.5).toFloat(), ty - head * sin(ang + 0.5).toFloat())
            close()
        }
        canvas.drawPath(path, pHead)
    }
}
