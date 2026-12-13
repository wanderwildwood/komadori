package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Review's buttons on the 320x533 Kompakt, to the pixel and to what each button holds.
 *
 * Written after the uitest failed there with "row: no button is clipped or off the
 * screen  Timing". The arrangement's sums were right (ReviewLayoutTest); what cut
 * Timing off was the line it sat in. A horizontal LinearLayout lines its children up
 * by their words' baseline unless told not to, and Timing, whose name has the film's
 * rate under it, is two lines where its neighbours are one, so its baseline is higher:
 * the line moved it down about 8dp to make the baselines meet and grew past the 48dp
 * it was given, and the button window cut Timing's foot off. That is the framework's
 * behaviour and cannot run here, so the check for it reads the source (below, with a
 * control that it catches the revision that failed). Everything else here runs the
 * code the screen uses: where each icon goes, and whether the lines fit their window
 * in whole pixels as the views are sized.
 */
class ReviewFitTest {

    private val transport = listOf(
        ReviewLayout.Button("Prev"),
        ReviewLayout.Button("Play", ReviewControls.PLAY_EXTRA_DP, ReviewControls.PLAY_STRETCH),
        ReviewLayout.Button("Next"))
    private val frame = listOf("Reshoot", "Insert", "Move", "Delete").map { ReviewLayout.Button(it) }
    private val film = listOf("Timing", "Frames", "Export", "More").map { ReviewLayout.Button(it) }
    private val groups = listOf(transport, frame, film)
    private val all = groups.flatten()

    /** Timing's second line, as Review shows it. */
    private val rate = "12 fps"

    /** The text size a button is drawn at, as ReviewControls.arrange sets it. */
    private fun sp(a: ReviewLayout.Arrangement, index: Int): Float {
        val g = if (index < 3) 0 else 1
        return (a.fit.textSp + (if (index == 1) 2f else if (g == 0) 0f else -1f)).coerceAtLeast(ReviewLayout.MIN_SP)
    }

    /** The words of button [index]: width of the widest line and height of them all, in dp. */
    private fun words(a: ReviewLayout.Arrangement, index: Int, fontScale: Float): Pair<Float, Float> {
        val size = sp(a, index) * fontScale
        val name = all[index].label
        val nameW = name.length * ReviewLayout.EM * size
        val nameH = ReviewLayout.LINE_EM * size
        if (name != "Timing") return nameW to nameH
        val sub = ReviewButtons.SUB_SP * fontScale
        return maxOf(nameW, rate.length * ReviewLayout.EM * sub) to nameH + ReviewLayout.LINE_EM * sub
    }

    private fun cells(a: ReviewLayout.Arrangement) = a.fit.rows.flatMapIndexed { r, row ->
        val h = if (a.fit.groupOf[r] == 0) a.transportHeightDp else a.rowHeightDp
        row.map { Triple(it.index, it.widthDp, h) }
    }

    /** What does not fit inside its button, icon and words together, for one arrangement. */
    private fun overflows(a: ReviewLayout.Arrangement, fontScale: Float): List<String> = cells(a).mapNotNull { (i, w, h) ->
        val (tw, th) = words(a, i, fontScale)
        val fit = ReviewLayout.iconFit(w, h, tw, th)
        val edge = 2 * ReviewLayout.ICON_EDGE_DP
        val (needW, needH) = when (fit.at) {
            ReviewLayout.IconAt.OVER -> maxOf(tw, fit.sizeDp) + edge to fit.sizeDp + ReviewLayout.ICON_GAP_OVER_DP + th + edge
            ReviewLayout.IconAt.BESIDE -> fit.sizeDp + ReviewLayout.ICON_GAP_BESIDE_DP + tw + edge to maxOf(fit.sizeDp, th) + edge
            ReviewLayout.IconAt.NONE -> 0f to 0f
        }
        if (needW > w + 0.01f || needH > h + 0.01f)
            "${all[i].label} (${fit.at}): needs ${needW}x${needH}dp in ${w}x${h}dp" else null
    }

    @Test fun `on the Kompakt every Review button carries its icon, and Timing's goes beside its two lines`() {
        val a = ReviewLayout.arrange(320f, 533f, groups)
        val placed = cells(a).associate { (i, w, h) ->
            val (tw, th) = words(a, i, 1f)
            all[i].label to ReviewLayout.iconFit(w, h, tw, th)
        }
        assertEquals(all.map { it.label }.toSet(), placed.keys)
        val notOver = placed.filterValues { it.at != ReviewLayout.IconAt.OVER }.mapValues { it.value.at }
        assertEquals(mapOf("Timing" to ReviewLayout.IconAt.BESIDE), notOver)
        assertTrue("an icon smaller than the set's: $placed", placed.values.all { it.sizeDp >= ReviewLayout.ICON_MIN_DP })
        assertEquals(emptyList<String>(), overflows(a, 1f))
    }

    @Test fun `with an icon a button's words and icon stay inside it, on every screen and text size`() {
        val screens = listOf(320f to 533f, 533f to 320f, 360f to 640f, 411f to 891f, 640f to 360f, 891f to 411f)
        for ((w, h) in screens) for (scale in listOf(1f, 1.15f, 1.3f, 1.5f)) {
            val a = ReviewLayout.arrange(w, h, groups, scale)
            assertEquals("${w}x$h at $scale", emptyList<String>(), overflows(a, scale))
        }
    }

