package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuietTest {

    private val mine = "condition://com.wanderwildwood.komadori/shooting"

    @Test fun theSavedRuleIsKeptWhenItIsStillThere() {
        val p = QuietRules.pick("a", mapOf("a" to mine), mine)
        assertEquals("a", p.keep)
        assertEquals(emptyList<String>(), p.drop)
    }

    @Test fun aLostIdFindsTheRuleAgainRatherThanMakingAnother() {
        val p = QuietRules.pick(null, mapOf("b" to mine), mine)
        assertEquals("b", p.keep)
        assertEquals(emptyList<String>(), p.drop)
    }

    @Test fun aRuleTakenAwayLeavesNothingToKeep() {
        // Leave withdrawn: Android removed the rule, and the saved id points at nothing.
        val p = QuietRules.pick("a", emptyMap(), mine)
        assertNull(p.keep)
        assertEquals(emptyList<String>(), p.drop)
    }

    @Test fun copiesAreDroppedAndTheSavedOneKept() {
        val p = QuietRules.pick("c", mapOf("a" to mine, "c" to mine, "b" to mine), mine)
        assertEquals("c", p.keep)
        assertEquals(listOf("a", "b"), p.drop)
    }

    @Test fun rulesUnderAnotherConditionAreNeverTouched() {
        // Such as the rule Android 15 made for 0.33.0's own filter changes.
        val p = QuietRules.pick("x", mapOf("x" to "condition://android/other", "y" to null), mine)
        assertNull(p.keep)
        assertEquals(emptyList<String>(), p.drop)
    }

    @Test fun aFilterLeftBy0330IsPutBackWhenStillInForce() {
        assertEquals(QuietPutBack.ALL,
            QuietPutBack.back(QuietPutBack.ALL, granted = true, now = QuietPutBack.PRIORITY))
    }

    @Test fun whatTheOwnerChangedSince0330LeftItStands() {
        for (theirs in listOf(QuietPutBack.ALL, 3, 4)) {
            assertNull(QuietPutBack.back(QuietPutBack.ALL, granted = true, now = theirs))
        }
    }

    @Test fun nothingSavedOrNoLeaveMeansNothingIsWritten() {
        assertNull(QuietPutBack.back(QuietPutBack.NOT_OURS, granted = true, now = QuietPutBack.PRIORITY))
        assertNull(QuietPutBack.back(QuietPutBack.ALL, granted = false, now = QuietPutBack.PRIORITY))
    }

    @Test fun aRuleNamingTheCameraScreenIsPointedAtTheOpener() {
        val opener = "com.wanderwildwood.komadori.QuietRuleActivity"
        assertTrue(QuietRules.staleOpener("com.wanderwildwood.komadori.CaptureActivity", opener))
        assertFalse(QuietRules.staleOpener(opener, opener))
        assertFalse(QuietRules.staleOpener(null, opener))
    }
}
