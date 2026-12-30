package com.chesslens.overlay.model

import android.graphics.RectF

enum class BoardType(val cols: Int, val rows: Int, val label: String) {
    CHESS_8X8(8, 8, "Cờ vua (8x8)"),
    XIANGQI_9X10(9, 10, "Cờ tướng (9x10)"),
    GO_19X19(19, 19, "Cờ vây (19x19)"),
    UNKNOWN(8, 8, "Tự động")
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
    val mateIn: Int? = null,
    val pvLines: List<String> = emptyList(),
    val commentary: String = "",
    val arrows: List<MoveArrow> = emptyList()
)
