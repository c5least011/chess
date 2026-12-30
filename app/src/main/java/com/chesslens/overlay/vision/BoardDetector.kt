package com.chesslens.overlay.vision

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import com.chesslens.overlay.model.BoardType
import com.chesslens.overlay.model.DetectedBoard
import kotlin.math.abs

/**
 * Refactored board locator with overlay-panel exclusion.
 * Never lets the floating ChessLens card poison orientation or edge detection.
 */
object BoardDetector {

    fun detect(
        bitmap: Bitmap,
        preferredType: BoardType = BoardType.UNKNOWN,
        forceSideBottom: Boolean? = null,
        excludeRect: RectF? = null
    ): DetectedBoard {
        val w = bitmap.width
        val h = bitmap.height
        val isLandscape = w > h

        val bounds = findBoardSquareSliding(bitmap, isLandscape, excludeRect)
        val whiteAtBottom = forceSideBottom ?: detectWhiteAtBottom(bitmap, bounds, excludeRect)
        val fen = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR ${if (whiteAtBottom) "w" else "b"} KQkq - 0 1"

        return DetectedBoard(
            type = if (preferredType != BoardType.UNKNOWN) preferredType else BoardType.CHESS_8X8,
            bounds = bounds,
            isLandscape = isLandscape,
            fen = fen,
            whiteAtBottom = whiteAtBottom
        )
    }

    private fun findBoardSquareSliding(bmp: Bitmap, isLandscape: Boolean, excludeRect: RectF?): RectF {
        val w = bmp.width
        val h = bmp.height

        if (!isLandscape) {
            val side = w.toFloat()
            val maxTop = (h - side).toInt().coerceAtLeast(0)
            val startTop = (h * 0.08f).toInt().coerceAtMost(maxTop)
            val endTop = (h * 0.90f - side).toInt().coerceIn(startTop, maxTop)
            val stride = (h / 120).coerceAtLeast(4)

            var bestTop = ((h - side) / 2f).toInt()
            var bestScore = -1.0

            var top = startTop
            while (top <= endTop) {
                val rect = RectF(0f, top.toFloat(), side, top + side)
                val score = checkerboardScore(bmp, rect, excludeRect)
                if (score > bestScore) {
                    bestScore = score
                    bestTop = top
                }
                top += stride
            }
            return RectF(0f, bestTop.toFloat(), side, bestTop + side)
        } else {
            val side = h * 0.92f
            val startTop = (h - side) / 2f
            val maxLeft = (w - side).toInt().coerceAtLeast(0)
            val stride = (w / 120).coerceAtLeast(4)

            var bestLeft = ((w - side) / 2f).toInt()
            var bestScore = -1.0

            var left = 0
            while (left <= maxLeft) {
                val rect = RectF(left.toFloat(), startTop, left + side, startTop + side)
                val score = checkerboardScore(bmp, rect, excludeRect)
                if (score > bestScore) {
                    bestScore = score
                    bestLeft = left
                }
                left += stride
            }
            return RectF(bestLeft.toFloat(), startTop, bestLeft + side, startTop + side)
        }
    }

    private fun checkerboardScore(bmp: Bitmap, rect: RectF, excludeRect: RectF?): Double {
        val cellW = rect.width() / 8f
        val cellH = rect.height() / 8f
        val w = bmp.width
        val h = bmp.height

        var evenR = 0.0; var evenG = 0.0; var evenB = 0.0; var evenCnt = 0
        var oddR = 0.0; var oddG = 0.0; var oddB = 0.0; var oddCnt = 0
        val samples = mutableListOf<Triple<Boolean, Int, IntArray>>()

        for (rank in 2..5) {
            for (file in 0..7) {
                val px = (rect.left + (file + 0.16f) * cellW).toInt().coerceIn(0, w - 1)
                val py = (rect.top + (rank + 0.16f) * cellH).toInt().coerceIn(0, h - 1)
                if (excludeRect != null && excludeRect.contains(px.toFloat(), py.toFloat())) continue
                val c = bmp.getPixel(px, py)
                val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
                val isEven = (rank + file) % 2 == 0
                if (isEven) {
                    evenR += r; evenG += g; evenB += b; evenCnt++
                } else {
                    oddR += r; oddG += g; oddB += b; oddCnt++
                }
                samples.add(Triple(isEven, c, intArrayOf(r, g, b)))
            }
        }
        if (evenCnt < 4 || oddCnt < 4) return 0.0

        val er = evenR / evenCnt; val eg = evenG / evenCnt; val eb = evenB / evenCnt
        val or = oddR / oddCnt; val og = oddG / oddCnt; val ob = oddB / oddCnt
        val groupContrast = abs(er - or) + abs(eg - og) + abs(eb - ob)
        if (groupContrast < 22.0) return 0.0

        var ok = 0
        for ((isEven, _, rgb) in samples) {
            val dE = abs(rgb[0] - er) + abs(rgb[1] - eg) + abs(rgb[2] - eb)
            val dO = abs(rgb[0] - or) + abs(rgb[1] - og) + abs(rgb[2] - ob)
            if ((isEven && dE < dO) || (!isEven && dO < dE)) ok++
        }
        val ratio = ok.toDouble() / samples.size
        return groupContrast * ratio * ratio
    }

    private fun lum(color: Int): Int {
        return (Color.red(color) * 299 + Color.green(color) * 587 + Color.blue(color) * 114) / 1000
    }

    /**
     * Ignores squares covered by the floating overlay panel so dark card pixels
     * never flip side detection to Black by mistake.
     */
    private fun detectWhiteAtBottom(bmp: Bitmap, bounds: RectF, excludeRect: RectF?): Boolean {
        val cellW = bounds.width() / 8f
        val cellH = bounds.height() / 8f

        var topSum = 0L; var topCnt = 0
        var botSum = 0L; var botCnt = 0

        for (rank in 0..1) {
            for (file in 0..7) {
                val tx = (bounds.left + (file + 0.5f) * cellW).toInt().coerceIn(0, bmp.width - 1)
                val ty = (bounds.top + (rank + 0.5f) * cellH).toInt().coerceIn(0, bmp.height - 1)
                if (excludeRect == null || !excludeRect.contains(tx.toFloat(), ty.toFloat())) {
                    topSum += lum(bmp.getPixel(tx, ty))
                    topCnt++
                }

                val bx = (bounds.left + (file + 0.5f) * cellW).toInt().coerceIn(0, bmp.width - 1)
                val by = (bounds.top + (7 - rank + 0.5f) * cellH).toInt().coerceIn(0, bmp.height - 1)
                if (excludeRect == null || !excludeRect.contains(bx.toFloat(), by.toFloat())) {
                    botSum += lum(bmp.getPixel(bx, by))
                    botCnt++
                }
            }
        }
        if (topCnt == 0 || botCnt == 0) return true
        val topAvg = topSum / topCnt
        val botAvg = botSum / botCnt
        // Only flip to Black if top ranks are clearly brighter by >= 12 luminance
        return (topAvg - botAvg) < 12
    }
}
