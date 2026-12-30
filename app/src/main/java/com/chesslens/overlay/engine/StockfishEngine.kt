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
    val maxThinkMs: Int = 1500,        // Stronger default think time
    val humanPsychMode: Boolean = true
)

/**
 * Local native Stockfish ARM64 engine (latest official release via GitHub Actions).
 * Uses auto-detected CPU threads (4..8), Hash 128MB, MultiPV=3.
 *
 * Move quality is computed from REAL centipawn loss (prevWhiteEval vs newWhiteEval
 * from the mover's perspective), preventing the BRILLIANT spam bug.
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
    private var pendingMovedWasWhite: Boolean? = null
    private var activeSearch = false
    private var activeConfig: EngineConfig = EngineConfig()
    private var activeFlipped: Boolean = false
    private var activeTurnIsWhite: Boolean = true
    private var activeMovedWasWhite: Boolean? = null

    // Always normalized to WHITE's perspective (+ = White better, - = Black better)
    private var lastWhiteEvalCp: Int? = null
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
                        val movedW: Boolean?
                        synchronized(lock) {
                            fenToRun = pendingFen
                            cfg = pendingConfig
                            flp = pendingFlipped
                            movedW = pendingMovedWasWhite
                            pendingFen = null
                            activeSearch = (fenToRun != null)
                            activeConfig = cfg
                            activeFlipped = flp
                            activeMovedWasWhite = movedW
                            activeTurnIsWhite = fenToRun?.split(" ")?.getOrNull(1) != "b"
                            pvMap.clear()
                            activeMate = null
                        }
                        if (fenToRun != null) {
                            send("setoption name Skill Level value ${cfg.strengthLevel.coerceIn(0, 20)}")
                            send("position fen $fenToRun")
                            send("go movetime ${cfg.maxThinkMs.coerceIn(200, 10000)}")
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
                            val rawEvalCp = pv1?.first ?: 0
                            val pvGap = if (pv2 != null) rawEvalCp - pv2.first else 0
                            val threat = pv1?.second?.getOrNull(1) ?: ""
                            val psych = if (activeConfig.humanPsychMode && pv2 != null && pvGap <= 35) {
                                pv2.second.firstOrNull() ?: ""
                            } else ""

                            // Convert to White's perspective to prevent sign-flip errors
                            val currWhiteCp = if (activeTurnIsWhite) rawEvalCp else -rawEvalCp
                            val prevWhiteCp = lastWhiteEvalCp
                            lastWhiteEvalCp = currWhiteCp

                            // Compute real centipawn loss for the side that JUST moved
                            val movedW = activeMovedWasWhite
                            val deltaCpForMover = if (prevWhiteCp != null && movedW != null) {
                                if (movedW) currWhiteCp - prevWhiteCp else prevWhiteCp - currWhiteCp
                            } else 0
                            val cpLoss = (-deltaCpForMover).coerceAtLeast(0)
                            val moverEval = if (movedW == null || movedW == activeTurnIsWhite) rawEvalCp else -rawEvalCp

                            val quality = classifyMove(
                                cpLoss = cpLoss,
                                pvGap = pvGap,
                                moverEval = moverEval,
                                hasMove = (prevWhiteCp != null && movedW != null)
                            )

                            val bestArrow = parseUci(best, ArrowKind.BEST_MOVE, activeFlipped)
                            val threatArrow = parseUci(threat, ArrowKind.THREAT, activeFlipped)
                            val psychArrow = if (psych.isNotBlank() && psych != best) {
                                parseUci(psych, ArrowKind.PSYCH_TRAP, activeFlipped)
                            } else null

                            AnalysisResult(
                                bestMoveUci = best,
                                threatUci = threat,
                                psychMoveUci = psych,
                                evalCp = rawEvalCp,
                                prevEvalCp = prevWhiteCp,
                                deltaCp = deltaCpForMover,
                                mateIn = activeMate,
                                quality = quality,
                                bestArrow = bestArrow,
                                threatArrow = threatArrow,
                                psychArrow = psychArrow,
                                badgeSquare = null
                            )
                        }
                        if (res != null) onResult(res)
                    }
                }
            }
        }
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(4, 8)
        send("uci")
        send("setoption name Threads value $threads")
        send("setoption name Hash value 128")
        send("setoption name Move Overhead value 30")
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

    fun analyze(fen: String, config: EngineConfig, flipped: Boolean, movedWasWhite: Boolean? = null) {
        synchronized(lock) {
            pendingFen = fen
            pendingConfig = config
            pendingFlipped = flipped
            pendingMovedWasWhite = movedWasWhite
            activeSearch = false
        }
        send("stop")
        send("isready")
    }

    fun resetEvalHistory() {
        synchronized(lock) {
            lastWhiteEvalCp = null
        }
    }

    /**
     * Chess.com-style centipawn-loss classification:
     * - BRILLIANT (!!) is genuinely rare: near-zero loss, huge gap over 2nd best, and strong winning position.
     * - GREAT (!): near-zero loss and only good move in a sharp spot.
     * - Never awards BRILLIANT just because the opponent blundered!
     */
    private fun classifyMove(
        cpLoss: Int,
        pvGap: Int,
        moverEval: Int,
        hasMove: Boolean
    ): MoveQuality {
        if (!hasMove) return MoveQuality.BEST
        return when {
            cpLoss <= 5 && pvGap >= 260 && moverEval in 180..1200 -> MoveQuality.BRILLIANT
            cpLoss <= 12 && pvGap >= 160 -> MoveQuality.GREAT
            cpLoss <= 18 -> MoveQuality.BEST
            cpLoss <= 50 -> MoveQuality.GOOD
            cpLoss <= 105 -> MoveQuality.INACCURACY
            cpLoss <= 210 -> MoveQuality.MISTAKE
            cpLoss <= 340 -> MoveQuality.MISS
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
