package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayTest {

    @Test fun `no marks plays the whole film`() {
        assertEquals(0..9, Play.range(10, null, null))
    }

    @Test fun `one mark alone is not a run`() {
        assertEquals(0..9, Play.range(10, 3, null))
        assertEquals(0..9, Play.range(10, null, 7))
    }

    @Test fun `both marks give the run, in either order`() {
        assertEquals(3..7, Play.range(10, 3, 7))
        assertEquals(3..7, Play.range(10, 7, 3))
    }

    @Test fun `a mark past the end is clamped to the film`() {
        assertEquals(3..9, Play.range(10, 3, 40))
    }

    @Test fun `an empty film has no range`() {
        assertEquals(IntRange.EMPTY, Play.range(0, null, null))
        assertEquals(0, Play.resumeFrom(5, Play.range(0, null, null)))
    }

    // The defect this exists for: Play used to go back to the start every time.
    @Test fun `play resumes from where pause left off`() {
        assertEquals(6, Play.resumeFrom(6, 0..9))
        assertEquals(9, Play.resumeFrom(9, 0..9))
        assertEquals(0, Play.resumeFrom(0, 0..9))
    }

    @Test fun `resuming inside a marked run stays put`() {
        assertEquals(5, Play.resumeFrom(5, 3..7))
    }

    @Test fun `outside the run it starts at the top of the run, not the nearest end`() {
        assertEquals(3, Play.resumeFrom(1, 3..7))
        assertEquals(3, Play.resumeFrom(9, 3..7))
    }

    // ---- short play: the last N frames, for judging the move just made ----

    @Test fun `short play covers the last n frames`() {
        assertEquals(8..19, Play.lastRun(20, 12))
    }

    @Test fun `short play on a film shorter than n is the whole film`() {
        assertEquals(0..4, Play.lastRun(5, 12))
    }

    @Test fun `short play of one frame is that frame`() {
        assertEquals(0..0, Play.lastRun(1, 12))
        assertEquals(19..19, Play.lastRun(20, 1))
    }

    @Test fun `short play of a film with no frames is empty`() {
        assertEquals(IntRange.EMPTY, Play.lastRun(0, 12))
    }

    @Test fun `a short play of zero or fewer still shows something`() {
        // Rather than an empty range, which would be a Play button that does nothing.
        assertEquals(19..19, Play.lastRun(20, 0))
        assertEquals(19..19, Play.lastRun(20, -3))
    }

    @Test fun `short play ignores the marks entirely`() {
        // It is about the frame just taken. A run marked out earlier for some other
        // reason must not narrow it or move it elsewhere in the film.
        assertEquals(8..19, Play.lastRun(20, 12))
        assertEquals(0..3, Play.range(20, 0, 3))
    }

    /** The frames [n] steps of playback show, starting at [from]. */
    private fun walk(from: Play.Cursor, n: Int, loop: Boolean, lo: Int, hi: Int, recording: Boolean = false): List<Int> {
        val out = mutableListOf(from.index)
        var c: Play.Cursor? = from
        repeat(n) { c = c?.let { Play.next(it, loop, lo, hi, recording) }; c?.let { out.add(it.index) } }
        return out
    }

    @Test fun `loop goes round to the start of the run`() {
        assertEquals(listOf(2, 3, 4, 2, 3, 4, 2), walk(Play.Cursor(2, true), 6, loop = true, lo = 2, hi = 4))
    }

    @Test fun `back and forth turns at each end without showing it twice`() {
        assertEquals(listOf(0, 1, 2, 3, 2, 1, 0, 1, 2), walk(Play.Cursor(0, true), 8, loop = false, lo = 0, hi = 3))
    }

    @Test fun `back and forth over two frames swaps them`() {
        assertEquals(listOf(5, 6, 5, 6, 5), walk(Play.Cursor(5, true), 4, loop = false, lo = 5, hi = 6))
    }

    @Test fun `a run of one frame stays on it`() {
        assertEquals(listOf(3, 3, 3), walk(Play.Cursor(3, true), 2, loop = false, lo = 3, hi = 3))
        assertEquals(listOf(3, 3, 3), walk(Play.Cursor(3, true), 2, loop = true, lo = 3, hi = 3))
    }

    @Test fun `the direction turns with the frame`() {
        assertEquals(Play.Cursor(2, false), Play.next(Play.Cursor(3, true), false, 0, 3, false))
        assertEquals(Play.Cursor(1, true), Play.next(Play.Cursor(0, false), false, 0, 3, false))
    }

    @Test fun `a line plays forward once and has nothing after the last frame`() {
        assertEquals(listOf(7, 8, 9), walk(Play.Cursor(7, true), 5, loop = true, lo = 0, hi = 9, recording = true))
        assertNull(Play.next(Play.Cursor(9, true), false, 0, 9, true))
    }

    @Test fun `a frame outside the run comes back into it`() {
        // Past the end, a loop starts again at the top of the run.
        assertEquals(2, Play.next(Play.Cursor(9, true), true, 2, 4, false)?.index)
        // Before the start, back and forth turns there and goes forward.
        assertEquals(Play.Cursor(3, true), Play.next(Play.Cursor(0, false), false, 2, 4, false))
    }
}
