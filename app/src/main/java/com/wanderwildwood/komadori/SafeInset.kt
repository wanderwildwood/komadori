package com.wanderwildwood.komadori

/**
 * How far in from each edge a control has to start to be clear of the camera hole
 * (the display cutout), in dp: the system's safe insets, which name the whole band
 * along the edge the hole is on.
 *
 * The picture fills the whole screen, hole included; only the controls keep clear.
 * So the layout rules (ViewfinderLayout, ReviewLayout, Films.columns) take one of
 * these and arrange their controls in what is left. On a phone with no hole it is
 * [ZERO], and every rule then gives exactly what it gave before there was an inset
 * to take (the tests compare the two).
 *
 * The band moves with the phone: on a Pixel 4a, top in portrait, left on one side
 * and right on the other. Any edge may carry one, so the rules take all four.
 */
data class SafeInset(val l: Float = 0f, val t: Float = 0f, val r: Float = 0f, val b: Float = 0f) {

    val isZero: Boolean get() = l == 0f && t == 0f && r == 0f && b == 0f

    companion object {
        val ZERO = SafeInset()

        /** From the system's insets in pixels, at this screen density. */
        fun ofPx(l: Int, t: Int, r: Int, b: Int, density: Float): SafeInset =
            if (density <= 0f) ZERO
            else SafeInset(l.coerceAtLeast(0) / density, t.coerceAtLeast(0) / density,
                r.coerceAtLeast(0) / density, b.coerceAtLeast(0) / density)
    }
}
