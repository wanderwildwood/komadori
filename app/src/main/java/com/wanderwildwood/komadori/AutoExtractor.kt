package com.wanderwildwood.komadori

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaFormat
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Turns the recording of an auto-shoot run into the film's frames. Blocks: run it on
 * a worker thread.
 *
 * The recording is decoded from its first picture to its last, and each picture
 * [AutoShoot.pick] chose is drawn once -- the right way up, cut to the film's shape
 * when the stream was not -- read back, and saved as a JPEG under its number in the
 * run. A picture that stands for two frames of film is saved twice.
 *
 * ## Why through OpenGL
 *
 * A decoder's pictures are YUV, in whichever of several matrices and ranges the
 * encoder wrote and in a layout that is the phone maker's own. Reading those bytes and
 * converting them here would mean choosing all three correctly for every phone, and
 * getting one wrong tints or flattens every frame of the run against the stills
 * beside it. Drawn as a texture, the picture is converted by the phone's own graphics
 * driver, exactly as it is when the phone plays a video -- and the turn upright and
 * the crop come free in the same draw, where turning a decoded bitmap would be a
 * second copy of every frame.
 *
 * Memory is one frame's pixels twice (read back, then as a bitmap) whatever the
 * length of the run. Each frame is written under another name and renamed, so a kill
 * leaves whole frames and at most one stray part ([AutoLanding]).
 */
class AutoExtractor(private val job: Job) {

    class Job(
        val stream: File,
        /** The film's folder; frames go to [AutoLanding.waiting] inside it. */
        val film: File,
        val pick: AutoShoot.Pick,
        /** When each recorded picture was taken, as the recorder wrote them down. */
        val stamps: LongArray,
        /** The part of each recorded picture that is the film's, in the stream's own pixels. */
        val crop: Mp4Plan.Crop,
        /** Degrees clockwise that put a recorded picture upright: what a still's orientation says. */
        val turn: Int,
        val onProgress: (done: Int, total: Int) -> Unit,
    )

    /**
     * @param written frames saved, counted from the run's first with none missing
     * @param why null when every frame was saved; otherwise what stopped it
     * @param outOfRoom whether it stopped for want of room
     */
    class Result(val written: Int, val w: Int, val h: Int, val why: String?, val outOfRoom: Boolean)

