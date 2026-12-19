package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureWaitTest {
    @Test fun aShortExposureWaitsAboutTheBase() {
        assertEquals(4_000L + (10 + 4 * 10), CaptureWait.ms(4_000L, 10_000_000L, 10_000_000L))
    }

    @Test fun aFourSecondPassBehindOneSecondFramesStillHasTime() {
        val wait = CaptureWait.ms(4_000L, 4_000_000_000L, 1_000_000_000L)
        // Four frames in flight and its own four seconds, with the base on top.
        assertEquals(12_000L, wait)
        assertTrue(wait > 4_000L + 4_000L)
    }

    @Test fun nothingKnownIsTheBase() {
        assertEquals(6_000L, CaptureWait.ms(6_000L, 0L, 0L))
        assertEquals(6_000L, CaptureWait.ms(6_000L, -1L, -5L))
    }
}
