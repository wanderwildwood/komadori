package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class FilmEditsTest {

    /** A stand-in for the main thread: this test's own thread, and a queue of what is posted to it. */
    private val mainThread: Thread = Thread.currentThread()
    private val posted = LinkedBlockingQueue<Runnable>()
    private val edits = FilmEdits(post = { posted.add(it) }, onMain = { Thread.currentThread() === mainThread })

    /** Run what is posted to the main thread until [done] holds, for at most five seconds. */
    private fun loopUntil(what: String, done: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!done()) {
            assertTrue("timed out waiting for $what", System.currentTimeMillis() < until)
            posted.poll(5, TimeUnit.MILLISECONDS)?.run()
        }
    }

    @Test fun the_work_runs_off_the_main_thread_and_lands_on_it() {
        var workOn: Thread? = null
        var landedOn: Thread? = null
        var got = 0
        edits.run({ workOn = Thread.currentThread(); 42 }) { landedOn = Thread.currentThread(); got = it }
        assertTrue("in flight until it lands", edits.running)
        loopUntil("the landing") { landedOn != null }
        assertFalse(workOn === mainThread)
        assertSame(mainThread, landedOn)
        assertEquals(42, got)
        assertFalse(edits.running)
    }

    @Test fun edits_run_one_after_another_in_the_order_asked() {
        val order = Collections.synchronizedList(mutableListOf<String>())
        val gate = CountDownLatch(1)
        edits.run({ gate.await(5, TimeUnit.SECONDS); order.add("first work") }) { order.add("first landed") }
        edits.run({ order.add("second work") }) { order.add("second landed") }
        Thread.sleep(30)
        assertEquals("the second waits for the first", emptyList<String>(), order.toList())
        gate.countDown()
        loopUntil("both landings") { order.size == 4 }
        assertEquals(listOf("first work", "second work"), order.filter { it.endsWith("work") })
        assertTrue(order.indexOf("first landed") < order.indexOf("second landed"))
    }

    @Test fun the_worker_hands_a_job_to_the_main_thread_and_waits_for_its_answer() {
        val seen = Collections.synchronizedList(mutableListOf<String>())
        var answer = 0
        edits.run({
            answer = edits.onMainAndWait { seen.add(if (Thread.currentThread() === mainThread) "main" else "worker"); 7 }
            seen.add("after")
        }) { seen.add("landed") }
        loopUntil("the landing") { "landed" in seen }
        assertEquals(listOf("main", "after", "landed"), seen.toList())
        assertEquals(7, answer)
    }

    @Test fun await_runs_the_hand_backs_itself_so_a_waiting_main_thread_cannot_stop_the_worker() {
        val seen = Collections.synchronizedList(mutableListOf<String>())
        val t = edits.run({ edits.onMainAndWait { seen.add("timing") }; seen.add("renames done") }) { seen.add("landed") }
        // Nothing posted is run here: only await stands between the worker and a stop.
        edits.await(t)
        assertTrue(t.landed)
        assertEquals(listOf("timing", "renames done", "landed"), seen.toList())
        assertFalse(edits.running)
        // What was posted for the hand-backs finds nothing left to run.
        while (true) (posted.poll() ?: break).run()
        assertEquals(3, seen.size)
    }

    @Test fun await_idle_also_waits_for_an_edit_a_landing_starts() {
        val seen = mutableListOf<String>()
        edits.run({ 1 }) { edits.run({ 2 }) { seen.add("second") }; seen.add("first") }
        edits.awaitIdle()
        assertEquals(listOf("first", "second"), seen)
    }

    @Test fun an_edit_awaited_inside_another_ones_landing_lands_there() {
        val seen = mutableListOf<String>()
        val outer = edits.run({ }) {
            seen.add("outer landing")
            val inner = edits.run({ }) { seen.add("inner landed") }
            edits.await(inner)
            seen.add("outer goes on")
        }
        edits.await(outer)
        assertEquals(listOf("outer landing", "inner landed", "outer goes on"), seen)
        assertFalse(edits.running)
    }

    @Test fun a_throw_from_the_work_is_thrown_again_where_it_lands() {
        var thrown: Throwable? = null
        edits.run({ error("disk gone") }) { }
        loopUntil("the landing") {
            runCatching { posted.poll(5, TimeUnit.MILLISECONDS)?.run() }.onFailure { thrown = it }
            thrown != null
        }
        assertEquals("disk gone", thrown?.message)
        assertFalse("a failed edit is no longer in flight", edits.running)
    }

    @Test fun when_idle_runs_at_once_with_nothing_in_flight_and_after_the_landing_otherwise() {
        val seen = mutableListOf<String>()
        edits.whenIdle { seen.add("now") }
        assertEquals(listOf("now"), seen)
        edits.run({ Thread.sleep(20) }) { seen.add("landed") }
        edits.whenIdle { seen.add("after a") }
        edits.whenIdle { seen.add("after b") }
        assertEquals(listOf("now"), seen)
        edits.awaitIdle()
        assertEquals(listOf("now", "landed", "after a", "after b"), seen)
    }

    @Test fun a_waiter_that_starts_an_edit_holds_the_ones_after_it_back() {
        val seen = mutableListOf<String>()
        edits.run({ }) { seen.add("first landed") }
        edits.whenIdle { seen.add("a"); edits.run({ }) { seen.add("a's edit landed") } }
        edits.whenIdle { seen.add("b") }
        edits.awaitIdle()
        assertEquals(listOf("first landed", "a", "a's edit landed", "b"), seen)
    }

    @Test fun waiting_for_plans_does_not_wait_out_an_import() {
        val gate = CountDownLatch(1)
        var imported = false
        edits.run({ gate.await(5, TimeUnit.SECONDS) }, writesPlan = false) { imported = true }
        edits.awaitPlans()
        assertFalse("the import is still in flight", imported)
        assertTrue(edits.running)
        gate.countDown()
        edits.awaitIdle()
        assertTrue(imported)
    }

    @Test fun waiting_for_plans_waits_for_an_edit_and_the_one_its_landing_starts() {
        val seen = mutableListOf<String>()
        edits.run({ Thread.sleep(20) }) {
            seen.add("edit landed")
            edits.run({ Thread.sleep(20) }) { seen.add("put back landed") }
        }
        edits.awaitPlans()
        assertEquals(listOf("edit landed", "put back landed"), seen)
        assertFalse(edits.running)
    }
}
