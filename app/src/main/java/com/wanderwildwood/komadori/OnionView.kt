package com.wanderwildwood.komadori

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.view.View

/**
 * The ghost of what came before, drawn over the live preview.
 *
 * More than one frame can be shown at once, fading with age. A single ghost tells
 * the animator where the puppet was; three tell them the shape of the movement, and
 * whether the arc is even — which is what separates a move that reads as motion from
 * one that reads as a stutter.
 */
class OnionView(context: Context) : View(context) {

    enum class Mode {
        /** Ghosts laid over the preview. What you want most of the time. */
        FADE,

        /**
         * Difference blend: identical pixels go black, changed ones glow.
         *
         * Useless for composing and invaluable for the opposite question — did
         * anything move that should not have? A nudged tripod or a shifted prop is
         * invisible under a fade and unmistakable here.
         */
        DIFFERENCE,
    }

    var mode: Mode = Mode.FADE
        set(v) { field = v; invalidate() }

    /** 0..1, applied to the most recent ghost; older ones scale down from it. */
    var opacity: Float = 0.5f
        set(v) { field = v; invalidate() }

    /** Drawn faint: the ghosts are from another lens than the live one (OnionLens). */
    var faded: Boolean = false
        set(v) { if (field != v) { field = v; invalidate() } }

    /** Newest first. */
    private var ghosts: List<Bitmap> = emptyList()

    fun setGhosts(bitmaps: List<Bitmap>) {
        ghosts = bitmaps
        invalidate()
    }

    fun clear() {
        ghosts = emptyList()
        invalidate()
    }

    private val paint = Paint().apply { isFilterBitmap = true }
    private val dst = Rect()

    override fun onDraw(canvas: Canvas) {
        if (ghosts.isEmpty()) return
        dst.set(0, 0, width, height)

        for ((i, bmp) in ghosts.withIndex()) {
            if (bmp.isRecycled) continue
            // Each older ghost at half the weight of the one in front of it, so the
            // most recent frame stays clearly the reference.
            val weight = opacity * Math.pow(0.5, i.toDouble()).toFloat() * (if (faded) OnionLens.FADED else 1f)
            paint.alpha = (weight * 255).toInt().coerceIn(0, 255)
            paint.blendMode = if (mode == Mode.DIFFERENCE) BlendMode.DIFFERENCE else BlendMode.SRC_OVER
            canvas.drawBitmap(bmp, null, dst, paint)
        }
    }
}
