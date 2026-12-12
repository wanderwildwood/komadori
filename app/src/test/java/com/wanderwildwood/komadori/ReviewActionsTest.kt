package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Nothing Review could do before the action row may be lost by it.
 *
 * [former] is the Edit list as it stood, entry by entry, each against the action that
 * carries it now. The screen is built from ReviewActions, so an entry that is in
 * neither the row nor a menu the row opens is an entry nobody can reach.
 */
class ReviewActionsTest {

    /** The old Edit list, in its order, and what each entry is now. */
    private val former = listOf(
        "Delete this frame" to ReviewAction.DELETE,
        "Undo delete" to ReviewAction.UNDO_DELETE,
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
        "Export" to ReviewAction.EXPORT_LIST,
        "Export MP4…" to ReviewAction.EXPORT_MP4,
        "Title card… / Edit this title card…" to ReviewAction.CARD,
        "Adjust picture…" to ReviewAction.ADJUST,
        "Just the picture (long-press it to come back)" to ReviewAction.PICTURE_ONLY,
    )

    @Test fun `every entry of the old Edit list can still be reached`() {
        for ((label, action) in former)
            assertNotNull("'$label' is on neither the row nor a menu", ReviewActions.taps(action))
    }

    @Test fun `the five promoted actions are one tap, on the row, in the picked order`() {
        assertEquals(
            listOf(ReviewAction.DELETE, ReviewAction.MOVE, ReviewAction.RESHOOT,
                ReviewAction.INSERT, ReviewAction.MORE),
            ReviewActions.row)
        for (a in listOf(ReviewAction.DELETE, ReviewAction.RESHOOT, ReviewAction.INSERT))
            assertEquals("$a", 1, ReviewActions.taps(a))
    }

    @Test fun `moving one place is behind Move, and everything else behind More`() {
        assertEquals(listOf(ReviewAction.MOVE_EARLIER, ReviewAction.MOVE_LATER, ReviewAction.MOVE_TO),
            ReviewActions.moveMenu)
        val promoted = setOf(ReviewAction.DELETE, ReviewAction.RESHOOT, ReviewAction.INSERT,
            ReviewAction.MOVE_EARLIER, ReviewAction.MOVE_LATER)
        for ((label, action) in former) {
            if (action in promoted) assertFalse("'$label' is listed twice", action in ReviewActions.more)
            else assertTrue("'$label' should be under More", action in ReviewActions.more)
        }
    }

    @Test fun `no action lives in two places and none is left out`() {
        val placed = ReviewActions.row + ReviewActions.moveMenu + ReviewActions.more
        assertEquals("an action is listed twice", placed.size, placed.toSet().size)
        assertEquals(ReviewAction.entries.toSet(), placed.toSet())
    }

    @Test fun `every action the app defines was either in the old list or is new on purpose`() {
        val old = former.map { it.second }.toSet()
        val added = ReviewAction.entries.toSet() - old
        // Move and More are the two buttons that open a menu, and Move to… is the one
        // thing Review could not do before; nothing else is new here.
        assertEquals(setOf(ReviewAction.MOVE, ReviewAction.MORE, ReviewAction.MOVE_TO), added)
        assertEquals(2, ReviewActions.taps(ReviewAction.MOVE_TO))
        assertEquals("the old list had eighteen entries", 18, former.size)
        assertEquals("an old entry is mapped twice", former.size, old.size)
    }

    @Test fun `the reachability check can fail`() {
        // A menu nothing opens is unreachable: the answer for More's entries rests on
        // the More button being on the row, and this is what it would say without it.
        assertEquals(2, ReviewActions.taps(ReviewAction.RANGE))
        assertTrue(ReviewAction.MORE in ReviewActions.row)
        assertNull(tapsWithout(ReviewAction.MORE, ReviewAction.RANGE))
        assertNull(tapsWithout(ReviewAction.MOVE, ReviewAction.MOVE_EARLIER))
        assertEquals(1, tapsWithout(ReviewAction.MORE, ReviewAction.DELETE))
    }

    /** ReviewActions.taps, as it would answer with [gone] taken off the row. */
    private fun tapsWithout(gone: ReviewAction, a: ReviewAction): Int? =
        ReviewActions.taps(a, ReviewActions.row - gone)
}
