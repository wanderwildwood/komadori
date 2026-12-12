package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A frame dragged along the strip, as the numbers the gesture is made of.
 *
 * The drag itself renames nothing: it ends as an order handed to the one renamer.
 * These hold what that order is, that the holds and per-frame data computed from it
 * go with their frames, and that a finger over the strip means the gap it looks like
 * it means. What the renamer does with the order when the process dies part way is
 * in ReorderTest, which runs a dragged order through every kill point.
 */
class StripDragTest {

    private fun <T> moved(list: List<T>, from: Int, to: Int): List<T> =
        list.toMutableList().apply { add(to, removeAt(from)) }

    // ---------------------------------------------------------------- the order

    @Test fun `the first frame dragged to the end, and the last to the front`() {
        assertEquals(listOf(1, 2, 3, 4, 0), StripDrag.order(5, 0, 4))
        assertEquals(listOf(4, 0, 1, 2, 3), StripDrag.order(5, 4, 0))
        // Two frames is the smallest film there is anything to drag in.
        assertEquals(listOf(1, 0), StripDrag.order(2, 0, 1))
        assertEquals(listOf(1, 0), StripDrag.order(2, 1, 0))
    }

    @Test fun `a frame dropped where it already is asks for no order, so nothing is written`() {
        for (n in 1..6) for (i in 0 until n) assertNull("$i of $n", StripDrag.order(n, i, i))
    }

    @Test fun `a position that is not in the film asks for no order`() {
        assertNull(StripDrag.order(5, -1, 2))
        assertNull(StripDrag.order(5, 2, 5))
        assertNull(StripDrag.order(5, 5, 0))
        assertNull(StripDrag.order(1, 0, 0))
        assertNull(StripDrag.order(0, 0, 0))
    }

    @Test fun `every move puts the frame where it was dropped and keeps the rest in order`() {
        for (n in 2..8) for (from in 0 until n) for (to in 0 until n) {
            if (from == to) continue
            val order = StripDrag.order(n, from, to)
            assertNotNull("$from to $to of $n", order)
            order!!
            assertEquals("$from to $to of $n: every frame once", (0 until n).toList(), order.sorted())
            assertEquals("$from to $to of $n: the frame lands there", from, order[to])
            assertEquals("$from to $to of $n: the others keep their order",
                (0 until n).filter { it != from }, order.filter { it != from })
            assertEquals(moved((0 until n).toList(), from, to), order)
        }
    }

    @Test fun `a real move is never the order the film is already in`() {
        for (n in 2..8) for (from in 0 until n) for (to in 0 until n) {
            if (from != to) assertTrue(StripDrag.order(n, from, to) != Clip.identity(n))
        }
    }

    // ------------------------------------------- holds and per-frame data follow

    @Test fun `the hold and the per-frame data go with the frame that moved`() {
        val n = 6
        // Every frame its own hold and its own data, so a slip of one shows.
        val holds = (0 until n).map { 10 + it }
        val meta = (0 until n).map {
            FrameMeta(card = if (it == 2) Card("title") else null, label = "f$it")
        }
        for (from in 0 until n) for (to in 0 until n) {
            val order = StripDrag.order(n, from, to) ?: continue
            assertEquals("$from to $to: holds", moved(holds, from, to),
                Clip.holdsAfter(order, holds, emptyList()))
            assertEquals("$from to $to: per-frame data", moved(meta, from, to),
                FrameData.after(order, meta, emptyList()))
        }
        // Spelled out once: frame 1 (hold 10) dragged to the end.
        val order = StripDrag.order(n, 0, n - 1)!!
        assertEquals(listOf(11, 12, 13, 14, 15, 10), Clip.holdsAfter(order, holds, emptyList()))
        assertEquals(listOf("f1", "f2", "f3", "f4", "f5", "f0"),
            FrameData.after(order, meta, emptyList()).map { it.label })
        // And the title card went with frame 3, one place earlier now.
        assertEquals(Card("title"), FrameData.after(order, meta, emptyList())[1].card)
    }

