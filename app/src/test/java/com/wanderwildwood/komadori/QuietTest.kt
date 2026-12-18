package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QuietTest {

    private val kept = mutableListOf<Int>()
    private fun quiet(held: Int = Quiet.NOT_OURS) = Quiet(held) { kept += it }

    @Test fun aPhoneThatWasNotQuietGoesQuietAndComesBack() {
        val q = quiet()
        assertEquals(Quiet.PRIORITY, q.arrive(on = true, granted = true, now = Quiet.ALL))
        assertEquals(Quiet.ALL, q.held)
        assertEquals(Quiet.ALL, q.leave(granted = true, now = Quiet.PRIORITY))
        assertEquals(Quiet.NOT_OURS, q.held)
        assertEquals(listOf(Quiet.ALL, Quiet.NOT_OURS), kept)
    }

    @Test fun switchedOffItTouchesNothing() {
        val q = quiet()
        assertNull(q.arrive(on = false, granted = true, now = Quiet.ALL))
        assertNull(q.leave(granted = true, now = Quiet.ALL))
        assertEquals(emptyList<Int>(), kept)
    }

    @Test fun withoutTheOwnersLeaveItTouchesNothing() {
        val q = quiet()
        assertNull(q.arrive(on = true, granted = false, now = Quiet.ALL))
        assertEquals(Quiet.NOT_OURS, q.held)
    }

    @Test fun aPhoneAlreadyQuietIsLeftAsItIsBothWays() {
        for (theirs in listOf(Quiet.PRIORITY, 3, 4)) {
            val q = quiet()
            assertNull(q.arrive(on = true, granted = true, now = theirs))
            assertNull(q.leave(granted = true, now = theirs))
        }
    }

    @Test fun whatTheOwnerChangedMeanwhileStands() {
        // Switched Do Not Disturb off by hand, or to total silence, while shooting.
        for (theirs in listOf(Quiet.ALL, 3, 4)) {
            val q = quiet()
            q.arrive(on = true, granted = true, now = Quiet.ALL)
            assertNull(q.leave(granted = true, now = theirs))
            assertEquals(Quiet.NOT_OURS, q.held)
        }
    }

    @Test fun leaveTakenAwayMeanwhileIsNotUsed() {
        val q = quiet()
        q.arrive(on = true, granted = true, now = Quiet.ALL)
        assertNull(q.leave(granted = false, now = Quiet.PRIORITY))
        assertEquals(Quiet.NOT_OURS, q.held)
    }

    @Test fun comingBackTwiceDoesNotForgetWhatWasThereBefore() {
        val q = quiet()
        q.arrive(on = true, granted = true, now = Quiet.ALL)
        assertNull(q.arrive(on = true, granted = true, now = Quiet.PRIORITY))
        assertEquals(Quiet.ALL, q.leave(granted = true, now = Quiet.PRIORITY))
    }

    @Test fun aQuietLeftBehindByAKillIsKeptWhenStillWanted() {
        val q = quiet(held = Quiet.ALL)
        assertNull(q.arrive(on = true, granted = true, now = Quiet.PRIORITY))
        assertEquals(Quiet.ALL, q.leave(granted = true, now = Quiet.PRIORITY))
    }

    @Test fun aQuietLeftBehindByAKillIsPutBackWhenTheSwitchIsOff() {
        val q = quiet(held = Quiet.ALL)
        assertEquals(Quiet.ALL, q.arrive(on = false, granted = true, now = Quiet.PRIORITY))
        assertEquals(Quiet.NOT_OURS, q.held)
    }

    @Test fun afterAKillTheOwnersOwnChangeStandsAndTheNextVisitStartsClean() {
        val q = quiet(held = Quiet.ALL)
        // The owner switched it off after the kill: nothing to put back, and nothing
        // is set on this arrival; the one after it starts as any other.
        assertNull(q.arrive(on = true, granted = true, now = Quiet.ALL))
        assertEquals(Quiet.NOT_OURS, q.held)
        assertEquals(Quiet.PRIORITY, q.arrive(on = true, granted = true, now = Quiet.ALL))
    }
}
