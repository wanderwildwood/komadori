package com.wanderwildwood.komadori

import java.io.ByteArrayOutputStream
import java.util.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A small GIF reader, only as much as this app's own writer produces. */
private class ParsedGif(bytes: ByteArray) {
    class Frame(val delay: Int, val left: Int, val top: Int, val w: Int, val h: Int,
                val palette: ByteArray, val indices: ByteArray)

    var width = 0
    var height = 0
    var loops = -1
    var hasGlobalTable = false
    val frames = mutableListOf<Frame>()
    var trailer = false
    var signature = ""

    init {
        var p = 0
        fun u8() = bytes[p++].toInt() and 0xFF
        fun u16() = u8() or (u8() shl 8)
        signature = String(bytes, 0, 6, Charsets.US_ASCII); p = 6
        width = u16(); height = u16()
        val packed = u8(); p += 2
        hasGlobalTable = packed and 0x80 != 0
        var delay = 0
        loop@ while (p < bytes.size) {
            when (val b = u8()) {
                0x21 -> {
                    val label = u8()
                    if (label == 0xF9) { p++; p++; delay = u16(); p += 2 }
                    else {
                        // An application extension: the loop count is in the sub-block after the name.
                        val n = u8()
                        val name = String(bytes, p, n, Charsets.US_ASCII); p += n
                        if (name == "NETSCAPE2.0") {
                            val len = u8(); check(len == 3); check(u8() == 1); loops = u16(); check(u8() == 0)
                        } else { while (true) { val l = u8(); if (l == 0) break; p += l } }
                    }
                }
                0x2C -> {
                    val l = u16(); val t = u16(); val w = u16(); val h = u16()
                    val flags = u8()
                    check(flags and 0x80 != 0) { "no local palette" }
                    val pal = bytes.copyOfRange(p, p + 768); p += 768
                    check(u8() == 8)
                    val data = ByteArrayOutputStream()
                    while (true) { val n = u8(); if (n == 0) break; data.write(bytes, p, n); p += n }
                    frames += Frame(delay, l, t, w, h, pal, unlzw(data.toByteArray(), w * h))
                }
                0x3B -> { trailer = true; break@loop }
                else -> error("unknown block $b at ${p - 1}")
            }
        }
    }
}

/** A plain GIF LZW decoder, written from the format and not from the encoder. */
private fun unlzw(data: ByteArray, count: Int): ByteArray {
    val out = ByteArray(count)
    var o = 0
    val clear = 256; val eoi = 257
    val prefix = IntArray(4096); val suffix = ByteArray(4096); val length = IntArray(4096)
    var size = 9; var next = 258; var prev = -1
    var acc = 0; var bits = 0; var p = 0
    fun emit(code: Int): Byte {
        val n = if (code < 256) 1 else length[code]
        var c = code
        for (i in n - 1 downTo 0) {
            val v = if (c < 256) c.toByte() else suffix[c]
            if (o + i < count) out[o + i] = v
            if (i == 0) { o += n; return v }
            c = prefix[c]
        }
        error("unreachable")
    }
    fun first(code: Int): Byte { var c = code; while (c >= 256) c = prefix[c]; return c.toByte() }
    while (true) {
        while (bits < size) { if (p >= data.size) return out; acc = acc or ((data[p++].toInt() and 0xFF) shl bits); bits += 8 }
        val code = acc and ((1 shl size) - 1); acc = acc ushr size; bits -= size
        if (code == clear) { size = 9; next = 258; prev = -1; continue }
        if (code == eoi) break
        if (prev == -1) { emit(code); prev = code; continue }
        if (code < next) {
            val f = first(code)
            emit(code)
            if (next < 4096) { prefix[next] = prev; suffix[next] = f; length[next] = (if (prev < 256) 1 else length[prev]) + 1; next++ }
        } else {
            check(code == next) { "bad code $code at $next" }
            val f = first(prev)
            if (next < 4096) { prefix[next] = prev; suffix[next] = f; length[next] = (if (prev < 256) 1 else length[prev]) + 1; next++ }
            emit(code)
        }
        prev = code
        if (next == (1 shl size) && size < 12) size++
    }
    check(o == count) { "decoded $o of $count" }
    return out
}

class GifTest {

    private fun d(w: Int, h: Int) = Mp4Plan.Dims(w, h)

    @Test
    fun `a GIF is 480 wide at the film's shape and never larger than the film`() {
        assertEquals(d(480, 270), Gif.size(d(4096, 2304)))
        assertEquals(d(480, 360), Gif.size(d(4096, 3072)))
        assertEquals(d(480, 480), Gif.size(d(3072, 3072)))
        assertEquals(d(360, 640), Gif.size(d(360, 640)))
        assertEquals(d(300, 200), Gif.size(d(300, 200)))
        // A tall film is 480 wide and tall.
        assertEquals(d(480, 853), Gif.size(d(1080, 1920)))
    }

