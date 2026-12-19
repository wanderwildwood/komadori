package com.wanderwildwood.komadori

import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * Sizes made at creation, carried across a font size or display size change handled
 * in place (fontScale and density in the manifest's configChanges).
 *
 * Recreated, the activity lost what was open: Review, a page, a half-made edit. Kept,
 * every text size and every dp worked out when a view was built stays at the old scale,
 * because a TextView holds its size in pixels and a padding or a layout size is pixels
 * too. So the views on screen are walked once, and each size is moved by the change.
 * What is laid out again from dp afterwards (Review's arrangement, the strip) is worked
 * out fresh anyway and simply overwrites what was moved here.
 */
internal object ConfigScale {

    /** The two numbers every size here was worked out from. */
    data class Metrics(val density: Float, val scaledDensity: Float)

    /**
     * What a text size in [unit] is multiplied by. A size in sp follows the font scale and
     * the density, one in dp the density alone. One in plain pixels was worked out from
     * dp in this app's code, so it follows the density as well.
     */
    fun textFactor(unit: Int, was: Metrics, now: Metrics): Float = when (unit) {
        TypedValue.COMPLEX_UNIT_SP -> now.scaledDensity / was.scaledDensity
        else -> now.density / was.density
    }

    /**
     * A pixel size moved by [factor]. Zero and the negative sizes stay as they are: a
     * layout's MATCH_PARENT and WRAP_CONTENT are negative, and a zero is a weight's.
     */
    fun scaled(px: Int, factor: Float): Int = if (px <= 0 || factor == 1f) px else (px * factor).roundToInt()

    /** A margin moved by [factor]: a margin may be negative on purpose, and moves with the rest. */
    fun signed(px: Int, factor: Float): Int = if (factor == 1f) px else (px * factor).roundToInt()

    /** [px] pixels written in [unit], at [now]'s scale. */
    fun inUnit(px: Float, unit: Int, now: Metrics): Float = when (unit) {
        TypedValue.COMPLEX_UNIT_SP -> px / now.scaledDensity
        TypedValue.COMPLEX_UNIT_DIP -> px / now.density
        else -> px
    }

    /**
     * Move every size under [root] from [was] to [now]: text by its own unit's factor,
     * padding, margins, fixed layout sizes and minimum sizes by the density's.
     */
    fun apply(root: View, was: Metrics, now: Metrics) {
        if (was == now) return
        val d = now.density / was.density
        walk(root) { v ->
            if (v is TextView) {
                // Set again in its own unit, so a second change in place reads sp as sp.
                val unit = v.textSizeUnit
                val f = textFactor(unit, was, now)
                if (f != 1f) v.setTextSize(unit, inUnit(v.textSize * f, unit, now))
                if (d != 1f) v.compoundDrawablePadding = scaled(v.compoundDrawablePadding, d)
            }
            if (d == 1f) return@walk
            v.setPadding(scaled(v.paddingLeft, d), scaled(v.paddingTop, d),
                scaled(v.paddingRight, d), scaled(v.paddingBottom, d))
            v.minimumWidth = scaled(v.minimumWidth, d)
            v.minimumHeight = scaled(v.minimumHeight, d)
            v.layoutParams?.let { lp ->
                lp.width = scaled(lp.width, d)
                lp.height = scaled(lp.height, d)
                if (lp is ViewGroup.MarginLayoutParams) lp.setMargins(signed(lp.leftMargin, d),
                    signed(lp.topMargin, d), signed(lp.rightMargin, d), signed(lp.bottomMargin, d))
                v.layoutParams = lp
            }
        }
        root.requestLayout()
    }

    private fun walk(v: View, each: (View) -> Unit) {
        each(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i), each)
    }
}
