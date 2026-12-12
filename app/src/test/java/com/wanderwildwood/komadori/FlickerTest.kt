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

    @Test fun `a flicker at the first frame uses its one-sided neighbours`() {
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

    @Test fun `corrections round trip and reject nonsense`() {
        val c = listOf(Flicker.Correction("frame_0007.jpg", 1.0526, 123456L))
        assertEquals(c, Flicker.decode(Flicker.encode(c)))
        assertTrue(Flicker.decode("frame_0001.jpg 9.0 5\nfrog\nframe_2.jpg x 3\n").isEmpty())
    }

    @Test fun `a correction for a file whose size changed is dropped`() {
        val c = listOf(Flicker.Correction("a.jpg", 1.1, 10), Flicker.Correction("b.jpg", 1.1, 10))
        val v = Flicker.valid(c) { if (it == "a.jpg") 10L else 11L }
        assertEquals(listOf("a.jpg"), v.map { it.name })
        assertTrue(Flicker.valid(c) { null }.isEmpty())
    }

    @Test fun `merge replaces the same frame and keeps the rest`() {
        val old = listOf(Flicker.Correction("a.jpg", 1.1, 1), Flicker.Correction("b.jpg", 1.2, 2))
        val m = Flicker.merge(old, listOf(Flicker.Correction("b.jpg", 1.3, 2)))
        assertEquals(listOf(1.1, 1.3), m.map { it.gain })
    }

    @Test fun `write goes through a rename and leaves no staging file`() {
        val d = File.createTempFile("flk", "").let { it.delete(); it.mkdirs(); it }
        try {
            assertTrue(Flicker.write(d, listOf(Flicker.Correction("a.jpg", 1.1, 1))))
            assertEquals(1, Flicker.read(d).size)
            assertEquals(listOf(Flicker.CORRECTIONS_FILE), d.list()!!.toList())
            assertTrue(Flicker.read(File(d, "missing")).isEmpty())
        } finally { d.deleteRecursively() }
    }
}
