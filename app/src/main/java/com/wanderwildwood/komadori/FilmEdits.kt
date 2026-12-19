package com.wanderwildwood.komadori

import android.os.Handler
import android.os.Looper
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The one worker every edit of a film's files runs on: a copy, cut, paste, delete,
 * move, insert, reversed copy, import, Undo or Redo.
 *
 * Each of those used to run its copies and renames on the screen's thread, so a cut
 * near the start of a long RAW film held the screen for as long as the renames took.
 * Here the file work runs on a single thread of its own, one edit after another, and
 * what comes back to the screen -- the holds that land with the edit, and the edit's
 * end -- is handed back to the main thread.
 *
 * Two ways back, both through [hand]: the main thread's own queue ([post]), or a main
 * thread waiting in [await] or [awaitIdle], which runs them itself. The waiting is for the debug
 * harness, whose steps check an edit straight after asking for it, and for a screen
 * made again over a film an edit from the screen before is still changing. A main
 * thread that waited any other way would never see the hand-back the worker is
 * waiting on, and both would stop for good.
 *
 * One instance for the whole process ([shared]): a screen the system makes again while
 * an edit runs must queue behind that edit, not start a second worker on the same film.
 */
class FilmEdits(
    private val post: (Runnable) -> Unit,
    private val onMain: () -> Boolean,
    private val worker: Executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "film-edits").apply { isDaemon = true }
    },
) {
    /** What the worker has handed back to the main thread and it has not yet run. */
    private val hops = LinkedBlockingQueue<Runnable>()

    /** Edits asked for and not yet landed, counted from the ask to the end of [run]'s landed. */
    private val inFlight = AtomicInteger(0)

    /** Of those, the ones that write a plan the next open's recovery would read ([run]'s writesPlan). */
    private val planning = AtomicInteger(0)

    /** Asked to wait until no edit is in flight, in the order they were asked; main thread only. */
    private val idleWaiters = ArrayDeque<() -> Unit>()

    /** Whether an edit is in flight. Read from any thread. */
    val running: Boolean get() = inFlight.get() > 0

    /** One edit asked for: whether it has landed, for [await]. */
    class Ticket internal constructor() {
        @Volatile var landed = false
            internal set
    }

    /**
     * Run [work] on the worker, then [landed] with its result on the main thread. A
     * throw from [work] is thrown again on the main thread, as it would have been when
     * the edit ran there, so a broken edit still ends the process and the next open's
     * recovery finds the film as the kill left it.
     *
     * [writesPlan] is false for work that leaves no plan for a recovery to take for a
     * kill's, an import: [awaitPlans] does not wait for it.
     */
    fun <T> run(work: () -> T, writesPlan: Boolean = true, landed: (T) -> Unit): Ticket {
        val ticket = Ticket()
        inFlight.incrementAndGet()
        if (writesPlan) planning.incrementAndGet()
        try {
            worker.execute {
                val r = runCatching(work)
                hand(Runnable {
                    try { landed(r.getOrThrow()) } finally {
                        if (writesPlan) planning.decrementAndGet()
                        inFlight.decrementAndGet()
                        ticket.landed = true
                        wakeIdle()
                    }
                })
            }
        } catch (t: Throwable) {
            if (writesPlan) planning.decrementAndGet()
            inFlight.decrementAndGet()
            throw t
        }
        return ticket
    }

    /**
     * From the worker: run [block] on the main thread and wait for its answer. Used for
     * what must stay on that thread while the edit's files are moved, such as the holds
     * the screen reads.
     */
    fun <T> onMainAndWait(block: () -> T): T {
        if (onMain()) return block()
        val task = FutureTask(block)
        hand(task)
        return try { task.get() } catch (e: ExecutionException) { throw e.cause ?: e }
    }

    /**
     * Run [then] on the main thread once no edit is in flight: now, when none is.
     * Called on the main thread.
     */
    fun whenIdle(then: () -> Unit) {
        if (!running && idleWaiters.isEmpty()) { then(); return }
        idleWaiters.addLast(then)
    }

    /** Hand each waiter its turn while nothing is in flight; one that starts an edit makes the rest wait for it. */
    private fun wakeIdle() {
        while (!running) {
            val next = idleWaiters.removeFirstOrNull() ?: return
            next()
        }
    }

    /**
     * On the main thread: wait until [ticket]'s edit has landed, running what the worker
     * hands back meanwhile, its landing included. Safe inside another edit's landing,
     * which is still running and so is not waited for.
     */
    fun await(ticket: Ticket) {
        while (!ticket.landed) { hops.poll(20, TimeUnit.MILLISECONDS)?.run() }
    }

    /**
     * On the main thread, and never inside a landing: wait until no edit is in flight,
     * the landings of edits their landings start included.
     */
    fun awaitIdle() {
        while (running) { hops.poll(20, TimeUnit.MILLISECONDS)?.run() }
        drain()
    }

    /**
     * As [awaitIdle], but only until no edit that writes a plan is in flight, the ones
     * their landings start included. A screen made again over a running import goes on
     * at once rather than waiting out a long batch or a slow download: the closed
     * screen's import stops after the picture in hand and lands on its own.
     */
    fun awaitPlans() {
        while (planning.get() > 0) { hops.poll(20, TimeUnit.MILLISECONDS)?.run() }
        drain()
    }

    private fun hand(r: Runnable) {
        hops.add(r)
        post(Runnable { drain() })
    }

    /** Run everything handed back so far; a hand-back already run by [await] is not there to run twice. */
    private fun drain() {
        while (true) (hops.poll() ?: return).run()
    }

    companion object {
        val shared: FilmEdits by lazy {
            val main = Handler(Looper.getMainLooper())
            FilmEdits(post = { main.post(it) }, onMain = { Looper.myLooper() == Looper.getMainLooper() })
        }
    }
}
