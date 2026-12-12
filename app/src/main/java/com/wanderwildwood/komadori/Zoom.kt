package com.wanderwildwood.komadori

import java.util.Locale

/**
 * Live punch-in zoom, as arithmetic. Nothing here touches Android.
 *
 * The zoom is a view-space transform of the picture layers only: the capture
 * request, the crop region and the saved frame are not involved. A point in the
 * picture (the coordinates the layers draw in, unzoomed) lands on screen at
 * `scale * point + translation`.
 */
data class ZoomState(val scale: Float = 1f, val tx: Float = 0f, val ty: Float = 0f) {
    val zoomed: Boolean get() = scale > Zoom.EPS_ZOOMED
}

object Zoom {
    const val MIN = 1f
    const val MAX = 4f
    /** Below this the picture counts as not zoomed, so the chip does not flicker on. */
    const val EPS_ZOOMED = 1.01f

    val IDENTITY = ZoomState()

    /**
     * The nearest state that is legal: scale within 1x..4x, and the picture still
     * covering the whole view (so no black edge can be dragged into sight).
     * With the picture at the view's origin, covering means
     * `view * (1 - scale) <= t <= 0` on each axis.
     */
    fun clamp(s: ZoomState, viewW: Float, viewH: Float): ZoomState {
        val sc = s.scale.coerceIn(MIN, MAX)
        val minX = viewW * (1f - sc)
        val minY = viewH * (1f - sc)
        return ZoomState(sc, s.tx.coerceIn(minOf(minX, 0f), 0f), s.ty.coerceIn(minOf(minY, 0f), 0f))
    }

    /** Where a point of the view (a touch) falls on the picture. */
    fun viewToPicture(s: ZoomState, vx: Float, vy: Float): Pair<Float, Float> =
        ((vx - s.tx) / s.scale) to ((vy - s.ty) / s.scale)

    /** Where a point of the picture is drawn in the view. */
    fun pictureToView(s: ZoomState, px: Float, py: Float): Pair<Float, Float> =
        (px * s.scale + s.tx) to (py * s.scale + s.ty)

    /**
     * Multiply the zoom by [ratio] keeping the picture point under the view point
     * ([fx], [fy]) where it is, so a pinch magnifies about the fingers.
     */
    fun pinch(s: ZoomState, ratio: Float, fx: Float, fy: Float, viewW: Float, viewH: Float): ZoomState {
        val target = (s.scale * ratio).coerceIn(MIN, MAX)
        val real = target / s.scale
        return clamp(ZoomState(target, fx - (fx - s.tx) * real, fy - (fy - s.ty) * real), viewW, viewH)
    }

    /** Drag the picture by ([dx], [dy]) view pixels, kept covering the view. */
    fun pan(s: ZoomState, dx: Float, dy: Float, viewW: Float, viewH: Float): ZoomState =
        clamp(ZoomState(s.scale, s.tx + dx, s.ty + dy), viewW, viewH)

    /** The factor as shown on the chip, "2.0x". */
    fun factor(s: ZoomState): String = String.format(Locale.ROOT, "%.1fx", s.scale)
}
