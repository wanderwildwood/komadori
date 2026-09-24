package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * What a scope covers. Every one of these used to be reachable only by working the
 * timing panel on a phone, which is why none of it was covered at all.
 */
class MarksTest {

    @Test fun `a film with no frames names nothing`() {
        assertNull(Marks.range(Scope.FRAME, 0, null, null, 0))
        assertNull(Marks.range(Scope.ALL, 0, 1, 2, 0))
    }

    @Test fun `frame scope is only the frame under review`() {
        assertEquals(2..2, Marks.range(Scope.FRAME, 2, null, null, 8))
    }

    @Test fun `frame scope ignores marks that are still set`() {
        // Marks outlive a scope change, and a hold on "this frame" must not quietly
        // take the whole marked run with it.
        assertEquals(5..5, Marks.range(Scope.FRAME, 5, 1, 3, 8))
    }

    @Test fun `all scope is every frame`() {
        assertEquals(0..7, Marks.range(Scope.ALL, 3, null, null, 8))
    }

    @Test fun `a marked run includes both ends`() {
        assertEquals(1..3, Marks.range(Scope.RANGE, 0, 1, 3, 8))
    }

    @Test fun `marks made backwards name the same run`() {
        // Scrubbing right to left sets markIn after markOut. Without the normalising
        // this is an empty range and the edit silently does nothing.
        assertEquals(1..3, Marks.range(Scope.RANGE, 0, 3, 1, 8))
    }

    @Test fun `one mark at the start runs to the end of the film`() {
        assertEquals(2..7, Marks.range(Scope.RANGE, 0, 2, null, 8))
    }

    @Test fun `one mark at the end runs from the start of the film`() {
        assertEquals(0..4, Marks.range(Scope.RANGE, 0, null, 4, 8))
    }

    @Test fun `a run of one frame is a run of one frame`() {
        assertEquals(3..3, Marks.range(Scope.RANGE, 0, 3, 3, 8))
    }

    @Test fun `no marks at all is the whole film`() {
        assertEquals(0..7, Marks.range(Scope.RANGE, 0, null, null, 8))
    }

    @Test fun `a one frame film is covered by every scope`() {
        assertEquals(0..0, Marks.range(Scope.FRAME, 0, null, null, 1))
        assertEquals(0..0, Marks.range(Scope.ALL, 0, null, null, 1))
        assertEquals(0..0, Marks.range(Scope.RANGE, 0, null, null, 1))
    }
}
