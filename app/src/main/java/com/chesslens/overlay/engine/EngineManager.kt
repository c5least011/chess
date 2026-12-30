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
import java.util.concurrent.TimeUnit

data class EngineConfig(
    val strengthLevel: Int = 20,       // 0..20 Stockfish Skill Level
    val maxThinkMs: Long = 1000L,      // Max think time in ms
    val useApiFallback: Boolean = true,
    val humanPsychMode: Boolean = true
)

class EngineManager(private val context: Context) {

    private var sfProcess: Process? = null
    private var sfIn: BufferedWriter? = null
    private var sfOut: BufferedReader? = null
    private var lastEvalCp: Int? = null

    private val http = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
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
                analyzeLocalUci(fen, config, whiteAtBottom)
            } else if (config.useApiFallback) {
                analyzeViaApi(fen, config, whiteAtBottom)
            } else {
                AnalysisResult(quality = MoveQuality.GOOD)
            }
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
        // Threat is strictly derived from the opponent's best reply after the suggested move
        val threatMove = pv1?.second?.getOrNull(1) ?: ""
        val psychMove = if (config.humanPsychMode && pv2 != null && pvGap <= 35) {
            pv2.second.firstOrNull() ?: ""
        } else {
            ""
        }

        val prev = lastEvalCp
        val delta = if (prev != null) evalCp - prev else 0
        lastEvalCp = evalCp
        val quality = classifyMove(delta, pvGap, config.humanPsychMode && psychMove.isNotBlank(), prev == null)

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
            pvLines = multiPvMoves.values.map { it.second.take(4).joinToString(" ") },
            bestArrow = bestArrow,
            threatArrow = threatArrow,
            psychArrow = psychArrow,
            badgeSquare = bestArrow?.let { it.toFile to it.toRank }
        )
    }

    private fun analyzeViaApi(fen: String, config: EngineConfig, whiteAtBottom: Boolean): AnalysisResult {
        return try {
            val payload = JSONObject().apply {
                put("fen", fen)
                put("depth", 12)
            }
            val req = Request.Builder()
                .url("https://chess-api.com/v1")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return AnalysisResult(quality = MoveQuality.GOOD)
                }
                val json = JSONObject(resp.body?.string().orEmpty())
                val best = json.optString("move", "")
                val evalDouble = json.optDouble("eval", 0.0)
                val evalCp = (evalDouble * 100).toInt()
                val mate = if (json.has("mate") && !json.isNull("mate")) json.optInt("mate") else null
                val cont = json.optJSONArray("continuationArr")
                // Threat derived from suggestion continuation
                val threat = if (cont != null && cont.length() > 1) cont.optString(1, "") else ""

                val prev = lastEvalCp
                val delta = if (prev != null) evalCp - prev else 0
                lastEvalCp = evalCp
                val quality = classifyMove(delta, 100, false, prev == null)

                val bestArrow = parseUci(best, ArrowKind.BEST_MOVE, whiteAtBottom)
                val threatArrow = parseUci(threat, ArrowKind.THREAT, whiteAtBottom)

                AnalysisResult(
                    bestMoveUci = best,
                    threatUci = threat,
                    evalCp = evalCp,
                    prevEvalCp = prev,
                    deltaCp = delta,
                    mateIn = mate,
                    quality = quality,
                    bestArrow = bestArrow,
                    threatArrow = threatArrow,
                    badgeSquare = bestArrow?.let { it.toFile to it.toRank }
                )
            }
        } catch (_: Exception) {
            AnalysisResult(quality = MoveQuality.GOOD)
        }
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
