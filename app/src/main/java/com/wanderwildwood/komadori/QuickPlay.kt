package com.wanderwildwood.komadori

/**
 * The pure half of the Play chip on the viewfinder bar: which frames, in which order,
 * for how long each. Nothing here touches Android, so it is tested off-device.
 *
 * The run itself is [Play.lastRun] and the rate and holds are the film's own, so a
 * quick play shows exactly what Review would show for the same frames. This file
 * only adds the one-pass order and the durations.
 */
object QuickPlay {

    /** One frame on screen: its index in the film and how long it stays. */
    data class Step(val index: Int, val millis: Long)

    /** The choices for how many frames; 0 means all of them. */
    val COUNTS = listOf(6, 12, 24, 0)
    const val DEFAULT_COUNT = 12

    /** The next choice after [n], wrapping. An unknown value starts the cycle over. */
    fun nextCount(n: Int): Int {
        val i = COUNTS.indexOf(n)
        return if (i < 0) COUNTS.first() else COUNTS[(i + 1) % COUNTS.size]
    }

    /** A stored value made safe: anything not on offer becomes the default. */
    fun sanitize(n: Int): Int = if (n in COUNTS) n else DEFAULT_COUNT

    enum class Refusal { NO_FRAMES, ONE_FRAME }

    /**
     * Why there is nothing to play, or null when there is. Playing one frame is a
     * still, not a move, so it needs two.
     */
    fun refusal(count: Int): Refusal? = when {
        count <= 0 -> Refusal.NO_FRAMES
        count == 1 -> Refusal.ONE_FRAME
        else -> null
    }

    /**
     * The frame indexes in the order they are shown, once through.
     *
     * Loop: first to last. Back and forth: first to last and back to the first, with
     * the last frame shown once rather than twice at the turn, as Review's ping-pong
     * does. Playback then ends, so a loop is one pass here, not a repeat.
     */
    fun order(count: Int, n: Int, backAndForth: Boolean): List<Int> {
        if (count < 2) return emptyList()
        val run = Play.lastRun(count, if (n <= 0) count else n)
        val forward = run.toList()
        if (!backAndForth || forward.size < 2) return forward
        return forward + forward.dropLast(1).reversed()
    }

    /**
     * The full plan: each shown frame with how long it stays, which is its hold
     * divided by the film's rate, the same arithmetic Review's playback uses.
     */
    fun plan(count: Int, n: Int, backAndForth: Boolean, fps: Int, hold: (Int) -> Int): List<Step> {
        val rate = fps.coerceAtLeast(1)
        return order(count, n, backAndForth).map { i ->
            Step(i, (1000L * hold(i).coerceAtLeast(1)) / rate)
        }
    }

    fun totalMillis(steps: List<Step>): Long = steps.sumOf { it.millis }
}
