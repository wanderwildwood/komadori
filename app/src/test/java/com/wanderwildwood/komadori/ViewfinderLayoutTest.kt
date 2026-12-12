package com.wanderwildwood.komadori

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewfinderLayoutTest {

    private val screens = listOf(360f to 600f, 600f to 360f, 411f to 891f, 891f to 411f)

    @Test fun `nothing overlaps on the screens the app is used on`() {
        for ((w, h) in screens) for (multi in listOf(false, true)) {
            val r = ViewfinderLayout.compute(w, h, multi)
            val named = listOf("headroom" to r.headroom, "lens" to r.lensRow,
                "onion" to r.onionColumn, "status" to r.status, "bar" to r.bar)
            for (i in named.indices) for (j in i + 1 until named.size)
                assertFalse("$w x $h multi=$multi: ${named[i].first} overlaps ${named[j].first}",
                    named[i].second.overlaps(named[j].second))
            // D1 and D2 are never up together, so each is checked on its own.
            for ((n, card) in listOf("d1" to r.d1, "d2" to r.d2)) for ((m, o) in named)
                assertFalse("$w x $h multi=$multi: $n overlaps $m", card.overlaps(o))
        }
    }

    @Test fun `everything stays on the screen`() {
        for ((w, h) in screens) {
            val r = ViewfinderLayout.compute(w, h, true)
            for (x in listOf(r.bar, r.headroom, r.lensRow, r.onionColumn, r.status, r.d1, r.d2)) {
                assertTrue("$w x $h $x", x.l >= 0 && x.t >= 0 && x.r <= w + 0.01f && x.b <= h + 0.01f)
            }
        }
    }

    @Test fun `the word Onion is dropped rather than collide on a very short screen`() {
        val r = ViewfinderLayout.compute(400f, 240f, false)
        assertFalse(r.onionWordShown)
        assertTrue(r.onionSliderLen >= ViewfinderLayout.ONION_MIN)
    }

    @Test fun `the word Onion is kept where there is room`() {
        assertTrue(ViewfinderLayout.compute(360f, 600f, false).onionWordShown)
        assertTrue(ViewfinderLayout.compute(891f, 411f, false).onionWordShown)
    }

    @Test fun `the overlap check can fail`() {
        assertTrue(ViewfinderLayout.R(0f, 0f, 10f, 10f).overlaps(ViewfinderLayout.R(5f, 5f, 15f, 15f)))
        assertFalse(ViewfinderLayout.R(0f, 0f, 10f, 10f).overlaps(ViewfinderLayout.R(10f, 0f, 20f, 10f)))
    }
}
