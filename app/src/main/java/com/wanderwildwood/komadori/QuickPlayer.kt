package com.wanderwildwood.komadori

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.ImageView
import java.io.File
import java.util.concurrent.ArrayBlockingQueue

/**
 * Plays a [QuickPlay] plan over the live view: once, then it calls back, or over and
 * over until it is stopped.
 *
 * Frames are decoded on a worker a few steps ahead of the clock (a quarter-size
 * decode of a 12-megapixel frame is too slow to do on the UI thread at film rate),
 * and shown on the UI thread against a due-time, not a chain of delays, so a slow
 * decode shows up as a held frame rather than as drift.
 *
 * Only decoded bitmaps in flight are held, never the whole run: "all" on a long
 * film must not be a gigabyte.
 */
/** A queue cannot hold null, and a frame that failed to decode is a held frame. */
private class Slot(val bmp: Bitmap?, val live: Boolean = false, val black: Boolean = false)

class QuickPlayer(private val view: ImageView) {

    private val ui = Handler(Looper.getMainLooper())
    private var worker: Thread? = null
    private var queue: ArrayBlockingQueue<Slot>? = null
    private var steps: List<QuickPlay.Step> = emptyList()
    private var next = 0
    private var due = 0L
    private var onDone: (() -> Unit)? = null
    private var shown: Bitmap? = null
    private var gen = 0

    private var looping = false

    var isPlaying = false
        private set

    /** How many times the plan has been shown through to its end since [start]. */
    var passes = 0
        private set

    /**
     * Show [plan]. With [loop] it starts over at its end and goes on until [stop];
     * without, it ends after one pass. [finished] is called either way, once, when the
     * live view is back.
     */
    fun start(files: List<File>, plan: List<QuickPlay.Step>, loop: Boolean = false, finished: () -> Unit) {
        stop(notify = false)
        if (plan.isEmpty()) { finished(); return }
        isPlaying = true
        looping = loop
        passes = 0
        steps = plan
        next = 0
        onDone = finished
        val q = ArrayBlockingQueue<Slot>(3)
        queue = q
        val mine = ++gen
        worker = Thread {
            try {
                // The same order the clock takes them in, pass after pass while looping,
                // so the queue's head is always the frame the next step is waiting for.
                do {
                    for (st in plan) {
                        if (mine != gen) return@Thread
                        // The live picture is under this view: nothing to decode.
                        if (st.isLive) { q.put(Slot(null, live = true)); continue }
                        if (st.isBlack) { q.put(Slot(null, black = true)); continue }
                        val bmp = files.getOrNull(st.index)?.let {
                            BitmapFactory.decodeFile(it.absolutePath,
                                BitmapFactory.Options().apply { inSampleSize = 4 })
                        }
                        // Blocks while three are ready; interrupted by stop().
                        q.put(Slot(bmp))
                    }
                } while (loop && mine == gen)
            } catch (_: InterruptedException) {
            }
        }.also { it.isDaemon = true; it.start() }
        due = SystemClock.uptimeMillis()
        view.visibility = android.view.View.VISIBLE
        ui.post(tick)
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!isPlaying) return
            val q = queue ?: return
            if (next >= steps.size) {
                passes++
                if (!looping) { finish(); return }
                next = 0
            }
            // Not decoded yet: look again shortly, and the frame on screen simply stays.
            if (q.isEmpty()) { ui.postDelayed(this, 8); return }
            val slot = q.poll()
            val bmp = slot?.bmp
            val st = steps[next++]
            // The live step lets the viewfinder show through for its beats; the next
            // frame brings the picture back.
            view.visibility = if (slot?.live == true) android.view.View.INVISIBLE else android.view.View.VISIBLE
            // Black fills the view with no picture; the frame before it is let go when
            // the next picture comes, as usual.
            if (slot?.black == true) view.setImageDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.BLACK))
            if (bmp != null) {
                view.setImageBitmap(bmp)
                shown?.let { if (!it.isRecycled) it.recycle() }
                shown = bmp
            }
            val now = SystemClock.uptimeMillis()
            // From the previous due time, but never queue into the past: after a stall
            // the clock restarts from now rather than rushing to catch up.
            due = maxOf(due + st.millis, now)
            ui.postDelayed(this, due - now)
        }
    }

    private fun finish() {
        val done = onDone
        stop(notify = false)
        done?.invoke()
    }

    /** Stop at once and hide the picture. Safe when nothing is playing. */
    fun stop(notify: Boolean = true) {
        val wasPlaying = isPlaying
        val done = onDone
        isPlaying = false
        onDone = null
        gen++
        ui.removeCallbacks(tick)
        worker?.interrupt(); worker = null
        queue?.let { q ->
            while (true) { val sl = q.poll() ?: break; sl.bmp?.let { if (!it.isRecycled) it.recycle() } }
        }
        queue = null
        view.visibility = android.view.View.GONE
        view.setImageDrawable(null)
        shown?.let { if (!it.isRecycled) it.recycle() }
        shown = null
        if (wasPlaying && notify) done?.invoke()
    }
}
