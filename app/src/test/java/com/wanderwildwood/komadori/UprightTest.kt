package com.wanderwildwood.komadori

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * Reading and rewriting the orientation tag a camera puts on a frame.
 *
 * The JPEGs here are built by hand, segment by segment, so each test says exactly
 * which bytes it is about: a camera that stores the sensor's way up and tags it 6 is
 * the case that put every portrait frame on its side.
 */
class UprightTest {

    /** A JPEG with an EXIF block: IFD0 holds a make and an orientation, then IFD1. */
    private fun jpeg(orientation: Int, littleEndian: Boolean = true, app0: Boolean = false): ByteArray {
        val tiff = ByteArrayOutputStream()
        fun w16(v: Int) = if (littleEndian) { tiff.write(v and 0xFF); tiff.write(v shr 8 and 0xFF) }
            else { tiff.write(v shr 8 and 0xFF); tiff.write(v and 0xFF) }
        fun w32(v: Int) = if (littleEndian) { w16(v and 0xFFFF); w16(v ushr 16) }
            else { w16(v ushr 16); w16(v and 0xFFFF) }
        tiff.write((if (littleEndian) "II" else "MM").toByteArray())
        w16(42); w32(8)
        // IFD0: two entries, then the link to IFD1.
        w16(2)
        w16(0x010F); w16(2); w32(4); tiff.write("Kom\u0000".toByteArray())
        w16(0x0112); w16(3); w32(1); w16(orientation); w16(0)
        w32(38)
        // IFD1 at 38: no entries.
        w16(0); w32(0)
        val body = "Exif\u0000\u0000".toByteArray() + tiff.toByteArray()

        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        if (app0) segment(out, 0xE0, "JFIF\u0000xx".toByteArray())
        segment(out, 0xE1, body)
        segment(out, 0xDB, ByteArray(5) { 7 })
        segment(out, 0xDA, ByteArray(3))
        out.write(byteArrayOf(1, 2, 3, 0xFF.toByte(), 0xD9.toByte()))
        return out.toByteArray()
    }

    private fun segment(out: ByteArrayOutputStream, marker: Int, data: ByteArray) {
        out.write(0xFF); out.write(marker)
        val len = data.size + 2
        out.write(len shr 8); out.write(len and 0xFF)
        out.write(data)
    }

    @Test
    fun `the tag is read in both byte orders`() {
        assertEquals(6, Upright.orientationOf(jpeg(6)))
        assertEquals(8, Upright.orientationOf(jpeg(8, littleEndian = false)))
        assertEquals(3, Upright.orientationOf(jpeg(3, app0 = true)))
    }

    @Test
    fun `no EXIF reads as Normal`() {
        val bare = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xDA.toByte(), 0, 2)
        assertNull(Upright.exifSegment(bare))
        assertEquals(Upright.NORMAL, Upright.orientationOf(bare))
        assertEquals(Upright.NORMAL, Upright.orientationOf(ByteArray(0)))
        assertEquals(Upright.NORMAL, Upright.orientationOf("not a jpeg".toByteArray()))
    }

    @Test
    fun `a truncated header is not read past its end`() {
        val j = jpeg(6)
        // Cut inside the EXIF block: the segment length now points past the file.
        assertEquals(Upright.NORMAL, Upright.orientationOf(j.copyOf(30)))
    }

    @Test
    fun `normalising says Normal, drops the thumbnail link and keeps the rest`() {
        for (le in listOf(true, false)) {
            val j = jpeg(6, littleEndian = le)
            val seg = assertNotNullRange(Upright.exifSegment(j))
            val fixed = Upright.normalisedExif(j, seg)
            assertEquals(seg.last - seg.first + 1, fixed.size)
            // Put back into a file of its own, it reads as Normal.
            val again = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + fixed +
                byteArrayOf(0xFF.toByte(), 0xD9.toByte())
            assertEquals(Upright.NORMAL, Upright.orientationOf(again))
            // The make is untouched.
            assertEquals("Kom", String(fixed, 4 + 6 + 8 + 2 + 8, 3))
            // IFD0's next-IFD link (after 2 entries) is zero.
            val link = 4 + 6 + 8 + 2 + 2 * 12
            assertArrayEquals(ByteArray(4), fixed.copyOfRange(link, link + 4))
            // The original is not modified in place.
            assertEquals(6, Upright.orientationOf(j))
        }
    }

    @Test
    fun `the EXIF block replaces the encoder's own header`() {
        val camera = jpeg(6)
        val seg = assertNotNullRange(Upright.exifSegment(camera))
        val encoded = jpeg(1, app0 = true)     // stands in for Bitmap.compress output
        val merged = Upright.withExif(encoded, Upright.normalisedExif(camera, seg))
        assertEquals(Upright.NORMAL, Upright.orientationOf(merged))
        // Exactly one EXIF block, straight after the start marker.
        assertEquals(2, Upright.exifSegment(merged)!!.first)
        // The picture data that followed the encoder's header is all still there.
        val tail = encoded.copyOfRange(encoded.size - 20, encoded.size)
        assertArrayEquals(tail, merged.copyOfRange(merged.size - 20, merged.size))
        // The JFIF segment is gone: one APP segment only.
        val afterExif = Upright.exifSegment(merged)!!.last + 1
        assertEquals(0xDB, merged[afterExif + 1].toInt() and 0xFF)
    }

    @Test
    fun `turns for every tag`() {
        assertNull(Upright.turnFor(1))
        assertNull(Upright.turnFor(0))       // undefined
        assertEquals(Upright.Turn(90, false), Upright.turnFor(6))
        assertEquals(Upright.Turn(270, false), Upright.turnFor(8))
        assertEquals(Upright.Turn(180, false), Upright.turnFor(3))
        assertEquals(Upright.Turn(0, true), Upright.turnFor(2))
        assertEquals(Upright.Turn(90, true), Upright.turnFor(5))
        assertEquals(Upright.Turn(270, true), Upright.turnFor(7))
    }

    @Test
    fun `a quarter turn swaps the upright size`() {
        assertEquals(3072 to 4096, Upright.uprightSize(4096, 3072, 6))
        assertEquals(3072 to 4096, Upright.uprightSize(4096, 3072, 5))
        assertEquals(4096 to 3072, Upright.uprightSize(4096, 3072, 3))
        assertEquals(4096 to 3072, Upright.uprightSize(4096, 3072, 1))
    }

    private fun assertNotNullRange(r: IntRange?): IntRange { assertNotNull(r); return r!! }
}
