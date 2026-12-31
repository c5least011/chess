package com.chesslens.overlay.chess

/**
 * Legal-move chess state tracker combined with CNN board detections.
 * Tracks exact turn, castling rights, en passant, and prevents single-square glitches
 * from corrupting the position sent to Stockfish. Automatically resyncs mid-game via CNN.
 */
class GameTracker {
    data class State(
        val board: Array<CharArray>, // [row 0..7 = rank 8..1][col 0..7 = file a..h]
        val turn: Char,              // 'w' or 'b'
        val castling: String,        // subset of "KQkq" or "-"
        val epRow: Int,              // target square row or -1
        val epCol: Int,              // target square col or -1
        val fullmove: Int = 1
    ) {
        fun placement(): String {
            val sb = StringBuilder(72)
            for (r in 0..7) {
                var empty = 0
                for (c in 0..7) {
                    val ch = board[r][c]
                    if (ch == '.') empty++
                    else {
                        if (empty > 0) { sb.append(empty); empty = 0 }
                        sb.append(ch)
                    }
                }
                if (empty > 0) sb.append(empty)
                if (r < 7) sb.append('/')
            }
            return sb.toString()
        }

        fun toFen(turnOverride: Char = turn): String {
            val ep = if (epRow in 0..7 && epCol in 0..7 && turnOverride == turn) {
                "${'a' + epCol}${'8' - epRow}"
            } else "-"
            return "${placement()} $turnOverride $castling $ep 0 $fullmove"
        }
    }

    internal data class MoveResult(val state: State, val fromR: Int, val fromC: Int, val toR: Int, val toC: Int)

    data class TrackResult(
        val state: State,
        val changed: Boolean,
        val mode: String, // START | NEW_GAME | SAME | 1-PLY | 2-PLY | UNDO | CNN
        val base: Array<CharArray>? = null // the truoc nc da sua
    )

    private var current: State? = null
    private var prev: State? = null

    fun reset() {
        current = null
        prev = null
    }

    fun hasState(): Boolean = current != null

    fun currentPlacement(): String? = current?.placement()

    /**
     * Checks how the detected board compares against current state without mutating state.
     * Used by OverlayService to require 2-frame stability before accepting noisy CNN/NEW_GAME jumps.
     */
    fun peekMode(detBoard: Array<CharArray>): String {
        val detPlacement = placementOf(detBoard)
        if (detPlacement == START_PLACEMENT) {
            return if (current == null || placementOf(current!!.board) != START_PLACEMENT || current!!.turn != 'w') {
                "START"
            } else {
                "SAME"
            }
        }
        val cur = current ?: return "CNN"
        val curDiffs = diffSquares(cur.board, detBoard)
        if (curDiffs.isEmpty()) return "SAME"
        if (curDiffs.size >= 8) return "NEW_GAME"
        return "CHECK"
    }

