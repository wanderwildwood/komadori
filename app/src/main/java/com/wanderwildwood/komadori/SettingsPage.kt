package com.wanderwildwood.komadori

import android.app.Activity
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** What a page of rows needs from the capture screen. Every action is today's own code. */
interface SettingsHost {
    val activity: Activity
    /** The current state of every row; the activity builds one per [SettingId]. */
    fun rows(): List<SettingRow>
    /** Runs the row's action (the same code the old menus ran). */
    fun run(id: SettingId)
    /** A quiet link at the right of the header ("Settings ›" on Tools), or null. */
    fun link(): Pair<String, () -> Unit>? = null
}

/**
 * The rows of some sections, grouped under their headings: built once, re-bound by
 * [refresh]. Shared by the Tools and Settings pages and the Film page's own rows, so a row
 * reads and behaves the same wherever it lives. [custom] may stand in for a row (the Film
 * page's name, which is typed in place); [skip] leaves a row to the page.
 */
class SettingRowsBlock(
    private val act: Activity,
    sections: List<Pair<SettingSection, List<SettingId>>>,
    private val host: SettingsHost,
    private val note: (String) -> Unit,
    private val custom: (SettingId) -> View? = { null },
    private val skip: (SettingId) -> Boolean = { false },
    private val beforeRun: () -> Unit = {},
) {
    private val density = act.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    val view = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }

    private class Bound(
        val id: SettingId, val row: View, val label: TextView,
        val value: TextView, val chevron: TextView?,
    )
    private val bound = mutableListOf<Bound>()
    private val customs = HashMap<SettingId, View>()
    private val sectionViews = HashMap<SettingSection, View>()
    private val settle = Runnable { refresh() }

    init {
        for ((section, ids) in sections) {
            val head = TextView(act).apply {
                text = act.getString(section.titleRes)
                textSize = 13f
                quiet()
                setPadding(dp(16), dp(18), dp(16), dp(4))
                isAllCaps = false
            }
            sectionViews[section] = head
            view.addView(head, LinearLayout.LayoutParams(-1, -2))
            for (id in ids) {
                if (skip(id)) continue
                val c = custom(id)
                if (c != null) { customs[id] = c; view.addView(c, LinearLayout.LayoutParams(-1, -2)); continue }
                view.addView(buildRow(id), LinearLayout.LayoutParams(-1, -2))
            }
        }
    }

    /** The heading of [section], to scroll to; null if this block does not hold it. */
    fun headOf(section: SettingSection): View? = sectionViews[section]

    /** The row for [id], for the harness; null when it is not in this block. */
    fun rowView(id: SettingId): View? = bound.firstOrNull { it.id == id }?.row ?: customs[id]

    /** Whether [id]'s row is on the page now. */
    fun isRowShown(id: SettingId): Boolean = rowView(id)?.visibility == View.VISIBLE

    private fun buildRow(id: SettingId): View {
        val row = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(52)
            setPadding(dp(16), dp(6), dp(16), dp(6))
            isClickable = true
            background = EarthViews.ghost(act, 0f)
            setOnClickListener { tap(id) }
        }
        val label = TextView(act).apply {
            text = act.getString(id.labelRes)
            textSize = 15f
            setTextColor(Earth.TEXT)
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
                quiet()
                setPadding(dp(8), 0, 0, 0)
            }
            row.addView(chevron, LinearLayout.LayoutParams(-2, -2))
        }
        bound += Bound(id, row, label, value, chevron)
        return row
    }

    /** What a tap on [id]'s row does: the same as a finger on it. */
    fun tap(id: SettingId) {
        val row = SettingsLayout.rowFor(id, host.rows())
        val why = SettingsLayout.blocked(row)
        if (why != null) { note(why); return }
        beforeRun()
        host.run(id)
        refresh()
        view.removeCallbacks(settle)
        view.postDelayed(settle, 500)
    }

    /** Re-reads every row's state, so nothing shows stale text and helpers come and go. */
    fun refresh() {
        val rows = host.rows()
        for ((id, v) in customs) v.visibility = if (SettingsLayout.rowFor(id, rows).shown) View.VISIBLE else View.GONE
        for (b in bound) {
            val r = SettingsLayout.rowFor(b.id, rows)
            b.row.visibility = if (r.shown) View.VISIBLE else View.GONE
            b.row.alpha = if (r.enabled) 1f else 0.4f
            b.value.text = when {
                !r.enabled -> r.reason.orEmpty()
                b.id.kind == SettingKind.SWITCH ->
                    act.getString(if (r.on) R.string.set_on else R.string.set_off)
                else -> r.value
            }
            val lit = r.enabled && b.id.kind == SettingKind.SWITCH && r.on
            b.value.setTextColor(if (lit) Earth.INK else Earth.QUIET)
            // A switch reads On in moss and Off on a plain surface, told apart by lightness too.
            if (b.id.kind == SettingKind.SWITCH) {
                b.value.setPadding(dp(10), dp(3), dp(10), dp(3))
                b.value.background = if (lit) EarthViews.surface(act, Earth.MOSS, Earth.MOSS, 12f)
                    else EarthViews.surface(act, radiusDp = 12f)
            }
            b.value.visibility = if (b.value.text.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    fun stop() = view.removeCallbacks(settle)
}

/**
 * One place's rows (Tools, or Settings) as one grouped, scrolling page.
 *
 * An overlay on the capture screen's own window, like [FilmsPage], so the camera
 * session is never touched by opening it. A tap refreshes at once, again a moment later
 * (for state that settles after the action), and whenever the window regains focus (a
 * chooser was closed).
 */
class SettingsPage(
    private val host: SettingsHost,
    val place: SettingPlace,
    private val onClosed: () -> Unit,
) {

    private val act = host.activity
    private val density = act.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    private val root = LinearLayout(act)
    private val messageView = TextView(act)
    private val scroll = ScrollView(act)
    private val block: SettingRowsBlock
    private var closed = false
    private var backCallback: Any? = null

    private val focusListener = android.view.ViewTreeObserver.OnWindowFocusChangeListener { has ->
        if (has && !closed) refresh()
    }

    init {
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Earth.GROUND)
        // Swallow touches so nothing reaches the viewfinder underneath.
        root.isClickable = true
        root.isFocusable = true

        val header = LinearLayout(act).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(8), dp(4))
        }
        header.addView(TextView(act).apply {
            text = act.getString(R.string.films_back_glyph)
            contentDescription = act.getString(R.string.set_back_desc)
            textSize = 26f
            setTextColor(Earth.TEXT)
            gravity = Gravity.CENTER
            setOnClickListener { close() }
        }, LinearLayout.LayoutParams(dp(Films.BACK_DP), dp(Films.BACK_DP)))
        header.addView(TextView(act).apply {
            text = act.getString(if (place == SettingPlace.TOOLS) R.string.tools_title else R.string.set_title)
            textSize = 20f
            setTextColor(Earth.TEXT)
            typeface = EarthViews.face(act, 500)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        host.link()?.let { (words, go) ->
            header.addView(TextView(act).apply {
                text = words
                textSize = 14f
                quiet()
                gravity = Gravity.CENTER
                setPadding(dp(12), 0, dp(12), 0)
                background = EarthViews.ghost(act)
                isClickable = true
                setOnClickListener { go() }
            }, LinearLayout.LayoutParams(-2, dp(48)))
        }
        root.addView(header, LinearLayout.LayoutParams(-1, -2))

        block = SettingRowsBlock(act, SettingsLayout.sectionsOf(place), host, { note(it) },
            beforeRun = { messageView.visibility = View.GONE })
        block.view.setPadding(0, 0, 0, dp(16))
        scroll.addView(block.view, ViewGroup.LayoutParams(-1, -2))
        scroll.isVerticalScrollBarEnabled = true
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        messageView.apply {
            textSize = 13f
            setTextColor(Earth.TEXT)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setBackgroundColor(Earth.SURFACE)
            visibility = View.GONE
        }
        root.addView(messageView, LinearLayout.LayoutParams(-1, -2))
    }

    /** Re-reads every row's state, so nothing shows stale text. */
    fun refresh() {
        if (closed) return
        block.refresh()
    }

    /** Tap [id]'s row, for the harness: the same path a finger takes. */
    fun tap(id: SettingId) = block.tap(id)

    /** Whether [id]'s row is on this page now. */
    fun isRowShown(id: SettingId) = block.isRowShown(id)

    /** A line along the bottom: what the last tap did, or why a dimmed row cannot run. */
    fun note(msg: String) {
        if (closed || msg.isBlank()) return
        messageView.text = msg
        messageView.visibility = View.VISIBLE
    }

    fun scrollTo(section: SettingSection) {
        val v = block.headOf(section) ?: return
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
        block.stop()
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
