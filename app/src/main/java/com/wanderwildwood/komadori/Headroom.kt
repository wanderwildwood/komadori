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

    /**
     * Where the session's frame baseline moves to when the film changes.
     *
     * The drain is measured as frames shot since the battery was sampled, read as the
     * open film's count minus a baseline. Switching films changes the count by however
     * many frames the other film has, none of them shot now: from a 500-frame film to
     * a 10-frame one the count went negative and the estimate vanished; the other way
     * it gained 490 frames and claimed the battery would last for ever. Moving the
     * baseline by the same jump keeps the frames actually shot in this session.
     */
    fun rebase(framesAtStart: Int, oldCount: Int, newCount: Int): Int =
        framesAtStart + (newCount - oldCount)
    /** What a frame cost when nothing has been shot to measure. */
    const val NOMINAL_JPEG = 4_000_000L
    const val NOMINAL_RAW = 25_000_000L

    /**
     * Bytes the next frame will take, from what recent frames actually cost.
     *
     * The raw is counted only when raw is on now: frames shot earlier with raw on say
     * nothing about the next one if it has since been turned off. When it is on but no
     * recent frame has one, the raw size comes from [anyRaw] (any raw the sequence
     * holds) and only then from a nominal figure.
     */
    fun perFrameBytes(jpegs: List<Long>, raws: List<Long>, dngOn: Boolean, anyRaw: Long? = null): Long {
        val j = if (jpegs.isEmpty()) NOMINAL_JPEG else jpegs.sum() / jpegs.size
        val r = when {
            !dngOn -> 0L
            raws.isNotEmpty() -> raws.sum() / raws.size
            anyRaw != null -> anyRaw
            else -> NOMINAL_RAW
        }
        return (j + r).coerceAtLeast(1L)
    }

    fun storageFrames(freeBytes: Long, perFrame: Long): Long = freeBytes / perFrame.coerceAtLeast(1L)

    /** How far back [costliest] looks, and how many frames it keeps. */
    const val LOOK_BACK = 30
    const val SAMPLE = 5

    /**
     * The frames to measure a frame's cost from: the [SAMPLE] largest of the last
     * [LOOK_BACK]. Not simply the last five: after an Auto shoot run those are
     * video-sized frames a third the size of a shutter frame, and the frames-left
     * figure jumped up as if the card had grown (seen 12-14). The largest recent ones
     * are what the next press of the shutter will cost, or a little more: the figure
     * errs low, never high.
     */
    fun <T> costliest(frames: List<T>, size: (T) -> Long): List<T> =
        frames.takeLast(LOOK_BACK).sortedByDescending(size).take(SAMPLE)
}
