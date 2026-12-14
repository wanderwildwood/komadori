package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeadroomTest {

    @Test fun `with no drop measured yet it falls back to storage`() {
        val l = Headroom.estimate(74_000, battNow = 90, battStart = 90, framesSince = 40)
        assertEquals(74_000L, l.frames)
        assertFalse(l.onBattery)
    }

    @Test fun `a tiny sample is not a measurement`() {
        // 1% over 3 frames would extrapolate to a confident, wrong, very large number.
        val l = Headroom.estimate(74_000, battNow = 89, battStart = 90, framesSince = 3)
        assertEquals(74_000L, l.frames)
        assertFalse(l.onBattery)
    }

    @Test fun `once measurable, the battery is the limit on this phone`() {
        // 10% over 100 frames = 0.1%/frame; 50% left is about 500 frames.
        val l = Headroom.estimate(74_000, battNow = 50, battStart = 60, framesSince = 100)
        assertEquals(500L, l.frames)
        assertTrue(l.onBattery)
    }

    @Test fun `a nearly full card still loses to a nearly flat battery`() {
        val l = Headroom.estimate(74_000, battNow = 4, battStart = 60, framesSince = 100)
        assertTrue(l.onBattery)
        assertTrue(l.frames < 20)
    }

    @Test fun `storage wins when it is genuinely the smaller number`() {
        // A nearly full card: 12 frames left on disk, plenty of battery.
        val l = Headroom.estimate(12, battNow = 80, battStart = 90, framesSince = 100)
        assertEquals(12L, l.frames)
        assertFalse(l.onBattery)
    }

    @Test fun `an unreadable battery never produces an estimate`() {
        val l = Headroom.estimate(74_000, battNow = -1, battStart = 90, framesSince = 100)
        assertEquals(74_000L, l.frames)
        assertFalse(l.onBattery)
    }

    /** Twelve frames shot, then a switch from a 500-frame film to a 10-frame one. */
    @Test fun `switching films keeps the frames shot this session`() {
        val start = 488                       // sampled when the 500-frame film had 488
        val after = Headroom.rebase(start, oldCount = 500, newCount = 10)
        assertEquals(12, 10 - after)
        // And back again, with three more shot in between.
        val back = Headroom.rebase(after, oldCount = 13, newCount = 500)
        assertEquals(15, 500 - back)
    }

    @Test fun `a new empty film keeps the count too`() {
        assertEquals(7, 0 - Headroom.rebase(93, oldCount = 100, newCount = 0))
    }

    @Test fun `an Auto shoot run at the end does not shrink the cost of the next shutter frame`() {
        // 20 shutter frames of 3 MB, then 12 video-sized frames of 1 MB from a run.
        val film = List(20) { 3_000_000L } + List(12) { 1_000_000L }
        val sample = Headroom.costliest(film) { it }
        assertEquals(List(5) { 3_000_000L }, sample)
        assertEquals(3_000_000L, Headroom.perFrameBytes(sample, emptyList(), dngOn = false))
    }

    @Test fun `only the last thirty frames are looked at`() {
        // Big frames long ago, then 30 smaller ones: the old size is not held against it.
        val film = List(10) { 9_000_000L } + List(30) { 2_000_000L }
        assertEquals(List(5) { 2_000_000L }, Headroom.costliest(film) { it })
    }

    @Test fun `a short film is measured from what it has`() {
        assertEquals(listOf(4L, 3L), Headroom.costliest(listOf(3L, 4L)) { it })
        assertTrue(Headroom.costliest(emptyList<Long>()) { it }.isEmpty())
    }
}
