package com.wanderwildwood.komadori

import android.content.Context
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.text.SpannableString
import android.text.Spanned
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
 * they are one family and can be changed in one place: a label, and an icon above it
 * when there is one.
 *
 * There is no icon yet: every caller passes null. The drawings are being made apart
 * from this, and when they land an id is handed in where the null is now -- nothing
 * else about the callers changes.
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
     * @param label its word, shown under the icon -- or alone, while there is no icon
     * @param icon a drawable's id, or null for none; it is tinted to the words' colour
     * @param iconOnly with an icon, show only that and say [label] to a screen reader
     *   (Close, Undo, Redo, where the mock has no word)
     * @param says what a screen reader says, when it is not the label itself
     */
    fun make(
        ctx: Context, label: String, icon: Int? = null, look: Look = Look.PLAIN,
        iconOnly: Boolean = false, says: String? = null, onClick: () -> Unit,
    ): TextView = TextView(ctx).apply {
        gravity = Gravity.CENTER
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        isAllCaps = false
        isClickable = true
        includeFontPadding = false
        tag = Dress(icon, iconOnly, look)
        if (icon != null && iconOnly) contentDescription = says ?: label
        else {
            text = label
            if (says != null) contentDescription = says
        }
        look(this, look)
        setOnClickListener { onClick() }
    }

    /** What a button was made with, kept on it so [look] can dress it again. */
    private class Dress(val icon: Int?, val iconOnly: Boolean, var look: Look)

    /** Dress [b] as [look]: its surface, its words' colour, its icon in that colour. */
    fun look(b: TextView, look: Look) {
        val d = (b.tag as? Dress) ?: Dress(null, false, look)
        d.look = look
        val ctx = b.context
        val ink = ink(look)
        b.setTextColor(ink)
        b.stateListAnimator = null
        b.elevation = 0f
        val drawn = d.icon?.let { runCatching { ctx.getDrawable(it)?.mutate() }.getOrNull() }?.apply { setTint(ink) }
        val size = ctx.dpPx(ICON_DP)
        when {
            drawn == null -> {
                b.background = surface(ctx, look)
                b.setCompoundDrawablesRelative(null, null, null, null)
            }
            d.iconOnly -> {
                // The icon alone, in the middle of the surface.
                b.background = LayerDrawable(arrayOf(surface(ctx, look), drawn)).apply {
                    setLayerGravity(1, Gravity.CENTER)
                    setLayerSize(1, size, size)
                }
                b.setCompoundDrawablesRelative(null, null, null, null)
            }
            else -> {
                b.background = surface(ctx, look)
                drawn.setBounds(0, 0, size, size)
                b.setCompoundDrawablesRelative(null, drawn, null, null)
                b.compoundDrawablePadding = ctx.dpPx(2f)
                // An icon and a word are held together in the middle rather than
                // spread to the button's top and bottom edges.
                b.gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
                b.addOnLayoutChangeListener { v, _, t, _, bottom, _, _, _, _ ->
                    val tv = v as TextView
                    val content = size + tv.compoundDrawablePadding + tv.lineHeight * tv.lineCount.coerceAtLeast(1)
                    val pad = ((bottom - t - content) / 2).coerceAtLeast(0)
                    if (tv.paddingTop != pad) tv.setPadding(tv.paddingLeft, pad, tv.paddingRight, 0)
                }
            }
        }
    }

    /** The look [b] has now. */
    fun lookOf(b: TextView): Look = (b.tag as? Dress)?.look ?: Look.PLAIN

    /**
     * [b]'s words, with a quiet second line under them: "Timing" over "12 fps". The
     * second line is smaller and stands back, so the button still reads as its name.
     */
    fun words(b: TextView, label: String, sub: String?) {
        if (sub.isNullOrEmpty()) { b.text = label; return }
        val look = lookOf(b)
        b.text = SpannableString("$label\n$sub").apply {
            setSpan(AbsoluteSizeSpan(SUB_SP, true), label.length + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (look == Look.PLAIN) setSpan(ForegroundColorSpan(Earth.QUIET), label.length + 1, length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    /** A button with nothing to do: its words fainter, and no press. */
    fun enable(b: TextView, on: Boolean) {
        b.isEnabled = on
        b.setTextColor(if (on) ink(lookOf(b)) else MUTED)
        b.compoundDrawablesRelative.forEach { it?.setTint(if (on) ink(lookOf(b)) else MUTED) }
    }

    /** The words of a button with nothing to do: quiet, and fainter still. */
    val MUTED = (Earth.QUIET and 0x00FFFFFF) or (0x99 shl 24)

    const val ICON_DP = 22f
    const val SUB_SP = 11
}
