package com.wanderwildwood.komadori

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The gesture half of dragging a frame along the filmstrip: press and hold a
 * thumbnail to lift it, drag it along the strip (which scrolls when the finger is
 * held at an edge), and let go to move it there, or over "Drop here to delete".
 *
 * This class only ever decides two numbers, which frame and where to, with
 * StripDrag's arithmetic. It renames nothing: letting go calls [Host.drop] or
 * [Host.delete], and the capture screen does the move through the same journaled
 * path a range move takes, with its own guards.
 *
 * The three steps are also plain functions ([begin], [moveTo], [release]) so the
 * debug harness can make the same drag a finger makes, on a phone that refuses
 * injected touches.
 */
class StripDragger(private val ctx: Context, private val host: Host) {

    interface Host {
        val scroll: HorizontalScrollView
        val row: LinearLayout
        /** One thumbnail and the space after it, and that space alone, in pixels. */
        fun pitch(): Int
        fun spacing(): Int
        /** The film position of the strip's first laid-out thumbnail. */
        fun first(): Int
        /** How many frames the film has. */
        fun frames(): Int
        /**
         * Lay the strip out again further towards one end of the film, when the drag
         * has reached the end of what is laid out. False when there is no more film
         * that way.
         */
        fun extend(towardsEnd: Boolean): Boolean
        fun drop(from: Int, to: Int)
        fun delete(from: Int)
        /** The drag ended without moving anything; [said] is what to tell the animator. */
        fun cancelled(said: String?)
    }

    // Read each time: a display size change is handled in place, and what is built
    // after it must come out at the new density, not the one this was made at.
    private val density: Float get() = ctx.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    /** The landing bar and the lifted frame's edge: the current frame's own tint. */
    private val amber = Tint.CURRENT
    /** The delete zone: clay, the caution of the Earth palette. */
    private val danger = Earth.CLAY_EDGE

    /** Where the frame will land: a bar in the gap. Lives in the strip's own frame. */
    val marker = View(ctx).apply {
        setBackgroundColor(amber)
        alpha = 0.9f
        visibility = View.GONE
    }

