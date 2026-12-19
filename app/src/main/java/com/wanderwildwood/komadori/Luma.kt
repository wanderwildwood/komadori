package com.wanderwildwood.komadori

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File

/**
 * Brightness measurement, for catching exposure drift while it can still be fixed.
 *
 * The app's whole premise is that consecutive frames match. Pinning the sensor is
 * the mechanism, but nothing guarantees it: the sun moves, a cloud passes, a lamp
 * warms up, and under AC or PWM-dimmed light a shutter that is not a multiple of the
 * mains period will flicker no matter how perfect the lock. Promising flicker-free
 * footage would be a promise the physics does not support.
 *
 * What can be promised is that drift is *visible at the rig* rather than discovered
 * in post, when reshooting costs an afternoon instead of a frame.
 */
object Luma {

    /** Visible flicker starts around here, in percent of mean. */
    const val WARN_PERCENT = 1.0

    /** Mean luminance of a frame, measured from its thumbnail. */
    /**
     * @param sample the decode subsample. 4 suits an already-small thumbnail; 16 reads
     *   a full 4096-wide frame down to about 256 across, which is far more than a mean
     *   needs. Measuring the frames themselves at 16 is one decode where going via the
     *   thumbnail cache was two plus a write -- and that write, made from a worker
     *   while a delete could be renumbering the sequence, was landing under names that
     *   no longer belonged to it.
     */
    fun of(file: File, sample: Int = 4): Double? {
        val bmp: Bitmap = BitmapFactory.decodeFile(
            file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample }
        ) ?: return null
        val w = bmp.width
        val h = bmp.height
        if (w == 0 || h == 0) return null

        // A sparse grid rather than every pixel: this runs after every shutter press
        // and the answer is a mean, which a few thousand samples settle perfectly well.
        val step = maxOf(1, minOf(w, h) / 64)
        var sum = 0.0
        var n = 0
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val p = bmp.getPixel(x, y)
                sum += 0.299 * ((p shr 16) and 0xFF) +
                       0.587 * ((p shr 8) and 0xFF) +
                       0.114 * (p and 0xFF)
                n++
                x += step
            }
            y += step
        }
        bmp.recycle()
        return if (n == 0) null else sum / n
    }

    /**
     * @param worstAt 1-based frame number, in the film, where the jump landed.
     * @param prevAt  1-based frame number it jumped *from*. Usually worstAt - 1, but
     *   not when a frame in between could not be read: the comparison is between
     *   consecutive *readable* frames, so the caller must be told which two those
     *   were rather than assuming they were adjacent.
     * @param n       length of the film, not of the readable subset.
     */
    data class Drift(val percent: Double, val worstAt: Int, val prevAt: Int, val n: Int) {
        val warn: Boolean get() = percent > WARN_PERCENT

        /** True when unreadable frames sit between the two being compared. */
        val acrossGap: Boolean get() = worstAt - prevAt > 1
    }

    /**
     * The index arithmetic of [drift], separated from the decoding so it can be tested.
     *
     * Takes (film index, luminance) for the frames that could be read, in film order,
     * and returns the largest step between consecutive readable frames.
     */
    fun worstJump(points: List<Pair<Int, Double>>): Drift? {
        if (points.size < 2) return null
        val mean = points.map { it.second }.average()
        if (mean <= 0.0) return null
        var worst = -1.0
        var at = points[1].first
        var from = points[0].first
        for (k in 1 until points.size) {
            val d = kotlin.math.abs(points[k].second - points[k - 1].second)
            if (d > worst) { worst = d; at = points[k].first; from = points[k - 1].first }
        }
        return Drift(100.0 * worst / mean, at + 1, from + 1, 0)
    }

    /**
     * Largest single frame-to-frame jump across a run, as a percentage of the mean.
     *
     * Deliberately the largest *step*, not the overall range: a sequence that drifts
     * slowly across an afternoon reads as a lighting change and looks intentional,
     * whereas one frame out of line reads as a fault.
     */
    /**
     * Takes a list with a slot per frame *of the film*, null where the thumbnail could
     * not be built. Compacting that list before calling -- `mapNotNull { thumbFor(it) }`
     * -- is what made the reported frame number wrong in the first place: the holes have
     * to survive as far as the arithmetic, or the positions no longer mean anything.
     */
    /** [onEach] is told each frame's position once it has been read, for a progress line. */
    fun drift(files: List<File?>, sample: Int = 4, onEach: (Int) -> Unit = {}): Drift? {
        if (files.size < 2) return null
        // The ORIGINAL index is carried along. Dropping undecodable frames and then
        // indexing the survivors meant the reported frame number counted positions in
        // that shorter list -- so with any unreadable thumbnail the report named the
        // wrong frame, and the caller then read that frame's EXIF to explain a jump
        // that happened somewhere else.
        val vals = files.mapIndexedNotNull { i, f -> f?.let { of(it, sample) }.also { onEach(i) }?.let { i to it } }
        return worstJump(vals)?.copy(n = files.size)
    }
}
