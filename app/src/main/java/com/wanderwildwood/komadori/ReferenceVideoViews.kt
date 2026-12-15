package com.wanderwildwood.komadori

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import java.io.File

/**
 * The reference video on the camera screen: [over], laid over the picture at a
 * strength and fitted to the frame as the onion skin is (it lives in the zoom layer
 * and zooms with the picture); or [box], a small framed window at the top of the
 * screen. A tap on the box lays it over the picture; a tap on [handle], the empty
 * outline left where the box was, puts it back in the box.
 *
 * Review has its own three ([reviewOver], [reviewBox], [reviewHandle]), stacked just
 * above Review's picture and laid on the frame's rectangle there ([Host.reviewPicture]),
 * so the same box or strength shows beside the frame being stepped through or played.
 *
 * What it shows is asked of the host each time ([Host.filmMs]): the film time of the
 * frame on screen, or null when there is none to match (a page, Review's 1:1 peek).
 */
class ReferenceVideoViews(private val ctx: Context, private val host: Host) {

    interface Host {
        fun projectDir(): File?
        fun requireProjectDir(): File
        fun say(msg: String)
        fun show(b: AlertDialog.Builder): AlertDialog
        fun startPicker(intent: Intent, request: Int)
        fun runOnUi(r: Runnable)
        /** The film time of the frame on screen (live or in Review), or null to show nothing. */
        fun filmMs(): Long?
        /** Where Review's frame is drawn, in the screen's coordinates, or null when Review is not up. */
        fun reviewPicture(): Rect?
    }

    val over = ImageView(ctx).apply {
        visibility = View.GONE
        scaleType = ImageView.ScaleType.FIT_CENTER
    }

    val box = newBox()

    val handle = newHandle()

    val reviewOver = ImageView(ctx).apply {
        visibility = View.GONE
        scaleType = ImageView.ScaleType.FIT_CENTER
    }
    val reviewBox = newBox()
    val reviewHandle = newHandle()

    private fun newBox() = ImageView(ctx).apply {
        visibility = View.GONE
        scaleType = ImageView.ScaleType.FIT_CENTER
        setBackgroundColor(Color.BLACK)
        foreground = outline()
        contentDescription = ctx.getString(R.string.refv_box_desc)
        setOnClickListener { place(ReferenceVideo.Place.OVER) }
    }

    private fun newHandle() = View(ctx).apply {
        visibility = View.GONE
        background = outline()
        contentDescription = ctx.getString(R.string.refv_handle_desc)
        setOnClickListener { place(ReferenceVideo.Place.CORNER) }
    }

    private var settings = ReferenceVideo.Settings()
    private var durationMs = 0L
    private var frame: FrameLayout.LayoutParams? = null
    /** The video's shape, once a picture of it has been seen; the box takes it. */
    private var aspect = 16f / 9f
    private val frames = ReferenceVideoFrames(post = { host.runOnUi(it) }) { _, _, b -> picture(b) }
    private var shown: Bitmap? = null
    /** Review's frame rectangle the review views were last laid on. */
    private var reviewRect: Rect? = null

    /** The video's moment last asked for, or null when nothing is shown. */
    var showingMs: Long? = null
        private set

    val hasVideo get() = durationMs > 0

    val place get() = settings.place

