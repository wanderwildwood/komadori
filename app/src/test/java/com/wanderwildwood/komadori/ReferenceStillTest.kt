package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReferenceStillTest {

    @Test fun `the default strength is forty percent and parsing falls back to it`() {
        assertEquals(40, ReferenceStill.DEFAULT_STRENGTH)
        assertEquals(40, ReferenceStill.parseStrength(null))
        assertEquals(40, ReferenceStill.parseStrength("junk"))
        assertEquals(65, ReferenceStill.parseStrength(" 65\n"))
        assertEquals(100, ReferenceStill.parseStrength("900"))
        assertEquals(0, ReferenceStill.parseStrength("-4"))
    }

    @Test fun `strength maps to alpha across the full range`() {
        assertEquals(0, ReferenceStill.alphaFor(0))
        assertEquals(255, ReferenceStill.alphaFor(100))
        assertEquals(102, ReferenceStill.alphaFor(40))
        assertEquals(255, ReferenceStill.alphaFor(500))
    }

    @Test fun `a big picture is downsampled but never below the view`() {
        // 4000 wide for a 1000 view: 4 gives 1000, 8 would give 500.
        assertEquals(4, ReferenceStill.sampleSize(4000, 3000, 1000, 750))
        assertEquals(1, ReferenceStill.sampleSize(800, 600, 1000, 750))
        assertEquals(1, ReferenceStill.sampleSize(1500, 1100, 1000, 750))
        assertEquals(1, ReferenceStill.sampleSize(0, 0, 1000, 750))
        assertEquals(1, ReferenceStill.sampleSize(4000, 3000, 0, 0))
    }

    @Test fun `the decoded size stays at or above the target on both sides`() {
        for (w in listOf(1200, 3000, 4096, 8000)) {
            val s = ReferenceStill.sampleSize(w, w * 3 / 4, 1000, 800)
            assertTrue(w / s >= 1000 || s == 1)
            assertTrue(w * 3 / 4 / s >= 800 || s == 1)
        }
    }

    @Test fun `exif orientations ask for the right turn and mirror`() {
        assertEquals(ReferenceStill.Fix(0, false), ReferenceStill.fixFor(1))
        assertEquals(ReferenceStill.Fix(90, false), ReferenceStill.fixFor(6))
        assertEquals(ReferenceStill.Fix(180, false), ReferenceStill.fixFor(3))
        assertEquals(ReferenceStill.Fix(270, false), ReferenceStill.fixFor(8))
        assertEquals(ReferenceStill.Fix(0, true), ReferenceStill.fixFor(2))
        assertEquals(ReferenceStill.Fix(90, true), ReferenceStill.fixFor(5))
        assertEquals(ReferenceStill.Fix(0, false), ReferenceStill.fixFor(0))
        assertEquals(ReferenceStill.Fix(0, false), ReferenceStill.fixFor(99))
    }

    // The reason for the file's name: every place that lists frames matches this.
    @Test fun `the reference file can never be mistaken for a frame`() {
        assertFalse(ReferenceStill.FILE.startsWith("frame_"))
        assertFalse(ReferenceStill.STRENGTH_FILE.startsWith("frame_"))
        assertEquals(0, Projects.frameIndex(ReferenceStill.FILE))
    }
}
