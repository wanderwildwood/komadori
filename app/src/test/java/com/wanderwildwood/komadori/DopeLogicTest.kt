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

    private fun tl(vararg holds: Int) = Timeline(holds.toList(), 24)

    @Test
    fun `plan file round trips by beat and skips what it cannot read`() {
        val plan = mapOf(48L to "O", 49L to "a b=c", 60L to "beat")
        assertEquals(plan, DopePlan.decode(DopePlan.encode(plan)))
        assertEquals(mapOf(3L to "E"), DopePlan.decode("beats\njunk\n-1 X\nx Y\n3 E\n3\n"))
        val dir = Files.createTempDirectory("dope").toFile()
        try {
            val t = tl(1, 1)
            assertTrue(DopePlan.read(dir, t).isEmpty())
            assertTrue(DopePlan.write(dir, plan))
            assertEquals(plan, DopePlan.read(dir, t))
            assertEquals("a b=c", DopePlan.nextLabel(dir, List(49) { 1 }, 24))
            assertNull(DopePlan.nextLabel(dir, List(50) { 1 }, 24))
            assertFalse(File(dir, DopePlan.FILE + ".tmp").exists())
            assertTrue(DopePlan.write(dir, emptyMap()))
            assertFalse(File(dir, DopePlan.FILE).exists())
            assertFalse(DopePlan.FILE.startsWith("frame_"))
        } finally { dir.deleteRecursively() }
    }

    @Test
    fun `an old index keyed plan is read once as beats and rewritten`() {
        val dir = Files.createTempDirectory("dope").toFile()
        try {
            // frames 0,1,2 held 1,3,1: 5 beats. Old entries: index 1 (shot, starts beat 1),
            // index 3 (first frame not shot: beat 5), index 5 (beat 7).
            File(dir, DopePlan.FILE).writeText("1 A\n3 O\n5 M\n")
            val read = DopePlan.read(dir, tl(1, 3, 1))
            assertEquals(mapOf(1L to "A", 5L to "O", 7L to "M"), read)
            assertTrue(File(dir, DopePlan.FILE).readText().startsWith("beats\n"))
            assertEquals(read, DopePlan.read(dir, tl(1, 1, 1, 1, 1, 1, 1, 1)))   // not migrated twice
        } finally { dir.deleteRecursively() }
    }

    private val plan = mapOf(8L to "O", 9L to "M", 12L to "E")

    @Test
    fun `a hold change before the plan does not move it against the sound`() {
        // Beats 5 and 6 on the sheet are planned frames 3 and 4 while the film is 5 beats.
        assertEquals(8L, DopePlan.beatOfPlanned(tl(1, 3, 1), 6))
        // Hold of frame 0 grows: the film is 7 beats, the same beat is a different frame index.
        assertEquals(8L, DopePlan.beatOfPlanned(tl(3, 3, 1), 4))
        assertEquals("O", plan[DopePlan.beatOfPlanned(tl(3, 3, 1), 4)])
    }

    @Test
    fun `deleting or inserting an earlier frame leaves beats under the plan to the holds`() {
        val before = tl(1, 1, 1, 1, 1)           // 5 beats; plan beat 8 is planned frame 3 past the end
        val deleted = tl(1, 1, 1, 1)            // one earlier frame gone: 4 beats
        val inserted = tl(1, 1, 1, 1, 1, 1)     // one earlier frame added: 6 beats
        assertEquals(8L, DopePlan.beatOfPlanned(before, 5 + 3))
        assertEquals(8L, DopePlan.beatOfPlanned(deleted, 4 + 4))
        assertEquals(8L, DopePlan.beatOfPlanned(inserted, 6 + 2))
        // and the same plan answers the same label to each
        for (t in listOf(before, deleted, inserted)) {
            val i = t.frames + (8 - t.beats).toInt()
            assertEquals("O", plan[DopePlan.beatOfPlanned(t, i)])
        }
    }

    @Test
    fun `a frame shot over a plan entry takes it, and an entry under a held frame stays`() {
        val (m, rest) = DopePlan.onShot(plan, 8, 9, FrameMeta.NONE)
        assertEquals("O", m.label)
        assertEquals(mapOf(9L to "M", 12L to "E"), rest)
        // nothing at its first beat: the first entry inside the span
        val (m2, rest2) = DopePlan.onShot(plan, 7, 10, FrameMeta.NONE)
        assertEquals("O", m2.label)
        assertEquals(mapOf(9L to "M", 12L to "E"), rest2)
        // a hold spanning two entries takes the first and leaves the second to be shown under it
        val (m3, rest3) = DopePlan.onShot(plan, 8, 11, FrameMeta.NONE)
        assertEquals("O", m3.label)
        assertEquals("M", DopePlan.entryIn(rest3, 8, 11)?.second)
        // a label the frame already has is never overwritten
        val (kept, rest4) = DopePlan.onShot(plan, 8, 9, FrameMeta(label = "A"))
        assertEquals("A", kept.label)
        assertEquals(mapOf(9L to "M", 12L to "E"), rest4)
        // nothing planned there: nothing changes
        val (same, rest5) = DopePlan.onShot(plan, 20, 21, FrameMeta.NONE)
        assertEquals(FrameMeta.NONE, same)
        assertEquals(plan, rest5)
    }

    @Test
    fun `takeFor appends over the film's own end and uses the entry up`() {
        val dir = Files.createTempDirectory("dope").toFile()
        try {
            assertEquals(FrameMeta.NONE, DopePlan.takeFor(dir, listOf(1), 24))
            DopePlan.write(dir, mapOf(2L to "E", 3L to "O"))
            // film of holds [1,1] is 2 beats long: the next frame starts at beat 2
            assertEquals("E", DopePlan.takeFor(dir, listOf(1, 1), 24).label)
            assertEquals(mapOf(3L to "O"), DopePlan.read(dir, tl(1, 1, 1)))
            // a held first frame moves the start beat on
            assertEquals("O", DopePlan.takeFor(dir, listOf(1, 1, 1), 24).label)
        } finally { dir.deleteRecursively() }
    }

    @Test
    fun `the page arranges itself for the sizes that matter and always fits`() {
        val portrait = listOf(360 to 600, 411 to 891)
        val landscape = listOf(600 to 360, 891 to 411)
        for ((w, h) in portrait) {
            val a = DopeArrange.of(w, h)
            assertFalse(a.landscape); assertFalse(a.controlsInHeader); assertEquals(2, a.labelRows)
            assertTrue("$w x $h needs ${a.neededHeightDp()}", a.neededHeightDp() <= h)
        }
        for ((w, h) in landscape) {
            val a = DopeArrange.of(w, h)
            assertTrue(a.landscape); assertTrue(a.controlsInHeader); assertEquals(1, a.labelRows)
            assertTrue(a.pictureHDp < DopeArrange.of(h, w).pictureHDp)
            assertTrue("$w x $h needs ${a.neededHeightDp()}", a.neededHeightDp() <= h)
        }
    }

    @Test
    fun `the control buttons fit the window at every size, the narrow landscapes included`() {
        // The words on the buttons, as strings.xml has them: Stop replaces Play while it plays.
        val labels = listOf("‹", "›", "Play", "Play frame", "−", "+")
        for ((w, h) in listOf(360 to 600, 411 to 891, 600 to 360, 891 to 411, 533 to 320, 640 to 360)) {
            val a = DopeArrange.of(w, h)
            val need = DopeArrange.controlsWidthDp(labels)
            val have = DopeArrange.controlsAvailableDp(a, w)
            assertTrue("$w x $h: controls need $need dp, have $have", need <= have)
            assertTrue("$w x $h tall enough", a.neededHeightDp() <= h)
        }
    }

    @Test
    fun `labels are trimmed, held to a sentence and free of control characters`() {
        assertEquals("O", DopeLogic.cleanLabel("  O \n"))
        assertEquals("hand reaches the cup", DopeLogic.cleanLabel("hand reaches the cup"))
        assertEquals(DopeLogic.NOTE_MAX, DopeLogic.cleanLabel("x".repeat(200)).length)
        assertEquals("", DopeLogic.cleanLabel("   "))
    }

    @Test
    fun `a film with no sound gets room after its end to plan in, and a sound film does not`() {
        val silent = DopeGrid(listOf(1, 1, 1, 1), 12, 0, ahead = DopeLogic.aheadBeats(12, hasSound = false))
        assertEquals(4L + 120L, silent.totalBeats)
        assertEquals(4, silent.shot)
        assertFalse(silent.isShot(4))
        assertEquals(0L, DopeLogic.aheadBeats(24, hasSound = true))
        val sound = DopeGrid(listOf(1, 1, 1, 1), 12, 1_000_000, ahead = DopeLogic.aheadBeats(12, hasSound = true))
        assertEquals(12L, sound.totalBeats)
    }

    @Test
    fun `the sheet reaches past its last note, whatever else is shorter`() {
        // A note at beat 300 of a 4-frame film: the sheet shows it, with room after it.
        val g = DopeGrid(listOf(1, 1, 1, 1), 12, 0, planEnd = 301, ahead = 120)
        assertEquals(421L, g.totalBeats)
        assertEquals(300L, DopePlan.beatOfPlanned(g.timeline, 4 + 296))
        // And a sound shorter than the notes does not hide them.
        assertEquals(301L, DopeGrid(listOf(1, 1, 1, 1), 12, 1_000_000, planEnd = 301).totalBeats)
    }

    @Test
    fun `the camera counts down to a note in shots and says now on the frame itself`() {
        val plan = mapOf(10L to "blink starts", 30L to "hand reaches the cup")
        assertEquals(DopePlan.Cue(3, "blink starts"), DopePlan.cue(plan, 7, 1))
        assertEquals(DopePlan.Cue(1, "blink starts"), DopePlan.cue(plan, 9, 1))
        assertEquals(DopePlan.Cue(0, "blink starts"), DopePlan.cue(plan, 10, 1))
        // Past it, the next one is far off: nothing is said until it is near.
        assertNull(DopePlan.cue(plan, 11, 1))
        assertEquals(DopePlan.Cue(DopeLogic.CUE_AHEAD, "hand reaches the cup"), DopePlan.cue(plan, 30L - DopeLogic.CUE_AHEAD, 1))
        assertNull(DopePlan.cue(plan, 31, 1))
        assertNull(DopePlan.cue(emptyMap(), 0, 1))
    }

    @Test
    fun `on twos the countdown is in shots, and a note inside a hold lands on that frame`() {
        val plan = mapOf(11L to "blink starts")
        // Frames start on 6, 8, 10: the one from 10 holds beats 10 and 11.
        assertEquals(DopePlan.Cue(2, "blink starts"), DopePlan.cue(plan, 6, 2))
        assertEquals(DopePlan.Cue(1, "blink starts"), DopePlan.cue(plan, 8, 2))
        assertEquals(DopePlan.Cue(0, "blink starts"), DopePlan.cue(plan, 10, 2))
        val dir = Files.createTempDirectory("dope").toFile()
        try {
            assertTrue(DopePlan.write(dir, plan))
            assertEquals(DopePlan.Cue(0, "blink starts"), DopePlan.nextCue(dir, List(10) { 1 }, 24, 2))
            // Shot on twos it takes the note; shot on ones the same frame would not.
            assertEquals("", DopePlan.takeFor(dir, List(10) { 1 }, 24).label)
            assertEquals("blink starts", DopePlan.takeFor(dir, List(10) { 1 }, 24, hold = 2).label)
            assertNull(DopePlan.nextCue(dir, List(10) { 1 } + 2, 24, 2))
        } finally { dir.deleteRecursively() }
    }

    @Test
    fun `a long note is cut for the status line and a short one is not`() {
        assertEquals("blink starts", DopeLogic.cueText("blink starts"))
        val cut = DopeLogic.cueText("x".repeat(DopeLogic.NOTE_MAX))
        assertEquals(DopeLogic.CUE_CHARS, cut.length)
        assertTrue(cut.endsWith("…"))
    }

    @Test
    fun `a note runs on to the next note or the edge, and is never narrower than its frame`() {
        // Alone: to the edge of the view.
        assertEquals(400f, DopeLogic.noteRight(10f, 20f, listOf(10f), 400f, 10f, 4f), 0f)
        // Another note at 100: stops just short of it.
        assertEquals(96f, DopeLogic.noteRight(10f, 20f, listOf(10f, 100f, 200f), 400f, 10f, 4f), 0f)
        // A note on the very next frame: its own frame's width still.
        assertEquals(20f, DopeLogic.noteRight(10f, 20f, listOf(10f, 20f), 400f, 10f, 4f), 0f)
        // A sliver of a frame keeps the least width.
        assertEquals(20f, DopeLogic.noteRight(10f, 12f, listOf(10f, 12f), 400f, 10f, 4f), 0f)
    }

    @Test fun `undo of a shot gives its note back to the plan and redo takes it again`() {
        // Three frames held 2, 1, 3 beats; the last, shot on beat 3, took "hand reaches the cup".
        val holds = listOf(2, 1, 3)
        val meta = listOf(FrameMeta.NONE, FrameMeta(label = "look"), FrameMeta(label = "hand reaches the cup"))
        val plan = mapOf(10L to "blink")
        val back = DopePlan.givenBack(plan, holds, meta, kept = 2)
        assertEquals(mapOf(3L to "hand reaches the cup", 10L to "blink"), back)
        // A note the plan already has at that beat is kept.
        assertEquals(mapOf(3L to "other"), DopePlan.givenBack(mapOf(3L to "other"), holds, meta, kept = 2))
        // Redo: the frame is back and takes its note again; a different note there stays.
        assertEquals(plan, DopePlan.takenAgain(back, holds, meta, from = 2))
        assertEquals(mapOf(3L to "other"), DopePlan.takenAgain(mapOf(3L to "other"), holds, meta, from = 2))
    }
}