    fun update(detBoard: Array<CharArray>, detConf: Array<FloatArray>, mySide: Char): TrackResult {
        val detPlacement = placementOf(detBoard)

        // Exact starting position always resets state cleanly
        if (detPlacement == START_PLACEMENT) {
            val st = startState()
            val changed = current == null || placementOf(current!!.board) != START_PLACEMENT || current!!.turn != 'w'
            current = st
            if (changed) prev = null
            return TrackResult(st, changed, if (changed) "START" else "SAME")
        }

        val cur = current
        if (cur != null) {
            val curDiffs = diffSquares(cur.board, detBoard)
            if (curDiffs.isEmpty()) {
                return TrackResult(cur, changed = false, mode = "SAME")
            }

            // Completely different board (new game / switched puzzle)
            if (curDiffs.size >= 8) {
                val synced = State(
                    board = copyBoard(detBoard),
                    turn = mySide,
                    castling = inferCastling(detBoard),
                    epRow = -1,
                    epCol = -1,
                    fullmove = 1
                )
                current = synced
                prev = null
                return TrackResult(synced, changed = true, mode = "NEW_GAME")
            }

            // 1) Try 1-ply legal move from current state
            val moves1 = generateLegalMoves(cur)
            var best1: MoveResult? = null
            var best1Diffs = Int.MAX_VALUE
            var best1Weight = Float.MAX_VALUE
            for (m in moves1) {
                val (cnt, w) = weightedDiff(m.state.board, detBoard, detConf)
                if (cnt < best1Diffs || (cnt == best1Diffs && w < best1Weight)) {
                    best1Diffs = cnt
                    best1Weight = w
                    best1 = m
                }
            }
            if (best1 != null && (best1Diffs == 0 || (best1Diffs == 1 && best1Weight < 0.65f))) {
                prev = cur
                current = best1.state
                return TrackResult(best1.state, changed = true, mode = "1-PLY")
            }

            // hoan tac hoac nc truoc nhan nham (quan dang truot)
            val p = prev
            if (p != null) {
                if (placementOf(p.board) == detPlacement) {
                    current = p
                    prev = null
                    return TrackResult(p, changed = true, mode = "UNDO")
                }
                val fix = generateLegalMoves(p).firstOrNull { placementOf(it.state.board) == detPlacement }
                if (fix != null) {
                    current = fix.state
                    return TrackResult(fix.state, changed = true, mode = "1-PLY", base = p.board)
                }
            }

            // 2) Try 2-ply legal sequence (both players moved between captures)
            var best2: State? = null
            var best2Diffs = Int.MAX_VALUE
            var best2Weight = Float.MAX_VALUE
            for (m1 in moves1) {
                val touches = curDiffs.any { (r, c) ->
                    (r == m1.fromR && c == m1.fromC) || (r == m1.toR && c == m1.toC)
                }
                if (!touches) continue
                for (m2 in generateLegalMoves(m1.state)) {
                    val (cnt, w) = weightedDiff(m2.state.board, detBoard, detConf)
                    if (cnt < best2Diffs || (cnt == best2Diffs && w < best2Weight)) {
                        best2Diffs = cnt
                        best2Weight = w
                        best2 = m2.state
                    }
                }
            }
            if (best2 != null && (best2Diffs == 0 || (best2Diffs == 1 && best2Weight < 0.65f))) {
                prev = null
                current = best2
                return TrackResult(best2, changed = true, mode = "2-PLY")
            }
        }

        // 3) Mid-game start / takeback / desync: resync directly from CNN
        var turn = mySide
        if (cur != null) {
            val came = diffSquares(cur.board, detBoard).map { (r, c) -> detBoard[r][c] }.filter { it != '.' }
            if (came.isNotEmpty() && came.all { isWhite(it) }) turn = 'b'
            if (came.isNotEmpty() && came.all { isBlack(it) }) turn = 'w'
        }
        if (isInCheck(detBoard, 'w')) turn = 'w'
        else if (isInCheck(detBoard, 'b')) turn = 'b'
        prev = null
        val synced = State(
            board = copyBoard(detBoard),
            turn = turn,
            castling = inferCastling(detBoard),
            epRow = -1,
            epCol = -1,
            fullmove = 1
        )
        current = synced
        return TrackResult(synced, changed = true, mode = "CNN")
    }

    /**
     * Tries ONLY a strict 1-ply legal match without mutating state unless matched.
     */
    fun tryMatch1Ply(detBoard: Array<CharArray>, detConf: Array<FloatArray>): TrackResult? {
        val cur = current ?: return null
        val curDiffs = diffSquares(cur.board, detBoard)
        if (curDiffs.isEmpty()) return TrackResult(cur, changed = false, mode = "SAME")
        if (curDiffs.size >= 8) return null

        val moves1 = generateLegalMoves(cur)
        var best1: MoveResult? = null
        var best1Diffs = Int.MAX_VALUE
        var best1Weight = Float.MAX_VALUE
        for (m in moves1) {
            val (cnt, w) = weightedDiff(m.state.board, detBoard, detConf)
            if (cnt < best1Diffs || (cnt == best1Diffs && w < best1Weight)) {
                best1Diffs = cnt
                best1Weight = w
                best1 = m
            }
        }
        if (best1 != null && (best1Diffs == 0 || (best1Diffs == 1 && best1Weight < 0.65f))) {
            prev = cur
            current = best1.state
            return TrackResult(best1.state, changed = true, mode = "1-PLY")
        }
        return null
    }

