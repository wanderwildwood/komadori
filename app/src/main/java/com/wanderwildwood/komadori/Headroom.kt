package com.wanderwildwood.komadori

/**
 * How much shooting is actually left, as arithmetic that can be tested off-device.
 *
 * The status line used to answer this from free storage alone, and on this phone that
 * is the constraint that never binds: 979GB free reads as ~74,000 frames, which is not
 * a number anybody is going to reach on a hillside. What runs out is the battery, and
 * it was shown as a bare percentage with no consequence attached -- a gauge reporting
 * the quantity that is not the limit, which is a mistake this project has made before.
 *
 * So the estimate is whichever runs out first, and it says which.
 */
object Headroom {

    /** Frames still shootable, and whether the battery or the card is the reason. */
    data class Left(val frames: Long, val onBattery: Boolean)

    /**
     * Below this, a battery estimate is noise rather than measurement.
     *
     * A 1% drop over three frames extrapolates to wildly confident nonsense, and a
     * confident wrong number is worse in the field than no number: it is the one an
     * animator would plan a shot around. Under the threshold the line falls back to
     * storage, which is at least honestly measured even when it is not the limit.
     */
    const val MIN_DROP = 2
    const val MIN_FRAMES = 10

    fun estimate(storageFrames: Long, battNow: Int, battStart: Int, framesSince: Int): Left {
        val drop = battStart - battNow
        if (battNow <= 0 || drop < MIN_DROP || framesSince < MIN_FRAMES)
            return Left(storageFrames, false)
        val perFrame = drop.toDouble() / framesSince
        val onBattery = (battNow / perFrame).toLong().coerceAtLeast(0)
        return if (onBattery < storageFrames) Left(onBattery, true) else Left(storageFrames, false)
    }
}
