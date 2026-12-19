package com.wanderwildwood.komadori

import android.app.Activity
import android.app.Presentation
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Size
import android.view.Display
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView

/**
 * A second screen plugged into the phone, such as a USB-C monitor at the rig.
 *
 * Plugged in, it shows the clean picture: the whole frame as it will be taken, with
 * nothing over it, and Review's frame or playback while Review is up. A tap on the
 * monitor gives it back to Android, which mirrors the phone on it again, so a touch
 * monitor can work the phone's controls; [monitorChip][Host.modeChanged] on the phone's
 * camera screen (tappable on the mirrored monitor too) brings the clean picture back.
 *
 * While the picture is clean, a touch from the monitor's own touch screen never
 * reaches the phone's controls: Android maps such a touch onto the phone's screen,
 * where it would press whatever lies under it. [swallow] catches it by the device it
 * came from and takes it as that tap.
 *
 * The live picture is the camera's preview stream, shared (CameraController's
 * monitorSurface); a camera that will not share is said on the monitor, plainly.
 */
class MonitorScreen(private val activity: Activity, private val host: Host) {

    interface Host {
        /** The preview stream's size, which the monitor's picture is given too. */
        fun bufferSize(): Size?
        /** How the live stream lies on a view of this size: the whole frame, upright. */
        fun liveMatrix(vw: Float, vh: Float): Matrix?
        /** The live surface came or went: reopen the camera (then [cameraUp] is called). */
        fun reopenCamera()
        /** Clean, mirroring, or no monitor: show or hide the phone's chip, and say so. */
        fun modeChanged(mode: Mode)
    }

    enum class Mode { NONE, CLEAN, MIRROR }

    var mode = Mode.NONE
        private set

    /** The live picture's surface while the clean picture is up, for the camera to feed. */
    var liveSurface: Surface? = null
        private set

    /** Live pictures that have reached the monitor; the self-test reads it. */
    var liveFrames = 0
        private set

    /** The clean picture's window, while it is up. */
    var screen: Screen? = null
        private set

    /** Textures the camera may still be feeding, released once it has reopened without them. */
    private val letGo = mutableListOf<Pair<SurfaceTexture, Surface?>>()
    private var display: Display? = null
    private var review: Bitmap? = null
    private val dm = activity.getSystemService(DisplayManager::class.java)
    private val ui = Handler(Looper.getMainLooper())

