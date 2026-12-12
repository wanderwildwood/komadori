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

enum class SettingSection(val titleRes: Int, val panel: String?) {
    SHOOTING(R.string.set_sec_shooting, null),
    FOCUS(R.string.set_sec_focus, "focus"),
    FRAMING(R.string.set_sec_framing, "framing"),
    PICTURE(R.string.set_sec_picture, "picture"),
    GREEN(R.string.set_sec_green, "green"),
    FILM(R.string.set_sec_film, null),
    ABOUT(R.string.set_sec_about, null),
}

/** Declaration order is the order on the page. */
enum class SettingId(val section: SettingSection, val kind: SettingKind, val labelRes: Int) {
    ONION_COUNT(SettingSection.SHOOTING, SettingKind.CYCLE, R.string.set_onion_count),
    ONION_MODE(SettingSection.SHOOTING, SettingKind.CYCLE, R.string.set_onion_mode),
    SELF_TIMER(SettingSection.SHOOTING, SettingKind.CYCLE, R.string.set_self_timer),
    INTERVAL(SettingSection.SHOOTING, SettingKind.VALUE, R.string.set_interval),
    TEST_SHOTS(SettingSection.SHOOTING, SettingKind.SWITCH, R.string.set_test_shots),
    MANUAL_CONTROLS(SettingSection.SHOOTING, SettingKind.SWITCH, R.string.set_manual_controls),
    PLAY_CHIP(SettingSection.SHOOTING, SettingKind.CYCLE, R.string.set_play_chip),
    REST_SCREEN(SettingSection.SHOOTING, SettingKind.SWITCH, R.string.set_rest_screen),

    PEAKING(SettingSection.FOCUS, SettingKind.SWITCH, R.string.set_peaking),
    FOCUS_LOCK(SettingSection.FOCUS, SettingKind.ACTION, R.string.set_focus_lock),
    RESTORE_LOCK(SettingSection.FOCUS, SettingKind.ACTION, R.string.set_restore_lock),
    FOCUS_PULL(SettingSection.FOCUS, SettingKind.VALUE, R.string.set_focus_pull),

    GUIDES(SettingSection.FRAMING, SettingKind.CYCLE, R.string.set_guides),
    ASPECT(SettingSection.FRAMING, SettingKind.CYCLE, R.string.set_aspect),
    LEVEL(SettingSection.FRAMING, SettingKind.SWITCH, R.string.set_level),
    CALIBRATE_LEVEL(SettingSection.FRAMING, SettingKind.ACTION, R.string.set_calibrate_level),
    CLEAR_CALIBRATION(SettingSection.FRAMING, SettingKind.ACTION, R.string.set_clear_calibration),
    ROTATE_PREVIEW(SettingSection.FRAMING, SettingKind.CYCLE, R.string.set_rotate_preview),
    REFERENCE(SettingSection.FRAMING, SettingKind.VALUE, R.string.set_reference),
    DRAW_MARKS(SettingSection.FRAMING, SettingKind.SWITCH, R.string.set_draw_marks),
    PATH_INCREMENTS(SettingSection.FRAMING, SettingKind.VALUE, R.string.set_path_increments),
    UNDO_MARK(SettingSection.FRAMING, SettingKind.ACTION, R.string.set_undo_mark),
    CLEAR_MARKS(SettingSection.FRAMING, SettingKind.ACTION, R.string.set_clear_marks),

    RESOLUTION(SettingSection.PICTURE, SettingKind.VALUE, R.string.set_resolution),
    DNG(SettingSection.PICTURE, SettingKind.SWITCH, R.string.set_dng),
    HISTOGRAM(SettingSection.PICTURE, SettingKind.SWITCH, R.string.set_histogram),
    SHUTTER_SOUND(SettingSection.PICTURE, SettingKind.SWITCH, R.string.set_shutter_sound),
    RIG_WARNING(SettingSection.PICTURE, SettingKind.SWITCH, R.string.set_rig_warning),

    GREEN_EXPORT(SettingSection.GREEN, SettingKind.SWITCH, R.string.set_green_export),
    LIVE_MATTE(SettingSection.GREEN, SettingKind.SWITCH, R.string.set_live_matte),
    TUNE_GREEN(SettingSection.GREEN, SettingKind.VALUE, R.string.set_tune_green),

    FILMS(SettingSection.FILM, SettingKind.PAGE, R.string.set_films),
    FILM_NAME(SettingSection.FILM, SettingKind.VALUE, R.string.set_film_name),
    FILM_NOTE(SettingSection.FILM, SettingKind.VALUE, R.string.set_film_note),
    IMPORT_IMAGES(SettingSection.FILM, SettingKind.ACTION, R.string.set_import_images),
    SOUND_TRACK(SettingSection.FILM, SettingKind.VALUE, R.string.set_sound_track),

    GESTURES(SettingSection.ABOUT, SettingKind.PAGE, R.string.set_gestures),
    ABOUT(SettingSection.ABOUT, SettingKind.PAGE, R.string.menu_about),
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
)

object SettingsLayout {
    /** The page, top to bottom: every section with the rows under it. */
    val sections: List<Pair<SettingSection, List<SettingId>>> =
        SettingSection.values().map { s -> s to SettingId.values().filter { it.section == s } }

    val all: List<SettingId> get() = sections.flatMap { it.second }

    /** A chevron says "this opens something"; a cycle or a switch changes in place. */
    fun opensSomething(kind: SettingKind) = kind == SettingKind.VALUE || kind == SettingKind.PAGE

    /** The harness's old sub-menu names ("focus", "marks", ...) now name a section to scroll to. */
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
