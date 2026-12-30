package com.chesslens.overlay.engine

import android.content.Context
import com.chesslens.overlay.model.AnalysisResult
import com.chesslens.overlay.model.ArrowKind
import com.chesslens.overlay.model.MoveArrow
import com.chesslens.overlay.model.MoveQuality
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import kotlin.concurrent.thread

data class EngineConfig(
    val strengthLevel: Int = 20,       // 0..20 Stockfish Skill Level
    val maxThinkMs: Int = 800,
    val humanPsychMode: Boolean = true
)

/**
 * Local native Stockfish ARM64 engine (from jniLibs/arm64-v8a/libstockfish.so)
 * running MultiPV=3 for best move, threat, human-psychology trap, and MoveQuality scoring.
 */
class StockfishEngine(
    context: Context,
    private val onResult: (AnalysisResult) -> Unit
) {
    private val process: Process
    private val writer: BufferedWriter
    private val reader: BufferedReader

    private val lock = Any()
    private var pendingFen: String? = null
    private var pendingConfig: EngineConfig = EngineConfig()
    private var pendingFlipped: Boolean = false
    private var activeSearch = false
    private var activeConfig: EngineConfig = EngineConfig()
    private var activeFlipped: Boolean = false
    private var lastEvalCp: Int? = null
    private val pvMap = mutableMapOf<Int, Pair<Int, List<String>>>()
    private var activeMate: Int? = null

    private val rxPv = Regex("""\bmultipv (\d+)""")
    private val rxCp = Regex("""\bscore cp (-?\d+)""")
    private val rxMate = Regex("""\bscore mate (-?\d+)""")

    init {
        val bin = File(context.applicationInfo.nativeLibraryDir, "libstockfish.so")
        process = ProcessBuilder(bin.absolutePath).redirectErrorStream(true).start()
        writer = BufferedWriter(OutputStreamWriter(process.outputStream))
        reader = BufferedReader(InputStreamReader(process.inputStream))

        thread(isDaemon = true) {
            runCatching {
                reader.forEachLine { line ->
                    if (line == "readyok") {
                        val fenToRun: String?
                        val cfg: EngineConfig
                        val flp: Boolean
                        synchronized(lock) {
                            fenToRun = pendingFen
                            cfg = pendingConfig
                            flp = pendingFlipped
                            pendingFen = null
                            activeSearch = (fenToRun != null)
                            activeConfig = cfg
                            activeFlipped = flp
                            pvMap.clear()
                            activeMate = null
                        }
                        if (fenToRun != null) {
                            send("setoption name Skill Level value ${cfg.strengthLevel.coerceIn(0, 20)}")
                            send("position fen $fenToRun")
                            send("go movetime ${cfg.maxThinkMs.coerceIn(100, 10000)}")
                        }
                    } else if (line.startsWith("info ") && line.contains(" pv ")) {
                        synchronized(lock) {
                            if (activeSearch) {
                                val pvIdx = rxPv.find(line)?.groupValues?.get(1)?.toIntOrNull() ?: 1
                                val mate = rxMate.find(line)?.groupValues?.get(1)?.toIntOrNull()
                                val cp = rxCp.find(line)?.groupValues?.get(1)?.toIntOrNull()
                                val moves = line.substringAfter(" pv ").trim().split(" ")
                                if (pvIdx == 1 && mate != null) activeMate = mate
                                val score = cp ?: (mate?.let { if (it > 0) 9999 else -9999 } ?: 0)
                                pvMap[pvIdx] = score to moves
                            }
                        }
                    } else if (line.startsWith("bestmove ")) {
                        val res: AnalysisResult? = synchronized(lock) {
                            if (!activeSearch) return@synchronized null
                            activeSearch = false
                            val best = line.split(" ").getOrNull(1) ?: ""
                            if (best.length < 4 || best == "(none)") return@synchronized null

                            val pv1 = pvMap[1]
                            val pv2 = pvMap[2]
                            val evalCp = pv1?.first ?: 0
                            val pvGap = if (pv2 != null) evalCp - pv2.first else 999
                            val threat = pv1?.second?.getOrNull(1) ?: ""
                            val psych = if (activeConfig.humanPsychMode && pv2 != null && pvGap <= 35) {
                                pv2.second.firstOrNull() ?: ""
                            } else ""

                            val prev = lastEvalCp
                            val delta = if (prev != null) evalCp - prev else 0
                            lastEvalCp = evalCp
                            val quality = classifyMove(delta, pvGap, psych.isNotBlank(), prev == null)

                            val bestArrow = parseUci(best, ArrowKind.BEST_MOVE, activeFlipped)
                            val threatArrow = parseUci(threat, ArrowKind.THREAT, activeFlipped)
                            val psychArrow = if (psych.isNotBlank() && psych != best) {
                                parseUci(psych, ArrowKind.PSYCH_TRAP, activeFlipped)
                            } else null

                            AnalysisResult(
                                bestMoveUci = best,
                                threatUci = threat,
                                psychMoveUci = psych,
                                evalCp = evalCp,
                                prevEvalCp = prev,
                                deltaCp = delta,
                                mateIn = activeMate,
                                quality = quality,
                                bestArrow = bestArrow,
                                threatArrow = threatArrow,
                                psychArrow = psychArrow,
                                badgeSquare = bestArrow?.let { it.toFile to it.toRank }
                            )
                        }
                        if (res != null) onResult(res)
                    }
                }
            }
        }
        send("uci")
        send("setoption name Threads value 4")
        send("setoption name Hash value 64")
        send("setoption name MultiPV value 3")
        send("isready")
    }

    @Synchronized
    fun send(cmd: String) {
        runCatching {
            writer.write(cmd)
            writer.newLine()
            writer.flush()
        }
    }

    fun analyze(fen: String, config: EngineConfig, flipped: Boolean) {
        synchronized(lock) {
            pendingFen = fen
            pendingConfig = config
            pendingFlipped = flipped
            activeSearch = false
        }
        send("stop")
        send("isready")
    }

    fun resetEvalHistory() {
        synchronized(lock) {
            lastEvalCp = null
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

    private fun parseUci(uci: String, kind: ArrowKind, flipped: Boolean): MoveArrow? {
        if (uci.length < 4) return null
        val ff = uci[0] - 'a'
        val fr = uci[1] - '1'
        val tf = uci[2] - 'a'
        val tr = uci[3] - '1'
        if (ff !in 0..7 || fr !in 0..7 || tf !in 0..7 || tr !in 0..7) return null
        return if (!flipped) {
            MoveArrow(ff, 7 - fr, tf, 7 - tr, kind)
        } else {
            MoveArrow(7 - ff, fr, 7 - tf, tr, kind)
        }
    }

    fun close() {
        send("quit")
        runCatching { process.destroy() }
    }
}
