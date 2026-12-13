package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Where Review's buttons go, and what that leaves the picture: the transport on a line
 * of its own, the frame's group and the film's group under it, each on its line and
 * each button a fingertip high; beside the picture on a screen on its side, under it on
 * an upright one, with the header's line over the column or over the picture.
 */
class ReviewLayoutTest {

    private val transport = listOf(
        ReviewLayout.Button("Prev"),
        ReviewLayout.Button("Play", ReviewControls.PLAY_EXTRA_DP, ReviewControls.PLAY_STRETCH),
        ReviewLayout.Button("Next"))
    private val frame = listOf("Reshoot", "Insert", "Move", "Delete").map { ReviewLayout.Button(it) }
    private val film = listOf("Timing", "Frames", "Export", "More").map { ReviewLayout.Button(it) }
    private val groups = listOf(transport, frame, film)
    private val labels = groups.flatten()

    /** The bar is the screen's width less 10dp of padding either side. */
    private fun inner(screenW: Float) = screenW - 20f

    private fun fit(screenW: Float, fontScale: Float = 1f) =
        ReviewLayout.groups(inner(screenW), groups, fontScale)

    private fun indices(f: ReviewLayout.Fit) = f.rows.map { r -> r.map { it.index } }

    /** What "without clipping" means, for one fit on one width. */
    private fun problems(f: ReviewLayout.Fit, width: Float, fontScale: Float): List<String> {
        val out = mutableListOf<String>()
        val seen = f.rows.flatten().map { it.index }
        if (seen != labels.indices.toList()) out += "buttons shown: $seen"
        if (f.groupOf.size != f.rows.size) out += "${f.rows.size} lines, ${f.groupOf.size} groups named"
        f.rows.forEachIndexed { r, row ->
            val used = row.sumOf { it.widthDp.toDouble() }.toFloat() + (row.size - 1) * ReviewLayout.GAP_DP
            if (used > width + 0.01f) out += "a line is ${used}dp wide in ${width}dp"
            for (c in row) {
                val need = ReviewLayout.need(labels[c.index], f.textSp, fontScale)
                if (c.widthDp + 0.01f < need) out += "'${labels[c.index].label}' has ${c.widthDp}dp, needs $need"
                // A line holds one group's buttons and no other's.
                val group = when (c.index) { in 0..2 -> 0; in 3..6 -> 1; else -> 2 }
                if (f.groupOf.getOrNull(r) != group)
                    out += "'${labels[c.index].label}' is on a line of group ${f.groupOf.getOrNull(r)}"
            }
        }
        if (f.textSp < ReviewLayout.MIN_SP) out += "text at ${f.textSp}sp"
        return out
    }

    // ------------------------------------------------------------ the lines

    @Test fun `the transport, the frame's group and the film's group take a line each, unclipped`() {
        // The Kompakt's width, and the two phones measured.
        for (w in listOf(320f, 360f, 411f)) {
            val f = fit(w)
            assertEquals("$w", listOf(listOf(0, 1, 2), listOf(3, 4, 5, 6), listOf(7, 8, 9, 10)), indices(f))
            assertEquals("$w", listOf(0, 1, 2), f.groupOf)
            assertEquals("$w", ReviewLayout.BASE_SP, f.textSp, 0f)
            assertEquals("$w", emptyList<String>(), problems(f, inner(w), 1f))
        }
    }

    @Test fun `a wide bar still gives each group its own line, so the groups read as groups`() {
        // Nine buttons fitted one line at 600dp before. Eleven in three groups never
        // share a line however wide the bar is: the grouping is the point.
        val f = fit(600f)
        assertEquals(3, f.rows.size)
        assertEquals(listOf(0, 1, 2), f.groupOf)
        assertEquals(ReviewLayout.BASE_SP, f.textSp, 0f)
        assertEquals(emptyList<String>(), problems(f, inner(600f), 1f))
    }

    @Test fun `every line is exactly as wide as the bar`() {
        for (w in listOf(320f, 360f, 411f, 600f, 891f)) for (row in fit(w).rows) {
            val used = row.sumOf { it.widthDp.toDouble() }.toFloat() + (row.size - 1) * ReviewLayout.GAP_DP
            assertEquals("$w", inner(w), used, 0.05f)
        }
    }

