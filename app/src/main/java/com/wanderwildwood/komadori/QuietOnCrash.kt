package com.wanderwildwood.komadori

import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences

/**
 * The way out of Do Not Disturb for a crash. [Quiet] is put back when the app leaves the
 * front, but a crash ends the process without that, and the phone then stayed silenced
 * until komadori happened to be opened again, which after a crash it may not be. So the
 * process's last word on an uncaught exception is to finish the way out by [Quiet]'s own
 * rule, then hand the exception on as before. A kill from outside (a force stop, the
 * battery) cannot be caught; that one is still put back the next time the app opens.
 */
object QuietOnCrash {

    @Volatile private var installed = false

    /** Once per process, whichever activity asks first. [prefs] holds "quietHeld". */
    fun install(context: Context, prefs: SharedPreferences) {
        if (installed) return
        installed = true
        val app = context.applicationContext
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { putBack(app, prefs) }
            before?.uncaughtException(thread, error)
        }
    }

    private fun putBack(app: Context, prefs: SharedPreferences) {
        val nm = app.getSystemService(NotificationManager::class.java) ?: return
        // commit, not apply: the process is about to end, and a write still queued goes with it.
        val quiet = Quiet(prefs.getInt(KEY, Quiet.NOT_OURS)) { prefs.edit().putInt(KEY, it).commit() }
        quiet.leave(nm.isNotificationPolicyAccessGranted, nm.currentInterruptionFilter)
            ?.let { nm.setInterruptionFilter(it) }
    }

    const val KEY = "quietHeld"
}
