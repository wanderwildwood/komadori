package com.wanderwildwood.komadori

import kotlin.math.sqrt

/**
 * Positions along a drawn motion path.
 *
 * A drawn arc says where a puppet travels but not how far it moves each frame, which
 * is the part an animator actually has to execute. Ticks along the path, one per
 * frame of the move, turn the drawing into an instruction -- and because they are
 * spaced by arc length rather than by index, they stay even however unevenly the
 * finger drew it.
 */
object Increments {

    fun length(points: List<Pair<Float, Float>>): Float {
        var total = 0f
        for (i in 1 until points.size) {
            val (ax, ay) = points[i - 1]
            val (bx, by) = points[i]
            total += sqrt((bx - ax) * (bx - ax) + (by - ay) * (by - ay))
        }
        return total
    }

    /**
     * The point [f] of the way along the polyline, measured by distance travelled.
     *
     * @param f clamped to 0..1, so the ends are exactly the ends
     */
    fun pointAt(points: List<Pair<Float, Float>>, f: Float): Pair<Float, Float>? {
        if (points.isEmpty()) return null
        if (points.size == 1) return points[0]
        val total = length(points)
        if (total <= 0f) return points[0]

        val want = f.coerceIn(0f, 1f) * total
        var walked = 0f
        for (i in 1 until points.size) {
            val (ax, ay) = points[i - 1]
            val (bx, by) = points[i]
            val seg = sqrt((bx - ax) * (bx - ax) + (by - ay) * (by - ay))
            if (seg <= 0f) continue
            if (walked + seg >= want) {
                val t = (want - walked) / seg
                return (ax + (bx - ax) * t) to (ay + (by - ay) * t)
            }
            walked += seg
        }
        return points.last()
    }

    /**
     * Where each of [count] frames of a move falls along the path.
     *
     * Shares the easing with a focus pull, because it is the same question asked of a
     * different quantity: how much of the move belongs to each frame.
     */
    fun ticks(
        points: List<Pair<Float, Float>>,
        count: Int,
        ease: Pull.Ease,
    ): List<Pair<Float, Float>> {
        if (count <= 0 || points.size < 2) return emptyList()
        if (count == 1) return listOfNotNull(pointAt(points, 1f))
        return (0 until count).mapNotNull { i ->
            pointAt(points, Pull.shape(i.toFloat() / (count - 1), ease))
        }
    }

    /**
     * After a frame of a move of [count] increments, [step] of them shot before it:
     * how many are shot now, and whether this frame finished the move. Counting stops
     * at the end, so the move is said to be complete once, on its last frame, and not
     * again on every frame shot after it.
     */
    fun advance(step: Int, count: Int): Pair<Int, Boolean> {
        if (step >= count) return count to false
        val next = step + 1
        return next to (next == count)
    }
}
