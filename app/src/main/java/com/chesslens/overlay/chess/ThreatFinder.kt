package com.chesslens.overlay.chess

import com.chesslens.overlay.chess.GameTracker.MoveResult
import com.chesslens.overlay.chess.GameTracker.State

/** De doa that theo luat co: chieu het, an loi quan (tinh ca an lai), nia, phong cap. */
object ThreatFinder {
    data class Threat(val uci: String, val score: Int)

    private val rules = GameTracker()

    fun find(fen: String, side: Char, max: Int = 3): List<Threat> {
        val f = fen.split(" ")
        if (f.size < 2) return emptyList()
        val board = f[0].split("/").map { row ->
            row.flatMap { if (it.isDigit()) List(it - '0') { '.' } else listOf(it) }.toCharArray()
        }.toTypedArray()
        if (board.size != 8 || board.any { it.size != 8 }) return emptyList()
        val turn = f[1][0]
        // dang bi chieu thi phe kia chua co "nc tiep theo"
        if (turn != side && rules.isInCheck(board, turn)) return emptyList()
        val ep = f.getOrNull(3)?.takeIf { it.length == 2 && turn == side }
        val st = State(board, side, f.getOrNull(2) ?: "-",
            ep?.let { '8' - it[1] } ?: -1, ep?.let { it[0] - 'a' } ?: -1)

        val found = ArrayList<Threat>()
        for (m in rules.generateLegalMoves(st)) {
            if (isKing(st.board[m.toR][m.toC])) continue
            val inCheck = rules.isInCheck(m.state.board, m.state.turn)
            if (inCheck && rules.generateLegalMoves(m.state).isEmpty()) {
                found.add(Threat(uci(m), 1000)); continue
            }
            val lose = exchange(m.state, m.toR, m.toC)
            val gain = gainOf(st, m) - lose
            if (gain > 0) { found.add(Threat(uci(m), gain)); continue }
            if (lose > 0) continue
            // chieu: doi thu do kieu gi van mat quan (xien, don mo, nia chieu)
            if (inCheck) {
                val sure = rules.generateLegalMoves(m.state).minOf { reply ->
                    val after = reply.state
                    val win = rules.generateLegalMoves(after)
                        .filter { !isKing(after.board[it.toR][it.toC]) }
                        .maxOfOrNull { gainOf(after, it) - exchange(it.state, it.toR, it.toC) } ?: 0
                    win - gainOf(m.state, reply)
                }
                if (sure > 0) found.add(Threat(uci(m), sure))
                continue
            }
            // nia: quan vua di tan cong >= 2 muc tieu
            val again = m.state.copy(turn = side, epRow = -1, epCol = -1)
            val hits = rules.generateLegalMoves(again)
                .filter { it.fromR == m.toR && it.fromC == m.toC && !isKing(again.board[it.toR][it.toC]) }
                .map { gainOf(again, it) - exchange(it.state, it.toR, it.toC) }
                .filter { it > 0 }
                .sortedDescending()
            if (hits.size >= 2) found.add(Threat(uci(m), hits[1]))
        }
        // moi o dich 1 mui ten, nang nhat truoc
        return found.sortedByDescending { it.score }.distinctBy { it.uci.substring(2, 4) }.take(max)
    }

    /** Chieu het / hoa / cach do chieu cho phe sap di. null = binh thuong. */
    fun status(fen: String, mine: Char): String? {
        val f = fen.split(" ")
        if (f.size < 2) return null
        val board = f[0].split("/").map { row ->
            row.flatMap { if (it.isDigit()) List(it - '0') { '.' } else listOf(it) }.toCharArray()
        }.toTypedArray()
        val turn = f[1][0]
        val ep = f.getOrNull(3)?.takeIf { it.length == 2 }
        val moves = rules.generateLegalMoves(State(board, turn, f.getOrNull(2) ?: "-",
            ep?.let { '8' - it[1] } ?: -1, ep?.let { it[0] - 'a' } ?: -1))
        val check = rules.isInCheck(board, turn)
        return when {
            moves.isEmpty() && check -> if (turn == mine) "CHIẾU HẾT: bạn thua." else "CHIẾU HẾT: bạn thắng!"
            moves.isEmpty() -> "HÒA: hết nước đi."
            check && turn == mine -> "Bị chiếu! Đỡ được: " + moves.map { uci(it).chunked(2).joinToString("-") }.distinct().joinToString(", ")
            else -> null
        }
    }

    private fun isKing(c: Char) = c == 'k' || c == 'K'

    private fun value(c: Char) = when (c.lowercaseChar()) {
        'p' -> 1; 'n', 'b' -> 3; 'r' -> 5; 'q' -> 9; else -> 0
    }

    private fun gainOf(st: State, m: MoveResult): Int {
        val piece = st.board[m.fromR][m.fromC]
        var v = value(st.board[m.toR][m.toC])
        if (piece.lowercaseChar() == 'p') {
            if (m.fromC != m.toC && st.board[m.toR][m.toC] == '.') v = 1
            if (m.toR == 0 || m.toR == 7) v += value(m.state.board[m.toR][m.toC]) - 1
        }
        return v
    }

    /** Ben dang toi luot an lai o (r,c) thi loi duoc bao nhieu (>= 0). */
    private fun exchange(st: State, r: Int, c: Int): Int {
        var best = 0
        for (m in rules.generateLegalMoves(st)) {
            if (m.toR != r || m.toC != c) continue
            best = maxOf(best, gainOf(st, m) - exchange(m.state, r, c))
        }
        return best
    }

    private fun uci(m: MoveResult) =
        "${'a' + m.fromC}${8 - m.fromR}${'a' + m.toC}${8 - m.toR}"
}
