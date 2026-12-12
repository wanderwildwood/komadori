package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SettingsModelTest {

    @Test fun sectionsComeInTheAgreedOrder() {
        assertEquals(
            listOf("SHOOTING", "FOCUS", "FRAMING", "PICTURE", "GREEN", "FILM", "ABOUT"),
            SettingsLayout.sections.map { it.first.name })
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
        // The entries the dialogs and sub-menus offered before the page, by their row.
        val old = listOf(
            "FILM_NOTE", "GESTURES", "REST_SCREEN", "ONION_COUNT", "PLAY_CHIP", "MANUAL_CONTROLS",
            "INTERVAL", "SELF_TIMER", "TEST_SHOTS", "IMPORT_IMAGES", "SOUND_TRACK", "FILMS", "ABOUT",
            "PEAKING", "FOCUS_LOCK", "RESTORE_LOCK", "FOCUS_PULL",
            "DRAW_MARKS", "PATH_INCREMENTS", "UNDO_MARK", "CLEAR_MARKS",
            "GUIDES", "ASPECT", "LEVEL", "CALIBRATE_LEVEL", "CLEAR_CALIBRATION", "REFERENCE", "ROTATE_PREVIEW",
            "ONION_MODE", "RESOLUTION", "DNG", "SHUTTER_SOUND", "HISTOGRAM", "RIG_WARNING",
            "GREEN_EXPORT", "LIVE_MATTE", "TUNE_GREEN")
        val have = SettingId.values().map { it.name }.toSet()
        assertTrue("missing: ${old.filter { it !in have }}", old.all { it in have })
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
        assertEquals(SettingSection.GREEN, SettingsLayout.sectionForPanel("green"))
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
