package com.wanderwildwood.komadori

import java.util.Locale

/**
 * The ffmpeg concat list for a sequence.
 *
 * Pulled out as a pure function because the timing is the part that has to be exactly
 * right and is impossible to eyeball. Two things here were learned by rendering rather
 * than by reading:
 *
 * A held frame is emitted as repeated *lines* at the base duration, not as one line
 * with a long duration. A long duration survives variable frame rate and collapses
 * under the constant rate an editor wants, so a 4x hold silently became a 1x hold in
 * the delivered film.
 *
 * And concat ignores the final entry's duration, so the last file is written once more
 * to make it count -- with the entry before it dropped, or the film runs one frame long.
 */
object Export {

    /**
     * @param names frame filenames in order
     * @param holds how many frames each is held for, parallel to [names]
     * @param fps the project rate
     */
    fun concatLines(names: List<String>, holds: List<Int>, fps: Int): List<String> {
        if (names.isEmpty() || fps <= 0) return emptyList()
        // Formatted in Locale.US deliberately: "%.6f".format() follows the device
        // locale, and a comma-decimal locale writes a duration ffmpeg reads as two
        // arguments.
        val per = String.format(Locale.US, "%.6f", 1.0 / fps)
        val lines = mutableListOf<String>()
        for ((i, n) in names.withIndex()) {
            repeat(holds.getOrElse(i) { 1 }.coerceAtLeast(1)) {
                lines.add("file '$n'")
                lines.add("duration $per")
            }
        }
        if (lines.size >= 2) { lines.removeAt(lines.lastIndex); lines.removeAt(lines.lastIndex) }
        lines.add("file '${names.last()}'")
        return lines
    }

    /** A frame's pixel size, read from its header. */
    data class Size(val w: Int, val h: Int) {
        override fun toString() = "${w}x$h"
    }

    /**
     * Whether the sequence mixes frame sizes -- which happens the moment two lenses
     * are used in one shoot, because the tele sensor on this phone is sixteen pixels
     * narrower than the other two.
     *
     * This matters more than the sixteen pixels suggest. ffmpeg's concat demuxer takes
     * its geometry from the FIRST entry and rescales everything after it **without
     * saying so**: a sequence whose first frame is the tele one renders every other
     * frame squashed horizontally. Measured on a real 104-frame sequence -- six tele
     * frames at the head made the film 4080 wide and silently stretched the other 98.
     * For an app whose warnings fire at three pixels of frame-to-frame movement, a
     * silent sixteen-pixel rescale is not a rounding error.
     */
    fun mixedSizes(sizes: List<Size>): Boolean = sizes.distinct().size > 1

    /**
     * The largest geometry every frame can supply without being stretched: the
     * smallest width and the smallest height present. Cropping to it is exact -- it
     * only ever discards pixels -- where rescaling invents them.
     */
    fun commonSize(sizes: List<Size>): Size? {
        if (sizes.isEmpty()) return null
        return Size(sizes.minOf { it.w }, sizes.minOf { it.h })
    }

    /** "98 x 4096x3072, 6 x 4080x3072" -- commonest first, for saying what is mixed. */
    fun sizeSummary(sizes: List<Size>): String =
        sizes.groupingBy { it }.eachCount().entries
            .sortedWith(compareByDescending<Map.Entry<Size, Int>> { it.value }
                .thenByDescending { it.key.w }.thenByDescending { it.key.h })
            .joinToString(", ") { "${it.value} x ${it.key}" }

    /**
     * What to say at the rig when a frame arrives at a different size from the one
     * before it, or null when there is nothing to say.
     *
     * A transition, not a census. Warning on every frame that differs from the
     * sequence's first would nag through fifty deliberate tele frames; this fires on
     * the way in and on the way out, which is what tells the animator a boundary
     * exists while there is still a rig set up to do something about it.
     *
     * Null on the first frame of a sequence by design: with nothing before it there is
     * no change, and a warning there would fire on every new film.
     */
    fun sizeChangeNote(prev: Size?, now: Size?): String? {
        if (prev == null || now == null || prev == now) return null
        return "⚠ frame size changed $prev → $now (a different lens) — " +
            "run the crop the export writes, or the film comes out squashed"
    }

    /** Total frames the film runs for, which is the sum of the holds. */
    fun totalFrames(names: List<String>, holds: List<Int>): Int =
        names.indices.sumOf { holds.getOrElse(it) { 1 }.coerceAtLeast(1) }
}
