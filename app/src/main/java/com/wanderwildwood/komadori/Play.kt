package com.wanderwildwood.komadori

/**
 * Where playback runs, and where it resumes from, as arithmetic that can be tested
 * off-device.
 *
 * Both answers were previously computed inline in three places, and the resume one
 * was wrong in a way that reads as correct: pressing Play reassigned the position to
 * the start of the film every time, so pausing to look at a frame and playing again
 * threw the animator back to the beginning. That is not a play/pause button, it is a
 * restart/stop button, and nothing in the code said so.
 */
object Play {

    /**
     * The frames playback should cover: the marked run when a run is fully marked,
     * otherwise the whole film.
     *
     * Both marks are required. With only one, a run would stretch from that mark to
     * the end of the film, which is not what has been selected -- the same rule the
     * strip's marked-run tint follows.
     */
    fun range(count: Int, markIn: Int?, markOut: Int?): IntRange {
        if (count <= 0) return IntRange.EMPTY
        val last = count - 1
        if (markIn == null || markOut == null) return 0..last
        val lo = minOf(markIn, markOut).coerceIn(0, last)
        val hi = maxOf(markIn, markOut).coerceIn(0, last)
        return lo..hi
    }

    /**
     * Where a press of Play should begin.
     *
     * Inside the range, playback carries on from where it was left -- that is what
     * makes the button an on/off rather than a restart. Outside it, there is no
     * sensible "carry on", so it starts at the top of the range: clamping to the
     * nearest end instead would start a film at its last frame merely because the
     * marks moved.
     */
    /**
     * The last [n] frames of a film: what an animator wants to see after taking one.
     *
     * The loop at a rig is shoot, judge the move, adjust, shoot again, and judging it
     * means watching the few frames around the change -- not the whole film, and not a
     * run that has to be marked out by hand every time before it can be watched.
     *
     * ⚠ Independent of the marks on purpose. Short play is for the frame just taken,
     * and a run marked out earlier for some other reason must not narrow it or move
     * it somewhere else in the film.
     */
    fun lastRun(count: Int, n: Int): IntRange {
        if (count <= 0) return IntRange.EMPTY
        val want = n.coerceAtLeast(1)
        return (count - want).coerceAtLeast(0)..(count - 1)
    }

    fun resumeFrom(current: Int, range: IntRange): Int =
        if (range.isEmpty()) 0
        else if (current in range) current
        else range.first

    /** Where playback is: the frame, and which way a back-and-forth run is going. */
    data class Cursor(val index: Int, val forward: Boolean)

    /**
     * The frame playback shows after [at] in the run [lo]..[hi]: round to [lo] again
     * with [loop], else back and forth, turning at each end without showing the end
     * frame twice. A line being recorded plays forward once, so it has no frame after
     * [hi] and this is null there.
     *
     * One rule for the clock and for the worker that decodes ahead of it: the worker
     * walks this same order, so the frame at the head of its ring is the one the
     * clock asks for next.
     */
    fun next(at: Cursor, loop: Boolean, lo: Int, hi: Int, recording: Boolean): Cursor? {
        if (lo > hi) return null
        val i = at.index
        val n = when {
            recording -> if (i >= hi) return null else Cursor(i + 1, at.forward)
            loop -> Cursor(if (i >= hi) lo else i + 1, at.forward)
            at.forward && i >= hi -> Cursor((hi - 1).coerceAtLeast(lo), false)
            !at.forward && i <= lo -> Cursor((lo + 1).coerceAtMost(hi), true)
            at.forward -> Cursor(i + 1, true)
            else -> Cursor(i - 1, false)
        }
        return n.copy(index = n.index.coerceIn(lo, hi))
    }
}
