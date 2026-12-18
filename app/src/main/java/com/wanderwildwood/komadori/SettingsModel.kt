package com.wanderwildwood.komadori

/**
 * What the Settings page is made of, with no Android in it.
 *
 * Every entry the page shows is a [SettingId]; the activity builds a row for each one
 * through an exhaustive `when`, so an entry cannot be added without the compiler
 * demanding its state and its action, and cannot be left off the page because the
 * page is drawn from [SettingsLayout], which is drawn from this enum.
 */
enum class SettingKind {
    /** Flips in place; the value is On or Off. */
    SWITCH,
    /** Each tap steps to the next value, which is shown. Nothing opens. */
    CYCLE,
    /** Tapping opens a small chooser or dialog; the current value is shown with a chevron. */
    VALUE,
    /** Does something and says so. */
    ACTION,
    /** Opens another page or screen. */
    PAGE,
}

/**
 * Where a row lives, by the moment it is wanted, so each is where it would be looked for:
 *  - [TOOLS]: what is switched while shooting, one tap from the camera's shown controls;
 *  - [FILM]: this film -- its name, sound, pictures, how it is delivered -- and the films;
 *  - [SETTINGS]: how the camera and the app behave, set once and left;
 *  - [CAMERA]: on the camera screen itself and nowhere else (the Onion button).
 */
enum class SettingPlace { TOOLS, FILM, SETTINGS, CAMERA }

enum class SettingSection(val titleRes: Int, val panel: String?, val place: SettingPlace) {
    SHOOTING(R.string.set_sec_shooting, "shooting", SettingPlace.TOOLS),
    FOCUS(R.string.set_sec_focus, "focus", SettingPlace.TOOLS),
    FRAMING(R.string.set_sec_framing, "framing", SettingPlace.TOOLS),

    THIS_FILM(R.string.set_sec_this_film, null, SettingPlace.FILM),
    DELIVERY(R.string.set_sec_delivery, "green", SettingPlace.FILM),
    FILMS(R.string.set_sec_films, "films", SettingPlace.FILM),

    FILM_LINK(R.string.set_sec_film, null, SettingPlace.SETTINGS),
    PICTURE(R.string.set_sec_picture, "picture", SettingPlace.SETTINGS),
    SCREEN(R.string.set_sec_screen, "screen", SettingPlace.SETTINGS),
    ABOUT(R.string.set_sec_about, null, SettingPlace.SETTINGS),

    ON_CAMERA(R.string.set_sec_on_camera, null, SettingPlace.CAMERA),
}

/** Declaration order is the order on the page: within a section, the most used first. */
enum class SettingId(val section: SettingSection, val kind: SettingKind, val labelRes: Int) {
    SELF_TIMER(SettingSection.SHOOTING, SettingKind.CYCLE, R.string.set_self_timer),
    INTERVAL(SettingSection.SHOOTING, SettingKind.VALUE, R.string.set_interval),
    AUTO_SHOOT(SettingSection.SHOOTING, SettingKind.VALUE, R.string.set_auto_shoot),
    NEW_HOLD(SettingSection.SHOOTING, SettingKind.CYCLE, R.string.set_new_hold),
    PASSES(SettingSection.SHOOTING, SettingKind.CYCLE, R.string.set_passes),
    BASH_LIGHT(SettingSection.SHOOTING, SettingKind.SWITCH, R.string.set_bash_light),
    QUIET(SettingSection.SHOOTING, SettingKind.SWITCH, R.string.set_quiet),
    TEST_SHOTS(SettingSection.SHOOTING, SettingKind.SWITCH, R.string.set_test_shots),

    MANUAL_CONTROLS(SettingSection.FOCUS, SettingKind.SWITCH, R.string.set_manual_controls),
    FOCUS_LOCK(SettingSection.FOCUS, SettingKind.ACTION, R.string.set_focus_lock),
    RESTORE_LOCK(SettingSection.FOCUS, SettingKind.ACTION, R.string.set_restore_lock),
    PEAKING(SettingSection.FOCUS, SettingKind.SWITCH, R.string.set_peaking),
    HISTOGRAM(SettingSection.FOCUS, SettingKind.SWITCH, R.string.set_histogram),
    FOCUS_PULL(SettingSection.FOCUS, SettingKind.VALUE, R.string.set_focus_pull),

