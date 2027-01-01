package com.chesslens.overlay.model

import android.graphics.Color

enum class MoveQuality(
    val label: String,
    val symbol: String,
    val drawableName: String,
    val colorInt: Int
) {
    BOOK("Sách giáo khoa", "📖", "eval_book", Color.rgb(168, 136, 101)),
    BRILLIANT("Tuyệt vời (!!)", "!!", "eval_brilliant", Color.rgb(27, 172, 166)),
    GREAT("Rất hay (!)", "!", "eval_great", Color.rgb(92, 139, 176)),
    BEST("Tốt nhất (★)", "★", "eval_best", Color.rgb(129, 182, 76)),
    GOOD("Khá tốt", "👍", "eval_good", Color.rgb(150, 188, 75)),
    INTERESTING("Thú vị (!?)", "!?", "eval_interesting", Color.rgb(124, 108, 224)),
    INACCURACY("Chưa chuẩn (?!)", "?!", "eval_inaccuracy", Color.rgb(240, 193, 92)),
    MISTAKE("Sai lầm (?)", "?", "eval_mistake", Color.rgb(229, 143, 42)),
    MISS("Bỏ lỡ (×)", "×", "eval_miss", Color.rgb(238, 107, 94)),
    BLUNDER("Nước đi tệ (??)", "??", "eval_blunder", Color.rgb(202, 52, 49))
}

data class MoveArrow(
    val fromFile: Int,
    val fromRank: Int,
    val toFile: Int,
    val toRank: Int,
    val kind: ArrowKind
)

enum class ArrowKind {
    BEST_MOVE,
    THREAT,
    PSYCH_TRAP,
    OUR_THREAT
}

data class AnalysisResult(
    val bestMoveUci: String = "",
    val threatUci: String = "",
    val ourThreatUci: String = "",
    val psychMoveUci: String = "",
    val evalCp: Int = 0,
    val prevEvalCp: Int? = null,
    val deltaCp: Int = 0,
    val mateIn: Int? = null,
    val quality: MoveQuality = MoveQuality.BEST,
    val bestArrow: MoveArrow? = null,
    val threatArrows: List<MoveArrow> = emptyList(),
    val ourThreatArrows: List<MoveArrow> = emptyList(),
    val psychArrow: MoveArrow? = null,
    val badgeSquare: Pair<Int, Int>? = null,
    val requestId: Long = 0L,
    val fen: String = "",
    val pvLine: List<String> = emptyList(),
    val isCleanMove: Boolean = false,
    val psychCandidates: List<String> = emptyList()
)
