package com.wanderwildwood.komadori

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class RegistrationTest {

    private val W = 200
    private val H = 160

    /** Textured background, so there is something to match on. */
    private fun scene(shiftX: Int = 0, shiftY: Int = 0, seed: Int = 3): IntArray {
        val rnd = Random(seed)
        val base = IntArray(W * H) { rnd.nextInt(40, 210) }
        if (shiftX == 0 && shiftY == 0) return base
        val out = IntArray(W * H)
        for (y in 0 until H) for (x in 0 until W) {
            val sx = x - shiftX
            val sy = y - shiftY
            out[y * W + x] = if (sx in 0 until W && sy in 0 until H) base[sy * W + sx] else 128
        }
        return out
    }

    /** Draw a solid block, standing in for a puppet, at a position. */
    private fun withSubject(base: IntArray, cx: Int, cy: Int): IntArray {
        val out = base.copyOf()
        for (y in -18..18) for (x in -18..18) {
            val px = cx + x; val py = cy + y
            if (px in 0 until W && py in 0 until H) out[py * W + px] = 250
        }
        return out
    }

    @Test
    fun `identical frames register as no movement`() {
        val a = scene()
        val r = Registration.between(a, a, W, H)!!
        assertTrue("magnitude was ${r.magnitude}", r.magnitude < 0.2f)
        assertTrue(!r.cameraMoved(1f))
    }

    /** The whole point: a bumped tripod is found, and its size is right. */
    @Test
    fun `a bumped camera is detected with the right displacement`() {
        for ((sx, sy) in listOf(3 to 0, 0 to -4, 2 to 2, -5 to 3)) {
            val a = scene()
            val b = scene(sx, sy)
            val r = Registration.between(a, b, W, H)
            assertNotNull("no result for shift $sx,$sy", r)
            r!!
            assertTrue("dx ${r.dx} should be about $sx", abs(r.dx - sx) < 0.6f)
            assertTrue("dy ${r.dy} should be about $sy", abs(r.dy - sy) < 0.6f)
            assertTrue("patches should agree, spread ${r.spread}", r.spread < 0.6f)
            assertTrue("should read as a camera move", r.cameraMoved(1f))
        }
    }

    /**
     * A puppet moving is the normal case and must NOT be reported. This is the
     * failure mode that would make the warning worthless.
     */
    @Test
    fun `a subject moving across a still frame is not a camera move`() {
        val base = scene()
        val a = withSubject(base, 60, 80)
        val b = withSubject(base, 130, 80)     // moved a long way
        val r = Registration.between(a, b, W, H)
        assertNotNull(r)
        assertTrue("a still camera must not read as moved (${r!!.magnitude}px, spread ${r.spread})",
            !r.cameraMoved(1f))
    }

    @Test
    fun `a subject moving while the camera is also bumped still reports the bump`() {
        val a = withSubject(scene(), 60, 80)
        val b = withSubject(scene(4, 0), 100, 80)
        val r = Registration.between(a, b, W, H)!!
        assertTrue("should still see the bump: dx=${r.dx}", abs(r.dx - 4f) < 1.0f)
        assertTrue(r.cameraMoved(1f))
    }

    @Test
    fun `a featureless picture is refused rather than guessed at`() {
        val flat = IntArray(W * H) { 130 }
        assertNull(Registration.between(flat, flat, W, H))
    }

    @Test
    fun `mismatched sizes are refused`() {
        assertNull(Registration.between(IntArray(10), IntArray(W * H), W, H))
        assertNull(Registration.between(IntArray(W * H), IntArray(10), W, H))
    }

    @Test
    fun `an image too small to hold a patch and its search is refused`() {
        val tiny = IntArray(20 * 20) { it % 200 }
        assertNull(Registration.between(tiny, tiny, 20, 20))
    }

    @Test
    fun `the threshold is respected`() {
        val r = Registration.between(scene(), scene(2, 0), W, H)!!
        assertTrue("2px move should trip a 1px threshold", r.cameraMoved(1f))
        assertTrue("2px move should not trip a 6px threshold", !r.cameraMoved(6f))
    }
}