    @Test
    fun `delays add up to the film's length`() {
        // 24 pictures of one beat at 12 fps is two seconds: 200 hundredths.
        val one = Gif.delays(List(24) { 1 }, 12)
        assertEquals(200, one.sum())
        // 24 fps is 4.1666 hundredths a beat; the running total keeps the length right.
        val fast = Gif.delays(List(24) { 1 }, 24)
        assertEquals(100, fast.sum())
        assertTrue(fast.all { it == 4 || it == 5 })
        assertTrue(fast.count { it == 5 } in 3..5)
        // Holds lengthen a picture, and the sum is still exact.
        val held = Gif.delays(listOf(3, 1, 7, 2), 10)
        assertEquals(130, held.sum())
        assertEquals(30, held[0])
        // 7 fps never drifts: 70 beats is 10 s.
        assertEquals(1000, Gif.delays(List(70) { 1 }, 7).sum())
    }

    @Test
    fun `no delay is shorter than viewers will honor and none is too long`() {
        // 100 fps would be one hundredth a beat, which viewers make ten.
        val quick = Gif.delays(List(10) { 1 }, 100)
        assertTrue(quick.all { it >= Gif.MIN_DELAY })
        // The extra is not lost: a hold's long delay is trimmed by what was borrowed.
        val c = Gif.DelayClock(100)
        assertEquals(2, c.next(1))
        assertEquals(2, c.next(1))
        assertEquals(Gif.MAX_DELAY, Gif.DelayClock(1).next(100_000))
    }

    @Test
    fun `the size estimate grows with the pictures and is in the right place for a photograph`() {
        val s = d(480, 360)
        val one = Gif.estimateBytes(s, 1)
        assertTrue(one in 40_000L..90_000L)
        assertEquals(24 * (one - 100) + 100, Gif.estimateBytes(s, 24))
        // The Pixel's real photographs, 2026-12-13: 27 pictures at 320x240 came to 923,420
        // bytes. The estimate is an upper one, so it must not fall below that.
        assertEquals(0.45, Gif.BYTES_PER_PIXEL, 0.0)
        assertTrue(Gif.estimateBytes(d(320, 240), 27) >= 923_420L)
        assertEquals(24 + 12, Gif.pictures(24, ExportOptions(fadeIn = FadeTo.BLACK), 12))
        assertEquals(24 + 24, Gif.pictures(24, ExportOptions(fadeIn = FadeTo.BLACK, fadeOut = FadeTo.WHITE), 12))
    }

    // ---------------------------------------------------------------- LZW

    private fun roundTrip(data: ByteArray) {
        val packed = Lzw.encode(data)
        assertArrayEquals(data, unlzw(packed, data.size))
    }

    @Test
    fun `lzw round trips flat, repetitive and noisy data`() {
        roundTrip(ByteArray(1) { 7 })
        roundTrip(ByteArray(10_000))
        roundTrip(ByteArray(5000) { (it % 7).toByte() })
        val noise = ByteArray(60_000); Random(1).nextBytes(noise)
        roundTrip(noise)
        // Enough distinct runs to fill the table many times over and force clears.
        roundTrip(ByteArray(300_000) { ((it * 31 + it / 97 * 17) ushr 2).toByte() })
        val every = ByteArray(256 * 4) { (it % 256).toByte() }
        roundTrip(every)
    }

    @Test
    fun `flat data packs small`() {
        assertTrue(Lzw.encode(ByteArray(100_000)).size < 1500)
    }

    // ---------------------------------------------------------------- quantizer

