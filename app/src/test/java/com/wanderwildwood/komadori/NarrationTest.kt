package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NarrationTest {

    private fun film(n: Int, vararg lines: Pair<Int, Int>): List<FrameMeta> =
        MutableList(n) { FrameMeta.NONE }.also { for ((i, id) in lines) it[i] = FrameMeta(voice = id) }

    @Test fun `a line's file is named for its number and is never taken for a frame`() {
        assertEquals("voice_0003.m4a", Narration.fileName(3))
        assertEquals(3, Narration.idOf("voice_0003.m4a"))
        assertEquals(3, Narration.idOf("voice_0003.m4a.gone"))
        assertEquals(12345, Narration.idOf(Narration.fileName(12345)))
        assertNull(Narration.idOf("frame_0003.jpg"))
        assertNull(Narration.idOf("voice_x.m4a"))
        assertNull(Narration.idOf("voice_0000.m4a"))
        assertNull(Narration.idOf("soundtrack.m4a"))
        assertEquals(0, Projects.frameIndex(Narration.fileName(3)))
    }

    @Test fun `a new line's number is past every file and every frame's`() {
        assertEquals(1, Narration.nextId(emptyList(), emptyList()))
        assertEquals(5, Narration.nextId(listOf("voice_0004.m4a", "frame_0009.jpg"), film(3, 1 to 2)))
        // A deleted line's number is not given out again while its file is kept for Undo.
        assertEquals(8, Narration.nextId(listOf("voice_0007.m4a.gone"), film(3, 1 to 2)))
        assertEquals(10, Narration.nextId(listOf("voice_0001.m4a"), film(3, 2 to 9)))
    }

    @Test fun `lines are found on their frames, in the order they start`() {
        assertEquals(listOf(Narration.Line(1, 7), Narration.Line(4, 2)), Narration.lines(film(6, 4 to 2, 1 to 7)))
        assertEquals(emptyList<Narration.Line>(), Narration.lines(film(6)))
        assertEquals(listOf(Narration.Line(1, 7)), Narration.lines(film(6, 4 to 2, 1 to 7), 3))
    }

    @Test fun `a line starts in the movie when its frame does`() {
        val holds = listOf(1, 2, 1, 4, 1, 1)
        val lines = listOf(Narration.Line(0, 1), Narration.Line(3, 2), Narration.Line(5, 3))
        // Twelve pictures a second: a beat is a twelfth.
        val whole = Narration.placed(lines, holds::get, 12, 0..5)
        assertEquals(listOf(Narration.Placed(1, 0L), Narration.Placed(2, Mp4Plan.durationUs(listOf(1, 2, 1), 12)),
            Narration.Placed(3, Mp4Plan.durationUs(listOf(1, 2, 1, 4, 1), 12))), whole)
        // One scene (frames 3 to 5): its own lines, timed from its own first frame.
        assertEquals(listOf(Narration.Placed(2, 0L), Narration.Placed(3, Mp4Plan.durationUs(listOf(4, 1), 12))),
            Narration.placed(lines, holds::get, 12, 3..5))
        assertEquals(emptyList<Narration.Placed>(), Narration.placed(lines, holds::get, 12, 1..2))
    }

    @Test fun `loudness steps go round, and anything else stored is the default`() {
        assertEquals(100, Narration.level(null))
        assertEquals(100, Narration.level(37))
        assertEquals(150, Narration.level(150))
        assertEquals(150, Narration.nextLevel(100))
        assertEquals(25, Narration.nextLevel(200))
        var l = 100
        val seen = HashSet<Int>()
        repeat(Narration.LEVELS.size) { l = Narration.nextLevel(l); seen += l }
        assertEquals(Narration.LEVELS.toSet(), seen)
    }

    @Test fun `a mixed track is made only when there is something to mix`() {
        val one = listOf(Narration.Placed(1, 0L))
        assertFalse(Narration.needsMix(hasSound = true, soundLevel = 100, placed = emptyList()))
        assertFalse(Narration.needsMix(hasSound = false, soundLevel = 50, placed = emptyList()))
        assertTrue(Narration.needsMix(hasSound = true, soundLevel = 50, placed = emptyList()))
        assertTrue(Narration.needsMix(hasSound = false, soundLevel = 100, placed = one))
        assertTrue(Narration.needsMix(hasSound = true, soundLevel = 100, placed = one))
    }

    @Test fun `a line's number is kept in the frame's record and read back`() {
        val m = FrameMeta(voice = 12, scene = "Kitchen")
        assertEquals(3 to m, FrameData.decode(FrameData.encode(3, m)!!))
        assertEquals(0, FrameData.decode("fx=2 label=ah")!!.second.voice)
        assertNull(FrameData.decode("fx=2 voice=-4"))
        assertNull(FrameData.decode("fx=2 voice=x"))
    }

    @Test fun `a kept line file no frame or step names is found, set-aside and other files are not`() {
        val names = listOf("voice_0001.m4a", "voice_0002.m4a", "voice_0003.m4a.gone", "frame_0001.jpg",
            ".voice-recording.m4a", "timing.txt")
        assertEquals(listOf("voice_0002.m4a"), Narration.unnamed(names, setOf(1)))
        assertEquals(emptyList<String>(), Narration.unnamed(names, setOf(1, 2)))
    }
}