    /** The lifted thumbnail, following the finger. Lives in the screen's root, so it can leave the bar. */
    val lifted = ImageView(ctx).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        alpha = 0.85f
        background = GradientDrawable().apply { setColor(Earth.GROUND); setStroke(dp(2), amber) }
        setPadding(dp(2), dp(2), dp(2), dp(2))
        visibility = View.GONE
    }

    private val hint = TextView(ctx).apply {
        textSize = 13f
        setTextColor(Earth.TEXT)
        maxLines = 2
    }

    private val zone = TextView(ctx).apply {
        text = ctx.getString(R.string.drag_delete_zone)
        textSize = 12f
        gravity = Gravity.CENTER
        setTextColor(danger)
        setPadding(dp(10), 0, dp(10), 0)
    }

    /** "Drag to move · frame 12 goes after 13", and the delete zone beside it. Floats above the bar. */
    val banner = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = EarthViews.surface(ctx)
        setPadding(dp(12), dp(4), dp(4), dp(4))
        visibility = View.GONE
        addView(hint, LinearLayout.LayoutParams(0, -2, 1f))
        addView(zone, LinearLayout.LayoutParams(-2, dp(ZONE_H_DP)).apply { leftMargin = dp(8) })
    }

    var active = false
        private set

    /** The frame being dragged, and where it would land if let go now. */
    var from = -1
        private set
    var to = -1
        private set

    /** Whether letting go now would delete the frame rather than move it. */
    var overZone = false
        private set

    /** What the banner currently says; for the harness. */
    val hintText: String get() = hint.text.toString()

    private var rawX = 0f
    private var rawY = 0f

    /** Ticks left before the strip can be trusted again after it was laid out afresh. */
    private var settling = 0

    private val tick = object : Runnable {
        override fun run() {
            if (!active) return
            step()
            host.scroll.postDelayed(this, TICK_MS)
        }
    }

    /** Remember where the finger is. Called for every touch on the strip, drag or not. */
    fun track(ev: MotionEvent) {
        rawX = ev.rawX
        rawY = ev.rawY
    }

    /**
     * Lift the frame at film position [index]. The finger is wherever [track] last
     * saw it; the harness, which has no finger, starts over the thumbnail itself.
     */
    fun begin(index: Int, thumb: ImageView?) {
        if (active || index !in 0 until host.frames()) return
        active = true
        from = index
        to = index
        overZone = false
        settling = 0
        // Whatever the strip was still doing -- settling under the marker, coasting --
        // stops here, or it would slide the gaps out from under the finger.
        host.scroll.smoothScrollBy(0, 0)
        lifted.setImageDrawable(thumb?.drawable)
        lifted.layoutParams = lifted.layoutParams.apply {
            width = thumb?.width?.takeIf { it > 0 } ?: dp(120)
            height = thumb?.height?.takeIf { it > 0 } ?: dp(90)
        }
        lifted.visibility = View.VISIBLE
        marker.visibility = View.VISIBLE
        banner.visibility = View.VISIBLE
        paintZone()
        update()
        host.scroll.removeCallbacks(tick)
        host.scroll.postDelayed(tick, TICK_MS)
    }

    /** The harness's finger: over the middle of a laid-out thumbnail. */
    fun pointAtChild(child: Int) {
        val v = host.row.getChildAt(child) ?: return
        val at = IntArray(2)
        v.getLocationOnScreen(at)
        rawX = at[0] + v.width / 2f
        rawY = at[1] + v.height / 2f
    }

    /** The harness's finger: over the middle of the delete zone. */
    fun pointAtZone() {
        val at = IntArray(2)
        zone.getLocationOnScreen(at)
        rawX = at[0] + zone.width / 2f
        rawY = at[1] + zone.height / 2f
    }

    /** The finger moved to where [track] or a pointAt last put it. */
    fun moveTo() {
        if (active) update()
    }

    /** A touch that belongs to the drag. True when it was used. */
    fun onTouch(ev: MotionEvent): Boolean {
        if (!active) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> update()
            MotionEvent.ACTION_UP -> { update(); release() }
            MotionEvent.ACTION_CANCEL -> cancel(null)
        }
        return true
    }

    /** Let go: move the frame, delete it, or leave it. */
    fun release() {
        if (!active) return
        val f = from
        val t = to
        val delete = overZone
        // A strip laid out afresh has not scrolled into place yet, so what is under
        // the finger for these few milliseconds is not what the marker last showed.
        // Letting go inside them moves nothing rather than moving to a guess.
        val unsure = settling > 0
        end()
        when {
            unsure -> host.cancelled(ctx.getString(R.string.drag_unsure))
            delete -> host.delete(f)
            t == f -> host.cancelled(ctx.getString(R.string.drag_stays, f + 1))
            else -> host.drop(f, t)
        }
    }

    /** Give the drag up: nothing moves. Safe to call when no drag is running. */
    fun cancel(said: String?) {
        if (!active) return
        end()
        host.cancelled(said)
    }

    private fun end() {
        active = false
        host.scroll.removeCallbacks(tick)
        lifted.visibility = View.GONE
        lifted.setImageDrawable(null)
        marker.visibility = View.GONE
        banner.visibility = View.GONE
        for (i in 0 until host.row.childCount) host.row.getChildAt(i).alpha = 1f
    }

    /** One tick of scrolling at an edge. */
    private fun step() {
        if (settling > 0) { settling--; update(); return }
        if (overZone) return
        val scroll = host.scroll
        val at = IntArray(2)
        scroll.getLocationOnScreen(at)
        val v = StripDrag.edgeSpeed(rawX - at[0], scroll.width, dp(EDGE_DP), dp(MAX_SPEED_DP))
        if (v == 0) return
        val most = (host.row.width - scroll.width).coerceAtLeast(0)
        val next = (scroll.scrollX + v).coerceIn(0, most)
        if (next != scroll.scrollX) scroll.scrollTo(next, 0)
        // The end of what is laid out, not of the film: ask for more of it.
        else if (host.extend(v > 0)) settling = SETTLE_TICKS
        update()
    }

    /** Work out where the frame would land, and show it. */
    private fun update() {
        val scroll = host.scroll
        val at = IntArray(2)
        scroll.getLocationOnScreen(at)
        val x = rawX - at[0]

        val zoneAt = Rect()
        overZone = zone.isShown && zone.getGlobalVisibleRect(zoneAt) &&
            zoneAt.contains(rawX.toInt(), rawY.toInt())
        paintZone()

        val n = host.frames()
        val count = host.row.childCount
        val gap = StripDrag.gapAt(x, scroll.scrollX, host.row.paddingLeft, host.pitch(), count)
        val gapFrame = host.first() + gap
        to = StripDrag.landing(from, gapFrame, n)

        marker.translationX = StripDrag.gapX(gap, scroll.scrollX, host.row.paddingLeft,
            host.pitch(), host.spacing()) - dp(MARKER_DP) / 2f
        marker.visibility = if (overZone || to == from) View.INVISIBLE else View.VISIBLE

        hint.text = when {
            overZone -> ctx.getString(R.string.drag_will_delete, from + 1)
            to == from -> ctx.getString(R.string.drag_stays_hint, from + 1)
            // The frame ahead of the gap, by the number it has now.
            gapFrame <= 0 -> ctx.getString(R.string.drag_goes_first, from + 1)
            else -> ctx.getString(R.string.drag_goes_after, from + 1, gapFrame.coerceAtMost(n))
        }

        // The thumbnail it came from stays in its place, faded, until the drop: the
        // strip does not reflow under the finger, it only says where the frame will go.
        for (i in 0 until count) host.row.getChildAt(i).alpha = if (host.first() + i == from) 0.3f else 1f

        (lifted.parent as? View)?.let { p ->
            val pAt = IntArray(2)
            p.getLocationOnScreen(pAt)
            // Sized from its layout params: it was only just made visible, and has
            // no measured size of its own until the next layout pass.
            val lp = lifted.layoutParams
            lifted.translationX = rawX - pAt[0] - lp.width / 2f
            lifted.translationY = rawY - pAt[1] - lp.height * 0.75f
        }
    }

    private fun paintZone() {
        zone.background = GradientDrawable().apply {
            cornerRadius = dp(6).toFloat()
            if (overZone) setColor(danger) else { setColor(Color.TRANSPARENT); setStroke(dp(2), danger, dp(6).toFloat(), dp(4).toFloat()) }
        }
        zone.setTextColor(if (overZone) Earth.INK else danger)
    }

    companion object {
        const val TICK_MS = 16L
        /** The band at each end of the strip where holding the finger scrolls it. */
        const val EDGE_DP = 56
        /** The fastest the strip scrolls, per tick: about ten thumbnails a second. */
        const val MAX_SPEED_DP = 20
        const val ZONE_H_DP = 48
        const val MARKER_DP = 6
        const val SETTLE_TICKS = 4
    }
}
