package com.wanderwildwood.komadori

import kotlin.math.floor

/**
 * Dragging one frame along the filmstrip, as arithmetic that can be tested off the
 * phone: the order a move asks for, where a finger is pointing, where the frame would
 * land, and how fast the strip scrolls when the finger is held at an edge.
 *
 * Nothing here touches a file. A drag ends as two numbers, the position the frame
 * came from and the position it should end at, and [order] turns those into the same
 * kind of order a range move produces (Clip.orderAfterMove with a run of one). The
 * capture screen hands that order to applyOrder, and so to Reorder: the one renamer,
 * which writes its plan down first and can always be finished or rolled back.
 *
 * Positions are 0-based throughout, as Clip's are.
 */
object StripDrag {

    /**
     * The order for a film of [n] frames with the frame at [from] moved so that it
     * ends at [to], or null when there is nothing to write: [to] is where it already
     * is, or either position is not a frame of this film.
     *
     * Null rather than the identity on purpose. An unchanged order handed on would
     * still be an edit: a plan and timing.txt written, the marks cleared and an armed
     * reshoot cancelled, to move nothing. With no order there is nothing to hand on.
     */
    fun order(n: Int, from: Int, to: Int): List<Int>? {
        if (n <= 1 || from !in 0 until n || to !in 0 until n || from == to) return null
        // A run of one. Its destination counts in the film with the frame lifted out,
        // and with one frame gone that is exactly the position it ends at.
        return Clip.orderAfterMove(n, from, from, to)
    }

    /**
     * The gap a finger at [x] is nearest, counted along the strip's laid-out frames:
     * gap g is the space before child g, so 0 is ahead of the first child and
     * [childCount] is after the last.
     *
     * @param x the finger, in the scroll view's own coordinates
     * @param scrollX how far the strip is scrolled
     * @param padPx the empty space ahead of the first child
     * @param pitchPx one child and the space after it
     */
    fun gapAt(x: Float, scrollX: Int, padPx: Int, pitchPx: Int, childCount: Int): Int {
        if (pitchPx <= 0 || childCount <= 0) return 0
        val along = x + scrollX - padPx
        return floor(along / pitchPx + 0.5f).toInt().coerceIn(0, childCount)
    }

    /**
     * Where gap [gap] is drawn, in the scroll view's own coordinates: the middle of
     * the space between the two children it separates.
     */
    fun gapX(gap: Int, scrollX: Int, padPx: Int, pitchPx: Int, spacingPx: Int): Float =
        padPx + gap * pitchPx - spacingPx / 2f - scrollX

    /**
     * The position the frame at [from] ends at when dropped into the gap ahead of
     * the frame now at [gapFrame] (a film position; the film's length means "after
     * the last frame").
     *
     * The two gaps either side of the lifted frame both mean "leave it where it is",
     * and a gap further along is one position less than it looks, because lifting the
     * frame out moves everything after it down by one.
     */
    fun landing(from: Int, gapFrame: Int, n: Int): Int {
        if (n <= 0) return 0
        val g = gapFrame.coerceIn(0, n)
        return (if (g > from) g - 1 else g).coerceIn(0, n - 1)
    }

    /**
     * How far to scroll the strip this tick, in pixels: nothing while the finger is
     * in the middle, faster the nearer it is to an edge, and at most [maxPx]. Negative
     * is towards the start of the film.
     *
     * @param x the finger, in the scroll view's own coordinates; outside the view
     *   counts as hard against that edge
     * @param edgePx how wide the band at each edge is
     */
    fun edgeSpeed(x: Float, widthPx: Int, edgePx: Int, maxPx: Int): Int {
        if (widthPx <= 0 || edgePx <= 0 || maxPx <= 0) return 0
        // Two bands may not meet: on a strip narrower than both, each takes half.
        val band = minOf(edgePx.toFloat(), widthPx / 2f)
        val at = x.coerceIn(0f, widthPx.toFloat())
        val depth = when {
            at < band -> -(band - at) / band
            at > widthPx - band -> (at - (widthPx - band)) / band
            else -> return 0
        }
        // Never a fraction that rounds to standing still while inside the band.
        val v = (depth * maxPx).toInt()
        return if (v == 0) (if (depth < 0f) -1 else 1) else v
    }
}
