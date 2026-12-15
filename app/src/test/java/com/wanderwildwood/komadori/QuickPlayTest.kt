package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickPlayTest {

    @Test fun `a forward pass is the last n frames once, in order`() {
        assertEquals(listOf(14, 15, 16, 17, 18, 19), QuickPlay.order(20, 6, false))
    }

    @Test fun `back and forth shows each end once at its turn, pass after pass`() {
        assertEquals(listOf(17, 18, 19, 18), QuickPlay.order(20, 3, true))
        // Two passes end to end: no frame is shown twice running.
        val twice = QuickPlay.order(20, 3, true) + QuickPlay.order(20, 3, true)
        assertTrue(twice.zipWithNext().none { (a, b) -> a == b })
        assertEquals(listOf(17, 18, 19, 18, 17, 18, 19, 18), twice)
    }

    @Test fun `n larger than the film plays the whole film`() {
        assertEquals(listOf(0, 1, 2), QuickPlay.order(3, 24, false))
    }

    @Test fun `all plays every frame`() {
        assertEquals((0 until 40).toList(), QuickPlay.order(40, 0, false))
    }

    @Test fun `no frames or one frame give nothing to play and a reason`() {
        assertEquals(emptyList<Int>(), QuickPlay.order(0, 12, false))
        assertEquals(emptyList<Int>(), QuickPlay.order(1, 12, true))
        assertEquals(QuickPlay.Refusal.NO_FRAMES, QuickPlay.refusal(0))
        assertEquals(QuickPlay.Refusal.ONE_FRAME, QuickPlay.refusal(1))
        assertNull(QuickPlay.refusal(2))
    }

    @Test fun `two frames back and forth is there and back, over and over`() {
        assertEquals(listOf(0, 1), QuickPlay.order(2, 12, true))
    }

    @Test fun `durations follow the rate and honour holds`() {
        val steps = QuickPlay.plan(5, 3, false, 10) { if (it == 3) 3 else 1 }
        assertEquals(listOf(2, 3, 4), steps.map { it.index })
        assertEquals(listOf(100L, 300L, 100L), steps.map { it.millis })
        assertEquals(500L, QuickPlay.totalMillis(steps))
    }

    @Test fun `a hold below one is treated as one and a zero rate does not divide by zero`() {
        val steps = QuickPlay.plan(3, 2, false, 0) { 0 }
        assertTrue(steps.all { it.millis == 1000L })
    }

    @Test fun `the count choice cycles 6 12 24 all and wraps`() {
        assertEquals(12, QuickPlay.nextCount(6))
        assertEquals(24, QuickPlay.nextCount(12))
        assertEquals(0, QuickPlay.nextCount(24))
        assertEquals(6, QuickPlay.nextCount(0))
        assertEquals(6, QuickPlay.nextCount(99))
    }

    @Test fun `a stored value that is not on offer falls back to 12`() {
        assertEquals(12, QuickPlay.sanitize(7))
        assertEquals(0, QuickPlay.sanitize(0))
    }

    @Test fun `the chip loops by default`() {
        assertEquals(QuickPlay.Mode.LOOP, QuickPlay.DEFAULT_MODE)
        assertTrue(QuickPlay.repeats(QuickPlay.DEFAULT_MODE))
    }

    @Test fun `someone who never chose how it plays gets the loop`() {
        // Before the chip had a mode of its own nothing was stored for it, so every
        // phone that updates reads as not set.
        assertEquals(QuickPlay.Mode.LOOP, QuickPlay.modeFrom(QuickPlay.MODE_NOT_SET))
        assertTrue(QuickPlay.Mode.values().none { it.stored == QuickPlay.MODE_NOT_SET })
    }

    @Test fun `a stored choice is kept, and one this build does not know is the loop`() {
        for (m in QuickPlay.Mode.values()) assertEquals(m, QuickPlay.modeFrom(m.stored))
        assertEquals(QuickPlay.Mode.LOOP, QuickPlay.modeFrom(99))
        // The numbers are what phones have stored: they do not move.
        assertEquals(listOf(0, 1, 2), QuickPlay.Mode.values().map { it.stored })
    }

    @Test fun `the mode choice cycles loop, once, back and forth and wraps`() {
        assertEquals(QuickPlay.Mode.ONCE, QuickPlay.nextMode(QuickPlay.Mode.LOOP))
        assertEquals(QuickPlay.Mode.BACK_FORTH, QuickPlay.nextMode(QuickPlay.Mode.ONCE))
        assertEquals(QuickPlay.Mode.LOOP, QuickPlay.nextMode(QuickPlay.Mode.BACK_FORTH))
    }

    @Test fun `the loop and back and forth start over, and only once ends by itself`() {
        assertTrue(QuickPlay.repeats(QuickPlay.Mode.LOOP))
        assertFalse(QuickPlay.repeats(QuickPlay.Mode.ONCE))
        assertTrue(QuickPlay.repeats(QuickPlay.Mode.BACK_FORTH))
    }

    @Test fun `one pass of each mode is the frames it had before`() {
        val hold = { _: Int -> 1 }
        val forward = QuickPlay.plan(20, 3, false, 10, hold)
        assertEquals(forward, QuickPlay.plan(20, 3, QuickPlay.Mode.LOOP, 10, hold))
        assertEquals(forward, QuickPlay.plan(20, 3, QuickPlay.Mode.ONCE, 10, hold))
        assertEquals(listOf(17, 18, 19, 18),
            QuickPlay.plan(20, 3, QuickPlay.Mode.BACK_FORTH, 10, hold).map { it.index })
        // A loop's pass ends on the last frame, so starting over shows the first again
        // without a frame shown twice at the join.
        assertEquals(19, QuickPlay.plan(20, 3, QuickPlay.Mode.LOOP, 10, hold).last().index)
    }

    @Test fun `a loop's pass ends on the live picture, held as a new frame`() {
        val p = QuickPlay.planToLive(10, 3, QuickPlay.Mode.LOOP, 24, liveHold = 2) { 1 }
        assertEquals(listOf(7, 8, 9, QuickPlay.LIVE), p.map { it.index })
        assertEquals(2000L / 24, p.last().millis)
        assertTrue(p.last().isLive)
    }

    @Test fun `back and forth turns round through the live picture`() {
        val p = QuickPlay.planToLive(10, 4, QuickPlay.Mode.BACK_FORTH, 12, liveHold = 1) { 1 }
        assertEquals(listOf(6, 7, 8, 9, QuickPlay.LIVE, 8, 7), p.map { it.index })
    }

    @Test fun `a single play gets no live step`() {
        val p = QuickPlay.planToLive(10, 3, QuickPlay.Mode.ONCE, 24, liveHold = 1) { 1 }
        assertEquals(listOf(7, 8, 9), p.map { it.index })
    }

    @Test fun `nothing to play stays nothing, live or not`() {
        assertTrue(QuickPlay.planToLive(1, 3, QuickPlay.Mode.LOOP, 24, liveHold = 1) { 1 }.isEmpty())
    }
}
