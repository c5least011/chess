package com.chesslens.overlay.engine

import com.chesslens.overlay.model.AnalysisResult
import com.chesslens.overlay.model.MoveQuality
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

data class MoveContext(
    val lastMoveUci: String = "",
    val movedPiece: Char = '.',
    val capturedPiece: Char = '.',
    val isCastle: Boolean = false,
    val isPromotion: Boolean = false,
    val isCenterMove: Boolean = false,
    val fen: String = ""
)

object CommentaryGenerator {

    private fun pieceName(ch: Char): String = when (ch.lowercaseChar()) {
        'p' -> "Tốt"
        'n' -> "Mã"
        'b' -> "Tượng"
        'r' -> "Xe"
        'q' -> "Hậu"
        'k' -> "Vua"
        else -> "quân"
    }

    fun buildSmartLocal(res: AnalysisResult, ctx: MoveContext): String {
        val mv = ctx.lastMoveUci
        val pName = pieceName(ctx.movedPiece)
        val capName = if (ctx.capturedPiece != '.') pieceName(ctx.capturedPiece) else null
        val dest = if (mv.length >= 4) mv.substring(2, 4) else ""
        val threatNote = buildString {
            if (res.threatUci.length >= 4) append(" Đề phòng ${res.threatUci}.")
            if (res.ourThreatUci.length >= 4) append(" Đòn tiếp: ${res.ourThreatUci}.")
        }
        val betterNote = if (res.bestMoveUci.length >= 4 && res.bestMoveUci != mv) " Nên đi ${res.bestMoveUci}." else ""

        // Mate cases first
        if (res.mateIn != null) {
            return if (res.mateIn > 0) {
                "Sát cục! Chiếu hết sau ${res.mateIn} nước — tiếp tục với ${res.bestMoveUci}."
            } else {
                "Nguy kịch! Có thể bị chiếu hết sau ${-res.mateIn} nước.$betterNote"
            }
        }

        // Special moves
        if (ctx.isCastle) {
            return "Nhập thành giữ Vua an toàn, kích hoạt Xe.$threatNote"
        }
        if (ctx.isPromotion) {
            return "Phong cấp tạo ưu thế áp đảo! (${"%.1f".format(res.evalCp / 100.0)})"
        }

        // Quality + tactical context
        return when (res.quality) {
            MoveQuality.BOOK -> "Nước đi khai cuộc theo sách giáo khoa ($mv)."
            MoveQuality.BRILLIANT -> {
                if (capName != null) "Đòn ${pName} ăn $capName quá đỉnh, mở toang thế trận!"
                else "Nước $pName $dest xuất sắc, tạo sức ép quyết định!"
            }
            MoveQuality.GREAT -> {
                if (capName != null) "Ăn $capName rất chuẩn, giữ trọn lợi thế."
                else "Nước $pName $dest rất sắc, duy trì nhịp tấn công."
            }
            MoveQuality.BLUNDER -> {
                val drop = "%.1f".format(res.deltaCp / 100.0)
                if (capName != null) "Hớ nặng ($drop)! Ăn $capName nhưng hở đòn phản công.$threatNote"
                else "Blunder $pName $dest ($drop)!$threatNote$betterNote"
            }
            MoveQuality.MISS -> {
                "Bỏ lỡ cơ hội chiến thuật với $pName $dest.$betterNote"
            }
            MoveQuality.MISTAKE -> {
                val drop = "%.1f".format(res.deltaCp / 100.0)
                "Đi $pName $dest hơi sai ($drop).$threatNote$betterNote"
            }
            MoveQuality.INACCURACY -> {
                if (ctx.isCenterMove) "Đẩy $pName ra $dest hơi sớm.$betterNote"
                else "Nước $pName $dest chưa tối ưu.$betterNote"
            }
            MoveQuality.INTERESTING -> {
                "Nước $pName $dest táo bạo, dễ gây áp lực tâm lí đối thủ.$threatNote"
            }
            MoveQuality.BEST, MoveQuality.GOOD -> {
                val ev = "%+.1f".format(res.evalCp / 100.0)
                when {
                    capName != null -> "Ăn $capName gọn gàng ($ev), giữ thế chủ động.$threatNote"
                    ctx.isCenterMove -> "Đẩy $pName chiếm trung tâm ($ev), mở đường cho Tượng/Hậu.$threatNote"
                    ctx.movedPiece.lowercaseChar() in listOf('n', 'b') -> "Phát triển $pName lên $dest ($ev), tăng kiểm soát ô trung tâm.$threatNote"
                    mv.isNotBlank() -> "Đi $pName $dest chắc chắn ($ev), cấu trúc ổn định.$threatNote"
                    else -> "Khai cuộc sẵn sàng ($ev), gợi ý mở màn: ${res.bestMoveUci}."
                }
            }
        }
    }

    /**
     * Optional AI short commentary via Gemini REST API (zero extra Gradle deps).
     * Falls back cleanly to [buildSmartLocal] when apiKey is blank or network fails.
     */
    fun buildWithOptionalAi(res: AnalysisResult, ctx: MoveContext, apiKey: String): String {
        val local = buildSmartLocal(res, ctx)
        if (apiKey.isBlank()) return local
        return try {
            val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash:generateContent?key=$apiKey")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 3500
                readTimeout = 4500
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
            val prompt = buildString {
                append("Bình luận 1-2 câu tiếng Việt súc tích (<= 28 từ), nêu rõ ý tưởng chiến thuật, lý do tốt/xấu và mối đe doạ chính. ")
                append("Không ghi số eval dài dòng. ")
                append("FEN: ${ctx.fen}. ")
                if (ctx.lastMoveUci.isNotBlank()) append("Vừa đi: ${ctx.lastMoveUci} (${res.quality.label}). ")
                append("Gợi ý tốt nhất: ${res.bestMoveUci}. ")
                if (res.threatUci.isNotBlank()) append("Đe doạ: ${res.threatUci}. ")
                append("Điểm cp: ${res.evalCp}.")
            }
            val body = JSONObject().apply {
                put("contents", JSONArray().put(
                    JSONObject().put("parts", JSONArray().put(
                        JSONObject().put("text", prompt)
                    ))
                ))
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use {
                it.write(body.toString())
            }
            if (conn.responseCode in 200..299) {
                val resp = conn.inputStream.bufferedReader().use { it.readText() }
                val text = JSONObject(resp)
                    .getJSONArray("candidates")
                    .getJSONObject(0)
                    .getJSONObject("content")
                    .getJSONArray("parts")
                    .getJSONObject(0)
                    .getString("text")
                    .trim()
                if (text.isNotBlank()) text else local
            } else local
        } catch (_: Exception) {
            local
        }
    }
}