    @Test fun `the lines with their labels take 210dp at the least a finger allows`() {
        // Transport 56, two groups of 48, a gap under each line, a label over each group.
        val f = fit(320f)
        assertEquals(2, f.labelled)
        assertEquals(56f + 6f + 20f + 48f + 6f + 20f + 48f + 6f,
            f.heightDp(ReviewLayout.ROW_H_DP + ReviewLayout.TRANSPORT_EXTRA_DP, ReviewLayout.ROW_H_DP), 0.01f)
        // A group that wraps adds a line and its gap, and no second label.
        val wrapped = fit(320f, 1.5f)
        assertEquals(2, wrapped.labelled)
        assertEquals(210f + 48f + 6f,
            wrapped.heightDp(ReviewLayout.ROW_H_DP + ReviewLayout.TRANSPORT_EXTRA_DP, ReviewLayout.ROW_H_DP), 0.01f)
    }

    @Test fun `Play is the widest button on its line`() {
        for (w in listOf(320f, 360f, 600f)) {
            val row = fit(w).rows.first { r -> r.any { it.index == 1 } }
            val play = row.first { it.index == 1 }.widthDp
            assertTrue("$w", row.all { it.index == 1 || it.widthDp < play })
            assertEquals("$w: the transport is Prev, Play, Next and nothing else", listOf(0, 1, 2), row.map { it.index })
        }
        // On the Kompakt: about twice Prev or Next.
        val kompakt = fit(320f).rows[0]
        assertEquals(143.6f, kompakt[1].widthDp, 0.1f)
        assertEquals(72.2f, kompakt[0].widthDp, 0.1f)
    }

    @Test fun `large system text shrinks the labels before anything is cut`() {
        for (scale in listOf(1.15f, 1.3f, 1.5f)) for (w in listOf(320f, 360f, 600f)) {
            val f = fit(w, scale)
            assertEquals("$w at x$scale", emptyList<String>(), problems(f, inner(w), scale))
        }
        assertEquals(12.5f, fit(320f, 1.3f).textSp, 0f)
        assertEquals(3, fit(320f, 1.3f).rows.size)
    }

    @Test fun `a group too wide for its line wraps evenly rather than run off the edge`() {
        // The Kompakt with the text set to one and a half: the frame's group goes two and two.
        val f = fit(320f, 1.5f)
        assertEquals(listOf(listOf(0, 1, 2), listOf(3, 4), listOf(5, 6), listOf(7, 8, 9, 10)), indices(f))
        assertEquals(listOf(0, 1, 1, 2), f.groupOf)
        assertEquals(ReviewLayout.MIN_SP, f.textSp, 0f)
        assertEquals(emptyList<String>(), problems(f, inner(320f), 1.5f))
        // Narrower still, both groups wrap, and still nothing leaves the screen.
        val narrow = fit(240f, 1.3f)
        assertEquals(5, narrow.rows.size)
        assertEquals(listOf(0, 1, 1, 2, 2), narrow.groupOf)
        assertEquals(emptyList<String>(), problems(narrow, inner(240f), 1.3f))
    }

    @Test fun `the clipping check can fail`() {
        // A line laid out for 600dp does not fit 320dp, and the check says so.
        val wide = fit(600f)
        assertTrue(problems(wide, inner(320f), 1f).isNotEmpty())
        // A label given less than it needs is caught on its own.
        val starved = ReviewLayout.Fit(listOf(listOf(ReviewLayout.Cell(3, 20f))), ReviewLayout.BASE_SP, listOf(1))
        assertTrue(problems(starved, 300f, 1f).any { it.contains("Reshoot") })
        // And so is a button on another group's line.
        val mixed = ReviewLayout.Fit(listOf(listOf(ReviewLayout.Cell(3, 90f), ReviewLayout.Cell(7, 90f))),
            ReviewLayout.BASE_SP, listOf(1))
        assertTrue(problems(mixed, 300f, 1f).any { it.contains("'Timing' is on a line of group 1") })
    }