    @Test fun `stacked, Timing's icon over its name and rate would not fit a 48dp button`() {
        // The reason Timing's icon goes beside its words: over them it needs 59dp.
        val (_, th) = ReviewLayout.LINE_EM * 13f to ReviewLayout.LINE_EM * (13f + ReviewButtons.SUB_SP)
        val stacked = ReviewLayout.ICON_DP + ReviewLayout.ICON_GAP_OVER_DP + th
        assertTrue("$stacked", stacked > ReviewLayout.ROW_H_DP)
        assertEquals(ReviewLayout.IconAt.BESIDE, ReviewLayout.iconFit(74f, 48f, 6 * ReviewLayout.EM * 13f, th).at)
    }

    @Test fun `the icon gives way before the words do`() {
        // Too small for any icon: the words alone.
        assertEquals(ReviewLayout.IconAt.NONE, ReviewLayout.iconFit(40f, 30f, 36f, 19f).at)
        // Short of the full icon over the words: a smaller one, down to the least.
        val squeezed = ReviewLayout.iconFit(60f, 42f, 30f, 19f)
        assertEquals(ReviewLayout.IconAt.OVER, squeezed.at)
        assertTrue("${squeezed.sizeDp}", squeezed.sizeDp in ReviewLayout.ICON_MIN_DP..ReviewLayout.ICON_DP)
        // Room to spare: the set's size, over the words.
        assertEquals(ReviewLayout.IconFit(ReviewLayout.IconAt.OVER, ReviewLayout.ICON_DP),
            ReviewLayout.iconFit(80f, 56f, 30f, 19f))
    }

    /**
     * The lines as ReviewControls lays them out, in whole pixels the way its dp() rounds
     * (down), against the window CaptureActivity.arrangeReview leaves them (the bar less
     * its padding and the strip, each rounded down too). Upright, where the buttons do
     * not scroll on any of these screens.
     */
    @Test fun `upright the lines fit their window to the pixel at the densities phones use`() {
        fun px(v: Float, d: Float) = (v * d).toInt()
        val screens = listOf(320f to 533f, 360f to 640f, 393f to 852f, 411f to 891f)
        for ((w, h) in screens) for (d in listOf(1.5f, 2f, 2.625f, 2.75f, 3f, 3.5f)) {
            val a = ReviewLayout.arrange(w, h, groups)
            if (a.scrolls) continue
            var content = 0
            var group = 0
            a.fit.rows.indices.forEach { r ->
                val g = a.fit.groupOf[r]
                if (g != group) { group = g; content += px(ReviewLayout.GROUP_LABEL_DP, d) }
                content += px(ReviewLayout.GAP_DP, d) + px(if (g == 0) a.transportHeightDp else a.rowHeightDp, d)
            }
            val window = px(a.barHeightDp, d) - 2 * (6 * d).toInt() - px(ReviewLayout.stripDp(a.thumbHeightDp), d)
            assertTrue("${w}x$h at $d: lines take ${content}px of a ${window}px window", content <= window)
        }
        assertTrue(!ReviewLayout.arrange(320f, 533f, groups).scrolls)
    }

    // ------------------------------------------------------------ the baseline

    private fun source(name: String): String {
        for (base in listOf("src/main/java/com/wanderwildwood/komadori", "app/src/main/java/com/wanderwildwood/komadori")) {
            val f = File(base, name)
            if (f.isFile) return f.readText()
        }
        error("no $name")
    }

    /**
     * The view [ReviewButtons.make] builds, read from its source, and whether it opts
     * out of baseline alignment (a getBaseline that answers -1, which LinearLayout reads
     * as "do not align me"). Null when the view cannot be found at all.
     */
    private fun buttonOptsOut(text: String): Boolean? {
        val made = Regex("""fun make\([\s\S]*?\):\s*TextView\s*=\s*(\w+)\(ctx\)""").find(text)?.groupValues?.get(1)
            ?: return null
        if (made == "TextView") return false
        val cls = Regex("""class\s+$made\s*\([^)]*\)\s*:\s*TextView\(ctx\)\s*\{([\s\S]*?)\n    \}""").find(text)
            ?: return null
        return Regex("""override\s+fun\s+getBaseline\(\)\s*:\s*Int\s*=\s*-1""").containsMatchIn(cls.groupValues[1])
    }

    @Test fun `every Review button opts out of baseline alignment, so a two-line Timing keeps to its line`() {
        assertEquals(true, buttonOptsOut(source("ReviewButtons.kt")))
        // And the lines say so themselves, where the arrangement builds them.
        assertTrue(Regex("""val line = LinearLayout\(ctx\)\.apply \{[^}]*isBaselineAligned = false""")
            .containsMatchIn(source("ReviewControls.kt")))
    }

    @Test fun `the baseline check catches the revision that cut Timing off`() {
        // ReviewButtons.make as it was at 794c751, reduced to the line that matters.
        val then = """
            fun make(
                ctx: Context, label: String, icon: Int? = null, look: Look = Look.PLAIN,
                iconOnly: Boolean = false, says: String? = null, onClick: () -> Unit,
            ): TextView = TextView(ctx).apply {
                gravity = Gravity.CENTER
            }
        """.trimIndent()
        assertEquals(false, buttonOptsOut(then))
    }
}
