package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The camera hole: the layout rules take its safe insets and keep every control in
 * what it leaves, while the picture keeps the whole screen.
 *
 * The phones are the two measured: a Pixel 4a (1080x2340 at 2.75, hole top-left in
 * portrait, a 136px band) and a Xiaomi (1200x2608 at 3.0, hole top-centre, a 144px
 * band). And the Kompakt, which has no hole: with a zero inset every rule must give
 * exactly what it gives a phone without one, which is checked against copies of the
 * rules written without an inset in them.
 */
class CutoutLayoutTest {

    private class Phone(val name: String, wPx: Int, hPx: Int, val density: Float, val bandPx: Int) {
        val w = wPx / density
        val h = hPx / density
        val band = bandPx / density
    }

    private val pixel = Phone("Pixel 4a", 1080, 2340, 2.75f, 136)
    private val xiaomi = Phone("Xiaomi", 1200, 2608, 3.0f, 144)

    /** Screen size and inset for each way the phone can be held. */
    private fun holds(p: Phone): List<Triple<String, Pair<Float, Float>, SafeInset>> = listOf(
        Triple("${p.name} portrait", p.w to p.h, SafeInset(t = p.band)),
        Triple("${p.name} upside down", p.w to p.h, SafeInset(b = p.band)),
        Triple("${p.name} landscape 90", p.h to p.w, SafeInset(l = p.band)),
        Triple("${p.name} landscape 270", p.h to p.w, SafeInset(r = p.band)),
    )

    private val everyHold = holds(pixel) + holds(xiaomi)

    private fun inside(x: ViewfinderLayout.R, w: Float, h: Float, i: SafeInset) =
        x.l >= i.l - 0.01f && x.t >= i.t - 0.01f && x.r <= w - i.r + 0.01f && x.b <= h - i.b + 0.01f

    // ------------------------------------------------------------- the viewfinder

    @Test fun `with no hole the viewfinder is exactly as it was`() {
        val sizes = listOf(360f to 600f, 600f to 360f, 411f to 891f, 891f to 411f, 400f to 240f,
            480f to 752f, 752f to 480f, pixel.w to pixel.h, pixel.h to pixel.w, xiaomi.w to xiaomi.h)
        for ((w, h) in sizes) for (multi in listOf(false, true)) {
            assertEquals("$w x $h multi=$multi", legacyViewfinder(w, h, multi),
                ViewfinderLayout.compute(w, h, multi, SafeInset.ZERO))
            assertEquals(ViewfinderLayout.compute(w, h, multi), ViewfinderLayout.compute(w, h, multi, SafeInset.ZERO))
        }
    }

    @Test fun `every viewfinder control stays out of the hole's band, every phone, every way round`() {
        for ((what, size, inset) in everyHold) for (multi in listOf(false, true)) {
            val (w, h) = size
            val r = ViewfinderLayout.compute(w, h, multi, inset)
            val controls = listOf("headroom" to r.headroom, "lens" to r.lensRow, "rate" to r.rate, "onion button" to r.onionButton,
                "onion" to r.onionColumn, "status" to r.status, "d1" to r.d1, "d2" to r.d2)
            for ((n, x) in controls) assertTrue("$what: $n $x is in the band $inset", inside(x, w, h, inset))
            // The bar's own controls: the bar less its padding. On its side they go right to
            // the edge, over a hole that is there (12-24), so only the other edges are kept.
            val p = r.barPad
            val barInner = ViewfinderLayout.R(r.bar.l + p.l, r.bar.t + p.t, r.bar.r - p.r, r.bar.b - p.b)
            val kept = if (r.landscape) inset.copy(r = 0f) else inset
            assertTrue("$what: the bar's controls $barInner are in the band $inset", inside(barInner, w, h, kept))
        }
    }

