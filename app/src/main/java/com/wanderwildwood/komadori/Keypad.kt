package com.wanderwildwood.komadori

import android.view.KeyEvent

/**
 * Dragonframe's Bluetooth keypad, and any numeric keypad laid out like it (12-15).
 *
 * The keypad is an ordinary numeric keypad to the phone; Dragonframe gives its keys
 * these jobs (its guide's keypad map), and Stop Motion follows the same map so a hand
 * that knows one knows the other. Enter is the shutter, and stays with the other
 * shutter keys in CaptureActivity.
 *
 * Only the map and the small rules live here, so they are tested off the phone.
 */
object Keypad {

    enum class Key {
        STEP_BACK, STEP_FORWARD, LIVE, PLAY, LIVE_TOGGLE, AUTO_TOGGLE, SHORT_PLAY, LOOP,
        CUT_BACK, DELETE, BLACK, HIGH_RES, ONION_UP, ONION_DOWN, MUTE,
    }

    /**
     * The job of a key, or null for one the keypad does not use. The digits of a
     * keyboard's top row count as the keypad's, since a keypad with Num Lock in an odd
     * state, or a phone keyboard, may send those instead.
     */
    fun keyFor(code: Int, arrows: Boolean = false): Key? =
        (if (arrows) arrowKeyFor(code) else null) ?: when (code) {
        KeyEvent.KEYCODE_NUMPAD_1, KeyEvent.KEYCODE_1 -> Key.STEP_BACK
        KeyEvent.KEYCODE_NUMPAD_2, KeyEvent.KEYCODE_2 -> Key.STEP_FORWARD
        KeyEvent.KEYCODE_NUMPAD_3, KeyEvent.KEYCODE_3 -> Key.LIVE
        KeyEvent.KEYCODE_NUMPAD_0, KeyEvent.KEYCODE_0 -> Key.PLAY
        KeyEvent.KEYCODE_NUMPAD_4, KeyEvent.KEYCODE_4 -> Key.AUTO_TOGGLE
        KeyEvent.KEYCODE_NUMPAD_5, KeyEvent.KEYCODE_5 -> Key.LIVE_TOGGLE
        KeyEvent.KEYCODE_NUMPAD_6, KeyEvent.KEYCODE_6 -> Key.SHORT_PLAY
        KeyEvent.KEYCODE_NUMPAD_7, KeyEvent.KEYCODE_7 -> Key.BLACK
        KeyEvent.KEYCODE_NUMPAD_8, KeyEvent.KEYCODE_8 -> Key.LOOP
        KeyEvent.KEYCODE_NUMPAD_9, KeyEvent.KEYCODE_9 -> Key.CUT_BACK
        KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL -> Key.DELETE
        KeyEvent.KEYCODE_NUMPAD_DOT, KeyEvent.KEYCODE_PERIOD -> Key.HIGH_RES
        KeyEvent.KEYCODE_NUMPAD_ADD, KeyEvent.KEYCODE_PLUS -> Key.ONION_UP
        KeyEvent.KEYCODE_NUMPAD_SUBTRACT, KeyEvent.KEYCODE_MINUS -> Key.ONION_DOWN
        KeyEvent.KEYCODE_NUMPAD_DIVIDE, KeyEvent.KEYCODE_SLASH -> Key.MUTE
        else -> null
    }

