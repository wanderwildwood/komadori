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
        /** The lens pill and Lock: along the foot of the picture, at the left. */
        val lensRow: R,
        /** The film's rate and length: in the middle of the screen, directly over the status line. */
        val rate: R,
        /** The Onion button: at the left edge, directly under the battery line. */
        val onionButton: R,
        /** The onion weight's slider, directly under its button: the two read as one control. */
        val onionColumn: R,
        /** Length of the onion slider. */
        val onionSliderLen: Float,
        /** The status line, in the middle at the foot: beside the lens row on its side, over it upright. */
        val status: R,
        /** First-run callouts block (D1) and the empty-film card (D2). */
        val d1: R,
        val d2: R,
        /** How far the bar's contents are held in from its edges, clear of the hole. */
        val barPad: SafeInset = SafeInset.ZERO,
    )

    const val STATUS_H = 36f
    const val STATUS_MARGIN = 10f
    /** Between the lens row, the status line and the rate line, where one stands over another. */
    const val STATUS_GAP = 6f
    /** Where the Onion button starts, under the battery line. */
    const val ONION_TOP = 42f
    /** The lens row's height at scale 1: its buttons are 40dp, and Onion's with them. */
    const val LENS_H = 40f
    /** The rate line's size at scale 1 ("24fps · 12.5s"). */
    const val RATE_W = 90f
    const val RATE_H = 26f
    /** The status line's usual width at most: it runs to two lines after that. */
    const val STATUS_W = 300f
    /** From the lens row to what stands beside it. */
    const val ROW_GAP = 8f
    const val COLUMN_W = 55f
    /** The Onion button's width at scale 1, for its widest words ("Onion off"). */
    const val ONION_BUTTON_W = 96f
    /** From the Onion button down to its slider. */
    const val ONION_SLIDER_GAP = 4f
    const val ONION_MAX = 280f
    const val ONION_MIN = 80f
    const val SIDE_CLEAR = 60f   // right of the onion column
    const val D1_H = 190f
    const val D2_H = 170f

    /**
     * @param hole the camera hole's safe insets ([SafeInset]): everything is arranged
     *   in the part of the screen clear of the hole, and the bar still reaches the
     *   screen's edge, its contents held clear by [Result.barPad]. With [SafeInset.ZERO]
     *   the result is exactly what it was before there was an inset to take.
     */
    fun compute(w: Float, h: Float, multiLens: Boolean, hole: SafeInset = SafeInset.ZERO): Result {
        // Which way round the phone is goes by the whole screen, never by what the
        // hole leaves: the bar must not change sides because of a hole.
        val land = w > h
        // On its side, a hole on the bar's edge is ignored: the buttons go right to the edge,
        // under a thumb, and the hole may cut into one of them.
        val inset = if (land) hole.copy(r = 0f) else hole
        if (inset.isZero) return arrange(w, h, multiLens, land, w / 2f)
        val cw = (w - inset.l - inset.r).coerceAtLeast(1f)
        val ch = (h - inset.t - inset.b).coerceAtLeast(1f)
        // The rate line stands in the middle of the screen, not of what the hole leaves.
        val c = arrange(cw, ch, multiLens, land, w / 2f - inset.l)
        fun R.shift() = R(l + inset.l, t + inset.t, r + inset.l, b + inset.t)
        // The bar runs on to the screen's edge so its shade covers the band the hole
        // is in; its controls are kept out of the band by padding.
        val bar = c.bar.shift().let {
            if (land) R(it.l, 0f, w, h) else R(0f, it.t, w, h)
        }
        val pad = if (land) SafeInset(0f, inset.t, 0f, inset.b) else SafeInset(inset.l, 0f, inset.r, inset.b)
        return c.copy(bar = bar, headroom = c.headroom.shift(), lensRow = c.lensRow.shift(), rate = c.rate.shift(),
            onionButton = c.onionButton.shift(), onionColumn = c.onionColumn.shift(), status = c.status.shift(),
            d1 = c.d1.shift(), d2 = c.d2.shift(), barPad = pad)
    }

    /**
     * Where something [width] wide starts so that it stands about [mid] and still keeps
     * between [from] and [to]; [from] wins where there is not the room. Any one unit.
     */
    fun centred(mid: Float, width: Float, from: Float, to: Float): Float =
        maxOf(minOf(mid - width / 2f, to - width), from)

    /** The arrangement on a [w] by [h] screen with nothing in the way; [mid] is the whole screen's middle. */
    private fun arrange(w: Float, h: Float, multiLens: Boolean, land: Boolean, mid: Float): Result {
        val f = BarSizing.scale(land, w, h)
        val (bw, bh) = BarSizing.wantedDp(land)
        val bar = if (land) R(w - bw * f, 0f, w, h) else R(0f, h - bh * f, w, h)
        val rightClear = if (land) bar.r - bar.l else 0f
        val bottomClear = if (land) 0f else bar.b - bar.t

        val headroom = R(14f, 10f, 14f + 190f, 10f + 24f)
        // The lens pill (several lenses only) and Lock, along the foot of the picture: a
        // thumb reaches them there.
        val lensBottom = h - bottomClear - STATUS_MARGIN
        val lensW = (8f + 80f * f) + if (multiLens) 8f + minOf(150f, w - rightClear - 120f) else 0f
        val lensRow = R(14f, lensBottom - LENS_H * f, 14f + lensW, lensBottom)

        // The status line in the middle of the screen, the rate line directly over it. On its
        // side the phone has room for them beside the lens row, at the very foot; upright it
        // has not, and they stand over the row.
        val from = if (land) lensRow.r + ROW_GAP else 14f
        val to = w - rightClear - 14f
        val statusW = minOf(STATUS_W, to - from)
        val statusL = centred(mid, statusW, from, to)
        val statusBottom = if (land) lensBottom else lensRow.t - STATUS_GAP
        val status = R(statusL, statusBottom - STATUS_H, statusL + statusW, statusBottom)
        val rateL = centred((status.l + status.r) / 2f, RATE_W * f, from, to)
        val rateBottom = status.t - STATUS_GAP
        val rate = R(rateL, rateBottom - RATE_H * f, rateL + RATE_W * f, rateBottom)

        // Onion is one control in two parts, down the left edge: the button (how many
        // ghosts, or off) directly under the battery line, and the weight's slider directly
        // under the button, as long as the screen allows down to what is under it.
        val onionButton = R(14f, ONION_TOP, 14f + ONION_BUTTON_W * f, ONION_TOP + LENS_H * f)
        val top = onionButton.b + ONION_SLIDER_GAP
        val under = if (land) lensRow.t else status.t
        val len = (under - 4f - top).coerceIn(ONION_MIN, ONION_MAX)
        val column = R(0f, top, COLUMN_W, top + len)

        // D1 sits above the rate line, D2 below the Onion button; both right of the column.
        val cardW = minOf(300f, w - SIDE_CLEAR - rightClear - 12f)
        val d1Bottom = rate.t - 8f
        val d1 = if (land) {
            // Centred, but never down into the rate line on a short screen.
            val cx = minOf((h - D1_H) / 2f, d1Bottom - D1_H).coerceAtLeast(0f)
            R(w - rightClear - 12f - minOf(260f, w - rightClear - 80f), cx, w - rightClear - 12f, cx + D1_H)
        } else R(SIDE_CLEAR, d1Bottom - D1_H, SIDE_CLEAR + cardW, d1Bottom)
        val d2Top = onionButton.b + 8f
        val d2 = R(SIDE_CLEAR, d2Top, SIDE_CLEAR + cardW, d2Top + D2_H)

        return Result(land, f, bar, headroom, lensRow, rate, onionButton, column, len, status, d1, d2)
    }
}

