package com.wanderwildwood.komadori

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** A film a paste could go into. */
class FilmChoice(val dir: File, val name: String, val frames: Int, val current: Boolean)

/**
 * What the Frames view needs from the capture screen. Every edit is the capture
 * screen's own code -- one journaled step of the film's history each -- and answers
 * whether it happened; the page only asks and then reads the film again.
 *
 * An edit that moves files answers through its done, on the main thread, once its
 * files have moved on the film's worker and the film has landed; a refusal answers
 * at once. The page acts on the answer there and not before.
 */
interface FramesHost {
    val activity: Activity
    fun filmName(): String
    fun frames(): List<File>
    /** A small picture of [frame], or null if it cannot be read. Called on a worker. */
    fun thumb(frame: File, thumbs: File?): Bitmap?
    /** Where the film's thumbnails are kept; read on the main thread and handed back to [thumb]. */
    fun thumbsDir(): File?
    fun hold(index: Int): Int
    fun isCard(index: Int): Boolean
    /** The frame Review is on. */
    fun current(): Int
    /** Back to Review on [index], playing from there if [play]. */
    fun open(index: Int, play: Boolean)
    /** How many frames wait on the clipboard, 0 for none. */
    fun clipCount(): Int
    fun copy(picked: List<Int>, done: (Boolean) -> Unit)
    fun cut(picked: List<Int>, done: (Boolean) -> Unit)
    fun delete(picked: List<Int>, done: (Boolean) -> Unit)
    /** Lift [picked] out and set them down at [gap] (before the frame at that position, as the film stands). */
    fun move(picked: List<Int>, gap: Int, done: (Boolean) -> Unit)
    fun setHold(picked: List<Int>, value: Int): Boolean
    /** Turn [picked] round in their places (Reverse › Flip in place). */
    fun reverse(picked: List<Int>, done: (Boolean) -> Unit)
    /** A backwards copy of [picked] after the last of them (Reverse › Add reversed copy). */
    fun reversedCopy(picked: List<Int>, done: (Boolean) -> Unit)
    /** Put the clipboard in at [gap]. */
    fun paste(gap: Int, done: (Boolean) -> Unit)
    fun canUndo(): Boolean
    /** Take the last edit back. [done] hears what was undone, in words ("Undone: cut 4 frames"), or null when nothing was. */
    fun undo(done: (String?) -> Unit)
    /** Every film, the open one among them. */
    fun films(): List<FilmChoice>
    fun poster(dir: File): Bitmap?
    /** Open [dir] and put the clipboard at its end. False when it was refused; the open film is then unchanged. */
    fun pasteInto(dir: File, done: (Boolean) -> Unit)
    /** Open [dir], for a place in it to be chosen. False when it was refused. */
    fun openFilm(dir: File): Boolean
}

/**
 * The Frames view: the whole film as a sheet of numbered thumbnails, opened from
 * Review's Frames button.
 *
 * The strip in Review shows a few frames either side of the one on screen, and its
 * Range menu could act on one run of them, marked in and out by number. An animator
 * asked for the strip screen-wide, "like a view", where holding a frame starts a
 * selection and tapping adds to it -- so several frames, next to each other or not,
 * can be copied, cut, moved, deleted or held together, and pasted into this film or
 * another one. This is that.
 *
 *  - Looking: a tap on a frame opens it in Review.
 *  - Selecting: a long press starts it with that frame; taps add and remove; a finger
 *    dragged on from the long press picks the run it crosses. All, Done, and a bar of
 *    Copy, Cut, Move, Delete, Hold.
 *  - Placing: after Copy, Cut or Move the sheet waits for a place. A tap on the left
 *    half of a frame puts the marker before it, on the right half after it; then
 *    "Paste 4 here". "Paste into another film" lists the films: Paste at end, or tap
 *    one to open it and choose the place there.
 *
 * Films run to thousands of frames and phones have small heaps, so the sheet is a
 * GridView (only the cells on screen exist, and they are reused), each cell draws
 * itself, thumbnails are decoded on a worker from the film's small cached copies, and
 * the decoded ones live in a cache with a fixed budget -- never one bitmap a frame.
 *
 * An overlay on the capture screen's own window, like the Film and Export pages, for
 * the same reason: every edit changes state that lives in CaptureActivity.
 */
class FramesPage(private val host: FramesHost, private val onClosed: () -> Unit) {

    enum class Mode { BROWSE, SELECT, PLACE, FILMS }

    /**
     * What is waiting for a place: the clipboard ([moving] null) or frames of this
     * film being moved. [gap] is before the frame at that position, null until chosen.
     */
    private class Placing(val moving: List<Int>?, val count: Int, val title: String, var gap: Int?)

    private val act = host.activity
    // Read each time: a display size change is handled in place, and what is built
    // after it must come out at the new density, not the one this was made at.
    private val density: Float get() = act.resources.displayMetrics.density
    private fun dp(v: Float) = (v * density).toInt()

    var mode = Mode.BROWSE
        private set

    /** The frames picked while selecting. */
    val pick = FramePick(0)

    private var placing: Placing? = null
    private var choosingHold = false
    /** The Reverse row is up in place of the select bar's buttons, as Hold's beats are. */
    private var choosingReverse = false

    /** Whether the film was changed from here, so Undo is offered while looking. */
    private var edited = false

    private var frames: List<File> = emptyList()
    private var thumbs: File? = null
    private var closed = false
    private var backCallback: Any? = null

    // Decoded thumbnails, by a key that changes whenever the file does (a renumber
    // puts another picture under the same name). A fixed budget in bytes, whatever
    // the film's length.
    private val cache = object : LruCache<String, Bitmap>(CACHE_KB) {
        override fun sizeOf(key: String, value: Bitmap) = (value.byteCount / 1024).coerceAtLeast(1)
    }
    private val loader = Executors.newFixedThreadPool(2)
    /** The keys some cell on screen is waiting for; a decode nobody waits for any more is skipped. */
    private val wanted = ConcurrentHashMap.newKeySet<String>()
    private val loading = ConcurrentHashMap.newKeySet<String>()