    @Test fun `with a hole nothing overlaps, and the bar still reaches its edge on its own side`() {
        for ((what, size, inset) in everyHold) for (multi in listOf(false, true)) {
            val (w, h) = size
            val r = ViewfinderLayout.compute(w, h, multi, inset)
            val named = listOf("headroom" to r.headroom, "lens" to r.lensRow, "rate" to r.rate, "onion button" to r.onionButton,
                "onion" to r.onionColumn, "status" to r.status, "bar" to r.bar)
            for (i in named.indices) for (j in i + 1 until named.size)
                assertFalse("$what: ${named[i].first} overlaps ${named[j].first}",
                    named[i].second.overlaps(named[j].second))
            for ((n, card) in listOf("d1" to r.d1, "d2" to r.d2)) for ((m, o) in named)
                assertFalse("$what: $n overlaps $m", card.overlaps(o))
            assertEquals("$what: the bar changed sides", w > h, r.landscape)
            if (r.landscape) assertTrue("$what: ${r.bar}", r.bar.r == w && r.bar.t == 0f && r.bar.b == h)
            else assertTrue("$what: ${r.bar}", r.bar.b == h && r.bar.l == 0f && r.bar.r == w)
        }
    }

    @Test fun `the band moves the controls exactly as far as it is deep, and no further`() {
        val (w, h) = pixel.w to pixel.h
        val plain = ViewfinderLayout.compute(w, h, true)
        val holed = ViewfinderLayout.compute(w, h, true, SafeInset(t = pixel.band))
        assertEquals(plain.headroom.t + pixel.band, holed.headroom.t, 0.01f)
        // The lens row hangs from the foot of the picture, so a hole at the top leaves it be.
        assertEquals(plain.lensRow.t, holed.lensRow.t, 0.01f)
        assertEquals(plain.onionButton.t + pixel.band, holed.onionButton.t, 0.01f)
        assertEquals(plain.onionColumn.t + pixel.band, holed.onionColumn.t, 0.01f)
        assertEquals(plain.headroom.l, holed.headroom.l, 0.01f)
        // In landscape-270 the hole is on the bar's side, and is ignored there: the buttons
        // go right to the edge, exactly where they are on a phone without one.
        assertEquals(ViewfinderLayout.compute(h, w, false), ViewfinderLayout.compute(h, w, false, SafeInset(r = pixel.band)))
    }

    @Test fun `the band check can fail`() {
        val r = ViewfinderLayout.compute(pixel.w, pixel.h, true)
        // Arranged as if there were no hole, the battery line sits in the Pixel's band.
        assertFalse(inside(r.headroom, pixel.w, pixel.h, SafeInset(t = pixel.band)))
        assertFalse(inside(r.onionColumn, pixel.h, pixel.w, SafeInset(l = pixel.band)))
        assertFalse(inside(r.onionButton, pixel.h, pixel.w, SafeInset(l = pixel.band)))
    }

    // ------------------------------------------------------------------- Review

    private val transport = listOf(
        ReviewLayout.Button("Prev"),
        ReviewLayout.Button("Play", ReviewControls.PLAY_EXTRA_DP, ReviewControls.PLAY_STRETCH),
        ReviewLayout.Button("Next"))
    private val reviewGroups = listOf(transport,
        listOf("Reshoot", "Insert", "Move", "Delete").map { ReviewLayout.Button(it) },
        listOf("Timing", "Frames", "Export", "More").map { ReviewLayout.Button(it) })

    @Test fun `with no hole Review is arranged exactly as the rule without one says`() {
        val sizes = listOf(360f to 600f, 320f to 533f, 533f to 320f, 600f to 360f, 891f to 411f, 411f to 891f,
            480f to 752f, 752f to 480f, 300f to 300f, 0f to 0f, pixel.h to pixel.w, xiaomi.h to xiaomi.w)
        for ((w, h) in sizes) for (fs in listOf(1f, 1.3f, 2f)) {
            val now = ReviewLayout.arrange(w, h, reviewGroups, fs, SafeInset.ZERO)
            assertEquals("$w x $h at $fs", plainArrange(w, h, reviewGroups, fs), now)
            assertEquals(ReviewLayout.arrange(w, h, reviewGroups, fs), now)
        }
    }

