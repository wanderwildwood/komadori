package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TestShotsTest {

    @Test fun twentyOrFewerAreAllKept() {
        val names = (1..20).map { TestShots.name(1_700_000_000_000L + it) }
        assertTrue(TestShots.toRemove(names).isEmpty())
        assertTrue(TestShots.toRemove(emptyList()).isEmpty())
    }

    @Test fun theOldestGoFirst() {
        // Shuffled, as a folder listing comes back in no promised order.
        val names = (1..25).map { TestShots.name(1_700_000_000_000L + it * 1000) }.shuffled(java.util.Random(7))
        val gone = TestShots.toRemove(names)
        assertEquals((1..5).map { TestShots.name(1_700_000_000_000L + it * 1000) }.toSet(), gone.toSet())
    }

    @Test fun byTheTimeInTheNameNotItsLength() {
        // A shorter number is an older shot, though it sorts after as text.
        val names = listOf("test_999.jpg", "test_1000.jpg")
        assertEquals(listOf("test_999.jpg"), TestShots.toRemove(names, keep = 1))
    }

    @Test fun onlyItsOwnNamesAreEverChosen() {
        val others = listOf("frame_0001.jpg", "test_1.jpg.bak", "test_.jpg", "test_12.png",
            "notes.txt", "Test_5.jpg", "test_1x.jpg", "test_99999999999999999999.jpg")
        val ours = (1..22).map { TestShots.name(it.toLong()) }
        val gone = TestShots.toRemove(others + ours)
        assertEquals(setOf(TestShots.name(1), TestShots.name(2)), gone.toSet())
        assertTrue(gone.none { it in others })
    }

    @Test fun theNameReadsBack() {
        assertEquals(1_734_567_890_123L, TestShots.takenAt(TestShots.name(1_734_567_890_123L)))
        assertNull(TestShots.takenAt("frame_0001.jpg"))
    }
}