    @Test fun `this check can fail`() {
        // A drag that moved the pictures and left the holds would look like this.
        val holds = listOf(10, 11, 12, 13)
        val order = StripDrag.order(4, 0, 3)!!
        assertTrue(Clip.holdsAfter(order, holds, emptyList()) != holds)
    }

    // ------------------------------------------------------ the gap under a finger

    private val pad = 118
    private val pitch = 124
    private val spacing = 4

    @Test fun `a finger picks the nearest gap`() {
        // The first child starts at the padding: its leading gap is gap 0.
        assertEquals(0, StripDrag.gapAt(pad.toFloat(), 0, pad, pitch, 5))
        // Left half of a thumbnail is the gap before it, right half the gap after.
        assertEquals(0, StripDrag.gapAt(pad + 61f, 0, pad, pitch, 5))
        assertEquals(1, StripDrag.gapAt(pad + 63f, 0, pad, pitch, 5))
        assertEquals(3, StripDrag.gapAt(pad + 3f * pitch + 10f, 0, pad, pitch, 5))
    }

    @Test fun `a finger past either end of the strip means the end gap`() {
        assertEquals(0, StripDrag.gapAt(-50f, 0, pad, pitch, 5))
        assertEquals(0, StripDrag.gapAt(0f, 0, pad, pitch, 5))
        assertEquals(5, StripDrag.gapAt(5000f, 0, pad, pitch, 5))
        // Nothing laid out, or nothing measured yet.
        assertEquals(0, StripDrag.gapAt(300f, 0, pad, pitch, 0))
        assertEquals(0, StripDrag.gapAt(300f, 0, pad, 0, 5))
    }

    @Test fun `scrolling the strip moves the gap under a still finger`() {
        assertEquals(1, StripDrag.gapAt(pad + 100f, 0, pad, pitch, 10))
        assertEquals(3, StripDrag.gapAt(pad + 100f, 2 * pitch, pad, pitch, 10))
        assertEquals(6, StripDrag.gapAt(pad + 100f, 5 * pitch, pad, pitch, 10))
    }

    @Test fun `the marker is drawn in the gap the finger picked`() {
        for (scroll in listOf(0, 37, 124, 500)) for (g in 0..8) {
            val x = StripDrag.gapX(g, scroll, pad, pitch, spacing)
            // Drawn where a finger would pick the same gap, when it is on screen at all.
            assertEquals("gap $g at scroll $scroll", g, StripDrag.gapAt(x, scroll, pad, pitch, 8))
        }
        // In the middle of the space between two thumbnails: half the spacing back
        // from where the next one starts.
        assertEquals(pad + 2 * pitch - 2f, StripDrag.gapX(2, 0, pad, pitch, spacing), 0.001f)
        assertEquals(pad + 2 * pitch - 2f - 50f, StripDrag.gapX(2, 50, pad, pitch, spacing), 0.001f)
    }

    // ---------------------------------------------------------------- the landing

    @Test fun `frame 12 dropped after 13 lands thirteenth`() {
        val n = 20
        val from = 11                     // frame 12
        val gapFrame = 13                 // the gap ahead of frame 14, which is after 13
        val to = StripDrag.landing(from, gapFrame, n)
        assertEquals(12, to)
        val order = StripDrag.order(n, from, to)!!
        // Frame 13 is twelfth now, and frame 12 follows it.
        assertEquals(12, order[11])
        assertEquals(11, order[12])
        assertEquals(13, order[13])
    }

    @Test fun `the gaps either side of the lifted frame both leave it where it is`() {
        for (n in 1..7) for (from in 0 until n) {
            assertEquals(from, StripDrag.landing(from, from, n))
            assertEquals(from, StripDrag.landing(from, from + 1, n))
            assertNull(StripDrag.order(n, from, StripDrag.landing(from, from, n)))
            assertNull(StripDrag.order(n, from, StripDrag.landing(from, from + 1, n)))
        }
    }