    private val listener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) = check()
        override fun onDisplayRemoved(id: Int) = check()
        override fun onDisplayChanged(id: Int) { if (id == display?.displayId) refit() }
    }

    fun start() {
        dm.registerDisplayListener(listener, ui)
        check()
    }

    fun stop() {
        runCatching { dm.unregisterDisplayListener(listener) }
        display = null
        mode = Mode.NONE
        dismiss()
        releaseLetGo()
    }

    /** A monitor plugged in starts clean; one taken away leaves nothing behind. */
    private fun check() {
        val d = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).firstOrNull { it.isValid }
        if (d == null) {
            if (display == null) return
            display = null
            mode = Mode.NONE
            dismiss()
            host.modeChanged(mode)
            return
        }
        if (display?.displayId == d.displayId) return
        dismiss()
        display = d
        mode = Mode.CLEAN
        show(d)
        host.modeChanged(mode)
    }

    /** Back to the clean picture (the phone's chip). */
    fun toClean() {
        val d = display ?: return
        if (mode != Mode.MIRROR) return
        mode = Mode.CLEAN
        show(d)
        host.modeChanged(mode)
    }

    /** A tap on the clean picture: give the monitor back to mirroring the phone. */
    fun tapped() {
        if (mode != Mode.CLEAN) return
        mode = Mode.MIRROR
        dismiss()
        host.modeChanged(mode)
    }

    /**
     * Whether a touch belongs to the monitor and not to the phone: while the picture
     * is clean, one from an external touch screen is caught here, and its lift is the tap.
     */
    fun swallow(ev: MotionEvent): Boolean {
        if (mode != Mode.CLEAN || !fromMonitor(ev)) return false
        if (ev.actionMasked == MotionEvent.ACTION_UP) tapped()
        return true
    }

    private fun fromMonitor(ev: MotionEvent): Boolean {
        val dev = ev.device ?: return false
        return dev.isExternal && ev.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)
    }

    /** Review's frame (or null for the live picture again). */
    fun showReview(b: Bitmap?) {
        review = b
        screen?.paintReview()
    }

    /** The preview stream's size changed (a new lens): the monitor's picture takes it too. */
    fun setBufferSize(size: Size) {
        screen?.texture?.setDefaultBufferSize(size.width, size.height)
        refit()
    }

    fun refit() { screen?.refit() }

    /** The camera is open again: say on the monitor if it would not feed it. */
    fun cameraUp(fed: Boolean, refused: Boolean) {
        releaseLetGo()
        screen?.note?.visibility = if (liveSurface != null && !fed && refused) View.VISIBLE else View.GONE
    }

    private fun show(d: Display) {
        val s = Screen(d)
        screen = s
        // A Presentation takes itself down when its display's size or density changes
        // (a monitor waking at another mode, say), and Android goes back to mirroring.
        // Unnoticed, this still thought the clean picture was up: the phone's chip to
        // bring it back stayed hidden and the camera kept feeding a dead window. Our own
        // dismiss() lets go of [screen] first, so only a window gone by itself gets here.
        s.setOnDismissListener { if (screen === s) tapped() }
        runCatching { s.show() }.onFailure {
            // A display gone between being listed and being shown: there is nothing
            // to show on, and nothing to undo but the window.
            screen = null
            mode = Mode.NONE
        }
    }

    /** Take the clean picture down; the camera is reopened without it first. */
    private fun dismiss() {
        val s = screen ?: return
        screen = null
        val st = s.texture
        val surface = liveSurface
        if (st != null) letGo.add(st to surface)
        liveSurface = null
        runCatching { s.dismiss() }
        if (surface != null) host.reopenCamera()
    }

    private fun releaseLetGo() {
        for ((st, sf) in letGo) { runCatching { sf?.release() }; runCatching { st.release() } }
        letGo.clear()
    }

    /** The clean picture's window on the monitor. */
    inner class Screen(d: Display) : Presentation(activity, d) {
        val live = TextureView(activity)
        val still = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
        }
        val note = TextView(activity).apply {
            text = activity.getString(R.string.mon_refused)
            setTextColor(Earth.TEXT)
            textSize = 20f
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        var texture: SurfaceTexture? = null
            private set

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            val root = FrameLayout(context).apply { setBackgroundColor(Color.BLACK) }
            root.addView(live, FrameLayout.LayoutParams(-1, -1))
            root.addView(still, FrameLayout.LayoutParams(-1, -1))
            root.addView(note, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            // Anything that reaches this window was touched on the monitor itself.
            root.setOnTouchListener { _, e ->
                if (e.actionMasked == MotionEvent.ACTION_UP) tapped()
                true
            }
            setContentView(root)
            live.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                    if (screen !== this@Screen) return
                    host.bufferSize()?.let { st.setDefaultBufferSize(it.width, it.height) }
                    texture = st
                    liveSurface = Surface(st)
                    refit()
                    host.reopenCamera()
                }
                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = refit()
                // Kept until the camera has reopened without it (releaseLetGo):
                // released now, the session still feeding it would be writing to nothing.
                override fun onSurfaceTextureDestroyed(st: SurfaceTexture) = false
                override fun onSurfaceTextureUpdated(st: SurfaceTexture) { liveFrames++ }
            }
            paintReview()
        }

        fun refit() {
            if (live.width == 0 || live.height == 0) return
            host.liveMatrix(live.width.toFloat(), live.height.toFloat())?.let { live.setTransform(it) }
        }

        fun paintReview() {
            val b = review
            still.setImageBitmap(b)
            still.visibility = if (b != null) View.VISIBLE else View.GONE
        }

        /** Whether Review's frame is what the monitor shows now. */
        val showingReview get() = still.visibility == View.VISIBLE && still.drawable != null
    }
}
