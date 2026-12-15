package com.wanderwildwood.komadori

/**
 * Exposure passes (12-15): with each frame, a darker and a brighter picture of the
 * same moment, for mixing light and shadow in a compositing program later.
 *
 * Shot straight after the frame, inside the same press, at the locked exposure moved
 * [stops] either way. They live beside the frame under its own name, in [DARK] and
 * [BRIGHT], and are kept with it as its exposure backup is (Reorder's kept companions):
 * through every renumber, into a history step's park and back, into a kept cut or take.
 * The film itself is always the normal pass.
 */
object Passes {
    const val DARK = ".pass-dark"
    const val BRIGHT = ".pass-bright"
    val DIRS = listOf(DARK, BRIGHT)

    /** The setting's choices: none, or this many stops either side. */
    val CHOICES = listOf(0, 1, 2)

    /**
     * The exposure for a pass [stops] from ([ns], [iso]): the time first, as far as the
     * sensor allows, then the gain for what the time could not reach. Ranges may be
     * unknown (null); then nothing is clamped.
     */
    fun settings(ns: Long, iso: Int, stops: Int, time: LongRange?, gain: IntRange?): Pair<Long, Int> {
        val factor = Math.pow(2.0, stops.toDouble())
        val wantNs = ns * factor
        val gotNs = time?.let { wantNs.coerceIn(it.first.toDouble(), it.last.toDouble()) } ?: wantNs
        val rest = wantNs / gotNs
        val wantIso = iso * rest
        val gotIso = gain?.let { wantIso.coerceIn(it.first.toDouble(), it.last.toDouble()) } ?: wantIso
        return gotNs.toLong() to Math.round(gotIso).toInt()
    }

    /** A clipboard name that is a frame's companion (backup or pass), not a frame. */
    fun isCompanion(name: String) =
        name.endsWith(".orig.jpg") || name.endsWith(".dark.jpg") || name.endsWith(".bright.jpg")

    /** timing.txt's line for a film's passes ("passes=1"), and back. */
    const val KEY = "passes="
    fun parse(line: String): Int? = line.removePrefix(KEY).trim().toIntOrNull()?.takeIf { it in CHOICES }
}