    private val root = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Earth.GROUND)
        // Swallow touches so nothing reaches Review underneath.
        isClickable = true
        isFocusable = true
    }
    private val header = LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12f), dp(4f), dp(12f), dp(4f))
    }

    /** The header's words: "Frames · Clay walk", "4 selected", "4 frames copied". */
    val title = TextView(act).apply {
        setTextColor(Earth.TEXT)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    private val subtitle = TextView(act).apply {
        textSize = 12f
        quiet()
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    /** The line under the sheet: what a tap does here, or what just happened. */
    val hint = TextView(act).apply {
        textSize = 13f
        quiet()
        maxLines = 3
        setPadding(dp(16f), dp(6f), dp(16f), dp(6f))
    }
    private val bar = LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(Earth.SURFACE)
        setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
    }
    private val body = FrameLayout(act)

    // Before the sheet, which is ruled by them as it is made.
    private var across = 4
    private var cellHeight = dp(70f)

    private val grid = Sheet(act)
    private val filmList = ListView(act).apply {
        divider = null
        dividerHeight = 0
        setBackgroundColor(Color.TRANSPARENT)
        isVerticalScrollBarEnabled = true
        visibility = View.GONE
    }
    private val adapter = object : BaseAdapter() {
        override fun getCount() = frames.size
        override fun getItem(position: Int) = frames[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val cell = (convertView as? FrameCell) ?: FrameCell(act)
            if (cell.layoutParams?.height != cellHeight)
                cell.layoutParams = AbsListView.LayoutParams(-1, cellHeight)
            bind(cell, position)
            return cell
        }
    }

    init {
        root.addView(header, LinearLayout.LayoutParams(-1, dp(HEADER_DP)))
        body.addView(grid, FrameLayout.LayoutParams(-1, -1))
        body.addView(filmList, FrameLayout.LayoutParams(-1, -1))
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(hint, LinearLayout.LayoutParams(-1, -2))
        root.addView(bar, LinearLayout.LayoutParams(-1, -2))

        grid.adapter = adapter
        grid.setOnItemClickListener { _, view, position, _ ->
            tapFrame(position, before = grid.downX - view.left < view.width / 2f)
        }
        grid.setOnItemLongClickListener { _, _, position, _ -> holdFrame(position); true }
        // The cells are counted across the width the camera hole leaves, which
        // changes on a half turn with no change of size.
        // Posted: the sheet is re-ruled after this layout pass, not in the middle of it.
        root.addOnLayoutChangeListener { _, l, _, r, _, _, _, _, _ ->
            val w = r - l - root.paddingLeft - root.paddingRight
            if (w != ruledFor) root.post { if (!closed) relayout(w) }
        }
    }

    // ------------------------------------------------------------- open and close

    fun show() {
        act.addContentView(root, ViewGroup.LayoutParams(-1, -1))
        CutoutPad.keepClear(root)
        if (Build.VERSION.SDK_INT >= 33) {
            val cb = android.window.OnBackInvokedCallback { back() }
            backCallback = cb
            act.onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
        }
        reload()
        // Open on the frame Review is on, so the sheet starts where the animator was.
        grid.post { if (!closed) grid.setSelection(host.current().coerceIn(0, maxOf(0, frames.lastIndex))) }
    }

    val isOpen get() = !closed

    /** Closes the page. True if it was open (so a back press has been used up). */
    fun close(): Boolean {
        if (closed) return false
        closed = true
        if (Build.VERSION.SDK_INT >= 33) {
            (backCallback as? android.window.OnBackInvokedCallback)?.let {
                act.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it)
            }
        }
        loader.shutdownNow()
        (root.parent as? ViewGroup)?.removeView(root)
        cache.evictAll()
        wanted.clear()
        onClosed()
        return true
    }

    /**
     * One step back: from the films to the place being chosen, from a place to what
     * came before it, from selecting to looking, and from looking to Review.
     *
     * @return true always: the press has been used
     */
    fun back(): Boolean {
        if (closed) return false
        said = null
        when (mode) {
            Mode.FILMS -> { mode = Mode.PLACE; refresh() }
            Mode.PLACE -> cancelPlace()
            Mode.SELECT ->
                if (choosingHold || choosingReverse) { choosingHold = false; choosingReverse = false; refresh() }
                else { pick.clear(); mode = Mode.BROWSE; refresh() }
            Mode.BROWSE -> { val at = host.current(); close(); host.open(at, false) }
        }
        return true
    }

    // ------------------------------------------------------------- what the host says

    private var said: String? = null

    /** A message from the capture screen, whose own line is under this page: it takes the hint line. */
    fun note(msg: String, warn: Boolean = false) {
        if (closed || msg.isBlank()) return
        said = msg
        hint.text = msg
        hint.setTextColor(if (warn) Earth.CLAY_EDGE else Earth.QUIET)
    }

    /** Take [msg] down again if it is still what the hint line says, and show the page's own hint. */
    fun withdraw(msg: String) {
        if (closed || said != msg) return
        said = null
        refresh()
    }

    // ------------------------------------------------------------- the film, read again

    /** Read the film again after anything changed it, and show the page as it now stands. */
    fun reload() {
        if (closed) return
        frames = host.frames()
        thumbs = host.thumbsDir()
        pick.resize(frames.size)
        placing?.let { p -> p.gap = p.gap?.coerceIn(0, frames.size) }
        adapter.notifyDataSetChanged()
        refresh()
    }

    /** The width the sheet was last ruled for. */
    private var ruledFor = -1

    private fun relayout(widthPx: Int) {
        if (widthPx <= 0) return
        ruledFor = widthPx
        val n = FramesLayout.columns(widthPx / density)
        val h = (FramesLayout.cellHeightDp(widthPx / density, n) * density).toInt()
        if (n == across && h == cellHeight) return
        across = n
        cellHeight = h
        grid.numColumns = n
        adapter.notifyDataSetChanged()
    }

    private fun keyOf(f: File) = "${f.absolutePath}:${f.lastModified()}:${f.length()}"

    private fun bind(cell: FrameCell, index: Int) {
        val f = frames[index]
        val key = keyOf(f)
        cell.key?.let { if (it != key) wanted.remove(it) }
        val p = placing
        val moving = p?.moving
        cell.show(
            index = index, key = key, bitmap = cache.get(key),
            hold = host.hold(index), card = host.isCard(index),
            current = index == host.current() && mode != Mode.SELECT,
            picked = if (mode == Mode.PLACE) moving?.contains(index) == true else mode == Mode.SELECT && pick.has(index),
            dim = mode == Mode.SELECT && !pick.has(index),
            gapBefore = mode == Mode.PLACE && p?.gap == index,
            gapAfter = mode == Mode.PLACE && p?.gap == index + 1,
        )
        if (cell.bitmap == null) load(f, key)
    }

    private fun load(f: File, key: String) {
        wanted.add(key)
        if (!loading.add(key)) return
        val dir = thumbs
        runCatching {
            loader.execute {
                // Scrolled away before its turn came: nobody is waiting, so nothing is decoded.
                val bm = if (key in wanted) runCatching { host.thumb(f, dir) }.getOrNull() else null
                loading.remove(key)
                if (bm == null) return@execute
                cache.put(key, bm)
                act.runOnUiThread {
                    if (closed) return@runOnUiThread
                    for (i in 0 until grid.childCount) {
                        val c = grid.getChildAt(i) as? FrameCell ?: continue
                        if (c.key == key) { c.bitmap = bm; c.invalidate() }
                    }
                }
            }
        }.onFailure { loading.remove(key) }
    }

    /** Paint the cells on screen again, without asking the disk for anything. */
    private fun repaint() {
        for (i in 0 until grid.childCount) {
            val c = grid.getChildAt(i) as? FrameCell ?: continue
            val index = grid.firstVisiblePosition + i
            if (index in frames.indices) bind(c, index)
        }
    }

    // ------------------------------------------------------------- taps

    /**
     * A tap on frame [index]. Looking, it opens the frame in Review; selecting, it adds
     * or removes it; placing, it puts the marker [before] the frame or after it.
     */
    fun tapFrame(index: Int, before: Boolean = true) {
        if (closed || index !in frames.indices) return
        said = null
        when (mode) {
            Mode.BROWSE -> { close(); host.open(index, false) }
            Mode.SELECT -> { choosingHold = false; choosingReverse = false; pick.toggle(index); refresh() }
            Mode.PLACE -> { placing?.gap = if (before) index else index + 1; refresh() }
            Mode.FILMS -> {}
        }
    }

    /** A long press on frame [index]: selecting starts with it, or goes on from it. */
    fun holdFrame(index: Int) {
        if (closed || index !in frames.indices) return
        when (mode) {
            Mode.BROWSE -> { said = null; pick.clear(); mode = Mode.SELECT; pick.start(index); refresh() }
            Mode.SELECT -> { said = null; choosingHold = false; choosingReverse = false; pick.start(index); refresh() }
            else -> {}
        }
    }

    /** The finger, still down after a long press, is over frame [index]. */
    fun dragOver(index: Int) {
        if (mode != Mode.SELECT || !pick.dragging) return
        if (pick.dragTo(index)) { repaint(); paintHeader() }
    }

    /** The marker's place while placing: before the frame at this position. Null when there is none. */
    val gap: Int? get() = if (mode == Mode.PLACE) placing?.gap else null

    // ------------------------------------------------------------- what the bar does

    private fun frameWords(count: Int) = act.resources.getQuantityString(R.plurals.frames_count, count, count)

    private fun list(numbers: List<Int>) = PickOrders.listing(numbers,
        and = { a, b -> act.getString(R.string.frames_list_and, a, b) },
        more = { a, k -> act.getString(R.string.frames_list_more, a, k) })

    /** A question, its buttons in the case they were written in, as the capture screen's are. */
    private fun ask(b: AlertDialog.Builder) {
        val d = b.show()
        for (which in intArrayOf(android.content.DialogInterface.BUTTON_POSITIVE,
            android.content.DialogInterface.BUTTON_NEGATIVE)) d.getButton(which)?.isAllCaps = false
        DialogInk.match(d)
    }

    private fun copy() {
        val p = pick.sorted()
        if (p.isEmpty()) return
        said = null
        host.copy(p) { ok ->
            if (closed) return@copy
            if (!ok) { refresh(); return@copy }
            // What the copy said is said by the header now ("4 frames copied").
            said = null
            pick.clear()
            startPlace(null, p.size, act.resources.getQuantityString(R.plurals.frames_copied, p.size, p.size))
        }
    }

    private fun cut() {
        val p = pick.sorted()
        if (p.isEmpty()) return
        // A cut names its frame count, because that is the number that makes the decision.
        ask(AlertDialog.Builder(act)
            .setTitle(act.resources.getQuantityString(R.plurals.frames_cut_title, p.size, p.size))
            .setMessage(R.string.frames_cut_message)
            .setPositiveButton(R.string.frames_cut) { _, _ -> cutNow(p) }
            .setNegativeButton(R.string.cancel, null))
    }

    /** The cut itself, once it has been agreed to. */
    fun cutNow(p: List<Int> = pick.sorted()) {
        if (closed || p.isEmpty()) return
        said = null
        host.cut(p) { ok ->
            if (closed) return@cut
            if (ok) said = null
            reload()
            if (!ok) return@cut
            edited = true
            startPlace(null, p.size, act.resources.getQuantityString(R.plurals.frames_were_cut, p.size, p.size))
        }
    }

    private fun move() {
        val p = pick.sorted()
        if (p.isEmpty()) return
        if (p.size == frames.size) { note(act.getString(R.string.range_whole)); return }
        said = null
        startPlace(p, p.size, act.resources.getQuantityString(R.plurals.frames_moving, p.size, p.size))
    }

    private fun delete() {
        val p = pick.sorted()
        if (p.isEmpty()) return
        ask(AlertDialog.Builder(act)
            .setTitle(act.resources.getQuantityString(R.plurals.frames_delete_title, p.size, p.size))
            .setMessage(R.string.frames_delete_message)
            .setPositiveButton(R.string.review_delete) { _, _ -> deleteNow(p) }
            .setNegativeButton(R.string.cancel, null))
    }

    /** The delete itself, once it has been agreed to. */
    fun deleteNow(p: List<Int> = pick.sorted()) {
        if (closed || p.isEmpty()) return
        said = null
        host.delete(p) { ok ->
            if (closed) return@delete
            if (ok) { edited = true; pick.clear(); mode = Mode.BROWSE }
            reload()
            if (ok) note(act.resources.getQuantityString(R.plurals.frames_deleted, p.size, p.size))
        }
    }

    /** Hold every picked frame for [value] beats. */
    fun holdPicked(value: Int) {
        val p = pick.sorted()
        if (closed || p.isEmpty()) return
        said = null
        val ok = host.setHold(p, value)
        if (ok) edited = true
        choosingHold = false
        // The pick is kept: a hold is often tried, looked at, and set again.
        frames = host.frames()
        adapter.notifyDataSetChanged()
        refresh()
        if (ok) note(act.resources.getQuantityString(R.plurals.frames_held, p.size, p.size, value))
    }

    /** Reverse › Flip in place: the pick turned round where it stands, and kept picked. */
    fun flipPicked() {
        val p = pick.sorted()
        if (closed || p.size < 2) return
        said = null
        choosingReverse = false
        host.reverse(p) { ok ->
            if (closed) return@reverse
            if (ok) edited = true
            frames = host.frames()
            adapter.notifyDataSetChanged()
            refresh()
            if (ok) note(act.resources.getQuantityString(R.plurals.frames_reversed, p.size, p.size))
        }
    }

    /** Reverse › Add reversed copy: the copy goes in after the last picked frame, the turn not repeated. */
    fun reversedCopyPicked() {
        val p = pick.sorted()
        if (closed || p.size < 2) return
        said = null
        choosingReverse = false
        host.reversedCopy(p) { ok ->
            if (closed) return@reversedCopy
            if (ok) { edited = true; pick.clear(); mode = Mode.BROWSE }
            reload()
            if (ok) note(act.resources.getQuantityString(R.plurals.frames_reversed_copy, p.size - 1, p.size - 1, p.last() + 1))
        }
    }

    private fun startPlace(moving: List<Int>?, count: Int, title: String) {
        // A paste starts after the frame Review was on, which is where Paste has always
        // put things; a move has no place until one is tapped, so it cannot be made by
        // a second tap on the same button.
        val start = if (moving == null) (if (frames.isEmpty()) 0 else host.current() + 1).coerceIn(0, frames.size) else null
        placing = Placing(moving, count, title, start)
        choosingHold = false
        mode = Mode.PLACE
        refresh()
        start?.let { grid.post { if (!closed) grid.smoothScrollToPosition(it.coerceAtMost(maxOf(0, frames.lastIndex))) } }
    }

    /** Wait for a place for what is on the clipboard, when there is something on it. */
    fun placeClipboard(): Boolean {
        val n = host.clipCount()
        if (closed || n <= 0) return false
        said = null
        pick.clear()
        startPlace(null, n, act.resources.getQuantityString(R.plurals.frames_on_clipboard, n, n))
        return true
    }

    private fun cancelPlace() {
        val p = placing
        placing = null
        // A move goes back to its selection; a paste to looking, the clipboard kept.
        mode = if (p?.moving != null) Mode.SELECT else Mode.BROWSE
        refresh()
    }

    /**
     * Put what is waiting at the marker: "Paste 4 here", "Move 4 here". True when it
     * was asked for; the page follows once it lands, and stays placing if it is refused.
     */
    fun place(): Boolean {
        val p = placing ?: return false
        val at = p.gap ?: return false
        if (closed) return false
        said = null
        val moving = p.moving
        val landed = if (moving != null) PickOrders.landing(frames.size, moving, at) else at
        val then: (Boolean) -> Unit = { ok -> placed(p, moving, landed, ok) }
        if (moving != null) host.move(moving, at, then) else host.paste(at, then)
        return true
    }

    /** What follows a paste or a move put in at the marker, once it has landed. */
    private fun placed(p: Placing, moving: List<Int>?, landed: Int, ok: Boolean) {
        if (closed) return
        if (!ok) { reload(); return }
        edited = true
        placing = null
        pick.clear()
        mode = Mode.BROWSE
        reload()
        val numbers = (landed + 1..landed + p.count).toList()
        note(act.resources.getQuantityString(
            if (moving != null) R.plurals.frames_moved else R.plurals.frames_pasted, p.count, p.count, list(numbers)))
        grid.post { if (!closed) grid.smoothScrollToPosition(landed.coerceIn(0, maxOf(0, frames.lastIndex))) }
    }

    /** The films, to choose one to paste into. */
    fun chooseFilm() {
        if (closed || placing == null || placing?.moving != null) return
        said = null
        mode = Mode.FILMS
        refresh()
    }

    /** Paste at the end of [dir], which becomes the open film. */
    fun pasteAtEndOf(dir: File): Boolean {
        val p = placing ?: return false
        if (closed) return false
        said = null
        host.pasteInto(dir) { ok ->
            if (closed) return@pasteInto
            if (!ok) { refresh(); return@pasteInto }
            edited = true
            placing = null
            pick.clear()
            mode = Mode.BROWSE
            reload()
            note(act.resources.getQuantityString(R.plurals.frames_pasted_into, p.count, p.count, host.filmName()))
            grid.post { if (!closed) grid.setSelection(maxOf(0, frames.lastIndex)) }
        }
        return true
    }

    /** Open [dir] so the place can be chosen in it. */
    fun chooseIn(dir: File): Boolean {
        val p = placing ?: return false
        if (closed) return false
        said = null
        if (!host.openFilm(dir)) { refresh(); return false }
        said = null
        edited = false
        mode = Mode.PLACE
        frames = host.frames()
        p.gap = frames.size
        reload()
        grid.post { if (!closed) grid.setSelection(maxOf(0, frames.lastIndex)) }
        return true
    }

    /** Undo, from the bar: the film's last edit, whatever it was. */
    fun undo() {
        said = null
        // Heard once the step has landed: its renames run on the film's worker.
        host.undo { undone ->
            if (closed) return@undo
            pick.clear()
            reload()
            if (undone == null) return@undo
            edited = host.canUndo()
            refresh()
            note(undone)
        }
    }

    // ------------------------------------------------------------- how it looks

    /**
     * A button of the header or the bar. [padHDp] is the room either side of its words:
     * the header's buttons are as wide as their words and keep 10dp; the bar's share its
     * width out evenly, five across on a 320dp screen, and keep 4dp so "Delete" stays one
     * line with its icon over it.
     */
    private fun button(
        label: String, look: ReviewButtons.Look = ReviewButtons.Look.PLAIN, on: Boolean = true,
        icon: Icons? = null, padHDp: Float = 10f, run: () -> Unit,
    ): TextView = ReviewButtons.make(act, label, icon = icon, look = look, padHDp = padHDp, onClick = run).apply {
        textSize = 13f
        if (!on) ReviewButtons.enable(this, false)
    }

    /** The buttons the bar and the header show now, by their words, for the harness. */
    fun buttons(): List<TextView> = (0 until header.childCount).mapNotNull { header.getChildAt(it) as? TextView }
        .filter { it.isClickable } + barButtons()

    private fun barButtons(): List<TextView> {
        fun under(v: View): List<TextView> = when (v) {
            is TextView -> if (v.isClickable) listOf(v) else emptyList()
            is ViewGroup -> (0 until v.childCount).flatMap { under(v.getChildAt(it)) }
            else -> emptyList()
        }
        return under(bar)
    }

    /** The button reading [label], if the page shows one now. */
    fun buttonNamed(label: String): TextView? = buttons().firstOrNull { it.text.toString() == label }

    /**
     * For the self-test: where the header's words reach past the start of a header
     * button, in pixels, or past their own box with no ellipsis; null when they don't.
     */
    fun headerClash(): String? {
        val loc = IntArray(2)
        fun left(v: View): Int { v.getLocationInWindow(loc); return loc[0] }
        val buttons = (0 until header.childCount).map { header.getChildAt(it) }.filterIsInstance<TextView>()
            .filter { it !== title && it !== subtitle && it.visibility == View.VISIBLE }
        for (w in listOf(title, subtitle)) {
            if (w.visibility != View.VISIBLE || w.parent == null || w.text.isEmpty()) continue
            val l = w.layout ?: return "${w.text}: not laid out"
            val drawn = l.getLineWidth(0).toInt() + w.totalPaddingLeft
            if (w.width <= 0) return "'${w.text}' has no width"
            if (drawn > w.width + 1 && l.getEllipsisCount(0) == 0) return "'${w.text}' draws $drawn px in a ${w.width} px box"
            val right = left(w) + w.width
            buttons.firstOrNull { b -> left(b) < right && left(b) + b.width > left(w) }
                ?.let { return "'${w.text}' ends at $right, '${it.text}' starts at ${left(it)}" }
        }
        return null
    }

    /** The cell showing frame [index], if it is on screen. */
    fun cell(index: Int): FrameCell? =
        (0 until grid.childCount).mapNotNull { grid.getChildAt(it) as? FrameCell }.firstOrNull { it.index == index }

    /** How many frames the sheet holds, and how many cells exist to show them. */
    val frameCount: Int get() = frames.size
    val cellCount: Int get() = grid.childCount

    private fun refresh() {
        if (closed) return
        paintHeader()
        paintBar()
        val films = mode == Mode.FILMS
        grid.visibility = if (films) View.GONE else View.VISIBLE
        filmList.visibility = if (films) View.VISIBLE else View.GONE
        if (films) showFilms() else repaint()
        val p = placing
        hint.setTextColor(Earth.QUIET)
        hint.text = said ?: when (mode) {
            Mode.BROWSE -> act.getString(if (frames.isEmpty()) R.string.frames_hint_empty else R.string.frames_hint_browse)
            Mode.SELECT -> act.getString(R.string.frames_hint_select)
            Mode.FILMS -> act.getString(R.string.frames_hint_films)
            Mode.PLACE -> {
                val at = p?.gap
                when {
                    p == null || at == null -> act.getString(R.string.frames_hint_place)
                    // "The rest move along." only when some frames do come after them
                    // (12-14: it was said for a paste at the end, with nothing after).
                    p.moving != null -> {
                        val first = PickOrders.landing(frames.size, p.moving, at) + 1
                        val last = first + p.count - 1 >= frames.size
                        act.resources.getQuantityString(
                            if (last) R.plurals.frames_hint_move_end else R.plurals.frames_hint_move, p.count,
                            list(p.moving.map { it + 1 }), list((first until first + p.count).toList()))
                    }
                    else -> act.resources.getQuantityString(
                        if (at >= frames.size) R.plurals.frames_hint_paste_end else R.plurals.frames_hint_paste, p.count,
                        list((at + 1..at + p.count).toList()))
                }
            }
        }
    }

    private fun paintHeader() {
        header.removeAllViews()
        (title.parent as? ViewGroup)?.removeView(title)
        (subtitle.parent as? ViewGroup)?.removeView(subtitle)
        val h = dp(ReviewLayout.ROW_H_DP)
        when (mode) {
            Mode.BROWSE -> {
                header.addView(button(act.getString(R.string.frames_back)) { back() }, LinearLayout.LayoutParams(-2, h))
                title.textSize = 15f
                title.typeface = EarthViews.face(act, 500)
                title.gravity = Gravity.CENTER
                title.text = act.getString(R.string.frames_title, host.filmName())
                header.addView(title, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(8f); rightMargin = dp(8f) })
                header.addView(TextView(act).apply {
                    text = frameWords(frames.size)
                    textSize = 12f
                    quiet()
                })
            }
            Mode.SELECT -> {
                title.textSize = 17f
                title.typeface = EarthViews.face(act, 700)
                title.gravity = Gravity.START
                title.text = act.getString(R.string.frames_selected, pick.size)
                header.addView(title, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(4f) })
                header.addView(button(act.getString(R.string.frames_all), icon = Icons.SELECT) { said = null; pick.all(); refresh() },
                    LinearLayout.LayoutParams(-2, h))
                header.addView(button(act.getString(R.string.frames_done), ReviewButtons.Look.LIGHT, icon = Icons.CHECK) { back() }
                    .apply { typeface = EarthViews.face(act, 700) },
                    LinearLayout.LayoutParams(-2, h).apply { leftMargin = dp(8f) })
            }
            Mode.PLACE, Mode.FILMS -> {
                val p = placing
                val films = mode == Mode.FILMS
                if (films) header.addView(button(act.getString(R.string.frames_films_back)) { back() },
                    LinearLayout.LayoutParams(-2, h))
                title.textSize = 15f
                title.typeface = EarthViews.face(act, 700)
                title.gravity = Gravity.START
                title.text = if (films) act.resources.getQuantityString(R.plurals.frames_paste_into, p?.count ?: 0, p?.count ?: 0)
                    else p?.title ?: ""
                subtitle.text = when {
                    films -> ""
                    p?.moving != null -> act.getString(R.string.frames_place_move)
                    else -> act.getString(R.string.frames_place_paste, Films.short(host.filmName(), 18))
                }
                subtitle.visibility = if (films) View.GONE else View.VISIBLE
                // ⚠ Their own layout params, given here. A bare addView(title) keeps the
                // params the last mode gave it (0 wide, weight 1, for the row), and the
                // words ran on under Cancel on the Xiaomi (12-14). Full width of the
                // column, which is what ellipsizes them.
                header.addView(LinearLayout(act).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(title, LinearLayout.LayoutParams(-1, -2))
                    addView(subtitle, LinearLayout.LayoutParams(-1, -2))
                }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(if (films) 12f else 4f) })
                if (!films) header.addView(button(act.getString(R.string.cancel)) { back() }, LinearLayout.LayoutParams(-2, h))
            }
        }
    }

    private fun paintBar() {
        bar.removeAllViews()
        val h = dp(BAR_BUTTON_DP)
        fun even(views: List<View>) = views.forEachIndexed { i, v ->
            bar.addView(v, LinearLayout.LayoutParams(0, h, 1f).apply { if (i > 0) leftMargin = dp(ReviewLayout.GAP_DP) })
        }
        bar.visibility = View.VISIBLE
        when (mode) {
            Mode.BROWSE -> {
                val n = host.clipCount()
                val views = mutableListOf<View>()
                if (n > 0) views += button(act.resources.getQuantityString(R.plurals.frames_paste_waiting, n, n),
                    icon = Icons.PASTE, padHDp = BAR_PAD_DP) { placeClipboard() }
                if (edited && host.canUndo()) views += button(act.getString(R.string.review_undo),
                    icon = Icons.UNDO, padHDp = BAR_PAD_DP) { undo() }
                if (frames.isNotEmpty()) views += button(act.getString(R.string.frames_play_from, host.current() + 1),
                    icon = Icons.PLAY, padHDp = BAR_PAD_DP) {
                    val at = host.current(); close(); host.open(at, true)
                }
                if (views.isEmpty()) bar.visibility = View.GONE else even(views)
            }
            Mode.SELECT -> {
                val any = !pick.isEmpty
                if (choosingHold) {
                    val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                    row.addView(TextView(act).apply {
                        text = act.getString(R.string.frames_hold_for)
                        textSize = 13f
                        quiet()
                        setPadding(0, 0, dp(10f), 0)
                    })
                    for (v in HOLDS) row.addView(button("$v") { holdPicked(v) }.apply { textSize = 16f },
                        LinearLayout.LayoutParams(dp(52f), h).apply { rightMargin = dp(ReviewLayout.GAP_DP) })
                    bar.addView(HorizontalScrollView(act).apply {
                        isHorizontalScrollBarEnabled = false
                        addView(row)
                    }, LinearLayout.LayoutParams(0, h, 1f))
                    bar.addView(button(act.getString(R.string.frames_hold_back)) { choosingHold = false; refresh() },
                        LinearLayout.LayoutParams(-2, h).apply { leftMargin = dp(ReviewLayout.GAP_DP) })
                } else if (choosingReverse) {
                    even(listOf(
                        button(act.getString(R.string.reverse_flip), on = pick.size >= 2, icon = Icons.REVERSE,
                            padHDp = BAR_PAD_DP) { flipPicked() },
                        button(act.getString(R.string.reverse_copy), on = pick.size >= 2, icon = Icons.REVERSE,
                            padHDp = BAR_PAD_DP) { reversedCopyPicked() },
                        button(act.getString(R.string.frames_hold_back), padHDp = BAR_PAD_DP) {
                            choosingReverse = false; refresh()
                        },
                    ))
                } else even(listOf(
                    button(act.getString(R.string.frames_copy), on = any, icon = Icons.COPY, padHDp = BAR_PAD_DP) { copy() },
                    button(act.getString(R.string.frames_cut), on = any, icon = Icons.CUT, padHDp = BAR_PAD_DP) { cut() },
                    button(act.getString(R.string.review_move), on = any, icon = Icons.MOVE, padHDp = BAR_PAD_DP) { move() },
                    button(act.getString(R.string.review_delete), ReviewButtons.Look.CAUTION, on = any,
                        icon = Icons.DELETE, padHDp = BAR_PAD_DP) { delete() },
                    button(act.getString(R.string.frames_hold), on = any, icon = Icons.HOLD, padHDp = BAR_PAD_DP) {
                        said = null; choosingHold = true; refresh()
                    },
                    // Two frames at least: one frame has no order to turn round.
                    button(act.getString(R.string.frames_reverse), on = pick.size >= 2, icon = Icons.REVERSE,
                        padHDp = BAR_PAD_DP) { said = null; choosingReverse = true; refresh() },
                ))
            }
            Mode.PLACE -> {
                val p = placing
                val ready = p?.gap != null
                val words = act.getString(if (p?.moving != null) R.string.frames_move_here else R.string.frames_paste_here, p?.count ?: 0)
                val go = button(words, if (ready) ReviewButtons.Look.MAIN else ReviewButtons.Look.PLAIN, on = ready,
                    icon = if (p?.moving != null) Icons.MOVE else Icons.PASTE, padHDp = BAR_PAD_DP) { place() }
                    .apply { textSize = 16f; typeface = EarthViews.face(act, 700) }
                if (p?.moving != null) even(listOf(go))
                else {
                    val other = TextView(act).apply {
                        text = act.getString(R.string.frames_paste_other)
                        textSize = 14f
                        quiet()
                        gravity = Gravity.CENTER
                        maxLines = 2
                        background = EarthViews.ghost(act)
                        isClickable = true
                        setOnClickListener { chooseFilm() }
                    }
                    // Side by side where the screen is wide, one over the other where it is not.
                    if (root.width > root.height) even(listOf(go, other))
                    else {
                        bar.addView(LinearLayout(act).apply {
                            orientation = LinearLayout.VERTICAL
                            addView(go, LinearLayout.LayoutParams(-1, h))
                            addView(other, LinearLayout.LayoutParams(-1, dp(ReviewLayout.ROW_H_DP)).apply { topMargin = dp(4f) })
                        }, LinearLayout.LayoutParams(0, -2, 1f))
                    }
                }
            }
            Mode.FILMS -> bar.visibility = View.GONE
        }
    }

    // ------------------------------------------------------------- the films

    private var filmRows: List<FilmChoice> = emptyList()

    /** The films listed while choosing one, for the harness. */
    fun filmChoices(): List<FilmChoice> = filmRows

    private fun showFilms() {
        filmRows = host.films()
        filmList.adapter = object : BaseAdapter() {
            override fun getCount() = filmRows.size
            override fun getItem(position: Int) = filmRows[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View = filmRow(filmRows[position])
        }
    }

    private fun filmRow(film: FilmChoice): View {
        val row = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = EarthViews.pressable(act, EarthViews.Look.PLAIN)
            setPadding(dp(8f), dp(8f), dp(10f), dp(8f))
            isClickable = true
            // The open film's own row goes back to its sheet; another film's opens it.
            setOnClickListener { if (film.current) back() else chooseIn(film.dir) }
        }
        val key = "poster:" + film.dir.absolutePath
        val image = ImageView(act).apply {
            setBackgroundColor(Earth.EDGE)
            scaleType = ImageView.ScaleType.CENTER_CROP
            tag = key
            cache.get(key)?.let { setImageBitmap(it) }
        }
        if (cache.get(key) == null) runCatching {
            loader.execute {
                val bm = runCatching { host.poster(film.dir) }.getOrNull() ?: return@execute
                cache.put(key, bm)
                act.runOnUiThread { if (!closed && image.tag == key) image.setImageBitmap(bm) }
            }
        }
        row.addView(image, LinearLayout.LayoutParams(dp(64f), dp(52f)))
        row.addView(LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(act).apply {
                text = film.name
                textSize = 15f
                setTextColor(Earth.TEXT)
                typeface = EarthViews.face(act, 500)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            addView(TextView(act).apply {
                text = if (film.current) act.getString(R.string.frames_film_this, frameWords(film.frames)) else frameWords(film.frames)
                textSize = 12f
                quiet()
            })
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(12f); rightMargin = dp(8f) })
        if (film.current) row.addView(TextView(act).apply {
            text = act.getString(R.string.frames_film_current)
            textSize = 12f
            quiet()
        })
        else row.addView(button(act.getString(R.string.frames_paste_end), ReviewButtons.Look.MAIN, icon = Icons.PASTE) { pasteAtEndOf(film.dir) }
            .apply { typeface = EarthViews.face(act, 700) }, LinearLayout.LayoutParams(-2, dp(ReviewLayout.ROW_H_DP)))
        return FrameLayout(act).apply {
            setPadding(dp(16f), dp(6f), dp(16f), dp(6f))
            addView(row, FrameLayout.LayoutParams(-1, -2))
        }
    }

    // ------------------------------------------------------------- the sheet

    /**
     * The grid. It remembers where a touch came down, so a tap can say which half of a
     * frame it was on, and it follows a finger that stays down after a long press: the
     * frames it crosses are picked as a run, and the sheet scrolls when the finger
     * nears its top or bottom edge.
     */
    private inner class Sheet(ctx: Context) : GridView(ctx) {
        var downX = 0f
            private set

        init {
            numColumns = across
            stretchMode = STRETCH_COLUMN_WIDTH
            horizontalSpacing = 0
            verticalSpacing = dp(4f)
            selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            setPadding(dp(12f), dp(4f), dp(12f), dp(4f))
            clipToPadding = false
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = false
            scrollBarStyle = View.SCROLLBARS_OUTSIDE_OVERLAY
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) downX = ev.x
            if (mode == Mode.SELECT && pick.dragging) when (ev.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    val at = pointToPosition(ev.x.toInt(), ev.y.toInt())
                    if (at != INVALID_POSITION) dragOver(at)
                    val edge = dp(48f)
                    if (ev.y < edge) smoothScrollBy(-cellHeight, 150)
                    else if (ev.y > height - edge) smoothScrollBy(cellHeight, 150)
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> pick.endDrag()
            }
            return super.onTouchEvent(ev)
        }
    }

    companion object {
        const val HEADER_DP = 56f
        const val BAR_BUTTON_DP = 52f

        /** The room either side of the words of a button in the bar. */
        const val BAR_PAD_DP = 4f
        /** The holds offered for a selection, in beats. */
        val HOLDS = listOf(1, 2, 3, 4, 5, 6, 8, 12)
        /** What the decoded thumbnails may take, in all: about sixty of them. */
        const val CACHE_KB = 8 * 1024
    }
}

