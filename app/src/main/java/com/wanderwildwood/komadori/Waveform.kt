package com.wanderwildwood.komadori

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import kotlin.math.abs
import kotlin.math.max

/**
 * A sound track's loudness, kept small: the peak of every hundredth of a second, as
 * one byte. Enough to draw a waveform under a dope sheet and to find a beat by eye,
 * and a three-minute song costs eighteen kilobytes.
 */
data class Peaks(val perSecond: Int, val values: ByteArray) {

    val count get() = values.size

    /** Peak [i] as 0..255. */
    fun at(i: Int): Int = values[i].toInt() and 0xFF

    val durationUs get() = values.size * 1_000_000L / perSecond.coerceAtLeast(1)

    /** The loudest bucket between two times: what a frame's slot of the track holds. */
    fun peakBetween(startUs: Long, endUs: Long): Int {
        if (values.isEmpty() || endUs <= startUs) return 0
        val a = (startUs * perSecond / 1_000_000L).toInt().coerceIn(0, values.size - 1)
        val b = ((endUs * perSecond + 999_999L) / 1_000_000L).toInt().coerceIn(a + 1, values.size)
        var m = 0
        for (i in a until b) m = max(m, at(i))
        return m
    }

    /**
     * [width] columns for drawing, each the loudest of the buckets it covers, so a
     * short sharp sound is never averaged away when the track is drawn small.
     */
    fun columns(width: Int): IntArray {
        if (width <= 0 || values.isEmpty()) return IntArray(width.coerceAtLeast(0))
        return IntArray(width) { c ->
            val a = (c.toLong() * values.size / width).toInt()
            val b = (((c + 1).toLong() * values.size + width - 1) / width).toInt()
                .coerceIn(a + 1, values.size)
            var m = 0
            for (i in a until b) m = max(m, at(i))
            m
        }
    }

    override fun equals(other: Any?) =
        other is Peaks && other.perSecond == perSecond && other.values.contentEquals(values)

    override fun hashCode() = perSecond * 31 + values.contentHashCode()

    companion object {
        private const val MAGIC = 0x6B6F7077  // "kopw"
        // 2: buckets keep to true hundredths at rates a hundred does not divide (22.05 kHz).
        private const val VERSION = 2

        /**
         * The cache file: the peaks, and the length and modification time of the
         * track they were made from, so a replaced track is never drawn with its
         * predecessor's waveform.
         */
        fun encode(p: Peaks, sourceLength: Long, sourceModified: Long): ByteArray {
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { o ->
                o.writeInt(MAGIC); o.writeInt(VERSION)
                o.writeLong(sourceLength); o.writeLong(sourceModified)
                o.writeInt(p.perSecond); o.writeInt(p.values.size)
                o.write(p.values)
            }
            return bytes.toByteArray()
        }

        /** Null when the cache is damaged, from another version, or from another track. */
        fun decode(bytes: ByteArray, sourceLength: Long, sourceModified: Long): Peaks? = runCatching {
            DataInputStream(ByteArrayInputStream(bytes)).use { i ->
                if (i.readInt() != MAGIC || i.readInt() != VERSION) return null
                if (i.readLong() != sourceLength || i.readLong() != sourceModified) return null
                val per = i.readInt()
                val n = i.readInt()
                if (per <= 0 || n < 0 || n > bytes.size) return null
                val v = ByteArray(n)
                i.readFully(v)
                Peaks(per, v)
            }
        }.getOrNull()
    }
}

/**
 * Builds [Peaks] from interleaved 16-bit PCM as a decoder hands it over, in chunks of
 * any size. Pure, so the downsampling is tested off the phone.
 */
class PeakBuilder(sampleRate: Int, private val channels: Int, perSecond: Int = 100) {

    /**
     * Bucket k ends at sample frame (k + 1) * rate / perSecond, counted over the whole
     * track rather than as a whole number of frames per bucket: at 22.05 kHz a bucket
     * is 220.5 frames, and 220 every time let the drawn track run slow against the
     * sound by a quarter of a percent, five frames late by the end of a song.
     */
    private val rate = sampleRate.coerceAtLeast(1).toLong()
    private val perSecond = perSecond.coerceAtLeast(1)
    private val out = ByteArrayOutputStream()
    private var frames = 0L
    private var buckets = 0L
    private var bucketEnd = endOf(0L)
    private var inBucket = 0
    private var peak = 0
    private var channel = 0

    /** Where bucket [k] ends; never before the frame after the one just counted. */
    private fun endOf(k: Long) = maxOf((k + 1) * rate / perSecond, frames + 1)

    fun add(pcm: ShortArray, count: Int) {
        for (k in 0 until count) {
            // abs of -32768 does not fit a Short; as an Int it is 32768, held to 32767.
            peak = max(peak, abs(pcm[k].toInt()).coerceAtMost(32767))
            if (++channel == channels.coerceAtLeast(1)) {
                channel = 0
                frames++
                inBucket++
                if (frames >= bucketEnd) flush()
            }
        }
    }

    private fun flush() {
        out.write(peak * 255 / 32767)
        inBucket = 0
        peak = 0
        bucketEnd = endOf(++buckets)
    }

    /** The peaks, the last part-bucket included. */
    fun finish(): Peaks {
        if (inBucket > 0) flush()
        return Peaks(perSecond, out.toByteArray())
    }
}
