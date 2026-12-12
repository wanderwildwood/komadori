package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Mp4PlanTest {

    private fun d(w: Int, h: Int) = Mp4Plan.Dims(w, h)

    @Test
    fun `no aspect mask keeps the frame whole`() {
        assertEquals(d(4096, 3072), Mp4Plan.deliverySize(d(4096, 3072), 0f))
    }

    /** The same arithmetic as the desktop crop: crop='min(iw,ih*r)':'min(ih,iw/r)'. */
    @Test
    fun `a 16 by 9 mask crops a 4 by 3 frame as the desktop command does`() {
        val r = 16f / 9f
        val got = Mp4Plan.deliverySize(d(4096, 3072), r)
        assertEquals(4096, got.w)
        // 4096 / 1.7777778f is 2303.9999 in floating point; the film is 2304.
        assertEquals(2304, got.h)
        assertEquals(Mp4Plan.Dims(4080, 2295), Mp4Plan.deliverySize(Mp4Plan.Dims(4080, 3072), r))
    }

    @Test
    fun `a square mask takes the short side`() {
        assertEquals(d(3072, 3072), Mp4Plan.deliverySize(d(4096, 3072), 1f))
    }

    @Test
    fun `every rung of the ladder is even and the same shape`() {
        val film = d(4080, 2295)   // tele width, an odd height after a crop
        val ladder = Mp4Plan.sizeLadder(film)
        assertTrue(ladder.isNotEmpty())
        for (r in ladder) {
            assertEquals("odd width in $r", 0, r.w % 2)
            assertEquals("odd height in $r", 0, r.h % 2)
            val a = r.w.toDouble() / r.h
            assertEquals("shape drifted at $r", film.w.toDouble() / film.h, a, 0.01)
        }
        // Largest first, and strictly shrinking.
        for (i in 1 until ladder.size) assertTrue(ladder[i].w < ladder[i - 1].w)
        assertEquals(d(4080, 2294), ladder.first())
    }

    @Test
    fun `the ladder offers a 1920 rung for a film larger than that`() {
        val ladder = Mp4Plan.sizeLadder(d(4096, 2304))
        assertTrue("$ladder", ladder.contains(d(1920, 1080)))
    }

    @Test
    fun `the ladder does not offer 1920 to a film already smaller`() {
        val ladder = Mp4Plan.sizeLadder(d(1280, 720))
        assertEquals(d(1280, 720), ladder.first())
        assertTrue(ladder.none { it.w > 1280 })
    }

    @Test
    fun `odd numbers round down to even`() {
        assertEquals(1080, Mp4Plan.even(1081))
        assertEquals(1080, Mp4Plan.even(1080))
        assertEquals(2, Mp4Plan.even(1))
    }

    @Test
    fun `bitrate grows with size and rate and is clamped`() {
        val fhd24 = Mp4Plan.bitrate(d(1920, 1080), 24)
        assertEquals((1920L * 1080 * 24 * 0.15).toInt(), fhd24)
        assertTrue(Mp4Plan.bitrate(d(1920, 1080), 12) < fhd24)
        assertEquals(2_000_000, Mp4Plan.bitrate(d(160, 120), 1))
        assertEquals(40_000_000, Mp4Plan.bitrate(d(4096, 3072), 60))
        assertEquals(2_000_000, Mp4Plan.bitrate(d(320, 240), 0))
    }

    /**
     * Holds become repeated beats: three frames plus one held four times at 12fps
     * is seven pictures and 0.583333s, the case the desktop export was checked on.
     */
    @Test
    fun `holds become beats and the duration counts every one`() {
        val holds = listOf(1, 1, 1, 4)
        assertEquals(7L, Mp4Plan.beats(holds))
        assertEquals(583_333L, Mp4Plan.durationUs(holds, 12))
    }

    @Test
    fun `a hold below one still plays once`() {
        assertEquals(3L, Mp4Plan.beats(listOf(0, -2, 1)))
    }

    @Test
    fun `beat times sit exactly on the rate`() {
        assertEquals(0L, Mp4Plan.ptsUs(0, 24))
        assertEquals(41_666L, Mp4Plan.ptsUs(1, 24))
        assertEquals(1_000_000L, Mp4Plan.ptsUs(24, 24))
        assertEquals(1_000_000L, Mp4Plan.ptsUs(12, 12))
        // A long film must not overflow: an hour at 60fps.
        assertEquals(3_600_000_000L, Mp4Plan.ptsUs(216_000, 60))
    }

    @Test
    fun `a taller source loses top and bottom, centred`() {
        val c = Mp4Plan.cropFor(d(4096, 3072), d(1920, 1080))
        assertEquals(Mp4Plan.Crop(0, 384, 4096, 2688), c)
    }

    @Test
    fun `a wider source loses its sides, centred`() {
        val c = Mp4Plan.cropFor(d(1920, 1080), d(1080, 1080))
        assertEquals(Mp4Plan.Crop(420, 0, 1500, 1080), c)
    }

    @Test
    fun `a crop never leaves the source`() {
        val cases = listOf(
            d(4096, 3072) to d(1920, 1080),
            d(4080, 3072) to d(4096, 2304),
            d(1920, 1080) to d(1080, 1080),
            d(3072, 4096) to d(1920, 1080),
            d(1920, 1080) to d(1440, 1080),
        )
        for ((src, out) in cases) {
            val c = Mp4Plan.cropFor(src, out)
            assertTrue("$src -> $out: $c", c.left >= 0 && c.top >= 0)
            assertTrue("$src -> $out: $c", c.right <= src.w && c.bottom <= src.h)
            assertEquals("$src -> $out shape", out.w.toDouble() / out.h,
                c.width.toDouble() / c.height, 0.01)
            // Centred to within a pixel.
            assertTrue(kotlin.math.abs(c.left - (src.w - c.right)) <= 1)
            assertTrue(kotlin.math.abs(c.top - (src.h - c.bottom)) <= 1)
        }
    }

    /** The tele frame is sixteen pixels narrower; it is cropped, not stretched. */
    @Test
    fun `a tele frame crops to the film's shape on its own`() {
        val out = d(4080, 2294)
        val c = Mp4Plan.cropFor(d(4080, 3072), out)
        assertEquals(4080, c.width)
        assertEquals(2294, c.height)
    }

    @Test
    fun `the sample size leaves at least the output across the crop`() {
        assertEquals(1, Mp4Plan.sampleSize(d(1920, 1080), d(1920, 1080)))
        assertEquals(2, Mp4Plan.sampleSize(d(4096, 3072), d(1920, 1080)))
        assertEquals(4, Mp4Plan.sampleSize(d(4096, 3072), d(960, 540)))
        for ((src, out) in listOf(d(4096, 3072) to d(1920, 1080), d(4080, 3072) to d(1280, 720))) {
            val s = Mp4Plan.sampleSize(src, out)
            val c = Mp4Plan.cropFor(d(src.w / s, src.h / s), out)
            assertTrue("$src/$s -> $out", c.width >= out.w - 1 && c.height >= out.h - 1)
        }
    }
}
