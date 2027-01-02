package com.chesshint

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/** stockfish.online API v2. */
object RemoteApi {
    fun fetch(fen: String, depth: Int): Hint? = runCatching {
        val url = "https://stockfish.online/api/s/v2.php?depth=${depth.coerceIn(1, 15)}&fen=" + URLEncoder.encode(fen, "UTF-8")
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 2000
        c.readTimeout = 3000
        try {
            if (c.responseCode != 200) null else parse(c.inputStream.bufferedReader().readText())
        } finally { c.disconnect() }
    }.getOrNull()

    fun parse(json: String): Hint? {
        fun raw(k: String) = Regex("\"$k\"\\s*:\\s*(\"([^\"]*)\"|[^,}]+)").find(json)
            ?.let { it.groups[2]?.value ?: it.groupValues[1].trim() }
        if (raw("success") != "true") return null
        val move = raw("bestmove")?.split(" ")?.getOrNull(1) ?: return null
        if (move.length < 4 || move == "(none)") return null
        val mate = raw("mate")?.toIntOrNull()
        val cp = raw("evaluation")?.toDoubleOrNull()
        val eval = if (mate != null) "#$mate" else cp?.let { String.format(Locale.US, "%+.1f", it) } ?: ""
        val line = raw("continuation")?.split(" ")?.filter { it.length >= 4 }?.take(5).orEmpty()
        return Hint("API", move, eval, line)
    }
}
