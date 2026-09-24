package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class LevelTest {

    private val G = 9.81f

    @Test
    fun `flat on its back is a perfect rostrum`() {
        val a = Level.from(0f, 0f, G, 0)!!
        assertEquals("camera should be straight down", 0f, a.tiltFromDownDeg, 0.01f)
    }

    @Test
    fun `held upright the camera is ninety degrees off straight down`() {
        val a = Level.from(0f, G, 0f, 0)!!
        assertEquals(90f, a.tiltFromDownDeg, 0.01f)
        assertEquals("upright in portrait is level", 0f, a.rollDeg, 0.01f)
    }

    @Test
    fun `tipping the phone off vertical shows up as roll`() {
        // Leaning 10 degrees: gravity moves into x.
        val rad = Math.toRadians(10.0)
        val a = Level.from((G * Math.sin(rad)).toFloat(), (G * Math.cos(rad)).toFloat(), 0f, 0)!!
        assertEquals(10f, a.rollDeg, 0.05f)
    }

    /** Held in landscape, level means level for the way it is being held. */
    @Test
    fun `roll accounts for the screen being turned`() {
        // Phone on its side: gravity along -x in the sensor frame.
        val a = Level.from(-G, 0f, 0f, 270)!!
        assertEquals("landscape and level should read 0", 0f, a.rollDeg, 0.05f)
    }

    /**
     * Pointing straight down, roll is a rotation about the axis the camera looks
     * along -- there is no horizon to be level with, and the raw number spins on
     * noise alone. It must not be reported as if it meant something.
     */
    @Test
    fun `roll is suppressed near a rostrum where it is meaningless`() {
        val a = Level.from(0.02f, 0.03f, G, 0)!!
        assertEquals(0f, a.rollDeg, 0.001f)
        assertTrue("still a good rostrum", a.tiltFromDownDeg < 1f)
    }

    @Test
    fun `free fall has no down to report`() {
        assertNull(Level.from(0f, 0f, 0f, 0))
        assertNull(Level.from(0.1f, 0.1f, 0.1f, 0))
    }

    @Test
    fun `angles fold into plus or minus 180`() {
        assertEquals(-1f, Level.normalise(359f), 1e-4f)
        assertEquals(180f, Level.normalise(180f), 1e-4f)
        assertEquals(-179f, Level.normalise(181f), 1e-4f)
        assertEquals(0f, Level.normalise(720f), 1e-4f)
        assertEquals(-90f, Level.normalise(270f), 1e-4f)
        for (d in -720..720) assertTrue("$d", Level.normalise(d.toFloat()) in -180f..180f)
    }

    /** Calibration is what makes a rig that is itself off-level usable. */
    @Test
    fun `calibrating against the current reading zeroes it`() {
        val reading = 3.7f
        assertEquals(0f, Level.applyOffset(reading, reading), 1e-5f)
        // And a later change shows as the change, not the absolute.
        assertEquals(2f, Level.applyOffset(5.7f, reading), 1e-4f)
    }

    @Test
    fun `calibration wraps correctly across the seam`() {
        assertEquals(2f, Level.applyOffset(-179f, 179f), 1e-3f)
        assertEquals(-2f, Level.applyOffset(179f, -179f), 1e-3f)
    }

    @Test
    fun `the low pass converges on a steady reading and starts from it`() {
        // First sample is taken whole, so the readout is right immediately rather
        // than sliding up from zero.
        val first = Level.lowPass(null, floatArrayOf(1f, 2f, 3f), 0.2f)
        assertEquals(listOf(1f, 2f, 3f), first.toList())

        var v = floatArrayOf(0f, 0f, 0f)
        repeat(200) { v = Level.lowPass(v, floatArrayOf(0f, 0f, G), 0.2f) }
        assertTrue("did not converge: ${v.toList()}", abs(v[2] - G) < 0.01f)
    }

    @Test
    fun `the low pass actually smooths a spike`() {
        val steady = floatArrayOf(0f, 0f, G)
        val spiked = Level.lowPass(steady, floatArrayOf(0f, 0f, G + 4f), 0.15f)
        assertTrue("spike passed straight through: ${spiked[2]}", spiked[2] < G + 1f)
        assertTrue("spike ignored entirely", spiked[2] > G)
    }

    @Test
    fun `level tolerance is symmetric`() {
        assertTrue(Level.isLevel(0.4f))
        assertTrue(Level.isLevel(-0.4f))
        assertTrue(!Level.isLevel(0.6f))
        assertTrue(!Level.isLevel(-0.6f))
    }
}
