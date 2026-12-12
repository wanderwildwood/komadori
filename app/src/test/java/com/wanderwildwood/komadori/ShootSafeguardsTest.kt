package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ShootSafeguardsTest {

    private fun tmp() = File.createTempFile("bkmk", "").let { it.delete(); it.mkdirs(); it }

    // ---- frames left

    @Test fun `per frame is the mean of recent jpegs plus the mean raw when raw is on`() {
        assertEquals(6_000_000L + 24_000_000L,
            Headroom.perFrameBytes(listOf(5_000_000, 7_000_000), listOf(23_000_000, 25_000_000), true))
    }

    @Test fun `raw is ignored once raw is off`() {
        assertEquals(6_000_000L,
            Headroom.perFrameBytes(listOf(6_000_000), listOf(24_000_000), false))
    }

    @Test fun `raw on with no recent raw uses any raw the sequence holds, then the nominal`() {
        assertEquals(6_000_000L + 20_000_000L, Headroom.perFrameBytes(listOf(6_000_000), emptyList(), true, 20_000_000L))
        assertEquals(6_000_000L + Headroom.NOMINAL_RAW, Headroom.perFrameBytes(listOf(6_000_000), emptyList(), true))
    }

    @Test fun `an empty sequence falls back to nominal sizes`() {
        assertEquals(Headroom.NOMINAL_JPEG, Headroom.perFrameBytes(emptyList(), emptyList(), false))
    }

    @Test fun `frames left divides free space by the frame cost and never divides by zero`() {
        assertEquals(100L, Headroom.storageFrames(3_000_000_000L, 30_000_000L))
        assertEquals(5L, Headroom.storageFrames(5L, 0L))
    }

    // ---- finish estimate

    private val H = 60L * 60 * 1000

    @Test fun `storage time is frames left times the interval`() {
        assertEquals(100L * 2000, Forecast.storageMs(3_000_000_000L, 30_000_000L, 2000L))
    }

    @Test fun `no battery verdict before enough drop or time`() {
        assertNull(Forecast.batteryMs(80, 81, H, false))          // 1% only
        assertNull(Forecast.batteryMs(80, 85, 9 * 60_000L, false)) // 9 minutes
        assertNull(Forecast.batteryMs(80, 85, H, true))            // charging
    }

    @Test fun `battery time extrapolates the measured drain`() {
        // 5% in one hour with 50% left is ten hours
        assertEquals(10 * H, Forecast.batteryMs(50, 55, H, false))
    }

    @Test fun `a long run that will be cut short by the battery warns`() {
        val r = Forecast.assess(900_000_000_000L, 30_000_000L, 2000L, 50, 55, H, false)
        assertEquals(Forecast.Limit.BATTERY, r.limit)
        assertEquals(10 * H, r.ms)
        assertFalse(r.warn)  // ten hours is past the six-hour horizon
        val r2 = Forecast.assess(900_000_000_000L, 30_000_000L, 2000L, 20, 30, H, false)
        assertEquals(2 * H, r2.ms)
        assertTrue(r2.warn)
    }

    @Test fun `storage that runs out first warns, before any run has data`() {
        // 300 frames of room at 60s is five hours
        val r = Forecast.assess(9_000_000_000L, 30_000_000L, 60_000L, 90, 90, 0L, false)
        assertEquals(Forecast.Limit.STORAGE, r.limit)
        assertEquals(5 * H, r.ms)
        assertTrue(r.warn)
    }

    @Test fun `plenty of both is quiet`() {
        assertFalse(Forecast.assess(900_000_000_000L, 30_000_000L, 2000L, 90, 90, 0L, false).warn)
    }

    @Test fun `a warning repeats only after ten minutes`() {
        assertTrue(Forecast.shouldSpeak(null, 1000))
        assertFalse(Forecast.shouldSpeak(1000, 1000 + 9 * 60_000L))
        assertTrue(Forecast.shouldSpeak(1000, 1000 + 10 * 60_000L))
    }

    @Test fun `span formats hours and minutes`() {
        assertEquals("5 h 20 min", Forecast.span(5 * H + 20 * 60_000L))
        assertEquals("40 min", Forecast.span(40 * 60_000L))
        assertEquals("0 min", Forecast.span(-5))
    }

    // ---- bookmark

    @Test fun `bookmark round trips`() {
        val m = Bookmark.Mark(7, 9, true)
        assertEquals(m, Bookmark.decode(Bookmark.encode(m)))
    }

    @Test fun `garbled or truncated bookmarks read as none`() {
        for (t in listOf("", "komadori-bookmark 1\n", "komadori-bookmark 1\n7 9", "komadori-bookmark 2\n7 9 1",
            "komadori-bookmark 1\n9 7 1", "komadori-bookmark 1\nx 9 1", "komadori-bookmark 1\n0 0 1", "komadori-bookmark 1\n7 9 2"))
            assertNull(t, Bookmark.decode(t))
    }

    @Test fun `bookmark write replaces atomically and leaves nothing else`() {
        val d = tmp()
        try {
            assertNull(Bookmark.read(d))
            assertTrue(Bookmark.write(d, Bookmark.Mark(1, 1, false)))
            assertTrue(Bookmark.write(d, Bookmark.Mark(2, 2, false)))
            assertEquals(Bookmark.Mark(2, 2, false), Bookmark.read(d))
            assertEquals(listOf(Bookmark.FILE), d.list()!!.toList())
        } finally { d.deleteRecursively() }
    }

    @Test fun `a write killed part way leaves the previous mark intact`() {
        val d = tmp()
        try {
            Bookmark.write(d, Bookmark.Mark(3, 3, false))
            // what a kill between staging and rename leaves: a half-written staging file
            File(d, ".${Bookmark.FILE}.tmp").writeText("komadori-bookmark 1\n9")
            assertEquals(Bookmark.Mark(3, 3, false), Bookmark.read(d))
            // and the next write is not confused by it
            assertTrue(Bookmark.write(d, Bookmark.Mark(4, 4, false)))
            assertEquals(Bookmark.Mark(4, 4, false), Bookmark.read(d))
        } finally { d.deleteRecursively() }
    }

    @Test fun `a failed write reports false and keeps the old file`() {
        val d = tmp()
        try {
            Bookmark.write(d, Bookmark.Mark(3, 3, false))
            assertFalse(Bookmark.write(File(d, "no/such/dir"), Bookmark.Mark(4, 4, false)))
            assertEquals(Bookmark.Mark(3, 3, false), Bookmark.read(d))
        } finally { d.deleteRecursively() }
    }

    // ---- resume choice

    private val all = { _: Int -> true }

    @Test fun `no bookmark resumes after the frames on disk`() {
        val r = Bookmark.resume(null, listOf(1, 2, 3), all)
        assertEquals(Bookmark.Kind.UNKNOWN, r.kind); assertEquals(4, r.next)
    }

    @Test fun `a matching bookmark is clean`() {
        val r = Bookmark.resume(Bookmark.Mark(3, 3, true), listOf(1, 2, 3), all)
        assertEquals(Bookmark.Kind.CLEAN, r.kind); assertEquals(4, r.next)
    }

    @Test fun `a reshoot leaves the count and stays clean`() {
        assertEquals(Bookmark.Kind.CLEAN, Bookmark.resume(Bookmark.Mark(2, 5, true), (1..5).toList(), all).kind)
    }

    @Test fun `an extra frame with no raw is unfinished and is named`() {
        val r = Bookmark.resume(Bookmark.Mark(3, 3, true), listOf(1, 2, 3, 4)) { it != 4 }
        assertEquals(Bookmark.Kind.UNFINISHED, r.kind)
        assertEquals(listOf(4), r.unfinished)
        assertEquals(5, r.next)   // never overwrites the unfinished one
    }

    @Test fun `an extra frame with its raw, or with raw off, is clean`() {
        assertEquals(Bookmark.Kind.CLEAN, Bookmark.resume(Bookmark.Mark(3, 3, true), listOf(1, 2, 3, 4), all).kind)
        assertEquals(Bookmark.Kind.CLEAN, Bookmark.resume(Bookmark.Mark(3, 3, false), listOf(1, 2, 3, 4)) { false }.kind)
    }

    @Test fun `fewer frames than the mark knew means edits since, so it is ignored`() {
        val r = Bookmark.resume(Bookmark.Mark(5, 5, true), listOf(1, 2, 3), all)
        assertEquals(Bookmark.Kind.UNKNOWN, r.kind); assertEquals(4, r.next)
    }

    @Test fun `next steps past a gap the way an append does`() {
        val r = Bookmark.resume(Bookmark.Mark(3, 3, false), listOf(1, 2, 4), all)
        assertEquals(5, r.next)
    }
}