    @Test fun `the first gap is the front of the film and the last gap is its end`() {
        assertEquals(0, StripDrag.landing(4, 0, 9))
        assertEquals(8, StripDrag.landing(4, 9, 9))
        assertEquals(8, StripDrag.landing(0, 9, 9))
        assertEquals(0, StripDrag.landing(8, 0, 9))
        // A gap that is not in the film is held to its ends.
        assertEquals(0, StripDrag.landing(4, -3, 9))
        assertEquals(8, StripDrag.landing(4, 40, 9))
        assertEquals(0, StripDrag.landing(0, 0, 0))
    }

    @Test fun `a frame dropped in a gap ends up just ahead of the frame that gap was ahead of`() {
        for (n in 2..8) for (from in 0 until n) for (gap in 0..n) {
            val to = StripDrag.landing(from, gap, n)
            val order = StripDrag.order(n, from, to)
            if (gap == from || gap == from + 1) { assertNull(order); continue }
            order!!
            assertEquals(from, order[to])
            if (gap < n) assertEquals("$from into gap $gap of $n", gap, order[to + 1])
            else assertEquals("$from into the last gap of $n", n - 1, to)
        }
    }

    // --------------------------------------------------------- scrolling at an edge

    private val width = 1080
    private val edge = 168
    private val max = 60

    @Test fun `the strip stands still while the finger is in the middle`() {
        assertEquals(0, StripDrag.edgeSpeed(width / 2f, width, edge, max))
        assertEquals(0, StripDrag.edgeSpeed(edge.toFloat(), width, edge, max))
        assertEquals(0, StripDrag.edgeSpeed((width - edge).toFloat(), width, edge, max))
    }

    @Test fun `it scrolls towards the edge the finger is at, faster the nearer it is`() {
        assertEquals(-max, StripDrag.edgeSpeed(0f, width, edge, max))
        assertEquals(max, StripDrag.edgeSpeed(width.toFloat(), width, edge, max))
        assertEquals(-max / 2, StripDrag.edgeSpeed(edge / 2f, width, edge, max))
        assertEquals(max / 2, StripDrag.edgeSpeed(width - edge / 2f, width, edge, max))
        var last = 0
        for (x in edge downTo 0 step 8) {
            val v = StripDrag.edgeSpeed(x.toFloat(), width, edge, max)
            assertTrue("at $x: $v after $last", v <= last)
            last = v
        }
        last = 0
        for (x in (width - edge)..width step 8) {
            val v = StripDrag.edgeSpeed(x.toFloat(), width, edge, max)
            assertTrue("at $x: $v after $last", v >= last)
            last = v
        }
    }

    @Test fun `inside the band it never rounds down to standing still`() {
        assertEquals(-1, StripDrag.edgeSpeed(edge - 1f, width, edge, max))
        assertEquals(1, StripDrag.edgeSpeed(width - edge + 1f, width, edge, max))
    }

    @Test fun `a finger off the strip counts as hard against that edge, and never faster than the limit`() {
        assertEquals(-max, StripDrag.edgeSpeed(-400f, width, edge, max))
        assertEquals(max, StripDrag.edgeSpeed(width + 400f, width, edge, max))
    }

    @Test fun `on a strip narrower than both bands each takes half`() {
        val narrow = 200
        assertEquals(-max, StripDrag.edgeSpeed(0f, narrow, edge, max))
        assertEquals(max, StripDrag.edgeSpeed(narrow.toFloat(), narrow, edge, max))
        assertTrue(StripDrag.edgeSpeed(50f, narrow, edge, max) < 0)
        assertTrue(StripDrag.edgeSpeed(150f, narrow, edge, max) > 0)
    }

    @Test fun `nothing measured yet means no scrolling`() {
        assertEquals(0, StripDrag.edgeSpeed(0f, 0, edge, max))
        assertEquals(0, StripDrag.edgeSpeed(0f, width, 0, max))
        assertEquals(0, StripDrag.edgeSpeed(0f, width, edge, 0))
    }
}
