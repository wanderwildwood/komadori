package com.wanderwildwood.komadori

/**
 * Finding the frames that flickered, after the shoot, from numbers alone.
 *
 * [Luma.drift] answers "what was the worst single step". This answers a different
 * question for the edit: which frames sit off the brightness their own neighbors agree
 * on, so a lamp that dipped for one frame is named even when a slow drift makes every
 * step look unremarkable.
 *
 * Pure Kotlin on a list of means, so it is tested off-device. Reading the means is the
 * caller's job ([lumasFromLog] or [Luma.of]).
 */
object Flicker {

    /** Neighbours taken on each side for the local reference. */
    const val SIDE = 2

    /** Fewer frames than this and "neighbors" mean nothing. */
    const val MIN_FRAMES = 5

    /**
     * Floor for a flag, in percent of the local reference. This is [Luma.WARN_PERCENT],
     * the app's existing figure for where flicker becomes visible; a frame inside it is
     * not a fault however unusual it is statistically.
     */
    const val FLOOR_PERCENT = Luma.WARN_PERCENT

    /**
     * How many robust standard deviations of the film's own deviations a frame must
     * clear. A puppet crossing a plain background moves the mean on its own, so a fixed
     * 1% would flag half the film; scaling by the film's median absolute deviation lets
     * a busy shoot set its own bar while a calm one stays at the floor. Three is the
     * usual "clearly outside" line for MAD-scaled scores.
     */
    const val SIGMAS = 3.0

    /** Same bound the single-frame exposure match applies, so one frame cannot be crushed. */
    const val MIN_GAIN = 0.5
    const val MAX_GAIN = 2.0

    /**
     * @param index 0-based position in the film
     * @param luma the frame's mean
     * @param reference median of its neighbors' means
     * @param percent signed deviation from the reference, in percent of the reference
     * @param gain multiplier that would bring the frame to the reference
     */
    data class Flag(val index: Int, val luma: Double, val reference: Double,
                    val percent: Double, val gain: Double)

    data class Report(
        val lumas: List<Double?>,
        val references: List<Double?>,
        val threshold: Double,
        val flags: List<Flag>,
        /** Frames that were actually measured: not cards, and readable. */
        val measurable: Int = lumas.count { it != null },
    ) {
        /** False when there are too few frames for "neighbors" to mean anything. */
        val enough get() = measurable >= MIN_FRAMES
    }

    private fun median(v: List<Double>): Double {
        val s = v.sorted()
        val m = s.size / 2
        return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2.0
    }

    /**
     * A frame at either end has neighbors on one side only, and on a slowly drifting
     * film that side's median is a step or two away from where the frame itself sits,
     * so it reads as a deviation that is only the drift. Those frames must clear
     * twice the bar.
     */
    const val EDGE_FACTOR = 2.0

    private fun edgeFactor(i: Int, n: Int) = if (i < SIDE || i > n - 1 - SIDE) EDGE_FACTOR else 1.0

    /** How many times larger a neighbor's deviation must be to explain this one away. */
    const val SHADOW_RATIO = 3.0

    /**
     * An outlier sits inside its neighbors' reference windows and drags their medians
     * toward itself, so the frames either side of a real dip read as small deviations of
     * their own. A frame is not flagged when a neighbor within [SIDE] deviates at least
     * [SHADOW_RATIO] times more: that neighbor is the cause. Two frames that dipped
     * together deviate alike and both stay.
     */
    private fun shadowed(dev: List<Double?>, i: Int): Boolean {
        val mine = kotlin.math.abs(dev[i] ?: return false)
        for (k in maxOf(0, i - SIDE)..minOf(dev.lastIndex, i + SIDE)) {
            if (k == i) continue
            val o = dev[k] ?: continue
            if (kotlin.math.abs(o) >= SHADOW_RATIO * mine) return true
        }
        return false
    }

    /** Median of the means within [SIDE] frames either side, never the frame itself. */
    fun reference(lumas: List<Double?>, i: Int): Double? {
        val near = ArrayList<Double>(2 * SIDE)
        for (k in maxOf(0, i - SIDE)..minOf(lumas.lastIndex, i + SIDE)) {
            if (k == i) continue
            lumas[k]?.let { near.add(it) }
        }
        // A frame with a single neighbor is not outvoted by anything.
        return if (near.size < 2) null else median(near)
    }

