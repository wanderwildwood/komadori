package com.wanderwildwood.komadori

/**
 * Where each frame falls in time, and which frame is showing at a given moment, with
 * holds counted: a frame held N beats is on screen for N / fps seconds.
 *
 * The mapping a sound track is laid against. Times are the same beat times the MP4
 * export stamps on its pictures (Mp4Plan.ptsUs), so a mark made against this
 * timeline lands on the picture the export shows at that moment.
 */
class Timeline(holds: List<Int>, val fps: Int) {

    /** starts[i] is the first beat of frame i; starts[n] is the film's length in beats. */
    private val starts = LongArray(holds.size + 1).also { s ->
        for (i in holds.indices) s[i + 1] = s[i] + holds[i].coerceAtLeast(1)
    }

    val frames get() = starts.size - 1
    val beats get() = starts[frames]
    val durationUs get() = Mp4Plan.ptsUs(beats, fps)

    fun startBeat(i: Int): Long = starts[i.coerceIn(0, frames)]
    fun startUs(i: Int): Long = Mp4Plan.ptsUs(startBeat(i), fps)

    /** When frame [i] stops showing: the start of the next one. */
    fun endUs(i: Int): Long = Mp4Plan.ptsUs(startBeat(i + 1), fps)

    /** The frame showing at beat [b], or -1 outside the film. */
    fun frameAtBeat(b: Long): Int {
        if (b < 0 || b >= beats) return -1
        // The last start at or before b.
        var lo = 0
        var hi = frames - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (starts[mid] <= b) lo = mid else hi = mid - 1
        }
        return lo
    }

    /**
     * The frame showing at [us] microseconds, or -1 outside the film. A beat runs
     * from its own time up to the next, so a moment exactly on a beat belongs to the
     * frame that starts there.
     */
    fun frameAtUs(us: Long): Int {
        if (us < 0) return -1
        // Inverse of ptsUs, which floors: the beat whose time is the last at or before us.
        var b = us * fps / 1_000_000L
        while (b + 1 <= beats && Mp4Plan.ptsUs(b + 1, fps) <= us) b++
        while (b > 0 && Mp4Plan.ptsUs(b, fps) > us) b--
        return frameAtBeat(b)
    }
}
