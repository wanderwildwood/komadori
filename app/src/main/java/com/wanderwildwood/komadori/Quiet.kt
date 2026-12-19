package com.wanderwildwood.komadori

import android.app.AutomaticZenRule
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.service.notification.Condition

/**
 * Do Not Disturb while shooting: a call screen, an alarm or a tapped notification takes
 * the app out of front, and a run ends when it is not in front. So while the app is in
 * front the phone is quiet, and on the way out it is not, unless something else keeps it so.
 *
 * It is done with a Do Not Disturb rule of komadori's own (an automatic rule, listed in the
 * phone's Do Not Disturb settings under the app's name), whose condition is true while the
 * app is in front and false otherwise. 0.33.0 and earlier set the phone's one interruption
 * filter instead, and Android 12 to 14 cannot tell whose Do Not Disturb that is: leaving the
 * app could switch off the owner's own Do Not Disturb, or a schedule that had begun meanwhile.
 * A rule of our own ends only itself; the owner's switch and schedules are never written.
 * With no Do Not Disturb policy of its own, the rule follows the owner's rules for who may
 * still get through.
 */
class Quiet(
    context: Context,
    private val prefs: SharedPreferences,
    /** On the way out of a crash a write still queued by apply would go with the process. */
    private val commit: Boolean = false,
) {
    private val app = context.applicationContext
    private val nm: NotificationManager? = app.getSystemService(NotificationManager::class.java)

    /** condition://com.wanderwildwood.komadori/shooting, the same id for every install. */
    private val conditionId: Uri = Condition.newId(app).appendPath("shooting").build()

    /** Whether the owner allows the app to change Do Not Disturb at all. */
    fun granted(): Boolean = runCatching { nm?.isNotificationPolicyAccessGranted == true }.getOrDefault(false)

    /** The app came to the front, or the switch went on: quiet if it is wanted and allowed. */
    fun arrive(on: Boolean) {
        putBackOld()
        if (!on || !granted()) {
            end()
            return
        }
        val id = rule(make = true) ?: return
        state(id, Condition.STATE_TRUE)
    }

    /** The app left the front, or a new process starts after a kill: the rule's quiet ends. */
    fun leave() {
        putBackOld()
        end()
    }

    /**
     * The switch went off: the quiet ends and the rule is taken out of the phone's list
     * too, so nothing of komadori's is left in the owner's Do Not Disturb settings.
     */
    fun drop() {
        putBackOld()
        if (!granted()) return
        val id = rule(make = false) ?: return
        state(id, Condition.STATE_FALSE)
        runCatching { nm?.removeAutomaticZenRule(id) }
        save { remove(KEY_RULE) }
    }

    private fun end() {
        // Without the owner's leave Android has already taken the app's rules away.
        if (!granted()) return
        val id = rule(make = false) ?: return
        state(id, Condition.STATE_FALSE)
    }

    private fun state(id: String, state: Int) {
        val summary = app.getString(R.string.quiet_rule_when)
        // SOURCE_CONTEXT on 15 and later: the app's own reading of its situation, not a
        // person's tap, so the system goes on treating a tap in Settings as the owner's word.
        val condition = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM)
            Condition(conditionId, summary, state, Condition.SOURCE_CONTEXT)
        else Condition(conditionId, summary, state)
        runCatching { nm?.setAutomaticZenRuleState(id, condition) }
    }

    /**
     * The id of the app's one rule, found again if the saved id was lost or the rule was
     * taken away (Android removes an app's rules when its leave is withdrawn), and made if
     * [make] and there is none. Copies of it are removed, since Android allows an app only
     * so many rules. Rules of the app's under any other condition are left alone.
     */
    private fun rule(make: Boolean): String? {
        val nm = nm ?: return null
        val stored = prefs.getString(KEY_RULE, null)
        val ours = runCatching { nm.automaticZenRules }.getOrNull() ?: return null
        val pick = QuietRules.pick(stored, ours.mapValues { it.value?.conditionId?.toString() },
            conditionId.toString())
        for (extra in pick.drop) runCatching { nm.removeAutomaticZenRule(extra) }
        val keep = pick.keep
        if (keep != null) {
            if (keep != stored) save { putString(KEY_RULE, keep) }
            ours[keep]?.let { pointAtOpener(nm, keep, it) }
            return keep
        }
        if (stored != null) save { remove(KEY_RULE) }
        if (!make) return null
        val made = runCatching { nm.addAutomaticZenRule(newRule()) }.getOrNull() ?: return null
        save { putString(KEY_RULE, made) }
        return made
    }

    /** What Settings opens when the rule is tapped; see [QuietRuleActivity] for why not the camera screen. */
    private val opener = ComponentName(app, QuietRuleActivity::class.java)

    /**
     * A rule made by a test build before [QuietRuleActivity] named the camera screen itself,
     * which Settings opened as a second copy over the first; it is pointed at the opener.
     */
    private fun pointAtOpener(nm: NotificationManager, id: String, rule: AutomaticZenRule) {
        if (!QuietRules.staleOpener(rule.configurationActivity?.className, opener.className)) return
        rule.configurationActivity = opener
        runCatching { nm.updateAutomaticZenRule(id, rule) }
    }

    private fun newRule(): AutomaticZenRule {
        val name = app.getString(R.string.quiet_rule_name)
        // No condition provider service: the app sets the rule's state itself, which
        // Android allows when the rule names one of the app's activities instead.
        // Settings opens that activity when the rule is tapped there.
        val activity = opener
        val filter = NotificationManager.INTERRUPTION_FILTER_PRIORITY
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            AutomaticZenRule.Builder(name, conditionId)
                .setConfigurationActivity(activity)
                .setType(AutomaticZenRule.TYPE_OTHER)
                .setInterruptionFilter(filter)
                .setTriggerDescription(app.getString(R.string.quiet_rule_when))
                .setManualInvocationAllowed(false)
                .setEnabled(true)
                .build()
        } else {
            AutomaticZenRule(name, null, activity, conditionId, null, filter, true)
        }
    }

    /**
     * 0.33.0 and earlier set the phone's filter itself and saved what it had been under
     * "quietHeld". If a kill left that in force, it is put back once, by the rule it was
     * set under, and the saved state is cleared for good.
     */
    private fun putBackOld() {
        val held = prefs.getInt(KEY_OLD, QuietPutBack.NOT_OURS)
        if (held == QuietPutBack.NOT_OURS) return
        save { remove(KEY_OLD) }
        val nm = nm ?: return
        val now = runCatching { nm.currentInterruptionFilter }.getOrDefault(QuietPutBack.ALL)
        QuietPutBack.back(held, granted(), now)?.let { runCatching { nm.setInterruptionFilter(it) } }
    }

    private inline fun save(change: SharedPreferences.Editor.() -> Unit) {
        val e = prefs.edit()
        e.change()
        if (commit) e.commit() else e.apply()
    }

    companion object {
        /** The id Android gave the app's rule. */
        const val KEY_RULE = "quietRule"
        /** 0.33.0's saved filter, read only to put it back. */
        const val KEY_OLD = "quietHeld"
    }
}

