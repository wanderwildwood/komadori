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
 * Reference pictures held over the live view as ghosts: a drawing, a storyboard
 * panel, the first frame of an earlier take. A film holds up to [SLOTS] of them as
 * layers, each with its own strength and its own shown or hidden.
 *
 * They belong to the film, not to the app: each is copied into the film's folder,
 * the first as `reference.jpg` (its strength, and `off` when hidden, beside it in
 * `reference.txt`), the others as `reference2.jpg` and `reference3.jpg` with their
 * own `.txt`. No name starts with `frame_`, which is the only thing frame listing,
 * renumbering, export and the hash harness look for, so none of them can mistake a
 * layer for a frame; and nothing in the capture path ever draws one into a saved
 * picture. Duplicating a film copies them along with the rest of the folder.
 */
object ReferenceStill {

    const val FILE = "reference.jpg"
    const val STRENGTH_FILE = "reference.txt"
    const val DEFAULT_STRENGTH = 40
    /** How many layers a film can hold. */
    const val SLOTS = 3
    /** The most pixels one layer is held at in memory (16 MB as ARGB). */
    const val MAX_PIXELS = 4_000_000L
    private const val OFF = "off"

    /** A layer's picture file: slot 0 keeps the name a single reference always had. */
    fun fileName(slot: Int): String = if (slot == 0) FILE else "reference${slot + 1}.jpg"

    /** The text file beside a layer's picture. */
    fun stateName(slot: Int): String = if (slot == 0) STRENGTH_FILE else "reference${slot + 1}.txt"

    /** How a layer is drawn: its strength in percent, and whether it is drawn at all. */
    data class Layer(val strength: Int = DEFAULT_STRENGTH, val shown: Boolean = true)

    /**
     * Stored text to a layer: the strength, then `off` if it is hidden. A file
     * written before layers could hide holds only the number, which reads as shown.
     */
    fun parseLayer(text: String?): Layer {
        val words = text?.trim()?.split(Regex("\\s+")).orEmpty()
        return Layer(parseStrength(words.firstOrNull()), words.none { it == OFF })
    }

    fun layerText(layer: Layer): String =
        "${clampStrength(layer.strength)}${if (layer.shown) "" else " $OFF"}\n"

    /** The first slot not in [taken], or null when all [SLOTS] are. */
    fun firstFree(taken: Collection<Int>): Int? = (0 until SLOTS).firstOrNull { it !in taken }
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
     * [sampleSize], then halved again for as long as the decoded picture would hold
     * more than [maxPixels]: three layers at a camera's full size do not fit in memory.
     */
    fun sampleWithin(srcW: Int, srcH: Int, targetW: Int, targetH: Int, maxPixels: Long = MAX_PIXELS): Int {
        var s = sampleSize(srcW, srcH, targetW, targetH)
        if (srcW <= 0 || srcH <= 0 || maxPixels <= 0) return s
        while ((srcW / s).toLong() * (srcH / s) > maxPixels) s *= 2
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

    fun file(dir: File, slot: Int = 0) = File(dir, fileName(slot))

    fun has(dir: File?, slot: Int): Boolean = dir != null && file(dir, slot).isFile

    /** The slots that hold a picture, lowest first: the order they are drawn in. */
    fun slots(dir: File?): List<Int> = (0 until SLOTS).filter { has(dir, it) }

    /** Whether the film has any layer at all. */
    fun has(dir: File?): Boolean = slots(dir).isNotEmpty()

    /** How many of the film's layers are shown. */
    fun shownCount(dir: File?): Int =
        if (dir == null) 0 else slots(dir).count { readLayer(dir, it).shown }

    fun readLayer(dir: File, slot: Int): Layer =
        parseLayer(runCatching { File(dir, stateName(slot)).readText() }.getOrNull())

    fun writeLayer(dir: File, slot: Int, layer: Layer) {
        runCatching { File(dir, stateName(slot)).writeText(layerText(layer)) }
    }

    /**
     * Copy a picked picture into the film as the layer in [slot], upright, downsampled
     * to about the view's size. Returns false if it could not be read or written; the
     * picture that slot already held is then left alone.
     */
    fun import(ctx: Context, uri: Uri, dir: File, slot: Int, targetW: Int, targetH: Int): Boolean {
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
        val tmp = File(dir, "${fileName(slot)}.tmp")
        val ok = runCatching {
            tmp.outputStream().use { upright.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        }.getOrDefault(false)
        upright.recycle()
        if (!ok || tmp.length() == 0L) { tmp.delete(); return false }
        val target = file(dir, slot)
        if (!tmp.renameTo(target)) { tmp.delete(); return false }
        return true
    }

    /** Take one layer out of the film. The others keep their slots, so their order. */
    fun remove(dir: File, slot: Int) {
        file(dir, slot).delete()
        File(dir, stateName(slot)).delete()
    }

    /** Decode one layer at about the view's size, or null if the slot is empty. */
    fun load(dir: File, slot: Int, targetW: Int, targetH: Int): Bitmap? {
        val f = file(dir, slot)
        if (!f.isFile) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, bounds)
        val big = maxOf(targetW, targetH).coerceAtLeast(1)
        val sample = sampleWithin(bounds.outWidth, bounds.outHeight, big, big)
        return BitmapFactory.decodeFile(f.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample })
    }
}

/**
 * Draws the film's reference layers, each stretched over the view's own bounds, the
 * lowest slot first. It is given the very same bounds as the onion skin (the frame's
 * rectangle inside the preview), so each layer lines up with the frame the way a
 * ghost does, and it lives in the zoom layer so it zooms with the picture.
 */
class ReferenceView(context: Context) : View(context) {
    private val bitmaps = arrayOfNulls<Bitmap>(ReferenceStill.SLOTS)
    private val layers = Array(ReferenceStill.SLOTS) { ReferenceStill.Layer() }
    private val paint = Paint().apply { isFilterBitmap = true }
    private val dst = Rect()

    fun layer(slot: Int): ReferenceStill.Layer = layers[slot]

    fun setLayer(slot: Int, layer: ReferenceStill.Layer) {
        layers[slot] = layer.copy(strength = ReferenceStill.clampStrength(layer.strength))
        invalidate()
    }

    fun setPicture(slot: Int, b: Bitmap?) {
        val old = bitmaps[slot]
        bitmaps[slot] = b
        visibility = if (bitmaps.any { it != null }) VISIBLE else GONE
        invalidate()
        if (old != null && old !== b && !old.isRecycled) old.recycle()
    }

    fun clear() { for (slot in bitmaps.indices) setPicture(slot, null) }

    val hasPicture: Boolean get() = bitmaps.any { it != null }

    fun hasPicture(slot: Int): Boolean = bitmaps[slot] != null

    /** How many layers have a picture in memory, shown or hidden. */
    val pictureCount: Int get() = bitmaps.count { it != null }

    override fun onDraw(canvas: Canvas) {
        dst.set(0, 0, width, height)
        for (slot in bitmaps.indices) {
            val b = bitmaps[slot] ?: continue
            if (b.isRecycled || !layers[slot].shown) continue
            paint.alpha = ReferenceStill.alphaFor(layers[slot].strength)
            canvas.drawBitmap(b, null, dst, paint)
        }
    }
}
