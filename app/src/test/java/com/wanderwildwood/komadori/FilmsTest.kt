package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FilmsTest {
    @Test fun `subtitle plural and singular`() {
        assertEquals("48 frames · 2.0s · 24fps", Films.subtitle(48, 2.0, 24))
        assertEquals("1 frame · 0.1s · 12fps", Films.subtitle(1, 1.0 / 12, 12))
        assertEquals("0 frames · 0.0s · 24fps", Films.subtitle(0, 0.0, 24))
    }

    @Test fun `total says film or films and adds size when known`() {
        assertEquals("5 films · 1.2 GB", Films.total(5, (1.2 * (1L shl 30)).toLong()))
        assertEquals("1 film", Films.total(1, null))
        assertEquals("0 films · 0 kB", Films.total(0, 0L))
    }

    @Test fun `size units`() {
        assertEquals("2 kB", Films.size(2048))
        assertEquals("340 MB", Films.size(340L shl 20))
        assertEquals("2.0 GB", Films.size(2L shl 30))
    }

    @Test fun `columns by width`() {
        assertEquals(2, Films.columns(360))
        assertEquals(2, Films.columns(499))
        assertEquals(3, Films.columns(500))
        assertEquals(3, Films.columns(799))
        assertEquals(4, Films.columns(800))
        assertEquals(4, Films.columns(1304))
    }

    @Test fun `title splits stamp and name`() {
        assertEquals("Tea Party" to "20261201-0930", Films.title("20261201-0930 Tea Party"))
        assertEquals("" to "20261201-0930", Films.title("20261201-0930"))
    }

    @Test fun `date line from stamp`() {
        assertEquals("Dec 12, 11:41", Films.dateLine("20261212-1141", java.util.Locale.US))
        assertEquals("junk", Films.dateLine("junk", java.util.Locale.US))
    }

    @Test fun `back target is at least 48dp`() {
        assertTrue(Films.BACK_DP >= Films.MIN_TOUCH_DP)
    }

    @Test fun `rows chunk`() {
        assertEquals(listOf(listOf(1, 2, 3), listOf(4, 5)), Films.rows(listOf(1, 2, 3, 4, 5), 3))
        assertEquals(emptyList<List<Int>>(), Films.rows(emptyList<Int>(), 2))
    }
}