    @Test fun `upright the lines fit between the side insets, and the picture has the room between the header and the bar`() {
        for ((what, size, inset) in everyHold) {
            val (w, h) = size
            if (w > h) continue
            val a = ReviewLayout.arrange(w, h, reviewGroups, 1f, inset)
            assertFalse(what, a.side)
            // The picture is not held in from a hole at the side: its room is the whole width.
            assertEquals(what, w, a.pictureWidthDp)
            // Top to bottom: the hole's band, the header, the picture, the bar, the band below.
            assertEquals(what, h, inset.t + a.headerDp + a.pictureHeightDp + a.barHeightDp + inset.b, 0.01f)
            assertTrue("$what: the picture has ${a.pictureHeightDp}dp", a.pictureHeightDp >= ReviewLayout.PICTURE_MIN_DP)
            val clear = w - inset.l - inset.r - 2 * ReviewLayout.BAR_SIDE_PAD_DP
            for (row in a.fit.rows) {
                val used = row.sumOf { it.widthDp.toDouble() }.toFloat() + (row.size - 1) * ReviewLayout.GAP_DP
                assertTrue("$what: a line of ${used}dp in ${clear}dp", used <= clear + 0.01f)
            }
        }
        // A hole at a side edge narrows the lines (no phone measured has one upright).
        val a = ReviewLayout.arrange(360f, 600f, reviewGroups, 1f, SafeInset(l = 40f, r = 40f))
        assertEquals(ReviewLayout.arrange(280f, 600f, reviewGroups).fit, a.fit)
        assertEquals((360f - 20f - 80f) / 2f, a.menuCellWidthDp, 0.01f)
    }

    @Test fun `on its side the column keeps clear of a hole on its edge, and the picture takes the band on the other`() {
        for ((what, size, inset) in everyHold) {
            val (w, h) = size
            if (w <= h) continue
            val a = ReviewLayout.arrange(w, h, reviewGroups, 1f, inset)
            assertTrue(what, a.side)
            val clearW = w - inset.l - inset.r
            assertTrue("$what: column ${a.barWidthDp} in $clearW", a.barWidthDp <= clearW / 2f + 0.01f)
            // Column, plus the band on its side, plus the picture: the whole width.
            assertEquals(what, w, a.pictureWidthDp + a.barWidthDp + inset.r, 0.01f)
            assertFalse("$what: the buttons do not fit their window", a.scrolls)
            assertTrue("$what: the stack is ${a.barHeightDp}dp in ${h - inset.t - inset.b}",
                a.barHeightDp <= h - inset.t - inset.b + 0.01f)
            assertEquals(inset, a.inset)
        }
        val (w, h) = pixel.h to pixel.w
        val left = ReviewLayout.arrange(w, h, reviewGroups, 1f, SafeInset(l = pixel.band))
        val right = ReviewLayout.arrange(w, h, reviewGroups, 1f, SafeInset(r = pixel.band))
        // The same column either way round; only where the picture's room ends differs.
        assertEquals(left.barWidthDp, right.barWidthDp, 0.01f)
        assertEquals(left.pictureWidthDp - pixel.band, right.pictureWidthDp, 0.01f)
    }

    @Test fun `a hole above or below the column shortens the panel's list, not the screen`() {
        val plain = ReviewLayout.arrange(pixel.h, pixel.w, reviewGroups)
        val holed = ReviewLayout.arrange(pixel.h, pixel.w, reviewGroups, 1f, SafeInset(t = 30f, b = 20f))
        assertEquals(plain.panelScrollDp - 50f, holed.panelScrollDp, 0.01f)
        assertEquals(plain.pictureHeightDp, holed.pictureHeightDp, 0.01f)
    }

