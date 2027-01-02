package com.chesshint

import android.content.Context
import java.io.File
import java.util.Locale
import kotlin.concurrent.thread

class StockfishEngine(
    context: Context,
    private val onMove: (move: String, evalText: String) -> Unit
) {
    private val process = ProcessBuilder(File(context.applicationInfo.nativeLibraryDir, "libstockfish.so").absolutePath)
        .redirectErrorStream(true).start()
    private val writer = process.outputStream.bufferedWriter()
    private val lines = sortedMapOf<Int, Pair<Int, List<String>>>()
    private val lock = Any()
    private var next: Pair<String, Int>? = null
    private var running: String? = null

    init {
        thread(isDaemon = true) {
            runCatching { process.inputStream.bufferedReader().forEachLine(::read) }
        }
        send("uci")
        send("setoption name Threads value ${maxOf(1, Runtime.getRuntime().availableProcessors() - 2)}")
        send("setoption name Hash value 192")
        send("setoption name MultiPV value 5")
    }

    fun send(cmd: String) {
        synchronized(writer) {
            runCatching { writer.write(cmd + "\n"); writer.flush() }
        }
    }

    fun analyze(fen: String, movetimeMs: Int = 2500) = synchronized(lock) {
        next = fen to movetimeMs
        send(if (running != null) "stop" else "isready")
    }

    private fun read(line: String) {
        if (line == "readyok") synchronized(lock) {
            val (fen, ms) = next ?: return
            if (running != null) return
            next = null
            running = fen
            lines.clear()
            send("position fen $fen")
            send("go movetime $ms")
        } else if (line.startsWith("info ") && " pv " in line && "bound" !in line) synchronized(lock) {
            if (running == null) return
            val t = line.split(" ")
            fun num(k: String) = t.indexOf(k).takeIf { it >= 0 }?.let { t.getOrNull(it + 1)?.toIntOrNull() }
            val mate = num("mate")
            val score = mate?.let { if (it > 0) 10000 - it else -10000 - it } ?: num("cp") ?: return
            lines[num("multipv") ?: 1] = score to line.substringAfter(" pv ").split(" ")
        } else if (line.startsWith("bestmove")) {
            var fen: String? = null
            var found = emptyList<Pair<Int, List<String>>>()
            var stale = false
            synchronized(lock) {
                fen = running
                found = lines.values.toList()
                stale = next != null
                running = null
                if (stale) send("isready")
            }
            // the co da doi thi bo ket qua cu
            val f = fen ?: return
            if (stale) return
            val choice = Attack.pick(f, found) ?: return
            val top = found.first().first
            val eval = if (kotlin.math.abs(top) > 9000) "mate" else String.format(Locale.US, "%+.1f", top / 100.0)
            onMove(choice.move, if (choice.notes.isEmpty()) eval else "$eval\n${choice.notes}")
        }
    }

    fun close() {
        send("quit")
        process.destroy()
    }
}
