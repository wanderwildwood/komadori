package com.wanderwildwood.komadori

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.view.Surface
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * A film to H.264 in an MP4, on the phone. Run it on a worker thread: it blocks.
 *
 * Kept thin on purpose. Sizes, timing, cropping and bitrate are decided in Mp4Plan,
 * which is tested off the device; this only carries the decisions out, because none
 * of it can run anywhere but on a phone.
 *
 * ## Why a Surface and EGL, not YUV buffers
 *
 * The encoder is fed through its input Surface (COLOR_FormatSurface), drawn with
 * OpenGL ES. The alternatives were worse here:
 *
 * - YUV byte buffers make this code choose the colour matrix, the range and the
 *   plane layout, and get each one right for every vendor's encoder. Through a
 *   Surface the driver converts RGB the way its own encoder expects, which is the
 *   one party guaranteed to know.
 * - Drawing on the Surface with lockHardwareCanvas would avoid EGL, but a canvas
 *   frame is stamped with the wall-clock time it was posted. Stop motion is all
 *   about exact beats, and only eglPresentationTimeANDROID lets each picture carry
 *   the time it is meant to be shown.
 *
 * Each source frame is decoded once (subsampled when the film is smaller than the
 * photograph), cropped and scaled into one reused film-sized bitmap -- with its
 * colour adjustment applied through a ColorFilter on the way -- and uploaded as one
 * texture, which is then drawn once per beat of its hold. Memory stays flat: one
 * decoded photograph and one film-sized bitmap, whatever the length of the film.
 */
class Mp4Encoder(private val job: Job) : FilmEncoder {

    /** Everything one export needs, snapshotted before the worker starts. */
    class Job(
        val frames: List<File>,
        /** Beats each frame is held for, parallel to [frames]. */
        val holds: List<Int>,
        val fps: Int,
        /** The delivery size before encoder limits (Mp4Plan.deliverySize). */
        val size: Mp4Plan.Dims,
        val target: File,
        /** A colour adjustment per frame, or null for none. */
        val filterFor: (Int) -> ColorFilter? = { null },
        /** An AAC track to carry across unchanged, or null for a silent film. */
        val sound: File? = null,
        /** Fades: extra pictures before and after the film, and the sound waits for the first. */
        val options: ExportOptions = ExportOptions(),
        /** Where in [sound] these frames start, when they are one scene of a longer film. */
        val soundStartUs: Long = 0L,
        /**
         * Makes the track to carry in place of [sound]: the film's sound and its
         * narration mixed ([NarrationMix]). Run on the worker, before the first
         * picture; it starts with the movie's first frame, so [soundStartUs] is not
         * applied to it. A mix that fails fails the export: a movie that has quietly
         * lost its narration is worse than no movie.
         */
        val mix: ((cancelled: () -> Boolean) -> File)? = null,
    )

    sealed class Result {
        data class Done(val size: Mp4Plan.Dims, val bytes: Long, val withSound: Boolean) : Result()
        object Cancelled : Result()
        data class Failed(val why: String) : Result()
    }

    @Volatile override var cancelled = false

    /** How many source frames the progress counts through. */
    override val frameCount: Int get() = job.frames.size

