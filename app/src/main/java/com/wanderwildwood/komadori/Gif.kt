package com.wanderwildwood.komadori

import java.io.ByteArrayOutputStream
import java.io.OutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Everything about a GIF that is not drawing, in plain Kotlin with no library and no
 * Android class, so all of it is tested off the phone: the size, the frame delays,
 * the palette, the dithering, the LZW packing and the file's layout.
 */
object Gif {

    /** The width a GIF is made at: wide enough to see, small enough to send. */
    const val WIDTH = 480

    /** Bytes per pixel for one dithered, 256-colour photograph: measured on real photos 2026-12-13 (0.445); plain scenes come out far smaller, so this is an upper estimate. */
    const val BYTES_PER_PIXEL = 0.45

    /** Bytes in a frame beyond its pixels: the local palette and the headers around it. */
    const val FRAME_OVERHEAD = 800

    /** 480 wide at the film's shape, or the film's own width when that is smaller: never upscaled. */
    fun size(delivery: Mp4Plan.Dims): Mp4Plan.Dims {
        val w = min(WIDTH, delivery.w).coerceAtLeast(1)
        val h = (delivery.h.toDouble() * w / delivery.w.coerceAtLeast(1)).roundToInt().coerceAtLeast(1)
        return Mp4Plan.Dims(w, h)
    }

    /** About how many bytes a GIF of [pictures] different pictures at [size] comes to. */
    fun estimateBytes(size: Mp4Plan.Dims, pictures: Int): Long =
        pictures.toLong() * ((size.w.toLong() * size.h * BYTES_PER_PIXEL).roundToLong() + FRAME_OVERHEAD) + 100

    /** How many different pictures a film is made of: its frames and its fades. */
    fun pictures(frames: Int, o: ExportOptions, fps: Int): Int =
        frames + Fades.framesIn(o, fps) + Fades.framesOut(o, fps)

    /**
     * GIF delays are whole hundredths of a second. A beat is rarely a whole number of
     * them (at 24 fps it is 4.17), so each picture's delay is cut from the running
     * total rather than rounded alone: the file runs for the film's length to within
     * one hundredth, however many pictures there are.
     *
     * Viewers treat a delay under 2 as 10, which would slow a fast film to a crawl, so
     * none is made shorter than 2; the rounding the longer ones then owe is taken
     * out of what follows.
     */
    class DelayClock(private val fps: Int) {
        private var beats = 0L
        private var given = 0L

        /** The delay for a picture shown for [n] more beats. */
        fun next(n: Int): Int {
            beats += n.coerceAtLeast(1)
            val want = (beats * 100.0 / fps.coerceAtLeast(1)).roundToInt()
            val d = (want - given).coerceIn(MIN_DELAY.toLong(), MAX_DELAY.toLong()).toInt()
            given += d
            return d
        }
    }

    const val MIN_DELAY = 2
    const val MAX_DELAY = 65535

    /** The delay of each of [beats] pictures, in order. */
    fun delays(beats: List<Int>, fps: Int): List<Int> = DelayClock(fps).let { c -> beats.map { c.next(it) } }
}

/** A frame ready to be written: palette indices and the 256 colours they point into. */
class IndexedFrame(val indices: ByteArray, val palette: ByteArray)

/**
 * 256-colour palette by median cut over a 5-bit-per-channel histogram, and the
 * mapping of a picture onto it with a light ordered dither.
 *
 * Median cut keeps the colours the picture has most of, where a fixed palette would
 * spend a third of its entries on colours a photograph of a clay puppet never uses.
 * The colours in the palette are the true averages of the pixels in each box, not the
 * centres of the 5-bit bins, so the quantising loses nothing there. The dither is a
 * 4x4 Bayer pattern at a low strength: unlike error diffusion it gives the same
 * answer for the same pixels, so a still part of the picture does not shimmer from
 * frame to frame, and it packs far better with LZW.
 */
object Quantizer {

    private const val BINS = 32768

    private fun bin(r: Int, g: Int, b: Int) = ((r shr 3) shl 10) or ((g shr 3) shl 5) or (b shr 3)

    /** A 4x4 Bayer matrix, 0..15. */
    private val BAYER = intArrayOf(
        0, 8, 2, 10,
        12, 4, 14, 6,
        3, 11, 1, 9,
        15, 7, 13, 5)

    /** The dither's whole swing in 0..255 levels, centred on zero: plus and minus half of it. */
    const val DITHER = 12

    private class Box(val bins: IntArray, var from: Int, var to: Int) {
        var pop = 0L
        var rMin = 255; var rMax = 0; var gMin = 255; var gMax = 0; var bMin = 255; var bMax = 0
    }

