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

    @Test fun `the first layer keeps the old names and the others are numbered`() {
        assertEquals("reference.jpg", ReferenceStill.fileName(0))
        assertEquals("reference.txt", ReferenceStill.stateName(0))
        assertEquals("reference2.jpg", ReferenceStill.fileName(1))
        assertEquals("reference3.txt", ReferenceStill.stateName(2))
        for (slot in 0 until ReferenceStill.SLOTS) {
            assertEquals(0, Projects.frameIndex(ReferenceStill.fileName(slot)))
            assertEquals(0, Projects.frameIndex(ReferenceStill.stateName(slot)))
        }
        assertEquals(3, ReferenceStill.SLOTS)
    }

    @Test fun `a layer reads its strength and whether it is hidden`() {
        assertEquals(ReferenceStill.Layer(40, true), ReferenceStill.parseLayer(null))
        assertEquals(ReferenceStill.Layer(40, true), ReferenceStill.parseLayer(""))
        // What a film held before layers could hide: only the number.
        assertEquals(ReferenceStill.Layer(65, true), ReferenceStill.parseLayer("65\n"))
        assertEquals(ReferenceStill.Layer(65, false), ReferenceStill.parseLayer("65 off\n"))
        assertEquals(ReferenceStill.Layer(100, false), ReferenceStill.parseLayer(" 900  off "))
        assertEquals(ReferenceStill.Layer(40, true), ReferenceStill.parseLayer("junk"))
    }

    @Test fun `a layer written is the layer read`() {
        for (strength in listOf(0, 1, 40, 99, 100)) for (shown in listOf(true, false)) {
            val l = ReferenceStill.Layer(strength, shown)
            assertEquals(l, ReferenceStill.parseLayer(ReferenceStill.layerText(l)))
        }
        // A shown layer is written exactly as a single reference always was.
        assertEquals("40\n", ReferenceStill.layerText(ReferenceStill.Layer(40, true)))
    }

    @Test fun `the next picture goes in the first empty slot`() {
        assertEquals(0, ReferenceStill.firstFree(emptyList()))
        assertEquals(1, ReferenceStill.firstFree(listOf(0)))
        assertEquals(0, ReferenceStill.firstFree(listOf(1, 2)))
        assertEquals(1, ReferenceStill.firstFree(listOf(0, 2)))
        assertEquals(null, ReferenceStill.firstFree(listOf(0, 1, 2)))
    }

    @Test fun `layers on disk are found, counted and removed one at a time`() {
        val dir = java.nio.file.Files.createTempDirectory("layers").toFile()
        try {
            assertFalse(ReferenceStill.has(dir))
            assertFalse(ReferenceStill.has(null))
            assertEquals(0, ReferenceStill.shownCount(null))
            ReferenceStill.file(dir, 0).writeText("a")
            ReferenceStill.file(dir, 2).writeText("c")
            ReferenceStill.writeLayer(dir, 2, ReferenceStill.Layer(70, false))
            assertEquals(listOf(0, 2), ReferenceStill.slots(dir))
            assertTrue(ReferenceStill.has(dir))
            assertEquals(ReferenceStill.Layer(40, true), ReferenceStill.readLayer(dir, 0))
            assertEquals(ReferenceStill.Layer(70, false), ReferenceStill.readLayer(dir, 2))
            assertEquals(1, ReferenceStill.shownCount(dir))
            ReferenceStill.remove(dir, 0)
            assertEquals(listOf(2), ReferenceStill.slots(dir))
            assertEquals(0, ReferenceStill.shownCount(dir))
            assertEquals(ReferenceStill.Layer(70, false), ReferenceStill.readLayer(dir, 2))
            ReferenceStill.remove(dir, 2)
            assertEquals(emptyList<String>(), dir.list()!!.toList())
        } finally { dir.deleteRecursively() }
    }

    @Test fun `a layer is never held larger than its pixel budget`() {
        // A 12 MP camera picture on a tall phone: the plain rule keeps it whole.
        assertEquals(1, ReferenceStill.sampleSize(4000, 3000, 2400, 2400))
        assertEquals(2, ReferenceStill.sampleWithin(4000, 3000, 2400, 2400))
        // Already small enough: nothing more is taken off.
        assertEquals(1, ReferenceStill.sampleWithin(1600, 1200, 1000, 1000))
        assertEquals(4, ReferenceStill.sampleWithin(4000, 3000, 1000, 750))
        assertEquals(1, ReferenceStill.sampleWithin(0, 0, 1000, 750))
        for (w in listOf(800, 2000, 4000, 8000, 12000)) {
            val s = ReferenceStill.sampleWithin(w, w * 3 / 4, 2400, 2400)
            assertTrue((w / s).toLong() * (w * 3 / 4 / s) <= ReferenceStill.MAX_PIXELS)
        }
    }
}
