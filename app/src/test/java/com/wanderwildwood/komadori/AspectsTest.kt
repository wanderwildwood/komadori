package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AspectsTest {
    private fun name(i: Int) = Aspects.ALL[i].first

    @Test fun theNewShapesAreThere() {
        val names = Aspects.ALL.map { it.first }
        assertTrue(names.containsAll(listOf("off", "16:9", "1.85:1", "2.39:1", "4:3", "1:1", "4:5", "9:16")))
        assertEquals(names.size, names.toSet().size)
    }

    @Test fun anOldRememberedPlaceKeepsItsShape() {
        // The list before 12-15: off, 16:9, 2.39:1, 4:3, 1:1.
        assertEquals("off", name(Aspects.indexFor(null, 0)))
        assertEquals("16:9", name(Aspects.indexFor(null, 1)))
        assertEquals("2.39:1", name(Aspects.indexFor(null, 2)))
        assertEquals("4:3", name(Aspects.indexFor(null, 3)))
        assertEquals("1:1", name(Aspects.indexFor(null, 4)))
        assertEquals("off", name(Aspects.indexFor(null, 99)))
    }

    @Test fun aRememberedNameWins() {
        assertEquals("9:16", name(Aspects.indexFor("9:16", 2)))
        assertEquals("off", name(Aspects.indexFor("no such shape", 2)))
    }

    @Test fun uprightShapesCropATallEvenSlice() {
        val nine = Mp4Plan.deliverySize(Mp4Plan.Dims(4032, 3024), 9f / 16f)
        assertEquals(3024, nine.h)
        assertEquals(1701, nine.w)
        val fourFive = Mp4Plan.deliverySize(Mp4Plan.Dims(4032, 3024), 4f / 5f)
        assertEquals(3024, fourFive.h)
        assertEquals(2419, fourFive.w)
        val cinema = Mp4Plan.deliverySize(Mp4Plan.Dims(4032, 3024), 1.85f)
        assertEquals(4032, cinema.w)
        assertEquals(2179, cinema.h)
    }
}
