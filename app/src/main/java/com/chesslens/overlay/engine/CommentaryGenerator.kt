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
    val fen: String = "",
    val prevBestMoveUci: String = ""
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

    /**
     * Pure analytical commentary on the move just played (NO "Nên đi", NO "Đề phòng", NO "Đòn tiếp").
     * Explains quality, material/capture, eval & delta, and tactical consequence.
     */
    fun buildSmartLocal(res: AnalysisResult, ctx: MoveContext): String {
        val mv = ctx.lastMoveUci
        val pName = pieceName(ctx.movedPiece)
        val capName = if (ctx.capturedPiece != '.') pieceName(ctx.capturedPiece) else null
        val dest = if (mv.length >= 4) mv.substring(2, 4) else ""

        // Stockfish side-to-move is opponent after our move -> negate eval/mate for our perspective
        val myEvalCp = -res.evalCp
        val ev = "%+.1f".format(myEvalCp / 100.0)
        val delta = "%+.1f".format(res.deltaCp / 100.0)

        if (res.mateIn != null) {
            return clip36(if (res.mateIn < 0) {
                "Nước $pName $dest mở ra thế chiếu hết cưỡng bức sau ${-res.mateIn} nước."
            } else {
                "Nước $pName $dest để lộ đòn chiếu hết sau ${res.mateIn} nước."
            })
        }

        if (ctx.isCastle) {
            return clip36("Nhập thành củng cố an toàn Vua và kết nối Xe ($ev).")
        }
        if (ctx.isPromotion) {
            return clip36("Phong cấp tạo ưu thế chất vượt trội ($ev, $delta).")
        }

        val out = when (res.quality) {
            MoveQuality.BOOK -> "Nước $pName $dest đi theo lý thuyết khai cuộc ($ev)."
            MoveQuality.BRILLIANT -> {
                if (capName != null) "Thí quân bằng $pName ăn $capName ($ev, $delta), phá vỡ cấu trúc phòng thủ."
                else "Thí quân sắc bén với $pName $dest ($ev, $delta), tạo ưu thế chiến thuật rõ rệt."
            }
            MoveQuality.GREAT -> {
                if (capName != null) "Nước duy nhất chuẩn xác: $pName ăn $capName giữ vững lợi thế ($ev, $delta)."
                else "Nước $pName $dest là phương án duy nhất giữ chặt ưu thế ($ev, $delta)."
            }
            MoveQuality.BLUNDER -> {
                if (capName != null) "Sai lầm nghiêm trọng ($ev, $delta): ăn $capName nhưng mất cân bằng thế trận."
                else "Sai lầm nghiêm trọng với $pName $dest ($ev, mất lợi thế $delta)."
            }
            MoveQuality.MISS -> {
                "Bỏ lỡ cơ hội thắng rõ với $pName $dest ($ev, hụt $delta)."
            }
            MoveQuality.MISTAKE -> {
                if (capName != null) "Ăn $capName bằng $pName làm giảm ưu thế đáng kể ($ev, $delta)."
                else "Nước $pName $dest thiếu chính xác, tụt điểm rõ rệt ($ev, $delta)."
            }
            MoveQuality.INACCURACY -> {
                if (ctx.isCenterMove) "Đẩy $pName ra $dest hơi vội, giảm nhẹ độ chặt thế trận ($ev, $delta)."
                else "Nước $pName $dest chưa thật tối ưu, mất nhẹ ưu thế ($ev, $delta)."
            }
            MoveQuality.INTERESTING -> {
                "Nước $pName $dest mạo hiểm có tính toán ($ev, $delta), tạo biến phức tạp."
            }
            MoveQuality.BEST, MoveQuality.GOOD -> {
                when {
                    capName != null -> "Ăn $capName gọn gàng bằng $pName ($ev, $delta), duy trì cấu trúc tốt."
                    ctx.isCenterMove -> "Đẩy $pName chiếm ô trung tâm $dest ($ev, $delta), mở không gian phát triển."
                    ctx.movedPiece.lowercaseChar() in listOf('n', 'b') -> "Phát triển $pName lên $dest ($ev, $delta), tăng áp lực khu trung tâm."
                    mv.isNotBlank() -> "Nước $pName $dest vững chắc ($ev, $delta), giữ thế cân bằng ổn định."
                    else -> "Thế trận hiện tại ở mức $ev."
                }
            }
        }
        return clip36(out)
    }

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
            val evStr = "%+.2f".format(-res.evalCp / 100.0)
            val deltaStr = "%+.2f".format(res.deltaCp / 100.0)
            val prompt = buildString {
                append("Phân tích đúng 1-2 câu tiếng Việt (<= 36 từ) về nước VỪA ĐI dựa CHÍNH XÁC trên số liệu Stockfish sau.\n")
                append("CẤM gợi ý nước tiếp theo, CẤM viết 'Nên đi', 'Đề phòng', 'Đòn tiếp', CẤM bịa quân cờ không có trong dữ liệu, CẤM ghi chữ Ta hay Địch.\n")
                append("- Nước vừa đi: $pName ${ctx.lastMoveUci} ($capInfo${if (special.isNotEmpty()) ", ${special.trimEnd(',', ' ')}" else ""})\n")
                append("- Xếp loại: ${res.quality.label} | Eval: $evStr | Biến động: $deltaStr\n")
                if (res.mateIn != null) {
                    if (res.mateIn < 0) append("- Mở ra chiếu hết sau ${-res.mateIn} nước\n")
                    else append("- Để lộ chiếu hết sau ${res.mateIn} nước\n")
                }
                append("Chỉ giải thích ngắn gọn vì sao nước ${ctx.lastMoveUci} được đánh giá là ${res.quality.label.lowercase()} dựa trên ăn quân, eval và biến động điểm.")
            }
            val body = JSONObject().apply {
                put("systemInstruction", JSONObject().put("parts", JSONArray().put(
                    JSONObject().put("text", "Bạn chỉ phân tích chất lượng nước vừa đi dựa trên dữ liệu Stockfish. Không đưa lời khuyên, không gợi ý nước tiếp theo, không bịa đặt.")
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
     * Ultra-low-token AI opponent psychology picker using Gemini Flash Lite (~25 tokens).
     * Picks the single most human-like / trap-prone reply from verified Stockfish candidates.
     */
    fun predictOpponentPsychAi(
        fen: String,
        bestMove: String,
        oppReply: String,
        candidates: List<String>,
        apiKey: String
    ): Pair<String, String>? {
        if (apiKey.isBlank() || candidates.isEmpty()) return null
        val cleanCands = candidates.filter { it.length >= 4 }.distinct()
        if (cleanCands.isEmpty()) return null
        return try {
            val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash-lite:generateContent?key=$apiKey")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 3000
                readTimeout = 4000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
            val listStr = cleanCands.joinToString(",")
            val prompt = "FEN:$fen Best:$bestMove OppSF:$oppReply. Trong danh sách [$listStr], chọn ĐÚNG 1 nước người thường dễ đi nhất theo tâm lí (ưu tiên phản xạ tự nhiên/dễ sập bẫy). Trả ONLY JSON: {\"m\":\"<uci>\",\"r\":\"<=6 từ\"}"
            val body = JSONObject().apply {
                put("contents", JSONArray().put(
                    JSONObject().put("parts", JSONArray().put(
                        JSONObject().put("text", prompt)
                    ))
                ))
                put("generationConfig", JSONObject().apply {
                    put("maxOutputTokens", 36)
                    put("temperature", 0.2)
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
                    if (cleanCands.any { it.startsWith(m.take(4)) } && m.length >= 4) {
                        m.take(4) to r
                    } else null
                } else null
            } else null
        } catch (_: Exception) {
            null
        }
    }
}
