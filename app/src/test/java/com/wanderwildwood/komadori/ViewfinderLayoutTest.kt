package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewfinderLayoutTest {

    private val screens = listOf(360f to 600f, 600f to 360f, 411f to 891f, 891f to 411f)

    @Test fun `nothing overlaps on the screens the app is used on`() {
        for ((w, h) in screens) for (multi in listOf(false, true)) {
            val r = ViewfinderLayout.compute(w, h, multi)
            val named = listOf("headroom" to r.headroom, "lens" to r.lensRow, "rate" to r.rate, "onion button" to r.onionButton,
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
            for (x in listOf(r.bar, r.headroom, r.lensRow, r.rate, r.onionButton, r.onionColumn, r.status, r.d1, r.d2)) {
                assertTrue("$w x $h $x", x.l >= 0 && x.t >= 0 && x.r <= w + 0.01f && x.b <= h + 0.01f)
            }
        }
    }

    @Test fun `the lens row is at the foot of the picture`() {
        for ((w, h) in screens) for (multi in listOf(false, true)) {
            val r = ViewfinderLayout.compute(w, h, multi)
            val foot = if (r.landscape) h else r.bar.t
            assertEquals("$w x $h multi=$multi", foot - ViewfinderLayout.STATUS_MARGIN, r.lensRow.b, 0.01f)
        }
    }

    @Test fun `the rate line is directly over the status line, on one middle, and on its side both are at the foot`() {
        for ((w, h) in screens) for (multi in listOf(false, true)) {
            val r = ViewfinderLayout.compute(w, h, multi)
            assertEquals("$w x $h multi=$multi", ViewfinderLayout.STATUS_GAP, r.status.t - r.rate.b, 0.01f)
            assertEquals("$w x $h multi=$multi", (r.status.l + r.status.r) / 2f, (r.rate.l + r.rate.r) / 2f, 0.01f)
            if (r.landscape) assertEquals(r.lensRow.b, r.status.b, 0.01f)
            else assertEquals(ViewfinderLayout.STATUS_GAP, r.lensRow.t - r.status.b, 0.01f)
        }
    }

    @Test fun `the status line is in the middle of the screen, hole or no hole`() {
        for ((w, h) in listOf(411f to 891f, 393f to 851f, 891f to 411f, 851f to 393f))
            for (inset in listOf(SafeInset.ZERO, SafeInset(l = 48f), SafeInset(r = 48f))) {
                if (h > w && !inset.isZero) continue
                val r = ViewfinderLayout.compute(w, h, false, inset)
                assertEquals("$w x $h $inset", w / 2f, (r.status.l + r.status.r) / 2f, 0.01f)
            }
    }

    @Test fun `what stands in the middle gives way to what is beside it`() {
        assertEquals(35f, ViewfinderLayout.centred(50f, 30f, 0f, 100f), 0.01f)
        assertEquals(40f, ViewfinderLayout.centred(50f, 30f, 40f, 100f), 0.01f)
        assertEquals(20f, ViewfinderLayout.centred(50f, 30f, 0f, 50f), 0.01f)
        assertEquals(40f, ViewfinderLayout.centred(50f, 90f, 40f, 100f), 0.01f)
    }

    @Test fun `the Onion button is directly under the battery line, on the lens row's left edge`() {
        for ((w, h) in screens) for (multi in listOf(false, true)) {
            val r = ViewfinderLayout.compute(w, h, multi)
            val gap = r.onionButton.t - r.headroom.b
            assertTrue("$w x $h multi=$multi: $gap under the line", gap > 0f && gap <= 8f)
            assertEquals("$w x $h multi=$multi", r.lensRow.l, r.onionButton.l, 0.01f)
            // As tall as the lens row's own buttons, so it reads as one of them.
            assertEquals(r.lensRow.b - r.lensRow.t, r.onionButton.b - r.onionButton.t, 0.01f)
        }
    }

    @Test fun `the onion slider is directly under its button, so the two read as one control`() {
        for ((w, h) in screens) for (multi in listOf(false, true)) {
            val r = ViewfinderLayout.compute(w, h, multi)
            val gap = r.onionColumn.t - r.onionButton.b
            assertTrue("$w x $h multi=$multi: $gap under the button", gap > 0f && gap <= 6f)
            // The slider runs down the middle of its column; that line is under the button.
            val centre = (r.onionColumn.l + r.onionColumn.r) / 2f
            assertTrue("$w x $h: slider at $centre, button ${r.onionButton}",
                centre > r.onionButton.l && centre < r.onionButton.r)
            assertEquals(r.onionSliderLen, r.onionColumn.b - r.onionColumn.t, 0.01f)
            // Nothing is under the slider but the gap before what stands there: no word.
            assertTrue("$w x $h: ${r.onionColumn} runs into what is under it",
                r.onionColumn.b <= minOf(r.lensRow.t, if (r.landscape) h else r.status.t))
        }
    }

    @Test fun `the onion slider keeps a usable length on a very short screen`() {
        val r = ViewfinderLayout.compute(400f, 240f, false)
        assertTrue(r.onionSliderLen >= ViewfinderLayout.ONION_MIN)
    }

    @Test fun `the onion slider is as long as there is room for, up to its full length`() {
        assertEquals(ViewfinderLayout.ONION_MAX, ViewfinderLayout.compute(411f, 891f, true).onionSliderLen, 0.01f)
        val short = ViewfinderLayout.compute(600f, 360f, true)
        assertTrue("${short.onionSliderLen}", short.onionSliderLen < ViewfinderLayout.ONION_MAX)
        assertEquals(short.lensRow.t - 4f, short.onionColumn.b, 0.01f)
    }

    @Test fun `the overlap check can fail`() {
        assertTrue(ViewfinderLayout.R(0f, 0f, 10f, 10f).overlaps(ViewfinderLayout.R(5f, 5f, 15f, 15f)))
        assertFalse(ViewfinderLayout.R(0f, 0f, 10f, 10f).overlaps(ViewfinderLayout.R(10f, 0f, 20f, 10f)))
    }
}
