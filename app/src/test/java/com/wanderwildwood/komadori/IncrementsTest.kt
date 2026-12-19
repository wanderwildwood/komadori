package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class IncrementsTest {

    private val line = listOf(0f to 0f, 10f to 0f)
    /** Unevenly sampled, as a finger actually draws: dense then sparse. */
    private val uneven = listOf(0f to 0f, 1f to 0f, 2f to 0f, 3f to 0f, 10f to 0f)
    private val corner = listOf(0f to 0f, 3f to 0f, 3f to 4f)   // length 3 + 4 = 7

    @Test
    fun `length adds the segments`() {
        assertEquals(10f, Increments.length(line), 1e-4f)
        assertEquals(7f, Increments.length(corner), 1e-4f)
        assertEquals(0f, Increments.length(listOf(5f to 5f)), 1e-4f)
    }

    @Test
    fun `the ends are exactly the ends`() {
        assertEquals(0f to 0f, Increments.pointAt(line, 0f))
        assertEquals(10f to 0f, Increments.pointAt(line, 1f)!!.let { it.first to it.second })
        val end = Increments.pointAt(corner, 1f)!!
        assertEquals(3f, end.first, 1e-4f); assertEquals(4f, end.second, 1e-4f)
    }

    @Test
    fun `the middle is measured by distance, not by index`() {
        // Half of 7 is 3.5, which is one unit up the vertical leg.
        val mid = Increments.pointAt(corner, 0.5f)!!
        assertEquals(3f, mid.first, 1e-4f)
        assertEquals(0.5f, mid.second, 1e-4f)
    }

    /**
     * The point of arc length: a path drawn with a slow, dense start and a fast,
     * sparse finish must still tick evenly.
     */
    @Test
    fun `uneven sampling still gives even ticks`() {
        val t = Increments.ticks(uneven, 11, Pull.Ease.LINEAR)
        assertEquals(11, t.size)
        t.forEachIndexed { i, (x, _) ->
            assertEquals("tick $i", i.toFloat(), x, 1e-3f)
        }
    }

    @Test
    fun `even spacing really is even`() {
        val t = Increments.ticks(line, 5, Pull.Ease.LINEAR)
        val gaps = t.zipWithNext { a, b -> sqrt((b.first-a.first).let{it*it} + (b.second-a.second).let{it*it}) }
        gaps.forEach { assertTrue("gap $it", abs(it - 2.5f) < 1e-3f) }
    }

    @Test
    fun `a slow start bunches the early ticks`() {
        val t = Increments.ticks(line, 5, Pull.Ease.IN)
        val first = t[1].first - t[0].first
        val last = t[4].first - t[3].first
        assertTrue("first gap $first should be smaller than last $last", first < last)
        // And it still covers the whole path.
        assertEquals(0f, t.first().first, 1e-4f)
        assertEquals(10f, t.last().first, 1e-4f)
    }

    @Test
    fun `a slow finish is the mirror of a slow start`() {
        val a = Increments.ticks(line, 9, Pull.Ease.IN).map { it.first }
        val b = Increments.ticks(line, 9, Pull.Ease.OUT).map { it.first }
        for (i in a.indices) assertEquals("tick $i", 10f - a[i], b[a.size - 1 - i], 1e-3f)
    }

    @Test
    fun `degenerate paths are handled`() {
        assertNull(Increments.pointAt(emptyList(), 0.5f))
        assertEquals(5f to 5f, Increments.pointAt(listOf(5f to 5f), 0.7f))
        // A path of repeated identical points has no length to walk along.
        assertEquals(2f to 2f, Increments.pointAt(listOf(2f to 2f, 2f to 2f), 0.5f))
        assertTrue(Increments.ticks(listOf(1f to 1f), 5, Pull.Ease.LINEAR).isEmpty())
        assertTrue(Increments.ticks(line, 0, Pull.Ease.LINEAR).isEmpty())
    }

    @Test
    fun `f is clamped rather than extrapolating off the end`() {
        assertEquals(0f to 0f, Increments.pointAt(line, -3f))
        assertEquals(10f to 0f, Increments.pointAt(line, 4f))
    }

    @Test
    fun `a move is complete once, on its last frame`() {
        assertEquals(1 to false, Increments.advance(0, 3))
        assertEquals(3 to true, Increments.advance(2, 3))
        // Frames shot after the move neither count on nor say it again.
        assertEquals(3 to false, Increments.advance(3, 3))
        assertEquals(3 to false, Increments.advance(7, 3))
    }
}
