package com.wanderwildwood.komadori

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.FileProvider
import java.io.File

/** The film as it stood when the Export page was opened. */
class ExportFilm(
    val dir: File,
    val frames: List<File>,
    /** One per frame, each at least one. */
    val holds: List<Int>,
    val fps: Int,
    /** How many frames carry a picture adjustment. */
    val adjusted: Int,
    val greenScreen: Boolean,
    /** The sound track's file name, or null when the film has none. */
    val sound: String?,
    /** The delivery aspect (width over height), or zero or less for none: the film is kept whole. */
    val ratio: Float = 0f,
)

/** What the Export page needs from the capture screen. Every action is today's own code. */
interface ExportHost {
    val activity: Activity
    /** Read on the main thread; null when there is no film or it has no frames. */
    fun film(): ExportFilm?
    /** A frame's pixel size from its header. Called off the main thread. */
    fun frameSize(frame: File): Export.Size?
    /** The choices made for this film: movie or GIF, and the fades. Setting them keeps them with the film. */
    var options: ExportOptions
    /**
     * Ask where the movie or GIF (whichever [options] says) should go and make it there: the picker, the progress
     * dialog with Cancel, the copy into the chosen document. A film that was saved
     * comes back through [ExportPage.saved]; anything else through [ExportPage.note].
     */
    fun makeVideo()
    /**
     * Write export.txt and export-command.txt into the film's folder, then [done] on the
     * main thread: true when both were written. Not always called back: a film changed
     * or a screen closed while the sizes were read leaves the page as it was.
     */
    fun writeRecipe(done: (Boolean) -> Unit)
    /** The Film page, from the film's name in the header. */
    fun openFilm()
    /** How many frames have exposure passes (Passes); 0 hides the passes part of the page. */
    fun passFrames(): Int = 0
    /** Ask where one pass's movie should go and make it there, as [makeVideo] does the film's. */
    fun makePass(dark: Boolean) {}
}

/**
 * Export as its own step: one page that says what the film is, makes the video on the
 * phone, and writes the ffmpeg recipe for a computer.
 *
 * The two exports used to be two entries fifteen rows down the Edit list, "Export" and
 * "Export MP4…", and nothing said which was which or what either would do to a film
 * with a green screen or mixed frame sizes. Here the film is described first, the
 * common case is the one big button, and the recipe is a named second choice with its
 * files' names and a way to get them off the phone.
 *
 * An overlay on the capture screen's own window, like [FilmsPage], so the camera
 * session is never touched by opening it. It makes nothing itself: both exports are
 * the capture screen's existing ones, reached through [ExportHost].
 */
class ExportPage(private val host: ExportHost, private val onClosed: () -> Unit) {

    private val act = host.activity
    // Read each time: a display size change is handled in place, and what is built
    // after it must come out at the new density, not the one this was made at.
    private val density: Float get() = act.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    private val grey = Earth.QUIET
    /** A warning on the page: clay, the palette's caution. */
    private val warning = Earth.CLAY_EDGE

    private val root = LinearLayout(act)
    private val scroll = ScrollView(act)
    private val column = LinearLayout(act)
    private val filmView = TextView(act)
    private val countView = line(16f, Earth.TEXT)
    private val sizeView = line(13f, grey)
    private val soundView = line(13f, grey)
    private val adjustView = line(13f, grey)
    private val greenView = line(13f, grey)
    private val savedView = line(15f, Earth.TEXT)
    private val savedDetail = line(13f, grey)
    private val result = LinearLayout(act)
    private val filesView = line(13f, grey)
    private val messageView = TextView(act)

