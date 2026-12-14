package com.wanderwildwood.komadori

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

/**
 * The recording of an auto-shoot run, as it sits on disk until its frames are out.
 *
 * Not an MP4. An MP4 is only readable once it has been closed properly, and its
 * timestamps pass through a muxer's idea of them on the way in and a demuxer's on the
 * way out. This is the encoder's output and nothing else: what the decoder needs to
 * start, then each encoded picture with the time the sensor took it, one after
 * another. It is written as the pictures arrive and read back in the same order, a
 * record cut short at the end (a full card) is simply where it ends, and the times
 * that choose the film's frames ([AutoShoot.pick]) are exactly the ones recorded.
 *
 * Plain java.io, so the layout is tested off the phone.
 */
object AutoStream {
    private const val MAGIC = 0x4B415331   // "KAS1"
    private const val SAMPLE = 0x53
    /** No encoded picture is this large; a length past it is a damaged record. */
    private const val MAX_SAMPLE = 64 shl 20

    /** What the decoder is told before the first picture. */
    class Header(val mime: String, val w: Int, val h: Int, val config: List<ByteArray>)

    class Writer(out: OutputStream) {
        private val data = DataOutputStream(out)

        fun header(h: Header) {
            data.writeInt(MAGIC)
            data.writeUTF(h.mime)
            data.writeInt(h.w)
            data.writeInt(h.h)
            data.writeInt(h.config.size)
            for (c in h.config) { data.writeInt(c.size); data.write(c) }
        }

        /** One encoded picture. The length is written after it as well, so a record cut short is seen. */
        fun sample(ptsUs: Long, key: Boolean, bytes: ByteArray, size: Int) {
            data.writeByte(SAMPLE)
            data.writeLong(ptsUs)
            data.writeBoolean(key)
            data.writeInt(size)
            data.write(bytes, 0, size)
            data.writeInt(size)
        }

        fun flush() = data.flush()
        fun close() = data.close()
    }

    /** One picture read back; [bytes] is reused by the next read, and only [size] of it is this picture. */
    class Sample(val ptsUs: Long, val key: Boolean, val bytes: ByteArray, val size: Int)

    class Reader(input: InputStream) {
        private val data = DataInputStream(input)
        private var buf = ByteArray(1 shl 16)

        /** Null when this is not a recording, or it stops before its first picture. */
        fun header(): Header? = try {
            if (data.readInt() != MAGIC) null else {
                val mime = data.readUTF()
                val w = data.readInt()
                val h = data.readInt()
                val n = data.readInt()
                if (w <= 0 || h <= 0 || n !in 0..8) null else {
                    val config = (0 until n).map {
                        val len = data.readInt()
                        if (len !in 0..(1 shl 20)) return null
                        ByteArray(len).also { data.readFully(it) }
                    }
                    Header(mime, w, h, config)
                }
            }
        } catch (e: java.io.IOException) { null }

        /** The next picture, or null at the end -- which is also where a damaged record is. */
        fun next(): Sample? = try {
            if (data.read() != SAMPLE) null else {
                val pts = data.readLong()
                val key = data.readBoolean()
                val size = data.readInt()
                if (size !in 1..MAX_SAMPLE) null else {
                    if (buf.size < size) buf = ByteArray(size + size / 4)
                    data.readFully(buf, 0, size)
                    if (data.readInt() != size) null else Sample(pts, key, buf, size)
                }
            }
        } catch (e: EOFException) { null } catch (e: java.io.IOException) { null }

        fun close() = data.close()
    }
}
