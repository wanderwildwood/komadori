package com.wanderwildwood.komadori

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputFilter
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.concurrent.Executors

/** The film as the dope sheet needs it, copied on the main thread. */
class DopeFilm(
    val dir: File,
    val fps: Int,
    val holds: List<Int>,
    val labels: List<String>,
    val frames: List<File>,
    /** The frame Review was on: where the playhead starts. */
    val selected: Int,
    val thumbsDir: File?,
) {
    /** Same film, same order, same holds and labels: nothing for the sheet to redraw. */
    fun sameAs(o: DopeFilm) = dir == o.dir && fps == o.fps && holds == o.holds &&
        labels == o.labels && frames == o.frames
}

/** What the dope sheet needs from the capture screen. */
interface DopeHost {
    val activity: Activity
    fun snapshot(): DopeFilm?
    fun thumb(frame: File, dir: File?): File?
    /** Writes a shot frame's label the way every FrameMeta edit is written. False when edits are held off. */
    fun setLabel(index: Int, label: String): Boolean
    fun pickSound()
}

/**
 * The dope sheet: the sound track's waveform over a frame ruler, the frame cells and
 * their labels, with a playhead and the quick label buttons. An overlay on the capture
 * screen's own window like FilmsPage, so the camera is left alone.
 *
 * Audio is a MediaPlayer started only from a tap, and released on stop, on close and
 * whenever the activity pauses.
 */
class DopePage(private val host: DopeHost, private val onClosed: () -> Unit) {

    private val act = host.activity
    // Read each time: a display size change is handled in place, and what is built
    // after it must come out at the new density, not the one this was made at.
    private val density: Float get() = act.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()
    private val grey = Earth.QUIET

    private val ui = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val loader = Executors.newSingleThreadExecutor()
    private val sound = SoundImport(act)

