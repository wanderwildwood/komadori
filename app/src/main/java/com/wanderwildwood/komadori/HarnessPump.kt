package com.wanderwildwood.komadori

import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * Runs the self-test harnesses' steps one after another on the main thread, and never
 * waits without end. Debug builds only; nothing else starts one.
 *
 * Both harnesses used to pump their steps with a loop that put the next step back and
 * tried again while a background write ran, a frame was being taken or a frame was
 * landing, and that simply returned once the app left the screen. Either way the log
 * stopped mid-run with no FAIL line and no verdict: a filetest on the Kompakt went
 * quiet after 414 lines in the drag section, and nothing said whether it was waiting,
 * cancelled or stuck. Now every way the run can stop says so:
 *
 *  - A step waits at most [waitLimitMs] for what holds it up, naming it while it waits
 *    and in the FAIL line that ends the run when the limit passes.
 *  - The app leaving the screen ends the run with a FAIL line and a verdict.
 *  - A step that keeps the main thread longer than [stepLimitMs] cannot be stopped from
 *    that thread, so a watchdog thread reports it with where the thread is stuck, and
 *    if the step does come back it is counted as a failure in the verdict.
 *
 * Every end is a line the runner scripts look for ("CHECK(S) FAILED").
 */
internal class HarnessPump(
    private val tag: String,
    private val steps: ArrayDeque<Pair<String, () -> Unit>>,
    /** Between one step and the next: time for layout, and for a write to start. */
    private val gapMs: Long,
    /** How often a step held up looks again. */
    private val pollMs: Long,
    private val cancelled: () -> Boolean,
    /** What holds the next step up now, by name; empty for nothing. */
    private val blockers: () -> List<String>,
    /** A step that is meant to arrive while a write is running, so is not held up. */
    private val races: (String) -> Boolean = { false },
    /** Count a failure the run could not go on past. Called on the main thread. */
    private val failed: () -> Unit,
    /** The checks made and failed so far, for the line that ends the run. */
    private val tally: () -> Pair<Int, Int>,
    private val waitLimitMs: Long = WAIT_LIMIT_MS,
    private val stepLimitMs: Long = STEP_LIMIT_MS,
    /** Called once on the main thread when the run is over, however it ended, to undo what it set for itself. */
    private val ended: () -> Unit = {},
) {
    private val ui = Handler(Looper.getMainLooper())
    private var waitedMs = 0L

    /** The step on the main thread now, and since when; read by the watchdog. */
    @Volatile private var running: String? = null
    @Volatile private var runningSince = 0L
    @Volatile private var over = false

    /** A step the watchdog reported as holding the main thread too long. */
    @Volatile private var overran: String? = null

    fun start() {
        watch()
        pump()
    }

    /** The run is over: said once, and [ended] heard once. */
    private fun finish() {
        if (over) return
        over = true
        ended()
    }

    private fun stop(why: String) {
        failed()
        finish()
        Log.e(tag, "FAIL  harness: $why")
        val (made, failures) = tally()
        Log.i(tag, "$failures CHECK(S) FAILED (of $made) -- the run stopped there")
    }

    private fun pump() {
        if (over) return
        if (cancelled()) {
            stop("the app left the screen before \"${steps.firstOrNull()?.first ?: "the end"}\", so the run was cancelled")
            return
        }
        val next = steps.removeFirstOrNull()
        if (next == null) { finish(); return }
        val holding = if (races(next.first)) emptyList() else blockers()
        if (holding.isNotEmpty()) {
            if (waitedMs >= waitLimitMs) {
                stop("waited ${waitedMs / 1000}s for ${holding.joinToString(" and ")} to end before \"${next.first}\"")
                return
            }
            if (waitedMs > 0 && waitedMs % WAIT_NOTE_MS < pollMs) Log.i(tag, "   waiting ${waitedMs / 1000}s for ${holding.joinToString(" and ")}")
            waitedMs += pollMs
            steps.addFirst(next)
            ui.postDelayed({ pump() }, pollMs)
            return
        }
        waitedMs = 0L
        Log.i(tag, "-- ${next.first}")
        runningSince = android.os.SystemClock.uptimeMillis()
        running = next.first
        runCatching { next.second() }
            .onFailure { failed(); Log.e(tag, "FAIL  ${next.first} threw $it") }
        running = null
        // It came back in the end: counted here, so the verdict at the end says so too.
        if (overran == next.first) {
            failed()
            Log.e(tag, "FAIL  harness: \"${next.first}\" took " +
                "${(android.os.SystemClock.uptimeMillis() - runningSince) / 1000}s, past the ${stepLimitMs / 1000}s a step may")
        }
        if (steps.isEmpty()) { finish(); return }
        ui.postDelayed({ pump() }, gapMs)
    }

    /**
     * A thread of its own that says when a step has held the main thread too long, and
     * where it is. It cannot end the step, only report it, once, in a line the runner
     * stops on.
     */
    private fun watch() {
        val main = Looper.getMainLooper().thread
        Thread({
            var told: String? = null
            while (!over) {
                try { Thread.sleep(WATCH_TICK_MS) } catch (_: InterruptedException) { return@Thread }
                val step = running ?: continue
                val held = android.os.SystemClock.uptimeMillis() - runningSince
                if (held < stepLimitMs || told == step) continue
                told = step
                overran = step
                val at = main.stackTrace.take(14).joinToString("\n      at ")
                Log.e(tag, "FAIL  harness: \"$step\" has held the main thread ${held / 1000}s; it is at\n      at $at")
                val (made, failures) = tally()
                Log.i(tag, "${failures + 1} CHECK(S) FAILED (of $made) -- stuck in \"$step\"")
            }
        }, "$tag-watchdog").apply { isDaemon = true }.start()
    }

    companion object {
        /** Long enough for the slowest write a step waits on (a match on a full film). */
        const val WAIT_LIMIT_MS = 90_000L
        /** Long enough for the slowest step on the Kompakt, which hashes every frame several times. */
        const val STEP_LIMIT_MS = 60_000L
        const val WAIT_NOTE_MS = 10_000L
        const val WATCH_TICK_MS = 2_000L
    }
}
