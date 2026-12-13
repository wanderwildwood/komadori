package com.wanderwildwood.komadori

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Rect
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream

/**
 * A film to an animated GIF, on the phone. Run it on a worker thread: it blocks.
 *
 * The drawing mirrors Mp4Encoder: each source frame is decoded once (subsampled
 * when the photograph is much larger than a GIF), cropped to the film's shape and
 * scaled into one reused bitmap with its colour adjustment applied on the way. What
 * the movie does with a GPU texture, this does with an int array: the fades are
 * blended into it, and its palette and indices are made by [Quantizer].
 *
 * Memory stays flat whatever the length of the film: one decoded photograph, one
 * 480-wide bitmap, three pictures' worth of ints and bytes, and a file written as it
 * goes. A picture identical to the one before it, which is every beat of a hold, is
 * not encoded again: it lengthens the delay of the picture that is waiting to be
 * written.
 */
class GifEncoder(private val job: Job) : FilmEncoder {

    class Job(
        val frames: List<File>,
        /** Beats each frame is held for, parallel to [frames]. */
        val holds: List<Int>,
        val fps: Int,
        /** The delivery size before the GIF's own limit (Mp4Plan.deliverySize). */
        val size: Mp4Plan.Dims,
        val target: File,
        val filterFor: (Int) -> ColorFilter? = { null },
        val options: ExportOptions = ExportOptions(),
    )

    @Volatile override var cancelled = false

    override val frameCount: Int get() = job.frames.size

    override var onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }

    /** How many frames the last [run] wrote, for the harness. */
    var framesWritten = 0
        private set

    override fun run(): Mp4Encoder.Result {
        val size = Gif.size(job.size)
        job.target.delete()
        var stream: BufferedOutputStream? = null
        var ok = false
        try {
            val out = BufferedOutputStream(FileOutputStream(job.target), 64 * 1024)
            stream = out
            val writer = GifWriter(out, size.w, size.h)
            val clock = Gif.DelayClock(job.fps)
            val opts = job.options

            // The picture waiting to be written, and how many beats it has so far.
            var pending: IndexedFrame? = null
            var pendingBeats = 0
            val pendingRgb = IntArray(size.w * size.h)
            fun flush() {
                pending?.let { writer.add(it, clock.next(pendingBeats)) }
                pending = null
                pendingBeats = 0
            }
            fun push(rgb: IntArray, beats: Int) {
                if (pending != null && java.util.Arrays.equals(rgb, pendingRgb)) {
                    pendingBeats += beats
                    return
                }
                flush()
                System.arraycopy(rgb, 0, pendingRgb, 0, rgb.size)
                pending = Quantizer.frame(rgb, size.w)
                pendingBeats = beats
            }

            val bmp = Bitmap.createBitmap(size.w, size.h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            val cur = IntArray(size.w * size.h)
            val mix = IntArray(size.w * size.h)
            val fadeIn = Fades.weights(Fades.framesIn(opts, job.fps), rising = true)
            val fadeOut = Fades.weights(Fades.framesOut(opts, job.fps), rising = false)

            for ((i, f) in job.frames.withIndex()) {
                if (cancelled) return Mp4Encoder.Result.Cancelled
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(f.path, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0)
                    return Mp4Encoder.Result.Failed("${f.name} could not be read")
                val sample = Mp4Plan.sampleSize(Mp4Plan.Dims(bounds.outWidth, bounds.outHeight), size)
                val src = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }) ?: return Mp4Encoder.Result.Failed("${f.name} could not be decoded")
                val c = Mp4Plan.cropFor(Mp4Plan.Dims(src.width, src.height), size)
                canvas.drawColor(Color.BLACK)
                paint.colorFilter = job.filterFor(i)
                canvas.drawBitmap(src, Rect(c.left, c.top, c.right, c.bottom),
                    Rect(0, 0, size.w, size.h), paint)
                src.recycle()
                bmp.getPixels(cur, 0, size.w, 0, 0, size.w, size.h)

                if (i == 0) for (w in fadeIn) {
                    Fades.blend(cur, mix, w, opts.fadeIn.rgb)
                    push(mix, 1)
                }
                push(cur, job.holds.getOrElse(i) { 1 }.coerceAtLeast(1))
                // The last picture is still in [cur]: sink it into the colour.
                if (i == job.frames.lastIndex) for (w in fadeOut) {
                    Fades.blend(cur, mix, w, opts.fadeOut.rgb)
                    push(mix, 1)
                }
                onProgress(i + 1, job.frames.size)
            }
            bmp.recycle()
            if (cancelled) return Mp4Encoder.Result.Cancelled
            flush()
            if (writer.frames == 0) return Mp4Encoder.Result.Failed("there was nothing to write")
            writer.finish()
            out.close()
            stream = null
            framesWritten = writer.frames
            ok = true
            return Mp4Encoder.Result.Done(size, job.target.length(), false)
        } catch (t: Throwable) {
            android.util.Log.e("komadori", "gif export failed", t)
            return Mp4Encoder.Result.Failed(t.message ?: t.javaClass.simpleName)
        } finally {
            runCatching { stream?.close() }
            if (!ok || cancelled) runCatching { job.target.delete() }
        }
    }
}
