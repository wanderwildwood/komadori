package com.wanderwildwood.komadori

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** The recording of an auto-shoot run: written as it arrives, read back the same, and cut short safely. */
class AutoStreamTest {

    private fun picture(i: Int) = ByteArray(40 + i * 7) { (it * 31 + i).toByte() }

    private fun recording(n: Int, config: List<ByteArray> = listOf(byteArrayOf(0, 0, 0, 1, 103), byteArrayOf(0, 0, 0, 1, 104))): ByteArray {
        val out = ByteArrayOutputStream()
        val w = AutoStream.Writer(out)
        w.header(AutoStream.Header("video/avc", 1920, 1440, config))
        // From a buffer larger than the picture, as the recorder's is.
        val scratch = ByteArray(4096)
        for (i in 0 until n) {
            val p = picture(i)
            p.copyInto(scratch)
            w.sample(91_000_000L + i * 41_667L, i % 24 == 0, scratch, p.size)
        }
        w.close()
        return out.toByteArray()
    }

    private fun readAll(bytes: ByteArray): Pair<AutoStream.Header?, List<Triple<Long, Boolean, ByteArray>>> {
        val r = AutoStream.Reader(ByteArrayInputStream(bytes))
        val h = r.header() ?: return null to emptyList()
        val out = mutableListOf<Triple<Long, Boolean, ByteArray>>()
        while (true) {
            val s = r.next() ?: break
            out += Triple(s.ptsUs, s.key, s.bytes.copyOf(s.size))
        }
        return h to out
    }

    @Test fun `what is written is what is read, with the times exactly as recorded`() {
        val (h, samples) = readAll(recording(50))
        assertNotNull(h)
        assertEquals("video/avc", h!!.mime)
        assertEquals(1920 to 1440, h.w to h.h)
        assertEquals(2, h.config.size)
        assertArrayEquals(byteArrayOf(0, 0, 0, 1, 103), h.config[0])
        assertArrayEquals(byteArrayOf(0, 0, 0, 1, 104), h.config[1])
        assertEquals(50, samples.size)
        for ((i, s) in samples.withIndex()) {
            assertEquals(91_000_000L + i * 41_667L, s.first)
            assertEquals(i % 24 == 0, s.second)
            assertArrayEquals("picture $i", picture(i), s.third)
        }
    }

    @Test fun `a recording cut short anywhere gives every whole picture before the cut and stops there`() {
        val whole = recording(12)
        val (_, all) = readAll(whole)
        assertEquals(12, all.size)
        var last = -1
        for (cut in 0 until whole.size) {
            val (h, got) = readAll(whole.copyOf(cut))
            if (h == null) { assertTrue(got.isEmpty()); continue }
            // Never a picture that was not written, never one out of order, never fewer than before.
            assertTrue("cut at $cut gave ${got.size}", got.size <= 12 && got.size >= last.coerceAtLeast(0))
            for ((i, s) in got.withIndex()) assertArrayEquals("cut at $cut, picture $i", picture(i), s.third)
            last = got.size
        }
        assertEquals("one byte short of whole loses only the last picture", 11, last)
    }

    @Test fun `something that is not a recording is not read as one`() {
        assertNull(AutoStream.Reader(ByteArrayInputStream(ByteArray(0))).header())
        assertNull(AutoStream.Reader(ByteArrayInputStream("not a recording at all".toByteArray())).header())
        // A damaged length is the end, not an attempt to read a gigabyte.
        val bytes = recording(3)
        val (_, clean) = readAll(bytes)
        assertEquals(3, clean.size)
        val headerLen = bytes.size - (0 until 3).sumOf { 1 + 8 + 1 + 4 + picture(it).size + 4 }
        val damaged = bytes.copyOf()
        // The second picture's length field.
        val at = headerLen + (1 + 8 + 1 + 4 + picture(0).size + 4) + 1 + 8 + 1
        damaged[at] = 0x7f
        assertEquals(1, readAll(damaged).second.size)
    }

    @Test fun `a recording with nothing for the decoder up front is still a recording`() {
        val (h, samples) = readAll(recording(2, emptyList()))
        assertEquals(0, h!!.config.size)
        assertEquals(2, samples.size)
    }
}