    GUIDES(SettingSection.FRAMING, SettingKind.CYCLE, R.string.set_guides),
    LEVEL(SettingSection.FRAMING, SettingKind.SWITCH, R.string.set_level),
    CALIBRATE_LEVEL(SettingSection.FRAMING, SettingKind.ACTION, R.string.set_calibrate_level),
    CLEAR_CALIBRATION(SettingSection.FRAMING, SettingKind.ACTION, R.string.set_clear_calibration),
    REFERENCE(SettingSection.FRAMING, SettingKind.VALUE, R.string.set_reference),
    REFERENCE_VIDEO(SettingSection.FRAMING, SettingKind.VALUE, R.string.set_reference_video),
    DRAW_MARKS(SettingSection.FRAMING, SettingKind.SWITCH, R.string.set_draw_marks),
    PATH_INCREMENTS(SettingSection.FRAMING, SettingKind.VALUE, R.string.set_path_increments),
    UNDO_MARK(SettingSection.FRAMING, SettingKind.ACTION, R.string.set_undo_mark),
    CLEAR_MARKS(SettingSection.FRAMING, SettingKind.ACTION, R.string.set_clear_marks),

    FILM_NAME(SettingSection.THIS_FILM, SettingKind.VALUE, R.string.set_film_name),
    FILM_NOTE(SettingSection.THIS_FILM, SettingKind.VALUE, R.string.set_film_note),
    SOUND_TRACK(SettingSection.THIS_FILM, SettingKind.VALUE, R.string.set_sound_track),
    IMPORT_IMAGES(SettingSection.THIS_FILM, SettingKind.ACTION, R.string.set_import_images),

    ASPECT(SettingSection.DELIVERY, SettingKind.CYCLE, R.string.set_aspect),
    GREEN_EXPORT(SettingSection.DELIVERY, SettingKind.SWITCH, R.string.set_green_export),
    LIVE_MATTE(SettingSection.DELIVERY, SettingKind.SWITCH, R.string.set_live_matte),
    TUNE_GREEN(SettingSection.DELIVERY, SettingKind.VALUE, R.string.set_tune_green),

    /** The films themselves: the Film page's list of cards, not a row. */
    FILMS(SettingSection.FILMS, SettingKind.PAGE, R.string.set_films),

    /** Settings' one way to the Film page. */
    FILM_PAGE(SettingSection.FILM_LINK, SettingKind.PAGE, R.string.set_film_page),

    RESOLUTION(SettingSection.PICTURE, SettingKind.VALUE, R.string.set_resolution),
    DNG(SettingSection.PICTURE, SettingKind.SWITCH, R.string.set_dng),
    SHUTTER_SOUND(SettingSection.PICTURE, SettingKind.SWITCH, R.string.set_shutter_sound),
    RIG_WARNING(SettingSection.PICTURE, SettingKind.SWITCH, R.string.set_rig_warning),
    ROTATE_PREVIEW(SettingSection.PICTURE, SettingKind.CYCLE, R.string.set_rotate_preview),

    ONION_MODE(SettingSection.SCREEN, SettingKind.CYCLE, R.string.set_onion_mode),
    PLAY_CHIP(SettingSection.SCREEN, SettingKind.CYCLE, R.string.set_play_chip),
    PLAY_CHIP_MODE(SettingSection.SCREEN, SettingKind.CYCLE, R.string.set_play_chip_mode),
    REST_SCREEN(SettingSection.SCREEN, SettingKind.SWITCH, R.string.set_rest_screen),

    GESTURES(SettingSection.ABOUT, SettingKind.PAGE, R.string.set_gestures),
    ABOUT(SettingSection.ABOUT, SettingKind.PAGE, R.string.menu_about),

    /** How many ghosts: the camera's own Onion button (1, 2, 3, off), so no row anywhere. */
    ONION_COUNT(SettingSection.ON_CAMERA, SettingKind.CYCLE, R.string.set_onion_count),
}

/**
 * The current state of one row. [value] is the right-hand text; a switch uses [on].
 * An unavailable row keeps its place, is drawn dimmed, and carries a short [reason].
 */
