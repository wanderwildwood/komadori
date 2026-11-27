package com.wanderwildwood.komadori

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import java.io.ByteArrayOutputStream

/**
 * Frames stored the way up they are meant to be seen.
 *
 * Camera2 lets the camera answer JPEG_ORIENTATION in either of two ways: turn the
 * pixels, or leave them in the sensor's own orientation and write an EXIF tag saying
 * which way up they are. This phone's camera, and the emulator's, take the second
 * way. Everything in this app decodes with BitmapFactory, which ignores the tag, and
 * the export runs ffmpeg with -noautorotate, which ignores it on purpose -- so a frame
 * shot with the phone upright was shown, ghosted and exported lying on its side.
 *
 * Reading the tag everywhere a frame is decoded would not do. Frames shot before the
 * orientation was measured carry a tag that is WRONG for their pixels, and honouring
 * it would turn those films over instead. So the frame is put right once, as it
 * arrives: the pixels are turned and the tag says Normal, which is what every frame
 * on disk has meant until now. A frame that already arrives upright is handed back
 * untouched, with no re-encode.
 *
 * The byte handling here is plain Kotlin so it can be checked off the phone.
 */
object Upright {

    const val NORMAL = 1
    private const val TAG_ORIENTATION = 0x0112

    /** How to put a tagged picture upright: quarter turns clockwise, then a mirror. */
    data class Turn(val degrees: Int, val mirror: Boolean)

    /** The turn an EXIF orientation value asks for; null when there is nothing to do. */
    fun turnFor(orientation: Int): Turn? = when (orientation) {
        2 -> Turn(0, true)
        3 -> Turn(180, false)
        4 -> Turn(180, true)
        5 -> Turn(90, true)
        6 -> Turn(90, false)
        7 -> Turn(270, true)
        8 -> Turn(270, false)
        else -> null
    }

    /** The size a stored w x h picture has once it is upright. */
    fun uprightSize(w: Int, h: Int, orientation: Int): Pair<Int, Int> {
        val t = turnFor(orientation) ?: return w to h
        return if (t.degrees == 90 || t.degrees == 270) h to w else w to h
    }

    // ------------------------------------------------------------- the bytes

    /** Where a JPEG's EXIF segment sits, marker to end, or null if it has none. */
    fun exifSegment(jpeg: ByteArray): IntRange? {
        if (jpeg.size < 4 || u8(jpeg, 0) != 0xFF || u8(jpeg, 1) != 0xD8) return null
        var p = 2
        while (p + 4 <= jpeg.size) {
            if (u8(jpeg, p) != 0xFF) return null
            val marker = u8(jpeg, p + 1)
            // Start of scan: the picture itself follows, and no header comes after it.
            if (marker == 0xDA || marker == 0xD9) return null
            val len = (u8(jpeg, p + 2) shl 8) or u8(jpeg, p + 3)
            if (len < 2 || p + 2 + len > jpeg.size) return null
            if (marker == 0xE1 && len >= 8 &&
                String(jpeg, p + 4, 6, Charsets.ISO_8859_1) == "Exif\u0000\u0000"
            ) return p until p + 2 + len
            p += 2 + len
        }
        return null
    }

    /** The orientation a JPEG says it has; Normal when it says nothing readable. */
    fun orientationOf(jpeg: ByteArray): Int {
        val seg = exifSegment(jpeg) ?: return NORMAL
        return findOrientation(jpeg, seg.first + 10, seg.last + 1)?.let { (at, le) ->
            u16(jpeg, at + 8, le)
        } ?: NORMAL
    }

    /**
     * A copy of an EXIF segment that says Normal and has no thumbnail.
     *
     * The thumbnail is dropped, not turned: it is the sensor's way up like the old
     * pixels were, and a viewer showing a sideways thumbnail of an upright frame is
     * the same bug again in a smaller picture. Unlinking IFD1 is enough; the bytes it
     * pointed at stay as unreferenced padding.
     */
    fun normalisedExif(jpeg: ByteArray, seg: IntRange): ByteArray {
        val out = jpeg.copyOfRange(seg.first, seg.last + 1)
        val tiff = 10
        val found = findOrientation(out, tiff, out.size) ?: return out
        val (at, le) = found
        put16(out, at + 8, NORMAL, le)
        // IFD0's link to IFD1 follows its last entry.
        val ifd0 = tiff + u32(out, tiff + 4, le)
        val count = u16(out, ifd0, le)
        val next = ifd0 + 2 + count * 12
        if (next + 4 <= out.size) for (i in 0 until 4) out[next + i] = 0
        return out
    }

