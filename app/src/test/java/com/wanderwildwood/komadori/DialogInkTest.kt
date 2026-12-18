package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dialog words follow a dark title (a phone that draws dialogs on white) and nothing else. */
class DialogInkTest {
    private val black = 0xFF000000.toInt()
    private val white = 0xFFFFFFFF.toInt()

    @Test fun `the app's own title is light, so its dialogs are left alone`() {
        assertFalse(DialogInk.isDark(Earth.TEXT))
        assertEquals(Earth.TEXT, DialogInk.inkFor(Earth.TEXT, Earth.TEXT))
        assertEquals(Earth.QUIET, DialogInk.inkFor(Earth.QUIET, Earth.TEXT))
    }

    @Test fun `under a black title the app's light words take the title's colour`() {
        assertTrue(DialogInk.isDark(black))
        assertEquals(black, DialogInk.inkFor(Earth.TEXT, black))
        assertEquals(black, DialogInk.inkFor(Earth.QUIET, black))
        assertEquals(black, DialogInk.inkFor(white, black))
    }

    @Test fun `words already dark keep their own colour`() {
        assertEquals(Earth.INK, DialogInk.inkFor(Earth.INK, black))
    }

    @Test fun `the words that were lost on white could not be read there, the fixed ones can`() {
        assertTrue(Tint.contrast(Earth.TEXT, white) < Earth.TEXT_MIN)
        assertTrue(Tint.contrast(DialogInk.inkFor(Earth.TEXT, black), white) >= Earth.TEXT_MIN)
    }

    @Test fun `a hint is the title's colour, see-through`() {
        assertEquals(0x99000000.toInt(), DialogInk.hintFor(black))
        assertEquals(0x991B1917.toInt(), DialogInk.hintFor(Earth.INK))
    }
}
