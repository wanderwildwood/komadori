package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnionLensTest {
    @Test fun theSameLensIsNotAnother() {
        assertFalse(OnionLens.other(23, 23))
        // Rounding between the label and what the camera writes.
        assertFalse(OnionLens.other(23, 24))
        assertFalse(OnionLens.other(27, 26))
    }

    @Test fun realLensesAreTold() {
        assertTrue(OnionLens.other(14, 23))
        assertTrue(OnionLens.other(75, 23))
        assertTrue(OnionLens.other(24, 35))
    }

    @Test fun aRealFocalLengthIsMatchedToThisPhonesLens() {
        val xiaomi = listOf(8.71f to 23, 2.13f to 14, 19.9f to 75)
        assertEquals(23, OnionLens.match(8.71, xiaomi))
        assertEquals(75, OnionLens.match(19.8, xiaomi))
        assertEquals(null, OnionLens.match(5.0, xiaomi))
        assertEquals(null, OnionLens.match(0.0, xiaomi))
    }

    @Test fun unknownChangesNothing() {
        assertFalse(OnionLens.other(null, 23))
        assertFalse(OnionLens.other(23, null))
        assertFalse(OnionLens.other(0, 23))
    }
}
