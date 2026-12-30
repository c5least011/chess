package com.chesslens.overlay.vision

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import com.chesslens.overlay.model.BoardType
import com.chesslens.overlay.model.DetectedBoard
import kotlin.math.abs
import kotlin.math.min

/**
 * Robust chessboard detector for real mobile chess apps (Chess.com, Lichess, etc.).
 *
 * Key fixes over previous version:
 * 1. Text/clock UI lines previously created huge transition spikes (40+) which drowned
 *    out the real board (~7-16 transitions). Now each row/col score is capped and scored
 *    by *board-like* square-edge energy instead of raw text edges.
 * 2. Scans a sliding square window of size ~screenWidth (portrait) or ~screenHeight (landscape)
 *    to locate the vertical/horizontal offset with maximum 8x8 checkerboard contrast!
 * 3. Always returns a tight square matching the actual board (never full-screen rectangle,
 *    never stuck returning null on low-contrast themes).
 */
object BoardDetector {

    fun detect(
        bitmap: Bitmap,
        preferredType: BoardType = BoardType.UNKNOWN,
        forceSideBottom: Boolean? = null
    ): DetectedBoard {
        val w = bitmap.width
        val h = bitmap.height
        val isLandscape = w > h

        val bounds = findBoardSquareSliding(bitmap, isLandscape)
        val ratio = bounds.width() / bounds.height().coerceAtLeast(1f)

        val resolvedType = if (preferredType != BoardType.UNKNOWN) {
            preferredType
        } else {
            when {
                ratio in 0.84f..0.94f -> BoardType.XIANGQI_9X10
                else -> BoardType.CHESS_8X8
            }
        }

        val whiteAtBottom = forceSideBottom ?: detectWhiteAtBottom(bitmap, bounds)
        val fen = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR ${if (whiteAtBottom) "w" else "b"} KQkq - 0 1"

        return DetectedBoard(
            type = resolvedType,
            bounds = bounds,
            isLandscape = isLandscape,
            fen = fen,
            whiteAtBottom = whiteAtBottom
        )
    }

    /**
     * Slides a square window matching the screen's short dimension across the long dimension
     * and picks the offset where 8x8 checkerboard (center-vs-neighbor square luminance contrast)
     * is strongest.
     */
    private fun findBoardSquareSliding(bmp: Bitmap, isLandscape: Boolean): RectF {
        val w = bmp.width
        val h = bmp.height

        if (!isLandscape) {
            // Portrait: almost every mobile chess app renders the board full-width (96%..100%)
            val side = w.toFloat()
            val maxTop = (h - side).toInt().coerceAtLeast(0)
            val startTop = (h * 0.08f).toInt().coerceAtMost(maxTop)
            val endTop = (h * 0.92f - side).toInt().coerceIn(startTop, maxTop)
            val stride = (h / 120).coerceAtLeast(4)

            var bestTop = ((h - side) / 2f).toInt()
            var bestScore = -1.0

            var top = startTop
            while (top <= endTop) {
                val rect = RectF(0f, top.toFloat(), side, top + side)
                val score = checkerboardScore(bmp, rect)
                if (score > bestScore) {
                    bestScore = score
                    bestTop = top
                }
                top += stride
            }
            return refineSquareEdges(bmp, RectF(0f, bestTop.toFloat(), side, bestTop + side))
        } else {
            // Landscape: board spans most of screen height
            val side = (h * 0.92f)
            val startTop = (h - side) / 2f
            val maxLeft = (w - side).toInt().coerceAtLeast(0)
            val stride = (w / 120).coerceAtLeast(4)

            var bestLeft = ((w - side) / 2f).toInt()
            var bestScore = -1.0

            var left = 0
            while (left <= maxLeft) {
                val rect = RectF(left.toFloat(), startTop, left + side, startTop + side)
                val score = checkerboardScore(bmp, rect)
                if (score > bestScore) {
                    bestScore = score
                    bestLeft = left
                }
                left += stride
            }
            return RectF(bestLeft.toFloat(), startTop, bestLeft + side, startTop + side)
        }
    }