/** Which of the app's rules is its one Do Not Disturb rule; kept off the device for the tests. */
object QuietRules {

    class Pick(val keep: String?, val drop: List<String>)

    /**
     * [ours] is every rule the app has, by id, with its condition id. The rule kept is the
     * saved one if it is still there under [mine], else the first under [mine]; any other
     * under [mine] is a copy and dropped. A rule under another condition is not ours to touch.
     */
    fun pick(stored: String?, ours: Map<String, String?>, mine: String): Pick {
        val matching = ours.filterValues { it == mine }.keys.sorted()
        val keep = if (stored != null && stored in matching) stored else matching.firstOrNull()
        return Pick(keep, matching.filter { it != keep })
    }

    /**
     * Whether a rule's configuration activity [current] must be changed to [wanted]. A rule
     * naming no activity at all is left as it is: it was not made by this app's code.
     */
    fun staleOpener(current: String?, wanted: String): Boolean = current != null && current != wanted
}

/** The put-back 0.33.0 did on the way out, kept to undo a filter it left in force. */
object QuietPutBack {
    /** NotificationManager.INTERRUPTION_FILTER_ALL: nothing is held back. */
    const val ALL = 1
    /** NotificationManager.INTERRUPTION_FILTER_PRIORITY: Do Not Disturb, by the owner's rules. */
    const val PRIORITY = 2
    const val NOT_OURS = 0

    /**
     * [held] is what the phone was on before 0.33.0 changed it. Returns the filter to put
     * back, or null when the owner changed it meanwhile or no longer allows the app to.
     */
    fun back(held: Int, granted: Boolean, now: Int): Int? =
        if (held != NOT_OURS && granted && now == PRIORITY) held else null
}
