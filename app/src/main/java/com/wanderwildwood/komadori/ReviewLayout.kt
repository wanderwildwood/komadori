package com.wanderwildwood.komadori

/**
 * How Review's buttons are fitted to the width they have, in dp, as a pure function
 * so it can be tested off the phone (ReviewLayoutTest), the way BarSizing and
 * ViewfinderLayout are.
 *
 * The rule, in order:
 *  1. If every button fits on one line, with the text no smaller than [ONE_LINE_SP],
 *     they share one line. That is the phone on its side, where height is scarce.
 *  2. Otherwise each group gets a line of its own (transport above, actions below),
 *     and the text shrinks, no further than [MIN_SP], until the widest group fits.
 *  3. A group that still does not fit at [MIN_SP] wraps onto another line.
 *
 * Every line is then stretched to the full width, so nothing can run off the edge
 * and the buttons do not move when a label changes (Play and Pause are sized for the
 * longer word by the caller). A group that wraps is shared out evenly over its lines.
 *
 * Widths are estimated from the label's length, on the generous side, and scaled by
 * the system font scale, so the rule holds for someone who has their text set large.
 *
 * Where the bar itself goes is [arrange]. Upright, it lies along the bottom, over the
 * foot of the picture, as it always has. On its side the screen is short, and a bar
 * along the bottom hid three quarters of the frame being reviewed (measured at
 * 533x320dp: strip, label and two lines of buttons from y=78 to y=314 of 320). So
 * there the bar is a column down the right-hand side, about two fifths of the width,
 * with the buttons stacked in it by [stack], and the picture is fitted into what is
 * left rather than lying full-screen underneath: none of it is covered. A menu
 * opened in the column lists one entry to a line at the column's full width, in a
 * scrolling part that ends above its Close button.
 */
object ReviewLayout {

    const val BASE_SP = 14f
    const val MIN_SP = 11f

    /** How far the text may shrink to keep everything on one line before it is split in two. */
    const val ONE_LINE_SP = 12.5f

    /** Between two buttons on a line, and between two lines. */
    const val GAP_DP = 6f

    /** Either side of a label, inside its button. */
    const val PAD_DP = 8f

    /** A button's height: a fingertip, with the phone on a rig. */
    const val ROW_H_DP = 48f

    /** An average glyph's width as a share of the text size, rounded up. */
    const val EM = 0.58f

    /** The filmstrip with its marker, the label line, and the bar's own padding. */
    const val STRIP_DP = 106f
    const val LABEL_LINE_DP = 40f
    const val BAR_PAD_DP = 12f

    /**
     * One button to place: its label, any width it wants beyond its label (how Play is
     * kept the widest even on a line with nothing to spare), and how big a share of a
     * line's spare width it takes.
     */
    data class Button(val label: String, val extraDp: Float = 0f, val stretch: Float = 1f)

    /** One placed button: which one (an index into all the buttons, in order) and how wide. */
    data class Cell(val index: Int, val widthDp: Float)

    data class Fit(val rows: List<List<Cell>>, val textSp: Float) {
        /** The height the button lines take, gaps included. */
        val heightDp: Float get() = rows.size * ROW_H_DP + (rows.size - 1).coerceAtLeast(0) * GAP_DP
    }

    /** The width a button needs at [sp], padding included. */
    fun need(b: Button, sp: Float, fontScale: Float): Float =
        b.label.length * EM * sp * fontScale + 2 * PAD_DP + b.extraDp

    private fun lineNeed(line: List<Button>, sp: Float, fontScale: Float): Float =
        line.sumOf { need(it, sp, fontScale).toDouble() }.toFloat() +
            (line.size - 1).coerceAtLeast(0) * GAP_DP

    /**
     * @param widthDp the width the lines may take
     * @param groups the buttons, group by group; a group stays together on a line
     *   whenever it can
     */
    fun fit(widthDp: Float, groups: List<List<Button>>, fontScale: Float = 1f): Fit {
        val scale = fontScale.coerceAtLeast(0.5f)
        val all = groups.flatten()
        if (all.isEmpty() || widthDp <= 0f) return Fit(emptyList(), BASE_SP)

        // One line for everything, if it fits without the text going below ONE_LINE_SP.
        var sp = BASE_SP
        while (sp > ONE_LINE_SP && lineNeed(all, sp, scale) > widthDp) sp -= 0.5f
        if (lineNeed(all, sp, scale) <= widthDp)
            return Fit(listOf(spread(all.indices.toList(), all, sp, scale, widthDp)), sp)

        // The largest size, in half steps, at which every group fits a line of its own.
        sp = BASE_SP
        while (sp > MIN_SP && groups.any { lineNeed(it, sp, scale) > widthDp }) sp -= 0.5f
        sp = sp.coerceAtLeast(MIN_SP)

        val rows = mutableListOf<List<Cell>>()
        var first = 0
        for (g in groups) {
            val indices = (first until first + g.size).toList()
            first += g.size
            if (g.isEmpty()) continue
            for (line in wrap(indices, all, sp, scale, widthDp))
                rows.add(spread(line, all, sp, scale, widthDp))
        }
        return Fit(rows, sp)
    }

