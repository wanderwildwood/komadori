package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TintTest {

    /** The bar a non-text interface element is normally held to. */
    private val MIN = 3.0

    @Test fun `a marked frame can be told from an unmarked one`() {
        val c = Tint.contrast(Tint.MARKED, Tint.PLAIN)
        assertTrue("marked vs plain was %.2f:1, wanted at least %.1f:1".format(c, MIN), c >= MIN)
    }

    @Test fun `the current frame can be told from a marked one`() {
        val c = Tint.contrast(Tint.CURRENT, Tint.MARKED)
        assertTrue("current vs marked was %.2f:1, wanted at least %.1f:1".format(c, MIN), c >= MIN)
    }

    @Test fun `the current frame can be told from an unmarked one`() {
        assertTrue(Tint.contrast(Tint.CURRENT, Tint.PLAIN) >= MIN)
    }

    @Test fun `an unreadable frame can be told from an unmarked one`() {
        assertTrue(Tint.contrast(Tint.UNREADABLE, Tint.PLAIN) >= 1.6)
    }

    // The marked run is the current frame's colour at lower strength, not a second
    // colour. If that stops being true the two stop reading as one idea.
    @Test fun `marked is dimmer than current, not merely different`() {
        assertTrue(Tint.luminance(Tint.MARKED) < Tint.luminance(Tint.CURRENT))
    }

    // The regression this file exists for: the first attempt measured 2.30:1.
    @Test fun `the colour that was too faint would now fail`() {
        assertTrue(Tint.contrast(0xFF695528.toInt(), Tint.PLAIN) < MIN)
    }

    // ---- the marked-run wash (the animator's choice, 2026-09-10) ----

    @Test fun `the wash is the marked colour, not a second one`() {
        // Same RGB at a different depth, so the run reads as one idea rather than as
        // another state with its own colour.
        assertEquals(Tint.MARKED and 0x00FFFFFF, Tint.MARKED_WASH and 0x00FFFFFF)
    }

    @Test fun `the wash is strong enough to read as a run and light enough to see through`() {
        val alpha = (Tint.MARKED_WASH ushr 24) and 0xFF
        // SMS washes its own selection at about 70%. Below roughly half it stops
        // reading as a continuous run on the compressed timeline, which is the whole
        // reason it was chosen; above about 80% the photograph underneath is gone, and
        // the strip is how a frame is found.
        assertTrue("wash alpha $alpha is outside 50%-80%", alpha in 128..204)
    }

    @Test fun `the border still governs, so its contrast still means something`() {
        // The wash joins the border rather than replacing it, so MARKED remains a real
        // background colour and the ratios asserted above still describe what is drawn.
        assertEquals(0xFF, (Tint.MARKED ushr 24) and 0xFF)
    }
}
