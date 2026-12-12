package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CardLayoutTest {

    /** A monospace font: every character half as wide as the text is tall. */
    private val mono: (String, Float) -> Float = { s, size -> s.length * size * 0.5f }

    @Test
    fun `short text is one line`() {
        assertEquals(listOf("THE END"), CardLayout.wrap("THE END", 100f) { mono(it, 10f) })
    }

    @Test
    fun `wrapping breaks at spaces and keeps the animator's own breaks`() {
        // 10 characters fit at size 10 in 50 units.
        val lines = CardLayout.wrap("a bb ccc dddd\nee", 50f) { mono(it, 10f) }
        assertEquals(listOf("a bb ccc", "dddd", "ee"), lines)
    }

    @Test
    fun `a word too wide for the box still gets its own line`() {
        val lines = CardLayout.wrap("a supercalifragilistic b", 50f) { mono(it, 10f) }
        assertEquals(listOf("a", "supercalifragilistic", "b"), lines)
    }

    @Test
    fun `fit picks the largest size that fits, and no larger`() {
        val fit = CardLayout.fit("THE END", 700f, 500f, 1f, 1000f, mono)
        // Seven characters at half width: 3.5 x size <= 700 gives 200.
        assertEquals(200f, fit.size)
        assertEquals(listOf("THE END"), fit.lines)
        val bigger = 201f
        assertTrue(mono("THE END", bigger) > 700f)
    }

    @Test
    fun `fit wraps rather than shrinking when wrapping lets the text be larger`() {
        // Narrow and tall: two lines of "THE"/"END" at a bigger size beat one line.
        val fit = CardLayout.fit("THE END", 300f, 1000f, 1f, 1000f, mono)
        assertEquals(listOf("THE", "END"), fit.lines)
        assertEquals(200f, fit.size)
    }

    @Test
    fun `whatever fit chooses fits the box`() {
        val texts = listOf("A", "Directed by Ada Whitlock", "Credits\n\nTomas Reyes\nAda Whitlock\nand the cat",
            "x".repeat(80))
        for (t in texts) for ((w, h) in listOf(3276f to 2457f, 1536f to 864f, 500f to 2000f)) {
            val fit = CardLayout.fit(t, w, h, 4f, h, mono)
            assertTrue("$t in ${w}x$h: too wide", fit.lines.all { mono(it, fit.size) <= w })
            assertTrue("$t in ${w}x$h: too tall",
                fit.lines.size * fit.size * CardLayout.LINE_HEIGHT <= h)
        }
    }

    @Test
    fun `nothing fits means the smallest size, not nothing`() {
        val fit = CardLayout.fit("x".repeat(500), 10f, 10f, 2f, 100f, mono)
        assertEquals(2f, fit.size)
        assertEquals(1, fit.lines.size)
    }

    @Test
    fun `the lines are centred top to bottom`() {
        val ys = CardLayout.baselines(2, 100f, 1000f)
        // Two lines of pitch 125 take 250: 375 above, 375 below.
        assertEquals(listOf(475f, 600f), ys)
    }
}
