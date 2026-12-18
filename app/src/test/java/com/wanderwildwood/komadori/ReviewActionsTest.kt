package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Nothing Review could do before its buttons were grouped may be lost by the grouping.
 *
 * [former] is the Edit list as it stood, entry by entry, each against the action that
 * carries it now. The screen is built from ReviewActions, so an entry that is in
 * neither a group nor a menu a group's button opens is an entry nobody can reach.
 *
 * One entry is not an action any more: "Undo delete" became the film's Undo, a button
 * of its own at the top of Review that takes back any edit, a delete among them. It is
 * listed apart in [becameUndo], and that it is gone from the actions is checked.
 */
class ReviewActionsTest {

    /** The old Edit list, in its order, and what each entry is now. */
    private val former = listOf(
        "Delete this frame" to ReviewAction.DELETE,
        "Move earlier" to ReviewAction.MOVE_EARLIER,
        "Move later" to ReviewAction.MOVE_LATER,
        "Range: copy, cut, paste, move…" to ReviewAction.RANGE,
        "Reshoot this frame" to ReviewAction.RESHOOT,
        "Insert a frame after this" to ReviewAction.INSERT,
        "Match exposure to neighbours" to ReviewAction.MATCH_EXPOSURE,
        "Restore original exposure" to ReviewAction.RESTORE_EXPOSURE,
        "Check drift across the sequence" to ReviewAction.CHECK_DRIFT,
        "Flicker report" to ReviewAction.FLICKER,
        "Check for camera movement" to ReviewAction.CHECK_MOVEMENT,
        "Dope sheet" to ReviewAction.DOPE_SHEET,
        // Two entries, one button: it opens the Export page, which has both.
        "Export" to ReviewAction.EXPORT,
        "Export MP4…" to ReviewAction.EXPORT,
        "Title card… / Edit this title card…" to ReviewAction.CARD,
        "Adjust picture…" to ReviewAction.ADJUST,
        "Just the picture (long-press it to come back)" to ReviewAction.PICTURE_ONLY,
    )

    /** The old entry that the history's Undo button replaced. */
    private val becameUndo = "Undo delete"

    @Test fun `undo delete is the history's Undo now, and no action of its own`() {
        assertTrue(ReviewAction.entries.none { it.name.contains("UNDO") })
        assertFalse(former.any { it.first == becameUndo })
    }

    @Test fun `every entry of the old Edit list can still be reached`() {
        for ((label, action) in former)
            assertNotNull("'$label' is in neither a group nor a menu", ReviewActions.taps(action))
    }

    @Test fun `the frame's group and the film's group are one tap, in the picked order`() {
        assertEquals(
            listOf(ReviewAction.RESHOOT, ReviewAction.INSERT, ReviewAction.MOVE, ReviewAction.CUT_BACK,
                ReviewAction.MORE),
            ReviewActions.frame)
        assertEquals(
            listOf(ReviewAction.TIMING, ReviewAction.FRAMES, ReviewAction.EXPORT, ReviewAction.KEPT_CUTS,
                ReviewAction.DELETE),
            ReviewActions.film)
        assertEquals(ReviewActions.frame + ReviewActions.film, ReviewActions.buttons)
        for (a in ReviewActions.buttons) assertEquals("$a", 1, ReviewActions.taps(a))
    }

    @Test fun `moving one place is behind Move, and everything else behind More`() {
        assertEquals(listOf(ReviewAction.MOVE_EARLIER, ReviewAction.MOVE_LATER, ReviewAction.MOVE_TO),
            ReviewActions.moveMenu)
        val promoted = setOf(ReviewAction.DELETE, ReviewAction.RESHOOT, ReviewAction.INSERT,
            ReviewAction.MOVE_EARLIER, ReviewAction.MOVE_LATER, ReviewAction.EXPORT)
        for ((label, action) in former) {
            if (action in promoted) assertFalse("'$label' is listed twice", action in ReviewActions.more)
            else assertTrue("'$label' should be under More", action in ReviewActions.more)
        }
    }

    @Test fun `More keeps what the brief names, the ones used most first`() {
        // Hold, Copy, Cut, Paste, Adjust picture, Title card, Flicker report, Dope
        // sheet, Range: the head of the list, in that order.
        assertEquals(
            listOf(ReviewAction.HOLD, ReviewAction.COPY, ReviewAction.CUT, ReviewAction.PASTE,
                ReviewAction.ADJUST, ReviewAction.CARD, ReviewAction.FLICKER, ReviewAction.DOPE_SHEET,
                ReviewAction.RANGE),
            ReviewActions.more.take(9))
        for (a in ReviewActions.more) assertEquals("$a", 2, ReviewActions.taps(a))
    }

