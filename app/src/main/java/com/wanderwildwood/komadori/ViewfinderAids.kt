package com.wanderwildwood.komadori

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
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
 * The viewfinder's three aids, kept out of CaptureActivity: the Play chip (quick play
 * of the last few frames), live punch-in zoom, and the reference still.
 *
 * What the activity gives it is [Host]; what it gives back is a [layer] that holds
 * every picture-anchored view, a [playChip] for the bar and a [zoomChip] to place.
 */
class ViewfinderAids(private val ctx: Context, private val host: Host) {

    interface Host {
        fun frames(): List<File>
        fun holdAt(i: Int): Int
        fun baseFps(): Int
        fun backAndForth(): Boolean
        fun projectDir(): File?
        fun requireProjectDir(): File
        fun say(msg: String)
        fun show(b: AlertDialog.Builder): AlertDialog
        fun startPicker(intent: Intent, request: Int)
        fun remember(key: String, value: Int)
        fun runOnUi(r: Runnable)
    }

    // ---------------------------------------------------------------- zoom

    /** Everything anchored to the picture goes in here, and is zoomed as one. */
    val layer = ZoomLayer(ctx)

    /** Small "2.0x · tap to reset" chip, shown only while zoomed. Lives outside [layer]. */
    val zoomChip = TextView(ctx).apply {
        visibility = View.GONE
        setTextColor(Color.WHITE)
        textSize = 12f
        gravity = Gravity.CENTER
        setPadding(dp(10f), dp(5f), dp(10f), dp(5f))
        background = GradientDrawable().apply {
            setColor(Color.argb(190, 30, 30, 30))
            setStroke(dp(1f), Color.argb(170, 255, 255, 255))
            cornerRadius = dp(16f).toFloat()
        }
        setOnClickListener { layer.reset() }
    }

    init {
        layer.onChanged = { s ->
            zoomChip.visibility = if (s.zoomed) View.VISIBLE else View.GONE
            zoomChip.text = ctx.getString(R.string.zoom_chip, Zoom.factor(s))
        }
    }

    fun resetZoom() = layer.reset()

    /** Touch handling for the picture: pinch, pan, tap and long press, in picture coordinates. */
    fun gestures(onTap: (Float, Float) -> Unit, onLongPress: (Float, Float) -> Unit) =
        ZoomGestures(ctx, layer, onTap, onLongPress)

    /** Where a point of the picture is on screen right now. */
    fun toScreen(px: Float, py: Float): Pair<Float, Float> = Zoom.pictureToView(layer.state, px, py)

    // ---------------------------------------------------------- quick play

    /** Frames the Play chip covers: 6, 12, 24, or 0 for all. */
    var quickCount: Int = QuickPlay.DEFAULT_COUNT

    val playView = ImageView(ctx).apply {
        scaleType = ImageView.ScaleType.FIT_XY
        setBackgroundColor(Color.BLACK)
        visibility = View.GONE
    }

    private val player = QuickPlayer(playView)

    val playChip = TextView(ctx).apply {
        text = ctx.getString(R.string.bar_play)
        setOnClickListener { togglePlay() }
    }

    val isPlaying: Boolean get() = player.isPlaying

    fun quickLabel(): String =
        if (quickCount == 0) ctx.getString(R.string.quickplay_all)
        else ctx.getString(R.string.quickplay_last, quickCount)

    fun styleLabel(): String =
        ctx.getString(if (host.backAndForth()) R.string.quickplay_back_forth else R.string.quickplay_loop)

    fun menuLabel(): String = ctx.getString(R.string.quickplay_menu, quickLabel(), styleLabel())

    fun cycleCount() {
        quickCount = QuickPlay.nextCount(quickCount)
        host.remember("quickPlayCount", quickCount)
    }

    fun stopPlay() { if (player.isPlaying) player.stop() }

    private fun togglePlay() {
        if (player.isPlaying) { player.stop(); return }
        val fs = host.frames()
        when (QuickPlay.refusal(fs.size)) {
            QuickPlay.Refusal.NO_FRAMES -> { host.say(ctx.getString(R.string.quickplay_none)); return }
            QuickPlay.Refusal.ONE_FRAME -> { host.say(ctx.getString(R.string.quickplay_one)); return }
            null -> {}
        }
        val plan = QuickPlay.plan(fs.size, quickCount, host.backAndForth(), host.baseFps()) { host.holdAt(it) }
        playChip.text = ctx.getString(R.string.bar_play_stop)
        host.say(ctx.getString(R.string.quickplay_hint, quickLabel()))
        player.start(fs, plan) { playChip.text = ctx.getString(R.string.bar_play) }
    }

