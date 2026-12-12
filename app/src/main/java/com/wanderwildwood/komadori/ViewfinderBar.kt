package com.wanderwildwood.komadori

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Insets
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import kotlin.math.min

internal fun Context.dpPx(v: Float): Int = (v * resources.displayMetrics.density + 0.5f).toInt()

internal const val AMBER = 0xFFFFC850.toInt()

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

    /** The bar's size at scale 1, in dp: width, height. */
    fun wantedDp(landscape: Boolean): Pair<Float, Float> =
        if (landscape) 116f to (LANDSCAPE_BASE_HEIGHT_DP + CHIPS * CHIP_PITCH_DP) else 300f to 140f

    /** Chips under the shutter row: Undo shot, Compare, Play. */
    const val CHIPS = 3

    /** Each chip is 32dp high with a 4dp gap above it (landscape stacks them). */
    const val CHIP_PITCH_DP = 36f

    /** Everything in the landscape column except the chips. */
    const val LANDSCAPE_BASE_HEIGHT_DP = 244f

    /**
     * Widths at scale 1 of the portrait chip row's three chips, in dp, estimated from
     * their labels at 12sp (about 6.5dp a letter) plus padding and margins. The row
     * must fit inside the bar's width less its padding.
     */
    fun portraitChipRowDp(): Float = listOf("Undo shot", "Compare (hold)", "Play")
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
 * The capture screen's control bar: last-frame thumbnail with its count and the word
 * Review, the shutter, Settings, and three chips (Undo shot, Compare, Play). Bottom of the
 * screen in portrait, down the right-hand edge in landscape; [layoutFor] switches it.
 */
