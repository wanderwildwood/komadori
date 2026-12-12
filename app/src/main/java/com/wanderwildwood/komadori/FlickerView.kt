package com.wanderwildwood.komadori

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View

/**
 * Per-frame brightness as a line, the neighbours' reference as a dimmer line under it,
 * and a ring and a short bar on every flagged frame. Black ground, white and gray only.
 */
class FlickerView(context: Context) : View(context) {

    private var report: Flicker.Report? = null

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; strokeWidth = 2f; style = Paint.Style.STROKE
    }
    private val ref = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.GRAY; strokeWidth = 2f; style = Paint.Style.STROKE
    }
    private val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; strokeWidth = 3f; style = Paint.Style.STROKE
    }

    init { setBackgroundColor(Color.BLACK) }

    fun show(r: Flicker.Report) { report = r; invalidate() }

    override fun onDraw(canvas: Canvas) {
        val r = report ?: return
        val vals = r.lumas.filterNotNull()
        if (vals.size < 2) return
        val lo = vals.min(); val hi = vals.max()
        // At least a few percent of range, so a perfectly steady film is a flat line
        // rather than noise stretched to fill the box.
        val mid = (lo + hi) / 2.0
        val half = maxOf((hi - lo) / 2.0, mid * 0.03, 1.0) * 1.1
        val pad = 8f
        val w = width - 2 * pad
        val h = height - 2 * pad
        val n = r.lumas.size
        fun x(i: Int) = pad + if (n <= 1) 0f else w * i / (n - 1)
        fun y(v: Double) = pad + (h * (1.0 - (v - (mid - half)) / (2 * half))).toFloat()
        fun draw(series: List<Double?>, p: Paint) {
            var px = 0f; var py = 0f; var have = false
            for (i in series.indices) {
                val v = series[i]
                if (v == null) { have = false; continue }
                val cx = x(i); val cy = y(v)
                if (have) canvas.drawLine(px, py, cx, cy, p)
                px = cx; py = cy; have = true
            }
        }
        draw(r.references, ref)
        draw(r.lumas, line)
        for (f in r.flags) {
            val cx = x(f.index)
            canvas.drawLine(cx, pad, cx, pad + 14f, mark)
            canvas.drawCircle(cx, y(f.luma), 7f, mark)
        }
    }
}
