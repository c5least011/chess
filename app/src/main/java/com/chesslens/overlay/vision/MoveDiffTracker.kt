package com.chesslens.overlay.vision

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import kotlin.math.abs

/**
 * Tracks visual diffs across the 8x8 grid of a detected board crop.
 * Uses mean RGB signature inside the inner 56% of each square (avoiding grid borders)
 * and a stability check so animations/drags don't trigger false moves.
 */
class MoveDiffTracker {

    // Flattened 64 * 3 RGB mean signature of the last confirmed stable board state
    private var stableSig: IntArray? = null
    private var pendingChanged: List<Pair<Int, Int>>? = null
    private var pendingSig: IntArray? = null

    fun reset() {
        stableSig = null
        pendingChanged = null
        pendingSig = null
    }

    fun isAnchored(): Boolean = stableSig != null

    fun anchor(bitmap: Bitmap, bounds: RectF) {
        stableSig = computeSignature(bitmap, bounds)
        pendingChanged = null
        pendingSig = null
    }

    /**
     * Checks the current frame against the last stable board signature.
     * Returns the changed screen-space squares (sorted highest diff first) once stable.
     */
    fun detectChange(bitmap: Bitmap, bounds: RectF): List<Pair<Int, Int>>? {
        val prev = stableSig
        val curr = computeSignature(bitmap, bounds)
        if (prev == null) {
            stableSig = curr
            return null
        }

        // Compute per-square color diff
        val diffs = ArrayList<Triple<Int, Int, Int>>(64)
        for (sr in 0..7) {
            for (sf in 0..7) {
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
            pendingSig = null
            return null
        }

        diffs.sortByDescending { it.third }
        // Keep top 4 if back-rank castling, otherwise top 2
        val limit = if (diffs.size >= 4 && diffs[3].third >= CASTLE_DIFF_THRESHOLD) 4 else 2
        val candidate = diffs.take(limit).map { it.first to it.second }

        // Require 1 extra frame stability so mid-drag/animation frames are ignored
        val prevPending = pendingChanged
        if (prevPending != null && prevPending.toSet() == candidate.toSet()) {
            stableSig = curr
            pendingChanged = null
            pendingSig = null
            return candidate
        }

        pendingChanged = candidate
        pendingSig = curr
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

                var rSum = 0L
                var gSum = 0L
                var bSum = 0L
                var cnt = 0
                val grid = 4
                for (gy in 0 until grid) {
                    for (gx in 0 until grid) {
                        val px = (left + (right - left) * gx / (grid - 1)).toInt().coerceIn(0, w - 1)
                        val py = (top + (bottom - top) * gy / (grid - 1)).toInt().coerceIn(0, h - 1)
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
        private const val SQUARE_DIFF_THRESHOLD = 42
        private const val CASTLE_DIFF_THRESHOLD = 36
    }
}