    /**
     * A freshly encoded JPEG carrying the original's EXIF.
     *
     * Exposure, ISO, lens and the time are what the review and the sequence check
     * read back off a frame, so a re-encode that dropped them would quietly lose the
     * record of how it was shot. The new file's own header segments are replaced.
     */
    fun withExif(encoded: ByteArray, exif: ByteArray): ByteArray {
        var p = 2
        // Skip the encoder's own APP0/APP1 so the EXIF block is the first thing after
        // the start marker, where readers look for it.
        while (p + 4 <= encoded.size && u8(encoded, p) == 0xFF &&
            (u8(encoded, p + 1) == 0xE0 || u8(encoded, p + 1) == 0xE1)
        ) {
            p += 2 + ((u8(encoded, p + 2) shl 8) or u8(encoded, p + 3))
        }
        val out = ByteArrayOutputStream(encoded.size + exif.size)
        out.write(encoded, 0, 2)
        out.write(exif)
        out.write(encoded, p, encoded.size - p)
        return out.toByteArray()
    }

    /** Offset of the orientation entry in IFD0 and the byte order, or null. */
    private fun findOrientation(b: ByteArray, tiff: Int, end: Int): Pair<Int, Boolean>? {
        if (tiff + 8 > end) return null
        val le = when (String(b, tiff, 2, Charsets.ISO_8859_1)) {
            "II" -> true
            "MM" -> false
            else -> return null
        }
        if (u16(b, tiff + 2, le) != 42) return null
        val ifd0 = tiff + u32(b, tiff + 4, le)
        if (ifd0 < tiff || ifd0 + 2 > end) return null
        val count = u16(b, ifd0, le)
        for (i in 0 until count) {
            val e = ifd0 + 2 + i * 12
            if (e + 12 > end) return null
            if (u16(b, e, le) == TAG_ORIENTATION) return e to le
        }
        return null
    }

    private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
    private fun u16(b: ByteArray, i: Int, le: Boolean) =
        if (le) u8(b, i) or (u8(b, i + 1) shl 8) else (u8(b, i) shl 8) or u8(b, i + 1)
    private fun u32(b: ByteArray, i: Int, le: Boolean) =
        if (le) u16(b, i, true) or (u16(b, i + 2, true) shl 16)
        else (u16(b, i, false) shl 16) or u16(b, i + 2, false)
    private fun put16(b: ByteArray, i: Int, v: Int, le: Boolean) {
        val hi = ((v shr 8) and 0xFF).toByte()
        val lo = (v and 0xFF).toByte()
        if (le) { b[i] = lo; b[i + 1] = hi } else { b[i] = hi; b[i + 1] = lo }
    }

    // ------------------------------------------------------------- the pixels

    /** The matrix that puts a picture with this EXIF orientation upright. */
    fun matrixFor(orientation: Int): Matrix = Matrix().apply {
        val t = turnFor(orientation) ?: return@apply
        setRotate(t.degrees.toFloat())
        // A mirror after the turn: Transpose is a quarter turn and a flip, Flip
        // vertical is a half turn and a flip.
        if (t.mirror) postScale(-1f, 1f)
    }

    /**
     * The frame with its pixels the right way up and its tag saying so.
     *
     * Returns the same array when the camera already turned it. Re-encoded at the
     * quality the camera was asked for, so a turned frame is as close to the one the
     * camera made as a second encode allows.
     */
    fun jpeg(bytes: ByteArray, quality: Int = 98): ByteArray {
        val o = orientationOf(bytes)
        if (turnFor(o) == null) return bytes
        val src = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return bytes
        val turned = Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrixFor(o), true)
        if (turned !== src) src.recycle()
        val buf = ByteArrayOutputStream(bytes.size)
        turned.compress(Bitmap.CompressFormat.JPEG, quality, buf)
        turned.recycle()
        val seg = exifSegment(bytes) ?: return buf.toByteArray()
        return withExif(buf.toByteArray(), normalisedExif(bytes, seg))
    }
}
