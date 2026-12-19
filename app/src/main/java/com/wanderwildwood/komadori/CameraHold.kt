package com.wanderwildwood.komadori

/**
 * How the exposure lock is held on the lens that is open.
 *
 * The lock pins literal numbers -- shutter, ISO, white-balance gains -- with the
 * camera's own exposure and colour switched off. That needs the lens to list the
 * MANUAL_SENSOR capability. A lens without it (common on budget phones, and on some
 * ultrawide and tele sub-cameras) is not obliged to honour those numbers, so the lock
 * read as held while the exposure went on floating. There the camera is asked to hold
 * its own exposure and colour instead (CONTROL_AE_LOCK and CONTROL_AWB_LOCK), and the
 * lock says so rather than showing numbers nothing is pinned to.
 */
enum class LockKind {
    /** Literal shutter, ISO and colour, with the camera's own exposure switched off. */
    PINNED,
    /** The camera's own exposure and colour lock, held across shots. */
    CAMERA_HOLD,
    /** Neither: the lens cannot be locked, and Lock answers that it could not. */
    NONE,
}

/** The decisions about a camera's own hold, kept apart from Camera2 so they can be tested. */
object CameraHold {

    /**
     * The kind of lock a lens can take.
     *
     * A lens with manual sensor control keeps the pinned lock exactly as before, even
     * though it would also take a camera hold: pinned numbers are what make a film shot
     * across a pause come back at the same exposure. Without it, the camera's own locks
     * are the next best thing, but only when the exposure lock is among them: a hold on
     * exposure alone still stops the flicker that is the worst of the drift, and the
     * colour lock is taken along with it where the lens offers one. A colour lock on its
     * own would leave the exposure floating under a lock that reads as held, so such a
     * lens is treated as one that cannot lock at all.
     */
    fun kindFor(manualSensor: Boolean, aeLockAvailable: Boolean, awbLockAvailable: Boolean): LockKind =
        when {
            manualSensor -> LockKind.PINNED
            aeLockAvailable -> LockKind.CAMERA_HOLD
            else -> LockKind.NONE
        }

    /**
     * How a lock kept across a reopen, or written in the film's timing.txt, goes back
     * onto a lens of [lens] kind.
     *
     * Pinned numbers on a lens that holds by itself become a hold: the numbers cannot
     * be set there, and a film moved between phones can name a lens id the other
     * phone also has. A camera's hold onto a lens that pins has no numbers to pin, so
     * it is not put back, and the animator is told; that only happens to a film moved
     * between phones. A lens that cannot lock takes nothing.
     */
    fun restoreAs(lens: LockKind, heldByCamera: Boolean): LockKind = when (lens) {
        LockKind.PINNED -> if (heldByCamera) LockKind.NONE else LockKind.PINNED
        LockKind.CAMERA_HOLD -> LockKind.CAMERA_HOLD
        LockKind.NONE -> LockKind.NONE
    }

    /**
     * Whether Shutter, ISO, Warmth and the exposure passes can act: they move the
     * pinned numbers, so they need a lock and one that has numbers to move.
     */
    fun trimsAllowed(locked: Boolean, heldByCamera: Boolean): Boolean = locked && !heldByCamera

    /**
     * Whether the camera's own exposure has settled on the scene, from its reported AE
     * state ([aeState] is null where the camera reports none).
     *
     * A hold taken on a session just made would freeze the first guess, often far too
     * dark, so the hold waits for this first. FLASH_REQUIRED counts as settled: it means
     * the scene is dark and the exposure has gone as far as it will.
     */
    fun settled(aeState: Int?): Boolean =
        aeState == null || aeState == AE_STATE_CONVERGED || aeState == AE_STATE_LOCKED ||
            aeState == AE_STATE_FLASH_REQUIRED

    // CaptureResult's values, written out so this can be tested off the device.
    const val AE_STATE_CONVERGED = 2
    const val AE_STATE_LOCKED = 3
    const val AE_STATE_FLASH_REQUIRED = 4
}
