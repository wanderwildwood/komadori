package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class FlickerTest {

    private fun steady(n: Int, v: Double = 100.0) = List<Double?>(n) { v }

    @Test fun `a steady film flags nothing`() {
        val r = Flicker.analyse(steady(30))
        assertTrue(r.flags.isEmpty())
    }

    @Test fun `one dipped frame is flagged and nothing else`() {
        val l = steady(30).toMutableList(); l[12] = 90.0
        val r = Flicker.analyse(l)
        assertEquals(listOf(12), r.flags.map { it.index })
        assertEquals(100.0 / 90.0, r.flags[0].gain, 1e-9)
        assertEquals(-10.0, r.flags[0].percent, 1e-9)
    }

    @Test fun `a slow linear drift is not flagged`() {
        val l = List<Double?>(40) { 100.0 + it * 0.8 }   // 32% over the film
        assertTrue(Flicker.analyse(l).flags.isEmpty())
    }

    @Test fun `a dip riding on a drift is still found`() {
        val l = List<Double?>(40) { 100.0 + it * 0.8 }.toMutableList()
        l[20] = l[20]!! * 0.93
        assertEquals(listOf(20), Flicker.analyse(l).flags.map { it.index })
    }

    @Test fun `two frames that dipped together are both flagged`() {
        val l = steady(30).toMutableList(); l[12] = 90.0; l[13] = 90.0
        // The frames beside a two-frame dip read half-affected (their windows hold both
        // dipped frames), so they may be flagged too; the dipped pair must be, and
        // nothing further out may be.
        val got = Flicker.analyse(l).flags.map { it.index }
        assertTrue(got.containsAll(listOf(12, 13)))
        assertTrue(got.all { it in 11..14 })
    }

    @Test fun `deviation inside the floor is not flagged`() {
        val l = steady(30).toMutableList(); l[10] = 99.5     // 0.5%
        assertTrue(Flicker.analyse(l).flags.isEmpty())
    }

    @Test fun `a noisy film sets its own bar above the floor`() {
        // alternating +-3%: every frame deviates ~3%, none is an outlier
        val l = List<Double?>(40) { if (it % 2 == 0) 103.0 else 97.0 }
        val r = Flicker.analyse(l)
        assertTrue(r.flags.isEmpty())
    }

    @Test fun `the threshold never drops below the floor`() {
        assertEquals(Flicker.FLOOR_PERCENT, Flicker.analyse(steady(20)).threshold, 1e-9)
    }

    @Test fun `too few frames flags nothing`() {
        val l = listOf<Double?>(100.0, 50.0, 100.0, 100.0)
        assertTrue(Flicker.analyse(l).flags.isEmpty())
    }

    @Test fun `unreadable frames are skipped not treated as zero`() {
        val l = steady(20).toMutableList(); l[5] = null; l[6] = null; l[14] = 85.0
        val r = Flicker.analyse(l)
        assertEquals(listOf(14), r.flags.map { it.index })
    }

    @Test fun `a flicker at the first frame uses its one-sided neighbors`() {
        val l = steady(20).toMutableList(); l[0] = 80.0
        assertEquals(listOf(0), Flicker.analyse(l).flags.map { it.index })
    }

    @Test fun `gain is bounded`() {
        val l = steady(20).toMutableList(); l[8] = 10.0
        assertEquals(Flicker.MAX_GAIN, Flicker.analyse(l).flags[0].gain, 1e-9)
    }

    @Test fun `log lumas are read in order`() {
        val lines = listOf("0001 a luma=10.00", "0002 b luma=20.50", "0003 c luma=30.00")
        assertEquals(listOf(10.0, 20.5, 30.0), Flicker.lumasFromLog(lines, 3))
    }

    @Test fun `log is refused after a renumber, with gaps, unknown means or the wrong count`() {
        assertNull(Flicker.lumasFromLog(listOf("0001 a luma=10", "-- renumbered", "0002 b luma=11"), 2))
        assertNull(Flicker.lumasFromLog(listOf("0001 a luma=10", "0003 b luma=11"), 3))
        assertNull(Flicker.lumasFromLog(listOf("0001 a luma=10", "0002 b luma=?"), 2))
        assertNull(Flicker.lumasFromLog(listOf("0001 a luma=10"), 2))
        assertNull(Flicker.lumasFromLog(emptyList(), 0))
    }

    private fun gray(m: FloatArray, y: Float) = ColorAdjust.apply(m, y, y, y)

    @Test fun `a gain on an untouched frame scales a mid-tone by g`() {
        for (g in listOf(0.8, 0.9, 1.05, 1.25)) {
            val out = gray(ColorAdjust.matrix(Flicker.withGain(Adjust.NONE, g)), 127.5f)
            assertEquals(127.5 * g, out[0].toDouble(), 0.01)
        }
    }

    @Test fun `the gain is a pure scale of luma at every tone`() {
        val m = ColorAdjust.matrix(Flicker.withGain(Adjust.NONE, 1.2))
        for (y in listOf(10f, 50f, 100f, 200f)) assertEquals(1.2 * y, gray(m, y)[1].toDouble(), 0.01)
    }

    @Test fun `contrast and brightness follow the stated formula`() {
        val a = Flicker.withGain(Adjust.NONE, 1.2)
        assertEquals(1.2f, a.contrast, 1e-6f)
        assertEquals(0.1f, a.brightness, 1e-6f)
        assertEquals(1f, a.saturation, 0f)
    }

    @Test fun `a gain combines with an adjustment the frame already has`() {
        val before = Adjust(0.05f, 1.3f, 0.8f)
        val combined = Flicker.withGain(before, 1.1)
        for (y in listOf(30f, 100f, 180f)) {
            val first = gray(ColorAdjust.matrix(before), y)[0]
            val expect = 1.1f * first
            assertEquals(expect.toDouble(), gray(ColorAdjust.matrix(combined), y)[0].toDouble(), 0.05)
        }
        assertEquals(0.8f, combined.saturation, 0f)
    }

    @Test fun `a gain that does not fit is held inside the control ranges`() {
        val a = Flicker.withGain(Adjust(0f, 2.9f, 1f), 2.0)
        assertEquals(3f, a.contrast, 0f)
    }

    @Test fun `the effective mean reflects the frame's adjustment, so a matched frame is no longer flagged`() {
        val l = steady(30).toMutableList(); l[12] = 90.0
        val g = Flicker.analyse(l).flags[0].gain
        val fixed = l.mapIndexed { i, v -> if (i == 12) Flicker.effective(v!!, Flicker.withGain(Adjust.NONE, g)) else v }
        assertTrue(Flicker.analyse(fixed).flags.isEmpty())
        assertEquals(100.0, Flicker.effective(100.0, Adjust.NONE), 1e-9)
    }

    // ---- title cards

    private fun cards(n: Int, vararg at: Int) = List(n) { it in at }

    /** A card is white words on black: a very different mean, which must never matter. */
    private fun withCards(n: Int, vararg at: Int): List<Double?> =
        List(n) { if (it in at) 20.0 else 100.0 }

    @Test fun `a card in the middle is not flagged, measured or used as a neighbor`() {
        val r = Flicker.analyseFilm(withCards(30, 15), cards(30, 15))
        assertTrue(r.flags.isEmpty())
        assertNull(r.lumas[15]); assertNull(r.references[15])
        assertEquals(29, r.measurable)
    }

    @Test fun `neighbors are the nearest non-card frames`() {
        val l = withCards(30, 15).toMutableList(); l[14] = 100.0
        // frame 16 would see the card at 15 as a neighbor if cards were counted: its
        // reference would drop. It must stay at 100.
        assertEquals(100.0, Flicker.analyseFilm(l, cards(30, 15)).references[16]!!, 1e-9)
    }

    @Test fun `cards at both ends are left out`() {
        val r = Flicker.analyseFilm(withCards(30, 0, 29), cards(30, 0, 29))
        assertTrue(r.flags.isEmpty())
        assertNull(r.lumas[0]); assertNull(r.lumas[29])
        assertEquals(28, r.measurable)
    }

    @Test fun `two cards in a row are both left out`() {
        val r = Flicker.analyseFilm(withCards(30, 10, 11), cards(30, 10, 11))
        assertTrue(r.flags.isEmpty())
        assertEquals(28, r.measurable)
    }

    @Test fun `a real dip is still found beside a card and indexed in the whole film`() {
        val l = withCards(30, 3).toMutableList(); l[20] = 85.0
        val r = Flicker.analyseFilm(l, cards(30, 3))
        assertEquals(listOf(20), r.flags.map { it.index })
    }

    @Test fun `a film that is all cards has nothing to measure`() {
        val r = Flicker.analyseFilm(List(8) { 20.0 }, List(8) { true })
        assertEquals(0, r.measurable)
        assertFalse(r.enough)
        assertTrue(r.flags.isEmpty())
    }

    @Test fun `fewer than five measurable frames is not enough, even in a longer film`() {
        val r = Flicker.analyseFilm(withCards(7, 5, 6), cards(7, 5, 6))
        assertEquals(5, r.measurable)
        assertTrue(r.enough)
        val r2 = Flicker.analyseFilm(withCards(7, 3, 4, 5, 6), cards(7, 3, 4, 5, 6))
        assertEquals(3, r2.measurable)
        assertFalse(r2.enough)
    }
}