    /**
     * A group that does not fit one line, split over as few lines as it takes.
     *
     * Counted greedily, then shared out evenly, so five buttons that need two lines
     * come out three and two rather than four and one stretched across the screen.
     * The even split is kept only when each of its lines fits; otherwise the greedy
     * one stands, which fits by construction.
     */
    private fun wrap(indices: List<Int>, all: List<Button>, sp: Float, scale: Float, width: Float): List<List<Int>> {
        val greedy = mutableListOf<MutableList<Int>>()
        var used = 0f
        for (i in indices) {
            val w = need(all[i], sp, scale)
            val line = greedy.lastOrNull()
            if (line == null || used + GAP_DP + w > width) { greedy.add(mutableListOf(i)); used = w }
            else { line.add(i); used += GAP_DP + w }
        }
        if (greedy.size < 2) return greedy
        val per = (indices.size + greedy.size - 1) / greedy.size
        val even = indices.chunked(per)
        val fits = even.size == greedy.size &&
            even.all { line -> lineNeed(line.map { all[it] }, sp, scale) <= width }
        return if (fits) even else greedy
    }

    /** One line, stretched to [width]: each button's need plus its share of what is spare. */
    private fun spread(line: List<Int>, all: List<Button>, sp: Float, scale: Float, width: Float): List<Cell> {
        val needs = line.map { need(all[it], sp, scale) }
        val gaps = (line.size - 1).coerceAtLeast(0) * GAP_DP
        val spare = width - gaps - needs.sum()
        val shares = line.map { all[it].stretch.coerceAtLeast(0f) }
        val total = shares.sum().takeIf { it > 0f } ?: 1f
        return line.mapIndexed { k, i ->
            // A single button wider than the whole line is cut to the line: the text
            // may clip, but the button cannot leave the screen.
            Cell(i, (needs[k] + spare * shares[k] / total).coerceAtMost(width).coerceAtLeast(0f))
        }
    }

    /** The whole review bar's height with these button lines under the strip. */
    fun barHeightDp(fit: Fit): Float = BAR_PAD_DP + STRIP_DP + LABEL_LINE_DP + GAP_DP + fit.heightDp

    // ------------------------------------------------------- where the bar goes

    /** The side column's share of the screen's width, and the limits on it. */
    const val SIDE_SHARE = 0.40f
    const val SIDE_MIN_DP = 200f
    const val SIDE_MAX_DP = 340f

    /** The bar's padding either side of what is in it. */
    const val BAR_SIDE_PAD_DP = 10f

    /** A strip thumbnail under the picture, and the smaller one the side column uses so that more than one shows. */
    const val THUMB_W_DP = 120f
    const val THUMB_H_DP = 90f
    const val SIDE_THUMB_W_DP = 80f
    const val SIDE_THUMB_H_DP = 60f

    /** How much taller the selected thumbnail stands. */
    const val PROUD_DP = 12f

    /** The least a button's height may be squeezed to, when a short screen has many lines to hold. */
    const val ROW_MIN_H_DP = 40f

    /** The status line as a one-line caption under the picture, beside a side column. */
    const val CAPTION_DP = 28f

    /** A menu opened in the bar (More, Move, Range): an entry's text, its padding, and one line of it. */
    const val MENU_SP = 15f
    const val MENU_PAD_H_DP = 16f
    const val MENU_PAD_V_DP = 13f
    const val MENU_LINE_DP = 20f

    /** A panel's title and its Close button, above and below the part that scrolls. */
    const val PANEL_TITLE_DP = 28f
    const val PANEL_CLOSE_DP = 48f

    /** The height of a panel's scrolling part under the picture, where the bar grows to hold it. */
    const val PANEL_SCROLL_DP = 150f