    @Test fun `no labels, or no width, is no lines rather than a crash`() {
        assertTrue(ReviewLayout.groups(340f, emptyList()).rows.isEmpty())
        assertTrue(ReviewLayout.groups(0f, groups).rows.isEmpty())
        assertEquals(0f, ReviewLayout.groups(0f, groups).heightDp(56f, 48f), 0f)
    }

    // ------------------------------------------------------------ where it all goes

    private fun arrange(w: Float, h: Float, fontScale: Float = 1f) =
        ReviewLayout.arrange(w, h, groups, fontScale)

    /** Screens on their side: a short one, the mock's, and a phone measured. */
    private val landscape = listOf(640f to 360f, 844f to 390f, 891f to 411f)

    /** Upright: the Kompakt, a small phone, a phone measured, the mock's. */
    private val upright = listOf(320f to 533f, 360f to 640f, 411f to 891f, 390f to 844f)

    /** A frame off this camera, one shot with the phone upright, and a wide one. */
    private val shapes = listOf(4f / 3f, 3f / 4f, 16f / 9f)

    /** What "the bar holds its buttons" means for one arrangement. */
    private fun barProblems(a: ReviewLayout.Arrangement, fontScale: Float): List<String> {
        val out = mutableListOf<String>()
        val inner = a.barWidthDp - 2 * ReviewLayout.BAR_SIDE_PAD_DP
        out += problems(a.fit, inner, fontScale)
        if (a.rowHeightDp < ReviewLayout.ROW_H_DP) out += "buttons ${a.rowHeightDp}dp high"
        if (a.transportHeightDp < a.rowHeightDp) out += "the transport is the lower line"
        return out
    }

    @Test fun `on its side everything but the picture is a column on the right, never more than half`() {
        for ((w, h) in landscape) {
            val a = arrange(w, h)
            assertTrue("${w}x$h", a.side)
            assertTrue("${w}x$h: column ${a.barWidthDp}", a.barWidthDp <= w / 2f + 0.01f)
            // The picture has everything the column does not, and the whole height.
            assertEquals("${w}x$h", w - a.barWidthDp, a.pictureWidthDp, 0.01f)
            assertEquals("${w}x$h", h, a.pictureHeightDp, 0.01f)
            // The header is the column's own top line, so none of the picture's height goes to it.
            assertEquals("${w}x$h", 0f, a.headerDp, 0f)
        }
        assertEquals(640f * ReviewLayout.SIDE_SHARE, arrange(640f, 360f).barWidthDp, 0.01f)
        assertEquals(844f * ReviewLayout.SIDE_SHARE, arrange(844f, 390f).barWidthDp, 0.01f)
        assertEquals(ReviewLayout.SIDE_MAX_DP, arrange(891f, 411f).barWidthDp, 0.01f)
        // The mock's picture is 456 of 844 wide.
        assertEquals(456f, arrange(844f, 390f).pictureWidthDp, 0.5f)
    }

    @Test fun `the column holds the header, the strip and the three lines inside the screen's height`() {
        for ((w, h) in landscape) {
            val a = arrange(w, h)
            assertEquals("${w}x$h", emptyList<String>(), barProblems(a, 1f))
            assertEquals("${w}x$h", listOf(listOf(0, 1, 2), listOf(3, 4, 5, 6), listOf(7, 8, 9, 10)), indices(a.fit))
            assertFalse("${w}x$h", a.scrolls)
            assertTrue("${w}x$h: ${a.barHeightDp}", a.barHeightDp <= h + 0.01f)
            assertEquals("${w}x$h", ReviewLayout.BASE_SP, a.fit.textSp, 0f)
        }
        // The buttons take what height is spare, a third each, up to 64dp.
        assertEquals(48f + 8f / 3f, arrange(640f, 360f).rowHeightDp, 0.01f)
        assertEquals(48f + 38f / 3f, arrange(844f, 390f).rowHeightDp, 0.01f)
        assertEquals(ReviewLayout.ROW_MAX_H_DP, arrange(891f, 411f).rowHeightDp, 0f)
        assertEquals(ReviewLayout.ROW_MAX_H_DP + ReviewLayout.TRANSPORT_EXTRA_DP, arrange(891f, 411f).transportHeightDp, 0f)
    }