    private val root = LinearLayout(act)
    private val empty = LinearLayout(act)
    private val body = LinearLayout(act)
    private val timeline = DopeTimelineView(act)
    private val picture = ImageView(act)
    private val info = TextView(act)
    private val playBtn = TextView(act)
    private lateinit var sliceBtn: TextView
    private lateinit var addSoundBtn: TextView
    private val statusLine = TextView(act)
    private val labelButtons = mutableListOf<Pair<String, TextView>>()
    private val infoCol = LinearLayout(act)
    private val header = LinearLayout(act)
    private val topRow = LinearLayout(act)
    private val controls = LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(8), dp(3), dp(8), dp(3))
    }
    private val controlsScroll = android.widget.HorizontalScrollView(act)
    private val marksColumn = LinearLayout(act)
    private val marksScroll = android.widget.HorizontalScrollView(act)
    private val markViews = mutableListOf<android.view.View>()
    private var arranged: DopeArrange? = null
    private var peaks: Peaks? = null

    private var closed = false
    private var generation = 0
    private var film: DopeFilm? = null
    private var track: File? = null
    private var plan: Map<Long, String> = emptyMap()
    private var grid = DopeGrid(emptyList(), 24, 0)
    private var shownFrame = Int.MIN_VALUE
    private var pictureSeq = 0
    private var backCallback: Any? = null
    private var player: MediaPlayer? = null
    private var playUntilUs: Long? = null
    private var frames = 48f

    private val lifecycle = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityPaused(a: Activity) { if (a === act) stopAudio() }
        override fun onActivityCreated(a: Activity, b: Bundle?) {}
        override fun onActivityStarted(a: Activity) {}
        override fun onActivityResumed(a: Activity) {}
        override fun onActivityStopped(a: Activity) {}
        override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
        override fun onActivityDestroyed(a: Activity) {}
    }

    private fun button(label: String, onClick: () -> Unit) = TextView(act).apply {
        text = label
        textSize = 14f
        gravity = Gravity.CENTER
        dress()
        setPadding(dp(DopeArrange.BUTTON_PAD_DP), dp(8), dp(DopeArrange.BUTTON_PAD_DP), dp(8))
        minWidth = dp(DopeArrange.BUTTON_MIN_DP)
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun row() = LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(8), dp(3), dp(8), dp(3))
    }

    private fun LinearLayout.add(v: android.view.View) =
        addView(v, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(3); rightMargin = dp(3) })

    init {
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Earth.GROUND)
        root.isClickable = true
        root.isFocusable = true

        header.apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(16), dp(4))
        }
        header.addView(TextView(act).apply {
            text = act.getString(R.string.films_back_glyph)
            contentDescription = act.getString(R.string.films_back)
            textSize = 26f
            setTextColor(Earth.TEXT)
            gravity = Gravity.CENTER
            setOnClickListener { close() }
        }, LinearLayout.LayoutParams(dp(Films.BACK_DP), dp(Films.BACK_DP)))
        header.addView(TextView(act).apply {
            text = act.getString(R.string.dope_title)
            textSize = 20f
            setTextColor(Earth.TEXT)
            typeface = EarthViews.face(act, 500)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(header, LinearLayout.LayoutParams(-1, -2))

        // No sound track yet.
        empty.orientation = LinearLayout.VERTICAL
        empty.setPadding(dp(20), dp(12), dp(20), dp(12))
        empty.addView(TextView(act).apply {
            text = act.getString(R.string.dope_explain)
            textSize = 15f
            setTextColor(Earth.TEXT)
            setLineSpacing(0f, 1.2f)
        })
        empty.addView(button(act.getString(R.string.dope_add)) { host.pickSound() },
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(20) })
        root.addView(empty, LinearLayout.LayoutParams(-1, 0, 1f))

        // With a track. The views are made once; arrange() places them for the window.
        body.orientation = LinearLayout.VERTICAL
        picture.setBackgroundColor(Earth.SURFACE)
        picture.scaleType = ImageView.ScaleType.CENTER_CROP
        infoCol.orientation = LinearLayout.VERTICAL
        info.textSize = 16f
        info.setTextColor(Earth.TEXT)
        statusLine.textSize = 12f
        statusLine.setTextColor(grey)
        infoCol.addView(info)
        infoCol.addView(statusLine)

        controls.add(button("‹") { step(-1) }.apply { contentDescription = act.getString(R.string.dope_step_back) })
        controls.add(button("›") { step(1) }.apply { contentDescription = act.getString(R.string.dope_step_forward) })
        playBtn.apply {
            text = act.getString(R.string.dope_play)
            textSize = 14f
            gravity = Gravity.CENTER
            dress()
            typeface = EarthViews.face(act, 500)
            setPadding(dp(DopeArrange.BUTTON_PAD_DP), dp(8), dp(DopeArrange.BUTTON_PAD_DP), dp(8))
            isClickable = true
            setOnClickListener { if (player != null) stopAudio() else startAudio(timeline.playheadUs, null) }
        }
        controls.add(playBtn)
        sliceBtn = button(act.getString(R.string.dope_slice)) { playSlice() }
        controls.add(sliceBtn)
        controls.add(button("−") { zoom(1.5f) }.apply { contentDescription = act.getString(R.string.dope_zoom_out) })
        controls.add(button("+") { zoom(1f / 1.5f) }.apply { contentDescription = act.getString(R.string.dope_zoom_in) })
        // A film with no sound has nothing to play here; it is offered a track instead.
        addSoundBtn = button(act.getString(R.string.dope_add_short)) { host.pickSound() }
        controls.add(addSoundBtn)
        controlsScroll.isHorizontalScrollBarEnabled = false
        controlsScroll.addView(controls)

        for (l in listOf("A", "E", "I", "O", "U", "M", "F", "L")) markViews += labelButton(l, l)
        markViews += labelButton(act.getString(R.string.dope_beat), act.getString(R.string.dope_beat))
        markViews += button(act.getString(R.string.dope_clear)) { setLabel("") }
        markViews += button(act.getString(R.string.dope_free)) { askFreeLabel() }
        marksColumn.orientation = LinearLayout.VERTICAL
        marksScroll.isHorizontalScrollBarEnabled = false
        marksScroll.addView(marksColumn)

        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        arrange(DopeArrange.of(1, 2), force = true)
        root.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or_, ob ->
            if (r - l != or_ - ol || b - t != ob - ot) {
                val w = ((r - l) / density).toInt()
                val h = ((b - t) / density).toInt()
                if (w > 0 && h > 0) arrange(DopeArrange.of(w, h))
            }
        }

        timeline.onSeek = { us -> stopAudio(); moveTo(us, follow = false) }
        timeline.onZoom = { f -> frames = f }
        timeline.labelOf = { i -> labelOf(i) }
        timeline.plannedUnder = { i -> plannedUnder(i) }
    }

    /**
     * Puts the pieces where [a] says. Portrait stacks them (picture and info, the
     * controls, the timeline, the label buttons in two rows). Landscape gives the
     * picture strip the controls too and the buttons one row, and the timeline keeps
     * what is left. The timeline view itself is never recreated, so its playhead and
     * zoom survive.
     */
    private fun arrange(a: DopeArrange, force: Boolean = false) {
        if (!force && a == arranged) return
        arranged = a
        for (v in listOf<android.view.View>(picture, infoCol, controlsScroll, topRow, timeline, marksScroll)) {
            (v.parent as? ViewGroup)?.removeView(v)
        }
        for (v in markViews) (v.parent as? ViewGroup)?.removeView(v)
        marksColumn.removeAllViews()
        topRow.removeAllViews()
        if (controlsScroll.parent === header) header.removeView(controlsScroll)
        body.removeAllViews()
        topRow.orientation = LinearLayout.HORIZONTAL
        topRow.gravity = Gravity.CENTER_VERTICAL
        topRow.setPadding(dp(8), dp(3), dp(8), dp(3))
        topRow.addView(picture, LinearLayout.LayoutParams(dp(a.pictureWDp), dp(a.pictureHDp)))
        topRow.addView(infoCol, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(10) })
        // In landscape the controls ride in the header beside the title, where they fit.
        if (a.controlsInHeader) header.addView(controlsScroll, LinearLayout.LayoutParams(-2, -2))
        body.addView(topRow, LinearLayout.LayoutParams(-1, -2))
        if (!a.controlsInHeader) body.addView(controlsScroll, LinearLayout.LayoutParams(-1, -2))
        body.addView(timeline, LinearLayout.LayoutParams(-1, 0, 1f))
        val per = (markViews.size + a.labelRows - 1) / a.labelRows
        for (chunk in markViews.chunked(per)) {
            val r = row()
            chunk.forEach { r.add(it) }
            marksColumn.addView(r)
        }
        body.addView(marksScroll, LinearLayout.LayoutParams(-1, -2))
    }

    private fun labelButton(shown: String, value: String): TextView {
        val b = button(shown) { setLabel(value) }
        labelButtons += value to b
        return b
    }

    // ------------------------------------------------------------ open / close

    fun show() {
        act.addContentView(root, ViewGroup.LayoutParams(-1, -1))
        // Over the whole screen, camera hole included: the header and the content
        // keep clear of the hole, the page's background does not.
        CutoutPad.keepClear(root)
        if (Build.VERSION.SDK_INT >= 33) {
            val cb = android.window.OnBackInvokedCallback { close() }
            backCallback = cb
            act.onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
        }
        act.application.registerActivityLifecycleCallbacks(lifecycle)
        reload(first = true)
    }

    val isOpen get() = !closed

    /** Closes the page. True if it was open (so a back press has been used up). */
    fun close(): Boolean {
        if (closed) return false
        closed = true
        generation++
        stopAudio()
        sound.cancelled = true
        act.application.unregisterActivityLifecycleCallbacks(lifecycle)
        if (Build.VERSION.SDK_INT >= 33) {
            (backCallback as? android.window.OnBackInvokedCallback)?.let {
                act.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it)
            }
        }
        worker.shutdownNow()
        loader.shutdownNow()
        (root.parent as? ViewGroup)?.removeView(root)
        onClosed()
        return true
    }

    /** Re-reads the film and the track, after a sound was added or taken away. */
    fun reload(first: Boolean = false) {
        if (closed) return
        stopAudio()
        val f = host.snapshot()
        film = f
        val t = f?.let { Soundtrack.find(it.dir) }
        track = t
        if (f == null) {
            empty.visibility = android.view.View.VISIBLE
            body.visibility = android.view.View.GONE
            return
        }
        plan = DopePlan.read(f.dir, DopeGrid(f.holds, f.fps, 0).timeline)
        empty.visibility = android.view.View.GONE
        body.visibility = android.view.View.VISIBLE
        val silent = t == null
        playBtn.visibility = if (silent) android.view.View.GONE else android.view.View.VISIBLE
        sliceBtn.visibility = playBtn.visibility
        addSoundBtn.visibility = if (silent) android.view.View.VISIBLE else android.view.View.GONE
        peaks = null
        timeline.hasSound = !silent
        applyGrid(null)
        if (silent) {
            // No sound to read: the sheet is the frames and their notes, with room after
            // the end to plan in (12-18; it used to open only for a film with a track).
            statusLine.text = ""
            ++generation
            if (first || timeline.playheadUs == 0L) {
                // Once the sheet has its width: placed before that, the playhead is
                // scrolled to as if the view were one pixel wide.
                val gen = generation
                timeline.post {
                    if (closed || gen != generation) return@post
                    val at = if (f.selected in 0 until grid.shot) grid.startUs(f.selected) else 0L
                    timeline.setZoom(frames)
                    moveTo(at, follow = true)
                }
            }
            return
        }
        statusLine.text = act.getString(R.string.dope_reading)
        val gen = ++generation
        worker.execute {
            val peaks = sound.peaks(f.dir)
            ui.post {
                if (closed || gen != generation) return@post
                if (peaks == null) {
                    statusLine.text = act.getString(R.string.dope_unreadable)
                    return@post
                }
                statusLine.text = ""
                this.peaks = peaks
                applyGrid(peaks)
                if (first || timeline.playheadUs == 0L) {
                    val at = if (f.selected in 0 until grid.shot) grid.startUs(f.selected) else 0L
                    timeline.setZoom(frames)
                    moveTo(at, follow = true)
                }
            }
        }
    }

    /**
     * Picks up a change to the film made while the page is open (a frame that landed,
     * a hold, an undo, a label) without moving the playhead or the zoom. Cheap when
     * nothing changed, so it can be called from every repaint.
     */
    fun refresh() {
        if (closed) return
        val f = host.snapshot() ?: return
        if (film?.sameAs(f) == true) return
        film = f
        plan = DopePlan.read(f.dir, DopeGrid(f.holds, f.fps, 0).timeline)
        applyGrid(peaks)
    }

    private fun applyGrid(peaks: Peaks?) {
        val f = film ?: return
        grid = DopeGrid(f.holds, f.fps, peaks?.durationUs ?: 0L,
            planEnd = (plan.keys.maxOrNull() ?: -1L) + 1,
            ahead = DopeLogic.aheadBeats(f.fps, hasSound = track != null))
        timeline.grid = grid
        timeline.peaks = peaks
        shownFrame = Int.MIN_VALUE
        moveTo(timeline.playheadUs, follow = false)
    }

    // ------------------------------------------------------------ playhead

    private fun labelOf(i: Int): String =
        if (grid.isShot(i)) film?.labels?.getOrNull(i).orEmpty()
        else plan[DopePlan.beatOfPlanned(grid.timeline, i)].orEmpty()

    /** A plan entry now under shot frame [i] because its hold grew: shown dimmed, never applied. */
    private fun plannedUnder(i: Int): String {
        if (plan.isEmpty() || !grid.isShot(i)) return ""
        val tl = grid.timeline
        return DopePlan.entryIn(plan, tl.startBeat(i), tl.startBeat(i + 1))?.second.orEmpty()
    }

    private fun currentFrame() = grid.frameAtUs(timeline.playheadUs)

    private fun moveTo(us: Long, follow: Boolean) {
        timeline.setPlayhead(us, follow)
        val i = currentFrame()
        val label = if (i >= 0) labelOf(i) else ""
        info.text = if (i < 0) "" else {
            val base = act.getString(R.string.dope_info, i + 1,
                Length.ofMicros(timeline.playheadUs))
            base + (if (label.isNotEmpty()) " · $label" else "") +
                (if (!grid.isShot(i)) " · " + act.getString(R.string.dope_not_shot) else "")
        }
        for ((v, b) in labelButtons) {
            val on = label == v
            // The frame's label, if it has one, in moss: the label that is on.
            b.dress(if (on) EarthViews.Look.ON else EarthViews.Look.PLAIN)
            b.isSelected = on
        }
        if (i != shownFrame) { shownFrame = i; loadPicture(i) }
    }

    private fun step(by: Int) {
        stopAudio()
        val i = currentFrame().let { if (it < 0) 0 else it }
        val n = (i + by).coerceIn(0, (grid.frames - 1).coerceAtLeast(0))
        moveTo(grid.startUs(n), follow = true)
    }

    private fun zoom(factor: Float) {
        frames = DopeLogic.clampFrames(frames * factor)
        timeline.setZoom(frames)
    }

    private fun loadPicture(i: Int) {
        val f = film ?: return
        val seq = ++pictureSeq
        if (i < 0 || !grid.isShot(i)) { picture.setImageDrawable(null); return }
        val frame = f.frames.getOrNull(i) ?: run { picture.setImageDrawable(null); return }
        runCatching {
            loader.execute {
                val t = host.thumb(frame, f.thumbsDir) ?: return@execute
                val bm = BitmapFactory.decodeFile(t.absolutePath) ?: return@execute
                ui.post { if (!closed && seq == pictureSeq) picture.setImageBitmap(bm) }
            }
        }
    }

    // ------------------------------------------------------------ labels

    private fun setLabel(raw: String, i: Int = currentFrame()) {
        val f = film ?: return
        if (i < 0) return
        val label = DopeLogic.cleanLabel(raw)
        if (grid.isShot(i)) {
            if (!host.setLabel(i, label)) {
                Toast.makeText(act, act.getString(R.string.dope_busy), Toast.LENGTH_SHORT).show()
                return
            }
            film = host.snapshot() ?: f
        } else {
            val next = DopePlan.set(plan, DopePlan.beatOfPlanned(grid.timeline, i), label)
            if (!DopePlan.write(f.dir, next)) {
                Toast.makeText(act, act.getString(R.string.dope_plan_failed), Toast.LENGTH_SHORT).show()
                return
            }
            plan = next
            // The sheet keeps its room after the last note.
            applyGrid(peaks)
        }
        timeline.invalidate()
        moveTo(timeline.playheadUs, follow = false)
    }

    private fun askFreeLabel() {
        // The frame is taken now, when the note is asked for. The sound plays on under
        // the dialog and moves the playhead, so read at OK the note landed seconds
        // later, on a frame the animator never chose.
        val at = currentFrame()
        val input = EditText(act).apply {
            filters = arrayOf(InputFilter.LengthFilter(DopeLogic.NOTE_MAX))
            setSingleLine()
            hint = act.getString(R.string.dope_free_hint)
        }
        val d = AlertDialog.Builder(act)
            .setTitle(R.string.dope_free_title)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ -> setLabel(input.text.toString(), at) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        DialogInk.match(d)
        Typing.reachable(d, input, act.getString(android.R.string.ok))
    }

    // ------------------------------------------------------------ audio

    private fun playSlice() {
        val i = currentFrame()
        if (i < 0) return
        startAudio(grid.startUs(i), grid.endUs(i))
    }

    /**
     * Plays the track from [fromUs] (to [untilUs] when given). The playhead and the
     * picture follow the player's own clock through the grid's beat times, so what is
     * shown is what the export would show at the moment being heard.
     */
    private fun startAudio(fromUs: Long, untilUs: Long?) {
        stopAudio()
        val file = track ?: return
        val mp = MediaPlayer()
        player = mp
        playUntilUs = untilUs
        playBtn.text = act.getString(R.string.dope_stop)
        try {
            mp.setDataSource(file.absolutePath)
            mp.setOnErrorListener { _, _, _ -> stopAudio(); true }
            mp.setOnCompletionListener { p -> if (player === p) stopAudio() }
            mp.setOnSeekCompleteListener { p -> if (player === p) { p.start(); tick(p) } }
            mp.setOnPreparedListener { p ->
                if (player === p) p.seekTo(fromUs / 1000, MediaPlayer.SEEK_CLOSEST)
            }
            mp.prepareAsync()
        } catch (_: Throwable) {
            stopAudio()
            Toast.makeText(act, act.getString(R.string.dope_unreadable), Toast.LENGTH_SHORT).show()
        }
    }

    private fun tick(p: MediaPlayer) {
        if (closed || player !== p) return
        val pos = runCatching { p.currentPosition * 1000L }.getOrDefault(0L)
        val until = playUntilUs
        if (until != null && pos >= until) {
            val start = grid.startUs(currentFrame().coerceAtLeast(0))
            stopAudio()
            moveTo(start, follow = false)
            return
        }
        moveTo(pos, follow = true)
        ui.postDelayed({ tick(p) }, 30)
    }

    /** Releases the player. Safe to call at any time, any number of times. */
    private fun stopAudio() {
        val p = player ?: return
        player = null
        playUntilUs = null
        runCatching { p.setOnSeekCompleteListener(null); p.setOnCompletionListener(null) }
        runCatching { p.stop() }
        runCatching { p.release() }
        playBtn.text = act.getString(R.string.dope_play)
    }
}
