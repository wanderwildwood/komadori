package com.wanderwildwood.komadori

import android.graphics.Insets
import android.view.View
import android.view.WindowInsets
import kotlin.math.roundToInt

/**
 * The camera hole's safe insets read from the window, and a page kept clear of them.
 *
 * The capture screen asks for the whole screen, hole included
 * (LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS), so the picture fills it; every control
 * then has to step out of the hole's way itself. These are the Android half of that;
 * the arithmetic is in the layout rules, which take a [SafeInset].
 */
internal object CutoutPad {

    /** The hole's safe insets in pixels; none when there is no hole or no insets yet. */
    fun of(insets: WindowInsets?): Insets =
        insets?.getInsets(WindowInsets.Type.displayCutout()) ?: Insets.NONE

    /**
     * Keep a full-screen page's header and content clear of the hole: the page's own
     * padding plus the hole's insets, while its background still runs to every edge.
     * Follows the hole when the phone turns, the half turn from one side to the other
     * included, since that changes the insets even though it changes no size.
     */
    fun keepClear(page: View) {
        // The page's own padding is kept in dp and turned into pixels at each use: a display
        // size change is handled in place, and a base kept in pixels would put the old
        // size back the next time the insets arrive. The hole's insets are real pixels.
        val made = page.resources.displayMetrics.density
        val base = floatArrayOf(page.paddingLeft / made, page.paddingTop / made,
            page.paddingRight / made, page.paddingBottom / made)
        fun apply(c: Insets) {
            val d = page.resources.displayMetrics.density
            fun px(i: Int) = (base[i] * d).roundToInt()
            page.setPadding(px(0) + c.left, px(1) + c.top, px(2) + c.right, px(3) + c.bottom)
        }
        page.setOnApplyWindowInsetsListener { _, wi -> apply(of(wi)); wi }
        page.rootWindowInsets?.let { apply(of(it)) }
        page.requestApplyInsets()
    }
}
