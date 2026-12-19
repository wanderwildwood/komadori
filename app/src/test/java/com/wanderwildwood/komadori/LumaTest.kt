package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The index arithmetic behind the drift report.
 *
 * This exists because the report named the wrong frame whenever a thumbnail could not
 * be built: unreadable frames were dropped, and the surviving positions were then
 * reported as if they were frame numbers. The caller went on to read that frame's EXIF
 * to explain a jump that had happened somewhere else entirely -- a wrong answer
 * delivered with the same confidence as a right one.
 */
class LumaTest {

    /** (film index, luminance) for every frame, as drift sees them after decoding. */
    private fun pts(vararg p: Pair<Int, Double>) = p.toList()

    @Test fun `too few points has no answer`() {
        assertNull(Luma.worstJump(emptyList()))
        assertNull(Luma.worstJump(pts(0 to 100.0)))
    }

    @Test fun `mean of zero has no answer`() {
        assertNull(Luma.worstJump(pts(0 to 0.0, 1 to 0.0)))
    }

    @Test fun `with every frame readable the numbers are the plain ones`() {
        // 100, 100, 130, 130 -- the jump lands on the third frame, 1-based.
        val d = Luma.worstJump(pts(0 to 100.0, 1 to 100.0, 2 to 130.0, 3 to 130.0))!!
        assertEquals(3, d.worstAt)
        assertEquals(2, d.prevAt)
        assertFalse(d.acrossGap)
    }

    @Test fun `a hole does not shift the frames after it`() {
        // Frame 3 (index 2) could not be read. The jump is between films frames 4 and 5.
        // Compacted, those were positions 3 and 4 of the survivors -- and the report
        // used to say "frame 4", pointing at the frame before the one that jumped.
        val d = Luma.worstJump(pts(0 to 100.0, 1 to 100.0, 3 to 100.0, 4 to 160.0))!!
        assertEquals(5, d.worstAt)
        assertEquals(4, d.prevAt)
        assertFalse(d.acrossGap)
    }

    @Test fun `a jump measured across a hole says so`() {
        // Frames 3 and 4 unreadable; the step compares film frames 2 and 5.
        val d = Luma.worstJump(pts(0 to 100.0, 1 to 100.0, 4 to 200.0))!!
        assertEquals(5, d.worstAt)
        assertEquals(2, d.prevAt)
        assertTrue("two unread frames sit between these", d.acrossGap)
    }

    @Test fun `neighbouring frames are not reported as a gap`() {
        val d = Luma.worstJump(pts(0 to 100.0, 1 to 150.0))!!
        assertEquals(2, d.worstAt)
        assertEquals(1, d.prevAt)
        assertFalse(d.acrossGap)
    }

    @Test fun `the largest step wins, not the first or the last`() {
        val d = Luma.worstJump(pts(0 to 100.0, 1 to 110.0, 2 to 180.0, 3 to 185.0))!!
        assertEquals(3, d.worstAt)
    }

    @Test fun `percent is of the mean`() {
        // values 100 and 200: step 100, mean 150 -> 66.67%
        val d = Luma.worstJump(pts(0 to 100.0, 1 to 200.0))!!
        assertEquals(66.67, d.percent, 0.01)
    }

    @Test fun `a perfectly steady run reports a zero jump, not nothing`() {
        // A steady sequence must still produce a Drift: the review screen prints
        // "Steady: worst jump 0.00%", and a null here would print "Could not measure"
        // -- the same message as a real failure to read the frames.
        val d = Luma.worstJump(pts(0 to 120.0, 1 to 120.0, 2 to 120.0))!!
        assertEquals(0.0, d.percent, 1e-9)
        assertFalse(d.warn)
        assertEquals(2, d.worstAt)
        assertEquals(1, d.prevAt)
    }

    @Test fun `the warning threshold is a strict crossing`() {
        assertFalse(Luma.Drift(Luma.WARN_PERCENT, 2, 1, 9).warn)
        assertTrue(Luma.Drift(Luma.WARN_PERCENT + 0.001, 2, 1, 9).warn)
    }

    @Test fun `a fall counts the same as a rise`() {
        val up = Luma.worstJump(pts(0 to 100.0, 1 to 150.0))!!
        val down = Luma.worstJump(pts(0 to 150.0, 1 to 100.0))!!
        assertEquals(up.percent, down.percent, 1e-9)
        assertEquals(up.worstAt, down.worstAt)
    }

    /** The progress line counts every slot of the film, the holes as well, so it reaches the end. */
    @Test fun `drift reports every frame's position, holes included`() {
        val seen = mutableListOf<Int>()
        assertNull(Luma.drift(listOf(null, null, null)) { seen.add(it) })
        assertEquals(listOf(0, 1, 2), seen)
    }
}
