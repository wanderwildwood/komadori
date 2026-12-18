package com.wanderwildwood.komadori

/**
 * Everything Review can do, and where each thing is reached from.
 *
 * One table, because the screen is built from it and a test reads it. Review used to
 * keep its eighteen actions in one list behind an Edit button; then five of them were
 * a row under the strip with Export beside the transport, which read as a clump. Now
 * they are two labelled groups under the transport: what is done to the frame on
 * screen ("Frame 12": Reshoot, Insert, Move, Cut back) and what is done to the film
 * ("Film": Timing, Frames, Export). More ends the first row and Delete the last, in
 * the bottom-right corner (12-15). The rest sit under More. Moving things
 * between places by hand is how one of them gets dropped without anybody noticing, so
 * the groups and the menus are built from [ReviewActions] and nothing else, the
 * activity maps every entry to its code in one exhaustive `when` (an entry without a
 * handler does not compile), and ReviewActionsTest holds the list as it was against
 * where each entry lives now.
 *
 * To add an action: add it here with [Place.MORE], and give it a label and a handler
 * in CaptureActivity.reviewAct. It then appears under More on its own.
 */
enum class ReviewAction(val place: Place) {
    // The frame's group, left to right: one tap each. More ends it (12-15): it took
    // Delete's place when Delete went to the bottom-right corner.
    RESHOOT(Place.FRAME),
    INSERT(Place.FRAME),
    MOVE(Place.FRAME),
    // Cut back to here (12-14): the frames after this one set aside as a kept cut.
    CUT_BACK(Place.FRAME),
    MORE(Place.FRAME),

    // The film's group. Timing opens in place of the buttons; Frames and Export are
    // pages of their own; More lists everything else.
    TIMING(Place.FILM),
    FRAMES(Place.FILM),
    EXPORT(Place.FILM),
    // Cuts (12-15): where a cut back is brought back from or dropped. On the screen
    // only while the film has a kept cut (ReviewControls.showCuts).
    KEPT_CUTS(Place.FILM),
    // Last of all, in the bottom-right corner (12-15), away from Reshoot and alone in
    // its place, so it is found by where it is and never hit on the way to another.
    DELETE(Place.FILM),

    // Behind Move.
    MOVE_EARLIER(Place.MOVE),
    MOVE_LATER(Place.MOVE),
    MOVE_TO(Place.MOVE),

    // Behind More, in the order they are listed: what is done most first. Undo delete
    // was here; Undo and Redo at the top of Review take back any edit now, a delete
    // among them.
    HOLD(Place.MORE),
    COPY(Place.MORE),
    CUT(Place.MORE),
    PASTE(Place.MORE),
    ADJUST(Place.MORE),
    CARD(Place.MORE),
    FLICKER(Place.MORE),
    DOPE_SHEET(Place.MORE),
    RANGE(Place.MORE),
    // Scenes (12-18): name where a scene starts, jump between scenes, move or export one.
    SCENES(Place.MORE),
    // Narration (12-18): record a line while the film plays, hear, redo or delete one, set the loudness.
    NARRATION(Place.MORE),
    // Takes (12-15): shoot the frame or the marked stretch again, keeping what was there;
    // and swap between the takes of a stretch.
    RETAKE(Place.MORE),
    TAKES(Place.MORE),
    MATCH_EXPOSURE(Place.MORE),
    RESTORE_EXPOSURE(Place.MORE),
    CHECK_DRIFT(Place.MORE),
    CHECK_MOVEMENT(Place.MORE),
    PICTURE_ONLY(Place.MORE);

    enum class Place { FRAME, FILM, MOVE, MORE }
}

object ReviewActions {

    /** The frame's group, left to right. */
    val frame: List<ReviewAction> = ReviewAction.entries.filter { it.place == ReviewAction.Place.FRAME }

    /** The film's group, left to right. */
    val film: List<ReviewAction> = ReviewAction.entries.filter { it.place == ReviewAction.Place.FILM }

    /** Every action that has a button of its own, in the order the buttons stand. */
    val buttons: List<ReviewAction> = frame + film

    /** What Move opens. */
    val moveMenu: List<ReviewAction> = ReviewAction.entries.filter { it.place == ReviewAction.Place.MOVE }

    /** What More opens. */
    val more: List<ReviewAction> = ReviewAction.entries.filter { it.place == ReviewAction.Place.MORE }

    /**
     * How many taps from the review screen to [a]: one for a button, two for anything
     * a button opens, or null when nothing on the screen leads to it.
     *
     * @param shown the buttons the groups carry; the real ones unless a test is asking
     *   what would be lost without one of them
     */
    fun taps(a: ReviewAction, shown: List<ReviewAction> = buttons): Int? = when {
        a in shown -> 1
        a in moveMenu && ReviewAction.MOVE in shown -> 2
        a in more && ReviewAction.MORE in shown -> 2
        else -> null
    }
}