/** How the sheet is ruled: how many frames across, and how tall a cell is. Pure, so it is tested off the phone. */
object FramesLayout {
    /** A thumbnail is no narrower than this, so its number and its hold can be read. */
    const val CELL_MIN_DP = 88f
    const val SIDE_PAD_DP = 12f

    /** As many across as fit at [CELL_MIN_DP], and never fewer than three. */
    fun columns(widthDp: Float): Int = ((widthDp - 2 * SIDE_PAD_DP) / CELL_MIN_DP).toInt().coerceAtLeast(3)

    /** A cell's height: its width in the camera's four to three, with room for the gap marker either side. */
    fun cellHeightDp(widthDp: Float, columns: Int): Float {
        val w = (widthDp - 2 * SIDE_PAD_DP) / columns.coerceAtLeast(1)
        return ((w - 2 * FrameCell.PAD_DP) * 3f / 4f + 2 * FrameCell.PAD_DP).coerceAtLeast(48f)
    }
}

/**
 * One frame on the sheet, drawn by hand: the picture, its number, its hold if it is
 * more than one ("×3"), "Title" on a title card, a gold edge on the frame Review is on.
 * Picked, it has a thick moss edge, a check, and its number chip turned light;
 * the frames not picked are dimmed beside it, so the pick reads by lightness alone on
 * an E Ink panel. While a place is being chosen, a clay bar stands in the gap.
 *
 * One view a cell rather than five, because a sheet scrolled fast binds dozens a second.
 */