    /**
     * The keypad's own Num Lock button flips it into a second mode, where each digit
     * sends the navigation key printed under it on a computer keypad (7 Home, 8 Up, 9
     * Page Up, 4 Left, 6 Right, 1 End, 2 Down, 3 Page Down, 0 Insert, . Delete). A
     * bumped Num Lock must not leave the keys dead in the middle of a shoot, so these
     * count as the digits too, but only from the Dragonframe keypad: a real keyboard's
     * arrows keep their own meaning.
     */
    private fun arrowKeyFor(code: Int): Key? = when (code) {
        KeyEvent.KEYCODE_MOVE_END -> Key.STEP_BACK
        KeyEvent.KEYCODE_DPAD_DOWN -> Key.STEP_FORWARD
        KeyEvent.KEYCODE_PAGE_DOWN -> Key.LIVE
        KeyEvent.KEYCODE_INSERT -> Key.PLAY
        KeyEvent.KEYCODE_DPAD_LEFT -> Key.AUTO_TOGGLE
        KeyEvent.KEYCODE_DPAD_RIGHT -> Key.SHORT_PLAY
        KeyEvent.KEYCODE_MOVE_HOME -> Key.BLACK
        KeyEvent.KEYCODE_DPAD_UP -> Key.LOOP
        KeyEvent.KEYCODE_PAGE_UP -> Key.CUT_BACK
        // The dot's Delete in this mode; the keypad's own bs key sends DEL in both.
        KeyEvent.KEYCODE_FORWARD_DEL -> Key.HIGH_RES
        else -> null
    }

    /**
     * The Dragonframe keypad (DFB-02): "DFB-02 Keyboard" over Bluetooth; over its USB
     * cord it names only its chip, so it is known there by its USB ids.
     */
    fun isDragonframe(name: String?, vendorId: Int, productId: Int): Boolean =
        name?.startsWith("DFB") == true || (vendorId == 0x05A4 && productId == 0xFB02)

    /**
     * Keys the keypad sends that mean nothing here and must say nothing either. The
     * DFB-02 wraps every digit in a Num Lock press either side, to make sure the
     * computer's Num Lock is on; left to the "unhandled key" note, each digit's own
     * note was covered a second later.
     */
    fun ignored(code: Int): Boolean = code == KeyEvent.KEYCODE_NUM_LOCK

    /**
     * Where the step keys have taken the camera screen: a frame of the film shown over
     * the live picture, or the live picture itself (null), which is the frame after
     * the last, as in Dragonframe.
     */
    class Stepper {
        /** The frame shown, or null for live. */
        var at: Int? = null
            private set

        val live get() = at == null

        /** Back one frame from where it is; from live, the last frame. Null when there are none. */
        fun back(count: Int): Int? {
            if (count <= 0) { at = null; return null }
            at = ((at ?: count) - 1).coerceIn(0, count - 1)
            return at
        }

        /** Forward one frame; past the last frame is live again. */
        fun forward(count: Int): Int? {
            val a = at ?: return null
            at = if (a + 1 >= count) null else a + 1
            return at
        }

        fun toLive() { at = null }

        /** After the film changed: a frame that is no longer there means live. */
        fun fit(count: Int) { at?.let { if (it >= count) at = null } }
    }

    /**
     * Delete needs a second press, as on Dragonframe's keypad: the first only says what
     * the second would do. The second must come within [windowMs] and be meant for the
     * same thing ([what]); anything else starts over.
     */
    class DoublePress(private val windowMs: Long = 2000L) {
        private var armedAt = -1L
        private var armedFor: Any? = null

        /** True when this press is the second; false when it only armed. */
        fun press(now: Long, what: Any?): Boolean {
            val second = armedAt >= 0 && now - armedAt <= windowMs && what == armedFor
            if (second) { reset(); return true }
            armedAt = now
            armedFor = what
            return false
        }

        fun reset() { armedAt = -1L; armedFor = null }
    }

    /** Auto-toggle's speeds: how long each side shows, slowest first. */
    val TOGGLE_MS = listOf(1000L, 700L, 500L, 350L, 250L)
    const val TOGGLE_DEFAULT = 2

    /** A step key while auto-toggle runs changes its speed: back slower, forward faster. */
    fun toggleSpeed(now: Int, faster: Boolean): Int =
        (now + if (faster) 1 else -1).coerceIn(0, TOGGLE_MS.lastIndex)

    /** Onion strength, in percent, moved by + and -; at the bottom - turns it off. */
    const val ONION_STEP = 10

    /** The next strength, or null when - goes below the lowest and the onion goes off. */
    fun onionAfter(percent: Int, up: Boolean): Int? {
        val next = percent + if (up) ONION_STEP else -ONION_STEP
        return if (next < ONION_STEP) null else next.coerceAtMost(100)
    }
}