    @Test fun `insets in pixels come out in dp, and a phone with no hole is zero`() {
        assertEquals(SafeInset(t = 136 / 2.75f), SafeInset.ofPx(0, 136, 0, 0, 2.75f))
        assertTrue(SafeInset.ofPx(0, 0, 0, 0, 2f).isZero)
        assertFalse(SafeInset.ofPx(0, 0, 3, 0, 2f).isZero)
        assertTrue(SafeInset.ofPx(1, 2, 3, 4, 0f).isZero)
    }

    // ------------------------------------------- the rules as they were, to compare

    /**
     * ViewfinderLayout.compute before it took an inset, verbatim but for names (and the new
     * look's top row, and Onion as a button under that row with its slider under it).
     */
    private fun legacyViewfinder(w: Float, h: Float, multiLens: Boolean): ViewfinderLayout.Result {
        fun rect(l: Float, t: Float, r: Float, b: Float) = ViewfinderLayout.R(l, t, r, b)
        val land = w > h
        val f = BarSizing.scale(land, w, h)
        val (bw, bh) = BarSizing.wantedDp(land)
        val bar = if (land) rect(w - bw * f, 0f, w, h) else rect(0f, h - bh * f, w, h)
        val rightClear = if (land) bar.r - bar.l else 0f
        val bottomClear = if (land) 0f else bar.b - bar.t

        val headroom = rect(14f, 10f, 14f + 190f, 10f + 24f)
        // The lens row along the foot (12-23), 40dp tall.
        val lensBottom = h - bottomClear - ViewfinderLayout.STATUS_MARGIN
        val lensRow = rect(14f, lensBottom - 40f * f, 14f + (8f + 80f * f) +
            (if (multiLens) 8f + minOf(150f, w - rightClear - 120f) else 0f), lensBottom)

        // The status line in the middle, the rate line over it (12-24): beside the row on its side, over it upright.
        val from = if (land) lensRow.r + 8f else 14f
        val to = w - rightClear - 14f
        val statusW = minOf(300f, to - from)
        val statusL = maxOf(minOf(w / 2f - statusW / 2f, to - statusW), from)
        val statusBottom = if (land) lensBottom else lensRow.t - 6f
        val status = rect(statusL, statusBottom - ViewfinderLayout.STATUS_H, statusL + statusW, statusBottom)
        val rateL = maxOf(minOf((status.l + status.r) / 2f - 90f * f / 2f, to - 90f * f), from)
        val rate = rect(rateL, status.t - 6f - 26f * f, rateL + 90f * f, status.t - 6f)

        // Onion: the button under the battery line, the slider under the button.
        val buttonTop = 42f
        val button = rect(14f, buttonTop, 14f + 96f * f, buttonTop + 40f * f)
        val top = button.b + 4f
        val len = ((if (land) lensRow.t else status.t) - 4f - top).coerceIn(ViewfinderLayout.ONION_MIN, ViewfinderLayout.ONION_MAX)
        val column = rect(0f, top, ViewfinderLayout.COLUMN_W, top + len)

        val side = ViewfinderLayout.SIDE_CLEAR
        val cardW = minOf(300f, w - side - rightClear - 12f)
        val d1Bottom = rate.t - 8f
        val d1 = if (land) {
            val cx = maxOf(0f, minOf((h - ViewfinderLayout.D1_H) / 2f, d1Bottom - ViewfinderLayout.D1_H))
            rect(w - rightClear - 12f - minOf(260f, w - rightClear - 80f), cx, w - rightClear - 12f, cx + ViewfinderLayout.D1_H)
        } else rect(side, d1Bottom - ViewfinderLayout.D1_H, side + cardW, d1Bottom)
        val d2 = rect(side, button.b + 8f, side + cardW, button.b + 8f + ViewfinderLayout.D2_H)

        return ViewfinderLayout.Result(land, f, bar, headroom, lensRow, rate, button, column, len, status, d1, d2)
    }

