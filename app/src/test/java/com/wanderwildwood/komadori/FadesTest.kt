package com.wanderwildwood.komadori

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FadesTest {

    private fun o(i: FadeTo, out: FadeTo, l: FadeLength = FadeLength.ONE) = ExportOptions(Make.MOVIE, i, out, l)

    @Test
    fun `a fade is whole pictures at the film's rate`() {
        assertEquals(6, Fades.frames(FadeLength.HALF, 12))
        assertEquals(12, Fades.frames(FadeLength.ONE, 12))
        assertEquals(24, Fades.frames(FadeLength.TWO, 12))
        assertEquals(12, Fades.frames(FadeLength.HALF, 24))
        assertEquals(48, Fades.frames(FadeLength.TWO, 24))
        // 3.5 pictures rounds up, and a fade is never nothing.
        assertEquals(4, Fades.frames(FadeLength.HALF, 7))
        assertEquals(1, Fades.frames(FadeLength.HALF, 1))
    }

    @Test
    fun `no fade adds no pictures`() {
        val none = o(FadeTo.NONE, FadeTo.NONE)
        assertEquals(0, Fades.framesIn(none, 12))
        assertEquals(0, Fades.framesOut(none, 12))
        assertEquals(24L, Fades.totalBeats(List(24) { 1 }, none, 12))
        assertEquals(0L, Fades.audioOffsetUs(none, 12))
        assertNull(Fades.ffmpegAudioDelay(none, 12))
        assertTrue(Fades.ffmpegFilters(List(24) { 1 }, none, 12).isEmpty())
    }

    @Test
    fun `fades add time to the film`() {
        val holds = List(24) { 1 }   // 2.0 s at 12 fps
        assertEquals(2_000_000L, Fades.durationUs(holds, o(FadeTo.NONE, FadeTo.NONE), 12))
        // One second in and one out: 4.0 s.
        assertEquals(4_000_000L, Fades.durationUs(holds, o(FadeTo.BLACK, FadeTo.WHITE), 12))
        assertEquals(3_000_000L, Fades.durationUs(holds, o(FadeTo.BLACK, FadeTo.NONE), 12))
        assertEquals(3_000_000L, Fades.durationUs(holds, o(FadeTo.NONE, FadeTo.BLACK), 12))
        // Holds count: 24 frames held to 36 beats.
        assertEquals(36L, Fades.totalBeats(List(24) { if (it < 12) 2 else 1 }, o(FadeTo.NONE, FadeTo.NONE), 12))
    }

    @Test
    fun `the sound waits as long as the fade in and not for the fade out`() {
        assertEquals(1_000_000L, Fades.audioOffsetUs(o(FadeTo.BLACK, FadeTo.BLACK), 12))
        assertEquals(500_000L, Fades.audioOffsetUs(o(FadeTo.WHITE, FadeTo.NONE, FadeLength.HALF), 24))
        assertEquals(0L, Fades.audioOffsetUs(o(FadeTo.NONE, FadeTo.BLACK), 12))
        // The first real picture is at the same beat the sound starts on.
        val opts = o(FadeTo.BLACK, FadeTo.NONE, FadeLength.TWO)
        assertEquals(Mp4Plan.ptsUs(Fades.framesIn(opts, 12).toLong(), 12), Fades.audioOffsetUs(opts, 12))
    }

    @Test
    fun `a mixed track runs under the fade out and waits out the fade in`() {
        val holds = List(24) { 1 }   // 2.0 s at 12 fps
        // One second in and one out: the track is the pictures and the fade out.
        val both = o(FadeTo.BLACK, FadeTo.WHITE)
        assertEquals(3_000_000L, Fades.soundUs(holds, both, 12))
        // Started after the fade in, it ends with the file, as the unmixed track does.
        assertEquals(Fades.durationUs(holds, both, 12), Fades.audioOffsetUs(both, 12) + Fades.soundUs(holds, both, 12))
        assertEquals(2_000_000L, Fades.soundUs(holds, o(FadeTo.BLACK, FadeTo.NONE), 12))
        assertEquals(2_000_000L, Fades.soundUs(holds, o(FadeTo.NONE, FadeTo.NONE), 12))
    }

    @Test
    fun `fade weights rise or sink strictly between nothing and the whole picture`() {
        val up = Fades.weights(4, rising = true)
        assertArrayEquals(floatArrayOf(0.2f, 0.4f, 0.6f, 0.8f), up, 1e-6f)
        val down = Fades.weights(4, rising = false)
        assertArrayEquals(floatArrayOf(0.8f, 0.6f, 0.4f, 0.2f), down, 1e-6f)
        for (w in Fades.weights(1, true) + Fades.weights(30, false)) assertTrue(w > 0f && w < 1f)
    }

    @Test
    fun `blending mixes toward the colour and keeps the picture opaque`() {
        val src = intArrayOf(0xFF204060.toInt(), 0xFFFFFFFF.toInt())
        val dst = IntArray(2)
        Fades.blend(src, dst, 0f, 0x000000)
        assertArrayEquals(intArrayOf(0xFF000000.toInt(), 0xFF000000.toInt()), dst)
        Fades.blend(src, dst, 1f, 0x000000)
        assertArrayEquals(src, dst)
        Fades.blend(src, dst, 0f, 0xFFFFFF)
        assertArrayEquals(intArrayOf(-1, -1), dst)
        Fades.blend(src, dst, 0.5f, 0x000000)
        assertEquals(0xFF102030.toInt(), dst[0])
        // Alpha in the source is not carried: the file is opaque.
        Fades.blend(intArrayOf(0x00102030), dst, 1f, 0)
        assertEquals(0xFF, dst[0] ushr 24)
    }

    @Test
    fun `the recipe holds the ends and fades over them`() {
        val holds = List(24) { 1 }
        val f = Fades.ffmpegFilters(holds, o(FadeTo.BLACK, FadeTo.WHITE), 12)
        assertEquals(
            listOf(
                "tpad=start_mode=clone:start_duration=1.000:stop_mode=clone:stop_duration=1.000",
                "fade=t=in:st=0:d=1.000:color=black",
                "fade=t=out:st=3.000:d=1.000:color=white"),
            f)
        val inOnly = Fades.ffmpegFilters(holds, o(FadeTo.WHITE, FadeTo.NONE, FadeLength.HALF), 12)
        assertEquals(listOf("tpad=start_mode=clone:start_duration=0.500",
            "fade=t=in:st=0:d=0.500:color=white"), inOnly)
        assertEquals("adelay=1000:all=1", Fades.ffmpegAudioDelay(o(FadeTo.BLACK, FadeTo.NONE), 12))
    }

    @Test
    fun `the recipe's sound takes the delay and the loudness`() {
        assertNull(Fades.ffmpegSoundFilter(o(FadeTo.NONE, FadeTo.BLACK), 12))
        assertEquals("adelay=1000:all=1", Fades.ffmpegSoundFilter(o(FadeTo.BLACK, FadeTo.NONE), 12))
        val half = o(FadeTo.NONE, FadeTo.NONE).copy(soundLevel = 50)
        assertEquals("volume=0.50", Fades.ffmpegSoundFilter(half, 12))
        val both = o(FadeTo.BLACK, FadeTo.NONE).copy(soundLevel = 150)
        assertEquals("adelay=1000:all=1,volume=1.50", Fades.ffmpegSoundFilter(both, 12))
    }

    @Test
    fun `the sound arguments carry the delay`() {
        val (_, out) = Soundtrack.commandArgs("s.m4a", 4_000_000L, false, "adelay=1000:all=1")
        assertTrue(out, out.contains("-af adelay=1000:all=1 -c:a aac"))
        assertTrue(out.contains("-t 4.000000"))
        val (_, plain) = Soundtrack.commandArgs("s.m4a", 4_000_000L, false)
        assertTrue(!plain.contains("-af"))
    }

    @Test
    fun `the choices are kept as lines and read back`() {
        val a = ExportOptions(Make.GIF, FadeTo.WHITE, FadeTo.BLACK, FadeLength.TWO)
        val back = a.encode().lines().fold(ExportOptions()) { acc, l -> acc.withLine(l) }
        assertEquals(a, back)
        // A hand-edited or unknown value falls back to the plain choice, and other lines are left alone.
        assertEquals(ExportOptions(), ExportOptions().withLine("make=hologram").withLine("fps=12"))
        assertEquals(FadeTo.NONE, ExportOptions().withLine("fadein=purple").fadeIn)
        assertTrue(a.hasFades)
        assertTrue(!ExportOptions().hasFades)
    }
}
