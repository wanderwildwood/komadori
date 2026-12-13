package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SettingsModelTest {

    @Test fun sectionsComeInTheAgreedOrder() {
        assertEquals(listOf("SHOOTING", "FOCUS", "FRAMING"),
            SettingsLayout.sectionsOf(SettingPlace.TOOLS).map { it.first.name })
        assertEquals(listOf("THIS_FILM", "DELIVERY", "FILMS"),
            SettingsLayout.sectionsOf(SettingPlace.FILM).map { it.first.name })
        assertEquals(listOf("FILM_LINK", "PICTURE", "SCREEN", "ABOUT"),
            SettingsLayout.sectionsOf(SettingPlace.SETTINGS).map { it.first.name })
    }

    /** Every row of the one long Settings page before Tools and Film (0.27.0), by name. */
    private val before = listOf(
        "ONION_COUNT", "ONION_MODE", "SELF_TIMER", "INTERVAL", "TEST_SHOTS", "MANUAL_CONTROLS",
        "PLAY_CHIP", "REST_SCREEN", "PEAKING", "FOCUS_LOCK", "RESTORE_LOCK", "FOCUS_PULL",
        "GUIDES", "ASPECT", "LEVEL", "CALIBRATE_LEVEL", "CLEAR_CALIBRATION", "ROTATE_PREVIEW",
        "REFERENCE", "DRAW_MARKS", "PATH_INCREMENTS", "UNDO_MARK", "CLEAR_MARKS",
        "RESOLUTION", "DNG", "HISTOGRAM", "SHUTTER_SOUND", "RIG_WARNING",
        "GREEN_EXPORT", "LIVE_MATTE", "TUNE_GREEN",
        "FILMS", "FILM_NAME", "FILM_NOTE", "IMPORT_IMAGES", "SOUND_TRACK",
        "GESTURES", "ABOUT")

    @Test fun everyFormerRowHasExactlyOneHome() {
        val homes = SettingPlace.values().associateWith { p ->
            SettingsLayout.sectionsOf(p).flatMap { it.second }.map { it.name }
        }
        for (name in before) {
            val found = homes.filterValues { name in it }.keys
            assertEquals("$name lives in $found", 1, found.size)
            assertEquals("$name is listed twice", 1, homes.getValue(found.single()).count { it == name })
        }
        assertEquals(38, before.size)
        assertEquals(before.size, before.toSet().size)
    }

    @Test fun theOwnersPicksAreWhereHeSaid() {
        val tools = setOf("SELF_TIMER", "INTERVAL", "GUIDES", "LEVEL", "HISTOGRAM", "PEAKING",
            "MANUAL_CONTROLS", "FOCUS_LOCK", "FOCUS_PULL", "REFERENCE", "DRAW_MARKS", "PATH_INCREMENTS", "TEST_SHOTS")
        val film = setOf("FILM_NAME", "FILM_NOTE", "SOUND_TRACK", "IMPORT_IMAGES", "ASPECT",
            "GREEN_EXPORT", "LIVE_MATTE", "TUNE_GREEN", "FILMS")
        val settings = setOf("RESOLUTION", "DNG", "SHUTTER_SOUND", "REST_SCREEN", "RIG_WARNING",
            "ONION_MODE", "PLAY_CHIP", "PLAY_CHIP_MODE", "ROTATE_PREVIEW", "GESTURES", "ABOUT")
        for (id in SettingId.values()) {
            val want = when (id.name) {
                in tools -> SettingPlace.TOOLS
                in film -> SettingPlace.FILM
                in settings -> SettingPlace.SETTINGS
                else -> null
            }
            if (want != null) assertEquals(id.name, want, SettingsLayout.placeOf(id))
        }
        // The count's only home is the Onion button on the camera, which steps 1, 2, 3, off.
        assertEquals(SettingPlace.CAMERA, SettingsLayout.placeOf(SettingId.ONION_COUNT))
        // Settings' one way to the Film page.
        assertEquals(SettingPlace.SETTINGS, SettingsLayout.placeOf(SettingId.FILM_PAGE))
    }

    @Test fun helpersShowOnlyWhileTheyCanAct() {
        val off = HelperState()
        for (id in listOf(SettingId.CALIBRATE_LEVEL, SettingId.CLEAR_CALIBRATION, SettingId.UNDO_MARK,
                SettingId.CLEAR_MARKS, SettingId.PATH_INCREMENTS, SettingId.LIVE_MATTE, SettingId.TUNE_GREEN,
                SettingId.RESTORE_LOCK)) assertFalse(id.name, SettingsLayout.shown(id, off))
        assertTrue(SettingsLayout.shown(SettingId.CALIBRATE_LEVEL, HelperState(levelOn = true)))
        assertFalse(SettingsLayout.shown(SettingId.CLEAR_CALIBRATION, HelperState(levelOn = true)))
        assertTrue(SettingsLayout.shown(SettingId.CLEAR_CALIBRATION, HelperState(levelOn = true, levelCalibrated = true)))
        assertFalse(SettingsLayout.shown(SettingId.CLEAR_CALIBRATION, HelperState(levelCalibrated = true)))
        assertTrue(SettingsLayout.shown(SettingId.PATH_INCREMENTS, HelperState(drawingMarks = true)))
        assertFalse(SettingsLayout.shown(SettingId.UNDO_MARK, HelperState(drawingMarks = true)))
        assertTrue(SettingsLayout.shown(SettingId.CLEAR_MARKS, HelperState(drawingMarks = true, hasMarks = true)))
        assertFalse(SettingsLayout.shown(SettingId.CLEAR_MARKS, HelperState(hasMarks = true)))
        assertTrue(SettingsLayout.shown(SettingId.TUNE_GREEN, HelperState(greenScreen = true)))
        assertTrue(SettingsLayout.shown(SettingId.LIVE_MATTE, HelperState(greenScreen = true)))
        assertTrue(SettingsLayout.shown(SettingId.RESTORE_LOCK, HelperState(previousLock = true)))
        assertFalse(SettingsLayout.shown(SettingId.RESTORE_LOCK, HelperState(previousLock = true, lockedNow = true)))
        // Something still switched on never loses the row that turns it off.
        assertTrue(SettingsLayout.shown(SettingId.LIVE_MATTE, HelperState(liveMatte = true)))
        assertTrue(SettingsLayout.shown(SettingId.PATH_INCREMENTS, HelperState(incrementsOn = true)))
        // Rows that are not helpers are always there.
        for (id in SettingId.values()) if (id.name !in setOf("CALIBRATE_LEVEL", "CLEAR_CALIBRATION", "UNDO_MARK",
                "CLEAR_MARKS", "PATH_INCREMENTS", "LIVE_MATTE", "TUNE_GREEN", "RESTORE_LOCK"))
            assertTrue(id.name, SettingsLayout.shown(id, off))
    }

    @Test fun helpersSitUnderTheRowTheyHelp() {
        val order = SettingId.values().toList()
        fun after(helper: SettingId, owner: SettingId) {
            assertEquals(owner.section, helper.section)
            assertTrue("${helper.name} after ${owner.name}", order.indexOf(helper) > order.indexOf(owner))
        }
        after(SettingId.CALIBRATE_LEVEL, SettingId.LEVEL)
        after(SettingId.CLEAR_CALIBRATION, SettingId.LEVEL)
        after(SettingId.PATH_INCREMENTS, SettingId.DRAW_MARKS)
        after(SettingId.UNDO_MARK, SettingId.DRAW_MARKS)
        after(SettingId.CLEAR_MARKS, SettingId.DRAW_MARKS)
        after(SettingId.LIVE_MATTE, SettingId.GREEN_EXPORT)
        after(SettingId.TUNE_GREEN, SettingId.GREEN_EXPORT)
        after(SettingId.RESTORE_LOCK, SettingId.FOCUS_LOCK)
    }

    @Test fun everySectionHasRowsAndEveryRowIsShownOnce() {
        assertTrue(SettingsLayout.sections.all { it.second.isNotEmpty() })
        val shown = SettingsLayout.all
        assertEquals(SettingId.values().toList().sortedBy { it.ordinal }, shown.sortedBy { it.ordinal })
        assertEquals(shown.size, shown.toSet().size)
    }

    @Test fun everyRowSitsUnderItsOwnSection() {
        for ((s, ids) in SettingsLayout.sections) assertTrue(ids.all { it.section == s })
    }

    @Test fun everyOldMenuEntryHasARow() {
        val have = SettingId.values().map { it.name }.toSet()
        assertTrue("missing: ${before.filter { it !in have }}", before.all { it in have })
    }

    /** The activity must build a state and an action for every row, or the page would be lying. */
    @Test fun theActivityHandlesEveryRow() {
        val src = listOf("src/main/java", "app/src/main/java").map { File(it, "com/wanderwildwood/komadori/CaptureActivity.kt") }
            .first { it.isFile }.readText()
        for (id in SettingId.values()) {
            val hits = Regex("""SettingId\.${id.name}\b[^\n]*?->""").findAll(src).count() +
                Regex("""SettingId\.${id.name}\s*,[^\n]*->""").findAll(src).count()
            assertTrue("${id.name} needs a state branch and an action branch, found $hits", hits >= 2)
        }
    }

    @Test fun onlyRowsThatOpenSomethingGetAChevron() {
        assertTrue(SettingsLayout.opensSomething(SettingKind.VALUE))
        assertTrue(SettingsLayout.opensSomething(SettingKind.PAGE))
        assertFalse(SettingsLayout.opensSomething(SettingKind.SWITCH))
        assertFalse(SettingsLayout.opensSomething(SettingKind.CYCLE))
        assertFalse(SettingsLayout.opensSomething(SettingKind.ACTION))
    }

    @Test fun anUnavailableRowReportsItsReasonAndAvailableOnesRun() {
        assertEquals("Not yet", SettingsLayout.blocked(SettingRow(SettingId.LEVEL, enabled = false, reason = "Not yet")))
        assertNull(SettingsLayout.blocked(SettingRow(SettingId.LEVEL)))
    }

    @Test fun aMissingRowStateFallsBackToPlain() {
        val r = SettingsLayout.rowFor(SettingId.DNG, emptyList())
        assertTrue(r.enabled)
        assertEquals(SettingId.DNG, r.id)
    }

    @Test fun harnessPanelNamesMapToSections() {
        assertEquals(SettingSection.FOCUS, SettingsLayout.sectionForPanel("focus"))
        assertEquals(SettingSection.FRAMING, SettingsLayout.sectionForPanel("marks"))
        assertEquals(SettingSection.FRAMING, SettingsLayout.sectionForPanel("framing"))
        assertEquals(SettingSection.PICTURE, SettingsLayout.sectionForPanel("picture"))
        assertEquals(SettingSection.DELIVERY, SettingsLayout.sectionForPanel("green"))
        assertEquals(SettingPlace.TOOLS, SettingsLayout.sectionForPanel("focus")?.place)
        assertEquals(SettingPlace.TOOLS, SettingsLayout.sectionForPanel("marks")?.place)
        assertEquals(SettingPlace.SETTINGS, SettingsLayout.sectionForPanel("picture")?.place)
        assertEquals(SettingPlace.FILM, SettingsLayout.sectionForPanel("green")?.place)
        assertNull(SettingsLayout.sectionForPanel("nonsense"))
    }

    @Test fun valueFormatting() {
        assertEquals("off", SettingsFormat.countOrOff(0, "off") { "$it frames" })
        assertEquals("3 frames", SettingsFormat.countOrOff(3, "off") { "$it frames" })
        assertEquals("none", SettingsFormat.noteSummary("  \n ", "none"))
        assertEquals("north light", SettingsFormat.noteSummary("north  light\n", "none"))
        val long = SettingsFormat.noteSummary("a".repeat(60), "none", 24)
        assertEquals(24, long.length)
        assertTrue(long.endsWith("…"))
        assertEquals("90°", SettingsFormat.degrees(90))
        assertEquals("270°", SettingsFormat.degrees(-90))
        assertEquals("3 of 8", SettingsFormat.progress(3, 8))
    }
}
