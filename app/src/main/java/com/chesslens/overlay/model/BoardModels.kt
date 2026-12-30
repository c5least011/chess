package com.chesslens.overlay.model

import android.graphics.Color
import android.graphics.RectF

enum class BoardType(val cols: Int, val rows: Int, val label: String) {
    CHESS_8X8(8, 8, "Cờ vua (8x8)"),
    XIANGQI_9X10(9, 10, "Cờ tướng (9x10)"),
    GO_19X19(19, 19, "Cờ vây (19x19)"),
    UNKNOWN(8, 8, "Tự động")
}

enum class MoveQuality(
    val label: String,
    val symbol: String,
    val drawableName: String,
    val colorInt: Int
) {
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

data class DetectedBoard(
    val type: BoardType,
    val bounds: RectF,
    val isLandscape: Boolean,
    val fen: String,
    val whiteAtBottom: Boolean
)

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
    PSYCH_TRAP
}

data class AnalysisResult(
    val bestMoveUci: String = "",
    val threatUci: String = "",
    val psychMoveUci: String = "",
    val evalCp: Int = 0,
    val prevEvalCp: Int? = null,
    val deltaCp: Int = 0,
    val mateIn: Int? = null,
    val quality: MoveQuality = MoveQuality.GOOD,
    val pvLines: List<String> = emptyList(),
    val bestArrow: MoveArrow? = null,
    val threatArrow: MoveArrow? = null,
    val psychArrow: MoveArrow? = null,
    val badgeSquare: Pair<Int, Int>? = null,
    val source: String = "",
    val errorMsg: String = ""
)
