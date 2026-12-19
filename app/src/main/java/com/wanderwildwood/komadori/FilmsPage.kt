package com.wanderwildwood.komadori

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.concurrent.Executors

/** What the Film page needs from the capture screen. Every action is today's own code. */
interface FilmsHost {
    val activity: Activity
    /** The film's own rows (note, sound, import, delivery): state and actions, as Settings had them. */
    val rows: SettingsHost
    /** The name the open film was given ("" when it has none, or there is no film yet). */
    fun givenName(): String
    /** Name the open film [name], making it first if it has no frame yet. True if it was renamed. */
    fun renameCurrent(name: String): Boolean
    /** Recently deleted, swept of what has waited its thirty days. Called on a worker. */
    fun deletedCount(): Int
    fun openDeleted()
    /** Whether the open film is held by an edit plan that cannot be read, which only a release ends. */
    fun heldUnreadable(): Boolean
    /** Ask, then release that hold: the frames kept as they lie. */
    fun releaseHold()
    fun films(): List<File>
    fun current(): File?
    fun frameCount(dir: File): Int
    fun summary(dir: File, frames: Int): Pair<Int, Double>
    fun poster(dir: File): Bitmap?
    fun bytes(dir: File): Long
    fun open(dir: File)
    fun create()
    fun rename(dir: File)
    fun duplicate(dir: File)
    fun delete(dir: File)
}

/**
 * The Film page: the open film -- its name, typed in place, its note, sound and pictures,
 * how it is delivered -- and under it every film as poster cards, with Recently deleted
 * at the foot when anything is there.
 *
 * It replaced the bottom of a thirty-five row Settings page, where naming a film took
 * about nine taps. It is opened by the film's name (Review, Export), and from Settings.
 *
 * An overlay on the capture screen's own window rather than a second Activity: opening
 * a film, deleting one, duplicating one all mutate state that lives in CaptureActivity
 * (projectDir, the camera session, timings), and a second Activity would have to hand
 * every one of those back across a process-local boundary while the camera was being
 * stopped and restarted for no reason. The overlay leaves the camera session untouched.
 *
 * Details and posters are read on a worker. The list is a ListView of rows of cards, so
 * only the visible rows exist, and posters sit in a small LRU so thirty films never
 * hold thirty bitmaps.
 */
class FilmsPage(private val host: FilmsHost, private val onClosed: () -> Unit) {

    private class Info(val dir: File, val frames: Int, val fps: Int, val seconds: Double)

    private val act = host.activity
    // Read each time: a display size change is handled in place, and what is built
    // after it must come out at the new density, not the one this was made at.
    private val density: Float get() = act.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    private val cardBg = Earth.SURFACE

    private val root = LinearLayout(act)
    private val summary = TextView(act)
    private val list = ListView(act)
    private val worker = Executors.newSingleThreadExecutor()
    // Posters have their own thread so they are not queued behind the size count.
    private val loader = Executors.newSingleThreadExecutor()
    private val posters = object : LruCache<String, Bitmap>(24) {}
    private var infos: List<Info> = emptyList()
    private var sizes: Long? = null
    private var across = 2
    private var rows: List<List<Info>> = emptyList()
    private var closed = false
    private var generation = 0
    private var backCallback: Any? = null

    /** The name, typed in place, and its Rename, which lights when there is a new name. */
    val nameField = EditText(act)
    val renameButton = TextView(act)
    private val rowsBlock: SettingRowsBlock
    /** "Recently deleted · 2 ›", at the foot of the films; gone while nothing is there. */
    val deletedEntry = TextView(act)
    /**
     * "This film is on hold · Release the hold ›", under the name, only while the open
     * film is held by a plan that cannot be read. Here because the Film page is where a
     * film is looked after as a whole, and the hold's notice says to come here.
     */
    val holdEntry = TextView(act)
    private val focusListener = android.view.ViewTreeObserver.OnWindowFocusChangeListener { has ->
        if (has && !closed) rowsBlock.refresh()
    }