    @Test fun `upright the header is along the top, the bar along the bottom, and the picture between them`() {
        for ((w, h) in upright) {
            val a = arrange(w, h)
            assertFalse("${w}x$h", a.side)
            assertEquals("${w}x$h", w, a.barWidthDp, 0f)
            assertEquals("${w}x$h", w, a.pictureWidthDp, 0f)
            assertEquals("${w}x$h", ReviewLayout.HEADER_DP, a.headerDp, 0f)
            // Header, picture, bar: the whole height, and no two of them share any of it.
            assertEquals("${w}x$h", h, a.headerDp + a.pictureHeightDp + a.barHeightDp, 0.01f)
            assertEquals("${w}x$h", emptyList<String>(), barProblems(a, 1f))
            assertFalse("${w}x$h", a.scrolls)
        }
    }

    @Test fun `upright the picture has its four to three room before the buttons grow`() {
        // 360x640: the room is exactly a frame off this camera at full width, and the
        // buttons have what is over.
        val phone = arrange(360f, 640f)
        assertEquals(360f * 3f / 4f, phone.pictureHeightDp, 0.01f)
        assertEquals(56f, phone.rowHeightDp, 0.01f)
        // The mock's 390x844: the buttons are at their tallest and the picture has the rest.
        val tall = arrange(390f, 844f)
        assertEquals(ReviewLayout.ROW_MAX_H_DP, tall.rowHeightDp, 0f)
        assertTrue("${tall.pictureHeightDp}", tall.pictureHeightDp >= 390f * 3f / 4f)
        // The Kompakt is too short for both: the buttons stay a fingertip high, the
        // strip takes the smaller thumbnails, and the picture has what is left.
        val kompakt = arrange(320f, 533f)
        assertEquals(ReviewLayout.ROW_H_DP, kompakt.rowHeightDp, 0f)
        assertEquals(ReviewLayout.ROW_H_DP + ReviewLayout.TRANSPORT_EXTRA_DP, kompakt.transportHeightDp, 0f)
        assertEquals(187f, kompakt.pictureHeightDp, 0.01f)
        assertEquals(298f, kompakt.barHeightDp, 0.01f)
    }

    @Test fun `nothing lies over the picture but the caption along its foot`() {
        // Beside the column the caption reaches only a picture tall enough to fill the height.
        for ((w, h) in landscape) for (shape in shapes) {
            val clear = arrange(w, h).uncovered(shape)
            assertTrue("${w}x$h, $shape: $clear", clear >= 0.9f)
        }
        assertEquals(1f, arrange(844f, 390f).uncovered(16f / 9f), 0f)
        assertEquals(1f - ReviewLayout.CAPTION_DP / 390f, arrange(844f, 390f).uncovered(3f / 4f), 0.001f)
        // Upright on a tall phone a frame off this camera sits wholly above it.
        assertEquals(1f, arrange(390f, 844f).uncovered(4f / 3f), 0f)
        // On the Kompakt the frame fills its room's height, and the caption crosses its foot.
        assertEquals(1f - ReviewLayout.CAPTION_DP / 187f, arrange(320f, 533f).uncovered(4f / 3f), 0.001f)
        for ((w, h) in upright) assertTrue("${w}x$h", arrange(w, h).uncovered(4f / 3f) >= 0.8f)
    }

