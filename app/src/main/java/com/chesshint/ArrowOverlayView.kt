package com.chesshint

import android.content.Context
import android.graphics.*
import android.view.View
import kotlin.math.*

data class Layers(
    val best: String = "", val threats: List<String> = emptyList(), val ours: List<String> = emptyList(),
    val psych: String = "", val combo: List<String> = emptyList(), val border: Boolean = false
)

class ArrowOverlayView(context: Context) : View(context) {
    @Volatile var boardRect = RectF()
    @Volatile var flipped = false
    @Volatile private var layers = Layers()
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; textAlign = Paint.Align.CENTER }

    fun show(l: Layers) { layers = l; postInvalidate() }
    fun updateBoardRect(rect: RectF) { boardRect = RectF(rect); postInvalidate() }

    override fun onDraw(canvas: Canvas) {
        val r = boardRect
        if (r.isEmpty) return
        val off = IntArray(2)
        getLocationOnScreen(off)
        canvas.translate(-off[0].toFloat(), -off[1].toFloat())
        val l = layers
        val cell = r.width() / 8f
        if (l.border) {
            p.style = Paint.Style.STROKE; p.strokeWidth = 5f; p.color = Color.argb(200, 0, 190, 160)
            canvas.drawRect(r, p)
        }
        p.style = Paint.Style.FILL
        fun arrow(uci: String, color: Int, width: Float, label: String = "") {
            if (uci.length < 4) return
            fun center(i: Int): Pair<Float, Float> {
                val f = uci[i] - 'a'
                val k = uci[i + 1] - '1'
                val c = if (flipped) 7 - f else f
                val row = if (flipped) k else 7 - k
                return r.left + (c + 0.5f) * cell to r.top + (row + 0.5f) * cell
            }
            val (x1, y1) = center(0)
            val (x2, y2) = center(2)
            val a = atan2(y2 - y1, x2 - x1)
            val h = cell * 0.32f
            p.color = color; p.strokeWidth = width
            canvas.drawLine(x1, y1, x2 - h * 0.7f * cos(a), y2 - h * 0.7f * sin(a), p)
            canvas.drawPath(Path().apply {
                moveTo(x2, y2)
                lineTo(x2 - h * cos(a - 0.5f), y2 - h * sin(a - 0.5f))
                lineTo(x2 - h * cos(a + 0.5f), y2 - h * sin(a + 0.5f))
                close()
            }, p)
            if (label.isNotEmpty()) {
                val mx = (x1 + x2) / 2
                val my = (y1 + y2) / 2
                canvas.drawCircle(mx, my, cell * 0.17f, p)
                p.color = Color.BLACK; p.textSize = cell * 0.24f
                canvas.drawText(label, mx, my + cell * 0.08f, p)
            }
        }
        // combo ve duoi cung: 1 = minh, 2 = doi thu, 3 = minh
        l.combo.forEachIndexed { i, m -> arrow(m, Color.argb(190, 245, 245, 245), 8f, "${i + 1}") }
        l.threats.forEach { arrow(it, Color.argb(215, 244, 67, 54), 11f) }
        l.ours.forEach { arrow(it, Color.argb(200, 0, 188, 212), 9f) }
        arrow(l.psych, Color.argb(210, 255, 193, 7), 11f)
        arrow(l.best, Color.argb(230, 0, 230, 118), 18f)
    }
}
