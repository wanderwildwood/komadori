package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The exposure lock on a lens without manual sensor control, where the camera is asked
 * to hold its own exposure and colour rather than take pinned numbers.
 */
class CameraHoldTest {

    @Test fun `a lens with manual control pins its numbers whatever else it offers`() {
        for (ae in listOf(true, false)) for (awb in listOf(true, false)) {
            assertEquals(LockKind.PINNED, CameraHold.kindFor(true, ae, awb))
        }
    }

    @Test fun `without manual control the camera's exposure lock is enough for a hold`() {
        assertEquals(LockKind.CAMERA_HOLD, CameraHold.kindFor(false, true, true))
        assertEquals(LockKind.CAMERA_HOLD, CameraHold.kindFor(false, true, false))
    }

    @Test fun `a colour lock without the exposure lock cannot be locked`() {
        assertEquals(LockKind.NONE, CameraHold.kindFor(false, false, true))
    }

    @Test fun `a lens with neither cannot be locked`() {
        assertEquals(LockKind.NONE, CameraHold.kindFor(false, false, false))
    }

    @Test fun `a pinned lock goes back pinned on a lens that pins`() {
        assertEquals(LockKind.PINNED, CameraHold.restoreAs(LockKind.PINNED, heldByCamera = false))
    }

    @Test fun `any lock goes back as a hold on a lens that holds by itself`() {
        // Pinned numbers kept for a lens id another phone also has are never pinned on
        // a lens that may not honour them.
        assertEquals(LockKind.CAMERA_HOLD, CameraHold.restoreAs(LockKind.CAMERA_HOLD, heldByCamera = false))
        assertEquals(LockKind.CAMERA_HOLD, CameraHold.restoreAs(LockKind.CAMERA_HOLD, heldByCamera = true))
    }

    @Test fun `a hold has no numbers to pin on a lens that pins`() {
        assertEquals(LockKind.NONE, CameraHold.restoreAs(LockKind.PINNED, heldByCamera = true))
    }

    @Test fun `a lens that cannot lock takes nothing back`() {
        assertEquals(LockKind.NONE, CameraHold.restoreAs(LockKind.NONE, heldByCamera = false))
        assertEquals(LockKind.NONE, CameraHold.restoreAs(LockKind.NONE, heldByCamera = true))
    }

    @Test fun `the trims and passes need a pinned lock`() {
        assertTrue(CameraHold.trimsAllowed(locked = true, heldByCamera = false))
        assertFalse(CameraHold.trimsAllowed(locked = true, heldByCamera = true))
        assertFalse(CameraHold.trimsAllowed(locked = false, heldByCamera = false))
        assertFalse(CameraHold.trimsAllowed(locked = false, heldByCamera = true))
    }

    @Test fun `exposure counts as settled only once the camera says so`() {
        assertTrue(CameraHold.settled(null))
        assertTrue(CameraHold.settled(CameraHold.AE_STATE_CONVERGED))
        assertTrue(CameraHold.settled(CameraHold.AE_STATE_LOCKED))
        assertTrue(CameraHold.settled(CameraHold.AE_STATE_FLASH_REQUIRED))
        assertFalse(CameraHold.settled(0))   // inactive
        assertFalse(CameraHold.settled(1))   // searching
        assertFalse(CameraHold.settled(5))   // precapture
    }

    private fun hold(exp: Long = 10_000_000L, iso: Int = 400) =
        LockRecord("0", exp, iso, 2.5f, null, null, null, null, heldByCamera = true)

    @Test fun `a hold survives the round trip`() {
        val r = hold()
        assertEquals(r, LockRecord.decode(LockRecord.encode(r)))
    }

    @Test fun `a hold with no reported numbers survives the round trip`() {
        val r = hold(exp = 0L, iso = 0)
        assertEquals(r, LockRecord.decode(LockRecord.encode(r)))
    }

    @Test fun `a hold is written as version 2 so older builds refuse it`() {
        val line = LockRecord.encode(hold())
        assertTrue(line, line.startsWith("lock=v=2;"))
        assertTrue(line, line.contains("held=camera"))
    }

    @Test fun `a hold carries no colour to pin, even if one is handed in`() {
        val r = LockRecord("0", 10_000_000L, 400, 2.5f, listOf(1f, 1f, 1f, 1f), (1..18).toList(), 100, 1,
            heldByCamera = true)
        val back = LockRecord.decode(LockRecord.encode(r))
        assertNotNull(back)
        assertTrue(back!!.heldByCamera)
        assertNull(back.gains)
        assertNull(back.transform)
        assertNull(back.postRawBoost)
        assertNull(back.antibanding)
    }

    @Test fun `a pinned lock is still written as version 1`() {
        val r = LockRecord("2", 10_000_000L, 1519, 1.1f, null, null, null, null)
        val line = LockRecord.encode(r)
        assertTrue(line, line.startsWith("lock=v=1;"))
        assertFalse(line, line.contains("held="))
        assertEquals(false, LockRecord.decode(line)?.heldByCamera)
    }

    @Test fun `a version 2 record that is not a camera's hold is refused`() {
        assertNull(LockRecord.decode("lock=v=2;lens=0;exp=100;iso=100;focus=0.000000"))
        assertNull(LockRecord.decode("lock=v=2;lens=0;exp=100;iso=100;focus=0.000000;held=sensor"))
    }

    @Test fun `a hold with broken numbers is refused`() {
        assertNull(LockRecord.decode("lock=v=2;lens=0;exp=-1;iso=0;focus=0.000000;held=camera"))
        assertNull(LockRecord.decode("lock=v=2;lens=0;exp=0;iso=-5;focus=0.000000;held=camera"))
        assertNull(LockRecord.decode("lock=v=2;lens=0;exp=0;iso=0;focus=-1.0;held=camera"))
        assertNull(LockRecord.decode("lock=v=2;lens=;exp=0;iso=0;focus=0.000000;held=camera"))
        assertNull(LockRecord.decode("lock=v=2;lens=0;iso=0;focus=0.000000;held=camera"))
    }

    @Test fun `a pinned record of zero numbers is still refused`() {
        assertNull(LockRecord.decode("lock=v=1;lens=0;exp=0;iso=0;focus=0.000000"))
    }
}