    fun placementOf(b: Array<CharArray>): String {
        val sb = StringBuilder(72)
        for (r in 0..7) {
            var empty = 0
            for (c in 0..7) {
                if (b[r][c] == '.') empty++
                else {
                    if (empty > 0) { sb.append(empty); empty = 0 }
                    sb.append(b[r][c])
                }
            }
            if (empty > 0) sb.append(empty)
            if (r < 7) sb.append('/')
        }
        return sb.toString()
    }

    private fun startState(): State {
        val rows = arrayOf(
            "rnbqkbnr", "pppppppp", "........", "........",
            "........", "........", "PPPPPPPP", "RNBQKBNR"
        )
        val b = Array(8) { r -> CharArray(8) { c -> rows[r][c] } }
        return State(b, 'w', "KQkq", -1, -1, 1)
    }

    private fun copyBoard(b: Array<CharArray>): Array<CharArray> =
        Array(8) { r -> b[r].copyOf() }

    private fun inferCastling(b: Array<CharArray>): String {
        val sb = StringBuilder()
        if (b[7][4] == 'K' && b[7][7] == 'R') sb.append('K')
        if (b[7][4] == 'K' && b[7][0] == 'R') sb.append('Q')
        if (b[0][4] == 'k' && b[0][7] == 'r') sb.append('k')
        if (b[0][4] == 'k' && b[0][0] == 'r') sb.append('q')
        return if (sb.isEmpty()) "-" else sb.toString()
    }

    private fun diffSquares(a: Array<CharArray>, b: Array<CharArray>): List<Pair<Int, Int>> {
        val list = ArrayList<Pair<Int, Int>>()
        for (r in 0..7) for (c in 0..7) if (a[r][c] != b[r][c]) list.add(r to c)
        return list
    }

    private fun weightedDiff(
        cand: Array<CharArray>,
        det: Array<CharArray>,
        detConf: Array<FloatArray>
    ): Pair<Int, Float> {
        var cnt = 0
        var w = 0f
        for (r in 0..7) {
            for (c in 0..7) {
                if (cand[r][c] != det[r][c]) {
                    cnt++
                    w += if (det[r][c] == '.') 0.55f else detConf[r][c]
                }
            }
        }
        return cnt to w
    }

    private fun isWhite(ch: Char) = ch in 'A'..'Z'
    private fun isBlack(ch: Char) = ch in 'a'..'z'
    private fun isOwn(ch: Char, turn: Char) = if (turn == 'w') isWhite(ch) else isBlack(ch)
    private fun isEnemy(ch: Char, turn: Char) = if (turn == 'w') isBlack(ch) else isWhite(ch)

    private fun isSquareAttacked(b: Array<CharArray>, tr: Int, tc: Int, byWhite: Boolean): Boolean {
        val pawnRow = if (byWhite) tr + 1 else tr - 1
        val pawnCh = if (byWhite) 'P' else 'p'
        if (pawnRow in 0..7) {
            if (tc - 1 >= 0 && b[pawnRow][tc - 1] == pawnCh) return true
            if (tc + 1 <= 7 && b[pawnRow][tc + 1] == pawnCh) return true
        }
        val knCh = if (byWhite) 'N' else 'n'
        for (d in KNIGHT_DIRS) {
            val r = tr + d[0]; val c = tc + d[1]
            if (r in 0..7 && c in 0..7 && b[r][c] == knCh) return true
        }
        val kCh = if (byWhite) 'K' else 'k'
        for (dr in -1..1) for (dc in -1..1) {
            if (dr == 0 && dc == 0) continue
            val r = tr + dr; val c = tc + dc
            if (r in 0..7 && c in 0..7 && b[r][c] == kCh) return true
        }
        val rCh = if (byWhite) 'R' else 'r'
        val qCh = if (byWhite) 'Q' else 'q'
        for (d in ROOK_DIRS) {
            var r = tr + d[0]; var c = tc + d[1]
            while (r in 0..7 && c in 0..7) {
                val ch = b[r][c]
                if (ch != '.') {
                    if (ch == rCh || ch == qCh) return true
                    break
                }
                r += d[0]; c += d[1]
            }
        }
        val bCh = if (byWhite) 'B' else 'b'
        for (d in BISHOP_DIRS) {
            var r = tr + d[0]; var c = tc + d[1]
            while (r in 0..7 && c in 0..7) {
                val ch = b[r][c]
                if (ch != '.') {
                    if (ch == bCh || ch == qCh) return true
                    break
                }
                r += d[0]; c += d[1]
            }
        }
        return false
    }

