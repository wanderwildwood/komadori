package com.wanderwildwood.komadori

import android.content.Context
import android.content.SharedPreferences

/**
 * The way out of Do Not Disturb for a crash or a kill. [Quiet] ends its rule's quiet when
 * the app leaves the front, but a crash ends the process without that, and the phone then
 * stayed silenced until komadori happened to be opened again, which after a crash it may
 * not be. So the process's last word on an uncaught exception is to end it the same way,
 * then hand the exception on as before. A kill from outside (a force stop, the battery)
 * cannot be caught; that one is ended as the next process starts, before anything else.
 */
object QuietOnCrash {

    @Volatile private var installed = false

    /** Once per process, whichever activity asks first. [prefs] holds the rule's id. */
    fun install(context: Context, prefs: SharedPreferences) {
        if (installed) return
        installed = true
        val app = context.applicationContext
        // A quiet a kill left behind ends here; the app turns it on again as it comes to
        // the front, if the switch is on.
        runCatching { Quiet(app, prefs).leave() }
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // commit, not apply: the process is about to end, and a write still queued goes with it.
            runCatching { Quiet(app, prefs, commit = true).leave() }
            before?.uncaughtException(thread, error)
        }
    }
}
