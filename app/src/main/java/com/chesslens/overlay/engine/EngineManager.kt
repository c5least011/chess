package com.chesslens.overlay.engine

import android.content.Context
import com.chesslens.overlay.model.AnalysisResult
import com.chesslens.overlay.model.ArrowKind
import com.chesslens.overlay.model.MoveArrow
import com.chesslens.overlay.model.MoveQuality
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class EngineConfig(
    val strengthLevel: Int = 20,
    val maxThinkMs: Long = 1000L,
    val useApiFallback: Boolean = true,
    val humanPsychMode: Boolean = true
)

/**
 * Refactored multi-backend engine manager:
 * 1. Local Stockfish UCI (if bundled in assets/stockfish)
 * 2. Lichess Cloud Eval API (GET, fast, MultiPV=3, zero auth)
 * 3. Chess-API.com fallback (POST, works for positions not in cloud DB)
 * Always reports exact errorMsg instead of failing silently.
 */
class EngineManager(private val context: Context) {

    private var sfProcess: Process? = null
    private var sfIn: BufferedWriter? = null
    private var sfOut: BufferedReader? = null
    private var lastEvalCp: Int? = null

    private val http = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    fun isLocalReady(): Boolean = sfProcess != null

    fun startLocalStockfishIfPresent(): Boolean {
        val bin = File(context.filesDir, "stockfish")
        if (!bin.exists()) {
            try {
                context.assets.open("stockfish").use { input ->
                    bin.outputStream().use { output -> input.copyTo(output) }
                }
                bin.setExecutable(true)
            } catch (_: Exception) {
                return false
            }
        }
        return try {
            sfProcess = ProcessBuilder(bin.absolutePath).redirectErrorStream(true).start()
            sfIn = BufferedWriter(OutputStreamWriter(sfProcess!!.outputStream))
            sfOut = BufferedReader(InputStreamReader(sfProcess!!.inputStream))
            send("uci")
            send("setoption name MultiPV value 3")
            send("isready")
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun send(cmd: String) {
        sfIn?.apply {
            write(cmd)
            newLine()
            flush()
        }
    }

    suspend fun analyze(fen: String, config: EngineConfig, whiteAtBottom: Boolean): AnalysisResult =
        withContext(Dispatchers.IO) {
            if (sfProcess != null) {
                return@withContext analyzeLocalUci(fen, config, whiteAtBottom)
            }
            if (!config.useApiFallback) {
                return@withContext AnalysisResult(errorMsg = "Chưa có Stockfish & API đang tắt")
            }

            // 1. Try Lichess Cloud Eval first (super fast + MultiPV)
            val lichess = analyzeViaLichess(fen, config, whiteAtBottom)
            if (lichess.bestMoveUci.isNotBlank()) return@withContext lichess

            // 2. Fallback to Chess-API.com
            val chessApi = analyzeViaChessApi(fen, config, whiteAtBottom)
            if (chessApi.bestMoveUci.isNotBlank()) return@withContext chessApi

            AnalysisResult(
                errorMsg = "Lỗi API: Lichess(${lichess.errorMsg}) | ChessAPI(${chessApi.errorMsg})"
            )
        }

    private fun analyzeLocalUci(fen: String, config: EngineConfig, whiteAtBottom: Boolean): AnalysisResult {
        send("setoption name Skill Level value ${config.strengthLevel.coerceIn(0, 20)}")
        send("position fen $fen")
        send("go movetime ${config.maxThinkMs.coerceIn(100, 15000)}")

        val multiPvMoves = mutableMapOf<Int, Pair<Int, List<String>>>()
        var bestMove = ""
        var mateIn: Int? = null

        val rxPv = Regex("""multipv (\d+)""")
        val rxCp = Regex("""score cp (-?\d+)""")
        val rxMate = Regex("""score mate (-?\d+)""")

        while (true) {
            val line = sfOut?.readLine() ?: break
            if (line.startsWith("info ") && line.contains(" pv ")) {
                val pvIdx = rxPv.find(line)?.groupValues?.get(1)?.toIntOrNull() ?: 1
                val cp = rxCp.find(line)?.groupValues?.get(1)?.toIntOrNull()
                val mate = rxMate.find(line)?.groupValues?.get(1)?.toIntOrNull()
                val pvStr = line.substringAfter(" pv ").trim().split(" ")
                if (pvIdx == 1 && mate != null) mateIn = mate
                multiPvMoves[pvIdx] = (cp ?: (mate?.let { if (it > 0) 9999 else -9999 } ?: 0)) to pvStr
            } else if (line.startsWith("bestmove ")) {
                bestMove = line.split(" ").getOrNull(1) ?: ""
                break
            }
        }

        val pv1 = multiPvMoves[1]
        val pv2 = multiPvMoves[2]
        val evalCp = pv1?.first ?: 0
        val pvGap = if (pv2 != null) evalCp - pv2.first else 999
        val threatMove = pv1?.second?.getOrNull(1) ?: ""
        val psychMove = if (config.humanPsychMode && pv2 != null && pvGap <= 35) {
            pv2.second.firstOrNull() ?: ""
        } else ""

        return buildResult(bestMove, threatMove, psychMove, evalCp, mateIn, pvGap, whiteAtBottom, "Stockfish")
    }

    private fun analyzeViaLichess(fen: String, config: EngineConfig, whiteAtBottom: Boolean): AnalysisResult {
        return try {
            val enc = URLEncoder.encode(fen, "UTF-8")
            val url = "https://lichess.org/api/cloud-eval?fen=$enc&multiPv=3"
            val req = Request.Builder()
                .url(url)
                .header("Accept", "application/json")
                .header("User-Agent", "ChessLensOverlay/1.0")
                .get()
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return AnalysisResult(errorMsg = "HTTP ${resp.code}")
                }
                val json = JSONObject(resp.body?.string().orEmpty())
                val pvs = json.optJSONArray("pvs") ?: return AnalysisResult(errorMsg = "No PV")
                if (pvs.length() == 0) return AnalysisResult(errorMsg = "Empty PV")

                val pv0 = pvs.getJSONObject(0)
                val moves0 = pv0.optString("moves", "").trim().split(" ").filter { it.isNotBlank() }
                val best = moves0.getOrNull(0) ?: return AnalysisResult(errorMsg = "No move")
                val threat = moves0.getOrNull(1) ?: ""
                val mate = if (pv0.has("mate") && !pv0.isNull("mate")) pv0.optInt("mate") else null
                val evalCp = if (mate != null) {
                    if (mate > 0) 9999 else -9999
                } else {
                    pv0.optInt("cp", 0)
                }

                var psych = ""
                var pvGap = 999
                if (pvs.length() > 1) {
                    val pv1 = pvs.getJSONObject(1)
                    val eval1 = pv1.optInt("cp", evalCp)
                    pvGap = evalCp - eval1
                    val moves1 = pv1.optString("moves", "").trim().split(" ")
                    if (config.humanPsychMode && pvGap <= 35) {
                        psych = moves1.getOrNull(0) ?: ""
                    }
                }

                buildResult(best, threat, psych, evalCp, mate, pvGap, whiteAtBottom, "Lichess")
            }
        } catch (e: Exception) {
            AnalysisResult(errorMsg = e.javaClass.simpleName)
        }
    }

