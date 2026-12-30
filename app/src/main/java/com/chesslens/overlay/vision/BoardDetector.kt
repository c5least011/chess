package com.chesslens.overlay.vision

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import com.chesslens.overlay.model.BoardType
import com.chesslens.overlay.model.DetectedBoard
import kotlin.math.abs
import kotlin.math.min

/**
 * Fast, dependency-free board locator + type detector.
 * Auto-detects portrait/landscape and square vs rectangular board aspect ratios.
 *
 * Plug in your trained TFLite/ONNX piece classifier in [classifyToFen] to replace the stub.
 */
object BoardDetector {

    fun detect(bitmap: Bitmap, preferredType: BoardType = BoardType.UNKNOWN): DetectedBoard? {
        val w = bitmap.width
        val h = bitmap.height
        val isLandscape = w > h

        // Heuristic grid locator: scan central region for alternating-color / grid-edge density
        val bounds = findBoardBounds(bitmap, isLandscape) ?: return null
        val ratio = bounds.width() / bounds.height().coerceAtLeast(1f)

        val resolvedType = if (preferredType != BoardType.UNKNOWN) {
            preferredType
        } else {
            when {
                ratio in 0.85f..0.95f -> BoardType.XIANGQI_9X10
                ratio in 0.95f..1.05f -> BoardType.CHESS_8X8
                else -> BoardType.CHESS_8X8
            }
        }

        val fen = classifyToFen(bitmap, bounds, resolvedType)
        return DetectedBoard(
            type = resolvedType,
            bounds = bounds,
            isLandscape = isLandscape,
            fen = fen,
            whiteAtBottom = true
        )
    }

    private fun findBoardBounds(bmp: Bitmap, isLandscape: Boolean): RectF? {
        val w = bmp.width
        val h = bmp.height
        // Sample grid to detect high-edge-density square board region
        val step = (min(w, h) / 60).coerceAtLeast(2)
        val rowEdges = IntArray(h / step + 1)
        val colEdges = IntArray(w / step + 1)

        var y = step
        while (y < h - step) {
            var x = step
            while (x < w - step) {
                val c0 = bmp.getPixel(x, y)
                val cR = bmp.getPixel(x + step, y)
                val cD = bmp.getPixel(x, y + step)
                val diff = abs(Color.red(c0) - Color.red(cR)) +
                    abs(Color.green(c0) - Color.green(cR)) +
                    abs(Color.blue(c0) - Color.blue(cR)) +
                    abs(Color.red(c0) - Color.red(cD)) +
                    abs(Color.green(c0) - Color.green(cD)) +
                    abs(Color.blue(c0) - Color.blue(cD))
                if (diff > 90) {
                    rowEdges[y / step]++
                    colEdges[x / step]++
                }
                x += step
            }
            y += step
        }

        val maxRow = rowEdges.maxOrNull()?.coerceAtLeast(1) ?: return null
        val maxCol = colEdges.maxOrNull()?.coerceAtLeast(1) ?: return null
        val rThresh = (maxRow * 0.35).toInt()
        val cThresh = (maxCol * 0.35).toInt()

        val topIdx = rowEdges.indexOfFirst { it >= rThresh }.takeIf { it >= 0 } ?: 0
        val botIdx = rowEdges.indexOfLast { it >= rThresh }.takeIf { it >= 0 } ?: rowEdges.lastIndex
        val leftIdx = colEdges.indexOfFirst { it >= cThresh }.takeIf { it >= 0 } ?: 0
        val rightIdx = colEdges.indexOfLast { it >= cThresh }.takeIf { it >= 0 } ?: colEdges.lastIndex

        var left = (leftIdx * step).toFloat()
        var top = (topIdx * step).toFloat()
        var right = (rightIdx * step).toFloat()
        var bottom = (botIdx * step).toFloat()

        // Fallback to clean centered square if detection is noisy
        val bw = right - left
        val bh = bottom - top
        if (bw < min(w, h) * 0.4f || bh < min(w, h) * 0.4f) {
            val side = if (isLandscape) h * 0.85f else w.toFloat()
            left = (w - side) / 2f
            top = (h - side) / 2f
            right = left + side
            bottom = top + side
        }
        return RectF(left, top, right, bottom)
    }

    /**
     * TODO: Replace with TFLite / ONNX piece-classifier inference over each sliced cell.
     * Returns starting FEN as safe default until model weights are bundled in assets/.
     */
    private fun classifyToFen(bitmap: Bitmap, bounds: RectF, type: BoardType): String {
        return when (type) {
            BoardType.CHESS_8X8 -> "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"
            else -> "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"
        }
    }
}