    /**
     * At most [maxColors] colours (up to 256) for [pixels], ARGB, as r, g, b triples.
     * Always returns 256 entries; the unused ones are black.
     */
    fun palette(pixels: IntArray, maxColors: Int = 256): ByteArray {
        val n = BINS
        val count = IntArray(n)
        val sr = IntArray(n); val sg = IntArray(n); val sb = IntArray(n)
        for (p in pixels) {
            val r = p shr 16 and 0xFF; val g = p shr 8 and 0xFF; val b = p and 0xFF
            val k = bin(r, g, b)
            count[k]++; sr[k] += r; sg[k] += g; sb[k] += b
        }
        var used = 0
        for (k in 0 until n) if (count[k] > 0) used++
        val bins = IntArray(used)
        var u = 0
        for (k in 0 until n) if (count[k] > 0) bins[u++] = k

        fun measure(b: Box) {
            b.pop = 0
            b.rMin = 255; b.rMax = 0; b.gMin = 255; b.gMax = 0; b.bMin = 255; b.bMax = 0
            for (i in b.from until b.to) {
                val k = b.bins[i]
                b.pop += count[k]
                val r = sr[k] / count[k]; val g = sg[k] / count[k]; val bl = sb[k] / count[k]
                b.rMin = min(b.rMin, r); b.rMax = max(b.rMax, r)
                b.gMin = min(b.gMin, g); b.gMax = max(b.gMax, g)
                b.bMin = min(b.bMin, bl); b.bMax = max(b.bMax, bl)
            }
        }
        // How far a box reaches, with green counted most and blue least, as the eye does.
        fun reach(b: Box) = max(max((b.rMax - b.rMin) * 3, (b.gMax - b.gMin) * 4), (b.bMax - b.bMin) * 2)

        val boxes = ArrayList<Box>()
        if (used > 0) boxes.add(Box(bins, 0, used).also(::measure))
        val limit = maxColors.coerceIn(1, 256)
        while (boxes.size < limit) {
            // The box with most to gain from a cut: wide, and holding many pixels.
            var best: Box? = null
            var bestScore = 0.0
            for (b in boxes) {
                if (b.to - b.from < 2) continue
                val score = reach(b).toDouble() * Math.sqrt(b.pop.toDouble())
                if (score > bestScore) { bestScore = score; best = b }
            }
            val box = best ?: break
            // Cut along the widest channel, at the pixel-count median.
            val rr = (box.rMax - box.rMin) * 3; val gg = (box.gMax - box.gMin) * 4; val bb = (box.bMax - box.bMin) * 2
            val axis = if (gg >= rr && gg >= bb) 1 else if (rr >= bb) 0 else 2
            val part = (box.from until box.to).map { box.bins[it] }.sortedBy { k ->
                when (axis) { 0 -> sr[k] / count[k]; 1 -> sg[k] / count[k]; else -> sb[k] / count[k] }
            }
            for ((i, k) in part.withIndex()) box.bins[box.from + i] = k
            var acc = 0L
            var cut = box.from + 1
            for (i in box.from until box.to - 1) {
                acc += count[box.bins[i]]
                cut = i + 1
                if (acc * 2 >= box.pop) break
            }
            val right = Box(box.bins, cut, box.to)
            box.to = cut
            measure(box); measure(right)
            boxes.add(right)
        }
        val out = ByteArray(768)
        for ((i, b) in boxes.withIndex()) {
            var r = 0L; var g = 0L; var bl = 0L; var c = 0L
            for (j in b.from until b.to) {
                val k = b.bins[j]
                r += sr[k]; g += sg[k]; bl += sb[k]; c += count[k]
            }
            if (c == 0L) continue
            out[i * 3] = (r / c).toInt().toByte()
            out[i * 3 + 1] = (g / c).toInt().toByte()
            out[i * 3 + 2] = (bl / c).toInt().toByte()
        }
        return out
    }

    /**
     * [pixels] (ARGB, [width] across) as indices into [palette], with the ordered dither
     * at [strength] (0 = none, 1 = the full [DITHER] swing).
     */
    fun map(pixels: IntArray, width: Int, palette: ByteArray, strength: Float = 0.75f): ByteArray {
        val out = ByteArray(pixels.size)
        val cache = ShortArray(BINS) { -1 }
        val pr = IntArray(256) { palette[it * 3].toInt() and 0xFF }
        val pg = IntArray(256) { palette[it * 3 + 1].toInt() and 0xFF }
        val pb = IntArray(256) { palette[it * 3 + 2].toInt() and 0xFF }
        val swing = DITHER * strength
        for (i in pixels.indices) {
            val p = pixels[i]
            val x = i % width; val y = i / width
            val t = ((BAYER[(y and 3) * 4 + (x and 3)] - 7.5f) / 15f * swing).roundToInt()
            val r = ((p shr 16 and 0xFF) + t).coerceIn(0, 255)
            val g = ((p shr 8 and 0xFF) + t).coerceIn(0, 255)
            val b = ((p and 0xFF) + t).coerceIn(0, 255)
            val k = bin(r, g, b)
            var v = cache[k].toInt()
            if (v < 0) {
                // Searched from the bin's own middle, so every pixel in it gets the same answer.
                val cr = (r and 0xF8) or 4; val cg = (g and 0xF8) or 4; val cb = (b and 0xF8) or 4
                var bestD = Int.MAX_VALUE
                for (j in 0 until 256) {
                    val dr = pr[j] - cr; val dg = pg[j] - cg; val db = pb[j] - cb
                    val d = dr * dr * 3 + dg * dg * 4 + db * db * 2
                    if (d < bestD) { bestD = d; v = j }
                }
                cache[k] = v.toShort()
            }
            out[i] = v.toByte()
        }
        return out
    }

