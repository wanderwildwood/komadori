package com.wanderwildwood.komadori

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import java.io.File

/**
 * The viewfinder's aids, kept out of CaptureActivity: the Play chip (quick play of the
 * last few frames) and live punch-in zoom.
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
        fun remember(key: String, value: Int)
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

    /** Give quick play the frame's rectangle, as the onion skin has it. */
    fun fit(frame: FrameLayout.LayoutParams) {
        playView.layoutParams = FrameLayout.LayoutParams(frame)
    }

    private fun dp(v: Float) = (v * ctx.resources.displayMetrics.density + 0.5f).toInt()
}
