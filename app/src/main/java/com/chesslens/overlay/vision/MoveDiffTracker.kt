package com.chesslens.overlay.vision

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import kotlin.math.abs

/**
 * Refactored diff tracker with overlay exclusion rect so the app NEVER triggers
 * fake moves (like c2a2) from its own floating panel UI.
 */
class MoveDiffTracker {

    private var stableSig: IntArray? = null
    private var pendingChanged: List<Pair<Int, Int>>? = null

    fun reset() {
        stableSig = null
        pendingChanged = null
    }

    fun isAnchored(): Boolean = stableSig != null

    fun anchor(bitmap: Bitmap, bounds: RectF) {
        stableSig = computeSignature(bitmap, bounds)
        pendingChanged = null
    }

    fun detectChange(
        bitmap: Bitmap,
        bounds: RectF,
        excludeRect: RectF? = null
    ): List<Pair<Int, Int>>? {
        val prev = stableSig
        val curr = computeSignature(bitmap, bounds)
        if (prev == null) {
            stableSig = curr
            return null
        }

        val cellW = bounds.width() / 8f
        val cellH = bounds.height() / 8f
        val diffs = ArrayList<Triple<Int, Int, Int>>(64)

        for (sr in 0..7) {
            for (sf in 0..7) {
                val sqRect = RectF(
                    bounds.left + sf * cellW,
                    bounds.top + sr * cellH,
                    bounds.left + (sf + 1) * cellW,
                    bounds.top + (sr + 1) * cellH
                )
                // Skip ANY square overlapped by our own floating panel/bubble
                if (excludeRect != null && RectF.intersects(sqRect, excludeRect)) continue

                val idx = (sr * 8 + sf) * 3
                val d = abs(curr[idx] - prev[idx]) +
                    abs(curr[idx + 1] - prev[idx + 1]) +
                    abs(curr[idx + 2] - prev[idx + 2])
                if (d >= SQUARE_DIFF_THRESHOLD) {
                    diffs.add(Triple(sf, sr, d))
                }
            }
        }

        if (diffs.size < 2) {
            pendingChanged = null
            return null
        }

        diffs.sortByDescending { it.third }
        val limit = if (diffs.size >= 4 && diffs[3].third >= CASTLE_DIFF_THRESHOLD) 4 else 2
        val candidate = diffs.take(limit).map { it.first to it.second }

        val prevPending = pendingChanged
        if (prevPending != null && prevPending.toSet() == candidate.toSet()) {
            // Only update changed squares in stableSig so occluded squares stay clean
            for ((sf, sr) in candidate) {
                val idx = (sr * 8 + sf) * 3
                prev[idx] = curr[idx]
                prev[idx + 1] = curr[idx + 1]
                prev[idx + 2] = curr[idx + 2]
            }
            pendingChanged = null
            return candidate
        }

        pendingChanged = candidate
        return null
    }

    private fun computeSignature(bmp: Bitmap, bounds: RectF): IntArray {
        val sig = IntArray(64 * 3)
        val cellW = bounds.width() / 8f
        val cellH = bounds.height() / 8f
        val w = bmp.width
        val h = bmp.height

        for (sr in 0..7) {
            for (sf in 0..7) {
                val left = bounds.left + (sf + 0.22f) * cellW
                val top = bounds.top + (sr + 0.22f) * cellH
                val right = bounds.left + (sf + 0.78f) * cellW
                val bottom = bounds.top + (sr + 0.78f) * cellH

                var rSum = 0L; var gSum = 0L; var bSum = 0L; var cnt = 0
                for (gy in 0..3) {
                    for (gx in 0..3) {
                        val px = (left + (right - left) * gx / 3f).toInt().coerceIn(0, w - 1)
                        val py = (top + (bottom - top) * gy / 3f).toInt().coerceIn(0, h - 1)
                        val c = bmp.getPixel(px, py)
                        rSum += Color.red(c)
                        gSum += Color.green(c)
                        bSum += Color.blue(c)
                        cnt++
                    }
                }
                val idx = (sr * 8 + sf) * 3
                sig[idx] = (rSum / cnt).toInt()
                sig[idx + 1] = (gSum / cnt).toInt()
                sig[idx + 2] = (bSum / cnt).toInt()
            }
        }
        return sig
    }

    companion object {
        private const val SQUARE_DIFF_THRESHOLD = 46
        private const val CASTLE_DIFF_THRESHOLD = 38
    }
}
