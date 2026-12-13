package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BarSizingTest {

    private fun fits(land: Boolean, w: Float, h: Float): Boolean {
        val f = BarSizing.scale(land, w, h)
        val (ww, wh) = BarSizing.wantedDp(land)
        val availW = if (land) w * 0.4f else w
        val availH = if (land) h else h * 0.4f
        return ww * f <= availW + 0.01f && wh * f <= availH + 0.01f
    }

    @Test fun `a normal portrait phone gets the full size bar`() {
        assertEquals(1f, BarSizing.scale(false, 360f, 780f), 0.001f)
    }

    @Test fun `a normal landscape phone gets the full size bar`() {
        // 411dp tall on its side (a Pixel-sized phone); the four-chip column wants 388.
        assertEquals(1f, BarSizing.scale(true, 891f, 411f), 0.001f)
    }

    @Test fun `a narrow portrait screen shrinks the bar to fit its width`() {
        val f = BarSizing.scale(false, 240f, 500f)
        assertEquals(0.8f, f, 0.001f)
        assertTrue(fits(false, 240f, 500f))
    }

    @Test fun `a short landscape screen shrinks the bar to fit its height`() {
        val f = BarSizing.scale(true, 640f, 300f)
        assertTrue(f < 1f && f > BarSizing.MIN_SCALE)
        assertTrue(fits(true, 640f, 300f))
    }

    @Test fun `the Kompakt on its side still shows every control`() {
        // 360dp tall: the old strip needed 440.
        assertTrue(fits(true, 600f, 360f))
        assertTrue(fits(true, 600f, 330f))
    }

    @Test fun `scale never goes below the floor or above one`() {
        assertEquals(BarSizing.MIN_SCALE, BarSizing.scale(true, 400f, 120f), 0f)
        assertEquals(1f, BarSizing.scale(false, 1000f, 2000f), 0f)
        assertEquals(1f, BarSizing.scale(true, 2000f, 1000f), 0f)
    }

    @Test fun `a large tablet in either orientation is not scaled up`() {
        assertEquals(1f, BarSizing.scale(false, 800f, 1280f), 0f)
        assertEquals(1f, BarSizing.scale(true, 1280f, 800f), 0f)
    }

    @Test fun `landscape means wider than tall`() {
        assertTrue(BarSizing.isLandscape(2400, 1080))
        assertTrue(!BarSizing.isLandscape(1080, 2400))
        assertTrue(!BarSizing.isLandscape(1000, 1000))
    }

    @Test fun `the landscape column is sized for four chips`() {
        assertEquals(BarSizing.LANDSCAPE_BASE_HEIGHT_DP + 4 * BarSizing.CHIP_PITCH_DP,
            BarSizing.wantedDp(true).second, 0f)
        assertEquals(4, BarSizing.CHIPS)
    }

    @Test fun `the portrait chip row of four fits the bar's width`() {
        // 16dp of bar padding either side of the row at scale 1.
        assertTrue(BarSizing.portraitChipRowDp() <= BarSizing.wantedDp(false).first - 16f)
    }

    @Test fun `a 360dp-tall landscape screen shows the four-chip column nearly full size`() {
        // Tools (Settings, before) joined the chips in the new look: 388dp at full size, so a 360dp screen
        // draws it at 0.93 and the Kompakt's 320dp at 0.82, well above the floor.
        assertEquals(360f / 388f, BarSizing.scale(true, 760f, 360f), 0.001f)
        assertTrue(BarSizing.scale(true, 533f, 320f) > 0.8f)
        assertTrue(fits(true, 760f, 360f))
        assertTrue(fits(true, 760f, 320f))
    }
}