    private fun outline() = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(Color.TRANSPARENT)
        setStroke(dp(1f).coerceAtLeast(1), Earth.TEXT)
    }

    /** The frame's rectangle inside the preview, as the onion skin has it. */
    fun fit(f: FrameLayout.LayoutParams) {
        frame = FrameLayout.LayoutParams(f)
        over.layoutParams = FrameLayout.LayoutParams(f)
        layoutBox()
    }

    private fun layoutBox() {
        reviewRect?.let { layoutReview(it) }
        val f = frame ?: return
        val inset = dp(8f)
        val w = (f.width * BOX_SHARE).toInt().coerceAtLeast(dp(80f))
        val h = (w / aspect).toInt().coerceAtLeast(1)
        // At the top of what is seen, in the middle: the frame often runs past the top
        // of the screen (a 4:3 picture on a wide screen), and the corners hold the
        // storage line, Lock and Onion on one side and the shutter column on the other.
        val top = f.topMargin.coerceAtLeast(0) + inset
        box.layoutParams = FrameLayout.LayoutParams(w, h).apply {
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
            topMargin = top
        }
        handle.layoutParams = FrameLayout.LayoutParams(dp(28f), dp(20f)).apply {
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.TOP
            topMargin = top
        }
    }

    /** Lay the review views on Review's frame: over it whole, the box at its top middle. */
    private fun layoutReview(r: Rect) {
        reviewRect = Rect(r)
        reviewOver.layoutParams = FrameLayout.LayoutParams(r.width(), r.height()).apply {
            gravity = Gravity.START or Gravity.TOP
            leftMargin = r.left; topMargin = r.top
        }
        val inset = dp(8f)
        val w = (r.width() * BOX_SHARE).toInt().coerceAtLeast(dp(80f))
        val h = (w / aspect).toInt().coerceAtLeast(1)
        reviewBox.layoutParams = FrameLayout.LayoutParams(w, h).apply {
            gravity = Gravity.START or Gravity.TOP
            leftMargin = r.left + (r.width() - w) / 2; topMargin = r.top + inset
        }
        val hw = dp(28f); val hh = dp(20f)
        reviewHandle.layoutParams = FrameLayout.LayoutParams(hw, hh).apply {
            gravity = Gravity.START or Gravity.TOP
            leftMargin = r.left + (r.width() - hw) / 2; topMargin = r.top + inset
        }
    }

    /** Open (or clear) the film's reference video. Called whenever a film is opened. */
    fun load() {
        val dir = host.projectDir()
        settings = dir?.let { ReferenceVideo.readSettings(it) } ?: ReferenceVideo.Settings()
        over.alpha = settings.strength / 100f
        reviewOver.alpha = over.alpha
        durationMs = 0L
        picture(null)
        frames.open(dir?.let { ReferenceVideo.file(it) }?.takeIf { it.isFile }) { d ->
            durationMs = d
            update()
        }
    }

    /** Show the moment that belongs to the frame on screen now (or nothing). */
    fun update() {
        val ms = host.filmMs()?.let { ReferenceVideo.videoMs(it, durationMs) }
        showingMs = ms
        if (ms == null) { paint(); return }
        frames.request(ms, maxOf(ctx.resources.displayMetrics.widthPixels, ctx.resources.displayMetrics.heightPixels) / 2)
        paint()
    }

    private fun picture(b: Bitmap?) {
        val old = shown
        shown = b
        over.setImageBitmap(b)
        box.setImageBitmap(b)
        reviewOver.setImageBitmap(b)
        reviewBox.setImageBitmap(b)
        if (b != null && b.height > 0) {
            val a = b.width.toFloat() / b.height
            if (kotlin.math.abs(a - aspect) > 0.01f) { aspect = a; layoutBox() }
        }
        if (old != null && old !== b && !old.isRecycled) old.recycle()
        paint()
    }

    private fun paint() {
        val on = showingMs != null && shown != null
        val corner = settings.place == ReferenceVideo.Place.CORNER
        val r = host.reviewPicture()
        if (r != null && r != reviewRect) layoutReview(r)
        val live = on && r == null
        val review = on && r != null
        over.visibility = if (live && !corner) View.VISIBLE else View.GONE
        box.visibility = if (live && corner) View.VISIBLE else View.GONE
        handle.visibility = if (live && !corner) View.VISIBLE else View.GONE
        reviewOver.visibility = if (review && !corner) View.VISIBLE else View.GONE
        reviewBox.visibility = if (review && corner) View.VISIBLE else View.GONE
        reviewHandle.visibility = if (review && !corner) View.VISIBLE else View.GONE
    }

    fun place(p: ReferenceVideo.Place) {
        val dir = host.projectDir() ?: return
        settings = settings.copy(place = p)
        ReferenceVideo.writeSettings(dir, settings)
        paint()
    }

    /** The picker's answer: copy it into the film, then show it. */
    fun onPicked(uri: Uri) {
        val dir = host.requireProjectDir()
        host.say(ctx.getString(R.string.refv_copying))
        Thread {
            val ok = ReferenceVideo.import(ctx, uri, dir)
            host.runOnUi {
                if (ok) {
                    // A new video starts in the corner at the default strength.
                    ReferenceVideo.writeSettings(dir, ReferenceVideo.Settings())
                    load()
                    host.say(ctx.getString(R.string.refv_set))
                } else host.say(ctx.getString(R.string.refv_failed))
            }
        }.start()
    }

    /** Tools, Framing, Reference video: pick, where it shows, strength, remove. */
    fun openDialog() {
        val dir = host.projectDir()
        val has = ReferenceVideo.has(dir)
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(8f), dp(20f), dp(4f))
        }
        val dialog = arrayOfNulls<AlertDialog>(1)
        col.addView(TextView(ctx).apply {
            text = ctx.getString(if (has) R.string.refv_have else R.string.refv_none)
            setTextColor(Earth.TEXT)
            textSize = 14f
        })
        col.addView(Button(ctx).apply {
            isAllCaps = false
            text = ctx.getString(R.string.refv_pick)
            setOnClickListener {
                dialog[0]?.dismiss()
                host.startPicker(ReferenceVideo.pickIntent(), ReferenceVideo.REQUEST)
            }
        })
        if (has && dir != null) {
            col.addView(Button(ctx).apply {
                isAllCaps = false
                fun label() = ctx.getString(
                    if (settings.place == ReferenceVideo.Place.CORNER) R.string.refv_to_over else R.string.refv_to_corner)
                text = label()
                setOnClickListener {
                    place(if (settings.place == ReferenceVideo.Place.CORNER) ReferenceVideo.Place.OVER
                          else ReferenceVideo.Place.CORNER)
                    text = label()
                }
            })
            val label = TextView(ctx).apply { setTextColor(Earth.TEXT); textSize = 14f }
            fun paintLabel(p: Int) { label.text = ctx.getString(R.string.refv_strength, p) }
            paintLabel(settings.strength)
            col.addView(label)
            col.addView(SeekBar(ctx).apply {
                max = 100
                progress = settings.strength
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, v: Int, fromUser: Boolean) {
                        paintLabel(v)
                        settings = settings.copy(strength = v)
                        over.alpha = v / 100f
                        reviewOver.alpha = over.alpha
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {
                        ReferenceVideo.writeSettings(dir, settings)
                    }
                })
            })
            col.addView(Button(ctx).apply {
                isAllCaps = false
                text = ctx.getString(R.string.refv_remove)
                setOnClickListener {
                    ReferenceVideo.remove(dir)
                    load()
                    dialog[0]?.dismiss()
                    host.say(ctx.getString(R.string.refv_removed))
                }
            })
        }
        dialog[0] = host.show(AlertDialog.Builder(ctx)
            .setTitle(ctx.getString(R.string.refv_title))
            .setView(col)
            .setNegativeButton(ctx.getString(R.string.bar_close), null))
    }

    fun close() = frames.close()

    private fun dp(v: Float) = (v * ctx.resources.displayMetrics.density + 0.5f).toInt()

    companion object {
        /** The box's width as a share of the frame's. */
        const val BOX_SHARE = 0.3f
    }
}
