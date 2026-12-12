package com.wanderwildwood.komadori

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** What the Settings page needs from the capture screen. Every action is today's own code. */
interface SettingsHost {
    val activity: Activity
    /** The open film's name, shown at the right of the header. */
    fun filmName(): String
    /** The current state of every row; the activity builds one per [SettingId]. */
    fun rows(): List<SettingRow>
    /** Runs the row's action (the same code the old menus ran). */
    fun run(id: SettingId)
}

/**
 * Settings as one grouped, scrolling page.
 *
 * An overlay on the capture screen's own window, like [FilmsPage], so the camera
 * session is never touched by opening it. Rows are built once and re-bound by
 * [refresh]; a tap refreshes at once, again a moment later (for state that settles
 * after the action), and whenever the window regains focus (a chooser was closed).
 */
class SettingsPage(private val host: SettingsHost, private val onClosed: () -> Unit) {

    private val act = host.activity
    private val density = act.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    private val amber = Color.rgb(255, 200, 80)
    private val grey = Color.rgb(150, 150, 150)

    private val root = LinearLayout(act)
    private val filmView = TextView(act)
    private val messageView = TextView(act)
    private val scroll = ScrollView(act)
    private val column = LinearLayout(act)

    private class Bound(
        val id: SettingId, val row: View, val label: TextView,
        val value: TextView, val chevron: TextView?,
    )
    private val bound = mutableListOf<Bound>()
    private val sectionViews = HashMap<SettingSection, View>()
    private var closed = false
    private var backCallback: Any? = null

    private val focusListener = android.view.ViewTreeObserver.OnWindowFocusChangeListener { has ->
        if (has && !closed) refresh()
    }
    private val settle = Runnable { refresh() }

    init {
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Color.rgb(11, 11, 11))
        // Swallow touches so nothing reaches the viewfinder underneath.
        root.isClickable = true
        root.isFocusable = true

