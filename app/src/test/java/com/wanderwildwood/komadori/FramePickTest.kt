package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Frames view's selection, and what is made of it: a pick of any frames, next to
 * each other or not, the orders that cut, delete and move them, the holds set on
 * them, what each edit is called in the film's history, and how a list of frame
 * numbers is read out.
 */
class FramePickTest {

    // ------------------------------------------------------------- picking

    @Test fun `a long press starts the pick with that frame, and taps add and remove`() {
        val p = FramePick(10)
        assertTrue(p.isEmpty)
        assertTrue(p.start(3))
        assertEquals(listOf(3), p.sorted())
        assertTrue(p.toggle(7))
        assertTrue(p.toggle(1))
        // Not next to each other, and in the film's order whatever order they were tapped in.
        assertEquals(listOf(1, 3, 7), p.sorted())
        assertEquals(3, p.size)
        assertTrue(p.has(7))
        assertTrue(p.toggle(3))
        assertEquals(listOf(1, 7), p.sorted())
        assertFalse(p.has(3))
    }

    @Test fun `a frame that is not in the film cannot be picked`() {
        val p = FramePick(4)
        assertFalse(p.toggle(4))
        assertFalse(p.toggle(-1))
        assertFalse(p.start(9))
        assertTrue(p.isEmpty)
        assertFalse(FramePick(0).start(0))
    }

    @Test fun `a drag from the long press picks the run it crosses, and gives back what it leaves`() {
        val p = FramePick(12)
        p.toggle(0)
        p.start(5)
        assertTrue(p.dragging)
        assertTrue(p.dragTo(8))
        assertEquals(listOf(0, 5, 6, 7, 8), p.sorted())
        // Back towards where it began: the run shortens, it is not painted on.
        assertTrue(p.dragTo(6))
        assertEquals(listOf(0, 5, 6), p.sorted())
        // And through to the other side of the start.
        assertTrue(p.dragTo(3))
        assertEquals(listOf(0, 3, 4, 5), p.sorted())
        // Staying on the same frame changes nothing, and says so.
        assertFalse(p.dragTo(3))
        p.endDrag()
        assertFalse(p.dragging)
        assertFalse(p.dragTo(9))
        assertEquals(listOf(0, 3, 4, 5), p.sorted())
    }

    @Test fun `a drag keeps what was picked before it, even where it crosses it`() {
        val p = FramePick(10)
        p.toggle(4)
        p.start(2)
        p.dragTo(6)
        assertEquals(listOf(2, 3, 4, 5, 6), p.sorted())
        p.dragTo(2)
        // Frame 4 was picked before the drag, so pulling back does not take it.
        assertEquals(listOf(2, 4), p.sorted())
    }

    @Test fun `a tap ends a drag that was left open`() {
        val p = FramePick(6)
        p.start(1)
        p.toggle(4)
        assertFalse(p.dragging)
        assertEquals(listOf(1, 4), p.sorted())
    }

    @Test fun `All picks every frame, and none when every frame is picked`() {
        val p = FramePick(5)
        p.toggle(2)
        p.all()
        assertEquals(listOf(0, 1, 2, 3, 4), p.sorted())
        p.all()
        assertTrue(p.isEmpty)
    }

    @Test fun `a film that changes length drops the pick whole`() {
        val p = FramePick(8)
        p.toggle(2); p.toggle(6)
        p.resize(8)
        assertEquals("the same length keeps it", listOf(2, 6), p.sorted())
        // After a cut the numbers name other pictures: a trimmed pick would act on the wrong ones.
        p.resize(6)
        assertTrue(p.isEmpty)
        assertEquals(6, p.count)
        assertFalse(p.toggle(7))
    }

    // ------------------------------------------------------------- orders

    private fun apply(order: List<Int>, film: List<String>) = order.map { film[it] }
    private val film = (1..10).map { "P$it" }

