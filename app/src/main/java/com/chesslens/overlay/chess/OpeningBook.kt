package com.chesslens.overlay.chess

/**
 * Compact opening book for Book Move classification (strictly opening phase only).
 * Once the game leaves book or passes MAX_BOOK_PLIES (10 plies = 5 full moves),
 * book classification stays permanently disabled until Reset ván.
 */
object OpeningBook {
    const val MAX_BOOK_PLIES = 10

    // Common opening lines in UCI notation (space-separated from move 1)
    private val LINES = listOf(
        // King's Pawn (1.e4)
        "e2e4 e7e5 g1f3 b8c6 f1b5 a7a6 b5a4 g8f6 e1g1 f8e7", // Ruy Lopez
        "e2e4 e7e5 g1f3 b8c6 f1c4 f8c5 c2c3 g8f6 d2d4 e5d4", // Italian Giuoco Piano
        "e2e4 e7e5 g1f3 b8c6 f1c4 g8f6 d2d3 f8c5",           // Italian Two Knights
        "e2e4 e7e5 g1f3 b8c6 d2d4 e5d4 f3d4 g8f6",           // Scotch
        "e2e4 e7e5 g1f3 g8f6 f3e5 d7d6 e5f3 f6e4",           // Petrov
        "e2e4 e7e5 g1f3 d7d6 d2d4 e5d4 f3d4",                // Philidor
        "e2e4 c7c5 g1f3 d7d6 d2d4 c5d4 f3d4 g8f6 b1c3 a7a6", // Sicilian Najdorf
        "e2e4 c7c5 g1f3 b8c6 d2d4 c5d4 f3d4 g8f6 b1c3 e7e5", // Sicilian Sveshnikov
        "e2e4 c7c5 g1f3 e7e6 d2d4 c5d4 f3d4 a7a6",           // Sicilian Kan
        "e2e4 c7c5 c2c3 g8f6 e4e5 f6d5 d2d4",                // Sicilian Alapin
        "e2e4 e7e6 d2d4 d7d5 b1c3 g8f6 c1g5 f8e7",           // French
        "e2e4 e7e6 d2d4 d7d5 e4e5 c7c5 c2c3 b8c6",           // French Advance
        "e2e4 c7c6 d2d4 d7d5 b1c3 d5e4 c3e4 c8f5",           // Caro-Kann
        "e2e4 d7d5 e4d5 d8d5 b1c3 d5a5",                     // Scandinavian
        "e2e4 d7d6 d2d4 g8f6 b1c3 g7g6",                     // Pirc
        // Queen's Pawn (1.d4)
        "d2d4 d7d5 c2c4 e7e6 b1c3 g8f6 c1g5 f8e7",           // QGD
        "d2d4 d7d5 c2c4 d5c4 g1f3 g8f6 e2e3 e7e6",           // QGA
        "d2d4 d7d5 c2c4 c7c6 g1f3 g8f6 b1c3 d5c4",           // Slav
        "d2d4 d7d5 c1f4 g8f6 e2e3 c7c5 c2c3 b8c6",           // London
        "d2d4 g8f6 c2c4 g7g6 b1c3 f8g7 e2e4 d7d6",           // King's Indian
        "d2d4 g8f6 c2c4 e7e6 b1c3 f8b4 e2e3 e8g8",           // Nimzo-Indian
        "d2d4 g8f6 c2c4 e7e6 g1f3 b7b6",                     // Queen's Indian
        "d2d4 g8f6 c2c4 g7g6 b1c3 d7d5",                     // Grunfeld
        // Flank (1.c4 / 1.Nf3)
        "c2c4 e7e5 b1c3 g8f6 g1f3 b8c6",                     // English
        "c2c4 c7c5 b1c3 b8c6 g1f3 g8f6",                     // Symmetrical English
        "g1f3 d7d5 d2d4 g8f6 c2c4 e7e6",                     // Reti / Zukertort
        "g1f3 g8f6 c2c4 c7c5 b1c3 b8c6"
    ).map { it.split(" ") }

    private val history = mutableListOf<String>()
    private var leftBook = false

    fun reset() {
        history.clear()
        leftBook = false
    }

    /**
     * Records the actual played UCI move and returns the opening book check result.
     * Strictly returns false if past MAX_BOOK_PLIES or once any prior move left the book.
     */
    fun recordAndIsBook(uci: String): Boolean {
        if (uci.length < 4) return false
        history.add(uci.take(4))
        if (leftBook || history.size > MAX_BOOK_PLIES) {
            leftBook = true
            return false
        }
        val matches = LINES.any { line ->
            history.size <= line.size && history.indices.all { i -> line[i] == history[i] }
        }
        if (!matches) leftBook = true
        return matches
    }
}
