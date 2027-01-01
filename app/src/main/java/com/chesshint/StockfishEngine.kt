package com.chesshint

import android.content.Context
import java.io.*
import java.util.Locale
import kotlin.concurrent.thread

class StockfishEngine(
    context: Context,
    private val onHint: (fen: String, hint: Hint) -> Unit
) {
    private val process: Process
    private val writer: BufferedWriter
    private val reader: BufferedReader

    private val lock = Any()
    private var pendingFen: String? = null
    private var pendingMs: Int = 650
    private var activeSearch = false
    private var lastEval = ""
    private var lastLine = emptyList<String>()
    private var runningFen = ""

    private val cpRegex = Regex("\\bscore cp (-?\\d+)")
    private val mateRegex = Regex("\\bscore mate (-?\\d+)")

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
                        val msToRun: Int
                        synchronized(lock) {
                            if (activeSearch || pendingFen == null) return@forEachLine
                            fenToRun = pendingFen
                            msToRun = pendingMs
                            pendingFen = null
                            activeSearch = (fenToRun != null)
                            lastEval = ""
                            lastLine = emptyList()
                            runningFen = fenToRun.orEmpty()
                            send("position fen $fenToRun")
                            send("go movetime $msToRun")
                        }
                    } else if (line.startsWith("info ")) {
                        if (synchronized(lock) { activeSearch }) {
                            val mate = mateRegex.find(line)?.groupValues?.get(1)?.toIntOrNull()
                            val cp = cpRegex.find(line)?.groupValues?.get(1)?.toIntOrNull()
                            if (" pv " in line) synchronized(lock) { lastLine = line.substringAfter(" pv ").split(" ").take(3) }
                            // doi ve goc nhin Trang cho giong API
                            val sign = if (runningFen.split(" ").getOrNull(1) == "b") -1 else 1
                            if (mate != null) {
                                synchronized(lock) { lastEval = "#${mate * sign}" }
                            } else if (cp != null) {
                                synchronized(lock) {
                                    lastEval = String.format(Locale.US, "%+.1f", cp * sign / 100.0)
                                }
                            }
                        }
                    } else if (line.startsWith("bestmove ")) {
                        var done: Pair<String, Hint>? = null
                        var more = false
                        synchronized(lock) {
                            val mv = line.split(" ").getOrNull(1)
                            if (activeSearch && mv != null && mv.length >= 4 && mv != "(none)") {
                                done = runningFen to Hint("Local", mv, lastEval, if (lastLine.firstOrNull() == mv) lastLine else listOf(mv))
                            }
                            activeSearch = false
                            more = pendingFen != null
                        }
                        done?.let { onHint(it.first, it.second) }
                        if (more) send("isready")
                    }
                }
            }
        }
        send("uci")
        send("setoption name Threads value 4")
        send("setoption name Hash value 64")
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

    fun analyze(fen: String, movetimeMs: Int = 650) {
        val busy = synchronized(lock) {
            pendingFen = fen
            pendingMs = movetimeMs
            activeSearch
        }
        send(if (busy) "stop" else "isready")
    }

    fun close() {
        send("quit")
        runCatching { process.destroy() }
    }
}
