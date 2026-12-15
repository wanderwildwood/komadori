package com.wanderwildwood.komadori

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeypadTest {

    @Test fun `the keys do what Dragonframe's keypad map says`() {
        val map = mapOf(
            KeyEvent.KEYCODE_NUMPAD_1 to Keypad.Key.STEP_BACK,
            KeyEvent.KEYCODE_NUMPAD_2 to Keypad.Key.STEP_FORWARD,
            KeyEvent.KEYCODE_NUMPAD_3 to Keypad.Key.LIVE,
            KeyEvent.KEYCODE_NUMPAD_0 to Keypad.Key.PLAY,
            KeyEvent.KEYCODE_NUMPAD_4 to Keypad.Key.AUTO_TOGGLE,
            KeyEvent.KEYCODE_NUMPAD_5 to Keypad.Key.LIVE_TOGGLE,
            KeyEvent.KEYCODE_NUMPAD_6 to Keypad.Key.SHORT_PLAY,
            KeyEvent.KEYCODE_NUMPAD_7 to Keypad.Key.BLACK,
            KeyEvent.KEYCODE_NUMPAD_8 to Keypad.Key.LOOP,
            KeyEvent.KEYCODE_NUMPAD_9 to Keypad.Key.CUT_BACK,
            KeyEvent.KEYCODE_DEL to Keypad.Key.DELETE,
            KeyEvent.KEYCODE_NUMPAD_DOT to Keypad.Key.HIGH_RES,
            KeyEvent.KEYCODE_NUMPAD_ADD to Keypad.Key.ONION_UP,
            KeyEvent.KEYCODE_NUMPAD_SUBTRACT to Keypad.Key.ONION_DOWN,
            KeyEvent.KEYCODE_NUMPAD_DIVIDE to Keypad.Key.MUTE,
        )
        for ((code, key) in map) assertEquals("$code", key, Keypad.keyFor(code))
        assertEquals("every job has a key", Keypad.Key.values().toSet(), map.values.toSet())
        // Enter is the shutter's, and Num Lock and * are left alone.
        assertNull(Keypad.keyFor(KeyEvent.KEYCODE_NUMPAD_ENTER))
        assertNull(Keypad.keyFor(KeyEvent.KEYCODE_NUM_LOCK))
        assertNull(Keypad.keyFor(KeyEvent.KEYCODE_NUMPAD_MULTIPLY))
        assertNull(Keypad.keyFor(KeyEvent.KEYCODE_BACK))
        // The top row's digits count as the keypad's.
        assertEquals(Keypad.Key.STEP_BACK, Keypad.keyFor(KeyEvent.KEYCODE_1))
    }

    @Test fun `in its arrow mode the keypad's digits still do their jobs`() {
        val arrows = mapOf(
            KeyEvent.KEYCODE_MOVE_END to Keypad.Key.STEP_BACK,
            KeyEvent.KEYCODE_DPAD_DOWN to Keypad.Key.STEP_FORWARD,
            KeyEvent.KEYCODE_PAGE_DOWN to Keypad.Key.LIVE,
            KeyEvent.KEYCODE_INSERT to Keypad.Key.PLAY,
            KeyEvent.KEYCODE_DPAD_LEFT to Keypad.Key.AUTO_TOGGLE,
            KeyEvent.KEYCODE_DPAD_RIGHT to Keypad.Key.SHORT_PLAY,
            KeyEvent.KEYCODE_MOVE_HOME to Keypad.Key.BLACK,
            KeyEvent.KEYCODE_DPAD_UP to Keypad.Key.LOOP,
            KeyEvent.KEYCODE_PAGE_UP to Keypad.Key.CUT_BACK,
            KeyEvent.KEYCODE_FORWARD_DEL to Keypad.Key.HIGH_RES,
        )
        for ((code, key) in arrows) {
            assertEquals("$code from the keypad", key, Keypad.keyFor(code, arrows = true))
        }
        // From anything else the arrows keep their own meaning, and forward-delete deletes.
        for (code in arrows.keys - KeyEvent.KEYCODE_FORWARD_DEL) assertNull("$code", Keypad.keyFor(code))
        assertEquals(Keypad.Key.DELETE, Keypad.keyFor(KeyEvent.KEYCODE_FORWARD_DEL))
        // The digits themselves are unchanged in either mode, and bs stays Delete.
        assertEquals(Keypad.Key.LOOP, Keypad.keyFor(KeyEvent.KEYCODE_NUMPAD_8, arrows = true))
        assertEquals(Keypad.Key.DELETE, Keypad.keyFor(KeyEvent.KEYCODE_DEL, arrows = true))
    }

    @Test fun `the Dragonframe keypad is known over Bluetooth by name and over USB by its ids`() {
        assertTrue(Keypad.isDragonframe("DFB-02 Keyboard", 0x0A5C, 0x8502))
        assertTrue(Keypad.isDragonframe("SONiX", 0x05A4, 0xFB02))
        assertFalse(Keypad.isDragonframe("SONiX", 0x0C45, 0x7603))
        assertFalse(Keypad.isDragonframe("Keychron K3", 0x05AC, 0x024F))
        assertFalse(Keypad.isDragonframe(null, 0, 0))
    }

    @Test fun `Num Lock is ignored without a word, other strangers are not`() {
        assertTrue(Keypad.ignored(KeyEvent.KEYCODE_NUM_LOCK))
        assertFalse(Keypad.ignored(KeyEvent.KEYCODE_NUMPAD_MULTIPLY))
        assertFalse(Keypad.ignored(KeyEvent.KEYCODE_TAB))
    }

    @Test fun `stepping back from live starts on the last frame and stops at the first`() {
        val s = Keypad.Stepper()
        assertTrue(s.live)
        assertEquals(4, s.back(5))
        assertEquals(3, s.back(5))
        repeat(6) { s.back(5) }
        assertEquals(0, s.at)
    }

    @Test fun `stepping forward past the last frame is live again`() {
        val s = Keypad.Stepper()
        s.back(3); s.back(3)
        assertEquals(1, s.at)
        assertEquals(2, s.forward(3))
        assertNull(s.forward(3))
        assertTrue(s.live)
        assertNull("forward from live stays live", s.forward(3))
    }

    @Test fun `with no frames there is nothing to step to`() {
        val s = Keypad.Stepper()
        assertNull(s.back(0))
        assertTrue(s.live)
    }

    @Test fun `a frame that went away means live`() {
        val s = Keypad.Stepper()
        s.back(5)
        s.fit(4)
        assertTrue(s.live)
        s.back(4); s.back(4)
        s.fit(4)
        assertEquals(2, s.at)
    }

    @Test fun `delete needs a second press within two seconds, for the same frame`() {
        val d = Keypad.DoublePress(2000)
        assertFalse(d.press(0, 7))
        assertTrue(d.press(1500, 7))
        assertFalse("and then starts over", d.press(1600, 7))
        assertFalse("too late", d.press(3700, 7))
        assertTrue(d.press(3800, 7))
        assertFalse(d.press(5000, 7))
        assertFalse("another frame is a first press", d.press(5100, 8))
        d.reset()
        assertFalse(d.press(5200, 8))
    }

    @Test fun `auto-toggle's speed moves one step at a time and stays in range`() {
        assertEquals(Keypad.TOGGLE_DEFAULT + 1, Keypad.toggleSpeed(Keypad.TOGGLE_DEFAULT, faster = true))
        assertEquals(0, Keypad.toggleSpeed(0, faster = false))
        assertEquals(Keypad.TOGGLE_MS.lastIndex, Keypad.toggleSpeed(Keypad.TOGGLE_MS.lastIndex, faster = true))
        assertTrue(Keypad.TOGGLE_MS.zipWithNext().all { (a, b) -> a > b })
    }

    @Test fun `onion strength goes up to full and off below the lowest`() {
        assertEquals(60, Keypad.onionAfter(50, up = true))
        assertEquals(100, Keypad.onionAfter(95, up = true))
        assertEquals(10, Keypad.onionAfter(20, up = false))
        assertNull(Keypad.onionAfter(10, up = false))
    }
}
