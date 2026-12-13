package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId
import java.util.Locale

/** The Film page's words that can be worked out off the phone. */
class FilmPageTest {

    @Test fun `a long name is cut to fit Review's corner, a short one is left alone`() {
        assertEquals("Untitled", Films.short("Untitled", 12))
        assertEquals("Tove at Rar…", Films.short("Tove at Rare Bird", 12))
        assertEquals(12, Films.short("Tove at Rare Bird", 12).length)
        assertEquals("abc", Films.short("abc", 1))
    }

    @Test fun `the day a film was deleted, in the phone's own zone`() {
        val ms = java.time.LocalDateTime.of(2026, 12, 12, 23, 30)
            .atZone(ZoneId.of("America/New_York")).toInstant().toEpochMilli()
        assertEquals("Dec 12", Films.dayLine(ms, Locale.US, ZoneId.of("America/New_York")))
        assertEquals("Dec 13", Films.dayLine(ms, Locale.US, ZoneId.of("UTC")))
    }

    @Test fun `the name box offers what the animator gave, never the stamp`() {
        assertEquals("", Projects.givenName("20261213-0605"))
        assertEquals("Pixel test", Projects.givenName("20261213-0605 Pixel test"))
        assertEquals("walk", Projects.givenName("20261213-0605-2 walk"))
    }

    @Test fun `days left counts a part day as a day and never goes below none`() {
        val d = RecentlyDeleted.DAY_MS
        val e = RecentlyDeleted.Entry(java.io.File("x"), "x", 0L)
        assertEquals(30, RecentlyDeleted.daysLeft(e, 1L))
        assertEquals(1, RecentlyDeleted.daysLeft(e, 30 * d - 1))
        assertEquals(0, RecentlyDeleted.daysLeft(e, 30 * d))
        assertEquals(0, RecentlyDeleted.daysLeft(e, 99 * d))
    }
}
