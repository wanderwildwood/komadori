package com.wanderwildwood.komadori

import android.content.Context
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ScrollView
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Review's own controls: the header (Close, the film's name over its length, Undo and
 * Redo), the transport line (Prev, Play, Next), the two labelled groups under it
 * ("Frame 12": Reshoot, Insert, Move, Delete; "Film": Timing, Frames, Export, More),
 * the bar that offers to undo a delete, and the line that says what the last Undo or
 * Redo did.
 *
 * Views only. What each button does is the capture screen's business, handed in as
 * [Host]; where each one sits is ReviewLayout's, so the fit can be tested. Every
 * button is made by [ReviewButtons], which places its icon over or beside its word.
 */
class ReviewControls(private val ctx: Context, private val host: Host) {

    interface Host {
        fun step(by: Int)
        /** Prev or Next held down: all the way to that end of the film. */
        fun jump(toEnd: Boolean)
        fun playPause()
        fun act(a: ReviewAction)
        fun label(a: ReviewAction): String
        fun close()
        /** The delete the undo bar names. */
        fun undoDelete()
        /** The film's Undo and Redo: any edit, back or forward one step. */
        fun undo()
        fun redo()
    }

    // Read each time: a display size change is handled in place, and what is built
    // after it must come out at the new density, not the one this was made at.
    private val density: Float get() = ctx.resources.displayMetrics.density
    private fun dp(v: Float) = (v * density).toInt()

    private fun pill(
        text: String, icon: Icons?, look: ReviewButtons.Look = ReviewButtons.Look.PLAIN, onClick: () -> Unit,
    ) = ReviewButtons.make(ctx, text, icon = icon, look = look, onClick = onClick)

    private val prev = pill(ctx.getString(R.string.review_prev), Icons.PREV) { host.step(-1) }
        .apply { setOnLongClickListener { host.jump(false); true } }
    private val next = pill(ctx.getString(R.string.review_next), Icons.NEXT) { host.step(1) }
        .apply { setOnLongClickListener { host.jump(true); true } }

    /** Play, and Stop while it runs, when it is moss: the one control that is on. */
    val play: TextView = pill(ctx.getString(R.string.review_play), Icons.PLAY) { host.playPause() }
        .apply { typeface = EarthViews.face(ctx, 700) }

    /** Play reads Stop, with Stop's icon, in moss, while the film runs. */
    fun showPlaying(on: Boolean) {
        ReviewButtons.icon(play, if (on) Icons.STOP else Icons.PLAY)
        ReviewButtons.label(play, ctx.getString(if (on) R.string.review_stop else R.string.review_play))
        ReviewButtons.look(play, if (on) ReviewButtons.Look.ON else ReviewButtons.Look.PLAIN)
    }

    private fun actionButton(a: ReviewAction) =
        a to pill(host.label(a), iconFor(a),
            if (a == ReviewAction.DELETE) ReviewButtons.Look.CAUTION else ReviewButtons.Look.PLAIN) { host.act(a) }

    /** The frame's group, in ReviewActions.frame order. Delete's words are clay: it takes a frame away. */
    private val frameGroup: List<Pair<ReviewAction, TextView>> = ReviewActions.frame.map(::actionButton)

    /** The film's group, in ReviewActions.film order. */
    private val filmGroup: List<Pair<ReviewAction, TextView>> = ReviewActions.film.map(::actionButton)

    /** Buttons left off the screen while they have nothing to do: Cuts, until a cut is kept. */
    private val hidden = mutableSetOf(ReviewAction.KEPT_CUTS)

    /** The film's group as it is on the screen. */
    private val shownFilm get() = filmGroup.filter { it.first !in hidden }

    private val transport = listOf(prev, play, next)

    /** Transport, the frame's group, the film's: the order ReviewLayout's indices count in. */
    private val buttons: List<TextView> get() = transport + frameGroup.map { it.second } + shownFilm.map { it.second }

    /** Whether Cuts is in the film's group now, for the harness to read. */
    val cutsShown get() = ReviewAction.KEPT_CUTS !in hidden

