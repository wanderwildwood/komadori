package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PassesTest {
    private val time = 100_000L..1_000_000_000L
    private val gain = 100..3200

    @Test fun aStopIsTheTimeHalvedOrDoubled() {
        assertEquals(5_000_000L to 400, Passes.settings(10_000_000L, 400, -1, time, gain))
        assertEquals(20_000_000L to 400, Passes.settings(10_000_000L, 400, 1, time, gain))
        assertEquals(40_000_000L to 400, Passes.settings(10_000_000L, 400, 2, time, gain))
    }

    @Test fun whatTheTimeCannotReachTheGainMakesUp() {
        // The longest time is 1 s: two stops up from 0.5 s needs 2 s, so the gain doubles.
        assertEquals(1_000_000_000L to 800, Passes.settings(500_000_000L, 400, 2, time, gain))
        // The shortest is 0.1 ms: two stops down from 0.2 ms reaches it, then the gain halves.
        assertEquals(100_000L to 200, Passes.settings(200_000L, 400, -2, time, gain))
    }

    @Test fun pastBothLimitsItStopsAtThem() {
        assertEquals(100_000L to 100, Passes.settings(100_000L, 100, -2, time, gain))
        assertEquals(1_000_000_000L to 3200, Passes.settings(1_000_000_000L, 3200, 2, time, gain))
    }

    @Test fun unknownRangesAreNotClamped() {
        assertEquals(2_000_000_000L to 400, Passes.settings(500_000_000L, 400, 2, null, null))
    }

    @Test fun theFilmLineReadsOnlyItsChoices() {
        assertEquals(1, Passes.parse("passes=1"))
        assertEquals(2, Passes.parse("passes=2"))
        assertNull(Passes.parse("passes=3"))
        assertNull(Passes.parse("passes=x"))
    }

    @Test fun aCompanionInTheClipboardIsNotAFrame() {
        assertTrue(Passes.isCompanion("clip_0001.orig.jpg"))
        assertTrue(Passes.isCompanion("clip_0001.dark.jpg"))
        assertTrue(Passes.isCompanion("clip_0001.bright.jpg"))
        assertFalse(Passes.isCompanion("clip_0001.jpg"))
    }

    @Test fun passesAreKeptCompanionsWithTheirOwnParkedNames() {
        val kept = Reorder.keptCompanions.map { it.first to it.second }
        assertTrue(Passes.DARK to "dark" in kept)
        assertTrue(Passes.BRIGHT to "bright" in kept)
        assertEquals(".history/s3/a/0002.dark.jpg", Reorder.parkedCompanion(".history/s3/a", 2, "dark"))
    }
}
