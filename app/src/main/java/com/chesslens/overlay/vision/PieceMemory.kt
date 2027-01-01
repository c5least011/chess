package com.chesslens.overlay.vision

import kotlin.math.abs

/** Mau anh quan cua van dang choi: quet 1 lan, sau do chi so sanh. */
class PieceMemory {
    private val mem = HashMap<Char, MutableList<FloatArray>>()
    val ready get() = mem.isNotEmpty()
    fun clear() = mem.clear()

    /** argb: anh 1 o vuong. Tra ve 24x24: nen = -0.5, quan = do sang. */
    fun feature(argb: IntArray, size: Int): FloatArray {
        fun px(x: Int, y: Int) = argb[y * size + x]
        // mau nen = trung vi cac diem sat mep
        val edge = ArrayList<Int>()
        val m = size / 12
        var i = m
        while (i < size - m) {
            edge.add(px(i, m)); edge.add(px(i, size - 1 - m)); edge.add(px(m, i)); edge.add(px(size - 1 - m, i)); i += 3
        }
        fun med(shift: Int) = edge.map { (it shr shift) and 255 }.sorted()[edge.size / 2]
        val br = med(16); val bg = med(8); val bb = med(0)
        return FloatArray(N * N) { k ->
            val x = m + (k % N) * (size - 2 * m - 1) / (N - 1)
            val y = m + (k / N) * (size - 2 * m - 1) / (N - 1)
            val p = px(x, y)
            val r = (p shr 16) and 255; val g = (p shr 8) and 255; val b = p and 255
            if (abs(r - br) + abs(g - bg) + abs(b - bb) < 45) -0.5f else (r * 3 + g * 6 + b) / 2550f
        }
    }

    fun learn(piece: Char, f: FloatArray) {
        if (piece != '.') mem.getOrPut(piece) { ArrayList() }.let { if (it.size < 4) it.add(f) }
    }

    /** null = k chac, de model quyet. */
    fun match(f: FloatArray): Char? {
        if (f.count { it >= 0f } < N * N / 25) return '.'
        var best: Char? = null
        var d = LIMIT
        for ((piece, list) in mem) for (t in list) {
            var sum = 0f
            for (k in f.indices) sum += abs(f[k] - t[k])
            if (sum / f.size < d) { d = sum / f.size; best = piece }
        }
        return best
    }

    private companion object { const val N = 24; const val LIMIT = 0.12f }
}
