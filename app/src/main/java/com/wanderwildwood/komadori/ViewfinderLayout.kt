package com.wanderwildwood.komadori

/**
 * Where everything on the viewfinder goes, in dp, as a pure function of the screen
 * so overlap can be tested (ViewfinderLayoutTest). The activity applies these numbers;
 * the heights of text lines are estimates, deliberately on the large side.
 */
object ViewfinderLayout {

    data class R(val l: Float, val t: Float, val r: Float, val b: Float) {
        fun overlaps(o: R) = l < o.r && o.l < r && t < o.b && o.t < b
    }

    data class Result(
        val landscape: Boolean,
        val scale: Float,
        val bar: R,
        val headroom: R,
        val lensRow: R,
        val onionColumn: R,
        /** Length of the onion slider, and whether the word "Onion" fits under it. */
        val onionSliderLen: Float,
        val onionWordShown: Boolean,
        val status: R,
        /** First-run callouts block (D1) and the empty-film card (D2). */
        val d1: R,
        val d2: R,
    )

    const val STATUS_H = 36f
    const val STATUS_MARGIN = 10f
    const val LENS_TOP = 42f
    const val COLUMN_W = 55f
    /** Badge, gap, then slider, then the word. */
    const val ONION_HEAD = 44f
    const val ONION_WORD = 18f
    const val ONION_MAX = 280f
    const val ONION_MIN = 80f
    const val SIDE_CLEAR = 60f   // right of the onion column
    const val D1_H = 190f
    const val D2_H = 170f

    fun compute(w: Float, h: Float, multiLens: Boolean): Result {
        val land = w > h
        val f = BarSizing.scale(land, w, h)
        val (bw, bh) = BarSizing.wantedDp(land)
        val bar = if (land) R(w - bw * f, 0f, w, h) else R(0f, h - bh * f, w, h)
        val rightClear = if (land) bar.r - bar.l else 0f
        val bottomClear = if (land) 0f else bar.b - bar.t

        val headroom = R(14f, 10f, 14f + 190f, 10f + 24f)
        val lensW = 14f + 8f + 80f * f + if (multiLens) 8f + minOf(150f, w - rightClear - 120f) else 0f
        val lensRow = R(14f, LENS_TOP, minOf(lensW, w - rightClear - 8f), LENS_TOP + 32f * f)

        val statusBottom = h - bottomClear - STATUS_MARGIN
        val status = R(14f, statusBottom - STATUS_H, w - rightClear - 14f, statusBottom)

        // The onion column lives between the lens row and the status line.
        val top = lensRow.b + 6f
        val bottom = status.t - 4f
        val avail = bottom - top
        var showWord = true
        var len = minOf(ONION_MAX, avail - ONION_HEAD - ONION_WORD)
        if (len < ONION_MIN) { showWord = false; len = (avail - ONION_HEAD).coerceIn(ONION_MIN, ONION_MAX) }
        val colH = ONION_HEAD + len + if (showWord) ONION_WORD else 0f
        val colTop = (top + (avail - colH) / 2f).coerceAtLeast(top)
        val column = R(0f, colTop, COLUMN_W, colTop + colH)

        // D1 sits above the status line, D2 below the lens row; both right of the column.
        val cardW = minOf(300f, w - SIDE_CLEAR - rightClear - 12f)
        val d1Bottom = status.t - 8f
        val d1 = if (land) {
            val cx = (h - D1_H) / 2f
            R(w - rightClear - 12f - minOf(260f, w - rightClear - 80f), cx, w - rightClear - 12f, cx + D1_H)
        } else R(SIDE_CLEAR, d1Bottom - D1_H, SIDE_CLEAR + cardW, d1Bottom)
        val d2 = R(SIDE_CLEAR, 96f, SIDE_CLEAR + cardW, 96f + D2_H)

        return Result(land, f, bar, headroom, lensRow, column, len, showWord, status, d1, d2)
    }
}
