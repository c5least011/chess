package com.chesslens.overlay.chess

/** Su that tren ban co sau nc vua di, cung nguon voi mui ten de doa. */
object MoveFacts {
    private fun name(c: Char) = when (c.lowercaseChar()) {
        'p' -> "Tốt"; 'n' -> "Mã"; 'b' -> "Tượng"; 'r' -> "Xe"; 'q' -> "Hậu"; 'k' -> "Vua"; else -> "quân"
    }

    fun describe(fenAfter: String, uci: String, piece: Char, captured: Char): String {
        if (uci.length < 4) return ""
        val from = uci.substring(0, 2)
        val to = uci.substring(2, 4)
        val white = piece.isUpperCase()
        val me = if (white) 'w' else 'b'
        val them = if (white) 'b' else 'w'
        val rows = fenAfter.substringBefore(" ").split("/").map { row ->
            row.flatMap { if (it.isDigit()) List(it - '0') { '.' } else listOf(it) }.toCharArray()
        }.toTypedArray()
        if (rows.size != 8 || rows.any { it.size != 8 }) return ""

        val p = piece.lowercaseChar()
        val back = if (white) '1' else '8'
        val step = (to[1] - from[1]) * if (white) 1 else -1
        val action = when {
            captured != '.' -> "${name(piece)} ăn ${name(captured)} ở $to"
            (p == 'n' || p == 'b') && from[1] == back && to[1] != back -> "Phát triển ${name(piece)} lên $to"
            p != 'p' && p != 'k' && step < 0 -> "Lui ${name(piece)} về $to"
            else -> "${name(piece)} $from đến $to"
        }
        val notes = ArrayList<String>()
        if (GameTracker().isInCheck(rows, them)) notes.add("chiếu Vua")
        fun label(u: String): String {
            val target = rows[8 - (u[3] - '0')][u[2] - 'a']
            return if (target == '.') u.substring(0, 2) + "-" + u.substring(2, 4) else "ăn " + name(target) + " " + u.substring(2, 4)
        }
        ThreatFinder.find(fenAfter, me, 1).firstOrNull()?.let {
            notes.add(if (it.score >= 1000) "dọa chiếu hết" else "dọa ${label(it.uci)}")
        }
        ThreatFinder.find(fenAfter, them, 1).firstOrNull()?.let {
            notes.add(if (it.score >= 1000) "nhưng để hở chiếu hết" else "nhưng đối thủ có thể ${label(it.uci)}")
        }
        return (listOf(action) + notes).joinToString(", ")
    }
}
