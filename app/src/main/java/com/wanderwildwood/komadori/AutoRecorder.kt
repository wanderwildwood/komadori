package com.wanderwildwood.komadori

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream

/**
 * Records an auto-shoot run: the camera's stream through the phone's own video
 * encoder, written to an [AutoStream] file as it arrives.
 *
 * ## Why a video encoder, and not a frame at a time
 *
 * The run has to take 24 pictures a second, each several megapixels, on an ordinary
 * phone. Turning each into a JPEG as it arrives cannot keep that up: one such frame
 * takes a mid-range core a tenth of a second or more, and the frames waiting their
 * turn are 9MB each uncompressed, so they can neither be held in memory nor written
 * out raw (over 200MB a second). The only path through a phone that is built to carry
 * that many pixels that fast is the one its own camera app records video on: the
 * camera hands each frame straight to the hardware encoder, with no copy in between.
 *
 * So the run is recorded that way, at a bitrate about twice what a camera app spends
 * and with a whole picture every second, and the frames are made afterwards
 * ([AutoExtractor]), when there is all the time they need. What reaches the film is
 * a frame of very good video, a little softer than a full still. Memory stays flat
 * whatever the length: the encoder's own few buffers and one being written. If the
 * card is slower than the encoder, the encoder waits, the camera's frames have
 * nowhere to go and are dropped -- and the timestamps show exactly which, so the film
 * says so instead of running short ([AutoShoot.pick]).
 */