    /** "Write the recipe files". Public for the harness, which taps it. */
    val write: TextView = button(R.string.export_recipe_write, primary = false) { writeRecipe() }
    private val share = button(R.string.export_recipe_share, primary = false) { shareRecipe() }
    private val copy = button(R.string.export_recipe_copy, primary = false) { copyCommand() }
    private val make = button(R.string.export_save_movie, primary = true) { host.makeVideo() }
    private val makeAbout = line(13f, grey)
    private val fadedView = line(13f, grey)
    private var options = host.options
    private var common: Export.Size? = null
    private val refreshers = mutableListOf<() -> Unit>()
    /** What the last saved file was, for the Share button's words. */
    private var savedMake = Make.MOVIE
    private val shareSaved = button(R.string.export_share_video, primary = false) { shareVideo() }
    private val passes = LinearLayout(act)
    private val passesAbout = line(13f, grey)
    /** "Darker pass" and "Brighter pass". Public for the harness. */
    val makeDark: TextView = button(R.string.export_pass_dark, primary = false) { host.makePass(true) }
    val makeBright: TextView = button(R.string.export_pass_bright, primary = false) { host.makePass(false) }
    /** Whether the passes part is on the page, for the harness. */
    val passesShown: Boolean get() = passes.visibility == View.VISIBLE

    /** The page's choices, for the harness. */
    val currentOptions: ExportOptions get() = options

    /** What the page says about the choice under Make, for the harness. */
    val makeAboutText: String get() = makeAbout.text.toString()

    /** The line that says how long the film runs with its fades, for the harness. */
    val fadedText: String get() = if (fadedView.visibility == View.VISIBLE) fadedView.text.toString() else ""

    /** The main button's label, for the harness. */
    val saveLabel: String get() = make.text.toString()

    /** Picks a choice as a tap would, for the harness. */
    fun choose(m: Make) = change { it.copy(make = m) }
    fun chooseFadeIn(f: FadeTo) = change { it.copy(fadeIn = f) }
    fun chooseFadeOut(f: FadeTo) = change { it.copy(fadeOut = f) }
    fun chooseLength(l: FadeLength) = change { it.copy(length = l) }

    private var film: ExportFilm? = null
    private var savedUri: Uri? = null
    private var closed = false
    private var backCallback: Any? = null

    /**
     * Whether the recipe files were written while this page has been open.
     *
     * Files left by an earlier export may describe a film that has since been
     * edited, and a stale command renders the wrong film without a word. So Share
     * and Copy wait for a write made now, of the film as it is.
     */
    var recipeReady = false
        private set

    /** What the page says about the film's length, for the harness. */
    val countText: String get() = countView.text.toString()

    /** What the page says about the recipe files, for the harness. */
    val filesText: String get() = filesView.text.toString()

    private fun line(sp: Float, color: Int) = TextView(act).apply {
        textSize = sp
        setTextColor(color)
        setPadding(dp(16), dp(3), dp(16), dp(3))
    }

    private fun button(label: Int, primary: Boolean, onClick: () -> Unit) = TextView(act).apply {
        text = act.getString(label)
        textSize = 16f
        gravity = Gravity.CENTER
        minHeight = dp(if (primary) 56 else 52)
        setPadding(dp(12), dp(8), dp(12), dp(8))
        // The page's one main action (Save) is clay with dark words; the rest are plain surfaces.
        dress(if (primary) EarthViews.Look.MAIN else EarthViews.Look.PLAIN, if (primary) 10f else 8f)
        if (primary) typeface = EarthViews.face(act, 700)
        setOnClickListener { onClick() }
    }

    /** A small quiet heading over a group of choices. */
    private fun heading(label: Int, top: Int) = TextView(act).apply {
        text = act.getString(label)
        textSize = 13f
        quiet()
        setPadding(dp(16), dp(top), dp(16), dp(0))
    }

