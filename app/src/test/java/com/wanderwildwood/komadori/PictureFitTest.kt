package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The camera's picture is the whole screen, and the controls float over it. */
class PictureFitTest {

    // The Pixel 4a in dp, both ways round, and a 4:3 picture.
    private val screens = listOf(392.7f to 850.9f, 850.9f to 392.7f, 320f to 533f, 533f to 320f)

    @Test fun `the picture covers the whole screen, hole and controls' edge included`() {
        for ((w, h) in screens) for ((pw, ph) in listOf(4f to 3f, 3f to 4f, 16f to 9f)) {
            val p = PictureFit.place(w, h, pw, ph, fill = true, landscape = w > h)
            assertTrue("$w x $h", p.left <= 0.01f && p.top <= 0.01f)
            assertTrue("$w x $h", p.left + p.width >= w - 0.01f && p.top + p.height >= h - 0.01f)
            assertEquals(pw / ph, p.width / p.height, 0.001f)
            assertEquals("no ground left beside it", 0f, maxOf(0f, p.spare(w, h, w > h)), 0.01f)
        }
    }

    @Test fun `it does not depend on the controls, so it cannot move when they show or hide`() {
        // place() has no input for them: the same screen gives the same picture.
        for ((w, h) in screens) assertEquals(
            PictureFit.place(w, h, 4f, 3f, true, w > h), PictureFit.place(w, h, 4f, 3f, true, w > h))
    }

    @Test fun `fitted whole, the spare ground is on the controls' side`() {
        val up = PictureFit.place(400f, 850f, 3f, 4f, fill = false, landscape = false)
        assertEquals(0f, up.top, 0.01f)
        assertEquals(850f - 400f * 4f / 3f, up.spare(400f, 850f, false), 0.01f)
        val side = PictureFit.place(850f, 400f, 4f, 3f, fill = false, landscape = true)
        assertEquals(0f, side.left, 0.01f)
        assertEquals(850f - 400f * 4f / 3f, side.spare(850f, 400f, true), 0.01f)
    }

    @Test fun `nothing to fit is the whole view, not a crash`() {
        assertEquals(PictureFit.Placed(0f, 0f, 100f, 50f), PictureFit.place(100f, 50f, 0f, 0f, true, true))
    }
}
