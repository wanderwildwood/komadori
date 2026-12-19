package com.wanderwildwood.komadori

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * What the phone's Do Not Disturb settings open when komadori's rule is tapped there. It
 * shows nothing: it brings the app's one camera screen to the front and goes.
 *
 * The rule named CaptureActivity itself at first. Settings opens a rule's activity as a new
 * task with an intent of its own, and as that is not the intent the app's task was started
 * with, Android laid a second camera screen over the first, both holding the same film.
 * Pressing Back then showed the first one with its old frames, marks and history while the
 * second may already have saved changes. Here the camera screen is asked for as the
 * launcher asks for it, so Android finds the task it started and brings that forward; and
 * if the task's root is something else, the camera screen already in it is moved to the top
 * rather than made again. With no task at all a new one starts, rooted as the launcher's.
 */
class QuietRuleActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val open = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setClass(this, CaptureActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        runCatching { startActivity(open) }
        finish()
    }
}
