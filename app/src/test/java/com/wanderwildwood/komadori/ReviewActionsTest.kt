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
            ReviewAction.MOVE_EARLIER, ReviewAction.MOVE_LATER, ReviewAction.EXPORT)
        for ((label, action) in former) {
            if (action in promoted) assertFalse("'$label' is listed twice", action in ReviewActions.more)
            else assertTrue("'$label' should be under More", action in ReviewActions.more)
        }
    }

    @Test fun `no action lives in two places and none is left out`() {
        val placed = ReviewActions.row + ReviewActions.moveMenu + ReviewActions.more + ReviewActions.transport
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
        assertEquals("the old list had eighteen entries, one of them now the Undo button", 17, former.size)
        // Only the two exports share an action, and they share it on purpose.
        val shared = former.groupBy({ it.second }, { it.first }).filter { it.value.size > 1 }
        assertEquals(mapOf(ReviewAction.EXPORT to listOf("Export", "Export MP4…")), shared)
        assertEquals(former.size - 1, old.size)
    }

    @Test fun `Export is one tap, on the transport line, and nowhere else`() {
        assertEquals(listOf(ReviewAction.EXPORT), ReviewActions.transport)
        assertEquals(1, ReviewActions.taps(ReviewAction.EXPORT))
        assertFalse(ReviewAction.EXPORT in ReviewActions.more)
        assertFalse(ReviewAction.EXPORT in ReviewActions.row)
        // It does not hang off More: taking More away leaves it where it is.
        assertEquals(1, tapsWithout(ReviewAction.MORE, ReviewAction.EXPORT))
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