    @Test fun `taking out a pick leaves the others in order`() {
        val order = PickOrders.without(10, listOf(3, 4, 8, 9))
        assertEquals(listOf("P1", "P2", "P3", "P6", "P7", "P8"), apply(order, film))
        // Asked out of order, twice, or with a frame that is not there: the same.
        assertEquals(order, PickOrders.without(10, listOf(9, 3, 8, 4, 4, 12, -1)))
        assertEquals((0 until 10).toList(), PickOrders.without(10, emptyList()))
        assertEquals(emptyList<Int>(), PickOrders.without(3, listOf(0, 1, 2)))
    }

    @Test fun `for one run, taking out is exactly the range cut the app always made`() {
        for (n in 1..7) for (lo in 0 until n) for (hi in lo until n)
            assertEquals("$n: $lo..$hi", Clip.orderAfterDelete(n, lo, hi), PickOrders.without(n, (lo..hi).toList()))
    }

    @Test fun `a move sets the pick down together at the gap, in the order it stood`() {
        // Frames 4, 5, 9 and 10 to after frame 7 (gap 7, counted before the move).
        val order = PickOrders.move(10, listOf(3, 4, 8, 9), 7)
        assertEquals(listOf("P1", "P2", "P3", "P6", "P7", "P4", "P5", "P9", "P10", "P8"), apply(order, film))
        // They land as frames 6 to 9: three frames stood before the gap and stayed.
        assertEquals(5, PickOrders.landing(10, listOf(3, 4, 8, 9), 7))
        // To the start, and to the end.
        assertEquals(listOf("P4", "P9", "P1", "P2", "P3", "P5", "P6", "P7", "P8", "P10"),
            apply(PickOrders.move(10, listOf(8, 3), 0), film))
        assertEquals(0, PickOrders.landing(10, listOf(8, 3), 0))
        assertEquals(listOf("P1", "P3", "P4", "P5", "P6", "P7", "P8", "P9", "P2", "P10"),
            apply(PickOrders.move(10, listOf(1, 9), 10), film))
        assertEquals(8, PickOrders.landing(10, listOf(1, 9), 10))
    }

    @Test fun `every move keeps every frame exactly once`() {
        for (n in 1..6) for (mask in 1 until (1 shl n)) for (gap in 0..n) {
            val picked = (0 until n).filter { mask and (1 shl it) != 0 }
            val order = PickOrders.move(n, picked, gap)
            assertEquals("$n $picked to $gap", (0 until n).toList(), order.sorted())
            // The pick is together, in order, where landing says.
            val at = PickOrders.landing(n, picked, gap)
            assertEquals("$n $picked to $gap", picked, order.subList(at, at + picked.size))
            // And the frames that stayed are in the order they stood.
            val rest = order.filter { it !in picked }
            assertEquals("$n $picked to $gap", rest.sorted(), rest)
        }
    }

    @Test fun `for one run, a move is exactly the range move the app always made`() {
        for (n in 2..7) for (lo in 0 until n) for (hi in lo until n) {
            val len = hi - lo + 1
            if (len == n) continue
            for (gap in 0..n) {
                // Clip counts the place among the frames that stay; a gap inside the run is the run's own start.
                val dest = (0 until gap).count { it !in lo..hi }
                assertEquals("$n: $lo..$hi to gap $gap", Clip.orderAfterMove(n, lo, hi, dest),
                    PickOrders.move(n, (lo..hi).toList(), gap))
            }
        }
    }

    @Test fun `a move to where the pick already is changes nothing`() {
        assertEquals(Clip.identity(8), PickOrders.move(8, listOf(2, 3, 4), 2))
        assertEquals(Clip.identity(8), PickOrders.move(8, listOf(2, 3, 4), 5))
        assertEquals(Clip.identity(8), PickOrders.move(8, listOf(2, 3, 4), 3))
        // Scattered frames are never already together.
        assertFalse(PickOrders.move(8, listOf(2, 4), 3) == Clip.identity(8))
    }

    @Test fun `a hold lands on the picked frames and no other`() {
        val holds = listOf(1, 2, 1, 1, 4, 1)
        assertEquals(listOf(3, 2, 1, 3, 4, 3), PickOrders.holds(holds, listOf(5, 0, 3), 3))
        assertEquals(holds, PickOrders.holds(holds, emptyList(), 3))
        assertEquals(holds, PickOrders.holds(holds, listOf(9), 3))
        // Nothing is ever held for less than one beat.
        assertEquals(listOf(1, 2, 1, 1, 1, 1), PickOrders.holds(holds, listOf(4), 0))
    }

