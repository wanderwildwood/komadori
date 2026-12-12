package com.wanderwildwood.komadori

import android.graphics.ColorMatrixColorFilter
import java.util.Locale

/**
 * Brightness, contrast and saturation for one frame, applied at export only: the
 * capture on disk is never touched, so an adjustment can always be changed or taken
 * off again.
 *
 * The numbers mean what ffmpeg's `eq` filter means by them, because export-command.txt
 * applies them with `eq` on the desktop while the phone applies them as a ColorMatrix:
 *
 * - [brightness] is added to the picture, -0.5..0.5 of full scale (0 = none)
 * - [contrast] scales away from mid-grey, 0.25..3 (1 = none)
 * - [saturation] scales the colour away from grey, 0..3 (1 = none, 0 = monochrome)
 */
data class Adjust(
    val brightness: Float = 0f,
    val contrast: Float = 1f,
    val saturation: Float = 1f,
) {
    val isIdentity get() = brightness == 0f && contrast == 1f && saturation == 1f

    /** Held inside the ranges the controls offer, so a hand-edited file cannot run wild. */
    fun clamped() = Adjust(
        brightness.coerceIn(-0.5f, 0.5f),
        contrast.coerceIn(0.25f, 3f),
        saturation.coerceIn(0f, 3f),
    )

    companion object {
        val NONE = Adjust()
    }
}

object ColorAdjust {

    /** BT.601 luma weights: what a JPEG's YCbCr, and so ffmpeg's eq, works in. */
    const val WR = 0.299f
    const val WG = 0.587f
    const val WB = 0.114f

    /**
     * The 4x5 matrix, in android.graphics.ColorMatrix's layout (row-major, the fifth
     * column an offset in 0..255 units), for [a].
     *
     * Built as the RGB form of what `eq` does in YCbCr. eq moves luma by
     * Y' = c(Y - ½) + ½ + b and scales chroma by s; since each RGB channel is
     * Y plus a chroma term, that is X' = s·X + (c - s)·Y + 255(½(1 - c) + b) for each
     * channel X. So the phone's export, a live preview through
     * ColorMatrixColorFilter, and the desktop render agree, to within rounding and
     * ffmpeg's limited-range handling.
     */
    fun matrix(a: Adjust): FloatArray {
        val c = a.contrast
        val s = a.saturation
        val k = c - s
        val off = 255f * (0.5f * (1f - c) + a.brightness)
        return floatArrayOf(
            s + k * WR, k * WG, k * WB, 0f, off,
            k * WR, s + k * WG, k * WB, 0f, off,
            k * WR, k * WG, s + k * WB, 0f, off,
            0f, 0f, 0f, 1f, 0f,
        )
    }

    /** [m] applied to one colour, clamped as the GPU clamps it. For tests and previews. */
    fun apply(m: FloatArray, r: Float, g: Float, b: Float): FloatArray =
        FloatArray(3) { row ->
            val o = row * 5
            (m[o] * r + m[o + 1] * g + m[o + 2] * b + m[o + 4]).coerceIn(0f, 255f)
        }

    /** A filter for an ImageView or a Paint, or null when there is nothing to do. */
    fun colorFilter(a: Adjust): ColorMatrixColorFilter? =
        if (a.isIdentity) null else ColorMatrixColorFilter(matrix(a))

    private fun f3(v: Float) = String.format(Locale.US, "%.3f", v)

    /** ffmpeg's eq for [a], Locale.US so a comma-decimal phone cannot split it. */
    fun eq(a: Adjust): String =
        "eq=brightness=${f3(a.brightness)}:contrast=${f3(a.contrast)}:saturation=${f3(a.saturation)}"

    /**
     * One `eq` per run of consecutive frames sharing an adjustment, each switched on
     * only for that run's beats with `enable='between(n,first,last)'`.
     *
     * `n` counts the pictures the concat list feeds the filter, and a frame held for
     * N beats is N lines of that list (see Export.concatLines), so a frame's beats
     * start at the sum of the holds before it. Empty when nothing is adjusted, which
     * leaves export-command.txt exactly as it was.
     */
    fun eqTimeline(holds: List<Int>, adjusts: List<Adjust>): List<String> {
        val out = mutableListOf<String>()
        var beat = 0L
        var runStart = 0L
        var runEnd = -1L
        var current: Adjust? = null
        fun close() {
            val a = current ?: return
            if (!a.isIdentity) out += "${eq(a)}:enable='between(n,$runStart,$runEnd)'"
        }
        for (i in holds.indices) {
            val h = holds[i].coerceAtLeast(1)
            val a = adjusts.getOrElse(i) { Adjust.NONE }
            if (a != current) { close(); current = a; runStart = beat }
            beat += h
            runEnd = beat - 1
        }
        close()
        return out
    }
}