    /**
     * ReviewLayout.arrange with no inset anywhere in it: the same rule, written out
     * without the hole. The arrangement itself was redrawn when Review's buttons were
     * grouped (the header, the picture fitted above the bar), so this is not the rule
     * as it was before insets, as the viewfinder's copy above is; it is what holds the
     * zero-inset case to exactly the arithmetic a phone with no hole should get.
     */
    private fun plainArrange(
        widthDp: Float, heightDp: Float, groups: List<List<ReviewLayout.Button>>, fontScale: Float = 1f,
    ): ReviewLayout.Arrangement {
        val L = ReviewLayout
        if (widthDp <= heightDp || widthDp <= 0f) {
            val f = L.groups(widthDp - 2 * L.BAR_SIDE_PAD_DP, groups, fontScale)
            val lines = f.rows.size.coerceAtLeast(1)
            fun least(thumbDp: Float) =
                L.HEADER_DP + L.BAR_PAD_DP + L.stripDp(thumbDp) + f.heightDp(L.ROW_H_DP + L.TRANSPORT_EXTRA_DP, L.ROW_H_DP)
            val want = widthDp * 3f / 4f
            val big = heightDp - least(L.THUMB_H_DP) >= want
            val thumbH = if (big) L.THUMB_H_DP else L.SIDE_THUMB_H_DP
            val rowH = (L.ROW_H_DP + (heightDp - least(thumbH) - want) / lines).coerceIn(L.ROW_H_DP, L.ROW_MAX_H_DP)
            val transportH = rowH + L.TRANSPORT_EXTRA_DP
            val window = minOf(f.heightDp(transportH, rowH),
                (heightDp - L.HEADER_DP - L.BAR_PAD_DP - L.stripDp(thumbH) - L.PICTURE_MIN_DP).coerceAtLeast(L.ROW_H_DP))
            val bar = L.BAR_PAD_DP + L.stripDp(thumbH) + window
            return ReviewLayout.Arrangement(false, widthDp, bar, widthDp, (heightDp - L.HEADER_DP - bar).coerceAtLeast(0f),
                f, rowH, transportH, if (big) L.THUMB_W_DP else L.SIDE_THUMB_W_DP, thumbH, L.HEADER_DP, window)
        }
        val half = widthDp / 2f
        val wanted = groups.count { it.isNotEmpty() }
        var column = (widthDp * L.SIDE_SHARE).coerceIn(L.SIDE_MIN_DP, L.SIDE_MAX_DP).coerceAtMost(half)
        var f = L.groups(column - 2 * L.BAR_SIDE_PAD_DP, groups, fontScale)
        while (column < half && (f.rows.size > wanted || f.textSp < L.SIDE_TEXT_SP)) {
            column = (column + 8f).coerceAtMost(half)
            f = L.groups(column - 2 * L.BAR_SIDE_PAD_DP, groups, fontScale)
        }
        val lines = f.rows.size.coerceAtLeast(1)
        val fixed = L.BAR_PAD_DP + L.HEADER_DP + L.GAP_DP + L.stripDp(L.SIDE_THUMB_H_DP)
        val window = (heightDp - fixed).coerceAtLeast(L.ROW_H_DP)
        val rowH = (L.ROW_H_DP + (window - f.heightDp(L.ROW_H_DP + L.TRANSPORT_EXTRA_DP, L.ROW_H_DP)) / lines)
            .coerceIn(L.ROW_H_DP, L.ROW_MAX_H_DP)
        val transportH = rowH + L.TRANSPORT_EXTRA_DP
        return ReviewLayout.Arrangement(true, column, fixed + f.heightDp(transportH, rowH), widthDp - column, heightDp,
            f, rowH, transportH, L.SIDE_THUMB_W_DP, L.SIDE_THUMB_H_DP, 0f, window)
    }
}