    private fun px(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    private fun pal(p: ByteArray, i: Int) = Triple(p[i * 3].toInt() and 0xFF, p[i * 3 + 1].toInt() and 0xFF, p[i * 3 + 2].toInt() and 0xFF)

    @Test
    fun `a two colour picture keeps its two colours exactly`() {
        val pixels = IntArray(400) { if (it % 2 == 0) px(200, 30, 30) else px(20, 20, 220) }
        val f = Quantizer.frame(pixels, 20)
        val used = f.indices.map { it.toInt() and 0xFF }.toSet()
        assertEquals(2, used.size)
        val got = used.map { pal(f.palette, it) }.toSet()
        assertEquals(setOf(Triple(200, 30, 30), Triple(20, 20, 220)), got)
    }

    @Test
    fun `the palette never has more than the colours asked for`() {
        val rnd = Random(5)
        val pixels = IntArray(20_000) { px(rnd.nextInt(256), rnd.nextInt(256), rnd.nextInt(256)) }
        val p = Quantizer.palette(pixels, 16)
        val distinct = (0 until 256).map { pal(p, it) }.toSet()
        assertTrue(distinct.size <= 17)   // sixteen, and the black of the unused entries
        assertEquals(768, Quantizer.palette(pixels).size)
    }

    @Test
    fun `a smooth gradient maps close to itself with 256 colours`() {
        val w = 256; val h = 64
        val pixels = IntArray(w * h) { px(it % w, (it % w) / 2 + 20, 255 - it % w) }
        val f = Quantizer.frame(pixels, w)
        var worst = 0
        var sum = 0L
        for (i in pixels.indices) {
            val (r, g, b) = pal(f.palette, f.indices[i].toInt() and 0xFF)
            val e = maxOf(Math.abs(r - (pixels[i] shr 16 and 0xFF)), Math.abs(g - (pixels[i] shr 8 and 0xFF)),
                Math.abs(b - (pixels[i] and 0xFF)))
            worst = maxOf(worst, e); sum += e
        }
        assertTrue("worst $worst", worst <= 24)
        assertTrue("mean ${sum.toDouble() / pixels.size}", sum.toDouble() / pixels.size < 6.0)
    }

    @Test
    fun `the same pixels always give the same picture`() {
        val rnd = Random(9)
        val pixels = IntArray(80 * 60) { px(rnd.nextInt(256), rnd.nextInt(256), rnd.nextInt(256)) }
        val a = Quantizer.frame(pixels, 80); val b = Quantizer.frame(pixels.clone(), 80)
        assertArrayEquals(a.indices, b.indices)
        assertArrayEquals(a.palette, b.palette)
    }

    @Test
    fun `the dither breaks up a flat in between tone and no dither does not`() {
        // Two colours only in the palette: black and white; a mid grey must come out as a mix.
        val pixels = IntArray(64 * 64) { if (it < 64 * 16) px(0, 0, 0) else if (it < 64 * 32) px(255, 255, 255) else px(128, 128, 128) }
        val pal = ByteArray(768); for (i in 0 until 3) pal[3 * 1 + i] = 0xFF.toByte()
        val dithered = Quantizer.map(pixels, 64, pal, 1f).drop(64 * 32).map { it.toInt() and 0xFF }
        assertTrue(dithered.toSet().size == 2)
        val plain = Quantizer.map(pixels, 64, pal, 0f).drop(64 * 32).map { it.toInt() and 0xFF }
        assertEquals(1, plain.toSet().size)
    }

    // ---------------------------------------------------------------- the file

    @Test
    fun `a written GIF reads back with its size, frames, delays and loop`() {
        val w = 37; val h = 23
        val rnd = Random(3)
        val frames = (0 until 4).map { k ->
            val pixels = IntArray(w * h) { px((it * (k + 1)) % 256, rnd.nextInt(256), (it / w) * 10 % 256) }
            Quantizer.frame(pixels, w)
        }
        val delays = listOf(4, 5, 100, 2)
        val out = ByteArrayOutputStream()
        val gw = GifWriter(out, w, h)
        for ((i, f) in frames.withIndex()) gw.add(f, delays[i])
        gw.finish()
        assertEquals(4, gw.frames)
        val g = ParsedGif(out.toByteArray())
        assertEquals("GIF89a", g.signature)
        assertEquals(w, g.width); assertEquals(h, g.height)
        assertEquals("loops forever", 0, g.loops)
        assertTrue(g.trailer)
        assertEquals(4, g.frames.size)
        assertEquals(delays, g.frames.map { it.delay })
        for ((i, f) in g.frames.withIndex()) {
            assertEquals(w, f.w); assertEquals(h, f.h); assertEquals(0, f.left); assertEquals(0, f.top)
            assertArrayEquals("palette $i", frames[i].palette, f.palette)
            assertArrayEquals("pixels $i", frames[i].indices, f.indices)
        }
    }

    @Test
    fun `a film with a held picture writes it once with the longer delay`() {
        // What the encoder does for holds: one frame, the sum of the beats.
        val w = 8; val h = 8
        val flat = Quantizer.frame(IntArray(w * h) { px(10, 200, 90) }, w)
        val clock = Gif.DelayClock(12)
        val out = ByteArrayOutputStream()
        val gw = GifWriter(out, w, h)
        gw.add(flat, clock.next(6))
        gw.finish()
        val g = ParsedGif(out.toByteArray())
        assertEquals(1, g.frames.size)
        assertEquals(50, g.frames[0].delay)
    }

    @Test
    fun `a film's timing in a GIF matches the movie's`() {
        // 24 frames at 12 fps with a one second fade in and out: 48 pictures, 400 hundredths.
        val o = ExportOptions(Make.GIF, FadeTo.BLACK, FadeTo.BLACK, FadeLength.ONE)
        val beats = List(Fades.framesIn(o, 12)) { 1 } + List(24) { 1 } + List(Fades.framesOut(o, 12)) { 1 }
        assertEquals(48, beats.size)
        assertEquals(400, Gif.delays(beats, 12).sum())
        assertEquals(Fades.durationUs(List(24) { 1 }, o, 12) / 10_000, Gif.delays(beats, 12).sum().toLong())
    }
}
