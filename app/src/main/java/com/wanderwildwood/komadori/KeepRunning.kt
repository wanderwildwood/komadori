package com.wanderwildwood.komadori

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager
import android.util.Log

/**
 * Keeps an export going after komadori is left. The film is not made here: this only stands, with a
 * quiet notification, while one is being made. An app that has been left is paused within seconds
 * otherwise, and a phone call would stop a long export for good.
 */
class KeepRunning : Service() {
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.keep_channel), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
        )
        val open = PendingIntent.getActivity(
            this, 0, packageManager.getLaunchIntentForPackage(packageName) ?: Intent(), PendingIntent.FLAG_IMMUTABLE,
        )
        startForeground(
            NOTIFICATION,
            Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(getString(R.string.keep_text))
                .setContentIntent(open)
                .setOngoing(true)
                .build(),
        )
        wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "komadori:export").apply { acquire(LONGEST_MS) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (exports <= 0) stopSelf()
        return START_NOT_STICKY
    }

    /** Android 15 and later allows such a service some hours a day; the export then goes on while komadori is open. */
    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    override fun onDestroy() {
        up = false
        wake?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "export"
        private const val NOTIFICATION = 71
        private const val LONGEST_MS = 3 * 60 * 60_000L

        /** Exports going on. Read and written on the main thread only, as is [up]. */
        private var exports = 0
        private var up = false

        /** An export begins; called with komadori on screen. */
        fun begin(context: Context) {
            exports++
            if (up) return
            try {
                context.applicationContext.startForegroundService(Intent(context.applicationContext, KeepRunning::class.java))
                up = true
            } catch (e: IllegalStateException) {
                Log.w("KeepRunning", "not started", e)
            }
        }

        /** An export ended, however it ended. The start asks again for the count, so it is never stopped before it has stood. */
        fun end(context: Context) {
            exports = (exports - 1).coerceAtLeast(0)
            if (exports > 0 || !up) return
            try {
                context.applicationContext.startService(Intent(context.applicationContext, KeepRunning::class.java))
            } catch (e: IllegalStateException) {
                context.applicationContext.stopService(Intent(context.applicationContext, KeepRunning::class.java))
            }
        }
    }
}
