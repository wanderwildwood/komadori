package com.wanderwildwood.komadori

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Everything about the phone's MP4 export that is arithmetic, so it can be tested off
 * the device. The encoder itself (Mp4Encoder) is kept thin and does nothing but carry
 * out what is decided here.
 *
 * Timing follows the same rule the desktop export learned by rendering: a frame held
 * for N beats is written N times at the base rate, not once with a long duration.
 * The file comes out constant-rate, which is what an editor or a phone's own player
 * expects, and a repeated picture costs almost nothing once the encoder sees that it
 * has not changed.
 */
object Mp4Plan {

    /** Width and height, in pixels. */
    data class Dims(val w: Int, val h: Int) {
        override fun toString() = "${w}x$h"
    }

    /** A crop inside a source picture, edges in pixels, right and bottom exclusive. */
    data class Crop(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width get() = right - left
        val height get() = bottom - top
    }

    /**
     * The size the film is delivered at before any encoder limit: the frame size,
     * cropped to the delivery aspect exactly as export-command.txt crops it
     * (`crop='min(iw,ih*r)':'min(ih,iw/r)'`), so the phone and the desktop agree on
     * the shape. A ratio of zero or less means "no mask", and the frame is kept whole.
     */
    fun deliverySize(frame: Dims, ratio: Float): Dims {
        if (ratio <= 0f) return frame
        // Rounded, not truncated: 16f/9f is a float, and 4096 / 1.7777778 comes to
        // 2303.9999, which truncation turns into an odd, one-pixel-short film.
        val w = min(frame.w, (frame.h * ratio.toDouble()).roundToInt())
        val h = min(frame.h, (frame.w / ratio.toDouble()).roundToInt())
        return Dims(w, h)
    }

    /** Rounded DOWN to even: H.264 4:2:0 cannot code an odd dimension. */
    fun even(v: Int): Int = (v and 1.inv()).coerceAtLeast(2)

    /**
     * Sizes to offer the encoder, largest first, all even and all the same shape.
     *
     * The film's own size comes first. A 4096x3072 film is above what most H.264
     * encoders accept (level 5.2 tops out near 4096x2304), so the encoder's own
     * capabilities pick the first size that fits; this only supplies the ladder.
     * Each rung keeps the aspect, so a smaller film is the same picture, never a
     * stretched one.
     */
    fun sizeLadder(d: Dims): List<Dims> {
        val scales = listOf(1.0, 0.75, 2.0 / 3.0, 0.5, 1.0 / 3.0, 0.25)
        val out = LinkedHashSet<Dims>()
        // A long side of 1920 is offered as its own rung too: it is the size almost
        // every encoder takes, and the ladder's fixed fractions can step straight past it.
        val long = max(d.w, d.h)
        val fhd = if (long > 1920) 1920.0 / long else null
        val all = (scales + listOfNotNull(fhd)).sortedDescending()
        for (s in all) {
            val w = even((d.w * s).roundToInt())
            val h = even((d.h * s).roundToInt())
            if (w >= 16 && h >= 16) out.add(Dims(w, h))
        }
        return out.toList()
    }

    /**
     * A bitrate from size and rate: about 0.15 bits per pixel per frame, held between
     * 2 and 40 Mbit/s. Stop motion is mostly still, so this is generous for the
     * picture and leaves room for the texture of real materials, which is the part a
     * starved encoder smears first.
     */
    fun bitrate(d: Dims, fps: Int): Int {
        val raw = d.w.toLong() * d.h * fps.coerceAtLeast(1) * 0.15
        return raw.toLong().coerceIn(2_000_000L, 40_000_000L).toInt()
    }

    /** When output frame [n] (0-based, counted in beats) is shown, in microseconds. */
    fun ptsUs(n: Long, fps: Int): Long = n * 1_000_000L / fps.coerceAtLeast(1)

    /** How long the film runs, in microseconds: every beat of every hold. */
    fun durationUs(holds: List<Int>, fps: Int): Long =
        ptsUs(holds.sumOf { it.coerceAtLeast(1).toLong() }, fps)

    /** The total number of beats, which is how many pictures the encoder is fed. */
    fun beats(holds: List<Int>): Long = holds.sumOf { it.coerceAtLeast(1).toLong() }

    /**
     * The part of a [src] picture that fills an [out] frame without stretching:
     * centred, cut to the output's shape. Frames from two lenses differ by sixteen
     * pixels, so each is cropped on its own rather than all being forced through the
     * first frame's geometry -- the silent squash ffmpeg's concat demuxer does.
     */
    fun cropFor(src: Dims, out: Dims): Crop {
        val want = out.w.toDouble() / out.h
        val have = src.w.toDouble() / src.h
        return if (have > want) {
            val w = (src.h * want).roundToInt().coerceIn(1, src.w)
            val l = (src.w - w) / 2
            Crop(l, 0, l + w, src.h)
        } else {
            val h = (src.w / want).roundToInt().coerceIn(1, src.h)
            val t = (src.h - h) / 2
            Crop(0, t, src.w, t + h)
        }
    }

    /**
     * The BitmapFactory sample size that still leaves at least [out] pixels across the
     * crop. Decoding a 12MP frame whole is 48MB; at 2 it is 12MB, and the encoder is
     * usually fed far less than either.
     */
    fun sampleSize(src: Dims, out: Dims): Int {
        val c = cropFor(src, out)
        var s = 1
        while (c.width / (s * 2) >= out.w && c.height / (s * 2) >= out.h) s *= 2
        return s
    }
}
