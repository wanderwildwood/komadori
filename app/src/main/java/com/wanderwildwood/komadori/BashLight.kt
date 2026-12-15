package com.wanderwildwood.komadori

/**
 * Bash light: the phone's torch lights the set while the animator works between shots,
 * and is dark for each shot itself (the camera does that part, see CameraController).
 *
 * This is only when the light should be lit. After [SLEEP_MS] with no shot and no touch
 * it goes out on its own, to spare the battery and the heat of a light left burning by a
 * rig nobody is at; the next shot or touch lights it again.
 *
 * The scheduling is handed in, so the rules can be tested without a looper or a camera.
 */
class BashLight(
    private val post: (Runnable, Long) -> Unit,
    private val cancel: (Runnable) -> Unit,
    /** Ask the camera for the light, or for none. Called only on a change. */
    private val light: (Boolean) -> Unit,
    /** Told when the light went out by itself, so the screen can say how to bring it back. */
    private val slept: () -> Unit = {},
) {
    companion object {
        /** Two minutes without a shot or a touch. */
        const val SLEEP_MS = 120_000L
    }

    /** Switched on in Tools. Stays on through a sleep: only the light goes out. */
    var on = false
        private set

    /** Out by itself after a quiet spell, waiting for the next shot or touch. */
    var asleep = false
        private set

    /** Whether the camera has been asked for the light now. */
    val lit get() = on && !asleep

    private val sleep = Runnable {
        if (on && !asleep) {
            asleep = true
            light(false)
            slept()
        }
    }

    fun set(want: Boolean) {
        if (want == on) return
        val wasLit = lit
        on = want
        asleep = false
        cancel(sleep)
        if (on) post(sleep, SLEEP_MS)
        if (lit != wasLit) light(lit)
    }

    /** A shot or a touch: the quiet spell starts again, and a sleeping light wakes. */
    fun stirred() {
        if (!on) return
        cancel(sleep)
        post(sleep, SLEEP_MS)
        if (asleep) {
            asleep = false
            light(true)
        }
    }

    /** The two quiet minutes, passed at once: for the device harness only. */
    internal fun sleepNow() {
        cancel(sleep)
        sleep.run()
    }

    /** The camera is going away (the app left the screen): no timer left behind. */
    fun stop() = cancel(sleep)
}
