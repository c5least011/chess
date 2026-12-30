package com.chesslens.overlay.engine

import com.chesslens.overlay.model.AnalysisResult
import com.chesslens.overlay.model.MoveQuality

object CommentaryGenerator {
    /**
     * Separate commentary generator strictly based on an existing AnalysisResult.
     */
    fun buildFromAnalysis(res: AnalysisResult): String {
        val scoreStr = when {
            res.mateIn != null && res.mateIn > 0 -> "Chiếu hết sau ${res.mateIn} nước"
            res.mateIn != null && res.mateIn < 0 -> "Nguy cơ bị chiếu hết sau ${-res.mateIn} nước"
            res.evalCp >= 300 -> "Ưu thế thắng lớn (+${"%.2f".format(res.evalCp / 100.0)})"
            res.evalCp >= 100 -> "Đang chiếm ưu thế (+${"%.2f".format(res.evalCp / 100.0)})"
            res.evalCp <= -300 -> "Đang thua đậm (${"%.2f".format(res.evalCp / 100.0)})"
            res.evalCp <= -100 -> "Đang bất lợi (${"%.2f".format(res.evalCp / 100.0)})"
            else -> "Thế cờ cân bằng (${"%.2f".format(res.evalCp / 100.0)})"
        }

        val qualityAdvice = when (res.quality) {
            MoveQuality.BRILLIANT -> "Đòn đánh xuất sắc, tạo lợi thế quyết định!"
            MoveQuality.GREAT -> "Nước đi duy nhất / rất chuẩn để giữ nhịp."
            MoveQuality.BEST -> "Đúng với lựa chọn tối ưu của engine."
            MoveQuality.GOOD -> "Nước đi an toàn, duy trì thế trận ổn định."
            MoveQuality.INTERESTING -> "Nước đi táo bạo, dễ gây áp lực tâm lí đối thủ."
            MoveQuality.INACCURACY -> "Hơi mất nhịp (${res.deltaCp / 100.0}), có phương án tốt hơn."
            MoveQuality.MISTAKE -> "Đánh mất lợi thế đáng kể (${res.deltaCp / 100.0})."
            MoveQuality.MISS -> "Bỏ lỡ cơ hội chiến thuật quan trọng."
            MoveQuality.BLUNDER -> "Sai lầm nghiêm trọng (${res.deltaCp / 100.0}), dễ thua ván."
        }

        return "${res.quality.label} • $scoreStr. $qualityAdvice"
    }
}