        val header = LinearLayout(act).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(16), dp(4))
        }
        header.addView(TextView(act).apply {
            text = act.getString(R.string.films_back_glyph)
            contentDescription = act.getString(R.string.set_back_desc)
            textSize = 26f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setOnClickListener { close() }
        }, LinearLayout.LayoutParams(dp(Films.BACK_DP), dp(Films.BACK_DP)))
        header.addView(TextView(act).apply {
            text = act.getString(R.string.set_title)
            textSize = 18f
            setTextColor(Color.WHITE)
        }, LinearLayout.LayoutParams(-2, -2))
        filmView.apply {
            textSize = 12f
            setTextColor(grey)
            gravity = Gravity.END
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        header.addView(filmView, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(12) })
        root.addView(header, LinearLayout.LayoutParams(-1, -2))

        column.orientation = LinearLayout.VERTICAL
        column.setPadding(0, 0, 0, dp(16))
        for ((section, ids) in SettingsLayout.sections) {
            val head = TextView(act).apply {
                text = act.getString(section.titleRes)
                textSize = 13f
                setTextColor(amber)
                setPadding(dp(16), dp(18), dp(16), dp(4))
                isAllCaps = false
            }
            sectionViews[section] = head
            column.addView(head, LinearLayout.LayoutParams(-1, -2))
            for (id in ids) column.addView(buildRow(id), LinearLayout.LayoutParams(-1, -2))
        }
        scroll.addView(column, ViewGroup.LayoutParams(-1, -2))
        scroll.isVerticalScrollBarEnabled = true
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        messageView.apply {
            textSize = 13f
            setTextColor(amber)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setBackgroundColor(Color.rgb(22, 22, 22))
            visibility = View.GONE
        }
        root.addView(messageView, LinearLayout.LayoutParams(-1, -2))
    }

    private fun buildRow(id: SettingId): View {
        val row = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(52)
            setPadding(dp(16), dp(6), dp(16), dp(6))
            isClickable = true
            setBackgroundResource(android.R.drawable.list_selector_background)
            setOnClickListener { tap(id) }
        }
        val label = TextView(act).apply {
            text = act.getString(id.labelRes)
            textSize = 15f
            setTextColor(Color.WHITE)
        }
        row.addView(label, LinearLayout.LayoutParams(0, -2, 1f))
        val value = TextView(act).apply {
            textSize = 13f
            gravity = Gravity.END
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            maxWidth = (act.resources.displayMetrics.widthPixels * 0.5f).toInt()
        }
        row.addView(value, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(12) })
        var chevron: TextView? = null
        if (SettingsLayout.opensSomething(id.kind)) {
            chevron = TextView(act).apply {
                text = act.getString(R.string.set_chevron)
                textSize = 20f
                setTextColor(grey)
                setPadding(dp(8), 0, 0, 0)
            }
            row.addView(chevron, LinearLayout.LayoutParams(-2, -2))
        }
        bound += Bound(id, row, label, value, chevron)
        return row
    }

    private fun tap(id: SettingId) {
        val row = SettingsLayout.rowFor(id, host.rows())
        val why = SettingsLayout.blocked(row)
        if (why != null) { note(why); return }
        messageView.visibility = View.GONE
        host.run(id)
        refresh()
        root.removeCallbacks(settle)
        root.postDelayed(settle, 500)
    }

    /** Re-reads every row's state, so nothing shows stale text. */
    fun refresh() {
        if (closed) return
        filmView.text = host.filmName()
        val rows = host.rows()
        for (b in bound) {
            val r = SettingsLayout.rowFor(b.id, rows)
            b.row.alpha = if (r.enabled) 1f else 0.4f
            b.value.text = when {
                !r.enabled -> r.reason.orEmpty()
                b.id.kind == SettingKind.SWITCH ->
                    act.getString(if (r.on) R.string.set_on else R.string.set_off)
                else -> r.value
            }
            val lit = r.enabled && b.id.kind == SettingKind.SWITCH && r.on
            b.value.setTextColor(if (lit) amber else if (r.enabled) Color.rgb(210, 210, 210) else grey)
            if (b.id.kind == SettingKind.SWITCH) {
                b.value.setPadding(dp(10), dp(3), dp(10), dp(3))
                b.value.background = GradientDrawable().apply {
                    setStroke(dp(1), if (lit) amber else grey); cornerRadius = dp(12).toFloat()
                }
            }
            b.value.visibility = if (b.value.text.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    /** A line along the bottom: what the last tap did, or why a dimmed row cannot run. */
    fun note(msg: String) {
        if (closed || msg.isBlank()) return
        messageView.text = msg
        messageView.visibility = View.VISIBLE
    }

    fun scrollTo(section: SettingSection) {
        val v = sectionViews[section] ?: return
        scroll.post { scroll.scrollTo(0, v.top) }
    }

    val isOpen get() = !closed

    fun show() {
        act.addContentView(root, ViewGroup.LayoutParams(-1, -1))
        // Over the whole screen, camera hole included: the header and the content
        // keep clear of the hole, the page's background does not.
        CutoutPad.keepClear(root)
        root.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)
        if (Build.VERSION.SDK_INT >= 33) {
            val cb = android.window.OnBackInvokedCallback { close() }
            backCallback = cb
            act.onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
        }
        refresh()
    }

    /** Closes the page. True if it was open (so a back press has been used up). */
    fun close(): Boolean {
        if (closed) return false
        closed = true
        root.removeCallbacks(settle)
        if (root.viewTreeObserver.isAlive) root.viewTreeObserver.removeOnWindowFocusChangeListener(focusListener)
        if (Build.VERSION.SDK_INT >= 33) {
            (backCallback as? android.window.OnBackInvokedCallback)?.let {
                act.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it)
            }
        }
        (root.parent as? ViewGroup)?.removeView(root)
        onClosed()
        return true
    }
}
