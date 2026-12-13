package com.wanderwildwood.komadori

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ReplacementSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The chevron of a link that is open: the same "›" the closed link ends in, turned a quarter
 * to point down. Drawn from the glyph itself, since the app's typeface has no downward one
 * and a borrowed one would not match its weight.
 */
internal class TurnedChevron : ReplacementSpan() {
    private val box = Rect()

    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int =
        paint.measureText(GLYPH.toString()).toInt() + 1

    override fun draw(
        canvas: Canvas, text: CharSequence?, start: Int, end: Int,
        x: Float, top: Int, y: Int, bottom: Int, paint: Paint,
    ) {
        val g = GLYPH.toString()
        paint.getTextBounds(g, 0, 1, box)
        val save = canvas.save()
        canvas.rotate(90f, x + box.exactCenterX(), y + box.exactCenterY())
        canvas.drawText(g, x, y.toFloat(), paint)
        canvas.restoreToCount(save)
    }

    companion object {
        const val GLYPH = '\u203A'
    }
}

/**
 * Review's own controls: the close mark and the film's length over the picture, the
 * transport line (Prev, Play, Next, Export), the labelled action row under it, the Timing
 * link on the label line, the bar that offers to undo a delete, and Undo and Redo at
 * the top with the line that says what the last of them did.
 *
 * Views only. What each button does is the capture screen's business, handed in as
 * [Host]; where each one sits is ReviewLayout's, so the fit can be tested. Text
 * labels throughout, no icons.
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
        fun timing()
        /** The delete the undo bar names. */
        fun undoDelete()
        /** The film's Undo and Redo: any edit, back or forward one step. */
        fun undo()
        fun redo()
    }

    private val density = ctx.resources.displayMetrics.density
    private fun dp(v: Float) = (v * density).toInt()

    /** A button: a surface with its edge (EarthViews), its words in [look]'s colour. */
    private fun pill(text: String, look: EarthViews.Look, onClick: () -> Unit) = TextView(ctx).apply {
        this.text = text
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        dress(look)
        isClickable = true
        setOnClickListener { onClick() }
    }

    private val prev = pill(ctx.getString(R.string.review_prev), EarthViews.Look.PLAIN) { host.step(-1) }
        .apply { setOnLongClickListener { host.jump(false); true } }
    private val next = pill(ctx.getString(R.string.review_next), EarthViews.Look.PLAIN) { host.step(1) }
        .apply { setOnLongClickListener { host.jump(true); true } }

    /** Play, and Pause while it runs, when it is moss: the one control that is on. */
    val play: TextView = pill(ctx.getString(R.string.review_play), EarthViews.Look.PLAIN) { host.playPause() }

    /** The action row's buttons, in ReviewActions.row order. Delete's words are clay: it takes a frame away. */
    private val actions: List<Pair<ReviewAction, TextView>> = ReviewActions.row.map { a ->
        a to pill(host.label(a), if (a == ReviewAction.DELETE) EarthViews.Look.CAUTION else EarthViews.Look.PLAIN) { host.act(a) }
    }

    /** What the transport line carries after Next: Export. */
    private val extras: List<Pair<ReviewAction, TextView>> = ReviewActions.transport.map { a ->
        a to pill(host.label(a), EarthViews.Look.PLAIN) { host.act(a) }
    }

    /** Transport first, then the actions: the order ReviewLayout's indices count in under the picture. */
    private val buttons: List<TextView> =
        listOf(prev, play, next) + extras.map { it.second } + actions.map { it.second }

    /**
     * The order in the side column: Prev, Play, Next on a line of their own, then the
     * frame's actions, and Export last. Three to a line there, Export after Next would
     * start the line that Delete is on.
     */
    private val sideButtons: List<TextView> =
        listOf(prev, play, next) + actions.map { it.second } + extras.map { it.second }

    /** The button lines. Rebuilt by [arrange]; empty until the screen has a size. */
    val view = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    /** Close, top-left over the picture. */
    val close: TextView = TextView(ctx).apply {
        text = ctx.getString(R.string.review_close_glyph)
        contentDescription = ctx.getString(R.string.close)
        textSize = 18f
        gravity = Gravity.CENTER
        dress()
        visibility = View.GONE
        setOnClickListener { host.close() }
    }

    /**
     * The film's name over "24fps · 4.2s", top-right over the picture. The name opens the
     * Film page (rename, sound, the other films): the capture screen sets what a tap does.
     */
    val summary: TextView = TextView(ctx).apply {
        textSize = 13f
        setTextColor(Earth.TEXT)
        gravity = Gravity.END
        background = EarthViews.pressable(ctx, EarthViews.Look.PLAIN, 6f)
        setPadding(dp(10f), dp(5f), dp(10f), dp(5f))
        minHeight = dp(44f)
        isClickable = true
        visibility = View.GONE
    }

    /**
     * "Timing ›", at the end of the label line: always there, whatever the line says. One
     * tap opens the panel and the next closes it, so the chevron points down while it is open.
     */
    val timing: TextView = TextView(ctx).apply {
        text = ctx.getString(R.string.review_timing)
        textSize = 13f
        gravity = Gravity.CENTER
        setTextColor(Earth.TEXT)
        background = EarthViews.ghost(ctx)
        setPadding(dp(12f), 0, dp(12f), 0)
        minHeight = dp(ReviewLayout.LABEL_LINE_DP)
        isClickable = true
        setOnClickListener { host.timing() }
    }

    /** Whether the link says the Timing panel is open. */
    var timingOpen = false
        private set

    /** Point the link's chevron down while the panel is open, and along the line again when it closes. */
    fun showTimingOpen(open: Boolean) {
        if (open == timingOpen) return
        timingOpen = open
        val words = ctx.getString(R.string.review_timing)
        val mark = words.lastIndexOf(TurnedChevron.GLYPH)
        timing.text = if (!open || mark < 0) words else SpannableString(words).apply {
            setSpan(TurnedChevron(), mark, mark + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        timing.contentDescription = if (open) ctx.getString(R.string.review_timing_close) else null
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

    /** The words of a button with nothing to do: quiet, and fainter still. */
    private val muted = (Earth.QUIET and 0x00FFFFFF) or (0x99 shl 24)

    private fun historyButton(label: Int, onClick: () -> Unit) =
        pill(ctx.getString(label), EarthViews.Look.PLAIN, onClick).apply {
            textSize = 14f
            setPadding(dp(14f), 0, dp(14f), 0)
            isEnabled = false
            setTextColor(muted)
        }

    /** Undo: the film's last edit, whatever it was. Lit only when there is one. */
    val undo: TextView = historyButton(R.string.review_undo) { host.undo() }

    /** Redo: the edit Undo last took back. Lit only when there is one. */
    val redo: TextView = historyButton(R.string.review_redo) { host.redo() }

    /** "Undone: moved frames 8–10 to after 14". Gone while there is nothing to say. */
    val historyLine: TextView = TextView(ctx).apply {
        textSize = 12f
        quiet()
        background = EarthViews.surface(ctx, radiusDp = 6f)
        setPadding(dp(8f), dp(3f), dp(8f), dp(3f))
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        visibility = View.GONE
    }

    /** Undo and Redo side by side, with the line under them: top of Review, after Close. */
    val history: LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(undo, LinearLayout.LayoutParams(-2, dp(44f)))
            addView(redo, LinearLayout.LayoutParams(-2, dp(44f)).apply { leftMargin = dp(ReviewLayout.GAP_DP) })
        }, LinearLayout.LayoutParams(-2, -2))
        addView(historyLine, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4f) })
    }

    /** Light what can be done, and say what the last Undo or Redo did ("" for nothing). */
    fun showHistory(canUndo: Boolean, canRedo: Boolean, line: String) {
        for ((b, on) in listOf(undo to canUndo, redo to canRedo)) {
            b.isEnabled = on
            b.setTextColor(if (on) Earth.TEXT else muted)
        }
        historyLine.text = line
        historyLine.visibility = if (line.isEmpty()) View.GONE else View.VISIBLE
    }

    /** Everything that fades back while playback runs; Play itself stays lit. */
    val dimmable: List<View> get() = buttons.filter { it !== play } + listOf(close, summary, timing)

    /** The row button for [a], for the harness and for nothing else. */
    fun button(a: ReviewAction): TextView? = (actions + extras).firstOrNull { it.first == a }?.second

    /** The labels on the lines, in order: what the screen offers at one tap. */
    fun labels(): List<String> = buttons.map { it.text.toString() }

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

    private var arranged: Triple<Pair<Int, Int>, Float, SafeInset>? = null

    /** Where the bar is and how its buttons are laid out, as last arranged. */
    var arrangement: ReviewLayout.Arrangement? = null
        private set

    /**
     * Lay the buttons out for a screen [widthPx] by [heightPx]: on lines under the
     * picture, or stacked in the side column, in what the camera hole ([inset]) leaves.
     * Cheap to call again; it only acts on a change. Null until there has been a size
     * to arrange for.
     */
    fun arrange(widthPx: Int, heightPx: Int, inset: SafeInset = SafeInset.ZERO): ReviewLayout.Arrangement? {
        val fontScale = ctx.resources.configuration.fontScale
        if (widthPx <= 0 || heightPx <= 0) return arrangement
        val key = Triple(widthPx to heightPx, fontScale, inset)
        if (key == arranged) return arrangement
        arranged = key
        val a = arrangementFor(widthPx / density, heightPx / density, fontScale, inset)
        arrangement = a
        val order = if (a.side) sideButtons else buttons
        for (i in 0 until view.childCount) (view.getChildAt(i) as? LinearLayout)?.removeAllViews()
        view.removeAllViews()
        for (cells in a.fit.rows) {
            val line = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            cells.forEachIndexed { k, cell ->
                val b = order[cell.index]
                b.setTextSize(TypedValue.COMPLEX_UNIT_SP, a.fit.textSp)
                line.addView(b, LinearLayout.LayoutParams(dp(cell.widthDp), dp(a.rowHeightDp)).apply {
                    if (k > 0) leftMargin = dp(ReviewLayout.GAP_DP)
                })
            }
            view.addView(line, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(ReviewLayout.GAP_DP) })
        }
        return a
    }

    /** The arrangement for a screen, with Play sized for the longer of its two words. */
    fun arrangementFor(
        widthDp: Float, heightDp: Float, fontScale: Float, inset: SafeInset = SafeInset.ZERO,
    ): ReviewLayout.Arrangement {
        val playWord = listOf(ctx.getString(R.string.review_play), ctx.getString(R.string.review_pause))
            .maxByOrNull { it.length } ?: ""
        fun b(v: TextView) =
            if (v === play) ReviewLayout.Button(playWord, PLAY_EXTRA_DP, PLAY_STRETCH)
            else ReviewLayout.Button(v.text.toString())
        val transport = listOf(prev, play, next)
        return ReviewLayout.arrange(widthDp, heightDp,
            bottom = listOf((transport + extras.map { it.second }).map(::b), actions.map { b(it.second) }),
            side = listOf(transport.map(::b), (actions + extras).map { b(it.second) }),
            fontScale = fontScale, inset = inset)
    }

    companion object {
        /** How long the undo bar stays up. */
        const val UNDO_MS = 6000L
        /** Play is this much wider than its word needs, and takes three shares of any spare width. */
        const val PLAY_EXTRA_DP = 24f
        const val PLAY_STRETCH = 3f
    }
}