    /** Called after each source frame, from the worker thread. */
    override var onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }

    override fun run(): Result {
        val (codecName, size) = chooseEncoder(job.size, job.fps)
            ?: return Result.Failed("no H.264 encoder on this phone takes ${job.size} or any smaller size of that shape")
        job.target.delete()
        var codec: MediaCodec? = null
        var input: Surface? = null
        var egl: EglInput? = null
        var muxer: MediaMuxer? = null
        var audio: AudioPassthrough? = null
        var mixed: File? = null
        var wroteAny = false
        try {
            mixed = job.mix?.invoke { cancelled }
            if (cancelled) return Result.Cancelled
            audio = mixed?.let { AudioPassthrough.open(it) ?: error("the mixed sound could not be read") }
                ?: job.sound?.let { AudioPassthrough.open(it, job.soundStartUs) }
            val fmt = MediaFormat.createVideoFormat(MIME, size.w, size.h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, Mp4Plan.bitrate(size, job.fps))
                setInteger(MediaFormat.KEY_FRAME_RATE, job.fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            codec = MediaCodec.createByCodecName(codecName)
            codec.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            input = codec.createInputSurface()
            codec.start()
            egl = EglInput(input, size)
            val mux = MediaMuxer(job.target.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = mux

            val opts = job.options
            val fadeIn = Fades.weights(Fades.framesIn(opts, job.fps), rising = true)
            val fadeOut = Fades.weights(Fades.framesOut(opts, job.fps), rising = false)
            val durationUs = Fades.durationUs(job.holds, opts, job.fps)
            // The sound waits out the fade in, so it starts with the first real picture.
            val drain = Drain(codec, mux, audio, durationUs, Fades.audioOffsetUs(opts, job.fps))

            val frameBmp = Bitmap.createBitmap(size.w, size.h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(frameBmp)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            var beat = 0L
            for ((i, f) in job.frames.withIndex()) {
                if (cancelled) return Result.Cancelled
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(f.path, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0)
                    return Result.Failed("${f.name} could not be read")
                val sample = Mp4Plan.sampleSize(Mp4Plan.Dims(bounds.outWidth, bounds.outHeight), size)
                val src = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }) ?: return Result.Failed("${f.name} could not be decoded")
                val c = Mp4Plan.cropFor(Mp4Plan.Dims(src.width, src.height), size)
                canvas.drawColor(Color.BLACK)
                paint.colorFilter = job.filterFor(i)
                canvas.drawBitmap(src, Rect(c.left, c.top, c.right, c.bottom),
                    Rect(0, 0, size.w, size.h), paint)
                src.recycle()
                egl.upload(frameBmp)
                if (i == 0) for (w in fadeIn) {
                    if (cancelled) return Result.Cancelled
                    egl.draw(Mp4Plan.ptsUs(beat, job.fps) * 1000L, w, opts.fadeIn.rgb)
                    beat++
                    drain.pump(false)
                }
                repeat(job.holds.getOrElse(i) { 1 }.coerceAtLeast(1)) {
                    if (cancelled) return Result.Cancelled
                    egl.draw(Mp4Plan.ptsUs(beat, job.fps) * 1000L)
                    beat++
                    drain.pump(false)
                }
                // The last picture is still the texture: sink it into the colour.
                if (i == job.frames.lastIndex) for (w in fadeOut) {
                    if (cancelled) return Result.Cancelled
                    egl.draw(Mp4Plan.ptsUs(beat, job.fps) * 1000L, w, opts.fadeOut.rgb)
                    beat++
                    drain.pump(false)
                }
                onProgress(i + 1, job.frames.size)
            }
            frameBmp.recycle()
            codec.signalEndOfInputStream()
            drain.pump(true)
            drain.finishAudio()
            wroteAny = drain.started
            if (!drain.started) return Result.Failed("the encoder produced nothing")
            mux.stop()
            return Result.Done(size, job.target.length(), audio != null)
        } catch (_: SoundCodecs.Cancelled) {
            return Result.Cancelled
        } catch (t: Throwable) {
            android.util.Log.e("komadori", "mp4 export failed", t)
            return Result.Failed(t.message ?: t.javaClass.simpleName)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { egl?.release() }
            runCatching { input?.release() }
            // A muxer that never started cannot be stopped, and one that was stopped
            // above must not be stopped twice; release covers both.
            runCatching { muxer?.release() }
            runCatching { audio?.close() }
            runCatching { mixed?.delete() }
            if (!wroteAny || cancelled) runCatching { job.target.delete() }
        }
    }

    /** Takes the encoder's output into the muxer, and the sound along beside it. */
    private class Drain(
        val codec: MediaCodec,
        val muxer: MediaMuxer,
        val audio: AudioPassthrough?,
        val durationUs: Long,
        /** How far the sound is moved later than it sits in its own file. */
        val audioOffsetUs: Long = 0L,
    ) {
        var started = false
        private var videoTrack = -1
        private val info = MediaCodec.BufferInfo()

        fun pump(endOfStream: Boolean) {
            var idle = 0
            while (true) {
                val idx = codec.dequeueOutputBuffer(info, if (endOfStream) 10_000L else 0L)
                when {
                    idx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (!endOfStream) return
                        // Ten seconds without output after end of stream is a hung
                        // encoder, not a slow one.
                        if (++idle > 1000) error("the encoder did not finish")
                    }
                    idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        check(!started) { "the encoder changed format twice" }
                        videoTrack = muxer.addTrack(codec.outputFormat)
                        audio?.addTrack(muxer)
                        muxer.start()
                        started = true
                    }
                    idx >= 0 -> {
                        val buf = codec.getOutputBuffer(idx)
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (buf != null && info.size > 0 && started) {
                            buf.position(info.offset)
                            buf.limit(info.offset + info.size)
                            muxer.writeSampleData(videoTrack, buf, info)
                            // Interleaved as the picture goes, so a player does not
                            // have to seek to the far end of the file for the sound.
                            audio?.writeUpTo(muxer, info.presentationTimeUs, durationUs, audioOffsetUs)
                        }
                        codec.releaseOutputBuffer(idx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                }
            }
        }

        fun finishAudio() {
            if (started) audio?.writeUpTo(muxer, durationUs, durationUs, audioOffsetUs)
        }
    }

    /**
     * The encoder's input Surface, as an EGL window, drawing one texture full-frame.
     * Must be made, used and released on one thread.
     */
    private class EglInput(surface: Surface, val size: Mp4Plan.Dims) {
        private val display: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        private val context: EGLContext
        private val eglSurface: EGLSurface
        private val program: Int
        private val texture: Int
        private var uploaded = false

        init {
            val version = IntArray(2)
            check(EGL14.eglInitialize(display, version, 0, version, 1)) { "eglInitialize failed" }
            val attribs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL_RECORDABLE_ANDROID, 1,
                EGL14.EGL_NONE)
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            check(EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, count, 0) && count[0] > 0) {
                "no recordable EGL config"
            }
            val config = configs[0]!!
            context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            check(context != EGL14.EGL_NO_CONTEXT) { "eglCreateContext failed" }
            eglSurface = EGL14.eglCreateWindowSurface(display, config, surface,
                intArrayOf(EGL14.EGL_NONE), 0)
            check(eglSurface != EGL14.EGL_NO_SURFACE) { "eglCreateWindowSurface failed" }
            check(EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)) { "eglMakeCurrent failed" }

            program = link(VERTEX, FRAGMENT)
            val t = IntArray(1)
            GLES20.glGenTextures(1, t, 0)
            texture = t[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
            // Not a power of two, so no mipmaps and clamped edges -- the only legal
            // way to sample such a texture in ES 2.
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glViewport(0, 0, size.w, size.h)
        }

        fun upload(bmp: Bitmap) {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
            if (!uploaded) GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
            else GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, bmp)
            uploaded = true
        }

        /** One full-frame picture at [weight] of its strength over the colour [rgb]. */
        fun draw(ptsNs: Long, weight: Float = 1f, rgb: Int = 0) {
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glUseProgram(program)
            val pos = GLES20.glGetAttribLocation(program, "aPos")
            val tex = GLES20.glGetAttribLocation(program, "aTex")
            GLES20.glEnableVertexAttribArray(pos)
            GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 0, QUAD)
            GLES20.glEnableVertexAttribArray(tex)
            GLES20.glVertexAttribPointer(tex, 2, GLES20.GL_FLOAT, false, 0, UV)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "uTex"), 0)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uMix"), weight)
            GLES20.glUniform3f(GLES20.glGetUniformLocation(program, "uCol"),
                (rgb shr 16 and 0xFF) / 255f, (rgb shr 8 and 0xFF) / 255f, (rgb and 0xFF) / 255f)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            EGLExt.eglPresentationTimeANDROID(display, eglSurface, ptsNs)
            check(EGL14.eglSwapBuffers(display, eglSurface)) { "eglSwapBuffers failed" }
        }

        fun release() {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, eglSurface)
            EGL14.eglDestroyContext(display, context)
            EGL14.eglReleaseThread()
            EGL14.eglTerminate(display)
        }

        private fun link(vs: String, fs: String): Int {
            fun compile(type: Int, src: String): Int {
                val s = GLES20.glCreateShader(type)
                GLES20.glShaderSource(s, src)
                GLES20.glCompileShader(s)
                val ok = IntArray(1)
                GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
                check(ok[0] != 0) { "shader: " + GLES20.glGetShaderInfoLog(s) }
                return s
            }
            val p = GLES20.glCreateProgram()
            GLES20.glAttachShader(p, compile(GLES20.GL_VERTEX_SHADER, vs))
            GLES20.glAttachShader(p, compile(GLES20.GL_FRAGMENT_SHADER, fs))
            GLES20.glLinkProgram(p)
            val ok = IntArray(1)
            GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
            check(ok[0] != 0) { "link: " + GLES20.glGetProgramInfoLog(p) }
            return p
        }
    }

    companion object {
        const val MIME = MediaFormat.MIMETYPE_VIDEO_AVC
        private const val EGL_RECORDABLE_ANDROID = 0x3142

        private const val VERTEX =
            "attribute vec4 aPos; attribute vec2 aTex; varying vec2 vTex;\n" +
            "void main() { gl_Position = aPos; vTex = aTex; }\n"
        private const val FRAGMENT =
            "precision mediump float; varying vec2 vTex; uniform sampler2D uTex;\n" +
            "uniform float uMix; uniform vec3 uCol;\n" +
            "void main() { gl_FragColor = vec4(mix(uCol, texture2D(uTex, vTex).rgb, uMix), 1.0); }\n"

        private fun floats(vararg v: Float): FloatBuffer =
            ByteBuffer.allocateDirect(v.size * 4).order(ByteOrder.nativeOrder())
                .asFloatBuffer().apply { put(v); position(0) }

        /** A full-frame strip: bottom-left, bottom-right, top-left, top-right. */
        private val QUAD = floats(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)

        /**
         * A bitmap's first row is its top, and a GL texture's first row is t = 0,
         * while GL draws y = -1 at the bottom. So the bottom of the quad samples
         * t = 1 -- otherwise every film comes out upside down.
         */
        private val UV = floats(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f)

        /**
         * The first size on Mp4Plan's ladder that some H.264 encoder takes at this
         * rate, and that encoder's name. Hardware encoders are listed first by the
         * platform, so this lands on one whenever one fits.
         */
        fun chooseEncoder(film: Mp4Plan.Dims, fps: Int): Pair<String, Mp4Plan.Dims>? {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            for (d in Mp4Plan.sizeLadder(film)) {
                val fmt = MediaFormat.createVideoFormat(MIME, d.w, d.h).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT,
                        MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                }
                val name = runCatching { list.findEncoderForFormat(fmt) }.getOrNull() ?: continue
                return name to d
            }
            return null
        }
    }
}
