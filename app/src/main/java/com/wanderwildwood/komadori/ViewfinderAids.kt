package com.wanderwildwood.komadori

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import java.io.File

/**
 * The viewfinder's three aids, kept out of CaptureActivity: the Play chip (quick play
 * of the last few frames), live punch-in zoom, and the reference layers.
 *
 * What the activity gives it is [Host]; what it gives back is a [layer] that holds
 * every picture-anchored view, a [playChip] for the bar and a [zoomChip] to place.
 */
class ViewfinderAids(private val ctx: Context, private val host: Host) {

    interface Host {
        fun frames(): List<File>
        fun holdAt(i: Int): Int
        /** The beats the next frame taken will be held for. */
        fun nextHold(): Int
        fun baseFps(): Int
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
        textSize = 12f
        gravity = Gravity.CENTER
        dress()
        setPadding(dp(10f), dp(5f), dp(10f), dp(5f))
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

    /** How the Play chip plays them: in a loop (the default) or back and forth, until stopped, or once. */
    var quickMode: QuickPlay.Mode = QuickPlay.DEFAULT_MODE

    val playView = ImageView(ctx).apply {
        scaleType = ImageView.ScaleType.FIT_XY
        setBackgroundColor(Earth.GROUND)
        visibility = View.GONE
    }

    private val player = QuickPlayer(playView)

    /** Play; while it plays it reads Stop and is moss, the way anything switched on is. */
    val playChip = TextView(ctx).apply {
        text = ctx.getString(R.string.bar_play)
        setOnClickListener { togglePlay() }
    }

    val isPlaying: Boolean get() = player.isPlaying

    /** How many times the frames have been shown right through since Play was pressed. */
    val playPasses: Int get() = player.passes

    /** How long one pass of the frames last played takes, in milliseconds. */
    var playPassMillis = 0L
        private set

    /** The pass the chip last started, for the self-test: frames and the live step. */
    var lastPlan: List<QuickPlay.Step> = emptyList()
        private set

    fun quickLabel(): String =
        if (quickCount == 0) ctx.getString(R.string.quickplay_all)
        else ctx.getString(R.string.quickplay_last, quickCount)

    fun styleLabel(): String = ctx.getString(when (quickMode) {
        QuickPlay.Mode.LOOP -> R.string.quickplay_loop
        QuickPlay.Mode.ONCE -> R.string.quickplay_once
        QuickPlay.Mode.BACK_FORTH -> R.string.quickplay_back_forth
    })

    fun cycleCount() {
        stopPlay()
        quickCount = QuickPlay.nextCount(quickCount)
        host.remember("quickPlayCount", quickCount)
    }

    fun cycleMode() {
        stopPlay()
        quickMode = QuickPlay.nextMode(quickMode)
        host.remember(MODE_KEY, quickMode.stored)
    }

    fun stopPlay() { if (player.isPlaying) player.stop() }

    /** A second of black after the last frame, each pass (the keypad's Black key). Not remembered. */
    var endInBlack = false

    /** Play or stop, as a tap on the chip does: for the keypad's Play key. */
    fun play() = togglePlay()

    /** How many frames the chip plays, as its setting row sets it: for the keypad's Short play key. */
    fun setCount(n: Int) {
        stopPlay()
        quickCount = QuickPlay.sanitize(n)
        host.remember("quickPlayCount", quickCount)
    }

    /** How the chip plays, as its setting row sets it: for the keypad's Loop key. */
    fun setMode(m: QuickPlay.Mode) {
        stopPlay()
        quickMode = m
        host.remember(MODE_KEY, quickMode.stored)
    }

    /** The chip as it stands: Stop and lit while playing, Play and plain otherwise. */
    private fun paintPlayChip() {
        val on = player.isPlaying
        playChip.text = ctx.getString(if (on) R.string.bar_play_stop else R.string.bar_play)
        playChip.dress(if (on) EarthViews.Look.ON else EarthViews.Look.PLAIN)
        playChip.isSelected = on
        // Its icon follows, where and as large as the bar has put it.
        IconLabel.swap(playChip, if (on) Icons.STOP else Icons.PLAY)
    }