    internal fun isInCheck(b: Array<CharArray>, side: Char): Boolean {
        val kCh = if (side == 'w') 'K' else 'k'
        for (r in 0..7) for (c in 0..7) {
            if (b[r][c] == kCh) return isSquareAttacked(b, r, c, byWhite = (side == 'b'))
        }
        return true
    }

    private fun updateCastling(castling: String, fr: Int, fc: Int, tr: Int, tc: Int): String {
        if (castling == "-") return "-"
        val sb = StringBuilder(4)
        for (ch in castling) {
            val drop = when (ch) {
                'K' -> (fr == 7 && fc == 4) || (fr == 7 && fc == 7) || (tr == 7 && tc == 7)
                'Q' -> (fr == 7 && fc == 4) || (fr == 7 && fc == 0) || (tr == 7 && tc == 0)
                'k' -> (fr == 0 && fc == 4) || (fr == 0 && fc == 7) || (tr == 0 && tc == 7)
                'q' -> (fr == 0 && fc == 4) || (fr == 0 && fc == 0) || (tr == 0 && tc == 0)
                else -> true
            }
            if (!drop) sb.append(ch)
        }
        return if (sb.isEmpty()) "-" else sb.toString()
    }

    internal fun generateLegalMoves(st: State): List<MoveResult> {
        val out = ArrayList<MoveResult>(40)
        val b = st.board
        val turn = st.turn
        val nextTurn = if (turn == 'w') 'b' else 'w'
        val nextFull = if (turn == 'b') st.fullmove + 1 else st.fullmove

        fun tryAdd(
            nb: Array<CharArray>, fr: Int, fc: Int, tr: Int, tc: Int,
            epR: Int = -1, epC: Int = -1
        ) {
            if (!isInCheck(nb, turn)) {
                val nc = updateCastling(st.castling, fr, fc, tr, tc)
                out.add(MoveResult(State(nb, nextTurn, nc, epR, epC, nextFull), fr, fc, tr, tc))
            }
        }

        for (r in 0..7) {
            for (c in 0..7) {
                val p = b[r][c]
                if (!isOwn(p, turn)) continue
                when (p.lowercaseChar()) {
                    'p' -> {
                        val dir = if (turn == 'w') -1 else 1
                        val startR = if (turn == 'w') 6 else 1
                        val promoR = if (turn == 'w') 0 else 7
                        val promos = if (turn == 'w') charArrayOf('Q', 'R', 'B', 'N') else charArrayOf('q', 'r', 'b', 'n')

                        val r1 = r + dir
                        if (r1 in 0..7 && b[r1][c] == '.') {
                            if (r1 == promoR) {
                                for (pr in promos) {
                                    val nb = copyBoard(b); nb[r][c] = '.'; nb[r1][c] = pr
                                    tryAdd(nb, r, c, r1, c)
                                }
                            } else {
                                val nb = copyBoard(b); nb[r][c] = '.'; nb[r1][c] = p
                                tryAdd(nb, r, c, r1, c)
                                val r2 = r + 2 * dir
                                if (r == startR && b[r2][c] == '.') {
                                    val nb2 = copyBoard(b); nb2[r][c] = '.'; nb2[r2][c] = p
                                    tryAdd(nb2, r, c, r2, c, epR = r1, epC = c)
                                }
                            }
                        }
                        for (dc in intArrayOf(-1, 1)) {
                            val nc = c + dc
                            if (r1 !in 0..7 || nc !in 0..7) continue
                            if (isEnemy(b[r1][nc], turn)) {
                                if (r1 == promoR) {
                                    for (pr in promos) {
                                        val nb = copyBoard(b); nb[r][c] = '.'; nb[r1][nc] = pr
                                        tryAdd(nb, r, c, r1, nc)
                                    }
                                } else {
                                    val nb = copyBoard(b); nb[r][c] = '.'; nb[r1][nc] = p
                                    tryAdd(nb, r, c, r1, nc)
                                }
                            } else if (r1 == st.epRow && nc == st.epCol) {
                                val nb = copyBoard(b)
                                nb[r][c] = '.'
                                nb[r][nc] = '.'
                                nb[r1][nc] = p
                                tryAdd(nb, r, c, r1, nc)
                            }
                        }
                    }
                    'n' -> {
                        for (d in KNIGHT_DIRS) {
                            val nr = r + d[0]; val nc = c + d[1]
                            if (nr in 0..7 && nc in 0..7 && !isOwn(b[nr][nc], turn)) {
                                val nb = copyBoard(b); nb[r][c] = '.'; nb[nr][nc] = p
                                tryAdd(nb, r, c, nr, nc)
                            }
                        }
                    }
                    'b', 'r', 'q' -> {
                        val dirs = when (p.lowercaseChar()) {
                            'b' -> BISHOP_DIRS
                            'r' -> ROOK_DIRS
                            else -> QUEEN_DIRS
                        }
                        for (d in dirs) {
                            var nr = r + d[0]; var nc = c + d[1]
                            while (nr in 0..7 && nc in 0..7) {
                                if (isOwn(b[nr][nc], turn)) break
                                val nb = copyBoard(b); nb[r][c] = '.'; nb[nr][nc] = p
                                tryAdd(nb, r, c, nr, nc)
                                if (b[nr][nc] != '.') break
                                nr += d[0]; nc += d[1]
                            }
                        }
                    }
                    'k' -> {
                        for (dr in -1..1) for (dc in -1..1) {
                            if (dr == 0 && dc == 0) continue
                            val nr = r + dr; val nc = c + dc
                            if (nr in 0..7 && nc in 0..7 && !isOwn(b[nr][nc], turn)) {
                                val nb = copyBoard(b); nb[r][c] = '.'; nb[nr][nc] = p
                                tryAdd(nb, r, c, nr, nc)
                            }
                        }
                        val homeR = if (turn == 'w') 7 else 0
                        val enemyWhite = (turn == 'b')
                        if (r == homeR && c == 4 && !isSquareAttacked(b, homeR, 4, enemyWhite)) {
                            val ksFlag = if (turn == 'w') 'K' else 'k'
                            val qsFlag = if (turn == 'w') 'Q' else 'q'
                            val rookCh = if (turn == 'w') 'R' else 'r'
                            if (st.castling.contains(ksFlag) && b[homeR][7] == rookCh &&
                                b[homeR][5] == '.' && b[homeR][6] == '.' &&
                                !isSquareAttacked(b, homeR, 5, enemyWhite) &&
                                !isSquareAttacked(b, homeR, 6, enemyWhite)
                            ) {
                                val nb = copyBoard(b)
                                nb[homeR][4] = '.'; nb[homeR][7] = '.'
                                nb[homeR][6] = p; nb[homeR][5] = rookCh
                                tryAdd(nb, homeR, 4, homeR, 6)
                            }
                            if (st.castling.contains(qsFlag) && b[homeR][0] == rookCh &&
                                b[homeR][1] == '.' && b[homeR][2] == '.' && b[homeR][3] == '.' &&
                                !isSquareAttacked(b, homeR, 3, enemyWhite) &&
                                !isSquareAttacked(b, homeR, 2, enemyWhite)
                            ) {
                                val nb = copyBoard(b)
                                nb[homeR][4] = '.'; nb[homeR][0] = '.'
                                nb[homeR][2] = p; nb[homeR][3] = rookCh
                                tryAdd(nb, homeR, 4, homeR, 2)
                            }
                        }
                    }
                }
            }
        }
        return out
    }

    companion object {
        private const val START_PLACEMENT = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR"
        private val KNIGHT_DIRS = arrayOf(
            intArrayOf(-2, -1), intArrayOf(-2, 1), intArrayOf(-1, -2), intArrayOf(-1, 2),
            intArrayOf(1, -2), intArrayOf(1, 2), intArrayOf(2, -1), intArrayOf(2, 1)
        )
        private val ROOK_DIRS = arrayOf(
            intArrayOf(-1, 0), intArrayOf(1, 0), intArrayOf(0, -1), intArrayOf(0, 1)
        )
        private val BISHOP_DIRS = arrayOf(
            intArrayOf(-1, -1), intArrayOf(-1, 1), intArrayOf(1, -1), intArrayOf(1, 1)
        )
        private val QUEEN_DIRS = ROOK_DIRS + BISHOP_DIRS
    }
}
