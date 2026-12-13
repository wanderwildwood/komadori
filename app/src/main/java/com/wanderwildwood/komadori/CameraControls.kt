package com.wanderwildwood.komadori

/**
 * The camera screen's two states, as rules that can be tested off the phone.
 *
 * Hidden (the default) leaves the picture, the shutter, a Controls button and the frame
 * count. Everything else is one tap away under Controls. What must still reach the
 * animator while the controls are hidden -- a warning, a running interval, a battery or a
 * card about to run out, the answer to something they just did -- comes up as the status
 * line, quietly, and goes again.
 */
object CameraControls {

    /** The stored choice: the key, and the value for each state. Hidden unless chosen. */
    const val PREF_KEY = "controlsShown"
    const val HIDDEN = 0
    const val SHOWN = 1

    fun shownFrom(stored: Int): Boolean = stored == SHOWN

    /** How long a message that answers an action stays up while the controls are hidden. */
    const val NOTICE_MS = 4000L

    /** At or under this battery percentage the battery line comes up while hidden. */
    const val LOW_BATTERY = 15

    /** Under this many frames left (battery or card) the battery line comes up while hidden. */
    const val LOW_FRAMES = 100L

    /**
     * Whether the battery and card line needs to be seen: the battery low ([battery] -1 when
     * unknown), or fewer than [LOW_FRAMES] frames left by whichever runs out first.
     */
    fun lowHeadroom(battery: Int, framesLeft: Long): Boolean =
        (battery in 0..LOW_BATTERY) || (framesLeft in 0 until LOW_FRAMES)

    /**
     * Whether the status line stands over the picture while the controls are hidden.
     *
     * @param now the clock [noticeUntil] and [warningUntil] are on
     * @param noticeUntil until when a message that answers an action is owed the screen
     * @param warningUntil until when a warning holds the line
     * @param text what the line says now: a ⚠ in it is a standing warning (a reshoot armed,
     *   raw refused, a size the lens cannot shoot, the timing not saved)
     * @param intervalRunning an unattended run is taking frames
     */
    fun noticeShown(
        now: Long, noticeUntil: Long, warningUntil: Long, text: CharSequence, intervalRunning: Boolean,
    ): Boolean = now < noticeUntil || now < warningUntil || text.contains('⚠') || intervalRunning
}