    // ----------------------------------------------------- reference still

    val refView = ReferenceView(ctx).apply { visibility = View.GONE }
    private var refGen = 0

    /** Give the picture-anchored overlays the frame's rectangle, as the onion skin has it. */
    fun fit(frame: FrameLayout.LayoutParams) {
        refView.layoutParams = FrameLayout.LayoutParams(frame)
        playView.layoutParams = FrameLayout.LayoutParams(frame)
    }

    private fun targetPx(): Int {
        val dm = ctx.resources.displayMetrics
        return maxOf(dm.widthPixels, dm.heightPixels)
    }

    /** Show (or clear) the open film's reference still. Called whenever a film is opened. */
    fun loadReference() {
        val dir = host.projectDir()
        val mine = ++refGen
        if (!ReferenceStill.has(dir)) { refView.setPicture(null); return }
        val d = dir!!
        val strength = ReferenceStill.readStrength(d)
        Thread {
            val bmp = ReferenceStill.load(d, targetPx(), targetPx())
            host.runOnUi {
                if (mine != refGen) { bmp?.recycle(); return@runOnUi }
                refView.strength = strength
                refView.setPicture(bmp)
            }
        }.start()
    }

    /** The picker's answer: copy it into the film, then show it. */
    fun onPicked(uri: Uri) {
        val dir = host.requireProjectDir()
        Thread {
            val ok = ReferenceStill.import(ctx, uri, dir, targetPx(), targetPx())
            host.runOnUi {
                if (ok) {
                    // A new picture starts at the default; the old strength was for the old one.
                    ReferenceStill.writeStrength(dir, ReferenceStill.DEFAULT_STRENGTH)
                    loadReference()
                    host.say(ctx.getString(R.string.ref_set))
                } else host.say(ctx.getString(R.string.ref_failed))
            }
        }.start()
    }

    /** Settings, Framing, Reference picture: pick, strength, remove. */
    fun openReferenceDialog() {
        val dir = host.projectDir()
        val has = ReferenceStill.has(dir)
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(8f), dp(20f), dp(4f))
        }
        val dialog = arrayOfNulls<AlertDialog>(1)
        col.addView(TextView(ctx).apply {
            text = ctx.getString(if (has) R.string.ref_have else R.string.ref_none)
            setTextColor(Color.WHITE)
            textSize = 14f
        })
        col.addView(Button(ctx).apply {
            isAllCaps = false
            text = ctx.getString(R.string.ref_pick)
            setOnClickListener {
                dialog[0]?.dismiss()
                host.startPicker(ReferenceStill.pickIntent(), ReferenceStill.REQUEST)
            }
        })
        if (has && dir != null) {
            val label = TextView(ctx).apply { setTextColor(Color.WHITE); textSize = 14f }
            fun paint(p: Int) { label.text = ctx.getString(R.string.ref_strength, p) }
            val start = ReferenceStill.readStrength(dir)
            paint(start)
            col.addView(label)
            col.addView(SeekBar(ctx).apply {
                max = 100
                progress = start
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, v: Int, fromUser: Boolean) {
                        paint(v); refView.strength = v
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {
                        ReferenceStill.writeStrength(dir, refView.strength)
                    }
                })
            })
            col.addView(Button(ctx).apply {
                isAllCaps = false
                text = ctx.getString(R.string.ref_remove)
                setOnClickListener {
                    ReferenceStill.remove(dir)
                    refGen++
                    refView.setPicture(null)
                    dialog[0]?.dismiss()
                    host.say(ctx.getString(R.string.ref_removed))
                }
            })
        }
        dialog[0] = host.show(AlertDialog.Builder(ctx)
            .setTitle(ctx.getString(R.string.ref_title))
            .setView(col)
            .setNegativeButton(ctx.getString(R.string.bar_close), null))
    }

    private fun dp(v: Float) = (v * ctx.resources.displayMetrics.density + 0.5f).toInt()
}