    private val adapter = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = rows[position]
            return LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(11), dp(5), dp(11), dp(5))
                for (k in 0 until across) {
                    val info = row.getOrNull(k)
                    addView(info?.let { card(it) } ?: View(act),
                        LinearLayout.LayoutParams(0, -2, 1f).apply {
                            leftMargin = dp(5); rightMargin = dp(5)
                        })
                }
            }
        }
    }

    init {
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Earth.GROUND)
        // Swallow touches so nothing reaches the viewfinder underneath.
        root.isClickable = true
        root.isFocusable = true

        val header = LinearLayout(act).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(16), dp(4))
        }
        header.addView(IconLabel.only(act, Icons.BACK, act.getString(R.string.films_back)) { close() },
            LinearLayout.LayoutParams(dp(Films.BACK_DP), dp(Films.BACK_DP)))
        header.addView(TextView(act).apply {
            text = act.getString(R.string.film_title)
            textSize = 20f
            setTextColor(Earth.TEXT)
            typeface = EarthViews.face(act, 500)
            IconLabel.put(this, Icons.FILM, sizeDp = 20f, gapDp = 8f)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(header, LinearLayout.LayoutParams(-1, -2))

        // The open film first, then the films: one list, so the page scrolls as one.
        val top = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        top.addView(nameRow(), LinearLayout.LayoutParams(-1, -2))
        holdEntry.apply {
            text = act.getString(R.string.hold_release_entry)
            textSize = 14f
            setTextColor(Earth.TEXT)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(16), 0)
            minHeight = dp(52)
            background = EarthViews.ghost(act, 0f)
            isClickable = true
            visibility = View.GONE
            setOnClickListener { host.releaseHold() }
        }
        top.addView(holdEntry, LinearLayout.LayoutParams(-1, -2))
        rowsBlock = SettingRowsBlock(act,
            SettingsLayout.sectionsOf(SettingPlace.FILM).filter { it.first != SettingSection.FILMS },
            host.rows, { note(it) },
            // The name is typed in place, above; it is not a row that opens a dialog.
            skip = { it == SettingId.FILM_NAME })
        top.addView(rowsBlock.view, LinearLayout.LayoutParams(-1, -2))
        val filmsHead = LinearLayout(act).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(22), dp(16), dp(6))
        }
        filmsHead.addView(TextView(act).apply {
            text = act.getString(R.string.set_sec_films)
            textSize = 13f
            quiet()
        }, LinearLayout.LayoutParams(0, -2, 1f))
        summary.textSize = 12f
        summary.quiet()
        filmsHead.addView(summary)
        top.addView(filmsHead, LinearLayout.LayoutParams(-1, -2))
        top.addView(TextView(act).apply {
            text = act.getString(R.string.films_new)
            textSize = 16f
            gravity = Gravity.CENTER
            dress()
            setOnClickListener { close(); host.create() }
        }, LinearLayout.LayoutParams(-1, dp(56)).apply {
            leftMargin = dp(16); rightMargin = dp(16); bottomMargin = dp(8)
        })

        deletedEntry.apply {
            textSize = 14f
            quiet()
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(16), 0)
            minHeight = dp(52)
            background = EarthViews.ghost(act, 0f)
            isClickable = true
            visibility = View.GONE
            setOnClickListener { host.openDeleted() }
        }
        val foot = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(16))
            addView(deletedEntry, LinearLayout.LayoutParams(-1, -2))
        }

        list.addHeaderView(top, null, false)
        list.addFooterView(foot, null, false)
        // The name field is in the list's header; let it keep the focus a tap gives it.
        list.itemsCanFocus = true
        list.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        list.divider = null
        list.dividerHeight = 0
        list.setBackgroundColor(Color.TRANSPARENT)
        list.adapter = adapter
        list.isVerticalScrollBarEnabled = true
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))

        // The cards are counted across the width the camera hole leaves (the page's
        // padding, CutoutPad), which changes on a half turn with no change of size.
        root.addOnLayoutChangeListener { _, l, _, r, _, _, _, _, _ ->
            relayout((r - l - root.paddingLeft - root.paddingRight) / density)
        }
    }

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
        reload()
    }

    val isOpen get() = !closed

    /** Closes the page. True if it was open (so a back press has been used up). */
    fun close(): Boolean {
        if (closed) return false
        closed = true
        generation++
        rowsBlock.stop()
        hideKeyboard()
        if (root.viewTreeObserver.isAlive) root.viewTreeObserver.removeOnWindowFocusChangeListener(focusListener)
        if (Build.VERSION.SDK_INT >= 33) {
            (backCallback as? android.window.OnBackInvokedCallback)?.let {
                act.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it)
            }
        }
        worker.shutdownNow()
        loader.shutdownNow()
        (root.parent as? ViewGroup)?.removeView(root)
        posters.evictAll()
        onClosed()
        return true
    }

    /** Re-reads the films after something changed one of them. */
    fun reload() {
        if (closed) return
        val gen = ++generation
        sizes = null
        rowsBlock.refresh()
        if (!nameField.hasFocus()) nameField.setText(host.givenName())
        paintRename()
        holdEntry.visibility = if (host.heldUnreadable()) View.VISIBLE else View.GONE
        worker.execute {
            val deleted = host.deletedCount()
            act.runOnUiThread {
                if (closed || gen != generation) return@runOnUiThread
                deletedEntry.text = act.resources.getQuantityString(R.plurals.deleted_entry, deleted, deleted)
                deletedEntry.visibility = if (deleted > 0) View.VISIBLE else View.GONE
            }
            val dirs = host.films()
            val list = dirs.map { d ->
                val n = host.frameCount(d)
                val (fps, seconds) = host.summary(d, n)
                Info(d, n, fps, seconds)
            }
            act.runOnUiThread {
                if (closed || gen != generation) return@runOnUiThread
                infos = list
                rebuildRows()
                summary.text = Films.total(list.size, null)
            }
            // Sizes walk every file, DNGs included, so they follow the cards.
            val total = dirs.sumOf { host.bytes(it) }
            act.runOnUiThread {
                if (closed || gen != generation) return@runOnUiThread
                sizes = total
                summary.text = Films.total(infos.size, total)
            }
        }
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

    /** "Name", the field, and Rename beside it: on one line near the top, so the keyboard never covers it. */
    private fun nameRow(): View {
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(4))
        }
        box.addView(TextView(act).apply {
            text = act.getString(R.string.set_film_name)
            textSize = 13f
            quiet()
        })
        val line = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        nameField.apply {
            textSize = 17f
            setTextColor(Earth.TEXT)
            setHintTextColor(Earth.QUIET)
            hint = act.getString(R.string.films_untitled)
            setText(host.givenName())
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) = paintRename()
            })
        }
        Typing.oneLine(nameField, act.getString(R.string.film_rename)) { rename() }
        line.addView(nameField, LinearLayout.LayoutParams(0, -2, 1f))
        renameButton.apply {
            text = act.getString(R.string.film_rename)
            textSize = 15f
            gravity = Gravity.CENTER
            dress()
            setPadding(dp(16), 0, dp(16), 0)
            setOnClickListener { rename() }
        }
        line.addView(renameButton, LinearLayout.LayoutParams(-2, dp(48)).apply { leftMargin = dp(10) })
        box.addView(line, LinearLayout.LayoutParams(-1, -2))
        paintRename()
        return box
    }

    /** The name as typed, if it would change anything. */
    private fun wanted(): String? {
        val t = nameField.text?.toString()?.trim().orEmpty()
        return if (t.isEmpty() || t == host.givenName()) null else t
    }

    private fun paintRename() {
        val on = wanted() != null
        renameButton.isEnabled = on
        renameButton.alpha = if (on) 1f else 0.4f
    }

    /** Rename the open film to what is typed: the button and the keyboard's action key both come here. */
    fun rename(): Boolean {
        val name = wanted() ?: return false
        val ok = host.renameCurrent(name)
        if (ok) {
            nameField.setText(host.givenName())
            nameField.clearFocus()
            hideKeyboard()
        }
        paintRename()
        return ok
    }

    private fun hideKeyboard() {
        act.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            ?.hideSoftInputFromWindow(nameField.windowToken, 0)
    }

    /** Re-read the film's own rows (a sound chosen, a note kept). */
    fun refreshRows() { if (!closed) rowsBlock.refresh() }

    /** Whether the film's row for [id] is on the page now, for the harness. */
    fun isRowShown(id: SettingId) = rowsBlock.isRowShown(id)

    private fun relayout(widthDp: Float) {
        val n = Films.columns(widthDp.toInt())
        if (n != across) { across = n; rebuildRows() }
    }

    private fun rebuildRows() {
        rows = Films.rows(infos, across)
        adapter.notifyDataSetChanged()
    }

    private fun card(info: Info): View {
        val here = info.dir == host.current()
        val (_, stamp) = Films.title(info.dir.name)
        val title = Films.displayName(info.dir.name, act.getString(R.string.films_untitled))
        val card = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(cardBg); cornerRadius = dp(8).toFloat()
                // The open film is edged in moss, and says "open" in moss on its picture.
                if (here) setStroke(dp(2), Earth.MOSS) else setStroke(dp(1), Earth.EDGE)
            }
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, dp(8).toFloat())
            }
            isClickable = true
            setOnClickListener {
                close()
                host.open(info.dir)
            }
        }

        val top = FrameLayout(act)
        val image = ImageView(act).apply {
            setBackgroundColor(Earth.EDGE)
            scaleType = ImageView.ScaleType.CENTER_CROP
            tag = info.dir.absolutePath
        }
        top.addView(image, FrameLayout.LayoutParams(-1, -1))
        loadPoster(image, info.dir)
        if (here) top.addView(TextView(act).apply {
            text = act.getString(R.string.films_open_tag)
            textSize = 11f
            setTextColor(Earth.INK)
            setPadding(dp(6), dp(1), dp(6), dp(1))
            background = GradientDrawable().apply { setColor(Earth.MOSS); cornerRadius = dp(3).toFloat() }
        }, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
            leftMargin = dp(8); topMargin = dp(6)
        })
        top.addView(TextView(act).apply {
            text = act.getString(R.string.films_more)
            contentDescription = act.getString(R.string.films_more_desc)
            textSize = 16f
            setTextColor(Earth.TEXT)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(Earth.SURFACE); setStroke(dp(1), Earth.EDGE)
            }
            setOnClickListener { menu(info) }
        }, FrameLayout.LayoutParams(dp(32), dp(32), Gravity.TOP or Gravity.END).apply {
            rightMargin = dp(6); topMargin = dp(4)
        })
        card.addView(top, LinearLayout.LayoutParams(-1, dp(120)))

        val text = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(7), dp(10), dp(9))
        }
        text.addView(TextView(act).apply {
            this.text = title
            textSize = 14f
            setTextColor(Earth.TEXT)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        text.addView(TextView(act).apply {
            this.text = Films.subtitle(info.frames, info.seconds, info.fps)
            textSize = 11f
            quiet()
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        text.addView(TextView(act).apply {
            this.text = Films.dateLine(stamp)
            textSize = 11f
            quiet()
        })
        card.addView(text, LinearLayout.LayoutParams(-1, -2))
        return card
    }

    private fun loadPoster(image: ImageView, dir: File) {
        val key = dir.absolutePath
        posters.get(key)?.let { image.setImageBitmap(it); return }
        runCatching {
            loader.execute {
                val bm = host.poster(dir) ?: return@execute
                posters.put(key, bm)
                act.runOnUiThread { if (!closed && image.tag == key) image.setImageBitmap(bm) }
            }
        }
    }

    private fun menu(info: Info) {
        val labels = arrayOf(
            act.getString(R.string.films_rename),
            act.getString(R.string.films_duplicate),
            act.getString(R.string.films_delete),
        )
        AlertDialog.Builder(act)
            .setTitle(Films.displayName(info.dir.name, act.getString(R.string.films_untitled)))
            .setItems(labels) { _, which ->
                when (which) {
                    0 -> host.rename(info.dir)
                    1 -> host.duplicate(info.dir)
                    2 -> host.delete(info.dir)
                }
            }
            .show()
    }
}
