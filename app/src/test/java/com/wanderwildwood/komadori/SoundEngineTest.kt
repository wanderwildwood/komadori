package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Locale

class SoundEngineTest {

    // ---------------------------------------------------------------- timeline

    /** Three frames and one held four beats, at 12fps: the case the export was checked on. */
    private val t = Timeline(listOf(1, 1, 1, 4), 12)

    @Test
    fun `frames start where the holds before them end`() {
        assertEquals(7L, t.beats)
        assertEquals(583_333L, t.durationUs)
        assertEquals(listOf(0L, 83_333L, 166_666L, 250_000L), (0..3).map { t.startUs(it) })
        assertEquals(583_333L, t.endUs(3))
    }

    @Test
    fun `the frame showing at a moment is the one whose beats cover it`() {
        assertEquals(0, t.frameAtUs(0))
        assertEquals(0, t.frameAtUs(83_332))
        assertEquals(1, t.frameAtUs(83_333))
        assertEquals(3, t.frameAtUs(250_000))
        assertEquals(3, t.frameAtUs(583_332))
        assertEquals(-1, t.frameAtUs(583_333))
        assertEquals(-1, t.frameAtUs(-1))
    }

    /** Frame to time and back is the identity, at every rate the app offers. */
    @Test
    fun `every frame's own start maps back to it`() {
        for (fps in listOf(1, 6, 8, 12, 15, 24, 25, 30, 60)) {
            val holds = listOf(1, 3, 2, 1, 5, 1, 1, 4)
            val tl = Timeline(holds, fps)
            for (i in holds.indices) {
                assertEquals("fps $fps frame $i", i, tl.frameAtUs(tl.startUs(i)))
                assertEquals("fps $fps frame $i end", i, tl.frameAtUs(tl.endUs(i) - 1))
            }
        }
    }

    @Test
    fun `it agrees with the beats the MP4 export stamps`() {
        val holds = listOf(2, 1, 3)
        val tl = Timeline(holds, 24)
        var beat = 0L
        for (i in holds.indices) {
            assertEquals(Mp4Plan.ptsUs(beat, 24), tl.startUs(i))
            repeat(holds[i]) { assertEquals(i, tl.frameAtUs(Mp4Plan.ptsUs(beat, 24))); beat++ }
        }
        assertEquals(Mp4Plan.durationUs(holds, 24), tl.durationUs)
    }

    @Test
    fun `an empty film has no frames at any time`() {
        val e = Timeline(emptyList(), 24)
        assertEquals(0L, e.durationUs)
        assertEquals(-1, e.frameAtUs(0))
    }

    // ---------------------------------------------------------------- waveform

    @Test
    fun `peaks keep the loudest sample of each bucket, across channels`() {
        // 1000Hz stereo at 100 buckets a second: 10 sample frames, 20 samples, a bucket.
        val b = PeakBuilder(1000, 2)
        val pcm = ShortArray(40)
        pcm[3] = -32768             // right channel, bucket 0
        pcm[25] = 16384             // bucket 1
        b.add(pcm, 40)
        val p = b.finish()
        assertEquals(2, p.count)
        assertEquals(255, p.at(0))
        assertEquals(16384 * 255 / 32767, p.at(1))
    }

    @Test
    fun `chunks of any size give the same peaks`() {
        val pcm = ShortArray(4410 * 2) { ((it * 37) % 65536 - 32768).toShort() }
        val whole = PeakBuilder(44100, 2).apply { add(pcm, pcm.size) }.finish()
        val bits = PeakBuilder(44100, 2)
        var off = 0
        for (n in listOf(1, 7, 333, 1000, 2, 5000)) {
            val take = minOf(n, pcm.size - off)
            bits.add(pcm.copyOfRange(off, off + take), take)
            off += take
        }
        bits.add(pcm.copyOfRange(off, pcm.size), pcm.size - off)
        assertEquals(whole, bits.finish())
        assertEquals(10, whole.count)   // a tenth of a second
    }

    @Test
    fun `buckets keep to true hundredths at a rate a hundred does not divide`() {
        // Three minutes at 22.05 kHz mono is 18,000 hundredths; 220 frames a bucket made 18,041.
        val b = PeakBuilder(22050, 1)
        val chunk = ShortArray(22050)
        repeat(180) { b.add(chunk, chunk.size) }
        val p = b.finish()
        assertEquals(18_000, p.count)
        assertEquals(180_000_000L, p.durationUs)
        // 11.025 kHz stereo, one second: a hundred buckets.
        val s = PeakBuilder(11025, 2).apply { add(ShortArray(22050), 22050) }.finish()
        assertEquals(100, s.count)
    }

    @Test
    fun `a final part bucket is kept`() {
        val p = PeakBuilder(1000, 1).apply { add(ShortArray(15) { 100 }, 15) }.finish()
        assertEquals(2, p.count)
        assertEquals(20_000L, p.durationUs)
    }

