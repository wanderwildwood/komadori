package com.wanderwildwood.komadori

/**
 * How long a still may take before it is given up on.
 *
 * Fixed at 4 s for a pass and 6 s for a frame, a bright pass at a locked 1 s shutter
 * (asked for 4 s) could never land inside its own watchdog, and a 1 s frame queued
 * behind several 1 s preview frames came close to "capture timed out". A still waits
 * behind the frames already in flight, each as long as the exposure in force, and then
 * takes its own exposure; the base covers the processing either way.
 */
object CaptureWait {
    /** Preview frames a still can be queued behind. */
    const val IN_FLIGHT = 4

    /** [baseMs], plus the still's own exposure [askedNs] and [IN_FLIGHT] frames of [inFlightNs]. */
    fun ms(baseMs: Long, askedNs: Long, inFlightNs: Long): Long =
        baseMs + (askedNs.coerceAtLeast(0L) + IN_FLIGHT * inFlightNs.coerceAtLeast(0L)) / 1_000_000L
}
