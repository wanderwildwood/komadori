package com.wanderwildwood.komadori

/**
 * The app's icons: one fine even line (1.5 on a 24 grid, round ends), no fills, drawn in
 * whatever colour the words beside them are.
 *
 * Each is a vector drawable named by [file] in res/drawable. An icon accompanies a word and
 * does not replace it: this app keeps words on its buttons ([IconLabel] puts the two
 * together), and an icon stands alone only where there is truly no room, with the word as
 * its description.
 *
 * IconsTest holds every entry to a file that parses, on the 24 grid, in the one line.
 */
enum class Icons(val file: String, val res: Int) {
    // The camera screen.
    CONTROLS("ic_controls", R.drawable.ic_controls),
    HIDE("ic_hide", R.drawable.ic_hide),
    PLAY("ic_play", R.drawable.ic_play),
    STOP("ic_stop", R.drawable.ic_stop),
    COMPARE("ic_compare", R.drawable.ic_compare),
    UNDO_SHOT("ic_undo_shot", R.drawable.ic_undo_shot),
    TOOLS("ic_tools", R.drawable.ic_tools),
    REVIEW("ic_review", R.drawable.ic_review),
    LOCK("ic_lock", R.drawable.ic_lock),
    ONION("ic_onion", R.drawable.ic_onion),

    // Review.
    UNDO("ic_undo", R.drawable.ic_undo),
    REDO("ic_redo", R.drawable.ic_redo),
    DELETE("ic_delete", R.drawable.ic_delete),
    MOVE("ic_move", R.drawable.ic_move),
    CUT_BACK("ic_cut_back", R.drawable.ic_cut_back),
    RESHOOT("ic_reshoot", R.drawable.ic_reshoot),
    INSERT("ic_insert", R.drawable.ic_insert),
    MORE("ic_more", R.drawable.ic_more),
    EXPORT("ic_export", R.drawable.ic_export),
    TIMING("ic_timing", R.drawable.ic_timing),
    FRAMES("ic_frames", R.drawable.ic_frames),
    SELECT("ic_select", R.drawable.ic_select),
    COPY("ic_copy", R.drawable.ic_copy),
    CUT("ic_cut", R.drawable.ic_cut),
    PASTE("ic_paste", R.drawable.ic_paste),
    HOLD("ic_hold", R.drawable.ic_hold),
    REVERSE("ic_reverse", R.drawable.ic_reverse),
    CUTS("ic_cuts", R.drawable.ic_cuts),

    // Pages.
    FILM("ic_film", R.drawable.ic_film),
    SETTINGS("ic_settings", R.drawable.ic_settings),

    // Small marks used everywhere.
    PREV("ic_prev", R.drawable.ic_prev),
    NEXT("ic_next", R.drawable.ic_next),
    CLOSE("ic_close", R.drawable.ic_close),
    CHECK("ic_check", R.drawable.ic_check),
    BACK("ic_back", R.drawable.ic_back),
    PLUS("ic_plus", R.drawable.ic_plus),
    MINUS("ic_minus", R.drawable.ic_minus),
}
