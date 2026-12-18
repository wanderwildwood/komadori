package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Where the Tools sheet stands over the picture, and what its chips read. */
class ToolsSheetRuleTest {

    /** Screens in dp: the Kompakt, a Pixel 4a and the Xiaomi, upright and on their sides. */
    private val screens = listOf(369f to 615f, 393f to 851f, 393f to 873f, 615f to 369f, 851f to 393f, 873f to 393f)

    /** The hole's band on each edge in turn, as the Pixel 4a and the Xiaomi report it. */
    private val insets = listOf(SafeInset.ZERO, SafeInset(t = 48f), SafeInset(l = 48f), SafeInset(r = 48f),
        SafeInset(b = 48f), SafeInset(l = 30f, r = 30f))

    @Test fun `upright it is along the bottom, on its side down the right`() {
        assertFalse(ToolsSheetRule.place(393f, 851f).onSide)
        assertTrue(ToolsSheetRule.place(851f, 393f).onSide)
        assertEquals(393f, ToolsSheetRule.place(393f, 851f).widthDp, 0f)
        assertEquals(393f, ToolsSheetRule.place(851f, 393f).heightDp, 0f)
        assertEquals(420f, ToolsSheetRule.place(873f, 393f).widthDp, 0f)
    }

    @Test fun `it never covers more than half of the picture`() {
        for ((w, h) in screens) for (i in insets) {
            val p = ToolsSheetRule.place(w, h, i)
            assertTrue("$w x $h $i: $p", p.widthDp * p.heightDp <= w * h * ToolsSheetRule.MAX_SHARE + 0.01f)
            assertTrue("$w x $h $i: $p", p.widthDp <= w && p.heightDp <= h)
        }
        // A narrow phone on its side: half the screen, not the full 420.
        assertEquals(307.5f, ToolsSheetRule.place(615f, 369f).widthDp, 0f)
    }

    @Test fun `its chips keep out of the camera hole's band on every edge`() {
        for ((w, h) in screens) for (i in insets) {
            val p = ToolsSheetRule.place(w, h, i)
            // The sheet's own rectangle on the screen, then its content inside the padding.
            val left = if (p.onSide) w - p.widthDp else 0f
            val top = if (p.onSide) 0f else h - p.heightDp
            val cl = left + p.pad.l; val ct = top + p.pad.t
            val cr = w - p.pad.r; val cb = h - p.pad.b
            val why = "$w x $h $i: $p"
            assertTrue(why, cl >= i.l && ct >= i.t && cr <= w - i.r && cb <= h - i.b)
            // And there is still room for a chip in what is left.
            assertTrue(why, cr - cl >= 200f && cb - ct >= 100f)
        }
    }

    @Test fun `with no hole there is no padding, and the side sheet is the plain width`() {
        for ((w, h) in screens) assertTrue(ToolsSheetRule.place(w, h).pad.isZero)
        // The band is added to the side sheet, so the chips keep their room beside it.
        assertEquals(420f, ToolsSheetRule.place(1000f, 400f).widthDp, 0f)
        assertEquals(468f, ToolsSheetRule.place(1000f, 400f, SafeInset(r = 48f)).widthDp, 0f)
        // A band the sheet does not touch does not move it.
        assertEquals(ToolsSheetRule.place(1000f, 400f).copy(), ToolsSheetRule.place(1000f, 400f, SafeInset(l = 48f)))
        assertEquals(ToolsSheetRule.place(393f, 851f), ToolsSheetRule.place(393f, 851f, SafeInset(t = 48f)))
    }

    @Test fun `a chip reads its state after its name`() {
        assertEquals("On", ToolsSheetRule.value(SettingRow(SettingId.LEVEL, on = true), "On", "Off"))
        assertEquals("Off", ToolsSheetRule.value(SettingRow(SettingId.LEVEL), "On", "Off"))
        assertEquals("2s", ToolsSheetRule.value(SettingRow(SettingId.INTERVAL, value = "2s"), "On", "Off"))
        assertEquals("", ToolsSheetRule.value(SettingRow(SettingId.CALIBRATE_LEVEL), "On", "Off"))
        // A row that cannot run says why when it is tapped, not in its chip.
        assertEquals("", ToolsSheetRule.value(
            SettingRow(SettingId.LEVEL, on = true, enabled = false, reason = "Not yet"), "On", "Off"))
    }

    @Test fun `a chip is lit while its switch is on or what it sets is doing something`() {
        assertTrue(ToolsSheetRule.lit(SettingRow(SettingId.LEVEL, on = true), active = false))
        assertFalse(ToolsSheetRule.lit(SettingRow(SettingId.LEVEL), active = false))
        // A switch answers for itself.
        assertFalse(ToolsSheetRule.lit(SettingRow(SettingId.LEVEL), active = true))
        assertTrue(ToolsSheetRule.lit(SettingRow(SettingId.GUIDES, value = "thirds"), active = true))
        assertFalse(ToolsSheetRule.lit(SettingRow(SettingId.GUIDES, value = "none"), active = false))
        assertFalse(ToolsSheetRule.lit(SettingRow(SettingId.LEVEL, on = true, enabled = false), active = true))
    }

    @Test fun `every Tools row is on the sheet and only a few carry an icon`() {
        val tools = SettingsLayout.sectionsOf(SettingPlace.TOOLS).flatMap { it.second }
        assertEquals(24, tools.size)  // 24 since Do Not Disturb (12-18), 23 since Exposure passes, 22 since Reference video, 21 since Bash light (12-15); 20 since New frames hold (12-14)
        // Auto shoot sits beside the interval, the other run the shutter starts.
        assertEquals(tools.indexOf(SettingId.INTERVAL) + 1, tools.indexOf(SettingId.AUTO_SHOOT))
        val withIcon = SettingId.values().filter { ToolsSheetRule.icon(it) != null }
        assertTrue(withIcon.all { it in tools })
        assertEquals(4, withIcon.size)
        assertNull(ToolsSheetRule.icon(SettingId.GUIDES))
    }

    // The colours a chip is drawn in are pairs the palette already holds to its bars.
    @Test fun `a chip's colours are in Earth's table`() {
        val names = Earth.PAIRS.map { it.what }
        for (must in listOf("words on the ground", "quiet words on the ground", "words on moss",
                "on against the ground", "on against off (moss and a surface)", "words on a surface",
                "quiet words on a surface")) assertTrue(must, must in names)
    }
}
