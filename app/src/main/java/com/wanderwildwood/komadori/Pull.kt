package com.wanderwildwood.komadori

/**
 * A focus pull: focus walked from one distance to another over a run of frames.
 *
 * The one thing a locked focus genuinely cannot do is follow a subject moving toward
 * or away from the camera. Autofocus is not the answer -- this lens reports
 * APPROXIMATE distance calibration, so re-seeking would not return the same distance
 * twice and the footage would pulse. A pull is the answer animators actually use:
 * decide both ends deliberately, then step between them by a known amount per frame.
 *
 * Distances are dioptres, which is what Camera2 works in, and where 0 is infinity.
 * Interpolating there rather than in metres is also right optically: dioptres are
 * roughly linear in lens travel, so an even step per frame looks even.
 */
object Pull {

    enum class Ease(val label: String) {
        LINEAR("even"),
        IN("slow start"),
        OUT("slow finish"),
        IN_OUT("slow both ends"),
    }

    /**
     * Shape a 0..1 position along the pull.
     *
     * Every curve must map 0 to 0 and 1 to 1, or the pull would not actually start
     * and end where the animator put it.
     */
    fun shape(t: Float, ease: Ease): Float {
        val c = t.coerceIn(0f, 1f)
        return when (ease) {
            Ease.LINEAR -> c
            Ease.IN -> c * c
            Ease.OUT -> 1f - (1f - c) * (1f - c)
            Ease.IN_OUT -> if (c < 0.5f) 2f * c * c else 1f - 2f * (1f - c) * (1f - c)
        }
    }

    /**
     * The focus distance for frame [step] of a [frames]-long pull.
     *
     * [step] is zero-based: step 0 is exactly [from] and step frames-1 is exactly
     * [to], so both ends are hit precisely rather than approached.
     */
    fun distanceAt(from: Float, to: Float, frames: Int, step: Int, ease: Ease): Float {
        if (frames <= 1) return to
        val t = step.coerceIn(0, frames - 1).toFloat() / (frames - 1)
        return from + (to - from) * shape(t, ease)
    }
}