/**
 * Where the picture sits on the capture screen: as large as the screen allows, the whole
 * screen, camera hole included. The controls float over it; there is no bar beside it.
 *
 * [fill] (what the viewfinder does) covers the screen, cropping the long sides of a 4:3
 * picture on a long screen, centred. Fitted whole instead ([fill] false), the picture is
 * pushed away from the controls' edge -- to the top upright, to the start on its side -- so
 * the screen's spare ground is where the controls are and they cover as little as can be.
 * Pure, in any one unit.
 */
object PictureFit {
    data class Placed(val left: Float, val top: Float, val width: Float, val height: Float) {
        /** The ground left free on the controls' side: below the picture upright, after it on its side. */
        fun spare(viewW: Float, viewH: Float, landscape: Boolean): Float =
            if (landscape) viewW - (left + width) else viewH - (top + height)
    }

    fun place(viewW: Float, viewH: Float, picW: Float, picH: Float, fill: Boolean, landscape: Boolean): Placed {
        if (viewW <= 0f || viewH <= 0f || picW <= 0f || picH <= 0f) return Placed(0f, 0f, viewW, viewH)
        val scale = if (fill) maxOf(viewW / picW, viewH / picH) else minOf(viewW / picW, viewH / picH)
        val w = picW * scale
        val h = picH * scale
        if (fill) return Placed((viewW - w) / 2f, (viewH - h) / 2f, w, h)
        return if (landscape) Placed(0f, (viewH - h) / 2f, w, h) else Placed((viewW - w) / 2f, 0f, w, h)
    }
}