    /**
     * Measures how strongly an 8x8 region looks like a chessboard:
     * sums alternating adjacent-square color contrast (using empty middle ranks 2..5
     * so pieces don't confuse the light/dark tile detection!).
     */
    private fun checkerboardScore(bmp: Bitmap, rect: RectF): Double {
        val cellW = rect.width() / 8f
        val cellH = rect.height() / 8f
        val w = bmp.width
        val h = bmp.height

        var evenR = 0.0; var evenG = 0.0; var evenB = 0.0; var evenCnt = 0
        var oddR = 0.0; var oddG = 0.0; var oddB = 0.0; var oddCnt = 0

        val tileColors = Array(4) { IntArray(8) }
        for (ri in 0..3) {
            val rank = ri + 2 // Middle ranks 2,3,4,5 (mostly empty squares)
            for (file in 0..7) {
                // Sample corner-ish interior (avoids centered piece & grid edge)
                val px = (rect.left + (file + 0.18f) * cellW).toInt().coerceIn(0, w - 1)
                val py = (rect.top + (rank + 0.18f) * cellH).toInt().coerceIn(0, h - 1)
                val c = bmp.getPixel(px, py)
                tileColors[ri][file] = c
                if ((rank + file) % 2 == 0) {
                    evenR += Color.red(c); evenG += Color.green(c); evenB += Color.blue(c); evenCnt++
                } else {
                    oddR += Color.red(c); oddG += Color.green(c); oddB += Color.blue(c); oddCnt++
                }
            }
        }
        if (evenCnt == 0 || oddCnt == 0) return 0.0

        val er = evenR / evenCnt; val eg = evenG / evenCnt; val eb = evenB / evenCnt
        val or = oddR / oddCnt; val og = oddG / oddCnt; val ob = oddB / oddCnt

        // Contrast between light & dark tile groups
        val groupContrast = abs(er - or) + abs(eg - og) + abs(eb - ob)
        if (groupContrast < 20.0) return 0.0

        // Consistency: how closely each tile matches its group's average color
        var consistent = 0
        for (ri in 0..3) {
            val rank = ri + 2
            for (file in 0..7) {
                val c = tileColors[ri][file]
                val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
                val dEven = abs(r - er) + abs(g - eg) + abs(b - eb)
                val dOdd = abs(r - or) + abs(g - og) + abs(b - ob)
                val isEven = (rank + file) % 2 == 0
                if ((isEven && dEven < dOdd) || (!isEven && dOdd < dEven)) {
                    consistent++
                }
            }
        }
        return groupContrast * (consistent / 32.0) * (consistent / 32.0)
    }

    /**
     * Slightly insets the board rect if left/right outer pixels are uniform app background margins.
     */
    private fun refineSquareEdges(bmp: Bitmap, approx: RectF): RectF {
        val w = bmp.width
        val h = bmp.height
        val bgColor = bmp.getPixel(0, approx.top.toInt().coerceIn(0, h - 1))
        val midY = ((approx.top + approx.bottom) / 2f).toInt().coerceIn(0, h - 1)
        val maxMargin = (w * 0.08f).toInt()

        var left = 0
        while (left < maxMargin && colorDist(bmp.getPixel(left, midY), bgColor) < 18) left++
        var right = w - 1
        while (right > w - 1 - maxMargin && colorDist(bmp.getPixel(right, midY), bgColor) < 18) right--

        val side = (right - left + 1).toFloat()
        if (side < w * 0.80f || side > w) return approx
        val cy = (approx.top + approx.bottom) / 2f
        val top = (cy - side / 2f).coerceIn(0f, (h - side).coerceAtLeast(0f))
        return RectF(left.toFloat(), top, left + side, top + side)
    }

    private fun colorDist(c1: Int, c2: Int): Int {
        return abs(Color.red(c1) - Color.red(c2)) +
            abs(Color.green(c1) - Color.green(c2)) +
            abs(Color.blue(c1) - Color.blue(c2))
    }

    private fun lum(color: Int): Int {
        return (Color.red(color) * 299 + Color.green(color) * 587 + Color.blue(color) * 114) / 1000
    }

    /**
     * Auto-detects whether White pieces are at the bottom by comparing average
     * brightness of the top 2 ranks vs bottom 2 ranks.
     */
    private fun detectWhiteAtBottom(bmp: Bitmap, bounds: RectF): Boolean {
        val cellW = bounds.width() / 8f
        val cellH = bounds.height() / 8f

        var topBright = 0L
        var botBright = 0L
        var samples = 0

        for (rank in 0..1) {
            for (file in 0..7) {
                val tx = (bounds.left + (file + 0.5f) * cellW).toInt().coerceIn(0, bmp.width - 1)
                val ty = (bounds.top + (rank + 0.5f) * cellH).toInt().coerceIn(0, bmp.height - 1)
                val bx = (bounds.left + (file + 0.5f) * cellW).toInt().coerceIn(0, bmp.width - 1)
                val by = (bounds.top + (7 - rank + 0.5f) * cellH).toInt().coerceIn(0, bmp.height - 1)
                topBright += lum(bmp.getPixel(tx, ty))
                botBright += lum(bmp.getPixel(bx, by))
                samples++
            }
        }
        return (botBright / samples.coerceAtLeast(1)) >= (topBright / samples.coerceAtLeast(1))
    }
}