    @Test fun `a room too short loses its picture to the caption, and this check says so`() {
        // The check is of the room the arrangement leaves: squeeze the room, and it fails.
        val squeezed = arrange(360f, 640f).copy(pictureHeightDp = 2 * ReviewLayout.CAPTION_DP)
        assertEquals(0.5f, squeezed.uncovered(4f / 3f), 0.001f)
        assertTrue(arrange(360f, 640f).uncovered(4f / 3f) >= 0.8f)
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

    @Test fun `the strip uses the smaller thumbnail wherever the larger would cost the picture its room`() {
        for ((w, h) in landscape) {
            val a = arrange(w, h)
            assertEquals(ReviewLayout.SIDE_THUMB_W_DP, a.thumbWidthDp, 0f)
            assertEquals(ReviewLayout.SIDE_THUMB_H_DP, a.thumbHeightDp, 0f)
            // The selected frame whole, and most of one either side of it.
            assertTrue("${w}x$h", (a.barWidthDp - 20f) / (a.thumbWidthDp + 4f) >= 2.2f)
        }
        // Upright: the larger one only where a four to three picture still has its room.
        assertEquals(ReviewLayout.THUMB_W_DP, arrange(390f, 844f).thumbWidthDp, 0f)
        assertEquals(ReviewLayout.THUMB_H_DP, arrange(411f, 891f).thumbHeightDp, 0f)
        assertEquals(ReviewLayout.SIDE_THUMB_H_DP, arrange(360f, 640f).thumbHeightDp, 0f)
        assertEquals(ReviewLayout.SIDE_THUMB_W_DP, arrange(320f, 533f).thumbWidthDp, 0f)
        assertEquals(76f, ReviewLayout.stripDp(ReviewLayout.SIDE_THUMB_H_DP), 0f)
    }

    @Test fun `large system text widens the column before its words go small, and never past half`() {
        for (scale in listOf(1.15f, 1.3f, 1.5f)) for ((w, h) in landscape) {
            val a = arrange(w, h, scale)
            assertEquals("${w}x$h at x$scale", emptyList<String>(), barProblems(a, scale))
            assertTrue("${w}x$h at x$scale", a.barWidthDp <= w / 2f + 0.01f)
            assertTrue("${w}x$h at x$scale", a.uncovered(4f / 3f) >= 0.9f)
        }
        // 640x360 at x1.3: the column goes from 46% to half, and the words stay above 12sp.
        val wider = arrange(640f, 360f, 1.3f)
        assertEquals(320f, wider.barWidthDp, 0.01f)
        assertEquals(12.5f, wider.fit.textSp, 0f)
        assertEquals(3, wider.fit.rows.size)
        // At x1.5 half is not enough: a group wraps, and the lines scroll in their window.
        val wrapped = arrange(640f, 360f, 1.5f)
        assertEquals(4, wrapped.fit.rows.size)
        assertTrue(wrapped.scrolls)
        assertEquals(ReviewLayout.ROW_H_DP, wrapped.rowHeightDp, 0f)
    }

    @Test fun `a screen too short scrolls its buttons rather than shrink them under a fingertip`() {
        // 533x320 on its side: the column is half the width, and the three lines need
        // 210dp where 178 are left under the header and the strip.
        val side = arrange(533f, 320f)
        assertTrue(side.side)
        assertEquals(533f / 2f, side.barWidthDp, 0.01f)
        assertTrue(side.scrolls)
        assertEquals(178f, side.groupsWindowDp, 0.01f)
        assertEquals(210f, side.groupsHeightDp, 0.01f)
        assertEquals(ReviewLayout.ROW_H_DP, side.rowHeightDp, 0f)
        // Upright and short: the picture is never left less than its least.
        val squat = arrange(320f, 400f)
        assertFalse(squat.side)
        assertTrue(squat.scrolls)
        assertEquals(ReviewLayout.PICTURE_MIN_DP, squat.pictureHeightDp, 0.01f)
        assertEquals(ReviewLayout.ROW_H_DP, squat.rowHeightDp, 0f)
        // The screens the app is used on do not scroll.
        for ((w, h) in upright + landscape) assertFalse("${w}x$h", arrange(w, h).scrolls)
    }

    @Test fun `the header's line has room for Close, a name, Undo and Redo`() {
        // Close and the two words are buttons 48dp high; "Undo" and "Redo" at 13sp with
        // 10dp either side, 4dp between things, 6dp at each end of the line.
        fun word(scale: Float) = 4 * ReviewLayout.EM * 13f * scale + 20f
        for (scale in listOf(1f, 1.3f)) for ((w, h) in landscape + upright + listOf(533f to 320f)) {
            val a = arrange(w, h, scale)
            val line = (if (a.side) a.barWidthDp else w) - 12f
            val name = line - ReviewControls.HEADER_BUTTON_DP - 3 * 4f - 2 * word(scale)
            assertTrue("${w}x$h at x$scale: $name for the name", name >= 72f)
        }
        assertTrue(ReviewControls.HEADER_BUTTON_DP <= ReviewLayout.HEADER_DP)
    }

    // ------------------------------------------------------------ menus in the bar

    /** More, as it reads on screen. */
    private val more = listOf("Hold…", "Copy frame 12", "Cut frame 12", "Paste (nothing copied yet)",
        "Adjust picture…", "Edit this title card…", "Flicker report", "Dope sheet",
        "Range: copy, cut, paste, move…", "Match exposure to neighbors", "Restore original exposure",
        "Check drift across the film", "Check for camera movement", "Picture only (tap it to come back)")
    private val moveMenu = listOf("Move earlier", "Move later", "Move to… (frame number)")

    @Test fun `a panel is exactly as tall as the buttons it stands in for`() {
        for ((w, h) in upright + landscape) {
            val a = arrange(w, h)
            assertEquals("${w}x$h", a.groupsWindowDp, a.panelDp, 0f)
            assertEquals("${w}x$h", a.panelDp - ReviewLayout.PANEL_TITLE_DP - ReviewLayout.PANEL_CLOSE_DP,
                a.panelScrollDp, 0.01f)
            // Room for two entries at least between the title and Close.
            assertTrue("${w}x$h: ${a.panelScrollDp}",
                a.panelScrollDp >= 2 * (2 * ReviewLayout.MENU_PAD_V_DP + ReviewLayout.MENU_LINE_DP))
        }
        assertEquals(134f, arrange(320f, 533f).panelScrollDp, 0.01f)
    }

    @Test fun `in the column every More entry has the column's full width, and the list scrolls`() {
        for (scale in listOf(1f, 1.3f)) for ((w, h) in landscape) {
            val a = arrange(w, h, scale)
            assertEquals(1, a.menuColumns)
            // The whole inner width of the column, not half of it.
            assertEquals(a.barWidthDp - 20f, a.menuCellWidthDp, 0.01f)
            // Every entry is whole in the lines it is allowed: nothing is cut.
            for (label in more + moveMenu)
                assertTrue("${w}x$h x$scale: '$label'",
                    ReviewLayout.menuLines(label, a.menuCellWidthDp, scale) <= a.menuMaxLines)
            assertTrue("${w}x$h x$scale", a.panelScrollDp > 0f)
            // Fourteen entries are longer than any window here, so the list scrolls
            // and says "more below"; Close stays on the screen under it.
            assertTrue("${w}x$h x$scale", ReviewLayout.menuHeightDp(more, a, scale) > a.panelScrollDp)
        }
    }

    @Test fun `a two-up grid in that column would cut the entries, and this check says so`() {
        val a = arrange(640f, 360f)
        val half = a.menuCellWidthDp / 2f
        assertTrue(ReviewLayout.menuLines("Range: copy, cut, paste, move…", half) > 2)
        assertTrue(ReviewLayout.menuLines("Picture only (tap it to come back)", half) > 2)
        assertTrue(ReviewLayout.menuLines("Check for camera movement", half) > 2)
    }

    @Test fun `under the picture the menu keeps its two-up grid`() {
        val a = arrange(360f, 640f)
        assertEquals(2, a.menuColumns)
        assertEquals(2, a.menuMaxLines)
        assertEquals(170f, a.menuCellWidthDp, 0.01f)
        // Fourteen entries are seven lines of two.
        assertTrue(ReviewLayout.menuHeightDp(more, a) >= 7 * (2 * ReviewLayout.MENU_PAD_V_DP + ReviewLayout.MENU_LINE_DP))
        assertTrue(ReviewLayout.menuHeightDp(more, a) > a.panelScrollDp)
    }

    @Test fun `a square screen, and any taller one, keeps the bar along the bottom`() {
        assertFalse(arrange(400f, 400f).side)
        assertFalse(arrange(800f, 1280f).side)
        assertTrue(arrange(401f, 400f).side)
    }

    @Test fun `no size is the bottom bar with no lines, not a crash`() {
        val a = arrange(0f, 0f)
        assertFalse(a.side)
        assertTrue(a.fit.rows.isEmpty())
        assertEquals(1f, a.uncovered(4f / 3f), 0f)
        assertEquals(0f, a.pictureHeightDp, 0f)
    }
}