class ViewfinderBar(
    ctx: Context,
    private val shutter: View,
    private val onReview: () -> Unit,
    private val onSettings: () -> Unit,
    private val undo: TextView,
    private val compare: TextView,
    private val play: TextView,
) : LinearLayout(ctx) {

    private val main = LinearLayout(ctx)
    private val chips = LinearLayout(ctx)
    private val thumbColumn = LinearLayout(ctx)
    private val thumbFrame = FrameLayout(ctx)
    private val thumbImage = ImageView(ctx)
    private val thumbEmpty = TextView(ctx)
    /** The frame count, as a badge on the thumbnail. */
    val counter = TextView(ctx)
    private val reviewLabel = TextView(ctx)
    private val settings = TextView(ctx)
    private val cells = List(3) { FrameLayout(ctx) }

    /** The views the first-run callouts point at. */
    val thumbTarget: View get() = thumbFrame
    val shutterTarget: View get() = shutter
    val settingsTarget: View get() = settings

    private var shownKey: String? = null
    private var gen = 0

    init {
        orientation = VERTICAL
        main.gravity = Gravity.CENTER
        chips.gravity = Gravity.CENTER

        thumbImage.scaleType = ImageView.ScaleType.CENTER_CROP
        thumbImage.visibility = View.GONE
        thumbEmpty.apply {
            text = ctx.getString(R.string.bar_no_frames)
            setTextColor(Color.argb(200, 255, 255, 255))
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(Color.argb(90, 0, 0, 0))
                setStroke(ctx.dpPx(1.5f), Color.argb(200, 255, 255, 255), ctx.dpPx(4f).toFloat(), ctx.dpPx(3f).toFloat())
                cornerRadius = ctx.dpPx(4f).toFloat()
            }
        }
        counter.apply {
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER
            text = "0"
            visibility = View.GONE
            background = GradientDrawable().apply {
                setColor(AMBER); cornerRadius = ctx.dpPx(9f).toFloat()
            }
        }
        thumbFrame.addView(thumbImage, FrameLayout.LayoutParams(-1, -1))
        thumbFrame.addView(thumbEmpty, FrameLayout.LayoutParams(-1, -1))
        thumbFrame.addView(counter, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.BOTTOM))

        reviewLabel.apply {
            text = ctx.getString(R.string.bar_review)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setShadowLayer(4f, 0f, 1f, Color.BLACK)
        }
        thumbColumn.orientation = VERTICAL
        thumbColumn.gravity = Gravity.CENTER_HORIZONTAL
        thumbColumn.addView(thumbFrame)
        thumbColumn.addView(reviewLabel)
        thumbColumn.setOnClickListener { onReview() }

        settings.apply {
            text = ctx.getString(R.string.bar_settings)
            gravity = Gravity.CENTER
            setOnClickListener { onSettings() }
        }
        for (c in listOf(settings, undo, compare, play)) styleChip(c, filled = c === settings)

        cells[0].addView(thumbColumn, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        cells[1].addView(shutter, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        cells[2].addView(settings, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        for (c in cells) main.addView(c)
        chips.addView(undo)
        chips.addView(compare)
        chips.addView(play)
        addView(main)
        addView(chips)
        layoutFor(false, 1f)
    }

    private fun styleChip(t: TextView, filled: Boolean) {
        t.isAllCaps = false
        t.setTextColor(Color.WHITE)
        t.gravity = Gravity.CENTER
        t.minHeight = 0; t.minimumHeight = 0; t.minWidth = 0; t.minimumWidth = 0
        t.setPadding(context.dpPx(6f), 0, context.dpPx(6f), 0)
        t.maxLines = 1
        t.background = GradientDrawable().apply {
            setColor(Color.argb(if (filled) 190 else 150, 30, 30, 30))
            setStroke(context.dpPx(1f), Color.argb(170, 255, 255, 255))
            cornerRadius = context.dpPx(16f).toFloat()
        }
    }

    /** Show the last frame (or the empty box) and the count. */
    fun showFrames(last: File?, count: Int) {
        counter.text = "$count"
        counter.visibility = if (count > 0) View.VISIBLE else View.GONE
        if (last == null || count == 0) {
            shownKey = null; gen++
            thumbImage.setImageDrawable(null)
            thumbImage.visibility = View.GONE
            thumbEmpty.visibility = View.VISIBLE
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
                    thumbEmpty.visibility = View.GONE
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
     * bar's side of the screen while its shade still reaches the edge
     * (ViewfinderLayout.Result.barPad).
     */
    fun layoutFor(landscape: Boolean, f: Float, clear: Insets = Insets.NONE) {
        val c = context
        fun px(v: Float) = c.dpPx(v * f)

        background = GradientDrawable(
            if (landscape) GradientDrawable.Orientation.LEFT_RIGHT else GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.TRANSPARENT, Color.argb(110, 0, 0, 0), Color.argb(170, 0, 0, 0)))
        setPadding(px(8f) + clear.left, px(8f) + clear.top, px(8f) + clear.right, px(8f) + clear.bottom)
        gravity = if (landscape) Gravity.CENTER_VERTICAL else Gravity.CENTER_HORIZONTAL

        main.orientation = if (landscape) VERTICAL else HORIZONTAL
        chips.orientation = if (landscape) VERTICAL else HORIZONTAL
        val mainLp = LayoutParams(if (landscape) -1 else -1, -2)
        main.layoutParams = mainLp
        chips.layoutParams = LayoutParams(-1, -2).apply { topMargin = px(6f) }

        for (cell in cells) {
            cell.layoutParams = if (landscape)
                LayoutParams(-1, -2).apply { topMargin = px(4f); bottomMargin = px(4f) }
            else LayoutParams(0, -2, 1f)
        }
        val thumb = px(56f)
        thumbFrame.layoutParams = LinearLayout.LayoutParams(thumb, thumb)
        thumbEmpty.textSize = 9f * f
        thumbEmpty.setPadding(px(2f), 0, px(2f), 0)
        counter.textSize = 12f * f
        counter.setPadding(px(6f), px(1f), px(6f), px(1f))
        reviewLabel.textSize = 12f * f
        reviewLabel.layoutParams = LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(2f) }

        shutter.layoutParams = FrameLayout.LayoutParams(px(76f), px(76f), Gravity.CENTER)

        settings.textSize = 14f * f
        settings.layoutParams = FrameLayout.LayoutParams(px(84f), px(44f), Gravity.CENTER)

        for (t in listOf(undo, compare, play)) {
            t.textSize = (if (landscape) 11f else 12f) * f
            t.layoutParams = LinearLayout.LayoutParams(if (landscape) -1 else -2, px(32f)).apply {
                if (landscape) topMargin = px(4f) else leftMargin = px(4f) ; rightMargin = if (landscape) 0 else px(4f)
            }
            t.setPadding(px(8f), 0, px(8f), 0)
        }
    }
}
