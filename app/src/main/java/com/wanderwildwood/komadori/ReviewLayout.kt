package com.wanderwildwood.komadori

/**
 * How Review is laid out on a screen, in dp, as a pure function so it can be tested
 * off the phone (ReviewLayoutTest), the way BarSizing and ViewfinderLayout are.
 *
 * Review's buttons come in groups, and a group keeps a line to itself: the transport
 * (Prev, Play, Next), large, with Play the widest; then the labelled groups, "Frame 12"
 * (what is done to the frame on screen) and "Film" (what is done to all of it). They
 * were nine buttons of one size on two or three lines, which read as a clump: nothing
 * said which of them moved through the film, which changed a frame and which opened a
 * page. [groups] fits them:
 *
 *  1. Each group gets a line, and the text shrinks, no further than [MIN_SP], until
 *     the widest group fits its line.
 *  2. A group that still does not fit at [MIN_SP] wraps onto another line.
 *
 * Every line is stretched to the full width, so nothing can run off the edge and the
 * buttons do not move when a label changes (Play and Stop are sized for the longer
 * word by the caller). A group that wraps is shared out evenly over its lines.
 *
 * Widths are estimated from the label's length, on the generous side, and scaled by
 * the system font scale, so the rule holds for someone who has their text set large.
 *
 * Where it all goes is [arrange]. On its side the screen is short, so everything but
 * the picture is a column down the right-hand side, a little under half the width:
 * Close, the film's name, Undo and Redo at its top, the strip under them, the groups
 * under that. The picture has the rest, and none of it is covered. Upright, the same
 * things are stacked: the header along the top, the picture fitted under it, and the
 * strip and the groups in a bar along the bottom. The picture used to lie full-screen
 * under that bar, which was two lines of buttons then; with three lines and two
 * labels it would have lost its lower half, so it is fitted into the room between
 * the header and the bar instead. A panel opened in place of the buttons (Timing,
 * More, Move) is exactly as tall as they were, so opening one moves nothing.
 */
object ReviewLayout {

    const val BASE_SP = 14f
    const val MIN_SP = 11f

    /** Between two buttons on a line, and between two lines. */
    const val GAP_DP = 6f

    /** Either side of a label, inside its button. */
    const val PAD_DP = 8f

    /** The least a button's height may be: a fingertip, with the phone on a rig. */
    const val ROW_H_DP = 48f

    /** As tall as a button grows where the screen has the room. */
    const val ROW_MAX_H_DP = 64f

    /** The transport line stands this much taller than the others: it is the one used most. */
    const val TRANSPORT_EXTRA_DP = 8f

    /** An average glyph's width as a share of the text size, rounded up. */
    const val EM = 0.58f

    /** The line Close, the film's name, Undo and Redo share. */
    const val HEADER_DP = 48f

    /** A group's label, "Frame 12" or "Film", above its line. */
    const val GROUP_LABEL_DP = 20f

    /** The bar's own padding, top and bottom together. */
    const val BAR_PAD_DP = 12f

    /**
     * One button to place: its label, any width it wants beyond its label (how Play is
     * kept the widest even on a line with nothing to spare), and how big a share of a
     * line's spare width it takes.
     */
    data class Button(val label: String, val extraDp: Float = 0f, val stretch: Float = 1f)

    /** One placed button: which one (an index into all the buttons, in order) and how wide. */
    data class Cell(val index: Int, val widthDp: Float)

    /**
     * The lines of buttons, the text size they share, and which group each line belongs
     * to ([groupOf], one entry a line; group 0 is the transport).
     */
    data class Fit(val rows: List<List<Cell>>, val textSp: Float, val groupOf: List<Int> = emptyList()) {

        /** The groups that have a label above them: every one but the transport. */
        val labelled: Int get() = groupOf.filter { it > 0 }.distinct().size

        /**
         * The height the lines take with their gaps and labels, when a transport line
         * is [transportDp] high and any other [rowDp].
         */
        fun heightDp(transportDp: Float, rowDp: Float): Float =
            rows.indices.sumOf { i ->
                ((if (groupOf.getOrElse(i) { 1 } == 0) transportDp else rowDp) + GAP_DP).toDouble()
            }.toFloat() + labelled * GROUP_LABEL_DP
    }

    // ------------------------------------------------------- an icon on a button

    /** Where a button's icon goes: over its words, before them, or nowhere. */
    enum class IconAt { OVER, BESIDE, NONE }

    /** Where a button's icon goes, and how large it is drawn there. */
    data class IconFit(val at: IconAt, val sizeDp: Float)

    /** An icon over its words, where the button has the height for it. */
    const val ICON_DP = 22f

    /** An icon before its words, where the button is wide but not tall enough to stack them. */
    const val ICON_BESIDE_DP = 18f