    fun run(): Result {
        val quarter = ((job.turn % 360 + 360) % 360) / 90
        val outW = if (quarter % 2 == 1) job.crop.height else job.crop.width
        val outH = if (quarter % 2 == 1) job.crop.width else job.crop.height
        val total = job.pick.frames
        // Which frames of film each recorded picture stands for.
        val first = IntArray(job.stamps.size) { -1 }
        val copies = IntArray(job.stamps.size)
        for ((k, src) in job.pick.slots.withIndex()) {
            if (first[src] < 0) first[src] = k
            copies[src]++
        }
        val byStamp = HashMap<Long, Int>(job.stamps.size * 2)
        for ((i, t) in job.stamps.withIndex()) byStamp[t] = i

        var written = 0
        var why: String? = null
        var outOfRoom = false
        var decoder: MediaCodec? = null
        var gl: Grabber? = null
        var reader: AutoStream.Reader? = null
        var bitmap: Bitmap? = null
        val began = System.nanoTime()
        var drawNs = 0L
        var saveNs = 0L
        try {
            reader = AutoStream.Reader(BufferedInputStream(FileInputStream(job.stream), 1 shl 18))
            val head = reader.header() ?: error("the recording has no beginning")
            gl = Grabber(outW, outH, head.w, head.h, job.crop, quarter)
            val fmt = MediaFormat.createVideoFormat(head.mime, head.w, head.h)
            head.config.forEachIndexed { i, c -> fmt.setByteBuffer("csd-$i", ByteBuffer.wrap(c)) }
            val dec = MediaCodec.createDecoderByType(head.mime)
            decoder = dec
            dec.configure(fmt, gl.surface, null, 0)
            dec.start()
            val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            bitmap = bmp
            val part = File(job.film, AutoLanding.PART)

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var seen = 0
            var idle = 0
            while (!outputDone && why == null) {
                if (!inputDone) {
                    val i = dec.dequeueInputBuffer(10_000L)
                    if (i >= 0) {
                        val s = reader.next()
                        if (s == null) {
                            dec.queueInputBuffer(i, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            val buf = dec.getInputBuffer(i) ?: error("the decoder gave no buffer")
                            buf.clear()
                            buf.put(s.bytes, 0, s.size)
                            dec.queueInputBuffer(i, 0, s.size, s.ptsUs,
                                if (s.key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                        }
                    }
                }
                val o = dec.dequeueOutputBuffer(info, 10_000L)
                if (o == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    // Five seconds with nothing in and nothing out is a decoder that has hung.
                    if (++idle > 500) error("the decoder stopped answering")
                    continue
                }
                if (o < 0) continue
                idle = 0
                val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                // By the time it was taken; by its place in line if a decoder ever changed one.
                val src = if (info.size > 0) (byStamp[info.presentationTimeUs] ?: seen) else -1
                if (info.size > 0) seen++
                val wanted = src in first.indices && first[src] >= 0 && first[src] >= written
                dec.releaseOutputBuffer(o, wanted)
                if (wanted) {
                    var t = System.nanoTime()
                    gl.await()
                    gl.draw()
                    gl.readInto(bmp)
                    drawNs += System.nanoTime() - t
                    t = System.nanoTime()
                    repeat(copies[src]) { c ->
                        val k = first[src] + c
                        if (why != null || k != written) return@repeat
                        if (!AutoShoot.roomToSave(job.film.usableSpace, outW, outH)) {
                            why = "no room left"; outOfRoom = true
                            return@repeat
                        }
                        val ok = runCatching {
                            FileOutputStream(part).use { bmp.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }
                            part.length() > 0L && part.renameTo(File(job.film, AutoLanding.waiting(k + 1)))
                        }.getOrDefault(false)
                        if (!ok) {
                            runCatching { part.delete() }
                            why = "a frame could not be written"
                            outOfRoom = job.film.usableSpace < AutoShoot.RESERVE_BYTES
                        } else {
                            written++
                            job.onProgress(written, total)
                        }
                    }
                    saveNs += System.nanoTime() - t
                }
                if (end || written >= total) outputDone = true
            }
            if (why == null && written < total) why = "the recording ended early"
        } catch (t: Throwable) {
            Log.e(TAG, "saving the run's frames failed", t)
            why = t.message ?: t.javaClass.simpleName
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { gl?.release() }
            runCatching { reader?.close() }
            runCatching { bitmap?.recycle() }
        }
        val ms = (System.nanoTime() - began) / 1_000_000
        Log.i(TAG, "saved $written of $total frames at ${outW}x$outH (turned ${quarter * 90}) in $ms ms: " +
            "decode and draw ${drawNs / 1_000_000} ms, JPEG and write ${saveNs / 1_000_000} ms" +
            (if (written > 0) ", ${ms / written} ms a frame" else "") + (why?.let { " -- $it" } ?: ""))
        return Result(written, outW, outH, why, outOfRoom)
    }

    /**
     * The decoder's output as a texture, drawn into an off-screen picture of the
     * frame's size and read back. Made, used and released on one thread.
     */
    private class Grabber(
        val w: Int, val h: Int, streamW: Int, streamH: Int, crop: Mp4Plan.Crop, quarter: Int,
    ) {
        private val display: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        private val context: EGLContext
        private val eglSurface: EGLSurface
        private val program: Int
        private val texture: Int
        private val texMatrix = FloatArray(16)
        private val pixels: ByteBuffer = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        private val uv: FloatBuffer
        private val listener = HandlerThread("auto-frames").apply { start() }
        private val lock = Object()
        private var available = false
        val surfaceTexture: SurfaceTexture
        val surface: Surface

        init {
            val version = IntArray(2)
            check(EGL14.eglInitialize(display, version, 0, version, 1)) { "eglInitialize failed" }
            val attribs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_NONE)
            val configs = arrayOfNulls<EGLConfig>(1)
            val n = IntArray(1)
            check(EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, n, 0) && n[0] > 0) { "no off-screen EGL config" }
            val config = configs[0]!!
            context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            check(context != EGL14.EGL_NO_CONTEXT) { "eglCreateContext failed" }
            eglSurface = EGL14.eglCreatePbufferSurface(display, config,
                intArrayOf(EGL14.EGL_WIDTH, w, EGL14.EGL_HEIGHT, h, EGL14.EGL_NONE), 0)
            check(eglSurface != EGL14.EGL_NO_SURFACE) { "no off-screen picture of ${w}x$h" }
            check(EGL14.eglMakeCurrent(display, eglSurface, eglSurface, context)) { "eglMakeCurrent failed" }

            program = link(VERTEX, FRAGMENT)
            val t = IntArray(1)
            GLES20.glGenTextures(1, t, 0)
            texture = t[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glViewport(0, 0, w, h)
            GLES20.glPixelStorei(GLES20.GL_PACK_ALIGNMENT, 1)

            surfaceTexture = SurfaceTexture(texture)
            // On a thread of its own: this one is busy waiting for exactly this call.
            surfaceTexture.setOnFrameAvailableListener({
                synchronized(lock) { available = true; lock.notifyAll() }
            }, Handler(listener.looper))
            surface = Surface(surfaceTexture)
            uv = floats(*AutoTurn.corners(streamW, streamH, crop, quarter))
        }

        /** Wait for the picture the decoder was just told to show, and make it the texture. */
        fun await() {
            synchronized(lock) {
                val until = System.currentTimeMillis() + 3000L
                while (!available) {
                    val left = until - System.currentTimeMillis()
                    check(left > 0L) { "a decoded picture never arrived" }
                    lock.wait(left)
                }
                available = false
            }
            surfaceTexture.updateTexImage()
            surfaceTexture.getTransformMatrix(texMatrix)
        }

        fun draw() {
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glUseProgram(program)
            val pos = GLES20.glGetAttribLocation(program, "aPos")
            val tex = GLES20.glGetAttribLocation(program, "aTex")
            GLES20.glEnableVertexAttribArray(pos)
            GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 0, QUAD)
            GLES20.glEnableVertexAttribArray(tex)
            GLES20.glVertexAttribPointer(tex, 2, GLES20.GL_FLOAT, false, 0, uv)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "uTex"), 0)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uMatrix"), 1, false, texMatrix, 0)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glFinish()
        }

