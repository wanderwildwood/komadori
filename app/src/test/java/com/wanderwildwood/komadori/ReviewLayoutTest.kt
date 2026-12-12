package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewLayoutTest {

    private val transport = listOf(
        ReviewLayout.Button("Prev"),
        ReviewLayout.Button("Pause", ReviewControls.PLAY_EXTRA_DP, ReviewControls.PLAY_STRETCH),
        ReviewLayout.Button("Next"),
        ReviewLayout.Button("Export"))
    private val actions = listOf("Delete", "Move", "Reshoot", "Insert", "More").map { ReviewLayout.Button(it) }
    private val groups = listOf(transport, actions)
    private val labels = groups.flatten()

    /** The bar is the screen's width less 10dp of padding either side. */
    private fun inner(screenW: Float) = screenW - 20f

    private fun fit(screenW: Float, fontScale: Float = 1f) =
        ReviewLayout.fit(inner(screenW), groups, fontScale)

    /** What "without clipping" means, for one fit on one width. */
    private fun problems(f: ReviewLayout.Fit, width: Float, fontScale: Float): List<String> {
        val out = mutableListOf<String>()
        val seen = f.rows.flatten().map { it.index }
        if (seen.sorted() != labels.indices.toList()) out += "buttons shown: $seen"
        for (row in f.rows) {
            val used = row.sumOf { it.widthDp.toDouble() }.toFloat() + (row.size - 1) * ReviewLayout.GAP_DP
            if (used > width + 0.01f) out += "a line is ${used}dp wide in ${width}dp"
            for (c in row) {
                val need = ReviewLayout.need(labels[c.index], f.textSp, fontScale)
                if (c.widthDp + 0.01f < need) out += "'${labels[c.index].label}' has ${c.widthDp}dp, needs $need"
            }
        }
        if (f.textSp < ReviewLayout.MIN_SP) out += "text at ${f.textSp}sp"
        return out
    }

    @Test fun `upright on 360x600 the transport and the actions take a line each, unclipped`() {
        val f = fit(360f)
        assertEquals(2, f.rows.size)
        assertEquals(listOf(0, 1, 2, 3), f.rows[0].map { it.index })
        assertEquals(listOf(4, 5, 6, 7, 8), f.rows[1].map { it.index })
        assertEquals(ReviewLayout.BASE_SP, f.textSp, 0f)
        assertEquals(emptyList<String>(), problems(f, inner(360f), 1f))
    }

    @Test fun `a bar 600dp wide along the bottom has everything on one line, unclipped`() {
        val f = fit(600f)
        assertEquals(1, f.rows.size)
        assertEquals(labels.indices.toList(), f.rows[0].map { it.index })
        // Nine buttons in 580dp: the text gives up half a point before a second
        // line takes the picture's height, and no further than the one-line floor.
        assertTrue("${f.textSp}", f.textSp >= ReviewLayout.ONE_LINE_SP)
        assertTrue(f.rows[0].all { it.widthDp >= 47f })
        assertEquals(emptyList<String>(), problems(f, inner(600f), 1f))
    }

    @Test fun `every line is exactly as wide as the bar`() {
        for (w in listOf(360f, 411f, 600f, 891f)) for (row in fit(w).rows) {
            val used = row.sumOf { it.widthDp.toDouble() }.toFloat() + (row.size - 1) * ReviewLayout.GAP_DP
            assertEquals("$w", inner(w), used, 0.05f)
        }
    }

    @Test fun `upright the bar along the bottom takes under half the screen`() {
        // 360x600: two lines of buttons under the strip.
        assertTrue(ReviewLayout.barHeightDp(fit(360f)) <= 600f * 0.5f)
    }

    @Test fun `Play is the widest button on its line`() {
        for (w in listOf(360f, 600f)) {
            val row = fit(w).rows.first { r -> r.any { it.index == 1 } }
            val play = row.first { it.index == 1 }.widthDp
            assertTrue("$w", row.all { it.index == 1 || it.widthDp < play })
        }
    }

    @Test fun `large system text shrinks the labels before anything is cut`() {
        for (scale in listOf(1.15f, 1.3f, 1.5f)) for (w in listOf(360f, 600f)) {
            val f = fit(w, scale)
            assertEquals("$w at x$scale", emptyList<String>(), problems(f, inner(w), scale))
        }
        assertTrue(fit(360f, 1.5f).textSp < ReviewLayout.BASE_SP)
    }

    @Test fun `a screen too narrow for a line wraps it rather than run off the edge`() {
        val f = fit(240f, 1.3f)
        assertTrue(f.rows.size >= 3)
        assertEquals(ReviewLayout.MIN_SP, f.textSp, 0f)
        assertEquals(emptyList<String>(), problems(f, inner(240f), 1.3f))
    }

    @Test fun `the two lines keep their own buttons when the screen is in between`() {
        // Too narrow for one line, wide enough for two at full size.
        val f = fit(480f)
        assertEquals(2, f.rows.size)
        assertEquals(ReviewLayout.BASE_SP, f.textSp, 0f)
    }

    @Test fun `the clipping check can fail`() {
        // A line laid out for 600dp does not fit 360dp, and the check says so.
        val wide = fit(600f)
        assertTrue(problems(wide, inner(360f), 1f).isNotEmpty())
        // And a label given less than it needs is caught on its own.
        val starved = ReviewLayout.Fit(listOf(listOf(ReviewLayout.Cell(6, 20f))), ReviewLayout.BASE_SP)
        assertTrue(problems(starved, 340f, 1f).any { it.contains("Reshoot") })
    }

    @Test fun `no labels, or no width, is no lines rather than a crash`() {
        assertTrue(ReviewLayout.fit(340f, emptyList()).rows.isEmpty())
        assertTrue(ReviewLayout.fit(0f, groups).rows.isEmpty())
        assertTrue(ReviewLayout.stack(193f, emptyList()).rows.isEmpty())
        assertTrue(ReviewLayout.stack(0f, sideGroups).rows.isEmpty())
    }

    // ------------------------------------------------------------ where the bar goes
    //
    // On its side the phone is short. The bar along the bottom covered three quarters
    // of the frame being reviewed at 533x320, so there it is a column on the right and
    // the picture is fitted beside it.

    /** The same nine buttons as the side column orders them: Export last. */
    private val sideGroups = listOf(transport.take(3), actions + transport.drop(3))
    private val sideLabels = sideGroups.flatten()

    private fun arrange(w: Float, h: Float, fontScale: Float = 1f) =
        ReviewLayout.arrange(w, h, groups, sideGroups, fontScale)

    private val landscape = listOf(533f to 320f, 600f to 360f, 891f to 411f)

    /** A frame off this camera, and one shot with the phone upright. */
    private val shapes = listOf(4f / 3f, 3f / 4f, 16f / 9f)

    /** What "the column holds its buttons" means for one arrangement. */
    private fun columnProblems(a: ReviewLayout.Arrangement, fontScale: Float): List<String> {
        val out = mutableListOf<String>()
        val inner = a.barWidthDp - 2 * ReviewLayout.BAR_SIDE_PAD_DP
        val seen = a.fit.rows.flatten().map { it.index }
        if (seen.sorted() != sideLabels.indices.toList()) out += "buttons shown: $seen"
        for (row in a.fit.rows) {
            val used = row.sumOf { it.widthDp.toDouble() }.toFloat() + (row.size - 1) * ReviewLayout.GAP_DP
            if (used > inner + 0.05f) out += "a line is ${used}dp wide in ${inner}dp"
            for (c in row) {
                val need = ReviewLayout.need(sideLabels[c.index], a.fit.textSp, fontScale)
                if (c.widthDp + 0.01f < need) out += "'${sideLabels[c.index].label}' has ${c.widthDp}dp, needs $need"
            }
        }
        if (a.fit.textSp < ReviewLayout.MIN_SP) out += "text at ${a.fit.textSp}sp"
        if (a.rowHeightDp < ReviewLayout.ROW_MIN_H_DP) out += "buttons ${a.rowHeightDp}dp high"
        if (a.barHeightDp > a.pictureHeightDp + 0.05f) out += "the column needs ${a.barHeightDp}dp of ${a.pictureHeightDp}dp"
        return out
    }

    @Test fun `on its side the bar is a column on the right, about two fifths of the width`() {
        for ((w, h) in landscape) {
            val a = arrange(w, h)
            assertTrue("${w}x$h", a.side)
            assertTrue("${w}x$h: column ${a.barWidthDp}", a.barWidthDp / w in 0.36f..0.42f)
            // The picture has everything the column does not, and the whole height.
            assertEquals("${w}x$h", w - a.barWidthDp, a.pictureWidthDp, 0.01f)
            assertEquals("${w}x$h", h, a.pictureHeightDp, 0.01f)
        }
        assertEquals(533f * 0.4f, arrange(533f, 320f).barWidthDp, 0.01f)
        assertEquals(240f, arrange(600f, 360f).barWidthDp, 0.01f)
        assertEquals(ReviewLayout.SIDE_MAX_DP, arrange(891f, 411f).barWidthDp, 0.01f)
    }

    @Test fun `beside the column the bar covers none of the picture, and the caption at most a sliver`() {
        // The bar is not over the picture at all. The one-line status caption lies
        // along the foot of the picture's room, and reaches only a picture tall enough
        // to fill that room's height.
        for ((w, h) in landscape) for (shape in shapes) {
            val clear = arrange(w, h).uncovered(shape)
            assertTrue("${w}x$h, $shape: $clear", clear >= 0.9f)
        }
        // A frame off this camera at 533x320 sits wholly above the caption.
        assertEquals(1f, arrange(533f, 320f).uncovered(4f / 3f), 0f)
        // One shot upright fills the height, and the caption crosses its foot.
        val tall = arrange(533f, 320f).uncovered(3f / 4f)
        assertEquals(1f - ReviewLayout.CAPTION_DP / 320f, tall, 0.001f)
    }

    @Test fun `the bar it replaces left a quarter of the picture, and this check says so`() {
        // The arrangement that was measured on the 533x320 emulator: the bar along the
        // bottom, over a full-screen picture.
        val f = ReviewLayout.fit(533f - 20f, groups)
        val old = ReviewLayout.Arrangement(false, 533f, ReviewLayout.barHeightDp(f), 533f, 320f, f,
            ReviewLayout.ROW_H_DP, ReviewLayout.THUMB_W_DP, ReviewLayout.THUMB_H_DP)
        assertEquals(2, f.rows.size)
        assertTrue("${old.uncovered(4f / 3f)}", old.uncovered(4f / 3f) < 0.3f)
        assertTrue(arrange(533f, 320f).uncovered(4f / 3f) >= 0.6f)
    }

    @Test fun `the column stacks the nine buttons three to a line, unclipped, inside the screen's height`() {
        for ((w, h) in landscape) {
            val a = arrange(w, h)
            assertEquals("${w}x$h", emptyList<String>(), columnProblems(a, 1f))
            assertEquals("${w}x$h", listOf(listOf(0, 1, 2), listOf(3, 4, 5), listOf(6, 7, 8)),
                a.fit.rows.map { r -> r.map { it.index } })
            assertEquals("${w}x$h", ReviewLayout.ROW_H_DP, a.rowHeightDp, 0f)
            // Prev, Play, Next keep a line to themselves, with Play the widest on it.
            val play = a.fit.rows[0].first { it.index == 1 }.widthDp
            assertTrue("${w}x$h", a.fit.rows[0].all { it.index == 1 || it.widthDp < play })
            // Export is last, after More: not beside Next, where it would start Delete's line.
            assertEquals("Export", sideLabels[a.fit.rows.last().last().index].label)
        }
        // The text stays as large as three lines allow, rather than shrinking first.
        assertEquals(13.5f, arrange(533f, 320f).fit.textSp, 0f)
        assertEquals(ReviewLayout.BASE_SP, arrange(600f, 360f).fit.textSp, 0f)
        assertEquals(ReviewLayout.BASE_SP, arrange(891f, 411f).fit.textSp, 0f)
    }

    @Test fun `every line in the column is exactly as wide as the column`() {
        for ((w, h) in landscape) {
            val a = arrange(w, h)
            for (row in a.fit.rows) {
                val used = row.sumOf { it.widthDp.toDouble() }.toFloat() + (row.size - 1) * ReviewLayout.GAP_DP
                assertEquals("${w}x$h", a.barWidthDp - 20f, used, 0.05f)
            }
        }
    }

    @Test fun `the column's strip uses the smaller thumbnail, so more than one frame shows`() {
        for ((w, h) in landscape) {
            val a = arrange(w, h)
            assertEquals(ReviewLayout.SIDE_THUMB_W_DP, a.thumbWidthDp, 0f)
            assertEquals(ReviewLayout.SIDE_THUMB_H_DP, a.thumbHeightDp, 0f)
            // The selected frame whole, and most of one either side of it.
            assertTrue("${w}x$h", (a.barWidthDp - 20f) / (a.thumbWidthDp + 4f) >= 2.2f)
        }
        assertEquals(ReviewLayout.THUMB_W_DP, arrange(360f, 600f).thumbWidthDp, 0f)
    }

    @Test fun `large system text takes more lines, then lower buttons, then a wider column`() {
        for (scale in listOf(1.15f, 1.3f, 1.5f)) for ((w, h) in landscape) {
            val a = arrange(w, h, scale)
            assertEquals("${w}x$h at x$scale", emptyList<String>(), columnProblems(a, scale))
            assertTrue("${w}x$h at x$scale", a.barWidthDp <= w / 2f + 0.01f)
            assertTrue("${w}x$h at x$scale", a.uncovered(4f / 3f) >= 0.9f)
        }
        // 533x320 at x1.3: a fourth line, and the buttons give up a little height for it.
        val four = arrange(533f, 320f, 1.3f)
        assertEquals(4, four.fit.rows.size)
        assertTrue(four.rowHeightDp < ReviewLayout.ROW_H_DP && four.rowHeightDp >= ReviewLayout.ROW_MIN_H_DP)
        assertEquals(533f * 0.4f, four.barWidthDp, 0.01f)
        // At x1.5 that is not enough, so the column takes a little more than two fifths.
        val wider = arrange(533f, 320f, 1.5f)
        assertTrue("${wider.barWidthDp}", wider.barWidthDp > 533f * 0.4f && wider.barWidthDp <= 533f / 2f)
    }

    @Test fun `the corner labels keep off the column and off each other`() {
        // The close mark: 44dp, 12dp in from the left. The film's length, "24fps · 0.2s"
        // or longer, ends 12dp short of the picture's right edge, which is the column's left.
        val closeRight = 12f + 44f
        for (text in listOf("24fps · 0.2s", "30fps · 1234.5s")) for (scale in listOf(1f, 1.3f)) {
            val width = text.length * ReviewLayout.EM * 13f * scale + 16f
            for ((w, h) in landscape) {
                val a = arrange(w, h, scale)
                val right = a.pictureWidthDp - 12f
                assertTrue("${w}x$h: the length runs under the column", right <= w - a.barWidthDp)
                assertTrue("${w}x$h: '$text' reaches the close mark", right - width >= closeRight + 8f)
            }
        }
    }

    // ------------------------------------------------------------ menus in the bar

    /** More, as it reads on screen. */
    private val more = listOf("Undo delete", "Range: copy, cut, paste, move…", "Match exposure to neighbors",
        "Restore original exposure", "Check drift across the film", "Flicker report",
        "Check for camera movement", "Dope sheet", "Edit this title card…", "Adjust picture…",
        "Picture only (tap it to come back)")
    private val moveMenu = listOf("Move earlier", "Move later", "Move to… (frame number)")

    @Test fun `in the column at 533x320 every More entry has the column's full width, and the list scrolls`() {
        val a = arrange(533f, 320f)
        assertEquals(1, a.menuColumns)
        // The whole inner width of the column, not half of it.
        assertEquals(a.barWidthDp - 20f, a.menuCellWidthDp, 0.01f)
        assertEquals(533f * 0.4f - 20f, a.menuCellWidthDp, 0.01f)
        // Every entry is whole in the lines it is allowed: nothing is cut.
        for (label in more + moveMenu) {
            val lines = ReviewLayout.menuLines(label, a.menuCellWidthDp)
            assertTrue("'$label' needs $lines lines", lines <= 2 && lines <= a.menuMaxLines)
        }
        // The list is longer than its window, so it scrolls; and the window is what is
        // left above Close, which therefore stays on the screen with the title.
        val window = a.panelScrollDp
        assertTrue("$window", ReviewLayout.menuHeightDp(more, a) > window)
        assertTrue("$window", window >= 2 * (2 * ReviewLayout.MENU_PAD_V_DP + ReviewLayout.MENU_LINE_DP))
        val column = ReviewLayout.BAR_PAD_DP + ReviewLayout.SIDE_THUMB_H_DP + ReviewLayout.PROUD_DP +
            ReviewLayout.LABEL_LINE_DP + ReviewLayout.PANEL_TITLE_DP + window + ReviewLayout.PANEL_CLOSE_DP
        assertEquals(320f, column, 0.01f)
    }

    @Test fun `the two-up grid in that column is what cut the entries, and this check says so`() {
        val a = arrange(533f, 320f)
        val half = a.menuCellWidthDp / 2f
        assertTrue(ReviewLayout.menuLines("Range: copy, cut, paste, move…", half) > 2)
        assertTrue(ReviewLayout.menuLines("Restore original exposure", half) > 2)
        assertTrue(ReviewLayout.menuLines("Check for camera movement", half) > 2)
    }

    @Test fun `every column on its side lists one entry to a line, with large text too`() {
        for (scale in listOf(1f, 1.3f)) for ((w, h) in landscape) {
            val a = arrange(w, h, scale)
            assertEquals(1, a.menuColumns)
            assertEquals(a.barWidthDp - 20f, a.menuCellWidthDp, 0.01f)
            for (label in more + moveMenu)
                assertTrue("${w}x$h x$scale: '$label'",
                    ReviewLayout.menuLines(label, a.menuCellWidthDp, scale) <= a.menuMaxLines)
            assertTrue("${w}x$h x$scale", a.panelScrollDp > 0f)
            assertTrue("${w}x$h x$scale", ReviewLayout.menuHeightDp(more, a, scale) > a.panelScrollDp)
        }
    }

    @Test fun `under the picture the menu keeps its two-up grid and its fixed window`() {
        val a = arrange(360f, 600f)
        assertEquals(2, a.menuColumns)
        assertEquals(2, a.menuMaxLines)
        assertEquals(170f, a.menuCellWidthDp, 0.01f)
        assertEquals(ReviewLayout.PANEL_SCROLL_DP, a.panelScrollDp, 0f)
        // Eleven entries are six lines of two, the last with one.
        assertTrue(ReviewLayout.menuHeightDp(more, a) >= 6 * (2 * ReviewLayout.MENU_PAD_V_DP + ReviewLayout.MENU_LINE_DP))
    }

    @Test fun `upright on 360x600 nothing has changed`() {
        val a = arrange(360f, 600f)
        assertFalse(a.side)
        assertEquals(360f, a.barWidthDp, 0f)
        assertEquals(360f, a.pictureWidthDp, 0f)
        assertEquals(600f, a.pictureHeightDp, 0f)
        // The same fit the bar had before there was a side column, cell for cell.
        assertEquals(fit(360f), a.fit)
        assertEquals(ReviewLayout.barHeightDp(fit(360f)), a.barHeightDp, 0f)
        assertEquals(ReviewLayout.ROW_H_DP, a.rowHeightDp, 0f)
        assertEquals(ReviewLayout.THUMB_H_DP, a.thumbHeightDp, 0f)
        assertEquals(listOf(listOf(0, 1, 2, 3), listOf(4, 5, 6, 7, 8)), a.fit.rows.map { r -> r.map { it.index } })
        // And a frame off this camera keeps most of its height clear of the bar.
        assertTrue("${a.uncovered(4f / 3f)}", a.uncovered(4f / 3f) >= 0.6f)
    }

    @Test fun `a square screen, and any taller one, keeps the bar along the bottom`() {
        assertFalse(arrange(400f, 400f).side)
        assertFalse(arrange(800f, 1280f).side)
        assertTrue(arrange(401f, 400f).side)
    }

    @Test fun `a column stacks before it shrinks, where the bottom bar shrinks before it wraps`() {
        val inner = 533f * 0.4f - 20f
        val stacked = ReviewLayout.stack(inner, sideGroups)
        val fitted = ReviewLayout.fit(inner, sideGroups)
        assertEquals(3, stacked.rows.size)
        assertEquals(3, fitted.rows.size)
        assertEquals(13.5f, stacked.textSp, 0f)
        assertEquals(ReviewLayout.MIN_SP, fitted.textSp, 0f)
    }

    @Test fun `no size is the bottom bar with no lines, not a crash`() {
        val a = arrange(0f, 0f)
        assertFalse(a.side)
        assertTrue(a.fit.rows.isEmpty())
        assertEquals(1f, a.uncovered(4f / 3f), 0f)
    }
}