    /**
     * Cuts is on the screen only while the film has a kept cut or a released picture, so the bar is as it
     * always was until there is something to bring back. True when that changed, and
     * the buttons need laying out again ([arrange] does it on its next call).
     */
    fun showCuts(shown: Boolean): Boolean {
        val changed = if (shown) hidden.remove(ReviewAction.KEPT_CUTS) else hidden.add(ReviewAction.KEPT_CUTS)
        if (changed) arranged = null
        return changed
    }

    private fun groupLabel() = TextView(ctx).apply {
        textSize = 12f
        quiet()
        typeface = EarthViews.face(ctx, 500)
        gravity = Gravity.BOTTOM
        maxLines = 1
        setPadding(dp(2f), 0, 0, dp(1f))
    }

    /** "Frame 12", above the frame's group: which frame Reshoot, Insert, Move and Delete would act on. */
    val frameLabel: TextView = groupLabel()

    /** "Film", above the film's group. */
    val filmLabel: TextView = groupLabel().apply { text = ctx.getString(R.string.review_group_film) }

    /** Say which frame the frame's group acts on. */
    fun showFrame(number: Int) {
        val words = ctx.getString(R.string.review_group_frame, number)
        if (frameLabel.text.toString() != words) frameLabel.text = words
    }

    private var shownRate = -1

    /** The film's rate, under Timing's name on its button: "12 fps". */
    fun showRate(fps: Int) {
        if (fps == shownRate) return
        shownRate = fps
        val b = button(ReviewAction.TIMING) ?: return
        ReviewButtons.words(b, host.label(ReviewAction.TIMING), ctx.getString(R.string.review_timing_rate, fps))
    }

    private val column = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    /**
     * The lines of buttons with their labels, in a window that scrolls only on a
     * screen too short for them. Rebuilt by [arrange]; empty until the screen has a size.
     */
    val view: ScrollView = ScrollView(ctx).apply {
        isVerticalScrollBarEnabled = true
        isScrollbarFadingEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(column, android.widget.FrameLayout.LayoutParams(-1, -2))
    }

    /** Close: first on the header line. */
    val close: TextView = ReviewButtons.make(ctx, ctx.getString(R.string.close), icon = Icons.CLOSE,
        iconOnly = true) { host.close() }

    /**
     * The film's name over "24 frames · 2.0s", on the header line. A tap opens the Film
     * page (rename, sound, the other films): the capture screen sets what a tap does.
     */
    val summary: TextView = TextView(ctx).apply {
        textSize = 15f
        setTextColor(Earth.TEXT)
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        background = EarthViews.ghost(ctx)
        setPadding(dp(8f), 0, dp(6f), 0)
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
        isClickable = true
    }

    /** The name in the words' colour and weight; the count and length under it, smaller and quiet. */
    fun showSummary(name: String, under: String, says: String) {
        // Asked for on every frame of playback, and almost never different.
        if (summary.text.toString() == "$name\n$under") return
        summary.text = SpannableString("$name\n$under").apply {
            setSpan(AbsoluteSizeSpan(12, true), name.length + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(Earth.QUIET), name.length + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        summary.contentDescription = says
    }

    private val undoText = TextView(ctx).apply {
        textSize = 14f
        setTextColor(Earth.TEXT)
        maxLines = 2
    }

    /** "Frame 12 deleted · Undo". Shown for a few seconds after a delete. */
    val undoBar = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = EarthViews.surface(ctx)
        setPadding(dp(12f), 0, dp(4f), 0)
        visibility = View.GONE
        // Swallow a tap beside the button rather than let it through to the picture.
        isClickable = true
        addView(undoText, LinearLayout.LayoutParams(0, -2, 1f))
        addView(TextView(ctx).apply {
            text = ctx.getString(R.string.review_undo)
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Earth.TEXT)
            typeface = EarthViews.face(ctx, 500)
            background = EarthViews.ghost(ctx)
            setPadding(dp(16f), 0, dp(16f), 0)
            isClickable = true
            setOnClickListener { hideUndo(); host.undoDelete() }
        }, LinearLayout.LayoutParams(-2, dp(ReviewLayout.ROW_H_DP)))
    }

    private val expireUndo = Runnable { undoBar.visibility = View.GONE }

