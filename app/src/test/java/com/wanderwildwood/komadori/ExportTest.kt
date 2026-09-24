package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.util.Locale

class ExportTest {

    private fun names(n: Int) = (1..n).map { "frame_%04d.jpg".format(it) }

    /** Durations summed the way ffmpeg counts them: every line, plus the final file. */
    private fun runtimeFrames(lines: List<String>, fps: Int): Double =
        lines.count { it.startsWith("duration ") } + 1.0

    @Test
    fun `a plain sequence runs for exactly one frame each`() {
        val fs = names(30)
        val lines = Export.concatLines(fs, List(30) { 1 }, 12)
        assertEquals(30.0, runtimeFrames(lines, 12), 1e-9)
        assertEquals(30, Export.totalFrames(fs, List(30) { 1 }))
    }

    /**
     * The case verified by rendering: three frames plus one held four times is seven
     * frames, 0.583333s at 12fps.
     */
    @Test
    fun `a held frame lengthens the film by its hold`() {
        val fs = names(4)
        val lines = Export.concatLines(fs, listOf(1, 1, 1, 4), 12)
        assertEquals(7.0, runtimeFrames(lines, 12), 1e-9)
        assertEquals(0.583333, runtimeFrames(lines, 12) / 12.0, 1e-6)
    }

    /** A hold must be repeated lines; one long duration collapses under constant rate. */
    @Test
    fun `a hold is repeated lines rather than a longer duration`() {
        val lines = Export.concatLines(names(2), listOf(3, 1), 12)
        val durations = lines.filter { it.startsWith("duration ") }.map { it.removePrefix("duration ") }
        assertTrue("every duration should be the base one", durations.all { it == "0.083333" })
        assertEquals("frame 1 should appear three times", 3, lines.count { it == "file 'frame_0001.jpg'" })
    }

    /**
     * The list ends with a bare file and no duration after it, because concat ignores
     * a final duration. The last pair is dropped and the file re-appended, so there is
     * always exactly one fewer duration than there are frames.
     */
    @Test
    fun `the list ends with a bare file and one duration short`() {
        val lines = Export.concatLines(names(3), List(3) { 1 }, 12)
        assertEquals("file 'frame_0003.jpg'", lines.last())
        assertEquals(1, lines.count { it == "file 'frame_0003.jpg'" })
        assertEquals(2, lines.count { it.startsWith("duration ") })
        assertTrue("a duration must precede the final file",
            lines[lines.lastIndex - 1].startsWith("duration "))
    }

    @Test
    fun `there is always exactly one fewer duration than frames`() {
        for (holds in listOf(List(30) { 1 }, listOf(1, 1, 1, 4), listOf(5), listOf(2, 3, 1))) {
            val fs = names(holds.size)
            val lines = Export.concatLines(fs, holds, 12)
            assertEquals("holds=$holds",
                Export.totalFrames(fs, holds) - 1, lines.count { it.startsWith("duration ") })
        }
    }

