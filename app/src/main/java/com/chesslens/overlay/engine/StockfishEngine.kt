package com.chesslens.overlay.engine

import android.content.Context
import com.chesslens.overlay.chess.ThreatFinder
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
import kotlin.math.exp

data class EngineConfig(
    val strengthLevel: Int = 20,
    val maxThinkMs: Int = 1500,
    val humanPsychMode: Boolean = true
)

class StockfishEngine(
    private val context: Context,
    private val onResult: (AnalysisResult) -> Unit
) {
    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private var reader: BufferedReader? = null

    private val lock = Any()
    private var pendingFen: String? = null
    private var pendingRequestId: Long = 0L
    private var pendingConfig: EngineConfig = EngineConfig()
    private var pendingFlipped: Boolean = false
    private var pendingMovedWasWhite: Boolean? = null
    private var pendingMovedPiece: Char = '.'
    private var pendingCapturedPiece: Char = '.'
    private var pendingIsSacrifice: Boolean = false
    private var pendingIsCleanMove: Boolean = false

    private var activeSearch = false
    private var activeFen: String = ""
    private var activeRequestId: Long = 0L
    private var activeConfig: EngineConfig = EngineConfig()
    private var activeFlipped: Boolean = false
    private var activeTurnIsWhite: Boolean = true
    private var activeMovedWasWhite: Boolean? = null
    private var activeMovedPiece: Char = '.'
    private var activeCapturedPiece: Char = '.'
    private var activeIsSacrifice: Boolean = false
    private var activeIsCleanMove: Boolean = false

    private var searchStartMs: Long = 0L
    private var lastWhiteEvalCp: Int? = null
    private var lastBestGapCp: Int = 0
    private val pvMap = mutableMapOf<Int, Pair<Int, List<String>>>()
    private var activeMate: Int? = null
    @Volatile private var closed = false

    private val rxPv = Regex("""\bmultipv (\d+)""")
    private val rxCp = Regex("""\bscore cp (-?\d+)""")
    private val rxMate = Regex("""\bscore mate (-?\d+)""")

    init {
        spawnProcess()
    }

    @Synchronized
    private fun spawnProcess() {
        if (closed) return
        runCatching { process?.destroyForcibly() }
        val bin = File(context.applicationInfo.nativeLibraryDir, "libstockfish.so")
        val proc = ProcessBuilder(bin.absolutePath).redirectErrorStream(true).start()
        process = proc
        writer = BufferedWriter(OutputStreamWriter(proc.outputStream))
        reader = BufferedReader(InputStreamReader(proc.inputStream))

        thread(isDaemon = true) {
            runCatching {
                reader?.forEachLine { line ->
                    if (closed) return@forEachLine
                    if (line == "readyok") {
                        val fenToRun: String?
                        val cfg: EngineConfig
                        synchronized(lock) {
                            // readyok thua: k duoc dap len search dang chay
                            if (activeSearch || pendingFen == null) return@forEachLine
                            fenToRun = pendingFen
                            cfg = pendingConfig
                            pendingFen = null
                            activeSearch = (fenToRun != null)
                            activeFen = fenToRun ?: ""
                            activeRequestId = pendingRequestId
                            searchStartMs = if (fenToRun != null) System.currentTimeMillis() else 0L
                            activeConfig = cfg
                            activeFlipped = pendingFlipped
                            activeMovedWasWhite = pendingMovedWasWhite
                            activeMovedPiece = pendingMovedPiece
                            activeCapturedPiece = pendingCapturedPiece
                            activeIsSacrifice = pendingIsSacrifice
                            activeIsCleanMove = pendingIsCleanMove
                            activeTurnIsWhite = fenToRun?.split(" ")?.getOrNull(1) != "b"
                            pvMap.clear()
                            activeMate = null
                        if (fenToRun != null) {
                            send("setoption name Skill Level value ${cfg.strengthLevel.coerceIn(0, 20)}")
                            send("position fen $fenToRun")
                            send("go movetime ${cfg.maxThinkMs.coerceIn(200, 10000)}")
                        }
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
                            searchStartMs = 0L
                            val best = line.split(" ").getOrNull(1) ?: ""
                            if (best.length < 4 || best == "(none)") return@synchronized null

                            val pv1 = pvMap[1]
                            val pv2 = pvMap[2]
                            val pv3 = pvMap[3]
                            val rawEvalCp = pv1?.first ?: 0
                            val curGapCp = if (pv2 != null) (rawEvalCp - pv2.first).coerceAtLeast(0) else 0
                            val ourTurn = activeTurnIsWhite != activeFlipped
                            val roles = arrowRoles(listOfNotNull(pv1?.second, pv2?.second, pv3?.second), best, ourTurn)
                            val mine = if (activeFlipped) 'b' else 'w'
                            val theirs = if (activeFlipped) 'w' else 'b'
                            val threats = ThreatFinder.find(activeFen, theirs)
                            val ourThreats = ThreatFinder.find(activeFen, mine)
                            val threat = threats.firstOrNull()?.uci ?: ""
                            val ourThreat = ourThreats.firstOrNull()?.uci ?: ""
                            val psychCandidates = roles.opp
                            val psych = if (activeConfig.humanPsychMode) psychCandidates.firstOrNull() ?: "" else ""

                            val currWhiteCp = if (activeTurnIsWhite) rawEvalCp else -rawEvalCp
                            val prevWhiteCp = lastWhiteEvalCp
                            val prevBestGap = lastBestGapCp
                            lastWhiteEvalCp = currWhiteCp
                            lastBestGapCp = curGapCp

                            val movedW = activeMovedWasWhite
                            val hasCleanMove = activeIsCleanMove && prevWhiteCp != null && movedW != null
                            val deltaCpForMover = if (hasCleanMove) {
                                if (movedW!!) currWhiteCp - prevWhiteCp!! else prevWhiteCp!! - currWhiteCp
                            } else 0
                            val cpLoss = (-deltaCpForMover).coerceAtLeast(0)
                            val moverEval = if (movedW == null || movedW == activeTurnIsWhite) rawEvalCp else -rawEvalCp
                            val prevMoverEval = if (hasCleanMove) {
                                if (movedW!!) prevWhiteCp!! else -prevWhiteCp!!
                            } else moverEval

                            // IMPORTANT: use prevBestGap (mover's alternatives BEFORE the move),
                            // NOT curGapCp (opponent's reply uniqueness)!
                            val quality = classifyMove(
                                cpLoss = cpLoss,
                                prevPvGap = prevBestGap,
                                prevMoverEval = prevMoverEval,
                                moverEval = moverEval,
                                isSacrifice = activeIsSacrifice,
                                hasMove = hasCleanMove
                            )

                            val bestArrow = parseUci(roles.best, ArrowKind.BEST_MOVE, activeFlipped)
                            val threatArrows = threats.mapNotNull { parseUci(it.uci, ArrowKind.THREAT, activeFlipped) }
                            val ourThreatArrows = ourThreats.mapNotNull { parseUci(it.uci, ArrowKind.OUR_THREAT, activeFlipped) }
                            val psychArrow = if (psych.isNotBlank()) {
                                parseUci(psych, ArrowKind.PSYCH_TRAP, activeFlipped)
                            } else null

                            AnalysisResult(
                                bestMoveUci = best,
                                pvLine = listOfNotNull(pv1?.second, pv2?.second, pv3?.second)
                                    .firstOrNull { it.firstOrNull() == best }?.take(3).orEmpty(),
                                threatUci = threat,
                                ourThreatUci = ourThreat,
                                psychMoveUci = psych,
                                evalCp = rawEvalCp,
                                prevEvalCp = prevWhiteCp,
                                deltaCp = deltaCpForMover,
                                mateIn = activeMate,
                                quality = quality,
                                bestArrow = bestArrow,
                                threatArrows = threatArrows,
                                ourThreatArrows = ourThreatArrows,
                                psychArrow = psychArrow,
                                badgeSquare = null,
                                requestId = activeRequestId,
                                fen = activeFen,
                                isCleanMove = hasCleanMove,
                                psychCandidates = psychCandidates.toList()
                            )
                        }
                        if (res != null) onResult(res)
                        if (synchronized(lock) { pendingFen != null }) send("isready")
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
    fun send(cmd: String): Boolean {
        return try {
            val w = writer ?: return false
            w.write(cmd)
            w.newLine()
            w.flush()
            true
        } catch (_: Exception) {
            false
        }
    }

    fun checkWatchdogAndRestartIfNeeded() {
        val stalled = synchronized(lock) {
            val procDead = process?.isAlive == false
            val timedOut = activeSearch && searchStartMs > 0L &&
                (System.currentTimeMillis() - searchStartMs) > (activeConfig.maxThinkMs + 4000L)
            procDead || timedOut
        }
        if (stalled && !closed) {
            synchronized(lock) {
                activeSearch = false
                searchStartMs = 0L
            }
            spawnProcess()
        }
    }

    fun analyze(
        requestId: Long,
        fen: String,
        config: EngineConfig,
        flipped: Boolean,
        movedWasWhite: Boolean? = null,
        movedPiece: Char = '.',
        capturedPiece: Char = '.',
        isSacrifice: Boolean = false,
        isCleanMove: Boolean = false
    ) {
        if (process?.isAlive != true) {
            spawnProcess()
        }
        synchronized(lock) {
            pendingRequestId = requestId
            pendingFen = fen
            pendingConfig = config
            pendingFlipped = flipped
            pendingMovedWasWhite = movedWasWhite
            pendingMovedPiece = movedPiece
            pendingCapturedPiece = capturedPiece
            pendingIsSacrifice = isSacrifice
            pendingIsCleanMove = isCleanMove
        }
        // dang search thi chi stop, bestmove se tu kich search ke tiep
        val busy = synchronized(lock) { activeSearch }
        if (!send(if (busy) "stop" else "isready")) {
            synchronized(lock) { activeSearch = false }
            spawnProcess()
            send("isready")
        }
    }

    fun resetEvalHistory() {
        synchronized(lock) {
            lastWhiteEvalCp = null
            lastBestGapCp = 0
        }
    }

    /**
     * Unified Win%-Loss (Expected Points) classification for ALL move qualities (Chess.com style).
     * Maps centipawns to win probability: W(cp) = 100 / (1 + exp(-0.00368208 * cp))
     */
    private fun winPercent(cp: Int): Double {
        val clamped = cp.coerceIn(-4000, 4000).toDouble()
        return 100.0 / (1.0 + exp(-0.00368208 * clamped))
    }

    private fun classifyMove(
        cpLoss: Int,
        prevPvGap: Int,
        prevMoverEval: Int,
        moverEval: Int,
        isSacrifice: Boolean,
        hasMove: Boolean
    ): MoveQuality {
        if (!hasMove) return MoveQuality.BEST

        val prevWin = winPercent(prevMoverEval)
        val currWin = winPercent(moverEval)
        val winLoss = (prevWin - currWin).coerceAtLeast(0.0)
        val secondWin = winPercent((prevMoverEval - prevPvGap).coerceAtLeast(-4000))
        val prevGapWin = (prevWin - secondWin).coerceAtLeast(0.0)

        // 1. BLUNDER: huge Win% drop (> 20%), or hanging big material into a losing spot
        val isBlunder = winLoss > 20.0 ||
            (cpLoss >= 280 && currWin < 35.0) ||
            (prevMoverEval >= -80 && moverEval <= -300)
        if (isBlunder) return MoveQuality.BLUNDER

        // 2. MISS: threw away a clearly winning position (>= 75% win) without falling completely lost
        val isMiss = prevWin >= 75.0 && winLoss >= 14.0 && currWin >= 35.0
        if (isMiss) return MoveQuality.MISS

        // 3. MISTAKE / INACCURACY / INTERESTING
        if (winLoss >= 10.0) return MoveQuality.MISTAKE
        if (winLoss >= 5.0) {
            return if (isSacrifice && currWin >= 38.0 && winLoss <= 8.5) {
                MoveQuality.INTERESTING
            } else {
                MoveQuality.INACCURACY
            }
        }

        // 4. BRILLIANT (!!): real sacrifice, sound, non-trivial position, clear edge over 2nd best
        val isBrilliant = isSacrifice &&
            winLoss <= 2.2 &&
            moverEval >= -30 &&
            prevWin < 92.0 &&
            (prevPvGap >= 120 || prevGapWin >= 6.0)
        if (isBrilliant) return MoveQuality.BRILLIANT

        // 5. GREAT (!): only good move in a sharp non-trivial position (checked against MOVER's gap)
        val isGreat = winLoss <= 2.5 &&
            prevWin < 92.0 &&
            (prevPvGap >= 160 || prevGapWin >= 10.0)
        if (isGreat) return MoveQuality.GREAT

        // 6. BEST (★) / GOOD (👍)
        return if (winLoss <= 1.5 || cpLoss <= 15) MoveQuality.BEST else MoveQuality.GOOD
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
        closed = true
        send("quit")
        runCatching { process?.destroyForcibly() }
    }
}