    private fun historyButton(label: Int, icon: Icons, onClick: () -> Unit) =
        ReviewButtons.make(ctx, ctx.getString(label), icon = icon, padHDp = 10f, onClick = onClick).apply {
            textSize = 13f
            ReviewButtons.enable(this, false)
        }

    /** Undo: the film's last edit, whatever it was. Lit only when there is one. */
    val undo: TextView = historyButton(R.string.review_undo, Icons.UNDO) { host.undo() }

    /** Redo: the edit Undo last took back. Lit only when there is one. */
    val redo: TextView = historyButton(R.string.review_redo, Icons.REDO) { host.redo() }

    /**
     * "Undone: moved frames 8–10 to after 14". Gone while there is nothing to say. It
     * sits with the status line, over the picture's foot.
     */
    val historyLine: TextView = TextView(ctx).apply {
        textSize = 12f
        quiet()
        background = EarthViews.surface(ctx, radiusDp = 6f)
        setPadding(dp(8f), dp(3f), dp(8f), dp(3f))
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        visibility = View.GONE
    }

    /**
     * The header: Close, the film's name with its length under it, Undo and Redo. At
     * the top of the side column, or along the top of the screen above the picture.
     */
    val header: LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isBaselineAligned = false
        visibility = View.GONE
        // Its own ground, and its own taps: above the picture it lies over the viewfinder.
        setBackgroundColor(Earth.GROUND)
        isClickable = true
        val h = dp(HEADER_BUTTON_DP)
        addView(close, LinearLayout.LayoutParams(h, h))
        addView(summary, LinearLayout.LayoutParams(0, h, 1f).apply { leftMargin = dp(4f) })
        addView(undo, LinearLayout.LayoutParams(-2, h).apply { leftMargin = dp(4f) })
        addView(redo, LinearLayout.LayoutParams(-2, h).apply { leftMargin = dp(4f) })
    }

    /** Light what can be done, and say what the last Undo or Redo did ("" for nothing). */
    fun showHistory(canUndo: Boolean, canRedo: Boolean, line: String) {
        ReviewButtons.enable(undo, canUndo)
        ReviewButtons.enable(redo, canRedo)
        historyLine.text = line
        historyLine.visibility = if (line.isEmpty()) View.GONE else View.VISIBLE
    }

    /** Everything that fades back while playback runs; Play itself stays lit. */
    val dimmable: List<View> get() = buttons.filter { it !== play } + listOf(close, summary, frameLabel, filmLabel)

    /** The button for [a], for the harness and for nothing else. */
    fun button(a: ReviewAction): TextView? = (frameGroup + filmGroup).firstOrNull { it.first == a }?.second

    /** The labels on the lines, in order: what the screen offers at one tap. A button's second line is not its name. */
    fun labels(): List<String> = buttons.map { it.text.toString().substringBefore('\n') }

    /** The lines as they are laid out now: each line's buttons, left to right. */
    fun lines(): List<List<TextView>> = (0 until column.childCount).mapNotNull { column.getChildAt(it) as? LinearLayout }
        .map { line -> (0 until line.childCount).mapNotNull { line.getChildAt(it) as? TextView } }

    fun showUndo(text: String) {
        undoText.text = text
        undoBar.visibility = View.VISIBLE
        undoBar.removeCallbacks(expireUndo)
        undoBar.postDelayed(expireUndo, UNDO_MS)
    }

    fun hideUndo() {
        undoBar.removeCallbacks(expireUndo)
        undoBar.visibility = View.GONE
    }

    val undoShowing get() = undoBar.visibility == View.VISIBLE

    // The density is part of what was arranged for: a display size change leaves the
    // screen's pixels and the font scale as they were, yet the same pixels are then
    // a different number of dp, and an arrangement kept from before would no longer fit.
    private var arranged: List<Any>? = null

    /** Where everything is and how the buttons are laid out, as last arranged. */
    var arrangement: ReviewLayout.Arrangement? = null
        private set

    /**
     * Lay the buttons out for a screen [widthPx] by [heightPx]: in the bar under the
     * picture, or in the side column, in what the camera hole ([inset]) leaves. Cheap
     * to call again; it only acts on a change. Null until there has been a size to
     * arrange for.
     */
    fun arrange(widthPx: Int, heightPx: Int, inset: SafeInset = SafeInset.ZERO): ReviewLayout.Arrangement? {
        val fontScale = ctx.resources.configuration.fontScale
        if (widthPx <= 0 || heightPx <= 0) return arrangement
        val d = density
        val key = listOf(widthPx, heightPx, fontScale, d, inset)
        if (key == arranged) return arrangement
        arranged = key
        val a = arrangementFor(widthPx / d, heightPx / d, fontScale, inset)
        arrangement = a
        for (i in 0 until column.childCount) (column.getChildAt(i) as? LinearLayout)?.removeAllViews()
        column.removeAllViews()
        var group = 0
        a.fit.rows.forEachIndexed { r, cells ->
            val g = a.fit.groupOf.getOrElse(r) { 0 }
            // A group's label goes above its first line: "Frame 12", then "Film".
            if (g != group) {
                group = g
                val label = if (g == 1) frameLabel else filmLabel
                (label.parent as? android.view.ViewGroup)?.removeView(label)
                column.addView(label, LinearLayout.LayoutParams(-1, dp(ReviewLayout.GROUP_LABEL_DP)))
            }
            val height = if (g == 0) a.transportHeightDp else a.rowHeightDp
            // Not lined up by baseline: that moved a two-line Timing down out of its line
            // (ReviewButtons.Button says how). The buttons opt out themselves too.
            val line = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
            cells.forEachIndexed { k, cell ->
                val b = buttons[cell.index]
                // The transport is read from across the table, Play most of all.
                val sp = a.fit.textSp + (if (b === play) 2f else if (g == 0) 0f else -1f)
                b.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp.coerceAtLeast(ReviewLayout.MIN_SP))
                line.addView(b, LinearLayout.LayoutParams(dp(cell.widthDp), dp(height)).apply {
                    if (k > 0) leftMargin = dp(ReviewLayout.GAP_DP)
                })
            }
            column.addView(line, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(ReviewLayout.GAP_DP) })
        }
        view.isVerticalScrollBarEnabled = a.scrolls
        return a
    }

    /** The groups as ReviewLayout takes them, with Play sized for the longer of its two words. */
    fun groups(): List<List<ReviewLayout.Button>> {
        val playWord = listOf(ctx.getString(R.string.review_play), ctx.getString(R.string.review_stop))
            .maxByOrNull { it.length } ?: ""
        fun b(v: TextView) =
            if (v === play) ReviewLayout.Button(playWord, PLAY_EXTRA_DP, PLAY_STRETCH)
            else ReviewLayout.Button(v.text.toString().substringBefore('\n'))
        return listOf(transport.map(::b), frameGroup.map { b(it.second) }, shownFilm.map { b(it.second) })
    }

    /** The arrangement for a screen. */
    fun arrangementFor(
        widthDp: Float, heightDp: Float, fontScale: Float, inset: SafeInset = SafeInset.ZERO,
    ): ReviewLayout.Arrangement = ReviewLayout.arrange(widthDp, heightDp, groups(), fontScale, inset)

    companion object {
        /** The icon that goes with each action that has a button of its own. */
        fun iconFor(a: ReviewAction): Icons? = when (a) {
            ReviewAction.RESHOOT -> Icons.RESHOOT
            ReviewAction.INSERT -> Icons.INSERT
            ReviewAction.MOVE -> Icons.MOVE
            ReviewAction.CUT_BACK -> Icons.CUT_BACK
            ReviewAction.DELETE -> Icons.DELETE
            ReviewAction.TIMING -> Icons.TIMING
            ReviewAction.FRAMES -> Icons.FRAMES
            ReviewAction.EXPORT -> Icons.EXPORT
            ReviewAction.KEPT_CUTS -> Icons.CUTS
            ReviewAction.MORE -> Icons.MORE
            else -> null
        }

        /** How long the undo bar stays up. */
        const val UNDO_MS = 6000L
        /** Play is this much wider than its word needs, and takes three shares of any spare width. */
        const val PLAY_EXTRA_DP = 24f
        const val PLAY_STRETCH = 3f
        /** Close, Undo and Redo on the header line: a fingertip high, which is the line's whole height. */
        const val HEADER_BUTTON_DP = 48f
    }
}