    @Test fun `the holds and the data of the frames that move go with them`() {
        val holds = (1..10).map { it }
        val meta = (1..10).map { FrameMeta(label = "P$it") }
        val order = PickOrders.move(10, listOf(3, 4, 8, 9), 7)
        assertEquals(listOf(1, 2, 3, 6, 7, 4, 5, 9, 10, 8), Clip.holdsAfter(order, holds, emptyList()))
        assertEquals(apply(order, film), FrameData.after(order, meta, emptyList()).map { it.label })
        val cut = PickOrders.without(10, listOf(3, 4, 8, 9))
        assertEquals(listOf(1, 2, 3, 6, 7, 8), Clip.holdsAfter(cut, holds, emptyList()))
        assertEquals(apply(cut, film), FrameData.after(cut, meta, emptyList()).map { it.label })
    }

    // ------------------------------------------------------------- what each is called

    @Test fun `one run keeps the names it had, and a scattered pick is counted`() {
        assertTrue(PickOrders.contiguous(listOf(3, 4, 5)))
        assertTrue(PickOrders.contiguous(listOf(3)))
        assertFalse(PickOrders.contiguous(listOf(3, 5)))
        assertFalse(PickOrders.contiguous(emptyList()))

        assertEquals(History.What(History.Kind.CUT, listOf(4, 6)), PickOrders.whatCut(listOf(3, 4, 5)))
        assertEquals(History.What(History.Kind.CUT_SET, listOf(4, 4)), PickOrders.whatCut(listOf(3, 4, 8, 9)))
        assertEquals(History.What(History.Kind.DELETE, listOf(4)), PickOrders.whatDelete(listOf(3)))
        assertEquals(History.What(History.Kind.DELETE_SET, listOf(4, 2)), PickOrders.whatDelete(listOf(3, 4)))
        assertEquals(History.What(History.Kind.DELETE_SET, listOf(4, 3)), PickOrders.whatDelete(listOf(3, 6, 8)))
        assertEquals(History.What(History.Kind.MOVE_RANGE, listOf(4, 6, 9)), PickOrders.whatMove(listOf(3, 4, 5), 9))
        // To the start there is no frame to be after, so even a run is counted.
        assertEquals(History.What(History.Kind.MOVE_SET, listOf(4, 3, 0)), PickOrders.whatMove(listOf(3, 4, 5), 0))
        assertEquals(History.What(History.Kind.MOVE_SET, listOf(4, 4, 14)), PickOrders.whatMove(listOf(3, 4, 8, 9), 14))
        assertEquals(History.What(History.Kind.HOLD, listOf(4, 6, 3)), PickOrders.whatHold(listOf(3, 4, 5), 3))
        assertEquals(History.What(History.Kind.HOLD_SET, listOf(4, 2, 3)), PickOrders.whatHold(listOf(3, 8), 3))
    }

    @Test fun `the first number of every name is the earliest frame touched, where Undo goes back to`() {
        val picked = listOf(3, 4, 8, 9)
        for (w in listOf(PickOrders.whatCut(picked), PickOrders.whatDelete(picked),
                PickOrders.whatMove(picked, 7), PickOrders.whatHold(picked, 2)))
            assertEquals("$w", 4, w.args.first())
    }

    @Test fun `the new kinds are written to a step and read back like any other`() {
        for (kind in listOf(History.Kind.CUT_SET, History.Kind.DELETE_SET, History.Kind.MOVE_SET, History.Kind.HOLD_SET)) {
            val s = History.Step(History.What(kind, listOf(4, 4, 14)), 6, listOf(0, 2, 4, 5, 1, 3),
                listOf(1, 1, 2, 2, 2, 3), List(6) { FrameMeta(label = "f$it") },
                listOf(1, 2, 2, 3, 1, 2), List(6) { FrameMeta(label = "g$it") })
            assertEquals("$kind", s, History.decodeStep(History.encodeStep(s)))
        }
    }

