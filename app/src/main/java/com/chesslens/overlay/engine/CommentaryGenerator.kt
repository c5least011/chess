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

    private fun clip36(s: String): String {
        val words = s.trim().split(Regex("""\s+""")).filter { it.isNotEmpty() }
        return if (words.size <= 36) words.joinToString(" ") else words.take(36).joinToString(" ")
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
            return clip36(if (res.mateIn > 0) {
                "Sát cục! Chiếu hết sau ${res.mateIn} nước — tiếp tục với ${res.bestMoveUci}."
            } else {
                "Nguy cơ chiếu hết sau ${-res.mateIn} nước"
            })
        }

        // Special moves
        if (ctx.isCastle) {
            return clip36("Nhập thành an toàn, mở Xe")
        }
        if (ctx.isPromotion) {
            return clip36("Phong cấp ưu thế (${"%+.1f".format(res.evalCp / 100.0)})")
        }

        // Quality + tactical context
        val out = when (res.quality) {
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
        return clip36(out)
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
            val pName = pieceName(ctx.movedPiece)
            val capInfo = if (ctx.capturedPiece != '.') "ăn ${pieceName(ctx.capturedPiece)}" else "không ăn quân"
            val special = buildString {
                if (ctx.isCastle) append("nhập thành, ")
                if (ctx.isPromotion) append("phong cấp, ")
                if (ctx.isCenterMove) append("chiếm trung tâm, ")
            }
            val evStr = "%+.2f".format(res.evalCp / 100.0)
            val deltaStr = "%+.2f".format(res.deltaCp / 100.0)
            val prompt = buildString {
                append("Phân tích đúng 1-2 câu tiếng Việt (<= 36 từ) dựa CHÍNH XÁC trên số liệu Stockfish sau. ")
                append("CẤM bịa quân cờ không có trong dữ liệu, CẤM nói lời động viên chung chung, CẤM ghi chữ Ta hay Địch.\n")
                append("- Nước vừa đi: $pName ${ctx.lastMoveUci} ($capInfo${if (special.isNotEmpty()) ", ${special.trimEnd(',', ' ')}" else ""})\n")
                append("- Đánh giá: ${res.quality.label} | Eval: $evStr | Thay đổi: $deltaStr\n")
                if (res.mateIn != null) append("- Chiếu hết: ${res.mateIn} nước\n")
                if (res.bestMoveUci.length >= 4 && res.bestMoveUci != ctx.lastMoveUci) {
                    append("- Nước máy thích hơn: ${res.bestMoveUci}\n")
                }
                if (res.threatUci.length >= 4) append("- Đe doạ trực tiếp từ đối thủ: ${res.threatUci}\n")
                if (res.ourThreatUci.length >= 4) append("- Đòn tiếp theo có thể ép địch: ${res.ourThreatUci}\n")
                append("Giải thích ngắn: vì sao nước này ${res.quality.label.lowercase()}, có mối đe doạ gì và nên chú ý ô/nước nào.")
            }
            val body = JSONObject().apply {
                put("systemInstruction", JSONObject().put("parts", JSONArray().put(
                    JSONObject().put("text", "Bạn là bộ tóm tắt phân tích Stockfish. Chỉ giải thích dữ liệu được cấp, giọng súc tích, thực tế, không bịa đặt.")
                )))
                put("contents", JSONArray().put(
                    JSONObject().put("parts", JSONArray().put(
                        JSONObject().put("text", prompt)
                    ))
                ))
                put("generationConfig", JSONObject().apply {
                    put("temperature", 0.2)
                    put("maxOutputTokens", 96)
                })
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
                if (text.isNotBlank()) clip36(text) else clip36(local)
            } else local
        } catch (_: Exception) {
            local
        }
    }

    /**
     * Ultra-low-token AI opponent psychology prediction using Gemini Flash Lite (~40 tokens).
     * Returns Pair(uciMove, shortReason) predicting the opponent's most likely human response/trap.
     */
    fun predictOpponentPsychAi(
        fen: String,
        bestMove: String,
        oppReply: String,
        apiKey: String
    ): Pair<String, String>? {
        if (apiKey.isBlank() || fen.isBlank()) return null
        return try {
            val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash-lite:generateContent?key=$apiKey")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 3000
                readTimeout = 4000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
            val prompt = "FEN:$fen Best:$bestMove OppSF:$oppReply. Đoán 1 nước đối thủ dễ đi theo tâm lí người (ưu tiên nước tự nhiên hoặc dễ sập bẫy). Trả ONLY JSON: {\"m\":\"uci4\",\"r\":\"<=8 từ\"}"
            val body = JSONObject().apply {
                put("contents", JSONArray().put(
                    JSONObject().put("parts", JSONArray().put(
                        JSONObject().put("text", prompt)
                    ))
                ))
                put("generationConfig", JSONObject().apply {
                    put("maxOutputTokens", 48)
                    put("temperature", 0.3)
                })
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }
            if (conn.responseCode in 200..299) {
                val resp = conn.inputStream.bufferedReader().use { it.readText() }
                val raw = JSONObject(resp)
                    .getJSONArray("candidates")
                    .getJSONObject(0)
                    .getJSONObject("content")
                    .getJSONArray("parts")
                    .getJSONObject(0)
                    .getString("text")
                    .trim()
                val start = raw.indexOf('{')
                val end = raw.lastIndexOf('}')
                if (start in 0 until end) {
                    val obj = JSONObject(raw.substring(start, end + 1))
                    val m = obj.optString("m", "").trim().lowercase()
                    val r = obj.optString("r", "").trim()
                    if (m.length >= 4 && m[0] in 'a'..'h' && m[1] in '1'..'8' && m[2] in 'a'..'h' && m[3] in '1'..'8') {
                        m.take(4) to r
                    } else null
                } else null
            } else null
        } catch (_: Exception) {
            null
        }
    }
}
