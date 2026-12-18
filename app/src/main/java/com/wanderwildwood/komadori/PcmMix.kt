package com.wanderwildwood.komadori

import java.nio.ShortBuffer

/**
 * The arithmetic of putting two sounds in one track: 16-bit PCM brought to one
 * sample rate and channel count, and added into a buffer at a place and a loudness.
 * Pure, so it is tested off the phone; the decoding and the AAC around it are
 * NarrationMix's.
 */
object PcmMix {

    /** The rate everything is mixed at: what the app records narration at. */
    const val RATE = 44_100

    /** How many sample frames [us] microseconds are at [rate]. */
    fun framesAt(us: Long, rate: Int): Long = us * rate / 1_000_000L

    /** The loudness a level in percent multiplies by. */
    fun gain(level: Int): Float = level.coerceIn(0, 400) / 100f

    /**
     * Add [count] interleaved samples of [src] into [dst] starting at its sample
     * [at], each multiplied by [gain]. A sum past what 16 bits hold is held at the
     * limit, not wrapped; samples that would fall before the buffer's start or
     * past its end are left out. Returns how many were added.
     */
    fun add(dst: ShortBuffer, at: Long, src: ShortArray, count: Int, gain: Float): Int {
        val limit = dst.limit().toLong()
        var added = 0
        for (k in 0 until count) {
            val i = at + k
            if (i < 0) continue
            if (i >= limit) break
            val sum = dst.get(i.toInt()) + Math.round(src[k] * gain)
            dst.put(i.toInt(), sum.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
            added++
        }
        return added
    }

    /**
     * Interleaved PCM at one rate and channel count, turned into another as it
     * arrives. Channels: the same count is kept as it is; otherwise the channels are
     * averaged to one and that one is given to every channel out. Rate: a straight
     * line between neighbouring samples, which is enough for a voice under a film.
     */
    class Converter(
        private val inRate: Int,
        private val inChannels: Int,
        private val outRate: Int,
        private val outChannels: Int,
    ) {
        private val step = inRate.toDouble() / outRate.coerceAtLeast(1)
        private val prev = FloatArray(outChannels.coerceAtLeast(1))
        private val cur = FloatArray(outChannels.coerceAtLeast(1))
        private var started = false
        private var frac = 0.0
        private var out = ShortArray(0)

        /** Feed [count] samples of [pcm]; what comes out is handed to [sink] (an array to read at once, and a count). */
        fun feed(pcm: ShortArray, count: Int, sink: (ShortArray, Int) -> Unit) {
            val ic = inChannels.coerceAtLeast(1)
            val oc = outChannels.coerceAtLeast(1)
            val framesIn = count / ic
            if (framesIn <= 0) return
            val need = ((framesIn / step).toInt() + 2) * oc
            if (out.size < need) out = ShortArray(need)
            var n = 0
            for (f in 0 until framesIn) {
                val base = f * ic
                if (ic == oc) for (c in 0 until oc) cur[c] = pcm[base + c].toFloat()
                else {
                    var sum = 0f
                    for (c in 0 until ic) sum += pcm[base + c]
                    val mono = sum / ic
                    for (c in 0 until oc) cur[c] = mono
                }
                if (inRate == outRate) {
                    for (c in 0 until oc) out[n++] = cur[c].toInt().toShort()
                    continue
                }
                if (!started) {
                    started = true
                    System.arraycopy(cur, 0, prev, 0, oc)
                    continue
                }
                while (frac < 1.0) {
                    if (n + oc > out.size) out = out.copyOf(out.size * 2 + oc)
                    for (c in 0 until oc) out[n++] = Math.round(prev[c] + (cur[c] - prev[c]) * frac.toFloat()).toShort()
                    frac += step
                }
                frac -= 1.0
                System.arraycopy(cur, 0, prev, 0, oc)
            }
            if (n > 0) sink(out, n)
        }
    }
}
