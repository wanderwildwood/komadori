package com.wanderwildwood.komadori

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.max

/**
 * The dope sheet's time axis: four lanes drawn on one scrolling axis, only for the
 * span on screen. Top to bottom: the waveform, the frame ruler, the frame cells (a
 * cell as wide as its hold; dashed for frames not shot yet) and the label lane.
 *
 * Drag pans, a drag that starts in the ruler moves the playhead, a tap moves the
 * playhead, a pinch zooms. Everything it draws comes from DopeLogic.
 */
class DopeTimelineView(context: Context) : View(context) {

    var grid: DopeGrid = DopeGrid(emptyList(), 24, 0)
        set(v) { field = v; invalidate() }
    var peaks: Peaks? = null
        set(v) { field = v; invalidate() }
    /** False for a film with no sound: the waveform's lane is closed up and the frames sit at the top. */
    var hasSound = true
        set(v) { if (field != v) { field = v; invalidate() } }
    /** The label of frame [i], shot or planned; empty for none. */
    var labelOf: (Int) -> String = { "" }
    /** A plan label that lies under shot frame [i] (a hold grew over it), drawn dimmed beneath its label. */
    var plannedUnder: (Int) -> String = { "" }
    var playheadUs = 0L
        private set
    var framesOnScreen = 48f
        private set
    private var scrollUs = 0L

    var onSeek: (Long) -> Unit = {}
    var onZoom: (Float) -> Unit = {}

    private val d = resources.displayMetrics.density
    private fun dp(v: Float) = v * d
    /** The playhead: the current frame's tint, as on Review's strip. */
    private val amber = Tint.CURRENT
    private val grey = Earth.QUIET
    private val dim = Earth.EDGE