    fun frame(pixels: IntArray, width: Int): IndexedFrame {
        val pal = palette(pixels)
        return IndexedFrame(map(pixels, width, pal), pal)
    }
}

/** GIF's variable-width LZW, with 8-bit indices. */
object Lzw {

    private const val MAX_BITS = 12
    private const val TABLE = 5003

    /** [data] packed as GIF image data at a minimum code size of 8, without the sub-block framing. */
    fun encode(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(data.size / 3 + 64)
        val clear = 256
        val eoi = 257
        val keys = IntArray(TABLE)
        val codes = IntArray(TABLE)
        java.util.Arrays.fill(keys, -1)
        var nBits = 9
        var maxCode = (1 shl nBits) - 1
        var free = clear + 2
        var acc = 0
        var accBits = 0
        var clearFlag = false

        fun output(code: Int) {
            acc = acc or (code shl accBits)
            accBits += nBits
            while (accBits >= 8) { out.write(acc and 0xFF); acc = acc ushr 8; accBits -= 8 }
            if (free > maxCode || clearFlag) {
                if (clearFlag) { nBits = 9; maxCode = (1 shl nBits) - 1; clearFlag = false }
                else { nBits++; maxCode = if (nBits == MAX_BITS) 1 shl MAX_BITS else (1 shl nBits) - 1 }
            }
        }

        output(clear)
        if (data.isEmpty()) { output(eoi); if (accBits > 0) out.write(acc and 0xFF); return out.toByteArray() }
        var ent = data[0].toInt() and 0xFF
        for (i in 1 until data.size) {
            val c = data[i].toInt() and 0xFF
            val key = (c shl MAX_BITS) + ent
            var h = (c shl 4) xor ent
            if (h >= TABLE) h %= TABLE
            var found = -1
            val disp = if (h == 0) 1 else TABLE - h
            while (keys[h] != -1) {
                if (keys[h] == key) { found = codes[h]; break }
                h -= disp
                if (h < 0) h += TABLE
            }
            if (found >= 0) { ent = found; continue }
            output(ent)
            ent = c
            if (free < (1 shl MAX_BITS)) {
                keys[h] = key; codes[h] = free++
            } else {
                java.util.Arrays.fill(keys, -1)
                free = clear + 2
                clearFlag = true
                output(clear)
            }
        }
        output(ent)
        output(eoi)
        if (accBits > 0) out.write(acc and 0xFF)
        return out.toByteArray()
    }
}

/**
 * Writes a GIF89a one frame at a time to [out], so a film never has to be in memory
 * at once. Each frame is full-size with its own 256-colour palette, drawn over the
 * last, and the file loops forever.
 */
class GifWriter(private val out: OutputStream, private val width: Int, private val height: Int) {

    private var started = false
    var frames = 0
        private set

    private fun le(v: Int) { out.write(v and 0xFF); out.write(v shr 8 and 0xFF) }

    private fun header() {
        if (started) return
        started = true
        out.write("GIF89a".toByteArray(Charsets.US_ASCII))
        le(width); le(height)
        out.write(0x70)   // no global palette; 8 bits of colour resolution
        out.write(0); out.write(0)
        // The loop extension: forever.
        out.write(0x21); out.write(0xFF); out.write(11)
        out.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
        out.write(3); out.write(1); le(0); out.write(0)
    }

    /** Adds [frame], shown for [delay] hundredths of a second. */
    fun add(frame: IndexedFrame, delay: Int) {
        require(frame.indices.size == width * height) { "frame is not ${width}x$height" }
        require(frame.palette.size == 768) { "palette must have 256 colours" }
        header()
        // Graphic control: leave the frame in place, no transparency.
        out.write(0x21); out.write(0xF9); out.write(4)
        out.write(0x04)
        le(delay.coerceIn(0, 65535))
        out.write(0); out.write(0)
        // Image descriptor, with a local palette of 256.
        out.write(0x2C)
        le(0); le(0); le(width); le(height)
        out.write(0x80 or 0x07)
        out.write(frame.palette)
        out.write(8)
        val data = Lzw.encode(frame.indices)
        var at = 0
        while (at < data.size) {
            val n = min(255, data.size - at)
            out.write(n)
            out.write(data, at, n)
            at += n
        }
        out.write(0)
        frames++
    }

    /** Writes the trailer. The stream is left open for the caller to close. */
    fun finish() {
        header()
        out.write(0x3B)
        out.flush()
    }
}