    /** Where Review's bar is on a screen, and what that leaves the picture. */
    data class Arrangement(
        /** A column down the right-hand side, rather than a bar along the bottom. */
        val side: Boolean,
        /** The bar's width: the column's, or the whole screen's. */
        val barWidthDp: Float,
        /** What the bar's contents take from top to bottom. */
        val barHeightDp: Float,
        /**
         * The room the picture is fitted into. Beside a column it is what is left of
         * the width; under a bottom bar it is the whole screen, and the bar lies over
         * the picture's foot.
         */
        val pictureWidthDp: Float,
        val pictureHeightDp: Float,
        val fit: Fit,
        val rowHeightDp: Float,
        val thumbWidthDp: Float,
        val thumbHeightDp: Float,
        /**
         * The camera hole's safe insets this was arranged around. The bar's contents
         * keep clear of them (the caller pads the bar by them on the sides it touches);
         * the picture does not, and fills the band the hole is in.
         */
        val inset: SafeInset = SafeInset.ZERO,
    ) {
        /**
         * How many entries of an in-bar menu share a line: two under the picture, as
         * always, and one in the side column. Two to a line in a 190dp column gave
         * each entry about 97dp, and "Range: copy, cut, paste, move…" lost its second
         * half and "Restore original exposure" its last word.
         */
        val menuColumns: Int get() = if (side) 1 else 2

        /** The width one menu entry has. In the column that is the column's whole inner width. */
        val menuCellWidthDp: Float get() =
            (barWidthDp - 2 * BAR_SIDE_PAD_DP - (if (side) 0f else inset.l + inset.r)) / menuColumns

        /** How many lines an entry may wrap to before it is cut. */
        val menuMaxLines: Int get() = if (side) 3 else 2

        /**
         * The height of a panel's scrolling part. Fixed under the picture. In the
         * column it is what is left between the Timing link and the Close button, so
         * the list ends above Close and Close is always on screen.
         */
        val panelScrollDp: Float
            get() = if (!side) PANEL_SCROLL_DP else
                (pictureHeightDp - inset.t - inset.b - BAR_PAD_DP - SIDE_THUMB_H_DP - PROUD_DP -
                    LABEL_LINE_DP - PANEL_TITLE_DP - PANEL_CLOSE_DP).coerceAtLeast(0f)

        /**
         * The share of a picture's height left uncovered, for a picture [aspect] wide
         * to one high, fitted into its room and centered there.
         *
         * Under a bottom bar it is the bar that lies over the picture's foot. Beside a
         * column the bar covers nothing; what lies along the foot of the picture's
         * room is the status line, one line as a caption ([CAPTION_DP]), which only
         * reaches a picture tall enough to fill the room's height.
         */
        fun uncovered(aspect: Float): Float {
            if (aspect <= 0f || pictureHeightDp <= 0f || pictureWidthDp <= 0f) return 1f
            val h = minOf(pictureHeightDp, pictureWidthDp / aspect)
            if (h <= 0f) return 1f
            val top = (pictureHeightDp - h) / 2f
            val coverTop = pictureHeightDp - inset.b - (if (side) CAPTION_DP else barHeightDp)
            val covered = (top + h - maxOf(top, coverTop)).coerceIn(0f, h)
            return 1f - covered / h
        }
    }

    /** The lines a menu entry needs in a cell [cellWidthDp] wide, before any limit on them. */
    fun menuLines(label: String, cellWidthDp: Float, fontScale: Float = 1f): Int {
        val room = cellWidthDp - 2 * MENU_PAD_H_DP
        if (room <= 0f) return 1
        val text = label.length * EM * MENU_SP * fontScale.coerceAtLeast(0.5f)
        return kotlin.math.ceil((text / room).toDouble()).toInt().coerceAtLeast(1)
    }

    /**
     * The height a menu of [labels] takes in [a]: line by line, each as tall as its
     * tallest entry. Taller than [Arrangement.panelScrollDp] means the menu scrolls.
     */
    fun menuHeightDp(labels: List<String>, a: Arrangement, fontScale: Float = 1f): Float =
        labels.chunked(a.menuColumns).sumOf { line ->
            val lines = line.maxOf { menuLines(it, a.menuCellWidthDp, fontScale) }.coerceAtMost(a.menuMaxLines)
            (2 * MENU_PAD_V_DP + lines * MENU_LINE_DP * fontScale.coerceAtLeast(0.5f)).toDouble()
        }.toFloat()

