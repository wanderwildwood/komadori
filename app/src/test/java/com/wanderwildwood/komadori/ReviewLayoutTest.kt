package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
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

    @Test fun `on its side on 600x360 everything shares one line, unclipped`() {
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

    @Test fun `the bar leaves most of a short screen to the picture`() {
        // 600x360: one line of buttons under the strip, and the picture keeps the rest.
        assertTrue(ReviewLayout.barHeightDp(fit(600f)) <= 360f * 0.62f)
        // 360x600: two lines, and still under half the screen.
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
    }
}
