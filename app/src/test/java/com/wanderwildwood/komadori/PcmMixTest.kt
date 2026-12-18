package com.wanderwildwood.komadori

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ShortBuffer

class PcmMixTest {

    private fun convert(inRate: Int, inCh: Int, outRate: Int, outCh: Int, vararg chunks: ShortArray): ShortArray {
        val c = PcmMix.Converter(inRate, inCh, outRate, outCh)
        val out = ArrayList<Short>()
        for (chunk in chunks) c.feed(chunk, chunk.size) { a, n -> for (i in 0 until n) out.add(a[i]) }
        return out.toShortArray()
    }

    @Test fun `the same rate and channels come through untouched`() {
        val pcm = shortArrayOf(1, -2, 3, -4, 5, -6)
        assertArrayEquals(pcm, convert(44100, 2, 44100, 2, pcm))
        assertArrayEquals(pcm, convert(44100, 2, 44100, 2, shortArrayOf(1, -2), shortArrayOf(3, -4, 5, -6)))
    }

    @Test fun `one channel is given to both, and two are averaged to one`() {
        assertArrayEquals(shortArrayOf(7, 7, -9, -9), convert(44100, 1, 44100, 2, shortArrayOf(7, -9)))
        assertArrayEquals(shortArrayOf(15, -50), convert(44100, 2, 44100, 1, shortArrayOf(10, 20, -100, 0)))
    }

    @Test fun `twice the rate puts a sample half-way between each pair`() {
        val out = convert(22050, 1, 44100, 1, shortArrayOf(0, 100, 200, 300))
        assertArrayEquals(shortArrayOf(0, 50, 100, 150, 200, 250), out)
    }

    @Test fun `half the rate keeps every other sample, across chunks as within one`() {
        val whole = convert(44100, 1, 22050, 1, shortArrayOf(0, 10, 20, 30, 40, 50, 60, 70, 80))
        assertArrayEquals(shortArrayOf(0, 20, 40, 60), whole)
        val split = convert(44100, 1, 22050, 1, shortArrayOf(0, 10, 20), shortArrayOf(30, 40, 50, 60, 70, 80))
        assertArrayEquals(whole, split)
    }

    @Test fun `a second of sound is a second of sound at the new rate`() {
        val second = ShortArray(48000) { (it % 100).toShort() }
        val out = convert(48000, 1, PcmMix.RATE, 2, second)
        // Within a few sample frames of 44100, two samples each.
        assertTrue("${out.size}", out.size / 2 in 44095..44101)
        assertEquals(0, out.size % 2)
    }

    @Test fun `adding holds at the limit, does not wrap`() {
        val dst = ShortBuffer.wrap(shortArrayOf(30000, -30000, 100, 0))
        val added = PcmMix.add(dst, 0, shortArrayOf(10000, -10000, 50, 7), 4, 1f)
        assertEquals(4, added)
        assertArrayEquals(shortArrayOf(Short.MAX_VALUE, Short.MIN_VALUE, 150, 7), dst.array())
    }

    @Test fun `adding at a loudness, and only inside the buffer`() {
        val dst = ShortBuffer.wrap(ShortArray(4))
        assertEquals(2, PcmMix.add(dst, 2, shortArrayOf(100, 200, 300), 3, 0.5f))
        assertArrayEquals(shortArrayOf(0, 0, 50, 100), dst.array())
        // Sound from before the film's first frame is left out, the rest lands in place.
        val early = ShortBuffer.wrap(ShortArray(3))
        assertEquals(2, PcmMix.add(early, -1, shortArrayOf(9, 10, 20, 30), 3, 2f))
        assertArrayEquals(shortArrayOf(20, 40, 0), early.array())
        assertEquals(0, PcmMix.add(early, 3, shortArrayOf(1), 1, 1f))
    }

    @Test fun `time to sample frames and level to loudness`() {
        assertEquals(44100L, PcmMix.framesAt(1_000_000L, 44100))
        assertEquals(0L, PcmMix.framesAt(0L, 44100))
        assertEquals(22050L, PcmMix.framesAt(500_000L, 44100))
        assertEquals(1f, PcmMix.gain(100), 0f)
        assertEquals(0.25f, PcmMix.gain(25), 0f)
        assertEquals(0f, PcmMix.gain(-5), 0f)
    }
}
