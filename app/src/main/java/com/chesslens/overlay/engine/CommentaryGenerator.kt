package com.chesslens.overlay.engine

object CommentaryGenerator {
    fun build(
        evalCp: Int,
        mateIn: Int?,
        bestMove: String,
        threatMove: String,
        psychMove: String
    ): String {
        val evalText = when {
            mateIn != null && mateIn > 0 -> "Chiếu hết sau $mateIn nước!"
            mateIn != null && mateIn < 0 -> "Cẩn thận bị chiếu hết sau ${-mateIn} nước!"
            evalCp >= 300 -> "Ưu thế thắng lớn (+${evalCp / 100.0})"
            evalCp >= 100 -> "Đang nhỉnh hơn (+${evalCp / 100.0})"
            evalCp <= -300 -> "Nguy hiểm, đang thua đậm (${evalCp / 100.0})"
            evalCp <= -100 -> "Đang bất lợi (${evalCp / 100.0})"
            else -> "Thế cờ cân bằng (${evalCp / 100.0})"
        }
        val sb = StringBuilder(evalText)
        if (bestMove.isNotBlank()) sb.append(" • Tốt nhất: $bestMove")
        if (threatMove.isNotBlank()) sb.append(" • Đe doạ: $threatMove")
        if (psychMove.isNotBlank()) sb.append(" • Bẫy tâm lí: $psychMove")
        return sb.toString()
    }
}