    /** No icon is drawn smaller than this: past it the words go alone. */
    const val ICON_MIN_DP = 16f

    const val ICON_GAP_OVER_DP = 2f
    const val ICON_GAP_BESIDE_DP = 4f

    /** The least room between what a button holds and its edge, all round. */
    const val ICON_EDGE_DP = 2f

    /**
     * One line of the app's face, as a share of its size: Zen Kaku Gothic New's ascent
     * and descent come to 1.448 of the em, and the buttons draw with the font padding off.
     */
    const val LINE_EM = 1.45f

    /**
     * Where the icon of a button [widthDp] by [heightDp] goes, beside words that take
     * [textWidthDp] on their widest line and [textHeightDp] from top to bottom
     * ([widthDp] is what is left inside the button's own side padding).
     *
     * Over the words where the height allows, the icon shrinking to [ICON_MIN_DP] before
     * it gives up the place; then before them, where the width allows (Timing's name
     * over its rate is two lines, which with an icon over them would need 59dp of a
     * 48dp button); otherwise none. The words are never what gives way: an icon
     * accompanies a word and does not replace it.
     */
    fun iconFit(widthDp: Float, heightDp: Float, textWidthDp: Float, textHeightDp: Float): IconFit {
        val roomW = widthDp - 2 * ICON_EDGE_DP
        val roomH = heightDp - 2 * ICON_EDGE_DP
        val over = minOf(ICON_DP, roomH - ICON_GAP_OVER_DP - textHeightDp)
        if (over >= ICON_MIN_DP && textWidthDp <= roomW) return IconFit(IconAt.OVER, over)
        val beside = minOf(ICON_BESIDE_DP, roomW - ICON_GAP_BESIDE_DP - textWidthDp, roomH)
        if (beside >= ICON_MIN_DP && textHeightDp <= roomH) return IconFit(IconAt.BESIDE, beside)
        return IconFit(IconAt.NONE, 0f)
    }

    /** The width a button needs at [sp], padding included. */
    fun need(b: Button, sp: Float, fontScale: Float): Float =
        b.label.length * EM * sp * fontScale + 2 * PAD_DP + b.extraDp

    private fun lineNeed(line: List<Button>, sp: Float, fontScale: Float): Float =
        line.sumOf { need(it, sp, fontScale).toDouble() }.toFloat() +
            (line.size - 1).coerceAtLeast(0) * GAP_DP

    /**
     * @param widthDp the width the lines may take
     * @param groups the buttons, group by group, the transport first; a group has a
     *   line to itself and stays on it whenever it can
     */
    fun groups(widthDp: Float, groups: List<List<Button>>, fontScale: Float = 1f): Fit {
        val scale = fontScale.coerceAtLeast(0.5f)
        val all = groups.flatten()
        if (all.isEmpty() || widthDp <= 0f) return Fit(emptyList(), BASE_SP)

        // The largest size, in half steps, at which every group fits a line of its own.
        var sp = BASE_SP
        while (sp > MIN_SP && groups.any { lineNeed(it, sp, scale) > widthDp }) sp -= 0.5f
        sp = sp.coerceAtLeast(MIN_SP)

        val rows = mutableListOf<List<Cell>>()
        val groupOf = mutableListOf<Int>()
        var first = 0
        groups.forEachIndexed { g, group ->
            val indices = (first until first + group.size).toList()
            first += group.size
            if (group.isEmpty()) return@forEachIndexed
            for (line in wrap(indices, all, sp, scale, widthDp)) {
                rows.add(spread(line, all, sp, scale, widthDp))
                groupOf.add(g)
            }
        }
        return Fit(rows, sp, groupOf)
    }

    /**
     * A group that does not fit one line, split over as few lines as it takes.
     *
     * Counted greedily, then shared out evenly, so four buttons that need two lines
     * come out two and two rather than three and one stretched across the screen.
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

    // ------------------------------------------------------- where it all goes

    /** The side column's share of the screen's width, and the limits on it. */
    const val SIDE_SHARE = 0.46f
    const val SIDE_MIN_DP = 240f
    const val SIDE_MAX_DP = 400f

    /** The column widens, up to half the screen, rather than let its words go below this. */
    const val SIDE_TEXT_SP = 13f

    /** The bar's padding either side of what is in it. */
    const val BAR_SIDE_PAD_DP = 10f

    /** A strip thumbnail where there is room for it, and the smaller one where the picture or the column needs the room. */
    const val THUMB_W_DP = 120f
    const val THUMB_H_DP = 90f
    const val SIDE_THUMB_W_DP = 80f
    const val SIDE_THUMB_H_DP = 60f