    /**
     * The whole film, with title cards left out entirely. A card is not an exposure: it
     * is not measured, never flagged, never anyone's neighbor (a frame's neighbors are
     * the nearest non-card frames on each side), and never given a correction.
     *
     * @param lumas one slot per frame of the film; the values at cards are ignored
     * @param isCard whether each frame is a title card
     * @return a report in whole-film positions, with null at cards
     */
    fun analyseFilm(lumas: List<Double?>, isCard: List<Boolean>): Report {
        val keep = lumas.indices.filter { !isCard.getOrElse(it) { false } }
        val inner = analyse(keep.map { lumas[it] })
        fun spread(v: List<Double?>): List<Double?> {
            val out = MutableList<Double?>(lumas.size) { null }
            keep.forEachIndexed { k, i -> out[i] = v[k] }
            return out
        }
        return Report(
            spread(inner.lumas), spread(inner.references), inner.threshold,
            inner.flags.map { it.copy(index = keep[it.index]) },
            inner.lumas.count { it != null },
        )
    }

    /**
     * @param lumas one slot per frame, null where a frame could not be read
     */
    fun analyse(lumas: List<Double?>): Report {
        val refs = lumas.indices.map { reference(lumas, it) }
        val dev = lumas.indices.map { i ->
            val l = lumas[i]; val r = refs[i]
            if (l == null || r == null || r <= 0.0) null else 100.0 * (l - r) / r
        }
        val known = dev.filterNotNull()
        val threshold = if (lumas.size < MIN_FRAMES || known.isEmpty()) Double.MAX_VALUE else {
            val mid = median(known)
            val mad = median(known.map { kotlin.math.abs(it - mid) })
            maxOf(FLOOR_PERCENT, SIGMAS * 1.4826 * mad)
        }
        val flags = ArrayList<Flag>()
        for (i in lumas.indices) {
            val d = dev[i] ?: continue
            if (kotlin.math.abs(d) > threshold * edgeFactor(i, lumas.size) &&
                !shadowed(dev, i)) {
                val l = lumas[i]!!; val r = refs[i]!!
                flags.add(Flag(i, l, r, d, (r / l).coerceIn(MIN_GAIN, MAX_GAIN)))
            }
        }
        return Report(lumas, refs, threshold, flags)
    }

    /**
     * Per-frame means out of applied.log, or null when the log cannot be trusted.
     *
     * The log is keyed by capture-time frame number, so it is refused after a
     * renumbering marker, when any frame is missing from it, or when a mean is "?".
     * The caller must also refuse it when a frame has been rewritten since (an exposure
     * match re-encodes it and leaves the logged mean stale).
     */
    fun lumasFromLog(lines: List<String>, frameCount: Int): List<Double>? {
        val out = HashMap<Int, Double>()
        for (line in lines) {
            if (line.startsWith("--")) return null
            val n = line.take(4).toIntOrNull() ?: continue
            val v = line.substringAfter(" luma=", "").trim().toDoubleOrNull() ?: return null
            out[n] = v
        }
        if (frameCount == 0 || out.size < frameCount) return null
        return (1..frameCount).map { out[it] ?: return null }
    }

    // ------------------------------------------------------------ corrections

    /**
     * [a] followed by a brightness gain of [g] on luma, as one [Adjust].
     *
     * In eq's terms luma goes Y' = c*Y + 255*(1/2*(1-c) + b). Gain g after that is
     * c' = g*c and b' = g*b + (g-1)/2, which for an untouched frame is contrast g and
     * brightness (g-1)/2 and reduces to Y' = g*Y exactly (the offset cancels), so a
     * mid-tone is scaled by g and so is every other tone. Saturation is left alone.
     * Held inside the ranges the controls offer, so a frame already at the edge of
     * them gets as much of the gain as fits.
     */
    fun withGain(a: Adjust, g: Double): Adjust = Adjust(
        (g * a.brightness + (g - 1.0) / 2.0).toFloat(),
        (g * a.contrast).toFloat(),
        a.saturation,
    ).clamped()

    /**
     * A measured mean as the export will show it, once the frame's own adjustment is
     * applied. Lets the report reflect corrections already made, so a frame that has
     * been matched stops being flagged and matching twice does not apply the gain twice.
     */
    fun effective(luma: Double, a: Adjust): Double =
        (a.contrast * luma + 255.0 * (0.5 * (1.0 - a.contrast) + a.brightness)).coerceIn(0.0, 255.0)
}
