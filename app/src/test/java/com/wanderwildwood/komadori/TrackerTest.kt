package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class TrackerTest {

    private val W = 120
    private val H = 90

    /** A textured background with a distinctive blob drawn at (bx, by). */
    private fun scene(bx: Int, by: Int, gain: Double = 1.0, offset: Int = 0): IntArray {
        val rnd = Random(7)                       // same texture every time
        val f = IntArray(W * H) { rnd.nextInt(60, 100) }
        for (y in -6..6) for (x in -6..6) {
            val px = bx + x; val py = by + y
            if (px !in 0 until W || py !in 0 until H) continue
            // A wedge, so the blob is not rotationally symmetric.
            f[py * W + px] = 40 + (x + 6) * 14 + (y + 6) * 3
        }
        return IntArray(f.size) { ((f[it] * gain).toInt() + offset).coerceIn(0, 255) }
    }

    @Test
    fun `luma of pure colours`() {
        val l = Tracker.luma(intArrayOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFFFF0000.toInt()))
        assertEquals(0, l[0])
        assertTrue("white should be near 255, was ${l[1]}", l[1] >= 250)
        assertTrue("red luma should be around 77, was ${l[2]}", abs(l[2] - 77) <= 2)
    }

    @Test
    fun `patch is refused at the edge rather than clamped`() {
        val f = scene(60, 45)
        assertNotNull(Tracker.patch(f, W, H, 60, 45, 16))
        assertNull("a patch half off the frame is not a patch", Tracker.patch(f, W, H, 2, 45, 16))
        assertNull(Tracker.patch(f, W, H, 60, H - 1, 16))
    }

    @Test
    fun `finds the patch where it already is`() {
        val f = scene(60, 45)
        val t = Tracker.patch(f, W, H, 60, 45, 16)!!
        val m = Tracker.bestMatch(f, W, H, t, 16, 60, 45, radius = 8)!!
        assertEquals(60, m.x)
        assertEquals(45, m.y)
        assertTrue("perfect match should score ~1, was ${m.score}", m.score > 0.99f)
    }

    /** The point of the whole thing: the subject moves, the tracker follows it. */
    @Test
    fun `follows the subject as it moves across the frame`() {
        val first = scene(50, 40)
        val template = Tracker.patch(first, W, H, 50, 40, 16)!!

        var x = 50; var y = 40
        // A hand lifting: a few pixels per frame, up and slightly across.
        for (step in 1..8) {
            val bx = 50 + step * 2
            val by = 40 - step * 3
            val f = scene(bx, by)
            val m = Tracker.bestMatch(f, W, H, template, 16, x, y, radius = 8)!!
            assertTrue("step $step scored only ${m.score}", m.score > 0.9f)
            assertEquals("step $step x", bx, m.x)
            assertEquals("step $step y", by, m.y)
            x = m.x; y = m.y
        }
    }

    /**
     * Practical lights drift. A plain difference score would lose the subject the
     * moment the whole scene got brighter; normalised cross-correlation must not.
     */
    @Test
    fun `survives the whole scene getting brighter`() {
        val first = scene(60, 45)
        val template = Tracker.patch(first, W, H, 60, 45, 16)!!
        val brighter = scene(64, 41, gain = 1.3, offset = 25)
        val m = Tracker.bestMatch(brighter, W, H, template, 16, 60, 45, radius = 8)!!
        assertEquals(64, m.x)
        assertEquals(41, m.y)
        assertTrue("score fell to ${m.score} under a light change", m.score > 0.9f)
    }

    @Test
    fun `a featureless patch is refused rather than matched anywhere`() {
        val flat = IntArray(W * H) { 128 }
        val t = Tracker.patch(flat, W, H, 60, 45, 16)!!
        assertNull("a flat patch has nothing to match on", Tracker.bestMatch(flat, W, H, t, 16, 60, 45, 8))
    }

    @Test
    fun `a subject that left the search window is reported as a poor match`() {
        val first = scene(60, 45)
        val template = Tracker.patch(first, W, H, 60, 45, 16)!!
        // Blob jumps far outside the radius; whatever wins should score poorly.
        val moved = scene(20, 80)
        val m = Tracker.bestMatch(moved, W, H, template, 16, 60, 45, radius = 6)!!
        assertTrue("a lost subject must not look like a good match (${m.score})", m.score < 0.6f)
    }

    @Test
    fun `sharpness falls when the patch is blurred`() {
        val f = scene(60, 45)
        val sharp = Tracker.patch(f, W, H, 60, 45, 16)!!

        // A 3x3 box blur, which is what going out of focus does to fine detail.
        val blurred = IntArray(sharp.size)
        for (y in 0 until 16) for (x in 0 until 16) {
            var sum = 0; var n = 0
            for (dy in -1..1) for (dx in -1..1) {
                val px = x + dx; val py = y + dy
                if (px in 0 until 16 && py in 0 until 16) { sum += sharp[py * 16 + px]; n++ }
            }
            blurred[y * 16 + x] = sum / n
        }

        val a = Tracker.sharpness(sharp, 16)
        val b = Tracker.sharpness(blurred, 16)
        assertTrue("blurring must reduce sharpness ($a -> $b)", b < a * 0.75)
    }

    @Test
    fun `sharpness of a flat patch is zero`() {
        assertEquals(0.0, Tracker.sharpness(IntArray(256) { 200 }, 16), 1e-9)
    }
}