    /** How much taller the selected thumbnail stands, and the marker's edge round it. */
    const val PROUD_DP = 12f
    const val STRIP_EDGE_DP = 4f

    /** The status line as a one-line caption over the picture's foot. */
    const val CAPTION_DP = 28f

    /** The least room the picture is left, upright, on a screen too short for everything: the buttons scroll instead. */
    const val PICTURE_MIN_DP = 120f

    /** A menu opened in the bar (More, Move, Range): an entry's text, its padding, and one line of it. */
    const val MENU_SP = 15f
    const val MENU_PAD_H_DP = 16f
    const val MENU_PAD_V_DP = 13f
    const val MENU_LINE_DP = 20f

    /** A panel's title and its Close button, above and below the part that scrolls. */
    const val PANEL_TITLE_DP = 28f
    const val PANEL_CLOSE_DP = 48f

    /** The strip's height with a thumbnail [thumbDp] high in it. */
    fun stripDp(thumbDp: Float): Float = thumbDp + PROUD_DP + STRIP_EDGE_DP

    /** Where everything in Review is on a screen, and what that leaves the picture. */
    data class Arrangement(
        /** A column down the right-hand side, rather than a bar along the bottom. */
        val side: Boolean,
        /** The bar's width: the column's, or the whole screen's. */
        val barWidthDp: Float,
        /** What the bar's contents take from top to bottom. */
        val barHeightDp: Float,
        /** The room the picture is fitted into. None of it is under the bar or the header. */
        val pictureWidthDp: Float,
        val pictureHeightDp: Float,
        val fit: Fit,
        /** A button's height on the labelled lines, and on the transport line. */
        val rowHeightDp: Float,
        val transportHeightDp: Float,
        val thumbWidthDp: Float,
        val thumbHeightDp: Float,
        /**
         * What the header takes along the top of the screen, above the picture: its
         * line when the bar is along the bottom, nothing beside a column, which has
         * the header at its own top.
         */
        val headerDp: Float,
        /** The height the buttons have to show themselves in. Less than they need means they scroll. */
        val groupsWindowDp: Float,
        /**
         * The camera hole's safe insets this was arranged around. The bar's contents
         * and the header keep clear of them (the caller pads them on the sides they
         * touch); the picture does not, and fills the band the hole is in.
         */
        val inset: SafeInset = SafeInset.ZERO,
    ) {
        /** What the lines of buttons take, labels and gaps included. */
        val groupsHeightDp: Float get() = fit.heightDp(transportHeightDp, rowHeightDp)

        /** Whether the buttons run past their window, on a screen too short for them. */
        val scrolls: Boolean get() = groupsHeightDp > groupsWindowDp + 0.5f

        /**
         * The height a panel has when it stands in for the buttons. Under the picture
         * it is exactly theirs, so opening one moves neither the strip nor the picture;
         * in the column it is everything under the strip.
         */
        val panelDp: Float get() = groupsWindowDp

        /**
         * How many entries of an in-bar menu share a line: two under the picture, as
         * always, and one in the side column, where two to a line cut "Range: copy,
         * cut, paste, move…" in half.
         */
        val menuColumns: Int get() = if (side) 1 else 2

        /** The width one menu entry has. In the column that is the column's whole inner width. */
        val menuCellWidthDp: Float get() =
            (barWidthDp - 2 * BAR_SIDE_PAD_DP - (if (side) 0f else inset.l + inset.r)) / menuColumns

        /** How many lines an entry may wrap to before it is cut. */
        val menuMaxLines: Int get() = if (side) 3 else 2

        /** The height of a menu's scrolling part: the panel less its title and its Close button. */
        val panelScrollDp: Float
            get() = (panelDp - PANEL_TITLE_DP - PANEL_CLOSE_DP).coerceAtLeast(0f)

        /**
         * The share of a picture's height left uncovered, for a picture [aspect] wide
         * to one high, fitted into its room and centered there.
         *
         * Neither the bar nor the header is over the picture. What lies along the foot
         * of its room is the status line, one line as a caption ([CAPTION_DP]), which
         * only reaches a picture tall enough to fill the room's height.
         */
        fun uncovered(aspect: Float): Float {
            if (aspect <= 0f || pictureHeightDp <= 0f || pictureWidthDp <= 0f) return 1f
            val h = minOf(pictureHeightDp, pictureWidthDp / aspect)
            if (h <= 0f) return 1f
            val top = (pictureHeightDp - h) / 2f
            val coverTop = pictureHeightDp - (if (side) inset.b else 0f) - CAPTION_DP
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
     * Where everything goes on a screen [widthDp] by [heightDp].
     *
     * Wider than tall: a column on the right, [SIDE_SHARE] of the width (held between
     * [SIDE_MIN_DP] and [SIDE_MAX_DP], and never more than half), holding the header,
     * the strip with the smaller thumbnails, and the groups. The picture has the rest
     * of the width and all of the height. A column whose words would go below
     * [SIDE_TEXT_SP], or in which a group would wrap, widens a little at a time, never
     * past half. The buttons then grow from [ROW_H_DP] towards [ROW_MAX_H_DP] with
     * whatever height the column has spare; on a screen too short even for the least
     * of them they keep their [ROW_H_DP] and scroll.
     *
     * Otherwise: the header along the top, the bar along the bottom, the picture
     * between them. A frame off this camera is four wide to three high, and the
     * picture's room is kept tall enough to show one at the full width before anything
     * else is given height: the strip takes the larger thumbnails only if that still
     * holds, and the buttons grow only with what is spare after it. On a short screen
     * the picture has what is left, down to [PICTURE_MIN_DP]; past that the buttons
     * scroll.
     *
     * With a camera hole ([inset]) everything is measured in what the hole leaves:
     * the lines are fitted to the width between the insets, and the column is sized
     * from the clear width and stacked into the clear height, and stands clear of a
     * hole on the right (the caller pads it by [Arrangement.inset]). The picture is
     * not held clear: beside a column it has everything up to the column, the band of
     * a hole on the left included. Which way round the screen is goes by the whole
     * screen.
     *
     * @param groups the buttons, group by group, the transport first; cells index
     *   into this list flattened
     */
    fun arrange(
        widthDp: Float, heightDp: Float,
        groups: List<List<Button>>, fontScale: Float = 1f,
        inset: SafeInset = SafeInset.ZERO,
    ): Arrangement {
        val clearW = widthDp - inset.l - inset.r
        val clearH = heightDp - inset.t - inset.b
        if (widthDp <= heightDp || widthDp <= 0f) {
            val f = groups(clearW - 2 * BAR_SIDE_PAD_DP, groups, fontScale)
            val lines = f.rows.size.coerceAtLeast(1)
            fun least(thumbDp: Float) =
                HEADER_DP + BAR_PAD_DP + stripDp(thumbDp) + f.heightDp(ROW_H_DP + TRANSPORT_EXTRA_DP, ROW_H_DP)
            val want = clearW * 3f / 4f
            val big = clearH - least(THUMB_H_DP) >= want
            val thumbH = if (big) THUMB_H_DP else SIDE_THUMB_H_DP
            val spare = clearH - least(thumbH) - want
            val rowH = (ROW_H_DP + spare / lines).coerceIn(ROW_H_DP, ROW_MAX_H_DP)
            val transportH = rowH + TRANSPORT_EXTRA_DP
            val window = minOf(f.heightDp(transportH, rowH),
                (clearH - HEADER_DP - BAR_PAD_DP - stripDp(thumbH) - PICTURE_MIN_DP).coerceAtLeast(ROW_H_DP))
            val bar = BAR_PAD_DP + stripDp(thumbH) + window
            return Arrangement(false, widthDp, bar, widthDp, (clearH - HEADER_DP - bar).coerceAtLeast(0f), f,
                rowH, transportH, if (big) THUMB_W_DP else SIDE_THUMB_W_DP, thumbH,
                HEADER_DP, window, inset)
        }
        val half = clearW / 2f
        val wanted = groups.count { it.isNotEmpty() }
        var column = (clearW * SIDE_SHARE).coerceIn(SIDE_MIN_DP, SIDE_MAX_DP).coerceAtMost(half)
        var f = groups(column - 2 * BAR_SIDE_PAD_DP, groups, fontScale)
        while (column < half && (f.rows.size > wanted || f.textSp < SIDE_TEXT_SP)) {
            column = (column + 8f).coerceAtMost(half)
            f = groups(column - 2 * BAR_SIDE_PAD_DP, groups, fontScale)
        }
        val lines = f.rows.size.coerceAtLeast(1)
        val fixed = BAR_PAD_DP + HEADER_DP + GAP_DP + stripDp(SIDE_THUMB_H_DP)
        val window = (clearH - fixed).coerceAtLeast(ROW_H_DP)
        val spare = window - f.heightDp(ROW_H_DP + TRANSPORT_EXTRA_DP, ROW_H_DP)
        val rowH = (ROW_H_DP + spare / lines).coerceIn(ROW_H_DP, ROW_MAX_H_DP)
        val transportH = rowH + TRANSPORT_EXTRA_DP
        return Arrangement(true, column, fixed + f.heightDp(transportH, rowH), widthDp - column - inset.r, heightDp, f,
            rowH, transportH, SIDE_THUMB_W_DP, SIDE_THUMB_H_DP, 0f, window, inset)
    }
}
