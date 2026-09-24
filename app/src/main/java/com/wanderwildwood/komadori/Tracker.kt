package com.wanderwildwood.komadori

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Follows the patch of picture that focus was locked onto.
 *
 * This deliberately does NOT drive the lens. Focus on this phone reports
 * APPROXIMATE distance calibration, so re-seeking the same subject does not
 * reliably come back to the same distance, and the difference between one frame
 * and the next reads as the focus pulsing -- the exact fault stop-motion cannot
 * have. Refocusing every frame to "follow" a subject would make the footage worse,
 * not better.
 *
 * What actually matters is that focus depends on how far away the subject is, not
 * where it sits in the frame. A hand lifting upward barely changes its distance, so
 * a pinned focus stays correct on its own. The case that does break focus is the
 * subject moving toward or away from the camera -- and that is what this measures:
 * it keeps track of where the locked patch has got to, and watches whether it is
 * still as sharp as it was when it was locked. Then it can say so, instead of the
 * animator finding out in the rushes.
 *
 * Everything here is plain arithmetic over a luma array so it can be tested off
 * the device.
 */
object Tracker {

    data class Match(val x: Int, val y: Int, val score: Float)

    /** Rec. 601 luma, which is what sharpness and matching both want. */
    fun luma(argb: IntArray): IntArray = IntArray(argb.size) { i ->
        val p = argb[i]
        val r = (p shr 16) and 0xFF
        val g = (p shr 8) and 0xFF
        val b = p and 0xFF
        (r * 77 + g * 151 + b * 28) shr 8
    }

    /** Copy a [size]x[size] patch centred on ([cx],[cy]), clamped to the frame. */
    fun patch(frame: IntArray, fw: Int, fh: Int, cx: Int, cy: Int, size: Int): IntArray? {
        val half = size / 2
        val left = cx - half
        val top = cy - half
        if (left < 0 || top < 0 || left + size > fw || top + size > fh) return null
        val out = IntArray(size * size)
        for (y in 0 until size) {
            System.arraycopy(frame, (top + y) * fw + left, out, y * size, size)
        }
        return out
    }

    /**
     * Where in [frame] the [template] best matches, searched over a square window of
     * [radius] around ([cx],[cy]).
     *
     * Scored by normalised cross-correlation, so a match survives the whole scene
     * getting brighter or darker -- which happens constantly under practical lights
     * and would defeat a plain difference score.
     *
     * @return the best position and its score in -1..1, or null if the search cannot
     *         be run at all
     */
    fun bestMatch(
        frame: IntArray, fw: Int, fh: Int,
        template: IntArray, size: Int,
        cx: Int, cy: Int, radius: Int,
    ): Match? {
        if (size <= 0 || template.size != size * size) return null
        val half = size / 2
        var tMean = 0.0
        for (v in template) tMean += v
        tMean /= template.size
        var tVar = 0.0
        for (v in template) { val d = v - tMean; tVar += d * d }
        if (tVar <= 0.0) return null          // a flat patch matches everywhere
        val tSd = sqrt(tVar)

        var best: Match? = null
        for (oy in (cy - radius)..(cy + radius)) {
            val top = oy - half
            if (top < 0 || top + size > fh) continue
            for (ox in (cx - radius)..(cx + radius)) {
                val left = ox - half
                if (left < 0 || left + size > fw) continue

                var sum = 0.0
                for (y in 0 until size) {
                    var idx = (top + y) * fw + left
                    for (x in 0 until size) sum += frame[idx++]
                }
                val mean = sum / template.size

                var num = 0.0
                var varSum = 0.0
                var t = 0
                for (y in 0 until size) {
                    var idx = (top + y) * fw + left
                    for (x in 0 until size) {
                        val d = frame[idx++] - mean
                        num += d * (template[t++] - tMean)
                        varSum += d * d
                    }
                }
                if (varSum <= 0.0) continue
                val score = (num / (tSd * sqrt(varSum))).toFloat()
                if (best == null || score > best!!.score) best = Match(ox, oy, score)
            }
        }
        return best
    }

    /**
     * Normalised cross-correlation of [template] against one exact position.
     *
     * bestMatch finds the best whole pixel; this is what lets a caller look at the
     * scores either side of it and interpolate between them, which is the difference
     * between knowing the rig moved and knowing how far.
     */
    fun score(
        frame: IntArray, fw: Int, fh: Int,
        template: IntArray, size: Int, cx: Int, cy: Int,
    ): Float? {
        if (size <= 0 || template.size != size * size) return null
        val half = size / 2
        val left = cx - half
        val top = cy - half
        if (left < 0 || top < 0 || left + size > fw || top + size > fh) return null

        var tMean = 0.0
        for (v in template) tMean += v
        tMean /= template.size
        var tVar = 0.0
        for (v in template) { val d = v - tMean; tVar += d * d }
        if (tVar <= 0.0) return null

        var sum = 0.0
        for (y in 0 until size) {
            var i = (top + y) * fw + left
            for (x in 0 until size) sum += frame[i++]
        }
        val mean = sum / template.size

        var num = 0.0
        var varSum = 0.0
        var t = 0
        for (y in 0 until size) {
            var i = (top + y) * fw + left
            for (x in 0 until size) {
                val d = frame[i++] - mean
                num += d * (template[t++] - tMean)
                varSum += d * d
            }
        }
        if (varSum <= 0.0) return null
        return (num / (sqrt(tVar) * sqrt(varSum))).toFloat()
    }

    /**
     * How sharp a patch is: the mean absolute Laplacian.
     *
     * Not an absolute number that means anything on its own -- it depends on what is
     * in the patch. It is only ever compared against the same patch's value at the
     * moment focus was locked, which is what makes "this has gone soft" answerable.
     */
    fun sharpness(p: IntArray, size: Int): Double {
        if (size < 3) return 0.0
        var sum = 0.0
        var n = 0
        for (y in 1 until size - 1) {
            for (x in 1 until size - 1) {
                val i = y * size + x
                val lap = 4 * p[i] - p[i - 1] - p[i + 1] - p[i - size] - p[i + size]
                sum += abs(lap)
                n++
            }
        }
        return if (n == 0) 0.0 else sum / n
    }
}