    private val wave = Paint().apply { color = Earth.TEXT; strokeWidth = 1f }
    private val line = Paint().apply { color = grey; strokeWidth = 1f }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Earth.TEXT; textSize = dp(11f); earthFace(context)
    }
    private val head = Paint().apply { color = amber; strokeWidth = dp(2f) }
    private val fill = Paint().apply { color = Earth.SURFACE }
    private val outline = Paint().apply { color = grey; style = Paint.Style.STROKE; strokeWidth = 1f }
    private val ghost = Paint().apply {
        color = dim; style = Paint.Style.STROKE; strokeWidth = 1f
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(dp(3f), dp(3f)), 0f)
    }

    /** Takes what the fixed lanes leave, so a short window shrinks the waveform, not the rest. */
    private val waveH get() = if (!hasSound) dp(6f) else (height - dp(98f)).coerceIn(dp(36f), dp(140f))
    private val rulerH get() = dp(28f)
    private val cellsH get() = dp(40f)
    private val labelsH get() = dp(30f)
    private val rulerTop get() = waveH
    private val cellsTop get() = waveH + rulerH
    private val labelsTop get() = cellsTop + cellsH

    private fun pxPerSec() = DopeLogic.pxPerSec(framesOnScreen, width.toFloat().coerceAtLeast(1f), grid.fps)
    private fun viewUs() = (width * 1_000_000.0 / pxPerSec()).toLong()

    override fun onMeasure(w: Int, h: Int) {
        setMeasuredDimension(
            resolveSize(suggestedMinimumWidth, w),
            resolveSize((dp(36f) + rulerH + cellsH + labelsH).toInt(), h))
    }

    fun setZoom(frames: Float) {
        framesOnScreen = DopeLogic.clampFrames(frames)
        scrollUs = DopeLogic.clampScroll(scrollUs, grid.totalUs, viewUs())
        invalidate()
    }

    fun setPlayhead(us: Long, follow: Boolean) {
        playheadUs = us.coerceIn(0L, max(0L, grid.totalUs - 1))
        if (follow) reveal()
        invalidate()
    }

    /** Scrolls only when the playhead has left the middle of the screen. */
    private fun reveal() {
        val x = DopeLogic.xOf(playheadUs, scrollUs, pxPerSec())
        if (x < width * 0.1f || x > width * 0.9f) {
            val want = playheadUs - (width * 0.2f * 1_000_000.0 / pxPerSec()).toLong()
            scrollUs = DopeLogic.clampScroll(want, grid.totalUs, viewUs())
        }
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        scrollUs = DopeLogic.clampScroll(scrollUs, grid.totalUs, viewUs())
    }

    override fun onDraw(c: Canvas) {
        val w = width
        val pps = pxPerSec()
        val from = scrollUs
        val to = scrollUs + viewUs()
        c.drawColor(Earth.GROUND)

        // Waveform, one line per pixel column, mirrored about the lane's middle.
        peaks?.let { p ->
            val cols = DopeLogic.columns(p, from, w, pps)
            val mid = waveH / 2
            for (x in cols.indices) {
                val h = cols[x] / 255f * (waveH / 2 - dp(2f))
                if (cols[x] > 0) c.drawLine(x.toFloat(), mid - h, x.toFloat(), mid + h + 1f, wave)
            }
        }

        // Ruler.
        c.drawLine(0f, rulerTop, w.toFloat(), rulerTop, line)
        for (t in DopeLogic.ticks(from, to, grid.fps, pps)) {
            val x = DopeLogic.xOf(t.us, from, pps)
            val len = if (t.major) rulerH * 0.7f else if (t.label != null) rulerH * 0.5f else rulerH * 0.25f
            c.drawLine(x, rulerTop, x, rulerTop + len, line)
            t.label?.let { c.drawText(it, x + dp(2f), rulerTop + rulerH - dp(4f), text) }
        }

        // Cells and labels.
        // A note is a sentence now, wider than its frame: it runs on over the frames
        // after it until the next one that has a note of its own (12-18).
        val shown = DopeLogic.cells(grid, from, to)
        val noted = shown.filter { labelOf(it.index).isNotEmpty() }.map { DopeLogic.xOf(it.startUs, from, pps) }
        for (cell in shown) {
            val x0 = DopeLogic.xOf(cell.startUs, from, pps)
            val x1 = DopeLogic.xOf(cell.endUs, from, pps)
            val top = cellsTop + dp(2f)
            val bottom = cellsTop + cellsH - dp(2f)
            if (cell.shot) {
                c.drawRect(x0, top, x1, bottom, fill)
                c.drawRect(x0, top, x1, bottom, outline)
            } else {
                c.drawRect(x0, top, x1, bottom, ghost)
            }
            val num = (cell.index + 1).toString()
            val room = x1 - x0 - dp(4f)
            if (room >= text.measureText(num)) {
                text.color = if (cell.shot) Earth.TEXT else grey
                c.drawText(num, x0 + dp(3f), cellsTop + cellsH / 2 + dp(4f), text)
            }
            val label = labelOf(cell.index)
            if (label.isNotEmpty()) {
                text.color = if (cell.shot) Earth.TEXT else grey
                val right = DopeLogic.noteRight(x0, x1, noted, width.toFloat(), dp(10f), dp(4f))
                c.save()
                c.clipRect(x0, labelsTop, right, labelsTop + labelsH)
                c.drawText(label, x0 + dp(3f), labelsTop + labelsH / 2 - dp(1f), text)
                c.restore()
                // Where it runs on, a small mark says which frame it belongs to.
                if (right > x1 + 1f) c.drawLine(x0, labelsTop, x0, labelsTop + labelsH / 2, outline)
            }
            val planned = if (cell.shot) plannedUnder(cell.index) else ""
            if (planned.isNotEmpty()) {
                text.color = grey
                text.textSize = dp(10f)
                c.save()
                c.clipRect(x0, labelsTop, max(x1, x0 + dp(10f)), labelsTop + labelsH)
                c.drawText(planned, x0 + dp(3f), labelsTop + labelsH - dp(4f), text)
                c.restore()
                text.textSize = dp(11f)
            }
        }
        text.color = Earth.TEXT

        val hx = DopeLogic.xOf(playheadUs, from, pps)
        c.drawLine(hx, 0f, hx, if (hasSound) height.toFloat() else labelsTop + labelsH, head)
    }

    // --------------------------------------------------------------- touch

    private var scrubbing = false

    private val scale = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val old = pxPerSec()
            framesOnScreen = DopeLogic.clampFrames(framesOnScreen / d.scaleFactor)
            scrollUs = DopeLogic.clampScroll(
                DopeLogic.scrollAfterZoom(d.focusX, scrollUs, old, pxPerSec()), grid.totalUs, viewUs())
            onZoom(framesOnScreen)
            invalidate()
            return true
        }
    })

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            scrubbing = e.y in rulerTop..cellsTop
            return true
        }
        override fun onSingleTapUp(e: MotionEvent): Boolean { seekTo(e.x); return true }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (scale.isInProgress) return true
            if (scrubbing) { seekTo(e2.x); return true }
            scrollUs = DopeLogic.clampScroll(
                scrollUs + (dx * 1_000_000.0 / pxPerSec()).toLong(), grid.totalUs, viewUs())
            invalidate()
            return true
        }
    })

    private fun seekTo(x: Float) {
        val us = DopeLogic.usAt(x, scrollUs, pxPerSec()).coerceIn(0L, max(0L, grid.totalUs - 1))
        onSeek(us)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)
        scale.onTouchEvent(e)
        gestures.onTouchEvent(e)
        return true
    }
}
