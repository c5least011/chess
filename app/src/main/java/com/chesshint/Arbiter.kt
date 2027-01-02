package com.chesshint

data class Hint(val source: String, val move: String, val eval: String, val line: List<String>)

/** API uu tien: ve truoc la hien; chi dung local khi API hong/tat. */
class Arbiter(private val show: (String, Hint) -> Unit) {
    private var fen = ""
    private var local: Hint? = null
    private var apiDead = false
    private var shown = false

    @Synchronized fun start(f: String, useApi: Boolean) {
        fen = f; local = null; apiDead = !useApi; shown = false
    }
    @Synchronized fun api(f: String, h: Hint?) {
        if (f != fen || shown) return
        if (h != null) emit(h) else { apiDead = true; local?.let { emit(it) } }
    }
    @Synchronized fun local(f: String, h: Hint) {
        if (f != fen || shown) return
        local = h
        if (apiDead) emit(h)
    }
    private fun emit(h: Hint) { shown = true; show(fen, h) }
}
