package com.wanderwildwood.komadori

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Timing, as something to touch: the film's rate as a few chips, the frame's hold as
 * beats to tap, the film's length said in frames, beats and seconds as it changes, and
 * under that a ruler of the whole film, a block to a frame, as wide as it is held.
 *
 * It stands in Review's bar in place of the buttons, so the picture and the strip stay
 * where they are. [head] is its top line: Timing, lit, which a tap closes again, and
 * Play, so a rate can be judged without leaving. [view] is what scrolls under it.
 *
 * Views only: every number comes from [Host] and every change goes back through it,
 * so a hold set here is the same edit, in the film's history, as a hold set anywhere
 * else. The arithmetic is TimingModel's, where it is tested.
 */
internal class TimingPanel(private val ctx: Context, private val host: Host) {

    interface Host {
        fun fps(): Int
        /** Only the rate: a film that is not playing stays still, one that is plays on at the new speed. */
        fun setFps(v: Int)
        /** Every rate the app allows, for "other…". */
        fun allRates(): List<Int>
        fun frames(): Int
        /** One hold a frame, in the film's order. */
        fun holds(): List<Int>
        fun isCard(index: Int): Boolean
        fun current(): Int
        /** The frames a tap on a beat sets: the frame on screen, or the marked range, or all. */
        fun scope(): IntRange?
        fun setHold(v: Int)
        fun goTo(index: Int)
        fun playing(): Boolean
        fun playPause()
        /** Timing, tapped again. */
        fun close()
        /** Timing's other rows (how Play runs, what a hold applies to, the marks), built by the capture screen. */
        fun extra(rebuild: () -> Unit): List<View>
    }

    // Read each time: a display size change is handled in place, and what is built
    // after it must come out at the new density, not the one this was made at.
    private val density: Float get() = ctx.resources.displayMetrics.density
    private fun dp(v: Float) = (v * density).toInt()

    private fun caption() = TextView(ctx).apply {
        textSize = 12f
        quiet()
        setPadding(0, dp(8f), 0, dp(4f))
    }

    /** Timing, lit: the button that opened the panel, and closes it. */
    val back: TextView = ReviewButtons.make(ctx, ctx.getString(R.string.review_timing), icon = Icons.TIMING,
        look = ReviewButtons.Look.ON, says = ctx.getString(R.string.review_timing_close)) { host.close() }
        .apply { textSize = 13f; typeface = EarthViews.face(ctx, 700) }

    /** Play, and Stop while the film runs: the same control as Review's, here so a rate can be judged in place. */
    val play: TextView = ReviewButtons.make(ctx, ctx.getString(R.string.review_play), icon = Icons.PLAY) { host.playPause() }
        .apply { textSize = 13f }

