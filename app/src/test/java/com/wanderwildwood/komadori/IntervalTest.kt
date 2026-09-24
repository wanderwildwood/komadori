package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IntervalTest {

    /**
     * The bug this whole file exists for: a shot that takes 800ms must not push the
     * next one 800ms later. Twenty frames at a 2s interval have to land on 2s
     * centres regardless of how long each takes.
     */
    @Test
    fun `slow shots do not accumulate drift`() {
        val step = 2_000L
        val start = 100_000L
        var due = start
        var now = start
        var missed = 0
        val fired = mutableListOf<Long>()

        repeat(20) {
            fired += due
            now = due + 800L          // the shot itself takes 800ms
            val slot = Interval.nextSlot(due, now, step)
            missed += slot.missed
            due = slot.at
            now = slot.at             // the handler wakes exactly on time
        }

        assertEquals(0, missed)
        fired.forEachIndexed { i, at ->
            assertEquals("frame $i", start + i * step, at)
        }
        // Twenty frames span exactly 38s, not 38s plus twenty shutters.
        assertEquals(start + 19 * step, fired.last())
    }

    /** Late wake-ups within one slot must not shift the grid either. */
    @Test
    fun `handler jitter does not shift the grid`() {
        val step = 2_000L
        var due = 0L
        val jitter = listOf(0L, 130L, 12L, 470L, 900L, 40L, 1_100L)
        jitter.forEachIndexed { i, late ->
            val slot = Interval.nextSlot(due, due + late, step)
            assertEquals("after frame $i", due + step, slot.at)
            assertEquals(0, slot.missed)
            due = slot.at
        }
    }

    @Test
    fun `falling a whole slot behind skips it rather than firing a burst`() {
        val step = 2_000L
        // Handled the slot at 0, but did not get back until 5.5s. Both the 2s and
        // the 4s slots went by unfired.
        val slot = Interval.nextSlot(dueAt = 0L, now = 5_500L, step = step)
        assertEquals(2, slot.missed)
        assertEquals(6_000L, slot.at)    // next is the 6s one, still ahead
        assertTrue(slot.at > 5_500L)
    }

    @Test
    fun `a long stall skips every slot it covers and reports the count`() {
        val step = 1_000L
        val slot = Interval.nextSlot(dueAt = 0L, now = 10_400L, step = step)
        assertEquals(11_000L, slot.at)
        assertEquals(10, slot.missed)
        assertTrue("must always be in the future", slot.at > 10_400L)
    }

    /** Landing exactly on the boundary is the off-by-one that hides here. */
    @Test
    fun `a slot due exactly now is treated as past`() {
        val step = 1_000L
        val slot = Interval.nextSlot(dueAt = 0L, now = 1_000L, step = step)
        assertTrue("never schedule for a moment already reached", slot.at > 1_000L)
        assertEquals(2_000L, slot.at)
        assertEquals(1, slot.missed)
    }

    @Test
    fun `the returned slot is always strictly in the future`() {
        val step = 2_000L
        for (now in 0L..20_000L step 137L) {
            val slot = Interval.nextSlot(dueAt = 1_000L, now = now, step = step)
            assertTrue("now=$now gave ${slot.at}", slot.at > now)
            assertEquals("now=$now off-grid", 1_000L, slot.at % step)
        }
    }

    /** Every scheduled slot stays on the original phase, however long the gap. */
    @Test
    fun `skipping preserves the phase of the run`() {
        val step = 3_000L
        val start = 7_777L
        var due = start
        for (now in listOf(8_000L, 20_000L, 20_100L, 60_000L, 60_001L)) {
            val slot = Interval.nextSlot(due, now, step)
            assertEquals("phase drifted", 0L, (slot.at - start) % step)
            due = slot.at
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a zero interval is refused rather than looping forever`() {
        Interval.nextSlot(dueAt = 0L, now = 0L, step = 0L)
    }
}
