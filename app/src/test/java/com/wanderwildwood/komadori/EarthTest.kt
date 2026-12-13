package com.wanderwildwood.komadori

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Earth palette on an E Ink panel, which shows lightness only: every pair the app needs
 * told apart clears its luminance bar (Earth.PAIRS), and the check can fail.
 */
class EarthTest {

    @Test fun `every pair in the table clears its bar`() {
        val short = Earth.PAIRS.filter { it.ratio < it.min }
            .map { "%s %.2f:1 < %.1f".format(it.what, it.ratio, it.min) }
        assertTrue(short.joinToString("; "), short.isEmpty())
    }

    @Test fun `the table covers words, states, the shutter and the strip`() {
        val names = Earth.PAIRS.map { it.what }
        for (must in listOf("words on the ground", "quiet words on a surface", "words on moss",
                "words on clay", "on against off (moss and a surface)", "the shutter against the ground",
                "the current frame against the strip")) {
            assertTrue("missing: $must", must in names)
        }
    }

    // The mock's moss, which is why MOSS is lighter than it: on against off was 2.47 : 1.
    @Test fun `the mock's moss would fail, so the check can fail`() {
        val mockMoss = 0xFF5F6B47.toInt()
        assertFalse(Tint.contrast(mockMoss, Earth.SURFACE) >= Earth.STATE_MIN)
        // And no moss keeps light words at 4.5 while standing 3 off a surface.
        val light = 0xFFF1EDE4.toInt()
        for (g in 0..255) {
            val c = (0xFF shl 24) or (g shl 16) or (g shl 8) or g
            assertFalse("grey $g", Tint.contrast(light, c) >= Earth.TEXT_MIN &&
                Tint.contrast(c, Earth.SURFACE) >= Earth.STATE_MIN)
        }
    }

    // The old unreadable grey on the new ground.
    @Test fun `the old unreadable tint would fail on the new ground`() {
        assertFalse(Tint.contrast(0xFF3C3C3C.toInt(), Earth.GROUND) >= 1.6)
    }

    // colors.xml (read by the theme and its drawables) carries the same numbers as Earth.kt.
    @Test fun `the theme's colours are Earth's colours`() {
        val xml = listOf(java.io.File("src/main/res/values/colors.xml"),
            java.io.File("app/src/main/res/values/colors.xml")).first { it.exists() }.readText()
        fun res(name: String): Int {
            val m = Regex("<color name=\"$name\">#([0-9A-Fa-f]{8})</color>").find(xml)
                ?: throw AssertionError("no $name in colors.xml")
            return m.groupValues[1].toLong(16).toInt()
        }
        for ((name, v) in listOf("earth_ground" to Earth.GROUND, "earth_surface" to Earth.SURFACE,
                "earth_edge" to Earth.EDGE, "earth_text" to Earth.TEXT, "earth_quiet" to Earth.QUIET,
                "earth_clay" to Earth.CLAY, "earth_clay_edge" to Earth.CLAY_EDGE,
                "earth_moss" to Earth.MOSS, "earth_ink" to Earth.INK)) {
            assertTrue("$name is %08x in colors.xml, %08x in Earth".format(res(name), v), res(name) == v)
        }
    }

    @Test fun `the palette's colours are opaque`() {
        for (p in Earth.PAIRS) {
            assertTrue(p.what, (p.front ushr 24) == 0xFF && (p.back ushr 24) == 0xFF)
        }
    }
}
