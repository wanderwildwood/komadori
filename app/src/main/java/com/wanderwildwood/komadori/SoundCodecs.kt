package com.wanderwildwood.komadori

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The thin Android half of the sound track: decoding to PCM, encoding PCM to AAC, and
 * carrying an AAC track into the film's MP4 unchanged. Everything that can be worked
 * out without a codec -- the waveform, the timeline, the command line -- is elsewhere
 * and tested; this needs a phone to prove.
 */
object SoundCodecs {

    const val AAC = MediaFormat.MIMETYPE_AUDIO_AAC

    /** The first audio track in [ex], or -1. */
    fun audioTrack(ex: MediaExtractor): Int =
        (0 until ex.trackCount).firstOrNull {
            ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        } ?: -1

    /** The mime type of [file]'s first audio track, or null when it has none. */
    fun audioMime(file: File): String? {
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(file.path)
            val t = audioTrack(ex)
            if (t < 0) null else ex.getTrackFormat(t).getString(MediaFormat.KEY_MIME)
        } catch (_: Throwable) {
            null
        } finally {
            ex.release()
        }
    }

    class Cancelled : RuntimeException("cancelled")

    /**
     * Decode [file]'s first audio track to interleaved 16-bit PCM, handing it over in
     * chunks. [onFormat] comes first, with the sample rate and channel count the PCM
     * is actually in -- a decoder may report them only once it has started.
     */
    fun decode(
        file: File,
        cancelled: () -> Boolean,
        onFormat: (rate: Int, channels: Int) -> Unit,
        onPcm: (pcm: ShortArray, count: Int) -> Unit,
    ) {
        val ex = MediaExtractor()
        var dec: MediaCodec? = null
        try {
            ex.setDataSource(file.path)
            val t = audioTrack(ex)
            require(t >= 0) { "there is no sound in that file" }
            ex.selectTrack(t)
            val fmt = ex.getTrackFormat(t)
            val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            dec = codec
            codec.configure(fmt, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var inDone = false
            var formatSent = false
            var float = false
            var shorts = ShortArray(0)
            while (true) {
                if (cancelled()) throw Cancelled()
                if (!inDone) {
                    val i = codec.dequeueInputBuffer(10_000L)
                    if (i >= 0) {
                        val buf = codec.getInputBuffer(i)!!
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inDone = true
                        } else {
                            codec.queueInputBuffer(i, 0, n, ex.sampleTime.coerceAtLeast(0L), 0)
                            ex.advance()
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000L)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED || (o >= 0 && !formatSent)) {
                    val of = codec.outputFormat
                    float = of.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        of.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    onFormat(of.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                        of.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
                    formatSent = true
                }
                if (o >= 0) {
                    val buf = codec.getOutputBuffer(o)
                    if (buf != null && info.size > 0) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        val b = buf.slice().order(ByteOrder.nativeOrder())
                        val n = if (float) info.size / 4 else info.size / 2
                        if (shorts.size < n) shorts = ShortArray(n)
                        if (float) {
                            val fb = b.asFloatBuffer()
                            for (k in 0 until n)
                                shorts[k] = (fb.get(k).coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                        } else {
                            b.asShortBuffer().get(shorts, 0, n)
                        }
                        onPcm(shorts, n)
                    }
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        } finally {
            runCatching { dec?.stop() }
            runCatching { dec?.release() }
            ex.release()
        }
    }

    /**
     * PCM in, AAC-LC in an .m4a out. For a track that did not arrive as AAC: the MP4
     * export can then always carry the sound across unchanged.
     */
    class AacWriter(target: File, private val rate: Int, private val channels: Int) {
        private val codec = MediaCodec.createEncoderByType(AAC)
        private val muxer = MediaMuxer(target.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        private val info = MediaCodec.BufferInfo()
        private var track = -1
        private var started = false
        private var frames = 0L

        init {
            val fmt = MediaFormat.createAudioFormat(AAC, rate, channels).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 96_000 * channels.coerceIn(1, 2))
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
            }
            codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
        }

        private fun ptsUs() = frames * 1_000_000L / rate

        fun write(pcm: ShortArray, count: Int) {
            var off = 0
            while (off < count) {
                val i = codec.dequeueInputBuffer(10_000L)
                if (i < 0) { drain(false); continue }
                val buf = codec.getInputBuffer(i)!!
                buf.clear()
                val room = buf.remaining() / 2
                // Whole sample frames only, so a channel never slips into its neighbour.
                var n = minOf(room, count - off)
                n -= n % channels.coerceAtLeast(1)
                if (n <= 0) error("the AAC encoder's input buffer is too small")
                buf.order(ByteOrder.nativeOrder()).asShortBuffer().put(pcm, off, n)
                codec.queueInputBuffer(i, 0, n * 2, ptsUs(), 0)
                frames += n / channels.coerceAtLeast(1)
                off += n
                drain(false)
            }
        }

        fun finish() {
            while (true) {
                val i = codec.dequeueInputBuffer(10_000L)
                if (i >= 0) {
                    codec.queueInputBuffer(i, 0, 0, ptsUs(), MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    break
                }
                drain(false)
            }
            drain(true)
            check(started) { "the AAC encoder produced nothing" }
            muxer.stop()
        }

        fun release() {
            runCatching { codec.stop() }
            runCatching { codec.release() }
            runCatching { muxer.release() }
        }

        private fun drain(eos: Boolean) {
            var idle = 0
            while (true) {
                val o = codec.dequeueOutputBuffer(info, if (eos) 10_000L else 0L)
                when {
                    o == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (!eos) return
                        if (++idle > 1000) error("the AAC encoder did not finish")
                    }
                    o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        track = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                        started = true
                    }
                    o >= 0 -> {
                        val buf = codec.getOutputBuffer(o)
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (buf != null && info.size > 0 && started) {
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            muxer.writeSampleData(track, buf, info)
                        }
                        codec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                }
            }
        }
    }
}

/**
 * An AAC track copied sample for sample into the film's muxer: no decode, no
 * re-encode, no loss. Cut at the film's end; a track shorter than the film leaves
 * the rest silent.
 */
class AudioPassthrough private constructor(
    private val ex: MediaExtractor,
    private val format: MediaFormat,
    /** Where in the track the film being made starts: one scene of a film starts part-way in. */
    private val fromUs: Long = 0L,
) {

    private var track = -1
    private var done = false
    private val buf = ByteBuffer.allocateDirect(
        if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE))
            format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE).coerceAtLeast(64 * 1024)
        else 256 * 1024)
    private val info = MediaCodec.BufferInfo()

    fun addTrack(muxer: MediaMuxer) {
        track = muxer.addTrack(format)
    }

    /**
     * Every sample that, moved [offsetUs] later, starts by [uptoUs] and before the film
     * ends at [endUs] (both on the film's clock).
     */
    fun writeUpTo(muxer: MediaMuxer, uptoUs: Long, endUs: Long, offsetUs: Long = 0L) {
        if (track < 0) return
        while (!done) {
            // The film's clock: the sample's own time, counted from where this film
            // starts in the track, moved later by [offsetUs].
            val own = ex.sampleTime
            if (own < 0) { done = true; return }
            // Sound from before this film's start (the seek lands on or before it).
            if (own < fromUs) { ex.advance(); continue }
            val t = own - fromUs
            if (t + offsetUs >= endUs) { done = true; return }
            if (t + offsetUs > uptoUs) return
            buf.clear()
            val n = ex.readSampleData(buf, 0)
            if (n < 0) { done = true; return }
            info.set(0, n, t + offsetUs, if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0)
                MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
            muxer.writeSampleData(track, buf, info)
            ex.advance()
        }
    }

    fun close() = ex.release()

    companion object {
        /** Null when [file] holds no AAC track to carry, or nothing of it from [fromUs], where the film starts. */
        fun open(file: File, fromUs: Long = 0L): AudioPassthrough? {
            val ex = MediaExtractor()
            return try {
                ex.setDataSource(file.path)
                val t = SoundCodecs.audioTrack(ex)
                val fmt = if (t >= 0) ex.getTrackFormat(t) else null
                if (fmt == null || fmt.getString(MediaFormat.KEY_MIME) != SoundCodecs.AAC) {
                    ex.release(); null
                } else {
                    ex.selectTrack(t)
                    if (fromUs > 0L) ex.seekTo(fromUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                    // Nothing left from where the film starts (a scene that starts after
                    // the sound has ended): no track at all. A track the muxer was given
                    // and never a sample makes it refuse to finish the file, and the
                    // scene could not be exported.
                    while (ex.sampleTime in 0 until fromUs) ex.advance()
                    if (ex.sampleTime < 0) { ex.release(); return null }
                    AudioPassthrough(ex, fmt, fromUs.coerceAtLeast(0L))
                }
            } catch (_: Throwable) {
                ex.release(); null
            }
        }
    }
}
