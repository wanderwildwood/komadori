package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Test

class LengthTest {

    @Test fun `one place and an s, the way Review always wrote it`() {
        assertEquals("4.2s", Length.text(4.2))
        assertEquals("0.2s", Length.text(0.1666))
        assertEquals("75.3s", Length.text(75.3))
    }

    @Test fun `the walkthrough's film reads the same on Review and Export`() {
        // 4 beats at 24fps: Export said 0.17s and Review 0.2s.
        assertEquals("0.2s", Length.of(4, 24))
        assertEquals(Length.of(4, 24), ExportFacts.count(listOf(1, 1, 1, 1), 24).seconds)
        // 11 beats at 8fps, the MP4 that ffprobe measured at 1.375s.
        assertEquals("1.4s", Length.of(11, 8))
    }

    @Test fun `no rate or nothing at all is zero, never NaN`() {
        assertEquals("0.0s", Length.of(10, 0))
        assertEquals("0.0s", Length.text(Double.NaN))
        assertEquals("0.0s", Length.text(-1.0))
    }

    @Test fun `microseconds`() {
        assertEquals("2.5s", Length.ofMicros(2_500_000L))
    }

    @Test fun `the films list writes it the same way`() {
        assertEquals("48 frames · 2.0s · 24fps", Films.subtitle(48, 2.0, 24))
    }
}