    private fun togglePlay() {
        if (player.isPlaying) { player.stop(); return }
        val fs = host.frames()
        when (QuickPlay.refusal(fs.size)) {
            QuickPlay.Refusal.NO_FRAMES -> { host.say(ctx.getString(R.string.quickplay_none)); return }
            QuickPlay.Refusal.ONE_FRAME -> { host.say(ctx.getString(R.string.quickplay_one)); return }
            null -> {}
        }
        val plan = QuickPlay.planToLive(fs.size, quickCount, quickMode, host.baseFps(), host.nextHold()) { host.holdAt(it) }
            .let { if (endInBlack) QuickPlay.withBlack(it, fs.size) else it }
        val loop = QuickPlay.repeats(quickMode)
        playPassMillis = QuickPlay.totalMillis(plan)
        lastPlan = plan
        host.say(ctx.getString(if (loop) R.string.quickplay_hint_loop else R.string.quickplay_hint, quickLabel()))
        // The callback is the one way back to "Play": a tap on Stop, the shutter, a
        // frame taken, Review opening and the end of a single pass all come through it.
        player.start(fs, plan, loop) { paintPlayChip() }
        paintPlayChip()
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

    /** Show (or clear) the open film's reference layers. Called whenever a film is opened. */
    fun loadReference() {
        val dir = host.projectDir()
        val mine = ++refGen
        val slots = ReferenceStill.slots(dir)
        for (slot in 0 until ReferenceStill.SLOTS) if (slot !in slots) refView.setPicture(slot, null)
        if (dir == null || slots.isEmpty()) return
        val states = slots.associateWith { ReferenceStill.readLayer(dir, it) }
        Thread {
            for (slot in slots) {
                val bmp = runCatching { ReferenceStill.load(dir, slot, targetPx(), targetPx()) }.getOrNull()
                host.runOnUi {
                    if (mine != refGen) { bmp?.recycle(); return@runOnUi }
                    refView.setLayer(slot, states.getValue(slot))
                    refView.setPicture(slot, bmp)
                }
            }
        }.start()
    }

    /**
     * The slot the picker was opened for, kept on disk rather than in a field: the
     * system picker can outlive this process, and a rebuilt activity that had lost the
     * slot put a picture asked for as Change on layer 3 over layer 1 instead.
     */
    private val pickPrefs get() = ctx.getSharedPreferences("reference_pick", Context.MODE_PRIVATE)

    /** The picker's answer: copy it into the film as a layer, then show it. */
    fun onPicked(uri: Uri) {
        val dir = host.requireProjectDir()
        val slot = pickPrefs.getInt(PICK_SLOT, -1).takeIf { it in 0 until ReferenceStill.SLOTS }
            ?: ReferenceStill.firstFree(ReferenceStill.slots(dir)) ?: 0
        pickPrefs.edit().remove(PICK_SLOT).apply()
        Thread {
            val ok = ReferenceStill.import(ctx, uri, dir, slot, targetPx(), targetPx())
            host.runOnUi {
                if (ok) {
                    // A new picture starts shown at the default; the old strength was for the old one.
                    ReferenceStill.writeLayer(dir, slot, ReferenceStill.Layer())
                    loadReference()
                    host.say(ctx.getString(R.string.ref_set))
                } else host.say(ctx.getString(R.string.ref_failed))
            }
        }.start()
    }

    private fun pickFor(slot: Int) {
        // commit, not apply: the process may be let go as soon as the picker is up.
        pickPrefs.edit().putInt(PICK_SLOT, slot).commit()
        host.startPicker(ReferenceStill.pickIntent(), ReferenceStill.REQUEST)
    }

    /** Tools, Framing, Reference pictures: each layer's shown, strength, change and remove; add. */
    fun openReferenceDialog() {
        val dir = host.projectDir()
        val slots = ReferenceStill.slots(dir)
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f), dp(8f), dp(20f), dp(4f))
        }
        val dialog = arrayOfNulls<AlertDialog>(1)
        col.addView(TextView(ctx).apply {
            text = ctx.getString(if (slots.isEmpty()) R.string.ref_none else R.string.ref_have)
            setTextColor(Earth.TEXT)
            textSize = 14f
        })
        if (dir != null) slots.forEachIndexed { n, slot ->
            var state = ReferenceStill.readLayer(dir, slot)
            val label = TextView(ctx).apply {
                setTextColor(Earth.TEXT); textSize = 14f
                setPadding(0, dp(12f), 0, 0)
            }
            fun paint() {
                label.text = ctx.getString(
                    if (state.shown) R.string.ref_layer else R.string.ref_layer_hidden, n + 1, state.strength)
            }
            fun apply(next: ReferenceStill.Layer, save: Boolean) {
                state = next
                paint()
                refView.setLayer(slot, next)
                if (save) ReferenceStill.writeLayer(dir, slot, next)
            }
            paint()
            col.addView(label)
            col.addView(SeekBar(ctx).apply {
                max = 100
                progress = state.strength
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, v: Int, fromUser: Boolean) {
                        if (fromUser) apply(state.copy(strength = v), save = false)
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {
                        ReferenceStill.writeLayer(dir, slot, state)
                    }
                })
            })
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            fun button(textId: Int, onTap: (Button) -> Unit) = Button(ctx).apply {
                isAllCaps = false
                text = ctx.getString(textId)
                setOnClickListener { onTap(this) }
                row.addView(this, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
            button(if (state.shown) R.string.ref_hide else R.string.ref_show) { b ->
                apply(state.copy(shown = !state.shown), save = true)
                b.text = ctx.getString(if (state.shown) R.string.ref_hide else R.string.ref_show)
            }
            button(R.string.ref_change) {
                dialog[0]?.dismiss()
                pickFor(slot)
            }
            button(R.string.ref_remove) {
                ReferenceStill.remove(dir, slot)
                // Clears this slot at once and cancels any load still on its way to it.
                loadReference()
                dialog[0]?.dismiss()
                host.say(ctx.getString(R.string.ref_removed))
            }
            col.addView(row)
        }
        ReferenceStill.firstFree(slots)?.let { free ->
            col.addView(Button(ctx).apply {
                isAllCaps = false
                text = ctx.getString(if (slots.isEmpty()) R.string.ref_pick else R.string.ref_add)
                setOnClickListener {
                    dialog[0]?.dismiss()
                    pickFor(free)
                }
            })
        }
        dialog[0] = host.show(AlertDialog.Builder(ctx)
            .setTitle(ctx.getString(R.string.ref_title))
            .setView(ScrollView(ctx).apply { addView(col) })
            .setNegativeButton(ctx.getString(R.string.bar_close), null))
    }

    private fun dp(v: Float) = (v * ctx.resources.displayMetrics.density + 0.5f).toInt()

    companion object {
        /** The preference that holds [quickMode], as [QuickPlay.Mode.stored]. */
        const val MODE_KEY = "quickPlayMode"
        /** The reference slot an open picker is for, in [pickPrefs]. */
        private const val PICK_SLOT = "slot"
    }
}
