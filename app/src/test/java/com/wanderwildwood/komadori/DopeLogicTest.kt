package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DopeLogicTest {

    // 24fps: frames 0,1,2 held 1,3,1 -> beats 0,1,4 and 5 in all.
    private val grid = DopeGrid(listOf(1, 3, 1), 24, 500_000)

    @Test
    fun `time and x map both ways under zoom and scroll`() {
        val pps = DopeLogic.pxPerSec(48f, 480f, 24)   // 48 frames over 480px at 24fps: 240 px/s
        assertEquals(240.0, pps, 1e-9)
        assertEquals(0f, DopeLogic.xOf(1_000_000, 1_000_000, pps), 0.001f)
        assertEquals(120f, DopeLogic.xOf(1_500_000, 1_000_000, pps), 0.001f)
        assertEquals(1_500_000L, DopeLogic.usAt(120f, 1_000_000, pps))
        val zoomed = DopeLogic.pxPerSec(12f, 480f, 24)
        assertEquals(960.0, zoomed, 1e-9)
        // zoom is clamped to 12..240 frames on screen
        assertEquals(DopeLogic.pxPerSec(240f, 480f, 24), DopeLogic.pxPerSec(1000f, 480f, 24), 1e-9)
        assertEquals(DopeLogic.pxPerSec(12f, 480f, 24), DopeLogic.pxPerSec(1f, 480f, 24), 1e-9)
    }

    @Test
    fun `zooming keeps the moment under the finger there`() {
        val old = 240.0
        val new = 480.0
        val scroll = DopeLogic.scrollAfterZoom(100f, 2_000_000, old, new)
        assertEquals(DopeLogic.usAt(100f, 2_000_000, old), DopeLogic.usAt(100f, scroll, new))
    }

    @Test
    fun `scroll is held inside the sheet`() {
        assertEquals(0L, DopeLogic.clampScroll(-5, 10_000_000, 2_000_000))
        assertEquals(8_000_000L, DopeLogic.clampScroll(9_000_000, 10_000_000, 2_000_000))
        assertEquals(0L, DopeLogic.clampScroll(500, 1_000_000, 2_000_000))
    }

    @Test
    fun `cells are as wide as their holds and shot frames come first`() {
        val cells = DopeLogic.cells(grid, 0, 1_000_000)
        assertEquals(listOf(0, 1, 2), cells.take(3).map { it.index })
        assertEquals(listOf(true, true, true), cells.take(3).map { it.shot })
        val beat = 1_000_000L / 24
        assertEquals(3, (cells[1].endUs - cells[1].startUs) / beat)
        assertEquals(cells[1].endUs, cells[2].startUs)
    }

    @Test
    fun `frames beyond the film are empty cells up to the end of the sound`() {
        // 0.5s at 24fps is 12 beats; the film is 5, so 7 more planned frames.
        assertEquals(12L, grid.totalBeats)
        assertEquals(3 + 7, grid.frames)
        val last = DopeLogic.cells(grid, 0, grid.totalUs).last()
        assertEquals(9, last.index)
        assertFalse(last.shot)
        assertEquals(grid.totalUs, last.endUs)
        assertEquals(3, grid.frameAtUs(grid.startUs(3)))
        assertEquals(-1, grid.frameAtUs(grid.totalUs))
    }

    @Test
    fun `a film longer than its sound is not cut`() {
        val g = DopeGrid(listOf(1, 1, 1, 1), 12, 100_000)
        assertEquals(4L, g.totalBeats)
        assertEquals(4, g.frames)
    }

    @Test
    fun `only the visible cells are made`() {
        val big = DopeGrid(List(500) { 1 }, 24, 0)
        val visible = DopeLogic.cells(big, 10_000_000, 11_000_000)
        assertTrue(visible.size in 24..26)
        assertEquals(240, visible.first().index)
    }

    @Test
    fun `numbers go every 6 frames when zoomed in, 12 mid, seconds only far out`() {
        fun numbered(pxPerSec: Double) =
            DopeLogic.ticks(0, 2_000_000, 24, pxPerSec).filter { it.label != null && !it.major }.map { it.beat }
        val near = numbered(24 * 40.0)
        assertTrue(near.containsAll(listOf(6L, 12L, 18L, 30L)) && near.all { it % 6 == 0L })
        // 24fps at 4px a frame: 12 frames are 48px
        val mid = numbered(24 * 4.0)
        assertTrue(mid.all { it % 12 == 0L } && mid.contains(12L) && !mid.contains(6L))
        // 1.2px a frame: seconds only
        assertTrue(numbered(24 * 1.2).isEmpty())
        val secs = DopeLogic.ticks(0, 3_000_000, 24, 24 * 1.2).filter { it.major }
        assertEquals(listOf("0s", "1s", "2s", "3s"), secs.map { it.label })
    }

    @Test
    fun `a tick for every frame when they are wide, fewer when narrow`() {
        assertEquals(24, DopeLogic.ticks(0, 1_000_000, 24, 24 * 10.0).count { it.beat in 0..23 })
        val narrow = DopeLogic.ticks(0, 1_000_000, 24, 24 * 1.2).filter { it.beat in 0..23 }
        assertEquals(listOf(0L, 6L, 12L, 18L), narrow.map { it.beat })
    }

    @Test
    fun `frame numbers on the ruler are one based`() {
        val t = DopeLogic.ticks(0, 1_000_000, 24, 24 * 40.0).first { it.beat == 6L }
        assertEquals("7", t.label)
    }

    @Test
    fun `the peak columns cover the visible span and take the loudest`() {
        val v = ByteArray(300) { 0 }
        v[150] = 200.toByte()           // at 1.5s
        val p = Peaks(100, v)
        // 100 px/s: one pixel is 10ms, one bucket.
        val cols = DopeLogic.columns(p, 1_000_000, 100, 100.0)
        assertEquals(100, cols.size)
        assertEquals(200, cols[50])
        assertEquals(0, cols[49])
        // zoomed out to 10 px/s: one pixel covers ten buckets, and keeps the spike.
        val out = DopeLogic.columns(p, 0, 30, 10.0)
        assertEquals(200, out[15])
        // past the end of the sound: silence
        assertEquals(0, DopeLogic.columns(p, 5_000_000, 10, 100.0).max())
    }

    @Test
    fun `plan file round trips and skips what it cannot read`() {
        val plan = mapOf(48 to "O", 49 to "a b=c", 60 to "beat")
        assertEquals(plan, DopePlan.decode(DopePlan.encode(plan)))
        assertEquals(mapOf(3 to "E"), DopePlan.decode("junk\n-1 X\nx Y\n3 E\n3\n"))
        val dir = Files.createTempDirectory("dope").toFile()
        try {
            assertTrue(DopePlan.read(dir).isEmpty())
            assertTrue(DopePlan.write(dir, plan))
            assertEquals(plan, DopePlan.read(dir))
            assertEquals("a b=c", DopePlan.labelAt(dir, 49))
            assertNull(DopePlan.labelAt(dir, 50))
            assertFalse(File(dir, DopePlan.FILE + ".tmp").exists())
            assertTrue(DopePlan.write(dir, emptyMap()))
            assertFalse(File(dir, DopePlan.FILE).exists())
            // never mistaken for a frame
            assertFalse(DopePlan.FILE.startsWith("frame_"))
        } finally { dir.deleteRecursively() }
    }

    @Test
    fun `a planned label becomes the frame's own when it is shot`() {
        val plan = mapOf(5 to "O", 6 to "M")
        val (m, rest) = DopePlan.onShot(plan, 5, FrameMeta.NONE)
        assertEquals("O", m.label)
        assertEquals(mapOf(6 to "M"), rest)
        // a label the frame already has wins; the plan entry is still used up
        val (kept, rest2) = DopePlan.onShot(plan, 5, FrameMeta(label = "A"))
        assertEquals("A", kept.label)
        assertEquals(mapOf(6 to "M"), rest2)
        // nothing planned: nothing changes
        val (same, rest3) = DopePlan.onShot(plan, 9, FrameMeta.NONE)
        assertEquals(FrameMeta.NONE, same)
        assertEquals(plan, rest3)
    }

    @Test
    fun `takeFor reads and uses up the plan on disk`() {
        val dir = Files.createTempDirectory("dope").toFile()
        try {
            assertEquals(FrameMeta.NONE, DopePlan.takeFor(dir, 0))
            DopePlan.write(dir, mapOf(2 to "E", 3 to "O"))
            assertEquals("E", DopePlan.takeFor(dir, 2).label)
            assertEquals(mapOf(3 to "O"), DopePlan.read(dir))
        } finally { dir.deleteRecursively() }
    }

    @Test
    fun `labels are trimmed, held to twelve characters and free of control characters`() {
        assertEquals("O", DopeLogic.cleanLabel("  O \n"))
        assertEquals("abcdefghijkl", DopeLogic.cleanLabel("abcdefghijklmnop"))
        assertEquals("", DopeLogic.cleanLabel("   "))
    }
}
