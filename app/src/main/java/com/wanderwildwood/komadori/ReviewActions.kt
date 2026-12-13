package com.wanderwildwood.komadori

/**
 * Everything Review can do to a frame, and where each one is reached from.
 *
 * One table, because the screen is built from it and a test reads it. Review used to
 * keep its eighteen actions in one list behind an Edit button; five of them are now a
 * labelled row under the strip, the two exports are one Export button on the transport
 * line (it opens the Export page, which has both), and the rest sit under More. Moving
 * things between places by hand is how one of them gets dropped without anybody noticing, so the
 * row and the menus are built from [ReviewActions] and nothing else, the activity
 * maps every entry to its code in one exhaustive `when` (an entry without a handler
 * does not compile), and ReviewActionsTest holds the list as it was against where
 * each entry lives now.
 *
 * To add an action: add it here with [Place.MORE], and give it a label and a handler
 * in CaptureActivity.reviewAct. It then appears under More on its own.
 */
enum class ReviewAction(val place: Place) {
    // The row under the strip: one tap each.
    DELETE(Place.ROW),
    MOVE(Place.ROW),
    RESHOOT(Place.ROW),
    INSERT(Place.ROW),
    MORE(Place.ROW),

    // Behind Move.
    MOVE_EARLIER(Place.MOVE),
    MOVE_LATER(Place.MOVE),
    MOVE_TO(Place.MOVE),

    // Behind More, in the order they are listed. Undo delete was here; Undo and Redo
    // at the top of Review take back any edit now, a delete among them.
    RANGE(Place.MORE),
    MATCH_EXPOSURE(Place.MORE),
    RESTORE_EXPOSURE(Place.MORE),
    CHECK_DRIFT(Place.MORE),
    FLICKER(Place.MORE),
    CHECK_MOVEMENT(Place.MORE),
    DOPE_SHEET(Place.MORE),
    CARD(Place.MORE),
    ADJUST(Place.MORE),
    PICTURE_ONLY(Place.MORE),

    // On the transport line, after Next: one tap. Export is done to the film, not to
    // a frame, so it sits with playing the film rather than in the frame's row. It
    // opens the Export page, which holds both of the old list's exports.
    EXPORT(Place.TRANSPORT);

    enum class Place { ROW, MOVE, MORE, TRANSPORT }
}

object ReviewActions {

    /** The labelled row, left to right. */
    val row: List<ReviewAction> = ReviewAction.entries.filter { it.place == ReviewAction.Place.ROW }

    /** What Move opens. */
    val moveMenu: List<ReviewAction> = ReviewAction.entries.filter { it.place == ReviewAction.Place.MOVE }

    /** What More opens. */
    val more: List<ReviewAction> = ReviewAction.entries.filter { it.place == ReviewAction.Place.MORE }

    /** What the transport line carries after Prev, Play and Next. */
    val transport: List<ReviewAction> = ReviewAction.entries.filter { it.place == ReviewAction.Place.TRANSPORT }

    /**
     * How many taps from the review screen to [a]: one for the row, two for anything
     * a row button opens, or null when nothing on the screen leads to it.
     *
     * @param onRow the buttons the row carries; the real row unless a test is asking
     *   what would be lost without one of them
     */
    fun taps(a: ReviewAction, onRow: List<ReviewAction> = row): Int? = when {
        a in onRow || a in transport -> 1
        a in moveMenu && ReviewAction.MOVE in onRow -> 2
        a in more && ReviewAction.MORE in onRow -> 2
        else -> null
    }
}
