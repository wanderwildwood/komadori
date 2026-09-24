package com.wanderwildwood.komadori

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Did the camera move between two frames?
 *
 * A knocked tripod is the failure that ruins a stop-motion shoot silently. Brightness
 * drift already gets a warning at the rig, where there is still something to be done
 * about it; a bump does not, and it is the more expensive of the two because no
 * grading fixes it.
 *
 * The distinction that matters is camera against subject. A puppet is *supposed* to
 * move between frames -- that is the entire point -- so a plain difference between
 * frames says nothing. This samples several well-textured patches spread across the
 * picture and matches each one independently. If they all agree on the same offset,
 * the whole picture moved and that is the camera. If they disagree, something in the
 * scene moved and the rig is fine.
 */
object Registration {

    data class Result(
        /** Median offset, in the pixels of the working image. */
        val dx: Float,
        val dy: Float,
        /** How much the patches disagreed. Low means one rigid movement. */
        val spread: Float,
        val patches: Int,
    ) {
        val magnitude: Float get() = sqrt(dx * dx + dy * dy)

        /**
         * Whether this looks like the camera rather than the subject.
         *
         * The offset has to be real, and the patches have to agree about it by a
         * clear margin -- otherwise a puppet crossing half the frame would read as a
         * bump every time it moved.
         */
        fun cameraMoved(threshold: Float): Boolean =
            magnitude >= threshold && spread < magnitude * 0.6f
    }

    private const val PATCH = 32
    private const val RADIUS = 10

    /**
     * @param w,h dimensions of both images, which must match
     * @return null when the pictures are too plain to say anything honest about
     */
    fun between(prev: IntArray, cur: IntArray, w: Int, h: Int): Result? {
        if (prev.size != w * h || cur.size != w * h) return null
        val margin = PATCH / 2 + RADIUS + 1
        if (w < margin * 2 + 1 || h < margin * 2 + 1) return null

        // Candidate positions on a grid, kept away from the edges so a patch and its
        // whole search window both fit.
        val candidates = mutableListOf<Triple<Int, Int, Double>>()
        var y = margin
        while (y <= h - margin) {
            var x = margin
            while (x <= w - margin) {
                val p = Tracker.patch(prev, w, h, x, y, PATCH)
                if (p != null) {
                    // Variance stands in for "is there anything here to match".
                    var mean = 0.0
                    for (v in p) mean += v
                    mean /= p.size
                    var varSum = 0.0
                    for (v in p) { val d = v - mean; varSum += d * d }
                    candidates.add(Triple(x, y, varSum / p.size))
                }
                x += (w - margin * 2) / 4 + 1
            }
            y += (h - margin * 2) / 4 + 1
        }

        // The most textured patches, and spread out by construction.
        val chosen = candidates.sortedByDescending { it.third }.take(9)
            .filter { it.third > 25.0 }
        if (chosen.size < 3) return null

        // Collect displacements directly. Gathering absolute positions and
        // subtracting in a second pass misaligns the moment any patch is skipped.
        val offX = mutableListOf<Float>()
        val offY = mutableListOf<Float>()
        for ((px, py, _) in chosen) {
            val t = Tracker.patch(prev, w, h, px, py, PATCH) ?: continue
            val m = Tracker.bestMatch(cur, w, h, t, PATCH, px, py, RADIUS) ?: continue
            if (m.score < 0.5f) continue                 // did not really find it
            offX.add(refine(cur, w, h, t, m.x, m.y, horizontal = true) - px)
            offY.add(refine(cur, w, h, t, m.x, m.y, horizontal = false) - py)
        }
        if (offX.size < 3) return null

        val cx = median(offX.toMutableList())
        val cy = median(offY.toMutableList())
        val spread = median(offX.indices.map {
            sqrt((offX[it] - cx) * (offX[it] - cx) + (offY[it] - cy) * (offY[it] - cy))
        }.toMutableList())
        return Result(cx, cy, spread, offX.size)
    }

    /** Parabolic interpolation through the scores either side of the best pixel. */
    private fun refine(
        frame: IntArray, w: Int, h: Int, template: IntArray,
        x: Int, y: Int, horizontal: Boolean,
    ): Float {
        val centre = Tracker.score(frame, w, h, template, PATCH, x, y) ?: return (if (horizontal) x else y).toFloat()
        val lo = if (horizontal) Tracker.score(frame, w, h, template, PATCH, x - 1, y)
                 else Tracker.score(frame, w, h, template, PATCH, x, y - 1)
        val hi = if (horizontal) Tracker.score(frame, w, h, template, PATCH, x + 1, y)
                 else Tracker.score(frame, w, h, template, PATCH, x, y + 1)
        val base = (if (horizontal) x else y).toFloat()
        if (lo == null || hi == null) return base
        val d = 2f * centre - lo - hi
        if (abs(d) < 1e-6f) return base
        val adj = (0.5f * (lo - hi) / d).coerceIn(-1f, 1f)
        return base + adj
    }

    private fun median(v: MutableList<Float>): Float {
        if (v.isEmpty()) return 0f
        v.sort()
        val n = v.size
        return if (n % 2 == 1) v[n / 2] else (v[n / 2 - 1] + v[n / 2]) / 2f
    }
}
