package com.chesshint

import com.chesshint.GameTracker.MoveResult
import com.chesshint.GameTracker.State

/** Lop "tinh cach" tren Stockfish: tan cong, nhung k duoc ho phong thu. */
object Attack {
    private const val MARGIN = 35 // thiet toi da 0.35 tot
    private val rules = GameTracker()

    data class Choice(val move: String, val notes: String)

    private fun state(fen: String): State {
        val f = fen.split(" ")
        val board = f[0].split("/").map { row ->
            row.flatMap { if (it.isDigit()) List(it - '0') { '.' } else listOf(it) }.toCharArray()
        }.toTypedArray()
        val ep = f.getOrNull(3)?.takeIf { it.length == 2 }
        return State(board, f[1][0], f.getOrNull(2) ?: "-", ep?.let { '8' - it[1] } ?: -1, ep?.let { it[0] - 'a' } ?: -1)
    }

    private fun uci(m: MoveResult) = "${'a' + m.fromC}${8 - m.fromR}${'a' + m.toC}${8 - m.toR}"
    private fun value(c: Char) = when (c.lowercaseChar()) { 'p' -> 1; 'n', 'b' -> 3; 'r' -> 5; 'q' -> 9; else -> 0 }

    private class Info(val risk: Int, val aggression: Int, val bait: String?, val checks: Boolean, val replies: Int)

    private fun inspect(s: State, line: List<String>): Info? {
        val m = rules.generateLegalMoves(s).firstOrNull { uci(it) == line[0].take(4) } ?: return null
        val me = s.turn
        val foe = m.state.turn
        val replies = rules.generateLegalMoves(m.state)
        val check = rules.isInCheck(m.state.board, foe)
        val risk = ThreatFinder.find(m.state.toFen(), foe, 1).firstOrNull()?.score ?: 0
        // moi nhu: doi thu thay an duoc, nhung an xong thi minh loi hon
        val bait = replies.firstOrNull { r ->
            val taken = value(m.state.board[r.toR][r.toC])
            taken > 0 && uci(r) != line.getOrNull(1)?.take(4) &&
                (ThreatFinder.find(r.state.toFen(), me, 1).firstOrNull()?.score ?: 0) > taken
        }?.let { uci(it) }
        val threat = ThreatFinder.find(m.state.toFen(), me, 1).firstOrNull()?.score ?: 0
        var agg = minOf(threat, 12)
        if (check) agg += 4
        if (replies.size <= 2) agg += 5
        if (value(s.board[m.toR][m.toC]) > 0) agg += 1
        if (bait != null) agg += 3
        return Info(risk, agg, bait, check, replies.size)
    }

    /** lines: (diem theo phe minh, pv), dong dau la nuoc manh nhat. */
    fun pick(fen: String, lines: List<Pair<Int, List<String>>>): Choice? {
        val top = lines.firstOrNull() ?: return null
        val best = top.second.firstOrNull() ?: return null
        val s = state(fen)
        val base = inspect(s, top.second) ?: return Choice(best, "")
        var move = best
        var info: Info = base
        // dang co chieu het thi danh theo engine
        if (kotlin.math.abs(top.first) < 5000) {
            for ((score, pv) in lines.drop(1)) {
                val loss = top.first - score
                if (pv.isEmpty() || loss > MARGIN) continue
                val x = inspect(s, pv) ?: continue
                if (x.risk > base.risk) continue // phong thu truoc
                if (x.aggression > info.aggression) { info = x; move = pv[0] }
            }
        }
        val notes = listOfNotNull(
            if (info.checks) "chiếu" else null,
            if (info.replies in 1..2) "ép đối thủ còn ${info.replies} nước" else null,
            info.bait?.let { "bẫy: dụ ăn ${it.substring(2, 4)}" }
        ).joinToString(", ")
        return Choice(move, notes)
    }
}
