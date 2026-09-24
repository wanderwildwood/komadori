package com.wanderwildwood.komadori

/**
 * Where the next frame of an interval run is due.
 *
 * Pulled out as a pure function so it can be tested off-device. The scheduling is
 * the whole substance of an unattended run and it is the kind of arithmetic that
 * reads as correct and is not: the first version scheduled the next frame as "now
 * plus the interval", measured from after the shot had been taken, which folds the
 * cost of every shot into every gap. A 2s interval walks out towards 3s and the
 * footage no longer sits on the grid it was shot for.
 */
object Interval {

    /**
     * @param dueAt the slot just handled, on the same clock as [now]
     * @param now current uptime
     * @param step interval length in ms, must be positive
     * @return the next slot strictly in the future, and how many whole slots were
     *         skipped because the run had already fallen past them
     */
    fun nextSlot(dueAt: Long, now: Long, step: Long): Slot {
        require(step > 0L) { "interval step must be positive" }
        var next = dueAt + step
        if (next > now) return Slot(next, 0)

        // Behind by one or more whole slots. Jump to the next one still ahead rather
        // than firing the backlog, which would put a burst of near-identical frames
        // into the sequence.
        val missed = (now - next) / step + 1
        next += missed * step
        return Slot(next, missed.toInt())
    }

    data class Slot(val at: Long, val missed: Int)
}