    @Test fun `no action lives in two places and none is left out`() {
        val placed = ReviewActions.frame + ReviewActions.film + ReviewActions.moveMenu + ReviewActions.more
        assertEquals("an action is listed twice", placed.size, placed.toSet().size)
        assertEquals(ReviewAction.entries.toSet(), placed.toSet())
    }

    @Test fun `every action the app defines was either in the old list or is new on purpose`() {
        val old = former.map { it.second }.toSet()
        val added = ReviewAction.entries.toSet() - old
        // Move and More are the two buttons that open a menu, and Move to… was the one
        // thing Review could not do before them. The groups added Timing (a link on
        // the label line until then) and Frames (the new view) as buttons, and four
        // entries at the head of More that were a walk through Range or Timing before:
        // Hold, Copy, Cut and Paste, each on the frame on screen or the marked run.
        // Cut back (in the frame's group) and Kept cuts came with Cut back, 12-14; Kept cuts
        // moved from More to the film's group as Cuts on 12-15, shown while a cut is kept.
        // Retake and Takes came with Takes, 12-15, in More after Range.
        // Scenes came 12-18, in More straight after Range, and Narration after it.
        assertEquals(setOf(ReviewAction.MOVE, ReviewAction.MORE, ReviewAction.MOVE_TO,
            ReviewAction.TIMING, ReviewAction.FRAMES,
            ReviewAction.HOLD, ReviewAction.COPY, ReviewAction.CUT, ReviewAction.PASTE,
            ReviewAction.CUT_BACK, ReviewAction.KEPT_CUTS,
            ReviewAction.RETAKE, ReviewAction.TAKES, ReviewAction.SCENES, ReviewAction.NARRATION), added)
        assertEquals(2, ReviewActions.taps(ReviewAction.MOVE_TO))
        assertEquals("the old list had eighteen entries, one of them now the Undo button", 17, former.size)
        // Only the two exports share an action, and they share it on purpose.
        val shared = former.groupBy({ it.second }, { it.first }).filter { it.value.size > 1 }
        assertEquals(mapOf(ReviewAction.EXPORT to listOf("Export", "Export MP4…")), shared)
        assertEquals(former.size - 1, old.size)
    }

    @Test fun `Export is one tap, in the film's group, and nowhere else`() {
        assertTrue(ReviewAction.EXPORT in ReviewActions.film)
        assertEquals(1, ReviewActions.taps(ReviewAction.EXPORT))
        assertFalse(ReviewAction.EXPORT in ReviewActions.more)
        assertFalse(ReviewAction.EXPORT in ReviewActions.frame)
        // It does not hang off More: taking More away leaves it where it is.
        assertEquals(1, tapsWithout(ReviewAction.MORE, ReviewAction.EXPORT))
    }

    @Test fun `Timing and Frames are one tap, and the range menu is still there`() {
        assertEquals(1, ReviewActions.taps(ReviewAction.TIMING))
        assertEquals(1, ReviewActions.taps(ReviewAction.FRAMES))
        // The marked-run menu the Frames view grew out of is not taken away by it.
        assertEquals(2, ReviewActions.taps(ReviewAction.RANGE))
    }

    @Test fun `the reachability check can fail`() {
        // A menu nothing opens is unreachable: the answer for More's entries rests on
        // the More button being in the frame's group (12-15: moved there from the film's), and this is what it would say without it.
        assertEquals(2, ReviewActions.taps(ReviewAction.RANGE))
        assertTrue(ReviewAction.MORE in ReviewActions.frame)
        assertNull(tapsWithout(ReviewAction.MORE, ReviewAction.RANGE))
        assertNull(tapsWithout(ReviewAction.MORE, ReviewAction.HOLD))
        assertNull(tapsWithout(ReviewAction.MOVE, ReviewAction.MOVE_EARLIER))
        assertEquals(1, tapsWithout(ReviewAction.MORE, ReviewAction.DELETE))
    }

    /** ReviewActions.taps, as it would answer with [gone] taken out of the groups. */
    private fun tapsWithout(gone: ReviewAction, a: ReviewAction): Int? =
        ReviewActions.taps(a, ReviewActions.buttons - gone)
}