    private fun analyzeViaChessApi(fen: String, config: EngineConfig, whiteAtBottom: Boolean): AnalysisResult {
        return try {
            val payload = JSONObject().apply {
                put("fen", fen)
                put("depth", 12)
                put("maxThinkingTime", (config.maxThinkMs / 1000.0).coerceIn(0.2, 5.0))
            }
            val req = Request.Builder()
                .url("https://chess-api.com/v1")
                .header("Accept", "application/json")
                .header("User-Agent", "ChessLensOverlay/1.0")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return AnalysisResult(errorMsg = "HTTP ${resp.code}")
                }
                val raw = resp.body?.string().orEmpty()
                val json = JSONObject(raw)
                val type = json.optString("type", "")
                if (type == "error") {
                    return AnalysisResult(errorMsg = json.optString("text", "API err"))
                }

                val fromSq = json.optString("from", "")
                val toSq = json.optString("to", "")
                val best = when {
                    json.optString("lan", "").length >= 4 -> json.optString("lan")
                    fromSq.length == 2 && toSq.length == 2 -> fromSq + toSq
                    json.optString("move", "").length >= 4 -> json.optString("move")
                    else -> ""
                }
                if (best.isBlank()) return AnalysisResult(errorMsg = "No move in JSON")

                val mate = if (json.has("mate") && !json.isNull("mate")) json.optInt("mate") else null
                val evalCp = if (mate != null) {
                    if (mate > 0) 9999 else -9999
                } else {
                    (json.optDouble("eval", 0.0) * 100).toInt()
                }
                val cont = json.optJSONArray("continuationArr")
                val threat = if (cont != null && cont.length() > 1) cont.optString(1, "") else ""

                buildResult(best, threat, "", evalCp, mate, 100, whiteAtBottom, "ChessAPI")
            }
        } catch (e: Exception) {
            AnalysisResult(errorMsg = e.javaClass.simpleName)
        }
    }

    private fun buildResult(
        bestMove: String,
        threatMove: String,
        psychMove: String,
        evalCp: Int,
        mateIn: Int?,
        pvGap: Int,
        whiteAtBottom: Boolean,
        source: String
    ): AnalysisResult {
        val prev = lastEvalCp
        val delta = if (prev != null) evalCp - prev else 0
        lastEvalCp = evalCp
        val quality = classifyMove(delta, pvGap, psychMove.isNotBlank(), prev == null)

        val bestArrow = parseUci(bestMove, ArrowKind.BEST_MOVE, whiteAtBottom)
        val threatArrow = parseUci(threatMove, ArrowKind.THREAT, whiteAtBottom)
        val psychArrow = if (psychMove.isNotBlank() && psychMove != bestMove) {
            parseUci(psychMove, ArrowKind.PSYCH_TRAP, whiteAtBottom)
        } else null

        return AnalysisResult(
            bestMoveUci = bestMove,
            threatUci = threatMove,
            psychMoveUci = psychMove,
            evalCp = evalCp,
            prevEvalCp = prev,
            deltaCp = delta,
            mateIn = mateIn,
            quality = quality,
            bestArrow = bestArrow,
            threatArrow = threatArrow,
            psychArrow = psychArrow,
            badgeSquare = bestArrow?.let { it.toFile to it.toRank },
            source = source
        )
    }

    private fun classifyMove(
        deltaCp: Int,
        pvGap: Int,
        isPsychCandidate: Boolean,
        isFirstRead: Boolean
    ): MoveQuality {
        if (isFirstRead) return MoveQuality.BEST
        return when {
            deltaCp >= 250 && pvGap >= 150 -> MoveQuality.BRILLIANT
            deltaCp >= 120 && pvGap >= 100 -> MoveQuality.GREAT
            deltaCp >= -15 -> MoveQuality.BEST
            deltaCp >= -45 -> MoveQuality.GOOD
            isPsychCandidate && deltaCp >= -80 -> MoveQuality.INTERESTING
            deltaCp >= -100 -> MoveQuality.INACCURACY
            deltaCp >= -200 -> MoveQuality.MISTAKE
            deltaCp >= -320 -> MoveQuality.MISS
            else -> MoveQuality.BLUNDER
        }
    }

    private fun parseUci(uci: String, kind: ArrowKind, whiteAtBottom: Boolean): MoveArrow? {
        if (uci.length < 4) return null
        val ff = uci[0] - 'a'
        val fr = uci[1] - '1'
        val tf = uci[2] - 'a'
        val tr = uci[3] - '1'
        if (ff !in 0..7 || fr !in 0..7 || tf !in 0..7 || tr !in 0..7) return null
        return if (whiteAtBottom) {
            MoveArrow(ff, 7 - fr, tf, 7 - tr, kind)
        } else {
            MoveArrow(7 - ff, fr, 7 - tf, tr, kind)
        }
    }

    fun resetEvalHistory() {
        lastEvalCp = null
    }

    fun release() {
        try { send("quit") } catch (_: Exception) {}
        sfProcess?.destroy()
        sfProcess = null
    }
}
