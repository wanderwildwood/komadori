package com.wanderwildwood.komadori

import org.junit.Test
import java.io.File

/**
 * One-off: run the detector over real frames off the phone, as binary PGM so no
 * image library is needed (the Android unit-test classpath has none). No-op when
 * the frames are absent.
 */
class RealFramesCheck {

    private fun readPgm(f: File): Triple<IntArray, Int, Int>? {
        val bytes = f.readBytes()
        var i = 0
        fun token(): String {
            while (i < bytes.size && bytes[i].toInt().toChar().isWhitespace()) i++
            if (i < bytes.size && bytes[i].toInt().toChar() == '#') {
                while (i < bytes.size && bytes[i].toInt().toChar() != '\n') i++
                return token()
            }
            val sb = StringBuilder()
            while (i < bytes.size && !bytes[i].toInt().toChar().isWhitespace()) {
                sb.append(bytes[i].toInt().toChar()); i++
            }
            return sb.toString()
        }
        if (token() != "P5") return null
        val w = token().toIntOrNull() ?: return null
        val h = token().toIntOrNull() ?: return null
        val max = token().toIntOrNull() ?: return null
        if (max != 255) return null
        i++                                    // the single whitespace after maxval
        if (bytes.size - i < w * h) return null
        val out = IntArray(w * h) { bytes[i + it].toInt() and 0xFF }
        return Triple(out, w, h)
    }

    @Test
    fun report() {
        val dir = File("/tmp/komadori-frames")
        if (!dir.isDirectory) { println("no real frames present"); return }
        val files = dir.listFiles { f: File -> f.name.endsWith(".pgm") }?.sortedBy { it.name }
        if (files == null || files.size < 3) { println("not enough frames"); return }

        println("=== registration over real frames, working at 1/8 scale ===")
        var prev: Triple<IntArray, Int, Int>? = null
        var prevName = ""
        for (f in files) {
            val cur = readPgm(f) ?: continue
            val name = f.name.removePrefix("frame_").removeSuffix(".pgm")
            val p = prev
            if (p != null && p.second == cur.second && p.third == cur.third) {
                val r = Registration.between(p.first, cur.first, cur.second, cur.third)
                if (r == null) println("$prevName->$name  too plain to say")
                else println(
                    "$prevName->$name  %.2f working px (%.1f full-res)  spread %.2f  n=%d  %s"
                        .format(r.magnitude, r.magnitude * 8f, r.spread, r.patches,
                            if (r.cameraMoved(0.5f)) "CAMERA MOVED" else "steady"))
            }
            prev = cur
            prevName = name
        }
    }
}