    /**
     * Buttons stacked in a narrow column: as few lines as the width allows, and then
     * the largest text at which that many lines still hold them.
     *
     * Not [fit]'s rule, which shrinks the text all the way before it wraps anything.
     * That is right under the picture, where a second line costs the picture height;
     * in a column the lines are free until the screen's height runs out, so wrapping
     * comes first and the text stays as large as the wrapped lines allow.
     */
    fun stack(widthDp: Float, groups: List<List<Button>>, fontScale: Float = 1f): Fit {
        val scale = fontScale.coerceAtLeast(0.5f)
        val all = groups.flatten()
        if (all.isEmpty() || widthDp <= 0f) return Fit(emptyList(), BASE_SP)
        fun lines(sp: Float): List<List<Int>> {
            val out = mutableListOf<List<Int>>()
            var first = 0
            for (g in groups) {
                val indices = (first until first + g.size).toList()
                first += g.size
                if (g.isNotEmpty()) out.addAll(wrap(indices, all, sp, scale, widthDp))
            }
            return out
        }
        val least = lines(MIN_SP).size
        var sp = BASE_SP
        while (sp > MIN_SP && lines(sp).size > least) sp -= 0.5f
        sp = sp.coerceAtLeast(MIN_SP)
        return Fit(lines(sp).map { spread(it, all, sp, scale, widthDp) }, sp)
    }

    /**
     * Where the bar goes on a screen [widthDp] by [heightDp].
     *
     * Wider than tall: a column on the right, [SIDE_SHARE] of the width (held between
     * [SIDE_MIN_DP] and [SIDE_MAX_DP], and never more than half), holding the strip
     * with smaller thumbnails, the Timing link, and the buttons stacked. The picture
     * has the rest of the width and all of the height. If the stacked lines would run
     * past the bottom of a short screen, the buttons first give up height, down to
     * [ROW_MIN_H_DP]; if that is not enough (large system text on a small screen) the
     * column widens, a little at a time and never past half, until the lines fit.
     *
     * Otherwise: the bar along the bottom at the full width, by [fit], as before.
     *
     * With a camera hole ([inset]) everything is measured in what the hole leaves:
     * the lines under the picture are fitted to the width between the insets, and the
     * column is sized from the clear width and stacked into the clear height, and
     * stands clear of a hole on the right (the caller pads it by [Arrangement.inset]).
     * The picture is not held clear: under a bottom bar it still has the whole screen,
     * and beside a column it has everything up to the column, the band of a hole on
     * the left included. Which way round the screen is goes by the whole screen.
     *
     * @param bottom the buttons, grouped for a bar along the bottom
     * @param side the same buttons, grouped (and ordered) for a column; cells index
     *   into this list flattened when the result is a column
     */
    fun arrange(
        widthDp: Float, heightDp: Float,
        bottom: List<List<Button>>, side: List<List<Button>>, fontScale: Float = 1f,
        inset: SafeInset = SafeInset.ZERO,
    ): Arrangement {
        val clearW = widthDp - inset.l - inset.r
        val clearH = heightDp - inset.t - inset.b
        if (widthDp <= heightDp || widthDp <= 0f) {
            val f = fit(clearW - 2 * BAR_SIDE_PAD_DP, bottom, fontScale)
            return Arrangement(false, widthDp, barHeightDp(f), widthDp, heightDp, f,
                ROW_H_DP, THUMB_W_DP, THUMB_H_DP, inset)
        }
        val half = clearW / 2f
        var column = (clearW * SIDE_SHARE).coerceIn(SIDE_MIN_DP, SIDE_MAX_DP).coerceAtMost(half)
        val fixed = BAR_PAD_DP + SIDE_THUMB_H_DP + PROUD_DP + LABEL_LINE_DP
        var f = stack(column - 2 * BAR_SIDE_PAD_DP, side, fontScale)
        while (column < half && fixed + f.rows.size * (ROW_MIN_H_DP + GAP_DP) > clearH) {
            column = (column + 8f).coerceAtMost(half)
            f = stack(column - 2 * BAR_SIDE_PAD_DP, side, fontScale)
        }
        val rows = f.rows.size.coerceAtLeast(1)
        val rowH = ((clearH - fixed) / rows - GAP_DP).coerceIn(ROW_MIN_H_DP, ROW_H_DP)
        return Arrangement(true, column, fixed + rows * (rowH + GAP_DP), widthDp - column - inset.r, heightDp, f,
            rowH, SIDE_THUMB_W_DP, SIDE_THUMB_H_DP, inset)
    }
}
