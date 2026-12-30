package com.chesslens.overlay.chess

/**
 * Lightweight internal chessboard state & FEN tracker.
 * Used with [com.chesslens.overlay.vision.MoveDiffTracker] to track real games
 * from the starting position without requiring an external CNN piece classifier.
 */
class SimpleChessState {

    // board[rank][file], rank 0 = 8th rank (top/Black home), rank 7 = 1st rank (bottom/White home)
    private val board = Array(8) { CharArray(8) { '.' } }
    var whiteToMove: Boolean = true
        private set
    private var castlingK = true
    private var castlingQ = true
    private var castlingk = true
    private var castlingq = true
    private var fullMove = 1
    var lastMoveUci: String = ""
        private set
    var lastToScreenSquare: Pair<Int, Int>? = null
        private set

    init {
        reset()
    }

    fun reset() {
        val initRows = arrayOf(
            "rnbqkbnr",
            "pppppppp",
            "........",
            "........",
            "........",
            "........",
            "PPPPPPPP",
            "RNBQKBNR"
        )
        for (r in 0..7) {
            for (f in 0..7) {
                board[r][f] = initRows[r][f]
            }
        }
        whiteToMove = true
        castlingK = true
        castlingQ = true
        castlingk = true
        castlingq = true
        fullMove = 1
        lastMoveUci = ""
        lastToScreenSquare = null
    }

    /**
     * Converts a screen-space square (file 0..7 left-right, rank 0..7 top-bottom)
     * to board-space (file 0..7 a-h, rank 0..7 where 0 = rank 8, 7 = rank 1).
     */
    private fun screenToBoard(sf: Int, sr: Int, whiteAtBottom: Boolean): Pair<Int, Int> {
        return if (whiteAtBottom) sf to sr else (7 - sf) to (7 - sr)
    }

    private fun boardToScreen(bf: Int, br: Int, whiteAtBottom: Boolean): Pair<Int, Int> {
        return if (whiteAtBottom) bf to br else (7 - bf) to (7 - br)
    }

    private fun isSidePiece(c: Char, white: Boolean): Boolean {
        return if (white) c in 'A'..'Z' else c in 'a'..'z'
    }

    /**
     * Applies a detected screen-space move diff (2 squares for normal move/capture,
     * or 4 squares for castling). Returns true if a valid move was applied.
     */
    fun applyScreenDiff(changedScreenSquares: List<Pair<Int, Int>>, whiteAtBottom: Boolean): Boolean {
        if (changedScreenSquares.size < 2) return false

        val changedBoard = changedScreenSquares.map { screenToBoard(it.first, it.second, whiteAtBottom) }

        // Castling check (4 squares changed on rank 1 or rank 8)
        if (changedBoard.size >= 4) {
            val rank0 = changedBoard.map { it.second }.toSet()
            if (rank0.size == 1) {
                val r = rank0.first()
                val files = changedBoard.map { it.first }.toSet()
                if (r == 7 && files.containsAll(setOf(4, 5, 6, 7)) && board[7][4] == 'K') {
                    applyInternalMove(4, 7, 6, 7, whiteAtBottom)
                    return true
                }
                if (r == 7 && files.containsAll(setOf(0, 2, 3, 4)) && board[7][4] == 'K') {
                    applyInternalMove(4, 7, 2, 7, whiteAtBottom)
                    return true
                }
                if (r == 0 && files.containsAll(setOf(4, 5, 6, 7)) && board[0][4] == 'k') {
                    applyInternalMove(4, 0, 6, 0, whiteAtBottom)
                    return true
                }
                if (r == 0 && files.containsAll(setOf(0, 2, 3, 4)) && board[0][4] == 'k') {
                    applyInternalMove(4, 0, 2, 0, whiteAtBottom)
                    return true
                }
            }
        }

        // Standard 2-square move or capture
        val sqA = changedBoard[0]
        val sqB = changedBoard[1]
        val pA = board[sqA.second][sqA.first]
        val pB = board[sqB.second][sqB.first]

        val (from, to) = when {
            isSidePiece(pA, whiteToMove) && !isSidePiece(pB, whiteToMove) -> sqA to sqB
            isSidePiece(pB, whiteToMove) && !isSidePiece(pA, whiteToMove) -> sqB to sqA
            pA != '.' && pB == '.' -> sqA to sqB
            pB != '.' && pA == '.' -> sqB to sqA
            // Fallback: use side-matching or abort if both empty
            pA == '.' && pB == '.' -> return false
            else -> sqA to sqB
        }

        applyInternalMove(from.first, from.second, to.first, to.second, whiteAtBottom)
        return true
    }

    private fun applyInternalMove(ff: Int, fr: Int, tf: Int, tr: Int, whiteAtBottom: Boolean) {
        val piece = board[fr][ff]
        if (piece == '.') return

        board[fr][ff] = '.'
        // Auto-promote pawn to queen on last rank
        val placed = when {
            piece == 'P' && tr == 0 -> 'Q'
            piece == 'p' && tr == 7 -> 'q'
            else -> piece
        }
        board[tr][tf] = placed

        // Move rook on castling
        if (piece == 'K' && fr == 7 && ff == 4) {
            if (tf == 6) { board[7][7] = '.'; board[7][5] = 'R' }
            if (tf == 2) { board[7][0] = '.'; board[7][3] = 'R' }
            castlingK = false; castlingQ = false
        }
        if (piece == 'k' && fr == 0 && ff == 4) {
            if (tf == 6) { board[0][7] = '.'; board[0][5] = 'r' }
            if (tf == 2) { board[0][0] = '.'; board[0][3] = 'r' }
            castlingk = false; castlingq = false
        }

        // Update rook castling flags
        if (ff == 7 && fr == 7 || tf == 7 && tr == 7) castlingK = false
        if (ff == 0 && fr == 7 || tf == 0 && tr == 7) castlingQ = false
        if (ff == 7 && fr == 0 || tf == 7 && tr == 0) castlingk = false
        if (ff == 0 && fr == 0 || tf == 0 && tr == 0) castlingq = false

        val fChar = ('a' + ff)
        val rChar = ('8' - fr)
        val tfChar = ('a' + tf)
        val trChar = ('8' - tr)
        lastMoveUci = "$fChar$rChar$tfChar$trChar"
        lastToScreenSquare = boardToScreen(tf, tr, whiteAtBottom)

        if (!whiteToMove) fullMove++
        whiteToMove = !whiteToMove
    }

    fun toFen(): String {
        val sb = StringBuilder()
        for (r in 0..7) {
            var empty = 0
            for (f in 0..7) {
                val c = board[r][f]
                if (c == '.') {
                    empty++
                } else {
                    if (empty > 0) { sb.append(empty); empty = 0 }
                    sb.append(c)
                }
            }
            if (empty > 0) sb.append(empty)
            if (r < 7) sb.append('/')
        }
        sb.append(if (whiteToMove) " w " else " b ")
        val castling = buildString {
            if (castlingK) append('K')
            if (castlingQ) append('Q')
            if (castlingk) append('k')
            if (castlingq) append('q')
        }
        sb.append(if (castling.isEmpty()) "-" else castling)
        sb.append(" - 0 ").append(fullMove)
        return sb.toString()
    }
}
