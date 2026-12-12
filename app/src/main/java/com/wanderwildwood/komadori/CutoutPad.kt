package com.wanderwildwood.komadori

import android.graphics.Insets
import android.view.View
import android.view.WindowInsets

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
        val base = intArrayOf(page.paddingLeft, page.paddingTop, page.paddingRight, page.paddingBottom)
        fun apply(c: Insets) {
            page.setPadding(base[0] + c.left, base[1] + c.top, base[2] + c.right, base[3] + c.bottom)
        }
        page.setOnApplyWindowInsetsListener { _, wi -> apply(of(wi)); wi }
        page.rootWindowInsets?.let { apply(of(it)) }
        page.requestApplyInsets()
    }
}
