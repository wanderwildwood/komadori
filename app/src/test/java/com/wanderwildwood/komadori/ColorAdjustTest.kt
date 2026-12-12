package com.wanderwildwood.komadori

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class ColorAdjustTest {

    private fun luma(c: FloatArray) = ColorAdjust.WR * c[0] + ColorAdjust.WG * c[1] + ColorAdjust.WB * c[2]
    private fun run(a: Adjust, r: Float, g: Float, b: Float) =
        ColorAdjust.apply(ColorAdjust.matrix(a), r, g, b)

    @Test
    fun `no adjustment is the identity matrix`() {
        assertArrayEquals(floatArrayOf(
            1f, 0f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f, 0f,
            0f, 0f, 1f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f), ColorAdjust.matrix(Adjust.NONE), 1e-6f)
        assertTrue(Adjust.NONE.isIdentity)
    }

    @Test
    fun `brightness adds its share of full scale to every channel`() {
        val out = run(Adjust(brightness = 0.1f), 50f, 100f, 150f)
        assertArrayEquals(floatArrayOf(75.5f, 125.5f, 175.5f), out, 1e-3f)
    }

    @Test
    fun `contrast pivots on mid grey, as eq does`() {
        val a = Adjust(contrast = 2f)
        assertArrayEquals(floatArrayOf(127.5f, 127.5f, 127.5f), run(a, 127.5f, 127.5f, 127.5f), 1e-3f)
        assertArrayEquals(floatArrayOf(72.5f, 72.5f, 72.5f), run(a, 100f, 100f, 100f), 1e-3f)
        // And clamps where the GPU would.
        assertArrayEquals(floatArrayOf(255f, 255f, 255f), run(a, 200f, 200f, 200f), 1e-3f)
    }

    @Test
    fun `no saturation is grey at the picture's own luma`() {
        val out = run(Adjust(saturation = 0f), 200f, 100f, 50f)
        val y = luma(floatArrayOf(200f, 100f, 50f))
        assertArrayEquals(floatArrayOf(y, y, y), out, 1e-3f)
    }

    @Test
    fun `saturation alone never moves the luma`() {
        for (s in listOf(0f, 0.5f, 1.5f, 2f)) {
            val out = run(Adjust(saturation = s), 120f, 110f, 100f)
            assertEquals("s=$s", luma(floatArrayOf(120f, 110f, 100f)), luma(out), 1e-3f)
        }
    }

    /** The defining property: luma moves exactly as eq moves Y, whatever s is. */
    @Test
    fun `luma follows eq's Y = c(Y - half) + half + b`() {
        val a = Adjust(brightness = -0.05f, contrast = 1.3f, saturation = 0.7f)
        val inp = floatArrayOf(140f, 120f, 90f)
        val y = luma(inp)
        val expected = 1.3f * (y - 127.5f) + 127.5f - 0.05f * 255f
        assertEquals(expected, luma(run(a, inp[0], inp[1], inp[2])), 1e-3f)
    }

    @Test
    fun `the eq filter is written with points whatever the phone's locale`() {
        val was = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("eq=brightness=0.100:contrast=1.250:saturation=0.000",
                ColorAdjust.eq(Adjust(0.1f, 1.25f, 0f)))
        } finally {
            Locale.setDefault(was)
        }
    }

    @Test
    fun `nothing adjusted writes no filter`() {
        assertEquals(emptyList<String>(), ColorAdjust.eqTimeline(listOf(1, 2, 3), List(3) { Adjust.NONE }))
        assertEquals(emptyList<String>(), ColorAdjust.eqTimeline(listOf(1, 2, 3), emptyList()))
    }

    /** Runs merge, and each covers every beat of every hold in it. */
    @Test
    fun `each run is switched on for exactly its own beats`() {
        val a = Adjust(brightness = 0.1f)
        val b = Adjust(saturation = 0f)
        val got = ColorAdjust.eqTimeline(listOf(1, 2, 1, 3, 1), listOf(a, a, Adjust.NONE, b, a))
        assertEquals(listOf(
            "${ColorAdjust.eq(a)}:enable='between(n,0,2)'",
            "${ColorAdjust.eq(b)}:enable='between(n,4,6)'",
            "${ColorAdjust.eq(a)}:enable='between(n,7,7)'",
        ), got)
        // The beats line up with the concat list the command plays.
        val names = (1..5).map { "frame_%04d.jpg".format(it) }
        val files = Export.concatLines(names, listOf(1, 2, 1, 3, 1), 12).filter { it.startsWith("file ") }
        assertEquals(8, files.size)
        assertEquals("file 'frame_0004.jpg'", files[4])
        assertEquals("file 'frame_0004.jpg'", files[6])
        assertEquals("file 'frame_0005.jpg'", files[7])
    }

    @Test
    fun `out-of-range values are held to the controls' ranges`() {
        assertEquals(Adjust(0.5f, 0.25f, 0f), Adjust(9f, -1f, -2f).clamped())
        assertEquals(Adjust(-0.5f, 3f, 3f), Adjust(-9f, 10f, 10f).clamped())
    }

    @Test
    fun `an adjustment survives timing_txt, beside a card`() {
        val m = FrameMeta(card = Card("THE END"), adjust = Adjust(0.05f, 1.2f, 0.8f))
        val line = FrameData.encode(4, m)!!
        assertEquals(4 to m, FrameData.decode(line))
        // Written with points in any locale.
        val was = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertTrue(FrameData.encode(0, FrameMeta(adjust = Adjust(0.05f, 1f, 1f)))!!
                .contains("adj=0.050,1.000,1.000"))
        } finally {
            Locale.setDefault(was)
        }
    }

    @Test
    fun `a damaged adjustment is refused rather than half read`() {
        assertEquals(null, FrameData.decode("fx=1 adj=0.1,1.0"))
        assertEquals(null, FrameData.decode("fx=1 adj=0.1,x,1"))
    }

    @Test
    fun `a stored adjustment is clamped on the way in`() {
        assertEquals(Adjust(0.5f, 1f, 1f), FrameData.decode("fx=0 adj=7,1,1")?.second?.adjust)
    }
}
