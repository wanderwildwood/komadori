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
}