    /**
     * A comma-decimal locale writes "0,083333", which ffmpeg reads as two arguments
     * and the export fails on a phone set to French or German.
     */
    @Test
    fun `durations use a dot whatever the device locale`() {
        val was = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            val lines = Export.concatLines(names(2), List(2) { 1 }, 12)
            assertTrue("found $lines", lines.any { it == "duration 0.083333" })
            assertTrue(lines.none { it.contains(",") })
        } finally {
            Locale.setDefault(was)
        }
    }

    @Test
    fun `a single frame still produces a valid list`() {
        val lines = Export.concatLines(names(1), listOf(1), 12)
        assertEquals(listOf("file 'frame_0001.jpg'"), lines)
    }

    @Test
    fun `a single held frame keeps its hold`() {
        val lines = Export.concatLines(names(1), listOf(5), 12)
        assertEquals(5.0, runtimeFrames(lines, 12), 1e-9)
    }

    @Test
    fun `missing or nonsense holds count as one`() {
        assertEquals(3, Export.totalFrames(names(3), emptyList()))
        assertEquals(3, Export.totalFrames(names(3), listOf(0, -4, 1)))
        val lines = Export.concatLines(names(3), listOf(0, -4, 1), 12)
        assertEquals(3.0, runtimeFrames(lines, 12), 1e-9)
    }

    @Test
    fun `an empty sequence produces nothing rather than a broken list`() {
        assertTrue(Export.concatLines(emptyList(), emptyList(), 12).isEmpty())
        assertTrue(Export.concatLines(names(2), listOf(1, 1), 0).isEmpty())
    }

    @Test
    fun `the rate changes the duration but never the frame count`() {
        for (fps in listOf(6, 8, 12, 15, 24)) {
            val lines = Export.concatLines(names(10), List(10) { 1 }, fps)
            assertEquals("at $fps", 10.0, runtimeFrames(lines, fps), 1e-9)
            val per = String.format(Locale.US, "%.6f", 1.0 / fps)
            assertTrue("at $fps", lines.any { it == "duration $per" })
        }
    }

    // ---- frame sizes -------------------------------------------------------
    //
    // Found by rendering a real 104-frame sequence rather than by reading the
    // code: six tele frames at the head made the whole film 4080 wide and ffmpeg
    // silently rescaled the other 98 down to match, with no warning of any kind.

    private fun sz(w: Int, h: Int) = Export.Size(w, h)

    @Test fun `one size is not mixed`() {
        assertFalse(Export.mixedSizes(listOf(sz(4096, 3072), sz(4096, 3072))))
    }

    @Test fun `two lenses in one sequence is mixed`() {
        assertTrue(Export.mixedSizes(listOf(sz(4096, 3072), sz(4080, 3072))))
    }

    @Test fun `an empty sequence is not mixed and has no common size`() {
        assertFalse(Export.mixedSizes(emptyList()))
        assertNull(Export.commonSize(emptyList()))
    }

    @Test fun `the common size is the smallest of each dimension`() {
        // Not the commonest size, and not the first: the one every frame can supply
        // without being stretched. Cropping to it only ever discards pixels.
        assertEquals(sz(4080, 3072),
            Export.commonSize(listOf(sz(4096, 3072), sz(4080, 3072), sz(4096, 3072))))
    }

    @Test fun `width and height are minimised independently`() {
        assertEquals(sz(1900, 1000),
            Export.commonSize(listOf(sz(1900, 1080), sz(1920, 1000))))
    }

    @Test fun `the summary puts the commonest size first`() {
        val sizes = List(98) { sz(4096, 3072) } + List(6) { sz(4080, 3072) }
        assertEquals("98 x 4096x3072, 6 x 4080x3072", Export.sizeSummary(sizes))
    }

    @Test fun `the summary is stable when counts tie`() {
        // Ordered by size when the counts match, so the same sequence never produces
        // two different warnings.
        val a = Export.sizeSummary(listOf(sz(4080, 3072), sz(4096, 3072)))
        val b = Export.sizeSummary(listOf(sz(4096, 3072), sz(4080, 3072)))
        assertEquals(a, b)
        assertEquals("1 x 4096x3072, 1 x 4080x3072", a)
    }

    // ---- the warning at the rig ---------------------------------------------

    @Test fun `no note when the size is unchanged`() {
        assertNull(Export.sizeChangeNote(sz(4096, 3072), sz(4096, 3072)))
    }

    @Test fun `no note on the first frame of a sequence`() {
        // Nothing before it, so nothing changed. A note here would fire on every
        // new film, which is how a warning stops being read.
        assertNull(Export.sizeChangeNote(null, sz(4096, 3072)))
    }

    @Test fun `no note when the new frame could not be measured`() {
        assertNull(Export.sizeChangeNote(sz(4096, 3072), null))
    }

    @Test fun `a note on the way in to the tele lens`() {
        val n = Export.sizeChangeNote(sz(4096, 3072), sz(4080, 3072))
        assertNotNull(n)
        assertTrue(n!!.contains("4096x3072"))
        assertTrue(n.contains("4080x3072"))
    }

    @Test fun `a note on the way back out again`() {
        // Both boundaries, so the animator learns where the mixed run begins and ends.
        assertNotNull(Export.sizeChangeNote(sz(4080, 3072), sz(4096, 3072)))
    }

    @Test fun `the note names the sizes in the order they happened`() {
        val n = Export.sizeChangeNote(sz(4080, 3072), sz(4096, 3072))!!
        assertTrue("was -> now, not the reverse",
            n.indexOf("4080x3072") < n.indexOf("4096x3072"))
    }
}