    /** The panel's top line, which does not scroll. */
    val head: LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(ReviewLayout.GAP_DP), 0, 0)
        addView(back, LinearLayout.LayoutParams(dp(100f), dp(ReviewLayout.ROW_H_DP)))
        addView(TextView(ctx).apply {
            text = ctx.getString(R.string.timing_back_hint)
            textSize = 12f
            quiet()
            maxLines = 2
            setPadding(dp(10f), 0, dp(8f), 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        addView(play, LinearLayout.LayoutParams(dp(72f), dp(ReviewLayout.ROW_H_DP)))
    }

    private val rateRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
    private val otherRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
    private val otherScroll = HorizontalScrollView(ctx).apply {
        isHorizontalScrollBarEnabled = false
        visibility = View.GONE
        addView(otherRow)
    }
    private var otherOpen = false

    /** The rate chips as they stand, left to right, for the harness. */
    var rateChips: List<TextView> = emptyList()
        private set

    /** "other…", at the end of the rates. */
    var other: TextView? = null
        private set

    /** Every rate, shown by "other…". */
    var otherChips: List<TextView> = emptyList()
        private set

    private val holdCaption = caption()
    private val beatRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val beatScroll = HorizontalScrollView(ctx).apply {
        isHorizontalScrollBarEnabled = false
        addView(beatRow)
    }

    /** The beat squares, the first the first beat, for the harness. */
    var beats: List<View> = emptyList()
        private set

    /** How many of [beats] are filled. */
    var beatsHeld = 0
        private set

    /** The + after the squares: one beat longer. */
    val longer: TextView = ReviewButtons.make(ctx, ctx.getString(R.string.timing_longer), icon = null,
        says = ctx.getString(R.string.timing_longer_desc)) {
        host.setHold(TimingModel.longer(TimingModel.shared(host.holds(), host.scope())))
        refresh()
    }.apply { textSize = 18f }

    /** "24 frames · 31 beats · 2.6s", as it stands now. */
    val line: TextView = TextView(ctx).apply {
        textSize = 14f
        quiet()
        setPadding(0, dp(10f), 0, dp(6f))
    }

    /** The whole film, a block to a frame. */
    val ruler = RulerView(ctx)
    private val rulerScroll = HorizontalScrollView(ctx).apply {
        isHorizontalScrollBarEnabled = true
        isScrollbarFadingEnabled = false
        addView(ruler, android.widget.FrameLayout.LayoutParams(-2, -2))
        addOnLayoutChangeListener { _, l, _, r, _, ol, _, or_, _ ->
            if (r - l != or_ - ol) post { layRuler(center = true) }
        }
    }

    private val extraBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
    private var extraOpen = false

    /** "More timing ›": how Play runs, what a hold applies to, the marks. */
    val more: TextView = TextView(ctx).apply {
        text = ctx.getString(R.string.timing_more)
        textSize = 13f
        quiet()
        gravity = Gravity.CENTER_VERTICAL
        background = EarthViews.ghost(ctx)
        minHeight = dp(ReviewLayout.ROW_H_DP)
        setPadding(dp(2f), 0, dp(8f), 0)
        isClickable = true
        setOnClickListener { extraOpen = !extraOpen; refresh() }
    }

    /** Everything under the top line. The bar scrolls it when the window is short. */
    val view: LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(2f), 0, dp(2f), dp(8f))
        addView(caption().apply {
            text = ctx.getString(R.string.timing_rate_caption)
            setPadding(0, dp(2f), 0, dp(3f))
        })
        addView(rateRow, LinearLayout.LayoutParams(-1, dp(ReviewLayout.ROW_H_DP)))
        addView(otherScroll, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(ReviewLayout.GAP_DP) })
        addView(holdCaption)
        addView(beatScroll, LinearLayout.LayoutParams(-1, dp(ReviewLayout.ROW_H_DP)))
        addView(line)
        addView(rulerScroll, LinearLayout.LayoutParams(-1, -2))
        addView(caption().apply {
            text = ctx.getString(R.string.timing_ruler_caption)
            setPadding(0, dp(4f), 0, dp(2f))
        })
        addView(more, LinearLayout.LayoutParams(-1, -2))
        addView(extraBox, LinearLayout.LayoutParams(-1, -2))
    }

    private fun rateChip(v: Int, chosen: Boolean, wide: Boolean) =
        ReviewButtons.make(ctx, "$v", icon = null,
            look = if (chosen) ReviewButtons.Look.ON else ReviewButtons.Look.PLAIN,
            says = ctx.getString(R.string.timing_rate_desc, v)) {
            host.setFps(v)
            refresh()
        }.apply {
            textSize = 17f
            typeface = EarthViews.face(ctx, if (chosen) 700 else 500)
            isSelected = chosen
            if (wide) setPadding(dp(16f), 0, dp(16f), 0)
        }

    /**
     * Read everything again and show it. Rebuilt after every change rather than
     * toggled in place, so what is lit is read back out of the film: a chip that lit
     * itself would claim a setting took when it did not.
     */
    fun refresh() {
        val fps = host.fps()
        rateRow.removeAllViews()
        val chips = TimingModel.rates(fps).map { v -> rateChip(v, v == fps, wide = false) }
        chips.forEachIndexed { i, c ->
            rateRow.addView(c, LinearLayout.LayoutParams(0, -1, 1f).apply { if (i > 0) leftMargin = dp(ReviewLayout.GAP_DP) })
        }
        rateChips = chips
        val o = TextView(ctx).apply {
            text = ctx.getString(R.string.timing_other)
            textSize = 12f
            quiet()
            gravity = Gravity.CENTER
            maxLines = 1
            background = EarthViews.ghost(ctx)
            isClickable = true
            isSelected = otherOpen
            setOnClickListener { otherOpen = !otherOpen; refresh() }
        }
        rateRow.addView(o, LinearLayout.LayoutParams(0, -1, 1.4f).apply { leftMargin = dp(ReviewLayout.GAP_DP) })
        other = o

        otherRow.removeAllViews()
        otherChips = if (!otherOpen) emptyList() else host.allRates().map { v -> rateChip(v, v == fps, wide = true) }
        otherChips.forEachIndexed { i, c ->
            otherRow.addView(c, LinearLayout.LayoutParams(-2, dp(ReviewLayout.ROW_H_DP)).apply {
                if (i > 0) leftMargin = dp(ReviewLayout.GAP_DP)
            })
        }
        otherScroll.visibility = if (otherOpen) View.VISIBLE else View.GONE

        layExtras()
        extraBox.visibility = if (extraOpen) View.VISIBLE else View.GONE
        more.text = ctx.getString(if (extraOpen) R.string.timing_more_open else R.string.timing_more)

        showFrame()
        layRuler(center = true)
    }

    /** The frame the extra rows were built on: they name it ("Mark in at 12"). */
    private var extrasAt = -1

    private fun layExtras() {
        extraBox.removeAllViews()
        if (extraOpen) for (v in host.extra { refresh() }) extraBox.addView(v)
        extrasAt = host.current()
    }

    /** The scope's frames as words: "Frame 12", "Frames 4–9". */
    private fun scopeWords(scope: IntRange?): String = when {
        scope == null -> ctx.getString(R.string.timing_no_frames)
        scope.first == scope.last -> ctx.getString(R.string.timing_scope_frame, scope.first + 1)
        else -> ctx.getString(R.string.timing_scope_frames, scope.first + 1, scope.last + 1)
    }

    private var shownScope: IntRange? = null
    private var shownHold: Int? = -1
    private var shownPlaying: Boolean? = null
    private var shownTiming = 0

    /**
     * The frame on screen changed, or the film started or stopped: the hold's squares,
     * the ruler's mark and Play's word, and nothing that has to be rebuilt. Cheap
     * enough to run on every frame of playback.
     */
    fun showFrame() {
        val holds = host.holds()
        val scope = host.scope()
        val hold = TimingModel.shared(holds, scope)
        if (scope != shownScope || hold != shownHold || beats.isEmpty()) {
            shownScope = scope
            shownHold = hold
            holdCaption.text = when {
                scope == null -> ctx.getString(R.string.timing_no_frames)
                hold == null -> ctx.getString(R.string.timing_hold_mixed, scopeWords(scope))
                else -> ctx.resources.getQuantityString(
                    if (scope.first == scope.last) R.plurals.timing_hold_one else R.plurals.timing_hold_many,
                    hold, scopeWords(scope), hold)
            }
            layBeats(hold)
        }
        val n = host.frames()
        // The ruler is the holds drawn: an Undo, or a hold set from the More menu,
        // changes them without coming through here, so it is laid again when they do.
        val timing = 31 * holds.hashCode() + n
        if (timing != shownTiming) {
            shownTiming = timing
            if (ruler.model != null) layRuler(center = false)
        }
        val total = TimingModel.beats(holds, n)
        val length = Length.of(total, host.fps())
        val words = ctx.getString(R.string.timing_line,
            ctx.resources.getQuantityString(R.plurals.timing_frames, n, n),
            ctx.resources.getQuantityString(R.plurals.timing_beats, total.toInt(), total.toInt()), length)
        if (line.text.toString() != words) line.text = SpannableString(words).apply {
            val at = words.lastIndexOf(length)
            if (at >= 0) setSpan(ForegroundColorSpan(Earth.TEXT), at, at + length.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (ruler.current != host.current()) {
            ruler.current = host.current()
            ruler.invalidate()
            if (host.playing()) centerRuler()
        }
        // The extra rows name the frame they were built on, and the strip stays live
        // under the panel: scrubbed to another frame, "Mark in at 12" put the mark on
        // the frame now shown. Rebuilt when the frame has changed, but not on every
        // frame of playback; the stop comes back through here and catches up.
        if (extraOpen && !host.playing() && host.current() != extrasAt) layExtras()
        val playing = host.playing()
        if (playing != shownPlaying) {
            shownPlaying = playing
            ReviewButtons.icon(play, if (playing) Icons.STOP else Icons.PLAY)
            ReviewButtons.label(play, ctx.getString(if (playing) R.string.review_stop else R.string.review_play))
            ReviewButtons.look(play, if (playing) ReviewButtons.Look.ON else ReviewButtons.Look.PLAIN)
        }
    }

    private fun layBeats(hold: Int?) {
        beatRow.removeAllViews()
        val count = TimingModel.squares(hold)
        val held = hold ?: 0
        val made = ArrayList<View>(count)
        for (k in 1..count) {
            val on = k <= held
            val square = View(ctx).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(6f).toFloat()
                    if (on) setColor(Earth.TEXT)
                    else { setColor(android.graphics.Color.TRANSPARENT); setStroke(dp(1.5f).coerceAtLeast(2), Earth.QUIET) }
                }
            }
            // The square is what is seen; what is touched is the whole cell around it.
            val cell = android.widget.FrameLayout(ctx).apply {
                isClickable = true
                isSelected = on
                contentDescription = ctx.resources.getQuantityString(R.plurals.timing_beat_desc, k, k)
                addView(square, android.widget.FrameLayout.LayoutParams(dp(BEAT_DP), dp(BEAT_DP), Gravity.CENTER))
                setOnClickListener { host.setHold(k); refresh() }
            }
            beatRow.addView(cell, LinearLayout.LayoutParams(dp(BEAT_CELL_DP), dp(ReviewLayout.ROW_H_DP)))
            made.add(cell)
        }
        (longer.parent as? android.view.ViewGroup)?.removeView(longer)
        beatRow.addView(longer, LinearLayout.LayoutParams(dp(LONGER_DP), dp(ReviewLayout.ROW_H_DP)).apply { leftMargin = dp(4f) })
        beats = made
        beatsHeld = held.coerceAtMost(count)
    }

    private fun layRuler(center: Boolean) {
        val room = rulerScroll.width
        if (room <= 0) return
        val n = host.frames()
        ruler.set(TimingModel.ruler(host.holds(), n, room / density), host.current(), BooleanArray(n) { host.isCard(it) })
        if (center) rulerScroll.post { centerRuler() }
    }

    private fun centerRuler() {
        val r = ruler.model ?: return
        rulerScroll.scrollTo((TimingModel.scrollTo(r, ruler.current, rulerScroll.width / density) * density).toInt(), 0)
    }

    /**
     * The ruler: one block a frame, as wide as its hold. The frame on screen is the
     * light block with the gold edge, standing a little taller; a title card is hollow.
     * Only the blocks in view are drawn, so a film of thousands costs what a screenful
     * does. A tap on a block goes to its frame.
     */
    inner class RulerView(ctx: Context) : View(ctx) {
        var model: TimingModel.Ruler? = null
            private set
        var current = -1
        private var cards = BooleanArray(0)

        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val box = RectF()
        private val clip = android.graphics.Rect()

        fun set(r: TimingModel.Ruler, current: Int, cards: BooleanArray) {
            val resized = model?.widthDp != r.widthDp
            model = r
            this.current = current
            this.cards = cards
            if (resized) requestLayout()
            invalidate()
        }

        /** Whether [index]'s block is drawn hollow, as a title card. */
        fun isCard(index: Int) = cards.getOrElse(index) { false }

        override fun onMeasure(widthSpec: Int, heightSpec: Int) {
            setMeasuredDimension(((model?.widthDp ?: 0f) * density).toInt().coerceAtLeast(1), dp(RULER_DP))
        }

        override fun onDraw(canvas: Canvas) {
            val r = model ?: return
            if (!canvas.getClipBounds(clip)) return
            val radius = dp(2f).toFloat()
            val proud = dp(PROUD_DP).toFloat()
            val line = dp(1.5f).coerceAtLeast(2).toFloat()
            // The blocks stand in the middle of a strip a finger's height tall.
            val top = (height - dp(RULER_BLOCK_DP)) / 2f
            val bottom = height - top
            for (i in TimingModel.visible(r, clip.left / density, clip.right / density)) {
                val b = r.blocks[i]
                val on = i == current
                val card = isCard(i)
                box.set(b.leftDp * density, top + (if (on) 0f else proud), b.rightDp * density, bottom - (if (on) 0f else proud))
                when {
                    card -> {
                        // Hollow: the ground shows through, inside an edge.
                        edge.color = if (on) Earth.TEXT else ReviewLook.RULER_BLOCK
                        edge.strokeWidth = if (on) line * 2 else line
                        val half = edge.strokeWidth / 2f
                        box.inset(half, half)
                        canvas.drawRoundRect(box, radius, radius, edge)
                    }
                    else -> {
                        fill.color = if (on) Earth.TEXT else ReviewLook.RULER_BLOCK
                        canvas.drawRoundRect(box, radius, radius, fill)
                    }
                }
                if (on) {
                    // Gold round the frame on screen, as on the strip. The lightness is
                    // what an E Ink panel shows; the gold is for every other screen.
                    edge.color = Tint.CURRENT
                    edge.strokeWidth = line
                    box.set(b.leftDp * density + line / 2, top + line / 2, b.rightDp * density - line / 2, bottom - line / 2)
                    canvas.drawRoundRect(box, radius, radius, edge)
                }
            }
        }

        private var downX = 0f

        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.x; return true }
                MotionEvent.ACTION_UP -> {
                    // A drag that came back up here was the scroller's, and it took the gesture.
                    if (kotlin.math.abs(e.x - downX) < dp(12f)) tapAt(e.x)
                    return true
                }
            }
            return super.onTouchEvent(e)
        }

        /** A tap at [xPx] along the ruler: go to the frame whose block is there. */
        fun tapAt(xPx: Float) {
            val r = model ?: return
            val i = TimingModel.blockAt(r, xPx / density) ?: return
            performClick()
            host.goTo(i)
            refresh()
        }

        /** The middle of [index]'s block, in pixels along the ruler, for the harness. */
        fun centerOf(index: Int): Float? =
            model?.blocks?.getOrNull(index)?.let { (it.leftDp + it.widthDp / 2f) * density }
    }

    companion object {
        /** A beat's square, and the cell that takes its tap. */
        const val BEAT_DP = 36f
        const val BEAT_CELL_DP = 48f
        /** The + after the squares. Five cells, its margin and this are the Kompakt's line exactly. */
        const val LONGER_DP = 52f
        /**
         * The ruler's height to a finger, the blocks' height inside it, and how much
         * shorter the blocks that are not the current one stand, top and bottom.
         */
        const val RULER_DP = 48f
        const val RULER_BLOCK_DP = 36f
        const val PROUD_DP = 4f
    }
}
