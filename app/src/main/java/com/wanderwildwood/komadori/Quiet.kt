package com.wanderwildwood.komadori

/**
 * Do Not Disturb while shooting: a call screen, an alarm or a tapped notification takes
 * the app out of front, and a run ends when it is not in front. So while the app is in
 * front the phone is put into its own Do Not Disturb (the owner's rules for who may
 * still get through), and put back on the way out.
 *
 * This is only the rule for when to change the phone and when to leave it alone; the
 * activity reads and sets the real thing. It changes only a phone that was not quiet,
 * and puts back only what it changed itself and nobody has changed since.
 */
class Quiet(
    held: Int,
    /** Keeps [held] across a kill, so a quiet left behind by one is still put back. */
    private val remember: (Int) -> Unit,
) {
    companion object {
        /** NotificationManager.INTERRUPTION_FILTER_ALL: nothing is held back. */
        const val ALL = 1
        /** NotificationManager.INTERRUPTION_FILTER_PRIORITY: Do Not Disturb, by the owner's rules. */
        const val PRIORITY = 2
        const val NOT_OURS = 0
    }

    /** What the phone was on before this changed it, or [NOT_OURS] while it has not. */
    var held = held
        private set

    /**
     * The app came to the front, or the switch moved. [now] is the phone's filter.
     * Returns the filter to set, or null to leave the phone alone.
     */
    fun arrive(on: Boolean, granted: Boolean, now: Int): Int? {
        if (held != NOT_OURS) {
            // Still ours from before (a kill never ran the way out): keep it if it is
            // wanted and still in force, otherwise finish that way out now.
            if (on && granted && now == PRIORITY) return null
            return leave(granted, now)
        }
        if (!on || !granted || now != ALL) return null
        keep(now)
        return PRIORITY
    }

    /** The app left the front, or the switch went off. Returns the filter to put back, or null. */
    fun leave(granted: Boolean, now: Int): Int? {
        if (held == NOT_OURS) return null
        val back = held
        keep(NOT_OURS)
        // Changed by the owner meanwhile, or no longer ours to change: theirs stands.
        return if (granted && now == PRIORITY) back else null
    }

    private fun keep(v: Int) {
        held = v
        remember(v)
    }
}
