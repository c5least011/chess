package com.chesslens.overlay.engine

import com.chesslens.overlay.model.AnalysisResult
import com.chesslens.overlay.model.MoveQuality

object CommentaryGenerator {
    fun buildFromAnalysis(res: AnalysisResult): String {
        val scoreStr = when {
            res.mateIn != null && res.mateIn > 0 -> "Chiếu hết sau ${res.mateIn} nước!"
            res.mateIn != null && res.mateIn < 0 -> "Cẩn thận chiếu hết sau ${-res.mateIn} nước!"
            res.evalCp >= 300 -> "Ưu thế thắng lớn (+${"%.1f".format(res.evalCp / 100.0)})"
            res.evalCp >= 100 -> "Đang nhỉnh hơn (+${"%.1f".format(res.evalCp / 100.0)})"
            res.evalCp <= -300 -> "Đang thua đậm (${"%.1f".format(res.evalCp / 100.0)})"
            res.evalCp <= -100 -> "Đang bất lợi (${"%.1f".format(res.evalCp / 100.0)})"
            else -> "Thế cờ cân bằng (${"%.1f".format(res.evalCp / 100.0)})"
        }

        val hint = when (res.quality) {
            MoveQuality.BRILLIANT -> "Đòn đánh xuất sắc!"
            MoveQuality.GREAT -> "Nước đi rất chuẩn giữ nhịp."
            MoveQuality.BEST -> "Tốt nhất theo Stockfish."
            MoveQuality.GOOD -> "Nước đi ổn định."
            MoveQuality.INTERESTING -> "Nước táo bạo, dễ gây áp lực tâm lí."
            MoveQuality.INACCURACY -> "Hơi thiếu chính xác (${"%.1f".format(res.deltaCp / 100.0)})."
            MoveQuality.MISTAKE -> "Sai lầm (${"%.1f".format(res.deltaCp / 100.0)})."
            MoveQuality.MISS -> "Bỏ lỡ cơ hội chiến thuật."
            MoveQuality.BLUNDER -> "Blunder nặng (${"%.1f".format(res.deltaCp / 100.0)})!"
        }
        return "${res.quality.symbol} $scoreStr — $hint"
    }
}
