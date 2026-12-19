package com.wanderwildwood.komadori

import android.app.Activity
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.concurrent.Executors

/** What Recently deleted needs from the capture screen. */
interface DeletedHost {
    val activity: Activity
    /** The deleted films, newest first, swept of what has waited its days. Called on a worker. */
    fun entries(): List<RecentlyDeleted.Entry>
    fun frames(dir: File): Int
    fun bytes(dir: File): Long
    /** Bring it back among the films. True if it came back. */
    fun restore(e: RecentlyDeleted.Entry): Boolean
    /** Ask, then remove it for good; [done] after it has gone. */
    fun eraseNow(e: RecentlyDeleted.Entry, done: () -> Unit)
}

/**
 * Recently deleted: the films waiting out their thirty days, each with when it was
 * deleted, what it holds, how long it has left, and Restore or Delete now. A page over the
 * Film page, in its look; reached from the quiet entry at the foot of the films.
 */
class DeletedPage(private val host: DeletedHost, private val onClosed: () -> Unit) {

    private val act = host.activity
    // Read each time: a display size change is handled in place, and what is built
    // after it must come out at the new density, not the one this was made at.
    private val density: Float get() = act.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    private val root = LinearLayout(act)
    private val column = LinearLayout(act)
    private val worker = Executors.newSingleThreadExecutor()
    private var closed = false
    private var generation = 0
    private var backCallback: Any? = null

    /** The entries as last shown, for the harness. */
    var shown: List<RecentlyDeleted.Entry> = emptyList()
        private set

    init {
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Earth.GROUND)
        root.isClickable = true
        root.isFocusable = true
        val header = LinearLayout(act).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(16), dp(4))
        }
        header.addView(IconLabel.only(act, Icons.BACK, act.getString(R.string.films_back)) { close() },
            LinearLayout.LayoutParams(dp(Films.BACK_DP), dp(Films.BACK_DP)))
        header.addView(TextView(act).apply {
            text = act.getString(R.string.deleted_title)
            textSize = 20f
            setTextColor(Earth.TEXT)
            typeface = EarthViews.face(act, 500)
            IconLabel.put(this, Icons.DELETE, sizeDp = 20f, gapDp = 8f)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(header, LinearLayout.LayoutParams(-1, -2))
        column.orientation = LinearLayout.VERTICAL
        column.setPadding(0, 0, 0, dp(16))
        root.addView(ScrollView(act).apply {
            isVerticalScrollBarEnabled = true
            addView(column, ViewGroup.LayoutParams(-1, -2))
        }, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    val isOpen get() = !closed

    fun show() {
        act.addContentView(root, ViewGroup.LayoutParams(-1, -1))
        CutoutPad.keepClear(root)
        if (Build.VERSION.SDK_INT >= 33) {
            val cb = android.window.OnBackInvokedCallback { close() }
            backCallback = cb
            act.onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
        }
        reload()
    }

    fun close(): Boolean {
        if (closed) return false
        closed = true
        generation++
        if (Build.VERSION.SDK_INT >= 33) {
            (backCallback as? android.window.OnBackInvokedCallback)?.let {
                act.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it)
            }
        }
        worker.shutdownNow()
        (root.parent as? ViewGroup)?.removeView(root)
        onClosed()
        return true
    }

    private class Line(val e: RecentlyDeleted.Entry, val frames: Int, val bytes: Long)

    fun reload() {
        if (closed) return
        val gen = ++generation
        runCatching {
            worker.execute {
                val lines = host.entries().map { Line(it, host.frames(it.dir), host.bytes(it.dir)) }
                act.runOnUiThread { if (!closed && gen == generation) paint(lines) }
            }
        }
    }

    private fun paint(lines: List<Line>) {
        shown = lines.map { it.e }
        column.removeAllViews()
        column.addView(TextView(act).apply {
            text = act.getString(R.string.deleted_about, RecentlyDeleted.DAYS)
            textSize = 13f
            quiet()
            setPadding(dp(16), dp(6), dp(16), dp(10))
        })
        if (lines.isEmpty()) {
            column.addView(TextView(act).apply {
                text = act.getString(R.string.deleted_none)
                textSize = 15f
                setTextColor(Earth.TEXT)
                setPadding(dp(16), dp(12), dp(16), dp(12))
            })
            return
        }
        val now = System.currentTimeMillis()
        for (l in lines) column.addView(entry(l, now), LinearLayout.LayoutParams(-1, -2).apply {
            leftMargin = dp(12); rightMargin = dp(12); topMargin = dp(6)
        })
    }

    private fun entry(l: Line, now: Long): View {
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = EarthViews.surface(act)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        box.addView(TextView(act).apply {
            text = Films.displayName(l.e.name, act.getString(R.string.films_untitled))
            textSize = 15f
            setTextColor(Earth.TEXT)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        val left = RecentlyDeleted.daysLeft(l.e, now)
        box.addView(TextView(act).apply {
            text = act.getString(R.string.deleted_line,
                Films.dayLine(l.e.deletedAt),
                act.resources.getQuantityString(R.plurals.deleted_frames, l.frames, l.frames),
                Films.size(l.bytes),
                act.resources.getQuantityString(R.plurals.deleted_days_left, left, left))
            textSize = 12f
            quiet()
            setPadding(0, dp(2), 0, dp(8))
        })
        val buttons = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(TextView(act).apply {
            text = act.getString(R.string.deleted_restore)
            textSize = 15f
            gravity = Gravity.CENTER
            dress()
            setOnClickListener {
                if (host.restore(l.e)) reload()
            }
        }, LinearLayout.LayoutParams(0, dp(48), 1f))
        buttons.addView(TextView(act).apply {
            text = act.getString(R.string.deleted_now)
            textSize = 15f
            gravity = Gravity.CENTER
            dress(EarthViews.Look.CAUTION)
            setOnClickListener { host.eraseNow(l.e) { reload() } }
        }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { leftMargin = dp(10) })
        box.addView(buttons, LinearLayout.LayoutParams(-1, -2))
        return box
    }

    /** Shown over the page, where the capture screen's own status line is hidden. */
    fun note(msg: String) {
        if (closed || msg.isBlank()) return
        // The same words twice in a moment are one message (said, then echoed by the row).
        val now = android.os.SystemClock.uptimeMillis()
        if (msg == lastNote && now - lastNoteAt < 1500L) return
        lastNote = msg; lastNoteAt = now
        Toast.makeText(act, msg, Toast.LENGTH_SHORT).show()
    }
    private var lastNote = ""
    private var lastNoteAt = 0L
}