class AutoRecorder(
    private val enc: Encoder,
    private val w: Int,
    private val h: Int,
    private val fps: Int,
    private val file: File,
    private val events: Events,
) {
    /** Called on the recorder's own thread. */
    interface Events {
        /** Encoded picture number [count] is on disk; it was taken at [ptsUs]. */
        fun frame(count: Int, ptsUs: Long, firstUs: Long)
        /** The recording cannot go on: the encoder failed, or the card would not take a write. */
        fun failed(why: String)
    }

    /** An encoder that takes a size at a rate. */
    class Encoder(val name: String, val mime: String, val hardware: Boolean, val maxBitrate: Int)

    private val thread = HandlerThread("auto-record").apply { start() }
    private val handler = Handler(thread.looper)
    private var codec: MediaCodec? = null
    private var out: AutoStream.Writer? = null
    private var scratch = ByteArray(1 shl 18)

    /** Where the camera sends its frames. Valid from [start] until [release]. */
    var surface: Surface? = null
        private set

    val bitrate: Int = minOf(AutoShoot.bitrate(w, h, fps), enc.maxBitrate.coerceAtLeast(1_000_000))

    // Written on the recorder's thread, read once it has finished.
    private var stamps = LongArray(1024)
    @Volatile private var count = 0
    @Volatile private var broken: String? = null
    @Volatile private var ended = false
    private var onEnded: (() -> Unit)? = null
    private var bytes = 0L
    private var writeNs = 0L
    private var worstWriteNs = 0L
    private var keys = 0

    /** When each recorded picture was taken, in order. Read after [finish] has answered. */
    fun stamps(): LongArray = stamps.copyOf(count)

    val failure: String? get() = broken

    /** Make the encoder and its input. False when this phone's encoder will not be set up this way. */
    fun start(): Boolean = try {
        val fmt = MediaFormat.createVideoFormat(enc.mime, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            // In real time, as fast as the camera feeds it, and nothing out of order.
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            setInteger(MediaFormat.KEY_OPERATING_RATE, fps)
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
        }
        val c = MediaCodec.createByCodecName(enc.name)
        codec = c
        c.setCallback(callback, handler)
        c.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        surface = c.createInputSurface()
        file.parentFile?.mkdirs()
        out = AutoStream.Writer(BufferedOutputStream(FileOutputStream(file), 1 shl 18))
        c.start()
        Log.i(TAG, "encoder ${enc.name} (${enc.mime}${if (enc.hardware) "" else ", SOFTWARE"}) " +
            "${w}x$h at $fps a second, ${bitrate / 1000} kbit/s")
        true
    } catch (t: Throwable) {
        Log.w(TAG, "encoder ${enc.name} would not start at ${w}x$h: $t")
        release()
        false
    }

    private val callback = object : MediaCodec.Callback() {
        override fun onInputBufferAvailable(c: MediaCodec, index: Int) {}

        override fun onOutputFormatChanged(c: MediaCodec, format: MediaFormat) {
            // What the decoder needs before the first picture. Written once: an encoder
            // that changed its mind part way would be a second recording.
            if (count > 0 || broken != null) return
            val config = listOf("csd-0", "csd-1", "csd-2").mapNotNull { k ->
                runCatching { format.getByteBuffer(k) }.getOrNull()?.let { b ->
                    val d = b.duplicate()
                    ByteArray(d.remaining()).also { d.get(it) }
                }
            }
            write { it.header(AutoStream.Header(enc.mime, w, h, config)) }
        }

        override fun onOutputBufferAvailable(c: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
            try {
                val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                if (!config && info.size > 0 && broken == null) {
                    val buf = c.getOutputBuffer(index)
                    val last = if (count > 0) stamps[count - 1] else Long.MIN_VALUE
                    // A time that does not move forward is not a new moment.
                    if (buf != null && info.presentationTimeUs > last) {
                        if (scratch.size < info.size) scratch = ByteArray(info.size + info.size / 4)
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        buf.get(scratch, 0, info.size)
                        val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                        val t = System.nanoTime()
                        if (write { it.sample(info.presentationTimeUs, key, scratch, info.size) }) {
                            val took = System.nanoTime() - t
                            writeNs += took
                            if (took > worstWriteNs) worstWriteNs = took
                            bytes += info.size
                            if (key) keys++
                            if (count == stamps.size) stamps = stamps.copyOf(count * 2)
                            stamps[count] = info.presentationTimeUs
                            count++
                            events.frame(count, info.presentationTimeUs, stamps[0])
                        }
                    }
                }
                c.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) end()
            } catch (t: Throwable) {
                fail("the encoder stopped: ${t.javaClass.simpleName}")
            }
        }

        override fun onError(c: MediaCodec, e: MediaCodec.CodecException) {
            fail("the encoder failed: ${e.diagnosticInfo}")
        }
    }

    private fun write(what: (AutoStream.Writer) -> Unit): Boolean {
        val o = out ?: return false
        return try { what(o); true } catch (e: java.io.IOException) {
            fail("could not write the recording: ${e.message}")
            false
        }
    }

    private fun fail(why: String) {
        if (broken != null) return
        broken = why
        Log.w(TAG, why)
        events.failed(why)
        // Whoever is waiting for the end of the recording has it now.
        end()
    }

    private fun end() {
        if (ended) return
        ended = true
        runCatching { out?.flush() }
        runCatching { out?.close() }
        out = null
        val n = count
        val span = if (n > 1) stamps[n - 1] - stamps[0] else 0L
        Log.i(TAG, "recording ended: $n pictures, $keys whole ones, ${bytes / 1024} kB, " +
            (if (span > 0) String.format(java.util.Locale.US, "%.2f a second by their own times, ", (n - 1) * 1e6 / span) else "") +
            "writing took ${writeNs / 1_000_000} ms in all, ${worstWriteNs / 1_000_000} ms at worst" +
            (broken?.let { " -- $it" } ?: ""))
        onEnded?.invoke()
        onEnded = null
    }

    /**
     * No more frames are coming: let the encoder finish what it holds, close the
     * file, and call [done] on the recorder's thread. Only once the camera has let go
     * of [surface].
     */
    fun finish(done: () -> Unit) {
        handler.post {
            if (ended) { done(); return@post }
            onEnded = done
            val asked = runCatching { codec?.signalEndOfInputStream() }.isSuccess
            // An encoder that never says it has finished is not waited on for ever.
            handler.postDelayed({ if (!ended) { Log.w(TAG, "the encoder did not finish; taking what is written"); end() } },
                if (asked) 4000L else 0L)
        }
    }

    /** Let the encoder and its thread go. The recording stays on disk. */
    fun release() {
        val c = codec
        codec = null
        runCatching { c?.stop() }
        runCatching { c?.release() }
        runCatching { surface?.release() }
        surface = null
        runCatching { out?.close() }
        out = null
        thread.quitSafely()
    }

    companion object {
        const val TAG = CameraController.AUTO_TAG

        /** A software encoder is only trusted with this many pixels in real time. */
        private const val SOFTWARE_PIXELS = 1280L * 960L

        private val MIMES = listOf(MediaFormat.MIMETYPE_VIDEO_AVC, MediaFormat.MIMETYPE_VIDEO_HEVC)

        /**
         * An encoder for [w] x [h] at [fps], or null when the phone has none. H.264
         * before HEVC: it is the one every phone's camera records with at every size,
         * and the recording is thrown away, so the bits HEVC would save buy nothing.
         * A hardware encoder before a software one, which is given small pictures only.
         * And only a size this phone can also decode, which is how the frames come out.
         */
        fun encoderFor(w: Int, h: Int, fps: Int): Encoder? {
            val list = runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS) }.getOrNull() ?: return null
            val infos = runCatching { list.codecInfos }.getOrNull() ?: return null
            for (hardware in listOf(true, false)) for (mime in MIMES) for (info in infos) {
                if (!info.isEncoder || info.isHardwareAccelerated != hardware) continue
                if (info.supportedTypes.none { it.equals(mime, ignoreCase = true) }) continue
                if (!hardware && w.toLong() * h > SOFTWARE_PIXELS) continue
                val caps = runCatching { info.getCapabilitiesForType(mime) }.getOrNull() ?: continue
                if (caps.colorFormats.none { it == MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface }) continue
                val v = caps.videoCapabilities ?: continue
                if (!runCatching { v.areSizeAndRateSupported(w, h, fps.toDouble()) }.getOrDefault(false)) continue
                // A recording nothing here can play back would be a run with no frames.
                val readable = runCatching { list.findDecoderForFormat(MediaFormat.createVideoFormat(mime, w, h)) }.getOrNull()
                if (readable == null) continue
                return Encoder(info.name, mime, hardware, v.bitrateRange.upper)
            }
            return null
        }
    }
}
