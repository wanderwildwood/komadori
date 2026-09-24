package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PullTest {

    /**
     * Both ends must be hit exactly. An eased curve that only approaches the far
     * distance would leave the last frame of the pull softer than the one the
     * animator actually set.
     */
    @Test
    fun `every easing hits both ends exactly`() {
        for (e in Pull.Ease.values()) {
            assertEquals("$e start", 0.4f, Pull.distanceAt(0.4f, 2.5f, 24, 0, e), 1e-6f)
            assertEquals("$e end", 2.5f, Pull.distanceAt(0.4f, 2.5f, 24, 23, e), 1e-6f)
            assertEquals("$e shape(0)", 0f, Pull.shape(0f, e), 1e-6f)
            assertEquals("$e shape(1)", 1f, Pull.shape(1f, e), 1e-6f)
        }
    }

    @Test
    fun `an even pull steps by the same amount every frame`() {
        val from = 0.5f; val to = 2.5f; val frames = 5
        val d = (0 until frames).map { Pull.distanceAt(from, to, frames, it, Pull.Ease.LINEAR) }
        assertEquals(listOf(0.5f, 1.0f, 1.5f, 2.0f, 2.5f), d)
    }

    @Test
    fun `focus never goes backwards along a pull`() {
        for (e in Pull.Ease.values()) {
            var last = Float.NEGATIVE_INFINITY
            for (step in 0 until 40) {
                val d = Pull.distanceAt(0.2f, 3.0f, 40, step, e)
                assertTrue("$e went backwards at $step", d >= last - 1e-6f)
                last = d
            }
        }
    }

    /** A pull toward the camera runs the other way and must behave identically. */
    @Test
    fun `a reversed pull is monotonic too`() {
        var last = Float.POSITIVE_INFINITY
        for (step in 0 until 20) {
            val d = Pull.distanceAt(3.0f, 0.2f, 20, step, Pull.Ease.IN_OUT)
            assertTrue("went backwards at $step", d <= last + 1e-6f)
            last = d
        }
    }

    @Test
    fun `slow start really does start slower than even`() {
        val easeIn = Pull.distanceAt(0f, 1f, 21, 5, Pull.Ease.IN)
        val linear = Pull.distanceAt(0f, 1f, 21, 5, Pull.Ease.LINEAR)
        assertTrue("$easeIn should be behind $linear", easeIn < linear)

        val easeOut = Pull.distanceAt(0f, 1f, 21, 5, Pull.Ease.OUT)
        assertTrue("$easeOut should be ahead of $linear", easeOut > linear)
    }

    @Test
    fun `slow both ends is symmetric about the middle`() {
        for (step in 0..10) {
            val a = Pull.shape(step / 20f, Pull.Ease.IN_OUT)
            val b = Pull.shape(1f - step / 20f, Pull.Ease.IN_OUT)
            assertEquals("not symmetric at $step", 1f, a + b, 1e-5f)
        }
    }

    @Test
    fun `a step past the end is clamped rather than overshooting`() {
        assertEquals(2.5f, Pull.distanceAt(0.4f, 2.5f, 10, 999, Pull.Ease.LINEAR), 1e-6f)
        assertEquals(0.4f, Pull.distanceAt(0.4f, 2.5f, 10, -5, Pull.Ease.LINEAR), 1e-6f)
    }

    @Test
    fun `a one-frame pull is just the destination`() {
        assertEquals(2.5f, Pull.distanceAt(0.4f, 2.5f, 1, 0, Pull.Ease.LINEAR), 1e-6f)
        assertEquals(2.5f, Pull.distanceAt(0.4f, 2.5f, 0, 0, Pull.Ease.LINEAR), 1e-6f)
    }
}
