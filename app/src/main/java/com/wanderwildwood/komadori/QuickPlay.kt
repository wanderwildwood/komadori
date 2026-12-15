package com.wanderwildwood.komadori

/**
 * The pure half of the Play chip on the viewfinder bar: which frames, in which order,
 * for how long each. Nothing here touches Android, so it is tested off-device.
 *
 * The run itself is [Play.lastRun] and the rate and holds are the film's own, so a
 * quick play shows exactly what Review would show for the same frames. This file
 * adds the order of one pass, the durations, and how the chip plays ([Mode]).
 */
object QuickPlay {

    /**
     * How the chip plays its frames. [stored] is what the preference holds, so the
     * names can change without moving anyone's choice.
     */
    enum class Mode(val stored: Int) {
        /** First to last, over and over, until it is stopped. The default. */
        LOOP(0),
        /** First to last, once, then the live view again. */
        ONCE(1),
        /** First to last and back again, over and over, until it is stopped. */
        BACK_FORTH(2),
    }

    val DEFAULT_MODE = Mode.LOOP

    /** What the preference reads as while nothing has been stored in it. */
    const val MODE_NOT_SET = -1

    /**
     * The mode a stored value means. Nothing stored is the default: the chip's way of
     * playing was never a stored choice before it had one of its own (it followed
     * Review's), so everyone who has not chosen gets the loop. A value this build does
     * not know is the default too.
     */
    fun modeFrom(stored: Int): Mode = Mode.values().firstOrNull { it.stored == stored } ?: DEFAULT_MODE

    /** The next mode after [m], wrapping: loop, once, back and forth. */
    fun nextMode(m: Mode): Mode = Mode.values().let { it[(it.indexOf(m) + 1) % it.size] }

    /**
     * Whether [m] starts over at the end of a pass instead of ending. Everything but a
     * single play does: back and forth went there and back once, which was over before a
     * move could be judged, and reads as the loop's other way of going round.
     */
    fun repeats(m: Mode): Boolean = m != Mode.ONCE

    /** One frame on screen: its index in the film and how long it stays. */
    data class Step(val index: Int, val millis: Long) {
        /** The live picture rather than a frame of the film. */
        val isLive get() = index == LIVE

        /** Black, after the last frame (the keypad's Black key, as in Dragonframe). */
        val isBlack get() = index == BLACK
    }

    /** The index a [Step] has when it shows the live picture: the frame about to be shot. */
    const val LIVE = -1

    /** The index a [Step] has when it shows black. */
    const val BLACK = -2

    /** How long Black shows: one second, as Dragonframe's default. */
    const val BLACK_MS = 1000L

    /**
     * [steps] with [ms] of black after the film's last frame ([count] - 1), each time
     * a pass reaches it: before the live picture in a loop, at the end of a single play.
     */
    fun withBlack(steps: List<Step>, count: Int, ms: Long = BLACK_MS): List<Step> {
        val turn = steps.indexOfFirst { it.index == count - 1 }
        if (turn < 0) return steps
        return steps.take(turn + 1) + Step(BLACK, ms) + steps.drop(turn + 1)
    }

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
     * Forward: first to last. Back and forth: first to last and back as far as the
     * second, so that a pass repeated turns round cleanly at both ends -- the last frame
     * shown once at its turn, and the first once at the other, as Review's ping-pong
     * does. One pass either way; whether it starts over is [repeats].
     */
    fun order(count: Int, n: Int, backAndForth: Boolean): List<Int> {
        if (count < 2) return emptyList()
        val run = Play.lastRun(count, if (n <= 0) count else n)
        val forward = run.toList()
        if (!backAndForth || forward.size < 2) return forward
        return forward + forward.drop(1).dropLast(1).reversed()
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

    /** One pass of [mode]: a loop and a single play run forward, back and forth turns round. */
    fun plan(count: Int, n: Int, mode: Mode, fps: Int, hold: (Int) -> Int): List<Step> =
        plan(count, n, mode == Mode.BACK_FORTH, fps, hold)

    /**
     * One pass of [mode] that ends on live (Dragonframe's "play to live"; picked
     * 12-14): after the last frame comes the live picture, as the frame about to be
     * shot, held for [liveHold] beats -- what the next frame will be held for, so the
     * pass plays as the film will. A loop runs into it every time round; back and
     * forth turns round through it. A single play gets nothing more: it already ends
     * on the live view.
     */
    fun planToLive(count: Int, n: Int, mode: Mode, fps: Int, liveHold: Int, hold: (Int) -> Int): List<Step> {
        val steps = plan(count, n, mode, fps, hold)
        if (steps.isEmpty() || mode == Mode.ONCE) return steps
        val live = Step(LIVE, (1000L * liveHold.coerceAtLeast(1)) / fps.coerceAtLeast(1))
        // The forward run is the frames up to the last one; back and forth then turns.
        val turn = steps.indexOfFirst { it.index == count - 1 } + 1
        return steps.take(turn) + live + steps.drop(turn)
    }

    fun totalMillis(steps: List<Step>): Long = steps.sumOf { it.millis }
}