    @Test
    fun `columns never average a click away`() {
        val v = ByteArray(1000)
        v[517] = 200.toByte()
        val cols = Peaks(100, v).columns(10)
        assertEquals(10, cols.size)
        assertEquals(200, cols[5])
        assertEquals(0, cols[4])
        // Wider than the data: every column still maps to a bucket.
        assertEquals(200, Peaks(100, v).columns(5000).maxOrNull())
    }

    @Test
    fun `a frame's slot of the track reads its loudest moment`() {
        val v = ByteArray(100)
        v[10] = 50; v[11] = 90; v[30] = 120
        val p = Peaks(100, v)
        assertEquals(90, p.peakBetween(100_000, 120_000))
        assertEquals(0, p.peakBetween(120_000, 300_000))
        assertEquals(120, p.peakBetween(295_000, 301_000))
        assertEquals(0, p.peakBetween(5, 5))
    }

    @Test
    fun `the cache round-trips and refuses another file's waveform`() {
        val p = Peaks(100, byteArrayOf(1, 2, -1, 0))
        val bytes = Peaks.encode(p, 1234L, 99L)
        assertEquals(p, Peaks.decode(bytes, 1234L, 99L))
        assertNull(Peaks.decode(bytes, 1235L, 99L))
        assertNull(Peaks.decode(bytes, 1234L, 100L))
        assertNull(Peaks.decode(bytes.copyOf(bytes.size - 1), 1234L, 99L))
        assertNull(Peaks.decode(ByteArray(3), 1234L, 99L))
    }

    @Test
    fun `the cache on disk is read back only for its own track`() {
        val dir = Files.createTempDirectory("snd").toFile()
        try {
            val track = File(dir, "soundtrack.m4a").apply { writeBytes(ByteArray(10)) }
            val p = Peaks(100, byteArrayOf(5, 6))
            Soundtrack.writePeaks(dir, track, p)
            assertEquals(p, Soundtrack.cachedPeaks(dir, track))
            assertEquals(track, Soundtrack.find(dir))
            track.writeBytes(ByteArray(11))
            assertNull(Soundtrack.cachedPeaks(dir, track))
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------- marks

    @Test
    fun `marks are frame labels, timed by the holds`() {
        val meta = listOf(FrameMeta(label = "MBP"), FrameMeta.NONE, FrameMeta(label = "O"), FrameMeta(label = "beat"))
        val got = Soundtrack.marks(meta, t)
        assertEquals(listOf(
            Soundtrack.Mark(0, 0L, "MBP"),
            Soundtrack.Mark(2, 166_666L, "O"),
            Soundtrack.Mark(3, 250_000L, "beat"),
        ), got)
    }

    /** A label moves with its frame, through the same orders every range edit makes. */
    @Test
    fun `a mark follows its frame through a move`() {
        val meta = listOf(FrameMeta(label = "A"), FrameMeta.NONE, FrameMeta(label = "E"), FrameMeta.NONE)
        val order = Clip.orderAfterMove(4, 2, 2, 0)
        val moved = FrameData.after(order, meta, emptyList())
        assertEquals("E", moved[0].label)
        assertEquals("A", moved[1].label)
    }

    @Test
    fun `a label survives timing_txt with spaces and symbols`() {
        val m = FrameMeta(label = "ee / wide = loud & 100%")
        assertEquals(9 to m, FrameData.decode(FrameData.encode(9, m)!!))
    }

    // ---------------------------------------------------------------- the command

    @Test
    fun `the command brings the sound in and stops at the film's end`() {
        val (input, output) = Soundtrack.commandArgs("soundtrack.m4a", 583_333L, false)
        assertEquals("-i \"soundtrack.m4a\" ", input)
        assertTrue(output, output.contains("-map 0:v -map 1:a"))
        assertTrue(output, output.contains("-t 0.583333 "))
        val (fromSub, _) = Soundtrack.commandArgs("soundtrack.m4a", 1L, true)
        assertEquals("-i \"../soundtrack.m4a\" ", fromSub)
    }

    @Test
    fun `the duration is written with a point whatever the locale`() {
        val was = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("1.500000", Soundtrack.seconds(1_500_000L))
        } finally {
            Locale.setDefault(was)
        }
    }

    @Test
    fun `only containers that hold AAC are kept as they came`() {
        assertEquals("m4a", Soundtrack.keepExtension("Voice Take 3.M4A"))
        assertEquals("aac", Soundtrack.keepExtension("x.aac"))
        assertNull(Soundtrack.keepExtension("song.mp3"))
        assertNull(Soundtrack.keepExtension("noext"))
        assertNull(Soundtrack.keepExtension(null))
    }
}
