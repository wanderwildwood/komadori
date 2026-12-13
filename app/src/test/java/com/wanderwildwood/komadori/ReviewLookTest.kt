package com.wanderwildwood.komadori

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What Review, Timing and the Frames view add to the Earth palette, on an E Ink panel,
 * which shows lightness only: every pair that has to be told apart clears its luminance
 * bar (ReviewLook.PAIRS), and the check can fail.
 */
class ReviewLookTest {

    @Test fun `every pair in the table clears its bar`() {
        val short = ReviewLook.PAIRS.filter { it.ratio < it.min }
            .map { "%s %.2f:1 < %.1f".format(it.what, it.ratio, it.min) }
        assertTrue(short.joinToString("; "), short.isEmpty())
    }

    @Test fun `the table covers the ruler, the beats, a picked frame and the place marker`() {
        val names = ReviewLook.PAIRS.map { it.what }
        for (must in listOf("a ruler block against the ground", "the current frame's block against the others",
                "a beat that is held against one that is not", "a picked frame's edge against the ground",
                "a picked frame's number chip against a plain one", "the check on a picked frame",
                "the place marker against the ground", "words on a light button")) {
            assertTrue("missing: $must", must in names)
        }
    }

    // The mock's Play is a light button that turns moss while the film plays. Those two
    // are a state against a state, and they are too near in lightness to be one: so Play
    // stays a plain surface and only Stop is moss, which is a pair Earth already holds.
    @Test fun `light against moss would fail, so Play is not a light button`() {
        assertFalse(Tint.contrast(ReviewLook.LIGHT, Earth.MOSS) >= Earth.STATE_MIN)
        assertTrue(Tint.contrast(Earth.MOSS, Earth.SURFACE) >= Earth.STATE_MIN)
    }

    // The mock's ruler block, #8a8174, is kept; a block as dark as the edge colour would not show.
    @Test fun `a block the colour of an edge would fail, so the check can fail`() {
        assertFalse(Tint.contrast(Earth.EDGE, Earth.GROUND) >= Earth.STATE_MIN)
        assertFalse(Tint.contrast(Earth.TEXT, Earth.QUIET) >= Earth.STATE_MIN)
    }
}
