package com.wanderwildwood.komadori

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View

/**
 * A live luminance histogram, with clipping called out.
 *
 * Standard in Dragonframe and on every cinema monitor, absent from Stop Motion
 * Studio. A phone screen outdoors is close to unreadable for exposure — bright sun
 * makes everything look dark, shade makes everything look fine — and the exposure
 * being committed here is not one frame's but a whole sequence's, since it is about
 * to be pinned. Getting it wrong costs the shoot, not the shot.
 *
 * Clipping is the part worth surfacing loudest: a blown highlight has no detail to
 * recover in post, and on a locked sequence it is blown in every frame.
 */
class HistogramView(context: Context) : View(context) {

    private var bins = IntArray(64)
    private var peak = 1
    private var clippedHigh = 0.0
    private var clippedLow = 0.0

    private val bar = Paint().apply { color = Color.argb(200, 235, 235, 235) }
    private val warnHigh = Paint().apply { color = Color.argb(230, 255, 90, 90) }
    private val warnLow = Paint().apply { color = Color.argb(230, 90, 150, 255) }
    private val ground = Paint().apply { color = Color.argb(110, 0, 0, 0) }
    private val label = Paint().apply {
        color = Color.WHITE; textSize = 22f; isAntiAlias = true; earthFace(context)
    }

    /** Sample a preview frame. Sparse on purpose: this runs several times a second. */
    fun update(bmp: Bitmap?) {
        if (bmp == null) return
        val w = bmp.width
        val h = bmp.height
        if (w == 0 || h == 0) return
        val next = IntArray(64)
        var high = 0
        var low = 0
        var n = 0
        val step = maxOf(1, minOf(w, h) / 48)
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val p = bmp.getPixel(x, y)
                val l = (0.299 * ((p shr 16) and 0xFF) +
                         0.587 * ((p shr 8) and 0xFF) +
                         0.114 * (p and 0xFF)).toInt().coerceIn(0, 255)
                next[l * 64 / 256]++
                if (l >= 253) high++
                if (l <= 2) low++
                n++
                x += step
            }
            y += step
        }
        bins = next
        peak = (next.maxOrNull() ?: 1).coerceAtLeast(1)
        clippedHigh = if (n > 0) 100.0 * high / n else 0.0
        clippedLow = if (n > 0) 100.0 * low / n else 0.0
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRect(0f, 0f, w, h, ground)

        val bw = w / bins.size
        for (i in bins.indices) {
            val v = bins[i].toFloat() / peak
            val top = h - v * (h - 18f)
            // The two ends are coloured because they are the two failures that
            // cannot be undone later, not because they are more common.
            val paint = when {
                i >= bins.size - 1 && clippedHigh > 0.5 -> warnHigh
                i <= 0 && clippedLow > 0.5 -> warnLow
                else -> bar
            }
            canvas.drawRect(i * bw, top, (i + 1) * bw - 1f, h, paint)
        }

        val notes = buildList {
            if (clippedHigh > 0.5) add("%.0f%% blown".format(clippedHigh))
            if (clippedLow > 0.5) add("%.0f%% crushed".format(clippedLow))
        }
        if (notes.isNotEmpty()) {
            label.color = if (clippedHigh > 0.5) Color.rgb(255, 120, 120) else Color.rgb(130, 180, 255)
            canvas.drawText(notes.joinToString("  "), 8f, 20f, label)
        }
    }
}
