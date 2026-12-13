package com.wanderwildwood.komadori

import android.animation.ValueAnimator
import android.graphics.drawable.Drawable
import android.graphics.drawable.TransitionDrawable
import android.view.View
import android.view.animation.DecelerateInterpolator

/**
 * The little movement the app has: a sheet sliding in, a chip changing state, the frame
 * count ticking. Each is over within [MS], none waits for a finger and nothing bounces.
 *
 * All of it is skipped when the system's animations are off ([on]), and the thing simply
 * is where it would have ended: on an E Ink panel a slide is a smear of half-drawn frames.
 */
internal object Motion {

    /** The longest any of it lasts. */
    const val MS = 160L

    /** Whether to move at all: the system's own animation switch. */
    val on: Boolean get() = ValueAnimator.areAnimatorsEnabled()

    private val ease = DecelerateInterpolator()

    /** Slide [v] in from ([dx], [dy]) pixels away to where it is laid out. */
    fun slideIn(v: View, dx: Float, dy: Float) {
        v.animate().cancel()
        if (!on) { v.translationX = 0f; v.translationY = 0f; return }
        v.translationX = dx; v.translationY = dy
        v.animate().translationX(0f).translationY(0f).setDuration(MS).setInterpolator(ease).start()
    }

    /** Slide [v] away by ([dx], [dy]) pixels, then [end]; at once when animations are off. */
    fun slideOut(v: View, dx: Float, dy: Float, end: () -> Unit) {
        v.animate().cancel()
        if (!on) { end(); return }
        v.animate().translationX(dx).translationY(dy).setDuration(MS).setInterpolator(ease)
            .withEndAction { end() }.start()
    }

    /** A number that has just changed: it arrives from a few pixels below, fading in. */
    fun tick(v: View) {
        v.animate().cancel()
        if (!on || !v.isShown) { v.alpha = 1f; v.translationY = 0f; return }
        v.alpha = 0.2f
        v.translationY = v.height * 0.25f
        v.animate().alpha(1f).translationY(0f).setDuration(MS).setInterpolator(ease).start()
    }

    /**
     * Change [v]'s surface from [from] to [to] by a cross-fade, leaving [settled] (the
     * pressable surface) in place once it is over; at once when animations are off.
     */
    fun crossFade(v: View, from: Drawable, to: Drawable, settled: Drawable) {
        if (!on || !v.isShown) { v.background = settled; return }
        val fade = TransitionDrawable(arrayOf(from, to)).apply {
            isCrossFadeEnabled = true
            startTransition(MS.toInt())
        }
        v.background = fade
        // Only if nothing has changed it again in the meantime.
        v.postDelayed({ if (v.background === fade) v.background = settled }, MS + 20)
    }
}
