package com.wanderwildwood.komadori

/**
 * Will an interval run outlast the card and the battery. Pure arithmetic.
 *
 * An interval run has no planned length, so "finish" is taken as [HORIZON_MS]: an
 * overnight shoot. Anything that runs out sooner than that is warned about.
 * Battery is only judged from a measured drain, never from a guess: a 1% drop over
 * three frames extrapolates to nonsense, so it takes at least [MIN_DROP] points over
 * [MIN_RUN_MS] first, the same caution as [Headroom.MIN_DROP].
 */
object Forecast {
    const val HORIZON_MS = 6L * 60 * 60 * 1000
    const val MIN_DROP = 2
    const val MIN_RUN_MS = 10L * 60 * 1000

    enum class Limit { STORAGE, BATTERY }

    /** @param ms time until the limit; [limit] says which one; [warn] when it is inside the horizon */
    data class Result(val ms: Long, val limit: Limit, val warn: Boolean)

    fun storageMs(freeBytes: Long, perFrameBytes: Long, intervalMs: Long): Long =
        (freeBytes / perFrameBytes.coerceAtLeast(1L)) * intervalMs

    /** Null until there is enough measured drain, or while charging. */
    fun batteryMs(battNow: Int, battStart: Int, elapsedMs: Long, charging: Boolean): Long? {
        val drop = battStart - battNow
        if (charging || battNow < 0 || drop < MIN_DROP || elapsedMs < MIN_RUN_MS) return null
        return (battNow.toDouble() * elapsedMs / drop).toLong()
    }

    fun assess(
        freeBytes: Long, perFrameBytes: Long, intervalMs: Long,
        battNow: Int, battStart: Int, elapsedMs: Long, charging: Boolean,
        horizonMs: Long = HORIZON_MS,
    ): Result {
        val s = storageMs(freeBytes, perFrameBytes, intervalMs)
        val b = batteryMs(battNow, battStart, elapsedMs, charging)
        val r = if (b != null && b < s) Result(b, Limit.BATTERY, false) else Result(s, Limit.STORAGE, false)
        return r.copy(warn = r.ms < horizonMs)
    }

    /** "5 h 20 min", "40 min". */
    fun span(ms: Long): String {
        val m = (ms / 60_000L).coerceAtLeast(0)
        return if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"
    }

    /** Whether to speak again: always the first time, then only every [everyMs]. */
    fun shouldSpeak(lastSpokeAt: Long?, now: Long, everyMs: Long = 10L * 60 * 1000) =
        lastSpokeAt == null || now - lastSpokeAt >= everyMs
}