data class SettingRow(
    val id: SettingId,
    val value: String = "",
    val on: Boolean = false,
    val enabled: Boolean = true,
    val reason: String? = null,
    /** A helper row with nothing to do here and now is left off the page, not greyed. */
    val shown: Boolean = true,
)

/**
 * What decides whether a helper row is on the page. Helpers appear under the row they
 * help, while it is on, and only when they would do something: hidden instead of greyed.
 * A helper whose own feature is still active is never hidden, so nothing that is on can
 * be left without a way to turn it off.
 */
data class HelperState(
    val levelOn: Boolean = false,
    val levelCalibrated: Boolean = false,
    val drawingMarks: Boolean = false,
    val hasMarks: Boolean = false,
    val incrementsOn: Boolean = false,
    val greenScreen: Boolean = false,
    val liveMatte: Boolean = false,
    val previousLock: Boolean = false,
    val lockedNow: Boolean = false,
)

object SettingsLayout {
    /** Every section with the rows under it, in order, whatever place it is in. */
    val sections: List<Pair<SettingSection, List<SettingId>>> =
        SettingSection.values().map { s -> s to SettingId.values().filter { it.section == s } }

    val all: List<SettingId> get() = sections.flatMap { it.second }

    /** One place's sections, top to bottom. */
    fun sectionsOf(place: SettingPlace): List<Pair<SettingSection, List<SettingId>>> =
        sections.filter { it.first.place == place }

    /** Where [id] lives. */
    fun placeOf(id: SettingId): SettingPlace = id.section.place

    /** Whether [id] is on its page now (see [HelperState]). Rows that are not helpers always are. */
    fun shown(id: SettingId, h: HelperState): Boolean = when (id) {
        SettingId.CALIBRATE_LEVEL -> h.levelOn
        SettingId.CLEAR_CALIBRATION -> h.levelCalibrated && h.levelOn
        SettingId.PATH_INCREMENTS -> h.drawingMarks || h.incrementsOn
        SettingId.UNDO_MARK, SettingId.CLEAR_MARKS -> h.drawingMarks && h.hasMarks
        SettingId.LIVE_MATTE -> h.greenScreen || h.liveMatte
        SettingId.TUNE_GREEN -> h.greenScreen
        SettingId.RESTORE_LOCK -> h.previousLock && !h.lockedNow
        else -> true
    }

    /** A chevron says "this opens something"; a cycle or a switch changes in place. */
    fun opensSomething(kind: SettingKind) = kind == SettingKind.VALUE || kind == SettingKind.PAGE

    /**
     * The harness's old sub-menu names ("focus", "marks", ...) name a section to scroll to,
     * on whichever page it now lives.
     */
    fun sectionForPanel(name: String): SettingSection? = when (name) {
        "marks" -> SettingSection.FRAMING
        else -> SettingSection.values().firstOrNull { it.panel == name }
    }

    /** A row that must not run, with the reason to say if it is tapped anyway. */
    fun blocked(row: SettingRow): String? = if (row.enabled) null else (row.reason ?: "")

    /** The row for [id] out of what the activity built, or a plain one if it forgot it. */
    fun rowFor(id: SettingId, rows: List<SettingRow>): SettingRow =
        rows.firstOrNull { it.id == id } ?: SettingRow(id)
}

/** Value text that needs no Context, so it can be tested on the JVM. */
object SettingsFormat {
    /** "off" for zero, otherwise [many] of the count. */
    fun countOrOff(n: Int, off: String, many: (Int) -> String) = if (n <= 0) off else many(n)

    /** The first line of a note, cut to fit a value cell, or [none] when it is blank. */
    fun noteSummary(note: String, none: String, max: Int = 24): String {
        val t = note.trim().replace(Regex("\\s+"), " ")
        if (t.isEmpty()) return none
        return if (t.length <= max) t else t.take(max - 1).trimEnd() + "…"
    }

    /** Rotation as degrees. */
    fun degrees(d: Int) = "${((d % 360) + 360) % 360}°"

    /** "3 of 8" for a focus pull in progress. */
    fun progress(step: Int, total: Int) = "$step of $total"
}
