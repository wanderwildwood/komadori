package com.wanderwildwood.komadori

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.widget.TextView

/**
 * Views dressed in the Earth palette ([Earth]) and the app's typeface.
 *
 * The typeface reaches every TextView and Button through the theme (themes.xml); what is
 * here is for the few places the theme cannot reach -- text drawn straight onto a canvas --
 * and for the surfaces a view built in code is given. One place, so a shade or a corner is
 * changed once.
 */
internal object EarthViews {

    /** How a control looks: a plain surface, switched on (moss), the main action (clay), or a caution. */
    enum class Look { PLAIN, ON, MAIN, CAUTION }

    private val faces = HashMap<Int, Typeface>()

    /**
     * Zen Kaku Gothic New at [weight] (400, 500 or 700), for a [Paint]. Falls back to the
     * platform's sans if the font cannot be read, rather than drawing nothing.
     */
    fun face(ctx: Context, weight: Int = 400): Typeface = faces.getOrPut(weight) {
        runCatching { Typeface.create(ctx.resources.getFont(R.font.zen_kaku_gothic_new), weight, false) }
            .getOrElse { Typeface.create(Typeface.SANS_SERIF, weight, false) }
    }

    /** A rounded panel: [fill] with a [edgeDp] edge of [edge]. */
    fun surface(
        ctx: Context, fill: Int = Earth.SURFACE, edge: Int = Earth.EDGE,
        radiusDp: Float = 8f, edgeDp: Float = 1f,
    ): GradientDrawable = GradientDrawable().apply {
        setColor(fill)
        if (edgeDp > 0f) setStroke(ctx.dpPx(edgeDp).coerceAtLeast(1), edge)
        cornerRadius = ctx.dpPx(radiusDp).toFloat()
    }

    /** The fill and edge for [look]. */
    fun colours(look: Look): Pair<Int, Int> = when (look) {
        Look.PLAIN, Look.CAUTION -> Earth.SURFACE to Earth.EDGE
        Look.ON -> Earth.MOSS to Earth.MOSS
        Look.MAIN -> Earth.CLAY to Earth.CLAY_EDGE
    }

    /** The words' colour for [look]. */
    fun ink(look: Look): Int = when (look) {
        Look.PLAIN -> Earth.TEXT
        Look.CAUTION -> Earth.CLAY_EDGE
        Look.ON, Look.MAIN -> Earth.INK
    }

    /** [look]'s surface, taking the edge's shade while pressed. No ripple: a ripple is a smear of redraws on E Ink. */
    fun pressable(ctx: Context, look: Look, radiusDp: Float = 8f): Drawable {
        val (fill, edge) = colours(look)
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed),
                surface(ctx, if (look == Look.PLAIN || look == Look.CAUTION) Earth.EDGE else edge, edge, radiusDp))
            addState(intArrayOf(), surface(ctx, fill, edge, radiusDp))
        }
    }

    /**
     * An entry in a menu or a list: no surface of its own, the edge's shade while pressed.
     * Replaces the platform's list selector, which drew a bright blue-grey flash.
     */
    fun ghost(ctx: Context, radiusDp: Float = 6f): Drawable = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), surface(ctx, Earth.EDGE, Earth.EDGE, radiusDp, 0f))
        addState(intArrayOf(), android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
    }
}

/** Dress this as a control of [look]: its surface, its words' colour, sentence case, no raised shadow. */
internal fun TextView.dress(look: EarthViews.Look = EarthViews.Look.PLAIN, radiusDp: Float = 8f) {
    background = EarthViews.pressable(context, look, radiusDp)
    setTextColor(EarthViews.ink(look))
    isAllCaps = false
    stateListAnimator = null
    elevation = 0f
}

/** Words that stand back: a unit, a hint, a value beside its name. */
internal fun TextView.quiet() = setTextColor(Earth.QUIET)

/** Set this paint's text in the app's typeface. */
internal fun Paint.earthFace(ctx: Context, weight: Int = 400) { typeface = EarthViews.face(ctx, weight) }
