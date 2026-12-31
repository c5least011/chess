package com.chesslens.overlay.engine

// gan mui ten theo phe user, k theo phe dang toi luot
data class Roles(val best: String, val threat: String, val ourThreat: String, val opp: List<String>)

fun arrowRoles(pvs: List<List<String>>, bm: String, ourTurn: Boolean): Roles {
    fun at(l: List<String>?, i: Int) = l?.getOrNull(i)?.takeIf { it.length >= 4 } ?: ""
    // skill level thap: bm co the khac pv1
    val main = pvs.firstOrNull { it.firstOrNull() == bm }
    val alt = pvs.filter { it !== main }
    return if (ourTurn) {
        val th = at(main, 1)
        Roles(bm, th, at(main, 2), alt.map { at(it, 1) }.filter { it != "" && it != th }.distinct())
    } else {
        Roles(at(main, 1), bm, at(main, 3), alt.map { at(it, 0) }.filter { it != "" && it != bm }.distinct())
    }
}
