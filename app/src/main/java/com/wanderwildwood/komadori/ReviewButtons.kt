package com.wanderwildwood.komadori

import android.content.Context
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextUtils
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.widget.TextView

/**
 * The colours Review, Timing and the Frames view add to the Earth palette, and the
 * pairs among them that have to be told apart on an E Ink panel, which shows lightness
 * only. The same bars as [Earth.PAIRS], measured the same way; ReviewLookTest holds
 * every line.
 */
object ReviewLook {

    /** A frame's block on Timing's ruler: a warm grey between the edge and the quiet words. */
    const val RULER_BLOCK = 0xFF8A8174.toInt()

    /** A button that is the one way on from where you are (Done): the words' colour as a fill, ink on it. */
    const val LIGHT = Earth.TEXT

    val PAIRS: List<Earth.Need> = listOf(
        Earth.Need("a ruler block against the ground", RULER_BLOCK, Earth.GROUND, Earth.STATE_MIN),
        Earth.Need("the current frame's block against the others", Earth.TEXT, RULER_BLOCK, Earth.STATE_MIN),
        Earth.Need("a title card's hollow block against a frame's", Earth.GROUND, RULER_BLOCK, Earth.STATE_MIN),
        Earth.Need("a beat that is held against one that is not", Earth.TEXT, Earth.GROUND, Earth.STATE_MIN),
        Earth.Need("an empty beat's edge against the ground", Earth.QUIET, Earth.GROUND, Earth.STATE_MIN),
        Earth.Need("words on a light button", Earth.INK, LIGHT, Earth.TEXT_MIN),
        Earth.Need("a light button against the ground", LIGHT, Earth.GROUND, Earth.STATE_MIN),
        Earth.Need("a picked frame's edge against the ground", Earth.MOSS, Earth.GROUND, Earth.STATE_MIN),
        Earth.Need("a picked frame's number chip against a plain one", Earth.TEXT, Earth.INK, Earth.STATE_MIN),
        Earth.Need("the number on a picked frame's chip", Earth.INK, Earth.TEXT, Earth.TEXT_MIN),
        Earth.Need("the number on a plain chip", Earth.TEXT, Earth.INK, Earth.TEXT_MIN),
        Earth.Need("the check on a picked frame", Earth.INK, Earth.MOSS, Earth.TEXT_MIN),
        Earth.Need("the place marker against the ground", Earth.CLAY, Earth.GROUND, Earth.STATE_MIN),
        Earth.Need("the current frame's edge in the Frames view", Tint.CURRENT, Earth.GROUND, Earth.STATE_MIN),
    )
}

/**
 * Every button Review, Timing and the Frames view put on screen is made here, so that
 * they are one family and can be changed in one place: a word, and the icon from the
 * fine-line set ([Icons]) that goes with it.
 *
 * Where the icon goes is decided after layout, when the button's size is known
 * ([ReviewLayout.iconFit]): over the word where the button is tall enough, before it
 * where it is only wide enough (Timing, whose name has its rate under it), and not at
 * all where neither fits. The word is always there.
 */
internal object ReviewButtons {

    /** How a button looks: [EarthViews.Look]'s four, and [LIGHT] for the one way on. */
    enum class Look { PLAIN, ON, MAIN, CAUTION, LIGHT }

    private fun earth(look: Look): EarthViews.Look = when (look) {
        Look.PLAIN, Look.LIGHT -> EarthViews.Look.PLAIN
        Look.ON -> EarthViews.Look.ON
        Look.MAIN -> EarthViews.Look.MAIN
        Look.CAUTION -> EarthViews.Look.CAUTION
    }

    /** The words' colour for [look]. */
    fun ink(look: Look): Int = if (look == Look.LIGHT) Earth.INK else EarthViews.ink(earth(look))

