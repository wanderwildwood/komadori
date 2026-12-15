package com.wanderwildwood.komadori

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.media.ExifInterface
import android.net.Uri
import android.view.View
import java.io.File

/**
 * A reference picture held over the live view as a ghost: a drawing, a storyboard
 * panel, the first frame of an earlier take.
 *
 * It belongs to the film, not to the app: it is copied into the film's folder as
 * `reference.jpg` (strength beside it in `reference.txt`). The name does not start
 * with `frame_`, which is the only thing frame listing, renumbering, export and the
 * hash harness look for, so none of them can mistake it for a frame; and nothing
 * in the capture path ever draws it into a saved picture. Duplicating a film copies
 * it along with the rest of the folder.
 */
object ReferenceStill {

    const val FILE = "reference.jpg"
    const val STRENGTH_FILE = "reference.txt"
    const val DEFAULT_STRENGTH = 40
    /** Request code for the picker. Every picker's code is listed in [Pickers.ALL]. */
    const val REQUEST = 46

    fun clampStrength(percent: Int): Int = percent.coerceIn(0, 100)

    /** The 0..255 alpha a strength in percent draws at. */
    fun alphaFor(percent: Int): Int = (clampStrength(percent) * 255 + 50) / 100

    /** Stored text to strength; anything unreadable is the default. */
    fun parseStrength(text: String?): Int =
        text?.trim()?.toIntOrNull()?.let { clampStrength(it) } ?: DEFAULT_STRENGTH

    /**
     * The largest power-of-two sample size that still leaves the picture at least
     * [targetW] by [targetH] pixels, so a big picture is never held at full size but
     * is never decoded smaller than the view either. At least 1.
     */
    fun sampleSize(srcW: Int, srcH: Int, targetW: Int, targetH: Int): Int {
        if (srcW <= 0 || srcH <= 0 || targetW <= 0 || targetH <= 0) return 1
        var s = 1
        while (srcW / (s * 2) >= targetW && srcH / (s * 2) >= targetH) s *= 2
        return s
    }

    /**
     * What an EXIF orientation value asks for: turn clockwise by this many degrees,
     * then mirror left to right if the flag is set. (1 is upright and needs nothing.)
     */
    data class Fix(val degrees: Int, val mirror: Boolean)

    fun fixFor(orientation: Int): Fix = when (orientation) {
        2 -> Fix(0, true)
        3 -> Fix(180, false)
        4 -> Fix(180, true)
        5 -> Fix(90, true)
        6 -> Fix(90, false)
        7 -> Fix(270, true)
        8 -> Fix(270, false)
        else -> Fix(0, false)
    }

    fun pickIntent(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        // Any image type.
        type = "image/*"
        addCategory(Intent.CATEGORY_OPENABLE)
    }

    fun file(dir: File) = File(dir, FILE)

    fun has(dir: File?): Boolean = dir != null && file(dir).isFile

    fun readStrength(dir: File): Int =
        parseStrength(runCatching { File(dir, STRENGTH_FILE).readText() }.getOrNull())

    fun writeStrength(dir: File, percent: Int) {
        runCatching { File(dir, STRENGTH_FILE).writeText("${clampStrength(percent)}\n") }
    }

    /**
     * Copy a picked picture into the film as `reference.jpg`, upright, downsampled to
     * about the view's size. Returns false if it could not be read or written; the
     * film's existing reference is then left alone.
     */
    fun import(ctx: Context, uri: Uri, dir: File, targetW: Int, targetH: Int): Boolean {
        val resolver = ctx.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false
        val orientation = runCatching {
            resolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)
            }
        }.getOrNull() ?: 1
        // The view is the shape of the frame, which may be landscape or portrait
        // whichever way the picture was taken: ask for the larger side either way.
        val big = maxOf(targetW, targetH).coerceAtLeast(1)
        val sample = sampleSize(bounds.outWidth, bounds.outHeight, big, big)
        val decoded = runCatching {
            resolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
            }
        }.getOrNull() ?: return false
        val fix = fixFor(orientation)
        val upright = if (fix.degrees == 0 && !fix.mirror) decoded else {
            val m = Matrix()
            if (fix.degrees != 0) m.postRotate(fix.degrees.toFloat())
            if (fix.mirror) m.postScale(-1f, 1f)
            Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true)
                .also { if (it !== decoded) decoded.recycle() }
        }
        val tmp = File(dir, "$FILE.tmp")
        val ok = runCatching {
            tmp.outputStream().use { upright.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        }.getOrDefault(false)
        upright.recycle()
        if (!ok || tmp.length() == 0L) { tmp.delete(); return false }
        val target = file(dir)
        if (!tmp.renameTo(target)) { tmp.delete(); return false }
        return true
    }

    fun remove(dir: File) {
        file(dir).delete()
        File(dir, STRENGTH_FILE).delete()
    }

    /** Decode the film's reference at about the view's size, or null if there is none. */
    fun load(dir: File, targetW: Int, targetH: Int): Bitmap? {
        val f = file(dir)
        if (!f.isFile) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, bounds)
        val big = maxOf(targetW, targetH).coerceAtLeast(1)
        val sample = sampleSize(bounds.outWidth, bounds.outHeight, big, big)
        return BitmapFactory.decodeFile(f.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample })
    }
}

/**
 * Draws the reference still stretched over its own bounds. It is given the very same
 * bounds as the onion skin (the frame's rectangle inside the preview), so it lines
 * up with the frame the way a ghost does, and it lives in the zoom layer so it
 * zooms with the picture.
 */
class ReferenceView(context: Context) : View(context) {
    private var bitmap: Bitmap? = null
    private val paint = Paint().apply { isFilterBitmap = true }
    private val dst = Rect()

    var strength: Int = ReferenceStill.DEFAULT_STRENGTH
        set(v) { field = ReferenceStill.clampStrength(v); invalidate() }

    fun setPicture(b: Bitmap?) {
        val old = bitmap
        bitmap = b
        visibility = if (b != null) VISIBLE else GONE
        invalidate()
        if (old != null && old !== b && !old.isRecycled) old.recycle()
    }

    val hasPicture: Boolean get() = bitmap != null

    override fun onDraw(canvas: Canvas) {
        val b = bitmap ?: return
        if (b.isRecycled) return
        dst.set(0, 0, width, height)
        paint.alpha = ReferenceStill.alphaFor(strength)
        canvas.drawBitmap(b, null, dst, paint)
    }
}