    // ------------------------------------------------------------- reading numbers out

    private fun listing(numbers: List<Int>, most: Int = 6) =
        PickOrders.listing(numbers, most, { a, b -> "$a and $b" }, { a, k -> "$a and $k more" })

    @Test fun `frame numbers are read out the way they would be said`() {
        assertEquals("4, 5, 9 and 10", listing(listOf(4, 5, 9, 10)))
        assertEquals("7", listing(listOf(7)))
        assertEquals("7 and 8", listing(listOf(8, 7)))
        // Three or more in a row are a run.
        assertEquals("4–7", listing(listOf(4, 5, 6, 7)))
        assertEquals("1, 4–7 and 12", listing(listOf(12, 4, 5, 6, 7, 1)))
        assertEquals("", listing(emptyList()))
        assertEquals("3", listing(listOf(3, 3, 3)))
    }

    @Test fun `a long list ends by counting what it leaves out`() {
        // Seven scattered frames: five named, two counted.
        assertEquals("1, 3, 5, 7, 9 and 2 more", listing(listOf(1, 3, 5, 7, 9, 11, 13)))
        // A run left out counts every frame in it.
        assertEquals("1, 3, 5, 7, 9 and 5 more", listing(listOf(1, 3, 5, 7, 9, 11, 20, 21, 22, 23)))
        assertEquals("1, 3 and 3 more", listing(listOf(1, 3, 5, 7, 9), most = 3))
    }

    // ------------------------------------------------- reverse (12-15)

    @Test fun `reverse turns a run round where it stands, and a scattered pick in its places`() {
        assertEquals(listOf(0, 4, 3, 2, 1, 5), PickOrders.reverse(6, listOf(1, 2, 3, 4)))
        assertEquals(listOf(5, 1, 2, 3, 4, 0), PickOrders.reverse(6, listOf(0, 3, 5)))
        // Out of order, twice, or outside the film: cleaned first.
        assertEquals(listOf(2, 1, 0), PickOrders.reverse(3, listOf(2, 0, 0, 9)))
        assertEquals(History.What(History.Kind.REVERSE, listOf(2, 5)), PickOrders.whatReverse(listOf(1, 2, 3, 4)))
        assertEquals(History.What(History.Kind.REVERSE_SET, listOf(1, 3)), PickOrders.whatReverse(listOf(0, 3, 5)))
    }

    @Test fun `a reversed copy goes in after the run, back to its start, the turn not repeated`() {
        // Frames 2-5 of 7: 1 [2 3 4 5] then 4 3 2, then 6 7.
        val (order, sources) = PickOrders.reversedCopy(7, listOf(1, 2, 3, 4))
        assertEquals(listOf(3, 2, 1), sources)
        assertEquals(listOf(0, 1, 2, 3, 4, -1, -2, -3, 5, 6), order)
        val film = (1..7).map { "F$it" }
        assertEquals(listOf("F1", "F2", "F3", "F4", "F5", "F4", "F3", "F2", "F6", "F7"),
            order.map { if (it >= 0) film[it] else film[sources[-it - 1]] })
        // At the end of the film, and a scattered pick (after its last frame).
        assertEquals(listOf(0, 1, 2, -1, -2) to listOf(1, 0), PickOrders.reversedCopy(3, listOf(0, 1, 2)))
        assertEquals(listOf(0, 1, 2, 3, -1, 4) to listOf(0), PickOrders.reversedCopy(5, listOf(0, 3)))
        // One frame has nothing to come back through.
        assertEquals(emptyList<Int>() to emptyList<Int>(), PickOrders.reversedCopy(5, listOf(2)))
        assertEquals(History.What(History.Kind.REVERSE_COPY, listOf(2, 5)), PickOrders.whatReversedCopy(listOf(1, 2, 3, 4)))
        assertEquals(History.What(History.Kind.REVERSE_COPY_SET, listOf(1, 2)), PickOrders.whatReversedCopy(listOf(0, 3)))
    }
}
