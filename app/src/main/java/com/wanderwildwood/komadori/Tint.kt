package com.wanderwildwood.komadori

/**
 * The three states a thumbnail in the strip can be in, and the arithmetic that says
 * they can actually be told apart.
 *
 * An animator asked for a marked clump to be highlighted. The first attempt used a border
 * at (105, 85, 40), which measured **2.30 : 1** against an unmarked frame on a real
 * strip -- below the 3 : 1 that a non-text interface element is normally held to, and
 * a highlight nobody can see is not a highlight. The numbers here are chosen to clear
 * that bar while staying the same colour at a lower strength than the current frame,
 * so the two still read as one idea rather than two.
 *
 * ⚠ This settles legibility only. Whether a marked frame should be a border at all,
 * or the whole thumbnail washed the way Stop Motion Studio does it, is the
 * animator's judgement and not a measurement.
 */
object Tint {

    /** The frame under the marker. */
    const val CURRENT = 0xFFFFC850.toInt()

    /**
     * Inside the marked run: the same gold, quieter.
     *
     * 56% of CURRENT. It has to clear 3 : 1 against the strip's ground so it can be
     * seen at all, and stay 3 : 1 below CURRENT so the frame under the marker is still
     * obviously the selected one -- which leaves only 44% to 56% to choose from, and
     * this is the top of that window.
     *
     * ⚠ The top rather than the middle because the phone's screencap applies a colour
     * transform: (133, 104, 42) came back as (108, 88, 45) and measured **2.99 : 1**
     * on the device against 4.01 : 1 on paper. Whether the panel really emits that or
     * only the capture pipeline does is not something a screenshot can answer, so the
     * value is chosen to clear the bar in both readings rather than to trust either.
     *
     * The first attempt at 41% cleared neither: **2.30 : 1** against an unmarked frame,
     * measured off the phone, for a highlight the animator had asked for and could not see.
     */
    const val MARKED = 0xFF8F702D.toInt()

    /**
     * The marked run washed over the photograph itself, as Stop Motion Studio does it.
     *
     * The animator chose this over the border alone on 2026-09-10, from captures of the same
     * marked run rendered both ways in both strip forms. What decided it was the
     * COMPRESSED TIMELINE: at 159x121 a border is thin and quiet, while a wash still
     * reads as one continuous run rather than a row of separately outlined tiles.
     *
     * ⚠ It does not replace the border, it joins it -- which is what she was shown.
     * That matters twice over: the frame under the marker keeps its brighter edge, so
     * "which frame am I on" survives inside a marked run; and MARKED is still a
     * background colour, so the contrast arithmetic below still governs something real.
     *
     * The same RGB as MARKED at SMS's own strength (70%), so it reads as one idea at
     * two depths rather than as a second colour. ⚠ No contrast ratio is asserted for
     * the wash itself, and none can be: it sits over a photograph, and the photograph
     * is different in every frame.
     */
    const val MARKED_WASH = 0xB38F702D.toInt()

    /**
     * There, but its thumbnail could not be read: the surfaces' edge colour.
     *
     * Was (60, 60, 60), which stood 1.6 : 1 off a black strip and only **1.46 : 1** off the
     * Earth ground; the edge colour stands 1.69 : 1, back over the line TintTest draws.
     */
    const val UNREADABLE = Earth.EDGE

    /**
     * The strip's own ground, which an unmarked frame shows through to: the Earth ground
     * since the new look (it was black). The gold above still clears its bars on it:
     * CURRENT 10.4 : 1, MARKED 3.46 : 1 (EarthTest).
     */
    const val PLAIN = Earth.GROUND

    private fun channel(v: Int): Double {
        val s = v / 255.0
        return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
    }

    /** WCAG relative luminance, 0..1. */
    fun luminance(argb: Int): Double =
        0.2126 * channel((argb shr 16) and 0xFF) +
        0.7152 * channel((argb shr 8) and 0xFF) +
        0.0722 * channel(argb and 0xFF)

    /** WCAG contrast ratio between two opaque colours, 1.0..21.0. */
    fun contrast(a: Int, b: Int): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }
}
