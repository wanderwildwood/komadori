package com.wanderwildwood.komadori

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Insets
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import kotlin.math.min

internal fun Context.dpPx(v: Float): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

/**
 * How big the control bar is allowed to be, as a pure function so a short screen
 * cannot push a control off the edge again (see commit 8ec9bd1: Undo shot was
 * below the screen on a phone on its side).
 *
 * Everything is in dp. The bar is a bottom bar in portrait and a right-hand column
 * in landscape; [scale] is the one factor applied to every size in it.
 */
object BarSizing {
    /** Below this a button is smaller than a fingertip; better to run off the edge. */
    const val MIN_SCALE = 0.6f

    /**
     * The bar's size at scale 1, in dp: width, height. The same whether the controls are
     * shown or hidden, so the shutter in it never moves when they are. The picture is the
     * whole screen underneath, whatever the bar's size.
     */
    fun wantedDp(landscape: Boolean): Pair<Float, Float> =
        if (landscape) 116f to (LANDSCAPE_BASE_HEIGHT_DP + CHIPS * CHIP_PITCH_DP) else 300f to 140f

    /** The row of chips the shown controls add: Play, Compare, Undo shot, Tools. */
    const val CHIPS = 4

    /** Each chip is 32dp high with a 4dp gap above it (landscape stacks them; upright they are one row, 40dp). */
    const val CHIP_PITCH_DP = 36f

    /** Everything in the landscape column except the chips: the Controls button, the shutter, Review. */
    const val LANDSCAPE_BASE_HEIGHT_DP = 244f

    /**
     * Widths at scale 1 of the portrait chip row's three chips, in dp, estimated from
     * their labels at 12sp (about 6.5dp a letter) plus padding and margins. The row
     * must fit inside the bar's width less its padding.
     */
    fun portraitChipRowDp(): Float = listOf("Play", "Compare", "Undo shot", "Tools")
        .sumOf { (it.length * 6.5 + 16 + 8).toDouble() }.toFloat()

    fun isLandscape(widthPx: Int, heightPx: Int) = widthPx > heightPx

    /**
     * The factor to build the bar at on a screen of this size. The bar may take the
     * whole length of the screen along its own edge, and at most 40 percent across.
     */
    fun scale(landscape: Boolean, screenWdp: Float, screenHdp: Float): Float {
        val (wantW, wantH) = wantedDp(landscape)
        val availW = if (landscape) screenWdp * 0.4f else screenWdp
        val availH = if (landscape) screenHdp else screenHdp * 0.4f
        return min(availW / wantW, availH / wantH).coerceIn(MIN_SCALE, 1f)
    }
}

/**
 * The capture screen's controls, floating over the edge of the picture, in two states.
 * There is no bar of ground behind them: the picture is the whole screen, and each control
 * stands on its own surface so it reads over any scene.
 *
 *  - Hidden (the default): a Controls button, the shutter, and the frame count as quiet
 *    words. Nothing else stands between the animator and the picture.
 *  - Shown: a row of chips (Play, Compare, Undo shot, Tools), then Hide, the shutter,
 *    and Review -- the last frame's thumbnail with the count.
 *
 * The group is the same size either way ([BarSizing]): upright the chips' row is kept,
 * empty, while the controls are hidden, so the shutter does not move when they change.
 * Bottom of the screen in portrait, down the right-hand edge in landscape; [layoutFor]
 * switches it.
 */
