package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The lens pill: a selector while the lens is free, and the chosen lens alone as a plain
 * label while the exposure lock holds it.
 */
class LensPillStateTest {

    private val three = listOf(LensPillState.Item("2", 14), LensPillState.Item("4", 23), LensPillState.Item("3", 75))

    private fun of(held: Boolean, current: String? = "4", lenses: List<LensPillState.Item> = three) =
        LensPillState.of(lenses, current, held, "mm")

    @Test fun `free, it lists every lens with the chosen one lit and the unit after them`() {
        val s = of(held = false)
        assertTrue(s.visible)
        assertFalse(s.collapsed)
        assertEquals(listOf("14", "23", "75"), s.segments.map { it.text })
        assertEquals(listOf(false, true, false), s.segments.map { it.chosen })
        assertTrue(s.segments.all { it.selectable })
        assertTrue(s.unitShown)
    }

    @Test fun `held, it closes in on the chosen lens and says only that`() {
        val s = of(held = true)
        assertTrue(s.visible)
        assertTrue(s.collapsed)
        assertEquals(listOf("23mm"), s.segments.map { it.text })
        assertEquals("4", s.segments.single().id)
        // Its own unit, so the one after the numbers goes.
        assertFalse(s.unitShown)
    }

    @Test fun `held, it is a plain label and not a selector`() {
        val s = of(held = true).segments.single()
        // Nothing lit: lit is the selector's way of saying "this one of these".
        assertFalse(s.chosen)
        assertFalse(s.selectable)
    }

    @Test fun `it closes in on whichever lens is chosen, the first and the last included`() {
        assertEquals(listOf("14mm"), of(held = true, current = "2").segments.map { it.text })
        assertEquals(listOf("75mm"), of(held = true, current = "3").segments.map { it.text })
    }

    @Test fun `let go, it is the same selector it was before`() {
        assertEquals(of(held = false), LensPillState.of(three, "4", false, "mm"))
        assertEquals(3, of(held = false).segments.size)
    }

    @Test fun `a phone with one lens has no pill, held or not`() {
        val one = listOf(LensPillState.Item("0", 26))
        for (held in listOf(false, true)) {
            val s = of(held, current = "0", lenses = one)
            assertFalse(s.visible)
            assertFalse(s.collapsed)
            assertTrue(s.segments.isEmpty())
        }
        assertFalse(of(held = true, current = null, lenses = emptyList()).visible)
    }

    @Test fun `with no lens chosen yet there is nothing to close in on, so it stays a selector`() {
        for (current in listOf(null, "9")) {
            val s = of(held = true, current = current)
            assertFalse(s.collapsed)
            assertEquals(3, s.segments.size)
            assertTrue(s.segments.none { it.chosen })
        }
    }

    @Test fun `the unit it is given is the unit it shows`() {
        assertEquals("23 mm", LensPillState.of(three, "4", true, " mm").segments.single().text)
    }
}
