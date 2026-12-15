package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BashLightTest {

    private class Clock {
        var now = 0L
        val due = mutableMapOf<Runnable, Long>()
        fun post(r: Runnable, ms: Long) { due[r] = now + ms }
        fun cancel(r: Runnable) { due.remove(r) }
        fun pass(ms: Long) {
            now += ms
            due.filterValues { it <= now }.keys.toList().forEach { due.remove(it); it.run() }
        }
    }

    private val clock = Clock()
    private val asked = mutableListOf<Boolean>()
    private var slept = 0
    private val bash = BashLight(clock::post, clock::cancel, { asked += it }, { slept++ })

    @Test fun switchingItOnLightsItAndOffPutsItOut() {
        bash.set(true)
        assertTrue(bash.lit)
        bash.set(false)
        assertFalse(bash.lit)
        assertEquals(listOf(true, false), asked)
        assertTrue("no timer left behind", clock.due.isEmpty())
    }

    @Test fun itGoesOutAfterTwoQuietMinutesAndSaysSo() {
        bash.set(true)
        clock.pass(BashLight.SLEEP_MS - 1)
        assertTrue(bash.lit)
        clock.pass(1)
        assertFalse(bash.lit)
        assertTrue("still switched on in Tools", bash.on)
        assertEquals(listOf(true, false), asked)
        assertEquals(1, slept)
    }

    @Test fun aShotOrATouchStartsTheTwoMinutesAgain() {
        bash.set(true)
        clock.pass(90_000)
        bash.stirred()
        clock.pass(90_000)
        assertTrue(bash.lit)
        clock.pass(30_000)
        assertFalse(bash.lit)
    }

    @Test fun theNextTouchAfterASleepLightsItAgain() {
        bash.set(true)
        clock.pass(BashLight.SLEEP_MS)
        bash.stirred()
        assertTrue(bash.lit)
        assertEquals(listOf(true, false, true), asked)
        clock.pass(BashLight.SLEEP_MS)
        assertFalse("and it can sleep again", bash.lit)
    }

    @Test fun switchedOffNothingLightsIt() {
        bash.stirred()
        clock.pass(BashLight.SLEEP_MS * 3)
        assertFalse(bash.lit)
        assertTrue(asked.isEmpty())
        assertTrue(clock.due.isEmpty())
    }

    @Test fun switchingOffWhileAsleepAsksForNothingMore() {
        bash.set(true)
        clock.pass(BashLight.SLEEP_MS)
        bash.set(false)
        assertEquals(listOf(true, false), asked)
        assertFalse(bash.asleep)
    }

    @Test fun stopLeavesNoTimer() {
        bash.set(true)
        bash.stop()
        assertTrue(clock.due.isEmpty())
    }
}