    /**
     * A row of choices side by side, one lit. [selected] says which is lit now; a tap
     * calls [onPick] with its place and the row is redrawn along with the rest of the page.
     */
    private fun choice(labels: List<Int>, selected: () -> Int, onPick: (Int) -> Unit): LinearLayout {
        val row = LinearLayout(act)
        row.orientation = LinearLayout.HORIZONTAL
        // A segmented control: the options on one surface, the chosen one in moss.
        row.background = EarthViews.surface(act, radiusDp = 10f, edgeDp = 0f)
        row.setPadding(dp(4), dp(4), dp(4), dp(4))
        val cells = labels.mapIndexed { i, l ->
            TextView(act).apply {
                text = act.getString(l)
                textSize = 15f
                gravity = Gravity.CENTER
                minHeight = dp(48)
                setPadding(dp(6), dp(6), dp(6), dp(6))
                setOnClickListener { onPick(i) }
            }
        }
        for ((i, c) in cells.withIndex())
            row.addView(c, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) leftMargin = dp(4) })
        refreshers += {
            for ((i, c) in cells.withIndex()) {
                val on = i == selected()
                c.background = if (on) EarthViews.surface(act, Earth.MOSS, Earth.MOSS, 6f) else EarthViews.ghost(act)
                c.setTextColor(if (on) Earth.INK else Earth.TEXT)
                c.isSelected = on
            }
        }
        return row
    }

    /** Applies a change to the choices, keeps it with the film, and redraws what depends on it. */
    private fun change(f: (ExportOptions) -> ExportOptions) {
        val next = f(options)
        if (next == options) return
        options = next
        host.options = next
        // Fades are written into the recipe, so a recipe written before this one is stale.
        if (recipeReady) { setReady(false); filesView.text = act.getString(R.string.export_recipe_not_yet) }
        refreshOptions()
    }

    /** Redraws everything that follows from the choices: the lit cells, the sentences, the button. */
    private fun refreshOptions() {
        for (r in refreshers) r()
        val f = film
        val gif = options.make == Make.GIF
        make.text = act.getString(if (gif) R.string.export_save_gif else R.string.export_save_movie)
        makeAbout.text = if (!gif) act.getString(R.string.export_make_about) else {
            val base = act.getString(R.string.export_gif_about, Gif.WIDTH)
            val c = common
            if (f == null || c == null) base else {
                val size = Gif.size(Mp4Plan.deliverySize(Mp4Plan.Dims(c.w, c.h), f.ratio))
                val bytes = Gif.estimateBytes(size, Gif.pictures(f.frames.size, options, f.fps))
                val about = ExportFacts.bytes(bytes)
                base + " " + act.getString(
                    if (bytes <= SMALL_ENOUGH) R.string.export_gif_small else R.string.export_gif_big, about)
            }
        }
        if (f != null && options.hasFades) {
            val us = Fades.durationUs(f.holds, options, f.fps)
            fadedView.text = act.getString(R.string.export_with_fades, Length.ofMicros(us))
            fadedView.visibility = View.VISIBLE
        } else fadedView.visibility = View.GONE
    }

    private fun wide() = LinearLayout.LayoutParams(-1, -2).apply {
        leftMargin = dp(16); rightMargin = dp(16); topMargin = dp(10)
    }

    init {
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Earth.GROUND)
        // Swallow touches so nothing reaches Review underneath.
        root.isClickable = true
        root.isFocusable = true

        val header = LinearLayout(act).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(16), dp(4))
        }
        header.addView(IconLabel.only(act, Icons.BACK, act.getString(R.string.films_back)) { close() },
            LinearLayout.LayoutParams(dp(Films.BACK_DP), dp(Films.BACK_DP)))
        header.addView(TextView(act).apply {
            text = act.getString(R.string.export_title)
            textSize = 20f
            setTextColor(Earth.TEXT)
            typeface = EarthViews.face(act, 500)
            IconLabel.put(this, Icons.EXPORT, sizeDp = 20f, gapDp = 8f)
        }, LinearLayout.LayoutParams(-2, -2))
        filmView.apply {
            textSize = 13f
            setTextColor(grey)
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            // The film's name opens the Film page (rename it, its sound, the other films).
            setPadding(dp(10), 0, dp(10), 0)
            minHeight = dp(48)
            background = EarthViews.ghost(act)
            isClickable = true
            setOnClickListener { host.openFilm() }
        }
        header.addView(filmView, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(12) })
        root.addView(header, LinearLayout.LayoutParams(-1, -2))

        column.orientation = LinearLayout.VERTICAL
        column.setPadding(0, dp(4), 0, dp(20))
        for (v in listOf(countView, sizeView, soundView, adjustView, greenView))
            column.addView(v, LinearLayout.LayoutParams(-1, -2))

        column.addView(heading(R.string.export_make_head, 18))
        column.addView(choice(listOf(R.string.export_make_movie, R.string.export_make_gif),
            { options.make.ordinal }) { change { o -> o.copy(make = Make.values()[it]) } }, wide().apply { topMargin = dp(4) })
        column.addView(makeAbout, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })

        val fadeColors = listOf(R.string.export_fade_none, R.string.export_fade_black, R.string.export_fade_white)
        column.addView(heading(R.string.export_fade_in, 16))
        column.addView(choice(fadeColors, { options.fadeIn.ordinal }) {
            change { o -> o.copy(fadeIn = FadeTo.values()[it]) } }, wide().apply { topMargin = dp(4) })
        column.addView(heading(R.string.export_fade_out, 12))
        column.addView(choice(fadeColors, { options.fadeOut.ordinal }) {
            change { o -> o.copy(fadeOut = FadeTo.values()[it]) } }, wide().apply { topMargin = dp(4) })
        column.addView(heading(R.string.export_fade_length, 12))
        column.addView(choice(listOf(R.string.export_len_half, R.string.export_len_one, R.string.export_len_two),
            { options.length.ordinal }) { change { o -> o.copy(length = FadeLength.values()[it]) } },
            wide().apply { topMargin = dp(4) })
        column.addView(fadedView, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })

        column.addView(make, wide().apply { topMargin = dp(16) })

        // What a finished video leaves on the page: where it went, and Share.
        result.orientation = LinearLayout.VERTICAL
        result.visibility = View.GONE
        result.addView(savedView, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        result.addView(savedDetail, LinearLayout.LayoutParams(-1, -2))
        result.addView(shareSaved, wide())
        column.addView(result, LinearLayout.LayoutParams(-1, -2))

        // Only for a film shot with exposure passes: each one as its own movie, timed
        // as the film is, to lay over it in an editor.
        passes.orientation = LinearLayout.VERTICAL
        passes.visibility = View.GONE
        passes.addView(TextView(act).apply {
            text = act.getString(R.string.export_passes_head)
            textSize = 13f
            quiet()
            setPadding(dp(16), dp(26), dp(16), dp(4))
        }, LinearLayout.LayoutParams(-1, -2))
        passes.addView(passesAbout, LinearLayout.LayoutParams(-1, -2))
        passes.addView(makeDark, wide())
        passes.addView(makeBright, wide())
        column.addView(passes, LinearLayout.LayoutParams(-1, -2))

        column.addView(TextView(act).apply {
            text = act.getString(R.string.export_recipe_head)
            textSize = 13f
            quiet()
            setPadding(dp(16), dp(26), dp(16), dp(4))
        }, LinearLayout.LayoutParams(-1, -2))
        column.addView(line(13f, grey).apply { text = act.getString(R.string.export_recipe_about) },
            LinearLayout.LayoutParams(-1, -2))
        column.addView(write, wide())
        column.addView(filesView, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        // One under the other, not side by side: "Share the two files" does not fit
        // half of a 360dp screen at a readable size, and the page scrolls anyway.
        column.addView(share, wide())
        column.addView(copy, wide())

        scroll.addView(column, ViewGroup.LayoutParams(-1, -2))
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

    val isOpen get() = !closed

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
        describe()
        refreshOptions()
        val withPasses = host.passFrames()
        passes.visibility = if (withPasses > 0) View.VISIBLE else View.GONE
        if (withPasses > 0) passesAbout.text = act.resources.getQuantityString(
            R.plurals.export_passes_about, withPasses, withPasses, film?.frames?.size ?: withPasses)
    }

    /** Closes the page. True if it was open (so a back press has been used up). */
    fun close(): Boolean {
        if (closed) return false
        closed = true
        if (Build.VERSION.SDK_INT >= 33) {
            (backCallback as? android.window.OnBackInvokedCallback)?.let {
                act.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it)
            }
        }
        (root.parent as? ViewGroup)?.removeView(root)
        onClosed()
        return true
    }

    /**
     * What the capture screen would have put on its status line, which this page
     * covers: a refusal, a warning about mixed sizes, "Export canceled".
     */
    fun note(msg: String, warn: Boolean = false) {
        if (closed) return
        messageView.text = msg
        messageView.setTextColor(if (warn) warning else Earth.TEXT)
        messageView.visibility = View.VISIBLE
        // The line sits under the scroll area and takes room from it, so the last
        // button would be left half hidden. Scroll once the new size is laid out.
        val toEnd = Runnable { scroll.smoothScrollTo(0, maxOf(0, column.height - scroll.height)) }
        messageView.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(v: View?, l: Int, t: Int, r: Int, b: Int,
                                        ol: Int, ot: Int, or: Int, ob: Int) {
                messageView.removeOnLayoutChangeListener(this)
                scroll.post(toEnd)
            }
        })
        scroll.post(toEnd)
    }

    // ------------------------------------------------------------ the summary

    /**
     * Say what the film is. The film cannot change while this page is up -- it covers
     * every control that edits one -- so it is read once.
     */
    private fun describe() {
        val f = host.film()
        film = f
        if (f == null) {
            countView.text = act.getString(R.string.mp4_no_frames)
            for (v in listOf(sizeView, soundView, adjustView, greenView)) v.visibility = View.GONE
            return
        }
        filmView.text = act.getString(R.string.film_name_link,
            Films.displayName(f.dir.name, act.getString(R.string.films_untitled)))
        val c = ExportFacts.count(f.holds, f.fps)
        val frames = act.resources.getQuantityString(R.plurals.export_frames, c.frames, c.frames)
        countView.text =
            if (c.held) act.getString(R.string.export_count_held, frames, c.total, c.fps, c.seconds)
            else act.getString(R.string.export_count, frames, c.fps, c.seconds)
        soundView.text =
            if (f.sound != null) act.getString(R.string.export_sound_on, f.sound)
            else act.getString(R.string.export_sound_off)
        adjustView.text =
            if (f.adjusted > 0) act.resources.getQuantityString(R.plurals.export_adjusted, f.adjusted, f.adjusted)
            else act.getString(R.string.export_adjusted_none)
        greenView.text = act.getString(
            if (f.greenScreen) R.string.export_green_on else R.string.export_green_off)
        if (f.greenScreen) greenView.setTextColor(Earth.TEXT)
        filesView.text = act.getString(R.string.export_recipe_not_yet)
        setReady(false)

        // Every frame's header is read for the sizes, which on a long film is long
        // enough to notice: off the main thread, with the line saying so meanwhile.
        sizeView.text = act.getString(R.string.export_size_reading)
        Thread {
            val sized = f.frames.map { runCatching { host.frameSize(it) }.getOrNull() }
            act.runOnUiThread { if (!closed) showSizes(ExportFacts.sizes(sized), f.frames.size) }
        }.start()
    }

    private fun showSizes(s: ExportFacts.Sizes, frames: Int) {
        val common = s.common
        when {
            s.unreadable > 0 -> {
                sizeView.text = act.getString(R.string.export_unreadable, s.unreadable, frames)
                sizeView.setTextColor(warning)
            }
            s.mixed && common != null -> {
                sizeView.text = act.getString(R.string.export_size_mixed, s.summary, common.toString())
                sizeView.setTextColor(warning)
            }
            common != null && s.scaled > 0 -> sizeView.text = act.resources.getQuantityString(
                R.plurals.export_size_scaled, s.scaled, common.toString(), s.scaled)
            common != null -> sizeView.text = act.getString(R.string.export_size, common.toString())
            else -> sizeView.text = act.getString(R.string.mp4_no_size)
        }
        this.common = common
        refreshOptions()
    }

    // ------------------------------------------------------------ the video

    /**
     * The video was made and saved to [target]: say where, and offer to share it.
     * [gif] is what was made, not what Make is set to: a pass movie is always an MP4.
     */
    fun saved(target: Uri, r: Mp4Encoder.Result.Done, gif: Boolean) {
        if (closed) return
        savedUri = target
        savedMake = if (gif) Make.GIF else Make.MOVIE
        shareSaved.text = act.getString(
            if (savedMake == Make.GIF) R.string.export_share_gif else R.string.export_share_video)
        val name = runCatching {
            act.contentResolver.query(target, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()
        val id = runCatching { DocumentsContract.getDocumentId(target) }.getOrNull()
        val place = ExportFacts.savedWhere(target.authority, id, name)
        savedView.text = when {
            place.path.isEmpty() -> act.getString(R.string.export_saved_plain)
            place.kind == ExportFacts.Kind.PHONE -> act.getString(R.string.export_saved_phone, place.path)
            place.kind == ExportFacts.Kind.CARD -> act.getString(R.string.export_saved_card, place.path)
            place.kind == ExportFacts.Kind.DOWNLOADS -> act.getString(R.string.export_saved_downloads, place.path)
            else -> act.getString(R.string.export_saved_other, place.path)
        }
        savedDetail.text = act.getString(
            if (r.withSound) R.string.export_saved_detail_sound else R.string.export_saved_detail,
            r.size.toString(), ExportFacts.bytes(r.bytes))
        result.visibility = View.VISIBLE
        messageView.visibility = View.GONE
        scroll.post { scroll.smoothScrollTo(0, maxOf(0, make.top - dp(8))) }
    }

    private fun shareVideo() {
        val uri = savedUri ?: return
        val type = if (savedMake == Make.GIF) Pickers.GIF else Pickers.MP4
        runCatching { act.startActivity(Pickers.share(uri, act.getString(R.string.share_film), type)) }
            .onFailure { note(act.getString(R.string.share_none), true) }
    }

    // ------------------------------------------------------------ the recipe

    private fun setReady(on: Boolean) {
        recipeReady = on
        // Dimmed, not disabled: a tap on a dimmed one says what has to happen first.
        share.alpha = if (on) 1f else 0.4f
        copy.alpha = if (on) 1f else 0.4f
    }

    private fun recipeFiles(): List<File>? =
        film?.let { f -> RECIPE.map { File(f.dir, it) } }?.takeIf { fs -> fs.all { it.isFile && it.length() > 0 } }

    private fun writeRecipe() {
        val f = film ?: return
        messageView.visibility = View.GONE
        // The capture screen says how it went through note(); this only has to know
        // whether both files are there to be shared.
        // Answered later: the frames' sizes are read on a worker first. Until then the
        // files on disk are the last write's and are about to be replaced, or are left
        // as they were if the film changes meanwhile, so Share and Copy wait for this one.
        if (recipeReady) { setReady(false); filesView.text = act.getString(R.string.export_recipe_not_yet) }
        host.writeRecipe { written ->
            val ok = written && recipeFiles() != null
            setReady(ok)
            filesView.text =
                if (ok) act.getString(R.string.export_recipe_files, RECIPE[0], RECIPE[1],
                    ExportFacts.shortPath(f.dir.absolutePath,
                        runCatching { Environment.getExternalStorageDirectory().absolutePath }.getOrNull()))
                else act.getString(R.string.export_recipe_not_yet)
        }
    }

    private fun shareRecipe() {
        val files = if (recipeReady) recipeFiles() else null
        if (files == null) { note(act.getString(R.string.export_recipe_first)); return }
        runCatching {
            val authority = act.packageName + AUTHORITY_SUFFIX
            val uris = ArrayList(files.map { FileProvider.getUriForFile(act, authority, it) })
            act.startActivity(Pickers.shareText(uris, act.getString(R.string.export_recipe_share)))
        }.onFailure {
            android.util.Log.e("komadori", "sharing the recipe files failed: $it")
            note(act.getString(R.string.export_share_none), true)
        }
    }

    private fun copyCommand() {
        val text = (if (recipeReady) recipeFiles() else null)
            ?.let { runCatching { it[1].readText() }.getOrNull() }
        if (text.isNullOrBlank()) { note(act.getString(R.string.export_recipe_first)); return }
        runCatching {
            val clipboard = act.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText(RECIPE[1], text))
        }.onSuccess { note(act.getString(R.string.export_copied)) }
            .onFailure { note(act.getString(R.string.export_copy_failed), true) }
    }

    companion object {
        /** The concat list and the command that reads it, as writeExportList names them. */
        val RECIPE = listOf("export.txt", "export-command.txt")

        /** After the package name: the FileProvider in the manifest, which serves the films folder only. */
        const val AUTHORITY_SUFFIX = ".export"

        /** A GIF this size or smaller is called small enough to send in a message. */
        const val SMALL_ENOUGH = 6L * 1024 * 1024
    }
}
