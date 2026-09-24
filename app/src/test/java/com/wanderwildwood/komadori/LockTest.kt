package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * Writing the exposure lock down, so it survives the app being killed mid-shoot.
 *
 * Everything here is about refusing to restore something wrong. A lock pinned from a
 * corrupt or half-written record would drive every subsequent frame from nonsense, and
 * the animator would have no way to tell that from a lock that simply held.
 */
class LockTest {

    private fun full() = LockRecord(
        lensId = "2",
        exposureNs = 10_000_000L,          // 1/100s
        iso = 1519,
        focusDistance = 1.136364f,
        gains = listOf(1.5f, 1.0f, 1.0f, 2.25f),
        transform = (1..18).toList(),
        postRawBoost = 100,
        antibanding = 1,
    )

    @Test fun `a full record survives the round trip`() {
        val r = full()
        val back = LockRecord.decode(LockRecord.encode(r))
        assertEquals(r, back)
    }

    @Test fun `a record with only the required fields survives`() {
        val r = LockRecord("4", 8_333_333L, 400, 0f, null, null, null, null)
        assertEquals(r, LockRecord.decode(LockRecord.encode(r)))
    }

    @Test fun `the lens is carried, because a lock is not portable between lenses`() {
        // Restoring a 23mm lock onto the 75mm pins one sensor's exposure and focus
        // distance onto another. That bug has already happened once here.
        val back = LockRecord.decode(LockRecord.encode(full()))
        assertEquals("2", back!!.lensId)
    }

    @Test fun `a comma-decimal locale still writes a parseable record`() {
        // "%f".format follows the device locale. A comma decimal would split the focus
        // distance into two fields -- the same fault that once put a comma into an
        // ffmpeg duration and made it two arguments.
        val was = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            val r = full()
            val line = LockRecord.encode(r)
            assertTrue("no stray comma in focus: $line", line.contains("focus=1.136364"))
            assertEquals(r, LockRecord.decode(line))
        } finally {
            Locale.setDefault(was)
        }
    }

    @Test fun `a line that is not a lock is refused`() {
        assertNull(LockRecord.decode("fps=24"))
        assertNull(LockRecord.decode("1"))
        assertNull(LockRecord.decode(""))
    }

    @Test fun `an unknown version is refused rather than guessed at`() {
        val line = LockRecord.encode(full()).replace("v=1", "v=2")
        assertNull(LockRecord.decode(line))
    }

    @Test fun `a truncated record is refused`() {
        // What a full card leaves behind mid-write.
        val line = LockRecord.encode(full())
        assertNull(LockRecord.decode(line.substring(0, line.indexOf("iso="))))
    }

    @Test fun `nonsense values are refused`() {
        assertNull(LockRecord.decode("lock=v=1;lens=2;exp=0;iso=100;focus=0"))
        assertNull(LockRecord.decode("lock=v=1;lens=2;exp=100;iso=0;focus=0"))
        assertNull(LockRecord.decode("lock=v=1;lens=2;exp=100;iso=100;focus=-1"))
        assertNull(LockRecord.decode("lock=v=1;lens=;exp=100;iso=100;focus=0"))
    }

    @Test fun `a wrong-length gains list is dropped, not pinned partly`() {
        // Three gains is corruption, not absence. Pinning three of four would set the
        // white balance to something nobody harvested.
        val line = LockRecord.encode(full()).replace(Regex("gains=[^;]+"), "gains=1.0,2.0,3.0")
        val back = LockRecord.decode(line)
        assertNotNull(back)
        assertNull("three gains must not be accepted", back!!.gains)
    }

    @Test fun `a wrong-length colour transform is dropped`() {
        val line = LockRecord.encode(full()).replace(Regex("xform=[^;]+"), "xform=1,2,3")
        assertNull(LockRecord.decode(line)!!.transform)
    }

    @Test fun `the description reads as a photographer would say it`() {
        assertEquals("1/100, ISO 1519", LockRecord.describe(full()))
        assertEquals("1/8000, ISO 50",
            LockRecord.describe(LockRecord("2", 125_000L, 50, 0f, null, null, null, null)))
    }

    @Test fun `a long exposure is described in seconds, not as a fraction`() {
        assertEquals("2.0s, ISO 100",
            LockRecord.describe(LockRecord("2", 2_000_000_000L, 100, 0f, null, null, null, null)))
    }
}