    private fun surface(ctx: Context, look: Look): Drawable =
        if (look != Look.LIGHT) EarthViews.pressable(ctx, earth(look))
        else android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), EarthViews.surface(ctx, Earth.QUIET, Earth.QUIET))
            addState(intArrayOf(), EarthViews.surface(ctx, ReviewLook.LIGHT, ReviewLook.LIGHT))
        }

    /**
     * A button.
     *
     * @param label its word, shown with the icon -- or alone, where the icon does not fit
     * @param icon the icon that goes with the word, or null for none; it is drawn in the
     *   words' colour
     * @param iconOnly with an icon, show only that and say [label] to a screen reader
     *   (Close, where the mock has no word)
     * @param says what a screen reader says, when it is not the label itself
     * @param padHDp the room either side of the words, inside the button
     */
    fun make(
        ctx: Context, label: String, icon: Icons? = null, look: Look = Look.PLAIN,
        iconOnly: Boolean = false, says: String? = null, padHDp: Float = 0f, onClick: () -> Unit,
    ): TextView = Button(ctx).apply {
        gravity = Gravity.CENTER
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        isAllCaps = false
        isClickable = true
        includeFontPadding = false
        val pad = ctx.dpPx(padHDp)
        setPaddingRelative(pad, 0, pad, 0)
        tag = Dress(icon, iconOnly, look, pad)
        if (icon != null && iconOnly) contentDescription = says ?: label
        else {
            text = label
            if (says != null) contentDescription = says
        }
        look(this, look)
        // Where the icon goes depends on the size the button is given, so it is settled
        // once that is known, and again whenever it changes. Idempotent: it touches the
        // button only when the answer is different, so the layout it asks for settles.
        if (icon != null && !iconOnly) addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ -> place(v as TextView) }
        setOnClickListener { onClick() }
    }

    /**
     * A button never lines up with its neighbours by its words' baseline.
     *
     * A horizontal LinearLayout does that by default, and it moved Timing down: its name
     * over its rate is two lines, so its first baseline sits higher than a one-line
     * button's, and the line pushed it down by the difference to make the baselines
     * meet. The line grew past the 48dp the arrangement gave it, and Timing's foot was
     * cut off at the bottom of the button window on the 320x533 Kompakt (uitest "row:
     * no button is clipped"). An icon over some words and beside others would do the
     * same. With no baseline, a button sits where its line's gravity puts it.
     */
    private class Button(ctx: Context) : TextView(ctx) {
        override fun getBaseline(): Int = -1
    }

    /** What a button was made with, kept on it so [look] and [place] can dress it again. */
    private class Dress(val icon: Icons?, val iconOnly: Boolean, var look: Look, val padH: Int) {
        /** The icon as drawn, made once and tinted as the words are. */
        var drawn: Drawable? = null
        /** What [place] last did, so that it acts only on a change. */
        var placed: List<Int>? = null
        /** The size and words [place] last worked from. */
        var key: String? = null
    }

    /** Dress [b] as [look]: its surface, its words' colour, its icon in that colour. */
    fun look(b: TextView, look: Look) {
        val d = (b.tag as? Dress) ?: Dress(null, false, look, b.paddingStart).also { b.tag = it }
        d.look = look
        val ctx = b.context
        val ink = if (b.isEnabled) ink(look) else MUTED
        b.setTextColor(ink)
        b.stateListAnimator = null
        b.elevation = 0f
        val drawn = drawn(b, d)
        if (drawn != null && d.iconOnly) {
            // The icon alone, in the middle of the surface.
            val size = ctx.dpPx(ReviewLayout.ICON_DP)
            b.background = LayerDrawable(arrayOf(surface(ctx, look), drawn)).apply {
                setLayerGravity(1, Gravity.CENTER)
                setLayerSize(1, size, size)
            }
        } else {
            b.background = surface(ctx, look)
            place(b)
        }
    }

    /** [b]'s icon, made once, in the colour its words are now. */
    private fun drawn(b: TextView, d: Dress): Drawable? {
        val icon = d.icon ?: return null
        val made = d.drawn ?: runCatching { b.context.getDrawable(icon.res)?.mutate() }.getOrNull()
        d.drawn = made
        made?.setTint(if (b.isEnabled) ink(d.look) else MUTED)
        return made
    }

    /** Change [b]'s icon to [icon] (Play becoming Stop), wherever it stood. */
    fun icon(b: TextView, icon: Icons) {
        val d = b.tag as? Dress ?: return
        if (d.icon == icon) return
        val now = Dress(icon, d.iconOnly, d.look, d.padH)
        b.tag = now
        look(b, now.look)
    }

    /** The icon [b] was given, whether or not it has room to show it now. */
    fun iconOf(b: TextView): Icons? = (b.tag as? Dress)?.icon

    /** Where [b]'s icon is drawn now: over its words, before them, or not at all. */
    fun iconAt(b: TextView): ReviewLayout.IconAt = when {
        b.compoundDrawablesRelative[1] != null -> ReviewLayout.IconAt.OVER
        b.compoundDrawablesRelative[0] != null -> ReviewLayout.IconAt.BESIDE
        (b.tag as? Dress)?.iconOnly == true && iconOf(b) != null -> ReviewLayout.IconAt.OVER
        else -> ReviewLayout.IconAt.NONE
    }

    /**
     * Put [b]'s icon where its size has room for it ([ReviewLayout.iconFit]), and hold
     * the icon and the words together in the middle of the button.
     */
    private fun place(b: TextView) {
        val d = b.tag as? Dress ?: return
        if (d.iconOnly) return
        val drawn = drawn(b, d)
        val w = b.width
        val h = b.height
        val density = b.resources.displayMetrics.density
        val text: CharSequence = b.text ?: ""
        val laidOut = w > 0 && h > 0
        // Asked on every layout pass; the words and the size decide, so nothing else is worked out again.
        val key = "$w,$h,${b.textSize},${b.maxLines},${drawn != null}|$text"
        if (laidOut && key == d.key) return
        if (laidOut) d.key = key
        // The words as the button would wrap them with nothing beside them.
        val textH = if (!laidOut || drawn == null) 0 else
            StaticLayout.Builder.obtain(text, 0, text.length, b.paint, (w - 2 * d.padH).coerceAtLeast(1))
                .setIncludePad(false).setMaxLines(b.maxLines.coerceAtLeast(1))
                .setEllipsize(TextUtils.TruncateAt.END).build().height
        val fit = when {
            drawn == null -> ReviewLayout.IconFit(ReviewLayout.IconAt.NONE, 0f)
            // Not laid out yet: over the words, which is where most of them go.
            !laidOut -> ReviewLayout.IconFit(ReviewLayout.IconAt.OVER, ReviewLayout.ICON_DP)
            else -> ReviewLayout.iconFit((w - 2 * d.padH) / density, h / density,
                widest(text, b) / density, textH / density)
        }
        val size = (fit.sizeDp * density).toInt()
        val gapOver = (ReviewLayout.ICON_GAP_OVER_DP * density).toInt()
        val gapBeside = (ReviewLayout.ICON_GAP_BESIDE_DP * density).toInt()
        val wordsW = kotlin.math.ceil(widest(text, b)).toInt() + 1
        val state = when (fit.at) {
            ReviewLayout.IconAt.OVER -> listOf(1, size, ((h - size - gapOver - textH) / 2).coerceAtLeast(0))
            ReviewLayout.IconAt.BESIDE -> listOf(2, size, ((w - size - gapBeside - wordsW) / 2).coerceAtLeast(d.padH))
            ReviewLayout.IconAt.NONE -> listOf(0, 0, 0)
        }
        if (state == d.placed) return
        d.placed = state
        when (fit.at) {
            ReviewLayout.IconAt.OVER -> {
                drawn!!.setBounds(0, 0, size, size)
                b.setCompoundDrawablesRelative(null, drawn, null, null)
                b.compoundDrawablePadding = gapOver
                b.gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
                b.setPaddingRelative(d.padH, state[2], d.padH, 0)
            }
            ReviewLayout.IconAt.BESIDE -> {
                drawn!!.setBounds(0, 0, size, size)
                b.setCompoundDrawablesRelative(drawn, null, null, null)
                b.compoundDrawablePadding = gapBeside
                b.gravity = Gravity.START or Gravity.CENTER_VERTICAL
                b.setPaddingRelative(state[2], 0, 0, 0)
            }
            ReviewLayout.IconAt.NONE -> {
                b.setCompoundDrawablesRelative(null, null, null, null)
                b.gravity = Gravity.CENTER
                b.setPaddingRelative(d.padH, 0, d.padH, 0)
            }
        }
    }

    /** The widest line of [text] as [b] draws it, its smaller second line included. */
    private fun widest(text: CharSequence, b: TextView): Float {
        var widest = 0f
        var from = 0
        while (from <= text.length) {
            val to = text.indexOf('\n', from).let { if (it < 0) text.length else it }
            widest = maxOf(widest, android.text.Layout.getDesiredWidth(text, from, to, b.paint))
            from = to + 1
        }
        return widest
    }

    /** The look [b] has now. */
    fun lookOf(b: TextView): Look = (b.tag as? Dress)?.look ?: Look.PLAIN

    /**
     * [b]'s words, with a quiet second line under them: "Timing" over "12 fps". The
     * second line is smaller and stands back, so the button still reads as its name.
     */
    fun words(b: TextView, label: String, sub: String?) {
        val look = lookOf(b)
        b.text = if (sub.isNullOrEmpty()) label else SpannableString("$label\n$sub").apply {
            setSpan(AbsoluteSizeSpan(SUB_SP, true), label.length + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (look == Look.PLAIN) setSpan(ForegroundColorSpan(Earth.QUIET), label.length + 1, length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        // A second line can move the icon from over the words to beside them.
        place(b)
    }

    /** [b]'s word changed ("Play" to "Stop"): the icon is placed for the new one. */
    fun label(b: TextView, label: String) {
        b.text = label
        place(b)
    }

    /** A button with nothing to do: its words fainter, and no press. */
    fun enable(b: TextView, on: Boolean) {
        b.isEnabled = on
        b.setTextColor(if (on) ink(lookOf(b)) else MUTED)
        (b.tag as? Dress)?.let { drawn(b, it) }
    }

    /** The words of a button with nothing to do: quiet, and fainter still. */
    val MUTED = (Earth.QUIET and 0x00FFFFFF) or (0x99 shl 24)

    const val SUB_SP = 11
}
