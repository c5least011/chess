package com.chesshint

import com.chesshint.GameTracker.MoveResult
import com.chesshint.GameTracker.State

/** Trong cac nuoc gan manh nhat, chon nuoc ep doi thu nhat. */
object Attack {
    private const val MARGIN = 30 // toi da chap nhan thiet 0.3 tot
    private val rules = GameTracker()

    private fun state(fen: String): State {
        val f = fen.split(" ")
        val board = f[0].split("/").map { row ->
            row.flatMap { if (it.isDigit()) List(it - '0') { '.' } else listOf(it) }.toCharArray()
        }.toTypedArray()
        val ep = f.getOrNull(3)?.takeIf { it.length == 2 }
        return State(board, f[1][0], f.getOrNull(2) ?: "-", ep?.let { '8' - it[1] } ?: -1, ep?.let { it[0] - 'a' } ?: -1)
    }

    private fun play(s: State, uci: String): MoveResult? = rules.generateLegalMoves(s).firstOrNull {
        "${'a' + it.fromC}${8 - it.fromR}${'a' + it.toC}${8 - it.toR}" == uci.take(4)
    }

    private data class Force(val checks: Int, val takes: Int, val only: Int, val mate: Boolean)

    private fun force(fen: String, line: List<String>): Force {
        var s = state(fen)
        var checks = 0
        var takes = 0
        var only = 0
        var mate = false
        for ((i, u) in line.take(5).withIndex()) {
            val m = play(s, u) ?: break
            if (i % 2 == 0) {
                if (s.board[m.toR][m.toC] != '.') takes++
                val replies = rules.generateLegalMoves(m.state)
                if (rules.isInCheck(m.state.board, m.state.turn)) {
                    checks++
                    if (replies.isEmpty()) mate = true
                }
                if (replies.size == 1) only++
            }
            s = m.state
        }
        return Force(checks, takes, only, mate)
    }

    /** lines: (diem theo phe dang di, pv). */
    fun pick(fen: String, lines: Collection<Pair<Int, List<String>>>, best: String): String {
        val top = lines.firstOrNull { it.second.firstOrNull() == best }?.first ?: return best
        // dang co chieu het / bi chieu het thi tin engine
        if (kotlin.math.abs(top) > 5000) return best
        fun aggression(l: List<String>) = force(fen, l).let { (if (it.mate) 100 else 0) + it.checks * 3 + it.only * 3 + it.takes }
        return lines.filter { it.second.isNotEmpty() && top - it.first <= MARGIN }
            .maxByOrNull { aggression(it.second) * 100 - (top - it.first) }
            ?.second?.first() ?: best
    }

    fun describe(fen: String, line: List<String>): String {
        if (line.isEmpty()) return ""
        val f = force(fen, line)
        val notes = listOfNotNull(
            if (f.mate) "chiếu hết" else null,
            if (f.checks > 0) "${f.checks} lần chiếu" else null,
            if (f.takes > 0) "${f.takes} lần ăn quân" else null,
            if (f.only > 0) "đối thủ bị ép còn 1 nước (${f.only} lần)" else null
        )
        return if (notes.isEmpty()) "" else "Thế ép: " + notes.joinToString(", ")
    }
}
