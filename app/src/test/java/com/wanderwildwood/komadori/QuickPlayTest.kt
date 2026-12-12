package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickPlayTest {

    @Test fun `loop is the last n frames once, in order`() {
        assertEquals(listOf(14, 15, 16, 17, 18, 19), QuickPlay.order(20, 6, false))
    }

    @Test fun `back and forth shows the last frame once at the turn and ends on the first`() {
        assertEquals(listOf(17, 18, 19, 18, 17), QuickPlay.order(20, 3, true))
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

    @Test fun `two frames back and forth is there and back`() {
        assertEquals(listOf(0, 1, 0), QuickPlay.order(2, 12, true))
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
}