        fun readInto(bmp: Bitmap) {
            pixels.rewind()
            GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
            val e = GLES20.glGetError()
            check(e == GLES20.GL_NO_ERROR) { "reading the picture back failed ($e)" }
            pixels.rewind()
            bmp.copyPixelsFromBuffer(pixels)
        }

        fun release() {
            runCatching { surface.release() }
            runCatching { surfaceTexture.release() }
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, eglSurface)
            EGL14.eglDestroyContext(display, context)
            EGL14.eglReleaseThread()
            // Not eglTerminate: the display is the whole app's, and the screen is drawn through it.
            listener.quitSafely()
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
        const val TAG = CameraController.AUTO_TAG

        /** A frame of video gains nothing from the 98 a still is saved at, and costs twice the room. */
        const val QUALITY = 95

        private const val VERTEX =
            "attribute vec4 aPos; attribute vec2 aTex; uniform mat4 uMatrix; varying vec2 vTex;\n" +
            "void main() { gl_Position = aPos; vTex = (uMatrix * vec4(aTex, 0.0, 1.0)).xy; }\n"
        private const val FRAGMENT =
            "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float; varying vec2 vTex; uniform samplerExternalOES uTex;\n" +
            "void main() { gl_FragColor = vec4(texture2D(uTex, vTex).rgb, 1.0); }\n"

        private fun floats(vararg v: Float): FloatBuffer =
            ByteBuffer.allocateDirect(v.size * 4).order(ByteOrder.nativeOrder())
                .asFloatBuffer().apply { put(v); position(0) }

        /**
         * A full-frame strip, in the order [AutoTurn.corners] gives its corners: the
         * saved frame's top-left, top-right, bottom-left, bottom-right. The frame's TOP
         * is drawn at the BOTTOM of the off-screen picture (y = -1), because reading
         * pixels back starts from the bottom row, and the first row read is the first
         * row of the bitmap.
         */
        private val QUAD = floats(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
    }
}

/**
 * Where each corner of a saved frame comes from in the recorded picture: the crop and
 * the turn upright, as arithmetic, so it is tested off the phone.
 */
object AutoTurn {
    /**
     * For the saved frame's top-left, top-right, bottom-left and bottom-right corners,
     * the point of the recorded picture each shows, as (u, v) pairs with u across from
     * the left and v UP from the bottom, both 0..1 -- the way a texture is addressed.
     *
     * @param quarter quarter turns clockwise that put the recorded picture upright
     */
    fun corners(streamW: Int, streamH: Int, crop: Mp4Plan.Crop, quarter: Int): FloatArray {
        val a0 = crop.left.toFloat() / streamW
        val a1 = crop.right.toFloat() / streamW
        val b0 = crop.top.toFloat() / streamH
        val b1 = crop.bottom.toFloat() / streamH
        val out = FloatArray(8)
        var i = 0
        for ((p, q) in listOf(0f to 0f, 1f to 0f, 0f to 1f, 1f to 1f)) {
            val (a, b) = source(p, q, quarter)
            out[i++] = a0 + a * (a1 - a0)
            out[i++] = 1f - (b0 + b * (b1 - b0))
        }
        return out
    }

    /**
     * The point of the recorded picture, across and DOWN from its top-left, that lands
     * at (p across, q down) of the picture turned [quarter] quarter turns clockwise.
     */
    fun source(p: Float, q: Float, quarter: Int): Pair<Float, Float> = when (((quarter % 4) + 4) % 4) {
        1 -> q to 1f - p
        2 -> 1f - p to 1f - q
        3 -> 1f - q to p
        else -> p to q
    }
}
