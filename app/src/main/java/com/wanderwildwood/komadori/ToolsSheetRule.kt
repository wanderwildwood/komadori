package com.wanderwildwood.komadori

import kotlin.math.min

/**
 * Where the Tools sheet stands over the live picture, and what each of its chips reads,
 * with no Android in it.
 *
 * Tools was a page of rows: the name at the left edge, its On or Off at the right, the
 * whole width of the screen between them, and the picture they change hidden underneath.
 * It is now a sheet over the picture -- along the bottom on a phone held upright, down the
 * right-hand side on one held on its side -- so a switch shows what it does at once, and
 * each name carries its state in the same chip.
 *
 * The sheet never takes more than [MAX_SHARE] of the picture, and its chips keep out of
 * the camera hole's band ([SafeInset]) while its surface still runs to the screen's edge.
 */
object ToolsSheetRule {

    /** The most of the screen the sheet may cover. */
    const val MAX_SHARE = 0.5f

    /** The sheet's width down the side of a phone held on its side, before the hole's band. */
    const val SIDE_WIDTH_DP = 420f

    /**
     * The sheet on one screen, in dp. On its side it is [widthDp] wide and the screen's
     * height; upright it is the screen's width and at most [heightDp] tall (it is only as
     * tall as its chips need, and scrolls past that). [pad] is what its content steps in
     * by, on the edges the sheet touches, to clear the camera hole.
     */
    data class Place(val onSide: Boolean, val widthDp: Float, val heightDp: Float, val pad: SafeInset)

    fun place(screenWdp: Float, screenHdp: Float, inset: SafeInset = SafeInset.ZERO): Place =
        if (screenWdp > screenHdp)
            Place(true, min(SIDE_WIDTH_DP + inset.r, screenWdp * MAX_SHARE), screenHdp,
                SafeInset(0f, inset.t, inset.r, inset.b))
        else
            Place(false, screenWdp, screenHdp * MAX_SHARE, SafeInset(inset.l, 0f, inset.r, inset.b))

    /**
     * What a chip reads after its name: On or Off for a switch, the value for anything
     * else, nothing for a row that cannot run (its reason is said when it is tapped).
     */
    fun value(row: SettingRow, on: String, off: String): String = when {
        !row.enabled -> ""
        row.id.kind == SettingKind.SWITCH -> if (row.on) on else off
        else -> row.value
    }

    /**
     * Whether a chip is lit (moss, dark words). A switch is lit while it is on; a chip that
     * steps or opens something is lit while what it sets is doing something now
     * ([active]: a timer armed, guides drawn, focus held). A row that cannot run never is.
     */
    fun lit(row: SettingRow, active: Boolean): Boolean =
        row.enabled && (if (row.id.kind == SettingKind.SWITCH) row.on else active)

    /** The icon a chip carries, for the few where one helps; the words are always there. */
    fun icon(id: SettingId): Icons? = when (id) {
        SettingId.SELF_TIMER -> Icons.TIMING
        SettingId.FOCUS_LOCK -> Icons.LOCK
        SettingId.UNDO_MARK -> Icons.UNDO
        SettingId.CLEAR_MARKS -> Icons.DELETE
        else -> null
    }
}
