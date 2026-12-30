package com.chesslens.overlay.vision

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import com.chesslens.overlay.model.BoardType
import com.chesslens.overlay.model.DetectedBoard
import kotlin.math.abs
import kotlin.math.min

/**
 * Improved square-board detector.
 * Fixes the full-screen rectangle bug by finding the tightest contiguous square
 * with strong checkerboard (alternating color transition) energy, instead of
 * including status bars, toolbars, or game UI buttons.
 *
 * Also auto-detects whether White or Black pieces are at the bottom by comparing
 * bright vs dark pixel density across the top 2 ranks vs bottom 2 ranks.
 */
object BoardDetector {

    fun detect(
        bitmap: Bitmap,
        preferredType: BoardType = BoardType.UNKNOWN,
        forceSideBottom: Boolean? = null
    ): DetectedBoard? {
        val w = bitmap.width
        val h = bitmap.height
        val isLandscape = w > h

        val bounds = findTightBoardBounds(bitmap, isLandscape) ?: return null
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
        val fen = classifyToFen(bitmap, bounds, resolvedType, whiteAtBottom)

        return DetectedBoard(
            type = resolvedType,
            bounds = bounds,
            isLandscape = isLandscape,
            fen = fen,
            whiteAtBottom = whiteAtBottom
        )
    }

    private fun findTightBoardBounds(bmp: Bitmap, isLandscape: Boolean): RectF? {
        val w = bmp.width
        val h = bmp.height
        // Ignore outer screen margins (status bar, nav bar, sidebars)
        val padTop = (h * 0.06f).toInt()
        val padBot = (h * 0.06f).toInt()
        val padSide = (w * 0.01f).toInt()

        val searchTop = padTop
        val searchBot = h - padBot
        val searchLeft = padSide
        val searchRight = w - padSide

        val minDim = min(w, h)
        // Downsample step for fast transition counting (~120 samples on short side)
        val step = (minDim / 120).coerceAtLeast(2)

        val cols = (searchRight - searchLeft) / step
        val rows = (searchBot - searchTop) / step
        if (cols < 20 || rows < 20) return null

        val rowTransitions = IntArray(rows)
        val colTransitions = IntArray(cols)

        // Count strong alternating color jumps typical of board squares (not flat UI)
        for (ry in 0 until rows - 1) {
            val y = searchTop + ry * step
            var prevLum = lum(bmp.getPixel(searchLeft, y))
            var jumps = 0
            for (cx in 1 until cols) {
                val x = searchLeft + cx * step
                val curLum = lum(bmp.getPixel(x, y))
                if (abs(curLum - prevLum) > 28) jumps++
                prevLum = curLum
            }
            rowTransitions[ry] = jumps
        }

        for (cx in 0 until cols - 1) {
            val x = searchLeft + cx * step
            var prevLum = lum(bmp.getPixel(x, searchTop))
            var jumps = 0
            for (ry in 1 until rows) {
                val y = searchTop + ry * step
                val curLum = lum(bmp.getPixel(x, y))
                if (abs(curLum - prevLum) > 28) jumps++
                prevLum = curLum
            }
            colTransitions[cx] = jumps
        }

        // Smooth transition arrays to bridge thin grid lines / piece gaps
        val rowSmooth = smooth(rowTransitions, 3)
        val colSmooth = smooth(colTransitions, 3)

        // A real chessboard row has ~7+ square transitions across its width
        val rowMin = (rowSmooth.maxOrNull() ?: 0) * 0.45
        val colMin = (colSmooth.maxOrNull() ?: 0) * 0.45
        if (rowMin < 4 || colMin < 4) return null

        // Find the longest contiguous run of active rows and columns
        val (rStart, rEnd) = longestRun(rowSmooth, rowMin) ?: return null
        val (cStart, cEnd) = longestRun(colSmooth, colMin) ?: return null

        var left = (searchLeft + cStart * step).toFloat()
        var right = (searchLeft + cEnd * step).toFloat()
        var top = (searchTop + rStart * step).toFloat()
        var bottom = (searchTop + rEnd * step).toFloat()

        val bw = right - left
        val bh = bottom - top

        // Reject tiny noise or suspiciously full-screen detections
        if (bw < minDim * 0.45f || bh < minDim * 0.45f) return null
        if (!isLandscape && bh > h * 0.78f) {
            // Trim to a clean centered square around the vertical midpoint
            val cy = (top + bottom) / 2f
            val side = min(bw, minDim * 0.96f)
            top = cy - side / 2f
            bottom = cy + side / 2f
            left = (w - side) / 2f
            right = left + side
        } else {
            // Snap to clean square centered on detected region
            val side = min(bw, bh)
            val cx = (left + right) / 2f
            val cy = (top + bottom) / 2f
            left = cx - side / 2f
            right = cx + side / 2f
            top = cy - side / 2f
            bottom = cy + side / 2f
        }

        // Clamp strictly inside screen bounds
        left = left.coerceIn(0f, w.toFloat())
        right = right.coerceIn(left + 10f, w.toFloat())
        top = top.coerceIn(0f, h.toFloat())
        bottom = bottom.coerceIn(top + 10f, h.toFloat())

        return RectF(left, top, right, bottom)
    }

    private fun lum(color: Int): Int {
        return (Color.red(color) * 299 + Color.green(color) * 587 + Color.blue(color) * 114) / 1000
    }

    private fun smooth(arr: IntArray, radius: Int): IntArray {
        val out = IntArray(arr.size)
        for (i in arr.indices) {
            var sum = 0
            var cnt = 0
            for (k in (i - radius)..(i + radius)) {
                if (k in arr.indices) {
                    sum += arr[k]
                    cnt++
                }
            }
            out[i] = sum / cnt.coerceAtLeast(1)
        }
        return out
    }

    private fun longestRun(arr: IntArray, threshold: Double): Pair<Int, Int>? {
        var bestLen = 0
        var bestStart = -1
        var bestEnd = -1
        var curStart = -1
        for (i in arr.indices) {
            if (arr[i] >= threshold) {
                if (curStart == -1) curStart = i
                val len = i - curStart + 1
                if (len > bestLen) {
                    bestLen = len
                    bestStart = curStart
                    bestEnd = i
                }
            } else {
                curStart = -1
            }
        }
        return if (bestStart >= 0 && bestLen >= 8) bestStart to bestEnd else null
    }

    /**
     * Auto-detect whether White pieces are at the bottom by comparing average
     * brightness of the center pixels in the top 2 ranks vs bottom 2 ranks.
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

    /**
     * Placeholder FEN generator until TFLite/ONNX piece classifier weights are bundled in assets/.
     * Properly sets side-to-move orientation based on [whiteAtBottom].
     */
    private fun classifyToFen(
        bitmap: Bitmap,
        bounds: RectF,
        type: BoardType,
        whiteAtBottom: Boolean
    ): String {
        val side = if (whiteAtBottom) "w" else "b"
        return "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR $side KQkq - 0 1"
    }
}