class ViewfinderBar(
    ctx: Context,
    private val shutter: View,
    private val onReview: () -> Unit,
    private val onTools: () -> Unit,
    private val undo: TextView,
    private val compare: TextView,
    private val play: TextView,
    private val onToggle: () -> Unit,
) : LinearLayout(ctx) {

    private val main = LinearLayout(ctx)
    private val chips = LinearLayout(ctx)
    private val tools = TextView(ctx)
    private val cells = List(3) { FrameLayout(ctx) }

    /** Controls (while hidden) or Hide (while shown): the one way between the two. */
    val toggle = TextView(ctx)

    /** The count as quiet words, while the controls are hidden. */
    private val countBox = LinearLayout(ctx)
    /** The frame count: the number in the quiet count, and on Review. */
    val counter = TextView(ctx)
    private val countWord = TextView(ctx)

    /** Review: the last frame's thumbnail, the count, the word. Shown with the controls. */
    private val review = LinearLayout(ctx)
    private val thumbFrame = FrameLayout(ctx)
    private val thumbImage = ImageView(ctx)
    /** Review's mark, in the box while there is no frame to show in it. */
    private val thumbMark = ImageView(ctx)
    private val reviewCount = TextView(ctx)
    private val reviewLabel = TextView(ctx)

    /** The views the first-run callouts point at. */
    val thumbTarget: View get() = review
    val shutterTarget: View get() = shutter
    val toolsTarget: View get() = tools
    val undoTarget: View get() = undo
    /** The quiet count, which the callouts point at while the controls are hidden. */
    val countTarget: View get() = countBox

    /** Whether the controls are shown. */
    var shown = false
        private set

    /** As [layoutFor] was last told. */
    private var onSide = false
    private var scale = 1f

    private var shownKey: String? = null
    private var gen = 0

    init {
        orientation = VERTICAL
        // No ground of its own: the bar floats over the picture's edge, and each control
        // carries its own surface so it reads over any scene.
        setBackgroundColor(android.graphics.Color.TRANSPARENT)
        main.gravity = Gravity.CENTER
        chips.gravity = Gravity.CENTER

        toggle.apply {
            gravity = Gravity.CENTER
            maxLines = 1
            dress()
            setOnClickListener { onToggle() }
        }

        counter.apply {
            text = "0"
            setTextColor(Earth.TEXT)
            typeface = EarthViews.face(ctx, 500)
            gravity = Gravity.END
        }
        countWord.apply {
            quiet()
            gravity = Gravity.END
        }
        countBox.orientation = VERTICAL
        countBox.gravity = Gravity.END or Gravity.CENTER_VERTICAL
        // Over the picture now, so the quiet words stand on a small surface of their own.
        countBox.background = EarthViews.surface(ctx, radiusDp = 8f)
        countBox.addView(counter, LayoutParams(-2, -2))
        countBox.addView(countWord, LayoutParams(-2, -2))

        thumbImage.scaleType = ImageView.ScaleType.CENTER_CROP
        thumbImage.visibility = View.GONE
        thumbFrame.background = EarthViews.surface(ctx, Earth.GROUND, Earth.EDGE, radiusDp = 4f)
        thumbFrame.clipToOutline = true
        thumbMark.setImageDrawable(IconLabel.drawable(ctx, Icons.REVIEW, Earth.QUIET))
        thumbMark.scaleType = ImageView.ScaleType.CENTER_INSIDE
        thumbFrame.addView(thumbMark, FrameLayout.LayoutParams(-1, -1))
        thumbFrame.addView(thumbImage, FrameLayout.LayoutParams(-1, -1))
        reviewCount.apply {
            text = "0"
            setTextColor(Earth.TEXT)
            typeface = EarthViews.face(ctx, 500)
        }
        reviewLabel.apply {
            text = ctx.getString(R.string.bar_review)
            quiet()
        }
        val reviewWords = LinearLayout(ctx).apply {
            orientation = VERTICAL
            addView(reviewCount, LayoutParams(-2, -2))
            addView(reviewLabel, LayoutParams(-2, -2))
        }
        review.apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = EarthViews.pressable(ctx, EarthViews.Look.PLAIN)
            isClickable = true
            setOnClickListener { onReview() }
            addView(thumbFrame)
            addView(reviewWords, LayoutParams(-2, -2))
        }

        tools.apply {
            text = ctx.getString(R.string.bar_tools)
            setOnClickListener { onTools() }
        }
        for (c in listOf(play, compare, undo, tools)) styleChip(c)

        cells[0].addView(toggle, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        cells[1].addView(shutter, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        cells[2].addView(countBox, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        cells[2].addView(review, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        for (c in cells) main.addView(c)
        for (c in listOf(play, compare, undo, tools)) chips.addView(c)
        addView(chips)
        addView(main)
        setShown(false)
        layoutFor(false, 1f)
    }

    companion object {
        /** The height of the cells above and below the shutter in the side column: Review's. */
        const val LANDSCAPE_CELL_DP = 64f
    }

    private fun styleChip(t: TextView) {
        t.dress()
        t.gravity = Gravity.CENTER
        t.minHeight = 0; t.minimumHeight = 0; t.minWidth = 0; t.minimumWidth = 0
        t.maxLines = 1
        t.includeFontPadding = false
    }

    /**
     * Show or hide the controls. Hidden keeps the chips' row in place but empty, so the bar
     * keeps its size; the count stands where Review is.
     */
    fun setShown(on: Boolean) {
        shown = on
        // Upright the empty row keeps its place, so the shutter does not move. In
        // the side column it takes no width, and kept there it pushed the shutter up
        // towards the top: gone, the shutter sits at the column's middle, under a thumb.
        chips.visibility = if (on) View.VISIBLE else if (onSide) View.GONE else View.INVISIBLE
        review.visibility = if (on) View.VISIBLE else View.GONE
        countBox.visibility = if (on) View.GONE else View.VISIBLE
        toggle.text = context.getString(if (on) R.string.bar_hide else R.string.bar_controls)
        toggle.contentDescription = context.getString(if (on) R.string.bar_hide_desc else R.string.bar_controls_desc)
        IconLabel.put(toggle, if (on) Icons.HIDE else Icons.CONTROLS, sizeDp = 18f * scale, gapDp = 6f * scale)
    }

    /** The count last shown, so only a change ticks. */
    private var shownCount: Int? = null

    /** Show the last frame (or an empty box) and the count. */
    fun showFrames(last: File?, count: Int) {
        counter.text = "$count"
        reviewCount.text = "$count"
        // A frame taken: the number arrives with a small tick, wherever it is showing.
        val was = shownCount
        shownCount = count
        if (was != null && count == was + 1) { Motion.tick(counter); Motion.tick(reviewCount) }
        countWord.text = resources.getQuantityString(R.plurals.bar_frames_word, count)
        review.contentDescription = resources.getQuantityString(R.plurals.bar_review_desc, count, count)
        if (last == null || count == 0) {
            shownKey = null; gen++
            thumbImage.setImageDrawable(null)
            thumbImage.visibility = View.GONE
            thumbMark.visibility = View.VISIBLE
            return
        }
        val key = "${last.absolutePath}|${last.lastModified()}|${last.length()}"
        if (key == shownKey) return
        shownKey = key
        val mine = ++gen
        Thread {
            val bmp = decodeThumb(last)
            post {
                if (mine == gen && bmp != null) {
                    thumbImage.setImageBitmap(bmp)
                    thumbImage.visibility = View.VISIBLE
                    thumbMark.visibility = View.GONE
                }
            }
        }.start()
    }

    private fun decodeThumb(f: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, bounds)
        var s = 1
        while (bounds.outWidth / (s * 2) >= 200 && bounds.outHeight / (s * 2) >= 200) s *= 2
        return BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inSampleSize = s })
    }

    /**
     * Lay the bar out for this orientation at this scale (see [BarSizing]). [clear] is
     * extra padding, in pixels, that keeps the controls out of a camera hole on the
     * bar's side of the screen while its ground still reaches the edge
     * (ViewfinderLayout.Result.barPad).
     */
    fun layoutFor(landscape: Boolean, f: Float, clear: Insets = Insets.NONE) {
        val c = context
        fun px(v: Float) = c.dpPx(v * f)
        onSide = landscape
        scale = f

        setPadding(px(8f) + clear.left, px(8f) + clear.top, px(8f) + clear.right, px(8f) + clear.bottom)
        gravity = if (landscape) Gravity.CENTER_VERTICAL else Gravity.CENTER_HORIZONTAL

        // Upright the chips sit over the shutter's row, under the picture; on its side the
        // column carries them under the shutter.
        // Only when it changes: taking a view out mid-touch would cancel a held Compare.
        if ((getChildAt(0) === main) != landscape) {
            removeAllViews()
            if (landscape) { addView(main); addView(chips) } else { addView(chips); addView(main) }
        }

        main.orientation = if (landscape) VERTICAL else HORIZONTAL
        chips.orientation = if (landscape) VERTICAL else HORIZONTAL
        main.layoutParams = LayoutParams(-1, -2)
        chips.layoutParams = LayoutParams(-1, -2).apply {
            if (landscape) topMargin = px(6f) else bottomMargin = px(8f)
        }

        for ((i, cell) in cells.withIndex()) {
            // On its side the cells above and below the shutter are the same height, so
            // the shutter is the column's centre whatever stands in them (Controls is
            // shorter than Review or the count).
            cell.layoutParams = if (landscape)
                LayoutParams(-1, if (i == 1) -2 else px(LANDSCAPE_CELL_DP)).apply { topMargin = px(4f); bottomMargin = px(4f) }
            else LayoutParams(0, -2, 1f)
        }

        toggle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f * f)
        toggle.setPadding(px(10f), 0, px(10f), 0)
        toggle.minWidth = px(88f)
        toggle.layoutParams = FrameLayout.LayoutParams(-2, px(48f), Gravity.CENTER)

        shutter.layoutParams = FrameLayout.LayoutParams(px(76f), px(76f), Gravity.CENTER)

        counter.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f * f)
        countWord.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f * f)
        countBox.setPadding(px(8f), px(4f), px(8f), px(4f))
        countBox.layoutParams = FrameLayout.LayoutParams(px(96f), -2,
            if (landscape) Gravity.CENTER else Gravity.CENTER_VERTICAL or Gravity.END)
        for (t in listOf(counter, countWord)) t.gravity = if (landscape) Gravity.CENTER else Gravity.END
        countBox.gravity = if (landscape) Gravity.CENTER else Gravity.END or Gravity.CENTER_VERTICAL

        review.setPadding(px(6f), px(6f), px(6f), px(6f))
        review.layoutParams = FrameLayout.LayoutParams(px(96f), px(64f), Gravity.CENTER)
        thumbFrame.layoutParams = LinearLayout.LayoutParams(px(36f), px(48f)).apply { rightMargin = px(8f) }
        thumbMark.setPadding(px(8f), 0, px(8f), 0)
        reviewCount.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f * f)
        reviewLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f * f)

        setShown(shown)

        // Each chip's icon: beside its word down the side column, where a chip is wide and
        // low; over it along the bottom, where four share the width and "Undo shot" has no
        // room beside an icon on a narrow phone.
        val chipList = listOf(play, compare, undo, tools)
        val chipIcons = listOf(if (play.isSelected) Icons.STOP else Icons.PLAY,
            Icons.COMPARE, Icons.UNDO_SHOT, Icons.TOOLS)
        chipList.forEachIndexed { i, t ->
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f * f)
            t.setPadding(px(4f), 0, px(4f), 0)
            if (landscape) IconLabel.put(t, chipIcons[i], IconLabel.Place.BESIDE, sizeDp = 15f * f, gapDp = 5f * f)
            else IconLabel.put(t, chipIcons[i], IconLabel.Place.OVER, sizeDp = 15f * f, gapDp = 1f * f)
            t.layoutParams = if (landscape)
                LinearLayout.LayoutParams(-1, px(32f)).apply { topMargin = px(4f) }
            else LinearLayout.LayoutParams(0, px(40f), 1f).apply { if (i > 0) leftMargin = px(8f) }
        }
    }
}
