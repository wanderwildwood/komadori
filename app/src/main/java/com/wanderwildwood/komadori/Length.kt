package com.wanderwildwood.komadori

import java.util.Locale

/**
 * How long something runs, written one way everywhere: seconds to one place, then "s",
 * "4.2s". Review said "0.2s" while Export said "0.17s" for the same film; a length the
 * app writes in two ways reads as two lengths.
 *
 * Locale.US, as everything this app writes about timing is: a comma would turn "4,2s"
 * into something else in a sentence that already uses commas.
 */
object Length {

    /** "4.2s" */
    fun text(seconds: Double): String =
        String.format(Locale.US, "%.1fs", if (seconds.isFinite() && seconds > 0.0) seconds else 0.0)

    /** The running time of [beats] frames shown at [fps]; zero when there is no rate. */
    fun of(beats: Int, fps: Int): String = of(beats.toLong(), fps)

    fun of(beats: Long, fps: Int): String = text(if (fps > 0) beats.toDouble() / fps else 0.0)

    /** From microseconds, as the sound and the encoder count. */
    fun ofMicros(us: Long): String = text(us / 1e6)
}
