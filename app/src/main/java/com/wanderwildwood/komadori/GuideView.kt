package com.wanderwildwood.komadori

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View

/**
 * Framing guides drawn over the preview.
 *
 * Deliberately thin and half-transparent: these are for judging whether a puppet has
 * drifted a couple of millimetres between frames, so they have to be readable without
 * competing with the thing being judged.
 */
class GuideView(context: Context) : View(context) {

    enum class Mode { NONE, THIRDS, GRID, CROSS }

    var mode: Mode = Mode.NONE
        set(value) { field = value; invalidate() }

    /** The letterboxed area the preview actually occupies, in this view's coordinates. */
    private var frameW = 0
    private var frameH = 0
    private var frameOffsetX = 0

    fun setFrame(w: Int, h: Int, offsetX: Int = 0) {
        frameW = w; frameH = h; frameOffsetX = offsetX; invalidate()
    }

    private val line = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
        color = Color.argb(110, 255, 255, 255)
        isAntiAlias = true
    }

    /**
     * Delivery aspect, shown as dimmed bars over the parts that will be cropped.
     *
     * The sensor is 4:3 and the films are 16:9, so composing against the full frame
     * means guessing. Masking shows the delivered frame while still capturing the
     * whole sensor, which keeps headroom for a reframe in post.
     */
    var maskRatio: Float = 0f
        set(v) { field = v; invalidate() }

    private val mask = Paint().apply {
        style = Paint.Style.FILL
        color = Color.argb(140, 0, 0, 0)
    }

    private val centre = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
        color = Color.argb(150, 255, 200, 80)
        isAntiAlias = true
    }

    /**
     * A dark line laid under every light one, slightly wider.
     *
     * A single pale line disappears against a green screen and against a bright set,
     * and a single dark one disappears against a dark set. A halo reads on all of
     * them, which is what lets the guides stay thin enough not to compete with what
     * is being judged.
     */
    private val halo = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.5f
        color = Color.argb(90, 0, 0, 0)
        isAntiAlias = true
    }

    private fun haloLine(canvas: Canvas, x1: Float, y1: Float, x2: Float, y2: Float, p: Paint) {
        canvas.drawLine(x1, y1, x2, y2, halo)
        canvas.drawLine(x1, y1, x2, y2, p)
    }

    override fun onDraw(canvas: Canvas) {
        if (mode == Mode.NONE && maskRatio <= 0f) return
        val w = if (frameW > 0) frameW else width
        val h = if (frameH > 0) frameH else height
        val left = (width - w) / 2f - frameOffsetX
        val top = (height - h) / 2f

        if (maskRatio > 0f) {
            val frameRatio = w.toFloat() / h
            if (maskRatio > frameRatio) {
                // Wider than the sensor: bars top and bottom.
                val keep = w / maskRatio
                val bar = (h - keep) / 2f
                canvas.drawRect(left, top, left + w, top + bar, mask)
                canvas.drawRect(left, top + h - bar, left + w, top + h, mask)
            } else {
                val keep = h * maskRatio
                val bar = (w - keep) / 2f
                canvas.drawRect(left, top, left + bar, top + h, mask)
                canvas.drawRect(left + w - bar, top, left + w, top + h, mask)
            }
        }
        if (mode == Mode.NONE) return

        when (mode) {
            Mode.THIRDS -> divisions(canvas, left, top, w, h, 3)
            Mode.GRID -> divisions(canvas, left, top, w, h, 6)
            Mode.CROSS -> {
                haloLine(canvas, left + w / 2f, top, left + w / 2f, top + h, centre)
                haloLine(canvas, left, top + h / 2f, left + w, top + h / 2f, centre)
            }
            Mode.NONE -> {}
        }
    }

    private fun divisions(canvas: Canvas, left: Float, top: Float, w: Int, h: Int, n: Int) {
        for (i in 1 until n) {
            val x = left + w * i / n.toFloat()
            val y = top + h * i / n.toFloat()
            haloLine(canvas, x, top, x, top + h, line)
            haloLine(canvas, left, y, left + w, y, line)
        }
    }
}
