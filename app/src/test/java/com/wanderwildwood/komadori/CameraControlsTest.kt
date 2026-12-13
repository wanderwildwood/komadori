package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The camera screen's hidden controls: what still reaches the animator, and the stored choice. */
class CameraControlsTest {

    private val idle = "Main · Not locked · exposure may drift"

    @Test fun `hidden is the default and the stored value round-trips`() {
        assertFalse(CameraControls.shownFrom(CameraControls.HIDDEN))
        assertTrue(CameraControls.shownFrom(CameraControls.SHOWN))
        // Anything stored that is not "shown" is hidden: a stray value cannot clutter the camera.
        assertFalse(CameraControls.shownFrom(7))
        assertEquals(1, CameraControls.SHOWN)
        assertEquals(0, CameraControls.HIDDEN)
    }

    @Test fun `the idle line stays away while the controls are hidden`() {
        assertFalse(CameraControls.noticeShown(10_000, 0, 0, idle, false))
    }

    @Test fun `an answer to an action stands for its moment, then goes`() {
        val until = 10_000L + CameraControls.NOTICE_MS
        assertTrue(CameraControls.noticeShown(10_000, until, 0, "Onion skin: 2 frame(s)", false))
        assertFalse(CameraControls.noticeShown(until, until, 0, "Onion skin: 2 frame(s)", false))
    }

    @Test fun `a warning holds the line for as long as it holds`() {
        assertTrue(CameraControls.noticeShown(10_000, 0, 18_000, idle, false))
        assertFalse(CameraControls.noticeShown(18_000, 0, 18_000, idle, false))
    }

    @Test fun `a standing warning in the line keeps it up`() {
        assertTrue(CameraControls.noticeShown(10_000, 0, 0, "Main · ⚠ RESHOOTING 12", false))
    }

    @Test fun `a running interval keeps the line up`() {
        assertTrue(CameraControls.noticeShown(10_000, 0, 0, idle, true))
    }

    @Test fun `the battery line comes up only when something is running out`() {
        assertFalse(CameraControls.lowHeadroom(80, 4000))
        assertFalse(CameraControls.lowHeadroom(-1, 4000))      // battery unknown
        assertTrue(CameraControls.lowHeadroom(CameraControls.LOW_BATTERY, 4000))
        assertTrue(CameraControls.lowHeadroom(3, 4000))
        assertTrue(CameraControls.lowHeadroom(80, CameraControls.LOW_FRAMES - 1))
        assertFalse(CameraControls.lowHeadroom(80, CameraControls.LOW_FRAMES))
    }
}