class FrameCell(ctx: Context) : View(ctx) {

    var index = -1
        private set
    var key: String? = null
        private set
    var bitmap: Bitmap? = null
    var picked = false
        private set
    var dim = false
        private set
    var current = false
        private set
    var hold = 1
        private set
    var card = false
        private set
    var gapBefore = false
        private set
    var gapAfter = false
        private set

    // Read each time: a display size change is handled in place, and what is built
    // after it must come out at the new density, not the one this was made at.
    private val density: Float get() = resources.displayMetrics.density
    private fun dp(v: Float) = v * density
    private val titleTag = ctx.getString(R.string.frames_title_tag)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = dp(11f); earthFace(ctx, 500) }
    private val inner = RectF()
    private val box = RectF()
    private val src = Rect()
    private val clip = Path()
    private val check = Path()

    fun show(
        index: Int, key: String, bitmap: Bitmap?, hold: Int, card: Boolean, current: Boolean,
        picked: Boolean, dim: Boolean, gapBefore: Boolean, gapAfter: Boolean,
    ) {
        this.index = index
        this.key = key
        this.bitmap = bitmap
        this.hold = hold
        this.card = card
        this.current = current
        this.picked = picked
        this.dim = dim
        this.gapBefore = gapBefore
        this.gapAfter = gapAfter
        contentDescription = context.getString(
            if (picked) R.string.frames_cell_picked else R.string.frames_cell, index + 1)
        invalidate()
    }

    private fun chip(c: Canvas, words: String, left: Boolean, top: Boolean, fill: Int, ink: Int, edge: Int? = null) {
        val w = text.measureText(words) + dp(8f)
        val h = dp(16f)
        val m = dp(3f)
        val x = if (left) inner.left + m else inner.right - m - w
        val y = if (top) inner.top + m else inner.bottom - m - h
        box.set(x, y, x + w, y + h)
        paint.style = Paint.Style.FILL
        paint.color = fill
        c.drawRoundRect(box, dp(3f), dp(3f), paint)
        if (edge != null) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(1f)
            paint.color = edge
            c.drawRoundRect(box, dp(3f), dp(3f), paint)
        }
        text.color = ink
        c.drawText(words, x + dp(4f), y + h / 2f - (text.ascent() + text.descent()) / 2f, text)
    }

    override fun onDraw(c: Canvas) {
        val pad = dp(PAD_DP)
        inner.set(pad, 0f, width - pad, height.toFloat())
        val r = dp(4f)

        c.save()
        clip.reset()
        clip.addRoundRect(inner, r, r, Path.Direction.CW)
        c.clipPath(clip)
        paint.style = Paint.Style.FILL
        val bm = bitmap
        if (bm == null || bm.isRecycled) { paint.color = Earth.EDGE; c.drawRect(inner, paint) }
        else {
            // Cropped to the cell's shape from the middle, never stretched.
            val want = inner.width() / inner.height()
            val have = bm.width.toFloat() / bm.height
            if (have > want) {
                val w = (bm.height * want).toInt()
                src.set((bm.width - w) / 2, 0, (bm.width + w) / 2, bm.height)
            } else {
                val h = (bm.width / want).toInt()
                src.set(0, (bm.height - h) / 2, bm.width, (bm.height + h) / 2)
            }
            paint.color = Color.WHITE
            c.drawBitmap(bm, src, inner, paint)
        }
        if (dim) { paint.color = DIM; c.drawRect(inner, paint) }
        c.restore()

        // The edge: moss and thick when picked, gold on the frame Review is on, else a hairline.
        paint.style = Paint.Style.STROKE
        val stroke = dp(if (picked) 3f else if (current) 2f else 1f)
        paint.strokeWidth = stroke
        paint.color = if (picked) Earth.MOSS else if (current) Tint.CURRENT else Earth.EDGE
        box.set(inner)
        box.inset(stroke / 2f, stroke / 2f)
        c.drawRoundRect(box, r, r, paint)

        chip(c, "${index + 1}", left = true, top = false,
            fill = if (picked) Earth.TEXT else Earth.INK, ink = if (picked) Earth.INK else Earth.TEXT)
        if (hold > 1) chip(c, "×$hold", left = false, top = true, fill = Earth.TEXT, ink = Earth.INK)
        if (card) chip(c, titleTag, left = false, top = false, fill = Earth.INK, ink = Earth.TEXT, edge = Earth.QUIET)

        if (picked) {
            val d = dp(20f)
            val x = inner.left + dp(4f)
            val y = inner.top + dp(4f)
            paint.style = Paint.Style.FILL
            paint.color = Earth.MOSS
            c.drawCircle(x + d / 2f, y + d / 2f, d / 2f, paint)
            check.reset()
            check.moveTo(x + d * 0.27f, y + d * 0.52f)
            check.lineTo(x + d * 0.43f, y + d * 0.68f)
            check.lineTo(x + d * 0.74f, y + d * 0.34f)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(2f)
            paint.strokeCap = Paint.Cap.ROUND
            paint.color = Earth.INK
            c.drawPath(check, paint)
            paint.strokeCap = Paint.Cap.BUTT
        }

        // The place marker: half of it on each of the two frames it stands between,
        // so it is whole in the gap, and still shows where a line of the sheet ends.
        if (gapBefore || gapAfter) {
            paint.style = Paint.Style.FILL
            paint.color = Earth.CLAY
            val w = dp(MARKER_DP) / 2f
            if (gapBefore) c.drawRect(0f, 0f, w, height.toFloat(), paint)
            if (gapAfter) c.drawRect(width - w, 0f, width.toFloat(), height.toFloat(), paint)
        }
    }

    companion object {
        /** Either side of the picture, inside the cell: the gap the place marker stands in. */
        const val PAD_DP = 4f
        const val MARKER_DP = 6f
        /** The ground, over a frame that is not picked while others are: about two fifths of its light is left. */
        val DIM = (Earth.GROUND and 0x00FFFFFF) or (0x99 shl 24)
    }
}
