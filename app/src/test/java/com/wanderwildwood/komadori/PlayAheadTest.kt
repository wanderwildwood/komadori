package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class PlayAheadTest {

    private val freed: MutableList<String> = Collections.synchronizedList(mutableListOf())

    private fun ring(depth: Int = 3) = PlayAhead<String>(depth) { freed.add(it) }

    private fun forward(hi: Int): (Play.Cursor) -> Play.Cursor? = { Play.next(it, false, 0, hi, true) }

    /**
     * Wait until [done] holds, for at most five seconds. The worker runs on its own
     * thread, so a fixed sleep could end before it got there on a loaded build host.
     */
    private fun waitFor(what: String, done: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!done()) {
            assertTrue("timed out waiting for $what", System.currentTimeMillis() < until)
            Thread.sleep(2)
        }
    }

    /** Wait for [index] at the head of the ring, as the clock's ticks do. */
    private fun PlayAhead<String>.await(index: Int, dropEarlier: Boolean = false): PlayAhead.Take<String> {
        val until = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < until) {
            val t = take(index, dropEarlier)
            if (t !is PlayAhead.Take.NotYet) return t
            Thread.sleep(2)
        }
        return PlayAhead.Take.NotYet
    }

    @Test fun `frames come off the ring in the order the clock takes them`() {
        val r = ring()
        r.start(Play.Cursor(1, true), false, { Play.next(it, false, 0, 3, false) }) { "f$it" }
        val seen = (listOf(1, 2, 3, 2, 1, 0, 1)).map { (r.await(it) as PlayAhead.Take.Ready<String>).item }
        assertEquals(listOf("f1", "f2", "f3", "f2", "f1", "f0", "f1"), seen)
        r.stop()
    }

    @Test fun `the ring holds no more than its depth`() {
        val made = Collections.synchronizedList(mutableListOf<Int>())
        val r = ring(depth = 2)
        r.start(Play.Cursor(0, true), false, { Play.next(it, true, 0, 99, false) }) { made.add(it); "f$it" }
        // Two in the ring and one decoded and waiting to go in; the short sleep after
        // gives a worker that ignored the depth the time to decode more.
        waitFor("a full ring") { made.size >= 3 }
        Thread.sleep(100)
        assertTrue("decoded ${made.size}", made.size <= 3)
        r.stop()
        // Everything decoded and never taken is let go of, the waiting one by the worker.
        waitFor("every frame freed") { freed.size >= made.size }
        assertEquals(made.map { "f$it" }.toSet(), freed.toSet())
    }

    @Test fun `another order is reported, not shown`() {
        val r = ring()
        r.start(Play.Cursor(0, true), false, forward(9)) { "f$it" }
        assertTrue(r.await(5) is PlayAhead.Take.Elsewhere)
        r.stop()
    }

    @Test fun `a line drops the frames the clock passed over`() {
        val made = Collections.synchronizedList(mutableListOf<Int>())
        val r = ring()
        r.start(Play.Cursor(0, true), true, forward(9)) { made.add(it); "f$it" }
        // Once 2 is being decoded, 0 and 1 are in the ring.
        waitFor("0 and 1 in the ring") { made.size >= 3 }
        r.floor = 2
        assertEquals("f2", (r.await(2, dropEarlier = true) as PlayAhead.Take.Ready<String>).item)
        assertTrue(freed.containsAll(listOf("f0", "f1")))
        r.stop()
    }

    @Test fun `the worker skips to the floor rather than decoding what will be dropped`() {
        val made = Collections.synchronizedList(mutableListOf<Int>())
        val r = ring(depth = 1)
        r.start(Play.Cursor(0, true), true, forward(20)) { made.add(it); "f$it" }
        waitFor("0 in the ring and 1 waiting") { made.size >= 2 }
        r.floor = 10
        assertEquals("f10", (r.await(10, dropEarlier = true) as PlayAhead.Take.Ready<String>).item)
        r.stop()
        assertFalse("decoded $made", made.any { it in 3..9 })
    }

    @Test fun `a frame that cannot be decoded is ready as nothing`() {
        val r = ring()
        r.start(Play.Cursor(0, true), false, forward(1)) { if (it == 0) error("unreadable") else "f$it" }
        assertNull((r.await(0) as PlayAhead.Take.Ready<String>).item)
        assertEquals("f1", (r.await(1) as PlayAhead.Take.Ready<String>).item)
        r.stop()
    }

    @Test fun `a line's ring that has ended starts again rather than waiting for ever`() {
        val r = ring()
        r.start(Play.Cursor(8, true), true, forward(9)) { "f$it" }
        r.await(8); r.await(9)
        // NotYet until the worker has ended; after that it must not stay waiting.
        waitFor("the ended ring") { r.take(9, true) !is PlayAhead.Take.NotYet }
        assertTrue(r.take(9, true) is PlayAhead.Take.Elsewhere)
    }

    @Test fun `nothing decoded after stop lands, and it is let go of`() {
        val inDecode = CountDownLatch(1)
        val release = CountDownLatch(1)
        val r = ring()
        r.start(Play.Cursor(0, true), false, forward(9)) {
            inDecode.countDown()
            // A decode is not interrupted by stop(), as BitmapFactory's is not.
            val until = System.currentTimeMillis() + 5_000
            while (release.count > 0L && System.currentTimeMillis() < until) Thread.onSpinWait()
            "f$it"
        }
        assertTrue(inDecode.await(5, TimeUnit.SECONDS))
        r.stop()
        assertFalse(r.running)
        release.countDown()
        waitFor("the late frame freed") { freed.isNotEmpty() }
        // A little longer, so a frame wrongly put in the ring would be there to see.
        Thread.sleep(50)
        assertTrue(r.take(0, false) is PlayAhead.Take.Elsewhere)
        assertEquals(listOf("f0"), freed.toList())
    }
}
