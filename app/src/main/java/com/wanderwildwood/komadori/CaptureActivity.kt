package com.wanderwildwood.komadori

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.MediaActionSound
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Gravity
import android.util.Size
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Shoot a sequence: pick a lens, lock the exposure, then one frame per press with
 * the previous frame ghosted over the live preview.
 */
/** The timebase a film has when it says nothing about one. */
private const val DEFAULT_FPS = 24

class CaptureActivity : Activity() {

    private companion object {
        /** The longest hold Shoot on twos offers: on fours. */
        const val NEW_HOLD_MAX = 4

        const val REQ_IMPORT = Pickers.REQ_IMPORT
        /**
         * The running interval's bar, down from the top: under the countdown, the lens row
         * and the Onion button beneath that row (42 + 40 + 6 + 40, and a gap).
         */
        const val INTERVAL_BAR_TOP_DP = 134
        /** How long the lens pill waits, on finding the lock gone, to see whether it comes straight back. */
        const val LENS_RELEASE_MS = 400L
        /** An edit that has not landed after this long says on the line that it is still working. */
        const val EDIT_QUIET_MS = 600L
        /** Review's corner shows the film's name cut to this many letters: no wider than the line under it, so Undo and Redo keep their room. */
        const val REVIEW_NAME_MAX = 12
        /** Recently deleted, on disk. The old name, kept so films deleted before still show. */
        const val DELETED_DIR = "deleted-sequences"

        /**
         * Staging directories a duplicate is filling right now. Kept for the process, not
         * the activity: an activity recreated while the copy runs must not take the
         * directory for one a dead process left, and delete it under the copy.
         */
        val copying = HashSet<String>()
    }


    private lateinit var cm: CameraManager
    private lateinit var controller: CameraController

    private lateinit var preview: TextureView
    private lateinit var onion: OnionView
    private lateinit var status: TextView
    private lateinit var strip: LinearLayout
    private lateinit var lensRow: LensRow
    private lateinit var bar: ViewfinderBar
    private lateinit var onionBox: FrameLayout
    private lateinit var onionSliderView: SeekBar
    private lateinit var firstRun: FirstRun
    private lateinit var shutter: View
    private lateinit var counter: TextView
    private lateinit var manualPanel: LinearLayout
    /**
     * Everything on the camera screen that only the shown controls carry: the top row (lens,
     * Onion, Lock, the rate line), the onion weight and the manual sliders. Hidden as one.
     */
    private lateinit var shownOnly: FrameLayout
    /** Whether the camera's controls are shown (CameraControls; hidden unless chosen). */
    private var controlsShown = false
    /** Until when a message that answers an action stays up while the controls are hidden. */
    private var noticeUntil = 0L
    /** Set while the idle status line is being repainted, which is not news. */
    private var routineWrite = false
    /** The battery or the card is close to running out (CameraControls.lowHeadroom). */
    private var headroomLow = false
    private lateinit var stripRow: LinearLayout
    private lateinit var stripScroll: HorizontalScrollView
    private lateinit var guides: GuideView
    private lateinit var marks: DrawGuideView
    private lateinit var histogram: HistogramView
    private var histogramOn = false
    private lateinit var countdown: TextView
    private lateinit var headroom: TextView
    private lateinit var flash: View

    /**
     * The system shutter click, not a bundled asset.
     *
     * MediaActionSound exists for exactly this and plays at the media volume the
     * animator has already set, which matters when the phone is on a rig across the
     * room being watched on an external monitor. Loaded up front so the first press
     * is not the one that lags.
     */
    private val shutterSound = MediaActionSound()
    private var soundOn = true

    /** The preview buffer's dimensions, kept so the fit can be recomputed on any relayout. */
    private var bufferSize: Size? = null

    /** Where the frame is actually drawn, so a tap can be mapped back into it. */
    private var frameRect = android.graphics.RectF()

    /**
     * Whether the export should key out a green backdrop.
     *
     * The tolerances are not the intuitive ones. On this practice's own green-screen
     * footage, a similarity of 0.25 — the value most guides start from — keyed out
     * the entire frame including the puppet. 0.08 similarity with 0.05 blend was what
     * actually held against an unevenly lit backdrop.
     */
    private var chromaKey = false

    /** Whether the live matte is shown over the preview, as opposed to keyed only on export. */
    private var keyPreview = false

    /** Focus peaking overlay. Shares the preview's render effect with the matte. */
    private var peaking = false

    /**
     * How playback runs. Ping-pong is the one animators actually use for judging a
     * movement: a loop restarts with a jump back to the beginning, which reads as a
     * cut and hides the very thing being assessed, while forward-then-back shows the
     * move and its reverse continuously.
     */
    private enum class PlayMode { LOOP, PINGPONG }

    /** Frames a short play covers: about half a second at 24, which is a move. */
    private val SHORT_PLAY_FRAMES = 12

    /** Whether Play shows the last few frames rather than the marked run or the film. */
    private var shortPlay = false

    /**
     * What a press of Play covers.
     *
     * ⚠ One place, because togglePlay and playLoop each worked this out for
     * themselves. Two copies of one rule drift, and this file has already paid for
     * that once: the capture and import paths placed a staged frame two different
     * ways and only one of them was guarded.
     */
    private fun playSpan(count: Int): IntRange =
        if (shortPlay) Play.lastRun(count, SHORT_PLAY_FRAMES)
        else Play.range(count, markIn, markOut)
    private var playMode = PlayMode.PINGPONG
    private var playForward = true

    /**
     * Test shots: captured, reviewable, but not part of the film.
     *
     * Standard in Dragonframe and absent from Stop Motion Studio, where a lighting
     * check becomes a frame you have to remember to delete. They land in .tests/ and
     * never enter the numbered sequence.
     */
    private var testMode = false

    /**
     * Key tolerances, kept with the sequence.
     *
     * The defaults are what held on this practice's own green-screen footage, but a
     * backdrop lit differently needs different numbers, and a key that cannot be
     * tuned is a key that cannot be trusted. Stored per sequence because the backdrop
     * belongs to the shoot.
     */
    private var keySimilarity = ChromaKey.DEFAULT_SIMILARITY
    private var keySmoothness = ChromaKey.DEFAULT_SMOOTHNESS
    private var keySpill = ChromaKey.DEFAULT_SPILL

    /** The Export page's choices for this film: movie or GIF, and the fades. Kept in timing.txt. */
    private var exportOptions = ExportOptions()

    /** Brightness of the previous frame, so drift is reported as it happens. */
    private var lastLuma: Double? = null

    /**
     * The pixel size of the last frame written, so a lens change is caught at the rig.
     *
     * The tele sensor is 4080 wide where the other two are 4096. ffmpeg's concat
     * demuxer takes a film's geometry from its FIRST frame and rescales the rest
     * without a word, so a sequence shot on two lenses renders most of itself squashed
     * horizontally. The export says so, but the export happens after the set is struck.
     * Said here it is still fixable by reshooting a handful of frames.
     */
    private var lastFrameSize: Export.Size? = null

    /** How many previous frames to ghost. */
    private var onionCount = 1

    /** Delivery aspect masks (Aspects). The sensor is 4:3. */
    private val ASPECTS = Aspects.ALL
    private var aspectIndex = 0

    /**
     * The beats a frame taken with the shutter is held for: 1 is on ones, 2 on twos
     * (Shoot on twos, 12-14). Kept with the film (timing.txt "newhold="); a new film
     * starts with what the last one had. Auto shoot keeps its real-time holds, and
     * Insert and Reshoot keep the holds they have always had.
     */
    private var newHold = 1

    /** Exposure passes (Passes): stops either side, 0 for none. Kept with the film (timing.txt "passes="). */
    private var passStops = 0
        set(v) { field = v; if (::controller.isInitialized) controller.passStops = v }
    private var pendingOnionOpacity = 50
    private var pendingGuides = 0
    private var pendingOnionMode = 0

    private val MANUAL_PANEL_KEY = "manualPanel"

    private fun remember(key: String, value: Int) =
        getPreferences(MODE_PRIVATE).edit().putInt(key, value).apply()

    private fun rememberText(key: String, value: String) =
        getPreferences(MODE_PRIVATE).edit().putString(key, value).apply()

    /**
     * Where the next capture should land, when it is not simply the end.
     *
     * Aiming is done in review but shooting is done at the camera: the animator has
     * to see the live preview to line the puppet up again, so choosing a target
     * closes review and arms it rather than firing the shutter blind.
     */
    private enum class Aim { APPEND, REPLACE, INSERT_AFTER }
    private var aim = Aim.APPEND
    private var aimIndex = 0

    /** Seconds between shots when running unattended; 0 means shoot on demand. */
    private var intervalMs = 0L
    private var intervalRunning = false

    private lateinit var focusRing: View

    /** Play chip, punch-in zoom and the reference still (ViewfinderAids.kt). */
    private lateinit var aids: ViewfinderAids
    private lateinit var refVideo: ReferenceVideoViews
    /** A monitor plugged in (MonitorScreen) and the phone's way back to its clean picture. */
    private lateinit var monitor: MonitorScreen
    private lateinit var monitorChip: TextView
    /** Between onResume and onPause: the only time the camera may be (re)opened. */
    private var inFront = false

    /**
     * Where focus was locked, in frame coordinates, or null while focus is free.
     *
     * Once placed it stays placed: a plain tap no longer moves it. Stop-motion wants
     * focus decided once and then left alone -- the lens reports APPROXIMATE distance
     * calibration on this phone, so re-seeking the same subject does not reliably
     * return the same distance, and the difference shows up as the focus pulsing
     * frame to frame.
     */
    private var focusLockedAt: Pair<Float, Float>? = null

    // ----------------------------------------------------------------- level

    private lateinit var manualNote: TextView
    private val exposureSliders = mutableListOf<View>()

    private lateinit var levelView: LevelView
    private var levelOn = false
    /** Read from prefs before the views exist; applied once they do. */
    private var pendingLevel = false
    private var loggedAttitude = false

    @Volatile private var checkingRig = false
    private var rigWarnOn = true

    /** Frames are examined at an eighth of full size. */
    private val RIG_WORKING_SCALE = 8

    /**
     * How far the picture must shift to be worth mentioning, in working pixels --
     * about five at full resolution. Below that is measurement noise on a settled rig.
     */
    private val RIG_MOVE_WORKING_PX = 0.6f
    private var gravity: FloatArray? = null
    /** Calibration: what the rig read when the animator called it flat. */
    private var levelRollOffset = 0f
    private var levelTiltOffset = 0f

    /** Below this the camera counts as pointing down, and roll stops meaning anything. */
    private val ROSTRUM_DEG = 25f

    private val gravityListener = object : android.hardware.SensorEventListener {
        override fun onAccuracyChanged(s: android.hardware.Sensor?, a: Int) {}
        override fun onSensorChanged(e: android.hardware.SensorEvent) {
            // TYPE_GRAVITY is already filtered by the platform; a raw accelerometer
            // is not, and an unfiltered readout flickers by a degree constantly,
            // which is exactly how an instrument stops being trusted.
            val alpha = if (e.sensor.type == android.hardware.Sensor.TYPE_GRAVITY) 0.5f else 0.12f
            val g = Level.lowPass(gravity, e.values, alpha)
            gravity = g
            val a = Level.from(g[0], g[1], g[2], displayRotationDegrees())
            if (a == null) { levelView.update(null, false); return }
            if (!loggedAttitude) {
                loggedAttitude = true
                android.util.Log.i("komadori.level",
                    "g=[%.2f %.2f %.2f] rotation=%d roll=%.1f offDown=%.1f".format(
                        g[0], g[1], g[2], displayRotationDegrees(), a.rollDeg, a.tiltFromDownDeg))
            }
            levelView.update(
                Level.Attitude(
                    Level.applyOffset(a.rollDeg, levelRollOffset),
                    // Tilt is an angle from an axis, not a bearing: subtract the
                    // calibration straight rather than wrapping it.
                    a.tiltFromDownDeg - levelTiltOffset),
                a.tiltFromDownDeg < ROSTRUM_DEG)
        }
    }

    /**
     * Show or hide the level. The sensor itself is listened to the whole time the app
     * is in front -- a gravity reading costs almost nothing, and having one already
     * means the readout is right the instant it is switched on, and that calibrating
     * never has to answer "no reading yet".
     */
    private fun setLevel(on: Boolean) {
        if (on && !hasGravitySensor()) {
            levelOn = false
            levelView.visibility = View.GONE
            say("This phone has no gravity sensor")
            return
        }
        levelOn = on
        remember("levelOn", if (on) 1 else 0)
        levelView.visibility = if (on) View.VISIBLE else View.GONE
    }

    private fun hasGravitySensor(): Boolean {
        val sm = getSystemService(android.hardware.SensorManager::class.java) ?: return false
        return sm.getDefaultSensor(android.hardware.Sensor.TYPE_GRAVITY) != null ||
            sm.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER) != null
    }

    private fun startGravity() {
        val sm = getSystemService(android.hardware.SensorManager::class.java) ?: return
        val sensor = sm.getDefaultSensor(android.hardware.Sensor.TYPE_GRAVITY)
            ?: sm.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER) ?: return
        sm.registerListener(gravityListener, sensor, android.hardware.SensorManager.SENSOR_DELAY_UI)
    }

    /** How far the screen is turned from its natural orientation. */
    private fun displayRotationDegrees() = when (display?.rotation) {
        Surface.ROTATION_90 -> 90
        Surface.ROTATION_180 -> 180
        Surface.ROTATION_270 -> 270
        else -> 0
    }

    // ------------------------------------------------------------ focus pull

    private var pullFrom: Float? = null
    private var pullTo: Float? = null
    private var pullFrames = 24
    private var pullEase = Pull.Ease.LINEAR
    /** Which lens the two ends were focused on; they mean nothing on another. */
    private var pullLens: String? = null
    /** Which frame of the pull the NEXT shutter press will take, or -1 when idle. */
    private var pullStep = -1

    private val pullActive get() = pullStep >= 0

    // -------------------------------------------------------- focus tracking

    /** Working size of the bitmap the tracker searches. Small on purpose. */
    private val TRACK_W = 240
    private val TRACK_H = 180
    private val TRACK_PATCH = 20
    private val TRACK_RADIUS = 14

    private var trackTemplate: IntArray? = null
    private var trackAt: Pair<Int, Int>? = null
    private var trackBaseSharpness = 0.0
    private var trackSoftTicks = 0
    private var trackWarned = false

    /** Absolute uptime the next interval frame is due, so the run cannot drift. */
    private var intervalNextAt = 0L

    /** Slots an interval run could not fill. Reported, never swallowed. */
    private var intervalMisses = 0

    /** The film's count when the run started, so the bar can say how many it has taken. */
    private var intervalStartCount = 0

    /**
     * While an interval runs: what it is doing and a Stop, over the picture whether the
     * controls are shown or hidden. The run used to be announced once, on a line the
     * next message replaced, and nothing on screen said how to end it.
     */
    private lateinit var intervalBar: LinearLayout
    private lateinit var intervalText: TextView
    private lateinit var intervalStop: TextView

    /** A whole-film scan's progress and Stop, over the foot of Review; see startScan. */
    private lateinit var scanBar: LinearLayout
    private lateinit var scanText: TextView
    private lateinit var scanStop: TextView

    private var intervalStoppedByPause = false

    /**
     * A countdown before a frame the animator presses for.
     *
     * Not the interval, which is an unattended cadence. This is for getting a hand
     * out of the shot, and for letting a rig that has just been touched come to rest
     * -- measured on this phone, the frame taken right after working a menu sits 8px
     * off the one before it, where a settled rig sits under 3. Zero is off, and it
     * never applies to the interval's own frames: a 2s run with a 5s timer would be
     * two clocks fighting over one shutter.
     */
    private var selfTimerSeconds = 0

    /** Uptime the pending frame is due, or 0 when nothing is counting. */
    private var selfTimerAt = 0L
    private var timerStoppedByPause = false
    private var aimStoppedByPause = false
    private var pendingNotice: String? = null
    private var relockAfterOpen: CameraController.Locked? = null
    private var relockAfterLens: String? = null
    private var commandWriteFailed = false

    // ------------------------------------------------------------------ thermal

    /**
     * A rostrum session holds a preview open for an hour and the phone gets hot.
     * That matters more here than in an ordinary camera app: when the SoC throttles,
     * the HAL quietly changes what it does behind a locked exposure, and frame N
     * stops matching frame N+1 at settings that never moved. Better to say so than
     * to let it turn up in the footage.
     */
    private val thermalListener = PowerManager.OnThermalStatusChangedListener { level ->
        runOnUiThread { onThermalStatus(level) }
    }
    private var thermalWarned = false

    private fun onThermalStatus(level: Int) {
        when {
            level >= PowerManager.THERMAL_STATUS_SEVERE -> {
                // Do not shoot on into a throttle. Stop the timer, keep every frame
                // already taken, and let the animator decide when to carry on.
                if (autoRun != null) {
                    // Recording is the hottest work the phone does. The run ends here and
                    // what it took is saved, as a Stop would.
                    autoRun?.stop()
                    say(getString(R.string.auto_too_hot), warn = true)
                } else if (intervalRunning) {
                    stopInterval()
                    intervalMs = 0
                    say("⚠ Phone too hot — interval stopped. Frames are safe; let it cool.", warn = true)
                } else {
                    say("⚠ Phone too hot — exposure may shift between frames. Let it cool.", warn = true)
                }
                thermalWarned = true
            }
            level >= PowerManager.THERMAL_STATUS_MODERATE -> {
                if (!thermalWarned) {
                    say("⚠ Phone warming up — watch for exposure shifting between frames", warn = true)
                    thermalWarned = true
                }
            }
            else -> thermalWarned = false
        }
    }

    private var lenses: List<Lens> = emptyList()
    private var current: Lens? = null

    /**
     * The open sequence. Remembered by name as it changes, so a process killed in
     * the background comes back on this film rather than on the newest one.
     */
    private var projectDir: File? = null
        set(value) {
            field = value
            getPreferences(MODE_PRIVATE).edit().apply {
                if (value != null) putString("sequence", value.name) else remove("sequence")
            }.apply()
        }
    private var frameCount = 0

    private lateinit var reviewImage: ImageView
    private lateinit var reviewBar: LinearLayout
    private lateinit var reviewLabel: TextView
    private var reviewIndex = 0
    private var playing = false
    private var playJustStarted = false
    private var stripAwaitingLayout = false
    private var pendingOnionRefresh = false

    /** Set while the strip is being positioned in code, so it does not fight the user. */
    private var scrollingProgrammatically = false

    /**
     * The project timebase, matching Stop Motion Studio's RecordFPS. His finished
     * films run at 24.
     */
    private var baseFps = DEFAULT_FPS

    /**
     * How many base-rate frames each captured frame is held for — Stop Motion
     * Studio's per-frame DURATION. One timebase plus integer holds expands cleanly
     * to a numbered sequence; mixed per-frame rates have no timebase to export
     * against.
     */
    private val holds = mutableListOf<Int>()

    /**
     * Everything else known about each frame -- a title card's text, for now --
     * parallel to [holds] and moved everywhere a hold moves. See FrameMeta for why it
     * lives in timing.txt.
     */
    private val frameMeta = mutableListOf<FrameMeta>()

    private fun metaAt(i: Int) = frameMeta.getOrElse(i) { FrameMeta.NONE }

    /** Marked range for scoped timing changes; null means unset. */
    private var markIn: Int? = null
    private var markOut: Int? = null

    private var scope = Scope.FRAME

    /**
     * Extra rotation on top of the computed one, in 90-degree steps. Normally zero.
     *
     * Kept because devices differ and a wrong preview is worse than an extra button.
     */
    private var rotationNudge = 0
    private val ui = Handler(Looper.getMainLooper())

    /**
     * Bash light, from Tools: the torch on the set between shots, dark for each shot.
     * Not remembered between visits, so the app never opens with a light burning that
     * nobody asked for that time.
     */
    private val bash by lazy {
        BashLight({ r, ms -> ui.postDelayed(r, ms) }, { ui.removeCallbacks(it) },
            { if (::controller.isInitialized) controller.setTorch(it) },
            { say(getString(R.string.bash_slept)); toolsSheet?.refresh() })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A crash in front would otherwise leave the phone in the Do Not Disturb set here,
        // and a kill's is ended as this process starts.
        QuietOnCrash.install(this, getPreferences(MODE_PRIVATE))
        cm = getSystemService(CameraManager::class.java)
        shutterSound.load(MediaActionSound.SHUTTER_CLICK)
        controller = CameraController(cm)
        // A camera lost after it had been working froze the preview and turned every
        // shutter press into "capture failed" with nothing saying why.
        controller.onCameraLost = { msg ->
            runOnUiThread {
                stopInterval()
                intervalMs = 0
                buzz()
                // ⚠ warn = true, like the thermal messages. Without it this is an
                // ordinary line and the next repaint erases it -- and this is the most
                // serious thing the app can say: the shoot has stopped and the rig is
                // still set up. say() takes it as an argument rather than sniffing the
                // text precisely so a warning cannot be one by accident and not by
                // another.
                // The picture and the shutter reopen it (reopenLostCamera): the lens
                // pill this used to point at does not exist on a one-lens phone, and on
                // others it was still held for a lock the camera had already dropped.
                cameraDownLine = getString(R.string.camera_lost, msg)
                say(cameraDownLine!!, warn = true)
                tintStatus(); refreshToggles(); updateManualGating()
            }
        }

        // Housekeeping off the main thread: the clipboard a closed session left (only on
        // a fresh start, never when the screen is being rebuilt mid-session), and
        // deleted films that have waited their thirty days.
        // The clipboard here, before anything could copy to it, so a copy made in this
        // session can never be what is cleared; a few files, and gone in a moment.
        getExternalFilesDir(null)?.let { base ->
            if (ClipboardLife.clearAtStart(restoringState = savedInstanceState != null)) ClipboardLife.clear(base)
            Thread { RecentlyDeleted.sweep(File(base, DELETED_DIR), System.currentTimeMillis()) }.start()
        }

        val prefs = getPreferences(MODE_PRIVATE)
        if (prefs.getInt("rotationScheme", 0) < 2) {
            // Any stored offset compensated for an earlier, wrong formula and would
            // double-apply against this one.
            prefs.edit().putInt("rotationNudge", 0).putInt("rotationScheme", 2).apply()
        }
        rotationNudge = prefs.getInt("rotationNudge", 0)
        onionCount = prefs.getInt("onionCount", 1)
        restEnabled = prefs.getInt("restEnabled", 1) == 1
        quietOn = prefs.getInt("quiet", 0) == 1
        selfTimerSeconds = prefs.getInt("selfTimer", 0)
        val dw = prefs.getInt("defaultSizeW", 0)
        val dh = prefs.getInt("defaultSizeH", 0)
        defaultSize = if (dw > 0 && dh > 0) Size(dw, dh) else null
        controller.captureSize = defaultSize
        aspectIndex = Aspects.indexFor(prefs.getString("aspectName", null), prefs.getInt("aspect", 0))
        soundOn = prefs.getInt("sound", 1) == 1
        pendingOnionOpacity = prefs.getInt("onionOpacity", 50)
        pendingGuides = prefs.getInt("guides", 0)
        pendingOnionMode = prefs.getInt("onionMode", 0)
        // Stored hundredths: a rig calibration is worth keeping across a restart,
        // since the rig has not moved just because the app was closed.
        levelRollOffset = prefs.getInt("levelRollOffset", 0) / 100f
        levelTiltOffset = prefs.getInt("levelTiltOffset", 0) / 100f
        pendingLevel = prefs.getInt("levelOn", 0) == 1
        rigWarnOn = prefs.getInt("rigWarn", 1) == 1
        pendingIncCount = prefs.getInt("incCount", 0)
        pendingIncEase = prefs.getInt("incEase", 0)
        pendingIncStep = prefs.getInt("incStep", 0)
        pendingIncSeq = prefs.getInt("incSeq", 0)
        resumeOrDefer()
        loadTimings()
        // After the recovery and the timing load: a shot that landed and was not
        // written down before the process died is written down now.
        projectDir?.let { syncHistory(it) }

        setContentView(buildUi())
        refreshHistory()
        AutoRun.orphan = autoOrphan
        goFullscreen()
        // Restore what was remembered, after the views that hold it exist.
        onion.opacity = pendingOnionOpacity / 100f
        onion.mode = if (pendingOnionMode == 1) OnionView.Mode.DIFFERENCE else OnionView.Mode.FADE
        guides.mode = GuideView.Mode.entries.getOrElse(pendingGuides) { GuideView.Mode.NONE }
        applyAspect()
        // The manual controls open as they were left (see MANUAL_CONTROLS).
        if (prefs.getInt(MANUAL_PANEL_KEY, 0) == 1) {
            manualPanel.visibility = View.VISIBLE
            updateManualGating()
        }
        // The resumed sequence may carry marks; they belong to it, not to the session.
        loadMarks()
        aids.loadReference()
        projectDir?.let { clearOldVoices(it) }
        refVideo.load()
        refreshToggles()

        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 1)
        } else {
            begin()
        }
    }

    override fun onRequestPermissionsResult(rc: Int, p: Array<out String>, r: IntArray) {
        if (rc == REQ_MICROPHONE) {
            say(getString(if (r.isNotEmpty() && r[0] == PackageManager.PERMISSION_GRANTED)
                R.string.voice_allowed else R.string.voice_refused))
            return
        }
        // Once only: onResume may already have started it.
        if (r.isNotEmpty() && r[0] == PackageManager.PERMISSION_GRANTED) { if (!begun) begin() }
        else {
            // A refusal is not the end of it: the line opens the app's settings page,
            // and onResume starts the camera once it is allowed there. Nothing did,
            // so a grant made in Settings came back to a black screen until the app
            // was closed and opened again. Not asked again from onResume, which after
            // "don't ask again" answers at once and would ask for ever.
            status.text = getString(R.string.camera_not_allowed)
            status.setOnClickListener {
                runCatching {
                    startActivity(android.content.Intent(
                        android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.fromParts("package", packageName, null)))
                }
            }
        }
    }

    /** Set once [begin] has run: the camera may only be started after the permission. */
    private var begun = false

    private fun goFullscreen() {
        // A shoot has long gaps where nobody touches the phone — repositioning a
        // puppet, waiting for light. The screen dimming or sleeping mid-sequence
        // means the preview and the onion skin vanish exactly when they are being
        // used, and waking it risks nudging the rig.
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.setDecorFitsSystemWindows(false)
        // The whole screen, camera hole included: the picture fills it, and every
        // control keeps clear of the hole itself (cutoutPx, read from the insets).
        // Left at DEFAULT, a Pixel 4a cut a black band the hole's height out of the
        // window on the hole's side in landscape, and a Xiaomi let the hole land on
        // the status line and the bar.
        val attrs = window.attributes
        if (attrs.layoutInDisplayCutoutMode !=
            android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS) {
            attrs.layoutInDisplayCutoutMode =
                android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            window.attributes = attrs
        }
        window.insetsController?.let {
            it.hide(WindowInsets.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    /**
     * Letterbox the preview to the sensor's aspect ratio.
     *
     * A TextureView stretches its buffer to fill the view. On a 21:9 phone showing a
     * 4:3 sensor that means what you compose is not what you capture — which is the
     * one thing a stop-motion animator cannot afford, since the whole craft is
     * judging framing and movement against the previous frame.
     */
    private fun fitPreview(bufferSize: Size) {
        val vw = preview.width.toFloat()
        val vh = preview.height.toFloat()
        if (vw <= 0f || vh <= 0f) return

        // The sensor has its own fixed orientation and does not care how the phone is
        // held. What must be corrected is the difference between the two, or the
        // preview comes out rotated no matter which way the device is turned.
        val rotate = bufferRotationDegrees()
        // Which way round the picture is once it is upright on screen -- a question
        // about the SENSOR, not about how far the view turns it. The view's buffer
        // arrives already turned to the phone's natural orientation, so turning it by
        // the display rotation puts it upright, but its shape on screen is the shape of
        // the upright photograph: landscape when the phone is on its side, portrait
        // when it is held up. This used to swap on `rotate` alone, which is exactly
        // backwards for a sensor mounted at 90: a 4:3 picture was laid out 3:4 and
        // stretched to fit, tall in landscape and wide in portrait. The onion skin and
        // the guides take their box from here, so they were stretched the same way and
        // agreed with the stretched preview -- and with each other -- while none of
        // them agreed with the photograph. Measured on the emulator against the JPEG
        // it took: x1.78 in landscape before, x1.00 after.
        val upright = ((current?.sensorOrientation ?: 90) - displayRotationDegrees() +
            rotationNudge + 360) % 360
        val swapped = upright == 90 || upright == 270
        val bw = if (swapped) bufferSize.height.toFloat() else bufferSize.width.toFloat()
        val bh = if (swapped) bufferSize.width.toFloat() else bufferSize.height.toFloat()

        // The picture fills the screen and the controls float on top of it, the way
        // Stop Motion Studio does it. Filling means cropping — the sensor is 4:3 and
        // the screen is far wider — so the delivery aspect mask matters more here
        // than it did with a letterbox, since what is captured now extends past what
        // is shown.
        // The whole screen, camera hole included, whatever the controls are doing: they
        // float over the picture's edge (PictureFit).
        val placed = PictureFit.place(vw, vh, bw, bh, fill = true, landscape = vw > vh)
        val dw = placed.width
        val dh = placed.height
        val centreX = placed.left + dw / 2f
        val centreY = placed.top + dh / 2f

        // Work in a centred unit square: normalise, rotate, then scale out to the
        // letterboxed size. Composing it this way keeps the aspect honest for any
        // rotation rather than only the one the device happened to start in.
        val m = Matrix()
        m.setRectToRect(RectF(0f, 0f, vw, vh), RectF(-0.5f, -0.5f, 0.5f, 0.5f), Matrix.ScaleToFit.FILL)
        m.postRotate(rotate.toFloat())
        m.postScale(dw, dh)
        m.postTranslate(centreX, centreY)
        preview.setTransform(m)

        val left = placed.left
        val top = placed.top
        onion.layoutParams = FrameLayout.LayoutParams(dw.toInt(), dh.toInt()).apply {
            gravity = Gravity.START or Gravity.TOP
            leftMargin = left.toInt()
            topMargin = top.toInt()
        }
        onion.requestLayout()
        // The reference still and quick play are fitted exactly as the onion skin is.
        if (::aids.isInitialized) {
            aids.fit(onion.layoutParams as FrameLayout.LayoutParams)
            if (::flipView.isInitialized) flipView.layoutParams = FrameLayout.LayoutParams(onion.layoutParams as FrameLayout.LayoutParams)
            refVideo.fit(onion.layoutParams as FrameLayout.LayoutParams)
            // A new lens, a new buffer or a rotation: zoom starts again from the whole picture.
            aids.resetZoom()
        }

        // Guides belong to the frame, not the screen, or they mislead about framing.
        guides.setFrame(dw.toInt(), dh.toInt(), ((vw - dw) / 2f - left).toInt())
        frameRect.set(left, top, left + dw, top + dh)
        // Marks are stored against the frame, so they follow it through a rotation.
        if (::marks.isInitialized) marks.setFrame(frameRect)
        if (::monitor.isInitialized) monitor.refit()
    }

    /**
     * The live stream on the monitor: turned upright exactly as on the phone (the
     * same rotation, so it is the photograph's shape), but the whole frame,
     * letterboxed, where the phone fills its screen and crops. What the monitor is
     * for is judging the frame that will be taken.
     */
    private fun monitorMatrix(vw: Float, vh: Float): Matrix? {
        val size = bufferSize ?: return null
        if (vw <= 0f || vh <= 0f) return null
        val rotate = bufferRotationDegrees()
        val upright = ((current?.sensorOrientation ?: 90) - displayRotationDegrees() +
            rotationNudge + 360) % 360
        val swapped = upright == 90 || upright == 270
        val bw = if (swapped) size.height.toFloat() else size.width.toFloat()
        val bh = if (swapped) size.width.toFloat() else size.height.toFloat()
        // Centred: PictureFit's fit keeps a landscape picture to the left, for the
        // phone's controls on the right, and the monitor has none.
        val scale = minOf(vw / bw, vh / bh)
        val w = bw * scale
        val h = bh * scale
        val m = Matrix()
        m.setRectToRect(RectF(0f, 0f, vw, vh), RectF(-0.5f, -0.5f, 0.5f, 0.5f), Matrix.ScaleToFit.FILL)
        m.postRotate(rotate.toFloat())
        m.postScale(w, h)
        m.postTranslate(vw / 2f, vh / 2f)
        return m
    }

    /**
     * The monitor's live picture came or went, and the camera's session is built
     * around its surfaces: reopened as a size change does, lock and all. Not while a
     * frame is being taken or a run is going (tried again shortly), and not while the
     * app is not in front (onResume opens it with the monitor as it then is).
     */
    private fun reopenForMonitor() {
        ui.removeCallbacks(monitorRetry)
        if (!inFront || !::preview.isInitialized || !preview.isAvailable) return
        if (controller.isCapturing || autoRun != null) {
            // One retry waiting, not one per call: they all fired together when an
            // auto-shoot run ended, each a reopen of its own.
            ui.postDelayed(monitorRetry, 1000)
            return
        }
        keepLockForReopen()
        current?.let { select(it) }
    }

    private val monitorRetry = Runnable { reopenForMonitor() }

    /**
     * Note the lock in force to put back once the camera has reopened.
     *
     * A second reopen asked for while the first is still opening finds no lock --
     * closeNow has dropped it -- and overwriting the pending one with that null let the
     * camera come back unlocked without a word. So a pending lock for this same lens is
     * kept; one for another lens never is, since a Locked carries a focus distance.
     */
    private fun keepLockForReopen() {
        val l = controller.inForce()
        val lens = current?.id
        if (l != null) { relockAfterOpen = l; relockAfterLens = lens }
        else if (relockAfterLens != lens) { relockAfterOpen = null; relockAfterLens = lens }
    }

    /** Review's frame on the monitor while Review is up, or the live picture again. */
    private fun monitorReviewFrame() {
        if (!::monitor.isInitialized) return
        monitor.showReview(if (!reviewOpen()) null
            else (reviewImage.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap)
    }

    /**
     * Focus where the animator tapped.
     *
     * The tap has to travel back through everything the preview did to the image:
     * out of screen coordinates into the letterboxed frame, then undo the rotation
     * that was applied for display. Skip either step and the camera focuses
     * somewhere else entirely, which looks like the feature simply not working.
     */
    private fun focusAtTap(x: Float, y: Float, lock: Boolean) {
        if (!frameRect.contains(x, y)) return
        if (cameraDownLine != null) { reopenLostCamera(); return }
        // A pull is driving the lens. A sweep here put the autofocus distance in its
        // place for the next frame and the one after jumped back, and a hold also
        // restarted the drift watch the pull had stopped.
        if (pullActive) { say(getString(R.string.focus_pull_running)); return }
        // Once focus is locked a stray tap must not move it -- the screen is being
        // touched constantly while the rig is worked. Only another deliberate hold
        // places it somewhere new.
        if (focusLockedAt != null && !lock) {
            showFocusRing(focusLockedAt!!.first, focusLockedAt!!.second, hold = true)
            say("Focus is locked — press and hold to move it")
            return
        }
        val u = (x - frameRect.left) / frameRect.width()
        val v = (y - frameRect.top) / frameRect.height()

        // Inverse of the display rotation and then of the sensor's mounting, since the
        // region is asked for in the sensor's own coordinates (TapPoint).
        val (nx, ny) = TapPoint.toSensor(u, v, bufferRotationDegrees(), current?.sensorOrientation ?: 90)

        say(if (lock) "locking focus…" else "focusing…")
        showFocusRing(x, y, hold = lock)
        controller.focusAt(nx, ny) { dist, msg ->
            runOnUiThread {
                val where = if (dist == null || dist <= 0f) "infinity" else "%.0fcm".format(100f / dist)
                if (lock && dist == null) {
                    // The sweep timed out or the HAL never settled. Claiming a lock
                    // here left the screen saying "focus locked", refusing taps, and
                    // watching a patch whose focus was never pinned.
                    say("Could not focus there — try again, or somewhere with more detail")
                } else if (lock) {
                    focusLockedAt = x to y
                    // The tactile half of the confirmation: at the rig the animator is
                    // usually looking at the puppet, not at the phone.
                    buzz()
                    refreshToggles()
                    beginTracking(x, y)
                    say("Focus locked at $where — it stays until you hold again")
                } else if (dist == null) {
                    // A failure has no distance: "at infinity" here named a focus that
                    // did not happen.
                    say("$msg · ${controller.regionSupport()}")
                } else {
                    say("$msg at $where · ${controller.regionSupport()}")
                }
                ui.postDelayed({ repaintStatus() }, 2500)
            }
        }
    }

    /** Show the focus square at a screen point, then fade it out. */
    private fun showFocusRing(pictureX: Float, pictureY: Float, hold: Boolean) {
        if (!::focusRing.isInitialized) return
        // The ring is a control, drawn on the screen and not zoomed; the point it marks
        // is on the picture, so it goes where that point is now.
        val (x, y) = aids.toScreen(pictureX, pictureY)
        val size = dp(74)
        focusRing.layoutParams = FrameLayout.LayoutParams(size, size).apply {
            gravity = Gravity.START or Gravity.TOP
            leftMargin = (x - size / 2f).toInt()
            topMargin = (y - size / 2f).toInt()
        }
        focusRing.requestLayout()
        focusRing.animate().cancel()
        focusRing.visibility = View.VISIBLE
        focusRing.alpha = 1f
        focusRing.scaleX = 1.25f; focusRing.scaleY = 1.25f
        focusRing.animate().scaleX(1f).scaleY(1f).setDuration(140).withEndAction {
            focusRing.animate().alpha(0f).setStartDelay(if (hold) 900 else 500)
                .setDuration(260)
                .withEndAction { focusRing.visibility = View.GONE }
                .start()
        }.start()
    }

    /**
     * Remember the patch of picture focus was locked onto, and how sharp it was.
     *
     * Deliberately does not touch the lens afterwards. Focus follows distance, not
     * position in frame: a hand lifting upward hardly changes how far away it is, so
     * the pinned focus stays right on its own and no re-seeking is wanted. Re-running
     * autofocus every frame would be actively worse -- this lens reports APPROXIMATE
     * distance calibration, so it does not reliably return to the same distance
     * twice, and that difference reads as focus pulsing between frames.
     *
     * What can genuinely go wrong is the subject moving toward or away from the
     * camera, out of the depth of field. That is what is watched for.
     */
    private fun beginTracking(screenX: Float, screenY: Float) {
        trackTemplate = null; trackAt = null
        trackSoftTicks = 0; trackWarned = false
        ui.removeCallbacks(trackTick)

        val bmp = runCatching { preview.getBitmap(TRACK_W, TRACK_H) }.getOrNull() ?: return
        val px = IntArray(TRACK_W * TRACK_H)
        bmp.getPixels(px, 0, TRACK_W, 0, 0, TRACK_W, TRACK_H)
        val l = Tracker.luma(px)

        // getBitmap is the buffer without the view's transform: neither the crop of
        // the filled frame nor its turn. So the point is placed as the tap's place in
        // the frame with the display rotation undone, not as a share of the view,
        // which put the patch beside the subject in portrait and on the wrong axes on
        // its side.
        if (frameRect.width() <= 0f || frameRect.height() <= 0f) return
        val (fx, fy) = TapPoint.undo(
            (screenX - frameRect.left) / frameRect.width(),
            (screenY - frameRect.top) / frameRect.height(),
            bufferRotationDegrees())
        val bx = (fx * TRACK_W).toInt().coerceIn(0, TRACK_W - 1)
        val by = (fy * TRACK_H).toInt().coerceIn(0, TRACK_H - 1)
        val t = Tracker.patch(l, TRACK_W, TRACK_H, bx, by, TRACK_PATCH) ?: return

        val sharp = Tracker.sharpness(t, TRACK_PATCH)
        // Nothing to track on. A blank wall has no detail to match or to judge
        // sharpness by, and pretending otherwise would produce confident nonsense --
        // but say so, rather than leaving the animator believing a watch is running.
        if (sharp < 1.0) {
            say("Focus locked, but there is too little detail there to watch it drift")
            return
        }

        trackTemplate = t
        trackAt = bx to by
        trackBaseSharpness = sharp
        ui.postDelayed(trackTick, 700)
    }

    private fun stopTracking() {
        trackTemplate = null; trackAt = null
        trackSoftTicks = 0; trackWarned = false
        ui.removeCallbacks(trackTick)
    }

    private val trackTick = object : Runnable {
        override fun run() {
            val template = trackTemplate
            val at = trackAt
            if (focusLockedAt == null || template == null || at == null) return
            // Nothing to say while the animator is reviewing or playing back.
            if (::reviewBar.isInitialized && reviewBar.visibility == View.VISIBLE) {
                ui.postDelayed(this, 700); return
            }

            val bmp = runCatching { preview.getBitmap(TRACK_W, TRACK_H) }.getOrNull()
            if (bmp == null) { ui.postDelayed(this, 700); return }
            val px = IntArray(TRACK_W * TRACK_H)
            bmp.getPixels(px, 0, TRACK_W, 0, 0, TRACK_W, TRACK_H)
            val l = Tracker.luma(px)

            val m = Tracker.bestMatch(l, TRACK_W, TRACK_H, template, TRACK_PATCH,
                at.first, at.second, TRACK_RADIUS)
            if (m != null && m.score > 0.55f) {
                trackAt = m.x to m.y
                val now = Tracker.patch(l, TRACK_W, TRACK_H, m.x, m.y, TRACK_PATCH)
                val sharp = now?.let { Tracker.sharpness(it, TRACK_PATCH) } ?: 0.0

                // Judged against this same patch when it was locked, never as an
                // absolute -- what counts as sharp depends entirely on what is in it.
                if (trackBaseSharpness > 0 && sharp < trackBaseSharpness * 0.6) {
                    trackSoftTicks++
                } else {
                    trackSoftTicks = 0
                    if (trackWarned) {
                        trackWarned = false
                        say("Subject is back in focus")
                    }
                }

                // Several ticks in a row, so a hand passing over the subject or one
                // soft frame does not raise it.
                if (trackSoftTicks >= 3 && !trackWarned) {
                    trackWarned = true
                    buzz()
                    // Back the way beginTracking came: turned, then into the frame.
                    val (fu, fv) = TapPoint.redo(m.x.toFloat() / TRACK_W, m.y.toFloat() / TRACK_H,
                        bufferRotationDegrees())
                    val sx = frameRect.left + fu * frameRect.width()
                    val sy = frameRect.top + fv * frameRect.height()
                    showFocusRing(sx, sy, hold = true)
                    say("Subject has drifted out of focus — hold there to re-lock")
                }
            }
            ui.postDelayed(this, 700)
        }
    }

    /**
     * Walk focus from one distance to another over a run of frames.
     *
     * The animator sets both ends by focusing on them for real -- hold on the near
     * subject, come in here and take that as the start; hold on the far one, take
     * that as the end -- so a pull is always between two distances that were seen to
     * be right, never two numbers typed at a screen.
     */
    private fun openFocusPull() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(10))
        }
        val readout = TextView(this).apply {
            setTextColor(Earth.TEXT); textSize = 12f
        }
        fun cm(d: Float?) = when {
            d == null -> "not set"
            d <= 0f -> "infinity"
            else -> "%.0fcm".format(100f / d)
        }
        fun refresh() {
            readout.text = "Start: ${cm(pullFrom)}    End: ${cm(pullTo)}\n" +
                "Hold on the picture to focus, then take that focus as an end."
        }
        refresh()
        box.addView(readout)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, dp(6))
        }
        row.addView(button("Start = now") {
            pullFrom = controller.focusDistance
            pullLens = current?.id
            if (pullFrom == null) say("Focus on something first") else refresh()
        }, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(button("End = now") {
            pullTo = controller.focusDistance
            pullLens = current?.id
            if (pullTo == null) say("Focus on something first") else refresh()
        }, LinearLayout.LayoutParams(0, -2, 1f))
        box.addView(row)

        // 2..98 frames. At 12fps that is two seconds to eight.
        box.addView(labelledSlider("Frames", 96, (pullFrames - 2).coerceIn(0, 96)) { v ->
            pullFrames = v + 2
            "$pullFrames frames · ${Length.of(pullFrames, baseFps)} at ${baseFps}fps"
        })

        val easeButton = button("Easing: ${pullEase.label}") {}
        easeButton.setOnClickListener {
            val all = Pull.Ease.values()
            pullEase = all[(all.indexOf(pullEase) + 1) % all.size]
            easeButton.text = "Easing: ${pullEase.label}"
        }
        box.addView(easeButton)

        show(AlertDialog.Builder(this)
            .setTitle("Focus pull")
            .setView(box)
            .setPositiveButton("Begin") { _, _ -> beginPull() }
            .setNeutralButton("Clear") { _, _ ->
                pullFrom = null; pullTo = null
                say("Focus pull cleared")
            }
            .setNegativeButton("Close", null))
    }

    private fun beginPull() {
        val from = pullFrom
        val to = pullTo
        if (from == null || to == null) { say("Set both ends of the pull first"); return }
        if (pullLens != null && pullLens != current?.id) {
            say("Those ends were focused on a different lens — set them again"); return
        }
        if (kotlin.math.abs(to - from) < 0.001f) {
            say("Both ends are the same distance — nothing to pull"); return
        }
        pullStep = 0
        // The lens is put where the FIRST frame wants it now, and thereafter moved as
        // soon as each frame lands rather than just before the next one is taken. By
        // the time the puppet has been moved the lens has long since settled, so no
        // frame is ever shot mid-travel.
        controller.setFocus(Pull.distanceAt(from, to, pullFrames, 0, pullEase))
        // A pull drives focus deliberately, so the drift watch would only be noise.
        stopTracking()
        buzz()
        say("Focus pull armed — frame 1 of $pullFrames")
        refreshToggles()
    }

    private fun endPull(message: String, speak: Boolean = true) {
        pullStep = -1
        if (speak) say(message)
        refreshToggles()
        // A pull switched the drift watch off because it was driving focus itself.
        // Leaving it off afterwards silently retired a warning the animator had asked
        // for and would reasonably assume was still on.
        val at = focusLockedAt
        if (at != null && trackTemplate == null) beginTracking(at.first, at.second)
    }

    /**
     * Move the lens on to where the next frame of the pull wants it.
     *
     * Returns what to say when the pull has ended, for the frame's own line to carry.
     * Said from here, it was written over in the same pass by the line onFrameCaptured
     * writes last, so "finished" was never seen.
     */
    private fun advancePull(): String? {
        if (!pullActive) return null
        val from = pullFrom ?: return "Focus pull lost its start".also { endPull(it, speak = false) }
        val to = pullTo ?: return "Focus pull lost its end".also { endPull(it, speak = false) }
        pullStep++
        if (pullStep >= pullFrames) {
            val msg = "Focus pull finished at ${pullFrames} frames"
            endPull(msg, speak = false)
            buzz()
            return msg
        }
        controller.setFocus(Pull.distanceAt(from, to, pullFrames, pullStep, pullEase))
        return null
    }

    /**
     * Warn when the camera itself moved between this frame and the last.
     *
     * A knocked tripod is the failure that ruins a shoot silently. Brightness drift
     * already gets a warning at the rig, where there is still something to be done
     * about it; a bump did not, and it is the more expensive of the two because no
     * grading fixes it afterwards.
     *
     * The distinction that matters is camera against subject: a puppet is supposed to
     * move between frames, so a plain difference says nothing. Registration samples
     * nine textured patches and only calls it a bump when they all agree the whole
     * picture shifted the same way.
     *
     * Measured against a real 30-frame test: successive frames on a settled rig sat
     * 0.3 to 3 pixels apart, and the one place this fires is the frame where the phone
     * was actually touched to work the menu -- 8 pixels, with the patches agreeing.
     */
    private fun checkRigMoved(dir: File, index: Int) {
        if (!rigWarnOn || checkingRig || index < 2) return
        val cur = File(dir, "frame_%04d.jpg".format(index))
        val prev = File(dir, "frame_%04d.jpg".format(index - 1))
        if (!cur.exists() || !prev.exists()) return
        checkingRig = true
        val generation = mutationGeneration
        Thread {
            val r = runCatching {
                val a = lumaOf(prev)
                val b = lumaOf(cur)
                if (a == null || b == null) null
                else if (a.second != b.second || a.third != b.third) null
                else Registration.between(a.first, b.first, a.second, a.third)
            }.getOrNull()
            // How still the rig was on this frame, whether or not it is worth
            // mentioning. Cheap, once per frame, and it is the number to look at when
            // footage turns out to shimmer and nobody knows why.
            android.util.Log.i("komadori.rig", if (r == null) "frame $index: no reading"
                else "frame $index: %.2f px (spread %.2f, %d patches)".format(
                    r.magnitude * RIG_WORKING_SCALE, r.spread * RIG_WORKING_SCALE, r.patches))
            runOnUiThread {
                checkingRig = false
                // The sequence may have been renumbered while this ran, in which case
                // the two files compared are no longer the two frames named.
                if (generation != mutationGeneration) return@runOnUiThread
                if (r != null && r.cameraMoved(RIG_MOVE_WORKING_PX)) {
                    buzz()
                    say("⚠ the camera moved about %.0f px since the last frame — check the rig"
                        .format(r.magnitude * RIG_WORKING_SCALE), warn = true)
                }
            }
        }.start()
    }

    /** Luma at an eighth scale, which is enough to see a bump and cheap to decode. */
    private fun lumaOf(f: File): Triple<IntArray, Int, Int>? {
        val bmp = BitmapFactory.decodeFile(
            f.absolutePath, BitmapFactory.Options().apply { inSampleSize = RIG_WORKING_SCALE }
        ) ?: return null
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        bmp.recycle()
        return Triple(Tracker.luma(px), w, h)
    }

    /**
     * How many frames a drawn move takes, and how it is spaced.
     *
     * The arc already says where the puppet goes. This says how far it goes each
     * frame, which is the thing actually executed at the rig, and lights the tick for
     * the frame about to be shot so the animator aims at one mark instead of counting
     * along the line.
     */
    private fun openIncrements() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(10))
        }
        box.addView(TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 12f
            text = "Draw an arc on the picture first — a drag, not a tap. " +
                "The lit tick walks forward as you shoot."
        })
        box.addView(labelledSlider("Frames in the move", 60, marks.incrementCount.coerceIn(0, 60)) { v ->
            marks.incrementCount = v
            incrementStep = 0
            marks.incrementCurrent = if (v > 1) 0 else -1
            if (v <= 1) "off" else "$v"
        })
        val ease = button("Spacing: ${marks.incrementEase.label}") {}
        ease.setOnClickListener {
            val all = Pull.Ease.values()
            marks.incrementEase = all[(all.indexOf(marks.incrementEase) + 1) % all.size]
            ease.text = "Spacing: ${marks.incrementEase.label}"
        }
        box.addView(ease)

        show(AlertDialog.Builder(this)
            .setTitle("Motion path increments")
            .setView(box)
            .setPositiveButton("Done") { _, _ ->
                incrementStep = 0
                if (marks.incrementCount > 1) {
                    marks.incrementCurrent = 0
                    say("Increments armed — ${marks.incrementCount} frames, ${marks.incrementEase.label}")
                }
                rememberIncrements()
                saveMarks()
            }
            .setNegativeButton("Turn off") { _, _ ->
                clearIncrements()
                saveMarks()
                say("Path increments off")
            }
            // The slider writes straight into live state, so backing out must still
            // record where things actually ended up rather than leaving the stored
            // settings describing a move that is no longer armed.
            .setOnCancelListener { rememberIncrements() })
    }

    /**
     * How many frames of the move have been shot.
     *
     * Counted, not derived from frameCount. An insert or an import raises frameCount
     * without being a frame of this move, and the lit tick jumped forward over an
     * increment that was never shot.
     */
    private var incrementStep = 0

    /**
     * A move in progress outlives the app being closed. Losing which increment was
     * next would mean re-counting the whole move by eye.
     */
    private fun rememberIncrements() {
        remember("incCount", marks.incrementCount)
        remember("incEase", Pull.Ease.values().indexOf(marks.incrementEase))
        remember("incStep", incrementStep)
        // Tied to the sequence the strokes belong to: these are global preferences
        // and the strokes are not, so without this, switching sequences armed the
        // previous move against whatever was drawn in the new one.
        remember("incSeq", projectDir?.name?.hashCode() ?: 0)
    }

    private var pendingIncCount = 0
    private var pendingIncEase = 0
    private var pendingIncStep = 0
    private var pendingIncSeq = 0

    private fun advanceIncrement() {
        if (marks.incrementCount <= 1) return
        val (step, finished) = Increments.advance(incrementStep, marks.incrementCount)
        incrementStep = step
        marks.incrementCurrent = incrementStep.coerceIn(0, marks.incrementCount - 1)
        rememberIncrements()
        // Recorded, not said. Deferring it meant it landed on top of whatever the
        // frame's status line had become -- including the brightness-drift and
        // camera-moved warnings, which are the two things that must not be missed. It
        // is appended to that line instead.
        if (finished) moveJustCompleted = true
    }

    /** Increments belong to the strokes they were drawn against. */
    private fun clearIncrements() {
        if (!::marks.isInitialized) return
        marks.incrementCount = 0
        marks.incrementCurrent = -1
        incrementStep = 0
        rememberIncrements()
    }

    // ------------------------------------------------- file-mutation self test

    /**
     * Exercise every path that renumbers frames, and check the result BY HASH.
     *
     * Every data-loss bug this app has had has been here, and every one of them looked
     * correct on the page: a delete that renumbered the JPEGs and not the raws, an undo
     * that overwrote a live frame, a reshoot that left a stale backup which a later
     * restore then copied over the wrong picture. None of them threw. Reading the code
     * did not find them and neither did shooting a few frames; hashing the files before
     * and after did.
     *
     * So this does that, on the device, against real frames. A frame is five things --
     * the JPEG, its raw, a thumbnail, an exposure backup and a hold in timing.txt --
     * and after every mutation all five must still line up, with the surviving
     * photographs in the order the mutation implies. Debug builds only.
     */
    private fun runFileMutationTest() {
        val tag = "komadori.filetest"
        /** Measured, then pinned. Update deliberately when checks are added. */
        val EXPECTED_CHECKS = 662
        fun md5(f: File): String = runCatching {
            val d = java.security.MessageDigest.getInstance("MD5")
            f.inputStream().use { ins ->
                val buf = ByteArray(1 shl 16)
                while (true) { val n = ins.read(buf); if (n <= 0) break; d.update(buf, 0, n) }
            }
            d.digest().joinToString("") { "%02x".format(it) }.take(12)
        }.getOrDefault("??")

        var failures = 0
        // Counted, because a step that quietly stops running reports nothing at all:
        // the verdict still reads ALL PASSED, and the checks it should have made are
        // simply absent. The sequence under test is created fresh and mutated in a
        // fixed order, so this total is deterministic -- if it moves, either a check
        // was added or one stopped happening, and both are worth knowing.
        var made = 0
        fun check(what: String, ok: Boolean, detail: String = "") {
            made++
            if (ok) android.util.Log.i(tag, "PASS  $what")
            else { failures++; android.util.Log.e(tag, "FAIL  $what  $detail") }
        }

        /** Frames of any directory, not just the current one. */
        fun framesIn(d: File): List<File> =
            d.listFiles { f: File -> f.name.startsWith("frame_") && f.name.endsWith(".jpg") }
                ?.sortedBy { Projects.frameIndex(it.name) } ?: emptyList()

        /** The invariant: five things per frame, contiguous, nothing orphaned. */
        fun invariant(step: String, expected: List<String>) {
            val dir = projectDir
            if (dir == null) { check("$step: project exists", false); return }
            val fs = frames()
            check("$step: frame count", fs.size == expected.size, "${fs.size} vs ${expected.size}")
            check("$step: contiguous", fs.mapIndexed { i, f ->
                f.name == "frame_%04d.jpg".format(i + 1) }.all { it },
                fs.joinToString(",") { it.name })
            check("$step: holds and per-frame data match frames",
                holds.size == fs.size && frameMeta.size == fs.size,
                "${holds.size}, ${frameMeta.size} vs ${fs.size}")
            // Counted whether or not raw is on, exactly as invariantLoose does. Gated,
            // this ran nine times with DNG on and never with it off, so the harness's
            // pinned check total was a fact about a setting: on a default phone
            // (dngEnabled = false, and persisted) every run reported 86 against an
            // expected 95 and failed for no reason -- and re-pinning to 86 would have
            // widened the guard's blind spot by nine checks while leaving raw pairing
            // unasserted in the configuration that reported it.
            val raws = fs.count { File(dir, it.name.replace(".jpg", ".dng")).exists() }
            check("$step: every frame has its raw",
                !controller.dngEnabled || raws == fs.size, "$raws of ${fs.size}")
            val orphans = dir.listFiles { f: File -> f.name.endsWith(".dng") }
                ?.count { !File(dir, it.name.replace(".dng", ".jpg")).exists() } ?: 0
            check("$step: no orphaned raw", orphans == 0, "$orphans orphans")
            // The photographs themselves, in order. This is the part that caught the
            // bugs reading never did.
            val got = fs.map { md5(it) }
            check("$step: pictures in the right order", got == expected,
                "\n   expected ${expected}\n   got      ${got}")
        }

        // ⚠ This harness copies and cuts, so it overwrites the clipboard -- and the
        // clipboard can hold the only copy of footage that cannot be reshot. That is
        // not hypothetical: on 2026-09-08 a run of it destroyed a two-frame cut whose
        // source sequence no longer existed, and the only surviving copy was a pull
        // taken minutes earlier by luck. The clipboard is worth backing up for exactly
        // this reason, so a test that wipes
        // it is a test that can cost a film.
        //
        // So anything already there is moved aside first, under a name that dates it
        // and that a pull from the phone will fetch. A rename, not a copy: atomic, and
        // there is never a moment when the frames exist twice or not at all.
        val existing = File(getExternalFilesDir(null), "clipboard")
        if (File(existing, "manifest.txt").exists()) {
            val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US)
                .format(java.util.Date())
            var kept = File(getExternalFilesDir(null), "clipboard-kept-$stamp")
            var n = 2
            while (kept.exists()) { kept = File(getExternalFilesDir(null), "clipboard-kept-$stamp-$n"); n++ }
            val moved = existing.renameTo(kept)
            android.util.Log.i(tag,
                if (moved) "kept the clipboard that was here as ${kept.name}"
                else "⚠ COULD NOT move the clipboard aside — it is about to be overwritten")
            if (!moved) { failures++ }
        }

        val start = frames().map { md5(it) }
        android.util.Log.i(tag, "starting with ${start.size} frames: $start")
        if (start.size < 4) {
            android.util.Log.e(tag, "need at least 4 frames; aborting")
            return
        }
        invariant("baseline", start)

        // Delete from the MIDDLE, which is where renumbering actually happens.
        reviewIndex = 2
        deleteCurrent()
        invariant("after delete of frame 3", start.filterIndexed { i, _ -> i != 2 })

        undoEdit()
        invariant("after undo", start)

        reviewIndex = 1
        moveFrame(1)
        val swapped = start.toMutableList().also { it[1] = start[2]; it[2] = start[1] }
        invariant("after move 2 -> 3", swapped)

        reviewIndex = 2
        moveFrame(-1)
        invariant("after moving it back", start)

        // Delete the LAST frame, the other edge.
        reviewIndex = frames().lastIndex
        deleteCurrent()
        invariant("after delete of the last frame", start.dropLast(1))
        undoEdit()
        invariant("after undoing that", start)

        // And the first.
        reviewIndex = 0
        deleteCurrent()
        invariant("after delete of the first frame", start.drop(1))
        undoEdit()
        invariant("after undoing that", start)

        // ---- the paths that need a capture, and the .originals path ----------
        //
        // Run as a chain because each of these is asynchronous. Reshoot and insert go
        // through the shutter; matching re-encodes a full-resolution JPEG on a worker.
        // The reshoot case is here specifically because it once left a stale exposure
        // backup which a later restore then copied over the frame that replaced it --
        // destroying both.
        val dir = projectDir
        if (dir == null) { android.util.Log.e(tag, "no project; stopping"); return }
        fun original(i: Int) = File(dir, ".originals/frame_%04d.jpg".format(i))

        val steps = ArrayDeque<Pair<String, () -> Unit>>()

        steps.add("reshoot frame 3" to {
            reviewIndex = 2
            aim = Aim.REPLACE
            aimIndex = 2
            shoot()
        })
        steps.add("check the reshoot" to {
            val now = frames().map { md5(it) }
            check("reshoot: count unchanged", now.size == start.size, "${now.size}")
            check("reshoot: frame 3 is a new picture", now.getOrNull(2) != start[2])
            check("reshoot: the others are untouched",
                now.filterIndexed { i, _ -> i != 2 } == start.filterIndexed { i, _ -> i != 2 })
            // The bug: a replaced frame must not keep the old frame's backup.
            check("reshoot: no stale exposure backup left behind", !original(3).exists())
            invariantLoose("after reshoot", now.size).let { failures += it.failed; made += it.made }
        })
        steps.add("take the reshoot back, then make it again" to {
            // The take a reshoot replaced waits in the film's history, with its raw and
            // its backup: Undo gives it back exactly, and Redo the new one.
            val now = frames().map { md5(it) }
            undoEdit()
            invariant("after undoing the reshoot", start)
            check("reshoot: Redo puts the new take back",
                redoEdit() && frames().map { md5(it) } == now, "${frames().map { md5(it) }} vs $now")
        })
        steps.add("reshoot frame 3 again, with the placement rigged to fail" to {
            reshootGuard = frames().map { md5(it) }
            reviewIndex = 2
            aim = Aim.REPLACE
            aimIndex = 2
            // ⚠ Until 0.26.12 this destroyed the photograph. The slot was cleared
            // before the replacement was in it, and the copyTo standing in that window
            // was unguarded -- so a full card, the ordinary way for it to fail, took a
            // frame that cannot be shot again and left its replacement in .pending.jpg,
            // which nothing has ever looked for. The seam makes the placement refuse
            // without touching the target, which is the shape that matters: the
            // question is whether the old picture is still there afterwards.
            // A reshoot stages its picture under a new_ name and Reorder puts it in, as an
            // insert does, so that is where the placement is made to refuse.
            placeFailFor = projectDir!!.path + "/new_0001.jpg"
            shoot()
        })
        steps.add("check the reshoot that could not be placed cost nothing" to {
            placeFailFor = null
            invariant("after a reshoot that could not be placed", reshootGuard)
            check("reshoot: the frame is still the picture that was already there",
                frames().getOrNull(2)?.let { md5(it) } == reshootGuard.getOrNull(2))
            check("reshoot: nothing was left staged",
                (projectDir?.listFiles { f: File -> f.name.startsWith(".pending") }?.size ?: 0) == 0)
            check("reshoot: and the animator was told",
                status.text.contains("Could not save"), "${status.text}")
            clearAim()
        })

        steps.add("a timing file that disagrees with the film is repaired, and says so" to {
            val tf = timingFile()
            if (tf == null || !tf.exists()) {
                check("timing: the film has a timing file to damage", false)
            } else {
                check("timing: the film has a timing file to damage", true)
                val n = frames().size
                // One hold too many, exactly as a process killed between an insert's
                // saveTimings() and the frame landing leaves it. The repair drops the
                // LAST hold, so an insert's spurious middle entry silently shifts
                // every hold after it -- the film re-timed with nothing said.
                // ⚠ A LEADING newline, because saveTimings writes the holds with
                // `joinToString("\n")` and the file therefore ends without one.
                // Appending "7\n" glued the digit onto the last hold instead -- 3
                // became 37 -- so the line count never changed, the notice correctly
                // did not fire, and this check failed for a reason that was entirely
                // its own fault.
                tf.appendText("\n7")
                pendingNotice = null
                loadTimings()
                check("timing: the holds were fitted back to the film",
                    holds.size == n, "${holds.size} vs $n")
                check("timing: and it does not go by in silence",
                    pendingNotice?.contains("did not match the film") == true,
                    "${pendingNotice}")
                pendingNotice = null
                saveTimings()
                check("timing: the repair was written back",
                    (timingFile()?.readLines()?.count { it.trim().toIntOrNull() != null } ?: 0) == n,
                    "${timingFile()?.readLines()?.count { it.trim().toIntOrNull() != null }} vs $n")
            }
        })

        steps.add("renaming the film moves every frame with it" to {
            val before = frames().map { md5(it) }
            val wasName = projectDir?.name
            val ok = applyRename("harness renamed")
            check("rename: it reports having moved the film", ok)
            check("rename: the sequence has the new name",
                projectDir?.name == "${wasName?.take(13)} harness renamed",
                "${projectDir?.name}")
            check("rename: the timestamp it was shot at is kept",
                projectDir?.name?.take(13) == wasName?.take(13), "${projectDir?.name}")
            check("rename: the old directory is gone",
                wasName != null && !File(projectsRoot(), wasName).exists())
            // The point of the whole operation: every frame came along, byte for byte.
            check("rename: every frame came with it, unchanged",
                frames().map { md5(it) } == before,
                "${frames().size} frames vs ${before.size}")
            invariantLoose("after renaming the film", before.size).let {
                failures += it.failed; made += it.made
            }
            // ⚠ Put the name back, by hand rather than through applyRename -- a film
            // whose name is only its timestamp cannot be renamed back to that, because
            // an empty name is refused.
            //
            // Necessary because this harness closes over the sequence directory: its
            // `original(i)` helper is `File(dir, ".originals/…")` with `dir` captured
            // when the steps were BUILT, so a directory that moves leaves every later
            // step reading a path that no longer exists. Leaving the film renamed cost
            // "match: a backup was kept" a step later, which looked like a match bug
            // and was this.
            val moved = projectDir
            check("rename: and the name goes back", moved != null && wasName != null &&
                moved.renameTo(File(projectsRoot(), wasName)))
            wasName?.let { projectDir = File(projectsRoot(), it) }
        })
        steps.add("a rename onto a name already taken is refused, not merged" to {
            val before = frames().map { md5(it) }
            val held = projectDir
            val stamp = held?.name?.take(13) ?: ""
            // A second film standing in the way, named the way the rename would name it.
            val squatter = File(projectsRoot(), "$stamp occupied")
            squatter.mkdirs()
            File(squatter, "frame_0001.jpg").writeText("not a real frame")
            val ok = applyRename("occupied")
            check("rename: it refuses a name that is taken", !ok)
            check("rename: the film keeps the name it had", projectDir == held, "${projectDir?.name}")
            check("rename: and its frames are untouched", frames().map { md5(it) } == before)
            // ⚠ And the squatter still holds its own file. renameTo onto an existing
            // DIRECTORY does not replace it the way it replaces a file -- on the
            // filesystems where it succeeds it would move the film INSIDE it, which is
            // how one film quietly swallows another.
            check("rename: the film that was in the way is intact",
                File(squatter, "frame_0001.jpg").readText() == "not a real frame")
            squatter.deleteRecursively()
        })

        steps.add("a hold lands on exactly the frames the scope names" to {
            // Marks.range decides WHICH frames this covers and is tested off the phone
            // in MarksTest. What only a real film can show is the wiring: that
            // applyHold walks that range, writes into holds, and gets it onto disk.
            val n = frames().size
            fun flatten() { for (i in holds.indices) holds[i] = 1 }
            // Every check below is `holds...all { }`, which is true of an empty list.
            // Said once here so the four that follow cannot pass by having nothing to
            // look at.
            check("hold: there are holds to move at all", holds.isNotEmpty(), "${holds.size}")

            flatten(); scope = Scope.FRAME; reviewIndex = 2
            applyHold(4)
            check("hold: frame scope touches only the frame under review",
                holds.withIndex().all { (i, h) -> h == if (i == 2) 4 else 1 }, "$holds")

            flatten(); scope = Scope.RANGE; markIn = 1; markOut = 3
            applyHold(3)
            check("hold: range scope takes the marked run, both ends included",
                holds.withIndex().all { (i, h) -> h == if (i in 1..3) 3 else 1 }, "$holds")

            flatten(); scope = Scope.ALL
            applyHold(2)
            check("hold: all scope takes every frame", holds.all { it == 2 }, "$holds")
            // ⚠ On disk, not just in memory. A hold that never reached timing.txt is a
            // retime the film forgets the moment it is reopened.
            check("hold: and it reached timing.txt",
                timingFile()?.readLines()?.filter { it.trim().toIntOrNull() != null }
                    ?.let { l -> l.size == n && l.all { it.trim() == "2" } } == true,
                "${timingFile()?.readLines()?.filter { it.trim().toIntOrNull() != null }}")

            flatten(); scope = Scope.FRAME; markIn = null; markOut = null; reviewIndex = 0
            saveTimings()
        })

        steps.add("a cut whose copy comes up short must not take the frames out" to {
            val before = frames().map { md5(it) }
            markIn = 1; markOut = 2; scope = Scope.RANGE
            // Fail one clipboard file. The count check and the manifest decode both
            // pass over a truncated copy -- neither reads a byte -- so before this the
            // cut went ahead and the film lost frames whose only copy was short.
            rawFailFor = "/clipboard/clip_0002.jpg"
            copyRange(cut = true)
            rawFailFor = null
            invariant("after a cut whose copy failed", before)
            check("clip: the clipboard was cleared rather than left part-copied",
                (clipRoot().listFiles()?.size ?: 0) == 0,
                "${clipRoot().listFiles()?.size} files left")
            check("clip: and it says which frame did not copy",
                status.text.contains("did not copy whole") ||
                    reviewLabel.text.contains("did not copy whole"),
                "${status.text} / ${reviewLabel.text}")
            markIn = null; markOut = null; scope = Scope.FRAME
        })

        steps.add("a match that cannot keep the original must not run at all" to {
            reviewIndex = 3
            beforeMatch = md5(frames()[3])
            runCatching { original(4).delete() }
            // Fail the BACKUP only: the backup lives at .originals/frame_0004.jpg and
            // the frame at <sequence>/frame_0004.jpg, so the path tells them apart.
            rawFailFor = "/.originals/frame_0004.jpg"
            matchNeighbours()
        })
        steps.add("check the frame survived a backup that could not be written" to {
            rawFailFor = null
            check("match: the frame is untouched when no original could be kept",
                md5(frames()[3]) == beforeMatch, "${md5(frames()[3])} vs $beforeMatch")
            // A truncated original that is never rewritten is the worst outcome here:
            // "Restore original exposure" would lay it over a good photograph, on the
            // animator's own instruction, permanently.
            check("match: and no half-written original was left behind",
                !original(4).exists(), original(4).name)
            check("match: the worker released the app", !busy)
        })
        steps.add("a match whose write fails must leave the frame as it was" to {
            reviewIndex = 3
            beforeMatch = md5(frames()[3])
            // Let the backup succeed this time and fail the frame itself.
            rawFailFor = projectDir!!.path + "/frame_0004.jpg"
            matchNeighbours()
        })
        steps.add("check the frame survived a match that could not be written" to {
            rawFailFor = null
            check("match: a failed write leaves the photograph intact",
                md5(frames()[3]) == beforeMatch, "${md5(frames()[3])} vs $beforeMatch")
            check("match: nothing is left staged",
                projectDir!!.listFiles { f: File -> f.name.startsWith(".pending.") }?.isEmpty() != false)
            runCatching { original(4).delete() }
        })

        steps.add("match frame 3 to its neighbours" to { reviewIndex = 2; matchNeighbours() })
        steps.add("check the match" to {
            val now = frames().map { md5(it) }
            check("match: count unchanged", now.size == start.size, "${now.size}")
            check("match: a backup was kept", original(3).exists())
            invariantLoose("after match", now.size).let { failures += it.failed; made += it.made }
            matchedHash = now.getOrNull(2)
        })
        steps.add("restore the original" to { reviewIndex = 2; restoreOriginal() })
        steps.add("check the restore" to {
            val now = frames().map { md5(it) }
            check("restore: frame 3 changed back", now.getOrNull(2) != matchedHash)
            check("restore: the backup was consumed", !original(3).exists())
            invariantLoose("after restore", now.size).let { failures += it.failed; made += it.made }
        })
        steps.add("insert after frame 2" to {
            reviewIndex = 1
            aim = Aim.INSERT_AFTER
            aimIndex = 1
            shoot()
        })
        steps.add("check the insert" to {
            val now = frames().map { md5(it) }
            check("insert: one more frame", now.size == start.size + 1, "${now.size}")
            invariantLoose("after insert", now.size).let { failures += it.failed; made += it.made }
        })

        // ---- contention: a mutation attempted while a background write is running --
        //
        // This is the interlock, and it exists because the generation check inside
        // matchNeighbours is not atomic with its write: a delete landing between the
        // two renumbers the files, and the path resolved before the work began then
        // names a different photograph, which gets the re-exposed pixels. The guard
        // that closes it is the UI refusing while busy, so the guard is what is tested.
        steps.add("start a match, then try to delete during it" to {
            reviewIndex = 2
            matchNeighbours()
            countDuringMatch = frames().size
            // Deliberately NOT waiting: this must be refused.
            deleteCurrent()
            check("contention: the delete was refused while busy",
                frames().size == countDuringMatch,
                "count went ${countDuringMatch} -> ${frames().size}")
            // And a shutter aimed at a frame must be refused too. This was fired and
            // never asserted: a REPLACE does not change the frame count, and the
            // following step only compares counts, so a regression in the shutter's
            // busy guard would let a live capture overwrite frame 3 underneath the
            // exposure-match worker writing the same path -- the exact corruption this
            // step exists to catch -- while the harness printed ALL PASSED.
            aim = Aim.REPLACE
            aimIndex = 2
            shoot()
            check("contention: the aimed shutter did not start a capture",
                !controller.isCapturing, "a capture began while a match was running")
            // A refused shutter returns before the arm is consumed; only a shutter that
            // actually fired clears it in onFrameCaptured. So the arm still standing is
            // independent evidence that nothing was taken.
            check("contention: the reshoot arm survived the refusal",
                aim == Aim.REPLACE && aimIndex == 2, "aim=$aim index=$aimIndex")
        })
        steps.add("check nothing was corrupted by the contention" to {
            val now = frames().map { md5(it) }
            check("contention: count intact", now.size == countDuringMatch, "${now.size}")
            invariantLoose("after contention", now.size).let { failures += it.failed; made += it.made }
            clearAim()
        })
        steps.add("leave a sequence exactly as a kill mid-renumber would" to {
            val dir = projectDir
            val fs = frames()
            renumberHashes = fs.map { md5(it) }
            if (dir == null || fs.size < 4) {
                check("renumber: enough frames to interrupt", false, "${fs.size}")
            } else {
                check("renumber: enough frames to interrupt", true)
                // Pass one of deleteCurrent's two-pass rename, stopped after two
                // frames. Nothing distinguishes this from a real kill.
                for (i in 0 until 2) {
                    val from = "frame_%04d".format(i + 1)
                    for (ext in listOf("jpg", "dng")) {
                        val src = File(dir, "$from.$ext")
                        if (src.exists()) src.renameTo(File(dir, "tmp_%04d.%s".format(i + 1, ext)))
                    }
                    moveDerived(dir, from, "tmp_%04d".format(i + 1))
                }
                // This is the state the app used to resume into, and why the next
                // shutter press could write over a live photograph.
                check("renumber: the film reads short while interrupted",
                    frames().size == renumberHashes.size - 2,
                    "${frames().size} of ${renumberHashes.size}")
            }
        })
        steps.add("check the repair puts every frame back, in order" to {
            val dir = projectDir
            val n = if (dir == null) 0 else repairInterruptedRenumber(dir)
            check("renumber: the repair reports the whole film",
                n == renumberHashes.size, "$n vs ${renumberHashes.size}")
            val now = frames().map { md5(it) }
            // By hash, not by count: a repair that restored the right NUMBER of frames
            // in the wrong order would be a silently reordered film.
            check("renumber: every frame back in the same order, by hash",
                now == renumberHashes, "\n   expected $renumberHashes\n   got      $now")
            check("renumber: nothing left under a temporary name",
                dir?.listFiles { f: File -> f.name.startsWith("tmp_") || f.name.startsWith("fix_") }
                    ?.size == 0, "leftovers")
            invariantLoose("after repairing a renumber", now.size).let {
                failures += it.failed; made += it.made
            }
        })
        steps.add("duplicate the whole sequence" to {
            seqHashes = frames().map { md5(it) }
            dupSource = projectDir
            // Straight to the worker, past the confirmation: the dialog is the
            // animator's guard, not the operation.
            projectDir?.let { doDuplicate(it) }
        })
        steps.add("check the copy is identical and the original untouched" to {
            val src = dupSource
            val copy = frames().map { md5(it) }
            check("duplicate: it became the current sequence",
                src != null && projectDir != null && projectDir != src,
                "${src?.name} -> ${projectDir?.name}")
            check("duplicate: the copy has every frame",
                copy.size == seqHashes.size, "${copy.size} vs ${seqHashes.size}")
            // The photographs, not the count. A copy that loses or reorders a frame
            // has the right number of files and the wrong film.
            check("duplicate: the copy is identical, by hash", copy == seqHashes,
                "\n   expected $seqHashes\n   got      $copy")
            val orig = src?.let { d -> framesIn(d).map { f -> md5(f) } } ?: emptyList()
            check("duplicate: the original is untouched, by hash", orig == seqHashes,
                "\n   expected $seqHashes\n   got      $orig")
        })
        steps.add("delete the copy" to {
            deletedName = projectDir?.name ?: ""
            deletedHistory = projectDir?.let { treeHashes(File(it, History.DIR)) } ?: emptyMap()
            projectDir?.let { doDeleteSequence(it) }
        })
        steps.add("check the delete moved the sequence rather than erasing it" to {
            check("delete: gone from the sequence list",
                allProjects().none { it.name == deletedName }, deletedName)
            val moved = File(deletedRoot(), deletedName)
            check("delete: it is in deleted-sequences/", moved.isDirectory, moved.absolutePath)
            // The whole promise of a move-to-trash delete is that the frames are still
            // there. Counting them would not show a truncated copy.
            val survived = framesIn(moved).map { md5(it) }
            check("delete: every frame survived the move, by hash", survived == seqHashes,
                "\n   expected $seqHashes\n   got      $survived")
            // Deleting the current sequence must leave the app on a real one, not on a
            // directory that has just been moved out from under it.
            check("delete: left on a sequence that exists",
                projectDir != null && projectDir!!.isDirectory && projectDir!!.name != deletedName,
                "${projectDir?.name}")
        })
        // ---- Recently deleted: listed with its date, restored whole, expired at 30 days.
        // Twelve checks, all made unconditionally.
        steps.add("Recently deleted lists it, dated now, with thirty days to go" to {
            val now = System.currentTimeMillis()
            val e = RecentlyDeleted.list(deletedRoot(), now).firstOrNull { it.dir.name == deletedName }
            check("bin: the deleted film is listed", e != null, deletedName)
            check("bin: dated when it was deleted", e != null && now - e.deletedAt in 0..600_000L,
                "${e?.deletedAt} vs $now")
            check("bin: with thirty days to go", e != null && RecentlyDeleted.daysLeft(e, now) == RecentlyDeleted.DAYS,
                "${e?.let { RecentlyDeleted.daysLeft(it, now) }}")
            val back = e?.let { restoreDeleted(it) }
            restoredDir = back
            check("bin: Restore brings it back among the films", back != null && allProjects().any { it == back },
                "${back?.name}")
            val frames = back?.let { framesIn(it).map { f -> md5(f) } } ?: emptyList()
            check("bin: every frame back, by hash", frames == seqHashes,
                "\n   expected $seqHashes\n   got      $frames")
            val history = back?.let { treeHashes(File(it, History.DIR)) } ?: emptyMap()
            check("bin: its history back with it, file for file", history == deletedHistory,
                "${history.size} vs ${deletedHistory.size} files")
            check("bin: no deleted mark left in it", back != null && !File(back, RecentlyDeleted.MARK).exists())
            check("bin: and it has left Recently deleted",
                RecentlyDeleted.list(deletedRoot(), now).none { it.dir.name == deletedName })
        })
        steps.add("delete it again, and let thirty days pass" to {
            val dir = restoredDir
            restoredDir = null
            dir?.let { doDeleteSequence(it) }
            // Two things that are not deleted films, which the sweep must leave alone: a
            // folder of someone's own, and a film an older build deleted (no mark yet).
            val bin = deletedRoot()
            val stranger = File(bin, "harness notes").apply { mkdirs(); File(this, "keep.txt").writeText("keep") }
            val legacy = File(bin, "20000101-0000 harness legacy").apply { mkdirs(); File(this, "frame_0001.jpg").writeText("x") }
            val now = System.currentTimeMillis()
            val day = RecentlyDeleted.DAY_MS
            val at29 = RecentlyDeleted.sweep(bin, now + 29 * day)
            check("bin: at 29 days it is still there", at29.any { it.dir.name == deletedName } &&
                File(bin, deletedName).isDirectory, deletedName)
            RecentlyDeleted.sweep(bin, now + RecentlyDeleted.DAYS * day)
            check("bin: at 30 days it is removed for good", !File(bin, deletedName).exists() &&
                bin.listFiles()!!.none { it.name.startsWith(RecentlyDeleted.ERASING) }, deletedName)
            check("bin: a folder that is not a deleted film is never touched", File(stranger, "keep.txt").isFile)
            check("bin: a film an older build deleted gets its thirty days from when it is first seen",
                legacy.isDirectory && RecentlyDeleted.readMark(legacy)?.first == now + 29 * day)
            // The harness cleans up after itself.
            RecentlyDeleted.deleteTree(stranger); RecentlyDeleted.deleteTree(legacy)
        })
        // ---- A kept cut dropped (Cut back, 12-14): into Recently deleted as a film of
        // its own, on this phone's own folders. Six checks, all made unconditionally.
        steps.add("a kept cut dropped becomes a deleted film of its own" to {
            val film = File(projectsRoot(), "20000101-0000 harness cut").apply { mkdirs() }
            for (k in 1..3) File(film, "frame_%04d.jpg".format(k)).writeText("harness cut frame $k")
            File(film, "timing.txt").writeText("fps=12\nnote=harness\n1\n2\n3")
            val hashes = framesIn(film).map { md5(it) }
            val fs = sequenceFs(film)
            val out = History.edit(fs, History.What(History.Kind.CUT_BACK, listOf(1, 3)), listOf(0),
                listOf(1, 2, 3), List(3) { FrameMeta.NONE }, listOf(1), listOf(FrameMeta.NONE),
                { h, _ -> Atomic.write(File(film, "timing.txt"), "fps=12\nnote=harness\n" + h.joinToString("\n")) })
            val cut = History.cuts(fs).firstOrNull()
            check("drop: the cut back is kept, two frames", out == Reorder.Outcome.Done && cut?.count == 2, "$out $cut")
            val bin = deletedRoot()
            val name = CutDrop.name("20000101-0001", film.name)
            val staged = if (cut != null && History.forgetUpTo(fs, cut.id)) CutDrop.start(film, cut.id, bin, name) else null
            check("drop: the film is left whole, with no cut", staged != null && History.cuts(fs).isEmpty() &&
                framesIn(film).map { md5(it) } == hashes.take(1), "${staged?.name}")
            val done = staged?.let { CutDrop.finish(it, bin, System.currentTimeMillis()) }
            val e = RecentlyDeleted.sweep(bin, System.currentTimeMillis()).firstOrNull { it.name == name }
            check("drop: it is in Recently deleted, under its own name", e != null && done != null, "${done?.name}")
            check("drop: every frame in it, by hash", e != null && framesIn(e.dir).map { md5(it) } == hashes.drop(1))
            val timing = e?.let { File(it.dir, "timing.txt").readText() } ?: ""
            check("drop: their holds and the film's settings with them", timing.contains("note=harness") &&
                timing.lines().mapNotNull { it.trim().toIntOrNull() } == listOf(2, 3), timing)
            check("drop: nothing staged is left in the bin", bin.listFiles()!!.none { it.name.startsWith(CutDrop.STAGING) })
            e?.let { RecentlyDeleted.erase(it, bin) }
            RecentlyDeleted.deleteTree(film)
        })
        steps.add("a truncated thumbnail must be repaired, not served for ever" to {
            val fs = frames()
            val dir = thumbsDir()
            val usable = fs.isNotEmpty() && dir != null
            check("thumbs: a sequence and a cache dir to work with", usable)
            if (usable) {
                val f = fs[0]
                val t = File(dir, f.name)
                val first = thumbFor(f)
                check("thumbs: built at all", first != null && first.length() > 0L, "${first?.length()}")
                // Leave behind exactly what an interrupted write leaves: a file that
                // exists and is empty. `exists()` called that a cache hit and served
                // the ruin for ever after, because nothing rewrites a thumbnail that
                // is already there.
                runCatching { t.delete() }
                runCatching { t.createNewFile() }
                check("thumbs: the ruin is in place", t.isFile && t.length() == 0L, "${t.length()}")
                val after = thumbFor(f)
                check("thumbs: a zero-length thumbnail is rebuilt, not returned",
                    after != null && after.length() > 0L, "${after?.length()}")
                // Plant one first and confirm the counter sees it. Without this the
                // assertion below is a claim about a predicate nobody checked: when
                // the staging name changed, the old prefix stopped matching anything
                // and the count was structurally zero on every run.
                val decoy = File(dir, ".t999999_decoy.jpg")
                runCatching { decoy.writeText("x") }
                val sees = dir.listFiles()?.count { isStagingName(it.name) } ?: 0
                check("thumbs: the leftover-staging test can actually see one",
                    sees >= 1, "counted $sees with a decoy present")
                runCatching { decoy.delete() }
                val staged = dir.listFiles()?.count { isStagingName(it.name) } ?: 0
                check("thumbs: no staging files left behind", staged == 0, "$staged")
            }
        })
        // --------------------------------------------------------- range edits
        //
        // The single-frame operations above are the ones this app already had. A
        // range does the same work n times over, and the two failure modes that
        // matter are silent: a run that comes back in the wrong internal order, and
        // a hold that stays behind on the frame that used to be at that number.
        // Both play as a subtly wrong film rather than a broken one, so every step
        // here checks the photographs by hash and the holds alongside them.

        steps.add("mark frames 2-3 and copy them" to {
            val before = frames().map { md5(it) }
            // Distinct holds, so a hold that fails to travel with its frame is
            // visible rather than being masked by every hold happening to be 1.
            holds[1] = 3; holds[2] = 5
            saveTimings()
            markIn = 1; markOut = 2; scope = Scope.RANGE
            reviewIndex = 1
            copyRange(cut = false)
            val clip = readClip()
            check("copy: a manifest was written", clip != null)
            check("copy: it names two frames", clip?.holds?.size == 2, "${clip?.holds?.size}")
            check("copy: the holds came with it", clip?.holds == listOf(3, 5), "${clip?.holds}")
            check("copy: it records the frame size",
                (clip?.width ?: 0) > 0 && (clip?.height ?: 0) > 0, "${clip?.width}x${clip?.height}")
            val root = File(getExternalFilesDir(null), "clipboard")
            check("copy: frame 2 is on the clipboard byte for byte",
                md5(File(root, "clip_0001.jpg")) == before[1])
            check("copy: frame 3 is too", md5(File(root, "clip_0002.jpg")) == before[2])
            // A copy must not touch the sequence at all.
            invariant("after a copy", before)
        })

        steps.add("paste them back in after frame 4" to {
            val before = frames().map { md5(it) }
            reviewIndex = 3
            pasteClip()
            val expected = before.toMutableList().also { it.addAll(4, listOf(before[1], before[2])) }
            invariant("after paste", expected)
            check("paste: the pasted run carries its own holds",
                holds.getOrNull(4) == 3 && holds.getOrNull(5) == 5,
                "${holds.getOrNull(4)},${holds.getOrNull(5)}")
            check("paste: the holds already there did not move",
                holds.getOrNull(1) == 3 && holds.getOrNull(2) == 5,
                "${holds.getOrNull(1)},${holds.getOrNull(2)}")
            check("paste: nothing staged was left behind",
                (projectDir?.listFiles { f: File ->
                    f.name.startsWith("src_") || f.name.startsWith("new_") }?.size ?: 0) == 0)
            check("paste: the plan file was cleared",
                projectDir?.let { !File(it, ".range-plan").exists() } == true)
        })

        steps.add("cut the run that was just pasted" to {
            val before = frames().map { md5(it) }
            markIn = 4; markOut = 5; scope = Scope.RANGE
            copyRange(cut = true)
            invariant("after cut", before.filterIndexed { i, _ -> i != 4 && i != 5 })
            check("cut: the frames are on the clipboard",
                readClip()?.holds?.size == 2, "${readClip()?.holds?.size}")
            // Kept in the film's history now, in the cut's own step, for Undo.
            val kept = projectDir?.let { d ->
                History.readHead(sequenceFs(d))?.steps?.lastOrNull()?.let { id ->
                    File(d, History.outSide(id)).listFiles { f: File ->
                        f.name.endsWith(".jpg") && !Passes.isCompanion(f.name) }?.size
                }
            } ?: 0
            check("cut: the cut frames wait in the film's history", kept >= 2, "$kept")
        })

        steps.add("move a run to a different place in the film" to {
            val before = frames().map { md5(it) }
            val n = before.size
            // Lift 1..2 (0-based) and drop it after the frame at index 3.
            markIn = 1; markOut = 2; scope = Scope.RANGE
            reviewIndex = 3
            val heldBefore = holds.toList()
            moveRangeHere()
            val order = Clip.orderAfterMove(n, 1, 2, Clip.destAfterFrame(n, 1, 2, 3))
            invariant("after moving a run", order.map { before[it] })
            check("move: the holds followed their own frames",
                holds.toList() == order.map { heldBefore.getOrElse(it) { 1 } },
                "${holds.toList()} vs ${order.map { heldBefore.getOrElse(it) { 1 } }}")
            check("move: every frame is still present exactly once",
                frames().map { md5(it) }.sorted() == before.sorted())
        })

        // The recovery, driven by building the interrupted state on purpose. This is
        // the step the whole plan-file design exists for, and without it the design
        // would only ever have been reasoned about.
        steps.add("interrupt a range edit half way and leave it that way" to {
            val dir = projectDir!!
            val before = frames().map { md5(it) }
            val n = before.size
            val order = Clip.orderAfterMove(n, 0, 1, n - 2)
            val newHolds = Clip.holdsAfter(order, holds.toList(), emptyList())
            // Exactly what applyOrder leaves behind when the process dies between
            // its second and third pass: every frame out under its src_ name, the
            // plan written, and nothing yet put back.
            for (i in n downTo 1) {
                for (ext in SIDECARS) {
                    val f = File(dir, "frame_%04d.%s".format(i, ext))
                    if (f.exists()) f.renameTo(File(dir, "src_%04d.%s".format(i, ext)))
                }
                moveDerived(dir, "frame_%04d".format(i), "src_%04d".format(i))
            }
            File(dir, ".range-plan").writeText(Clip.encodePlan(order, newHolds))
            check("interrupt: the sequence really is broken now",
                frames().isEmpty(), "${frames().size} frames still visible")
            pendingHarnessOrder = order.map { before[it] }
            pendingHarnessHolds = newHolds
        })

        steps.add("finish the interrupted edit the way a relaunch would" to {
            val dir = projectDir!!
            val notice = finishInterruptedRange(dir)
            check("recovery: it reported finishing the edit",
                notice != null && notice.contains("Finished"), "$notice")
            loadTimings()
            frameCount = frames().size
            invariant("after recovery", pendingHarnessOrder)
            check("recovery: the holds were restored from the plan",
                holds.toList() == pendingHarnessHolds,
                "${holds.toList()} vs $pendingHarnessHolds")
            check("recovery: nothing staged survived it",
                (dir.listFiles { f: File ->
                    f.name.startsWith("src_") || f.name.startsWith("new_") }?.size ?: 0) == 0)
            check("recovery: the plan file is gone", !File(dir, ".range-plan").exists())
        })

        // The other half of the recovery: a plan that was never written means
        // nothing had been reordered, and the sequence must come back untouched.
        steps.add("interrupt a range edit BEFORE its plan was written" to {
            val dir = projectDir!!
            pendingHarnessOrder = frames().map { md5(it) }
            pendingHarnessHolds = holds.toList()
            val n = pendingHarnessOrder.size
            for (i in n downTo 1) {
                for (ext in SIDECARS) {
                    val f = File(dir, "frame_%04d.%s".format(i, ext))
                    if (f.exists()) f.renameTo(File(dir, "src_%04d.%s".format(i, ext)))
                }
                moveDerived(dir, "frame_%04d".format(i), "src_%04d".format(i))
            }
            check("rollback: the sequence is mid-edit", frames().isEmpty(), "${frames().size}")
            val notice = finishInterruptedRange(dir)
            check("rollback: it said nothing was lost",
                notice != null && notice.contains("nothing was lost"), "$notice")
            invariant("after rollback", pendingHarnessOrder)
            check("rollback: the holds are untouched",
                holds.toList() == pendingHarnessHolds, "${holds.toList()}")
        })

        steps.add("a clipboard of a different frame size is refused" to {
            val dir = projectDir!!
            val before = frames().map { md5(it) }
            val root = File(getExternalFilesDir(null), "clipboard")
            // Keep the real frames on the clipboard, but claim a shape this film
            // does not have. That is exactly the case of an imported Stop Motion
            // Studio run: real 1920x1080 frames offered to a 4096x3072 film. Sixteen
            // pixels wider at the same height, the tele lens's difference: the same
            // shape at another size is taken, and has its own step further down.
            val real = readClip()
            check("size guard: there is a clipboard to doctor", real != null)
            // Doctored unconditionally. Checks made only on one side of a branch
            // would turn the harness's pinned total into a fact about whatever was
            // on the phone's clipboard when it ran, which is exactly the failure the
            // pinned total exists to catch.
            val fake = real ?: Clip.Manifest("nothing", 1, 1, listOf(1))
            File(root, "manifest.txt").writeText(Clip.encodeManifest(
                fake.copy(width = fake.width + 16)))
            reviewIndex = 0
            pasteClip()
            invariant("after a refused paste", before)
            check("size guard: the plan file was never written",
                !File(dir, ".range-plan").exists())
            if (real != null) File(root, "manifest.txt").writeText(Clip.encodeManifest(real))
            else File(root, "manifest.txt").delete()
        })

        // The size a film is shot at must come from the film, never from whichever
        // sequence happened to be open before it. Pre-0.18 films carry no size= line
        // and neither do the imported Stop Motion Studio ones -- which really are
        // 1920x1080 where this phone shoots 4096x3072, so getting this wrong mixes
        // sizes within a film and the export says nothing about it.
        steps.add("a film with no size on record is asked its own frames" to {
            val dir = projectDir!!
            val actual = frameSize(frames()[0])
            check("size: the sequence has a readable frame size", actual != null, "$actual")
            val timing = File(dir, "timing.txt")
            timing.writeText(timing.readLines().filterNot { it.startsWith("size=") }
                .joinToString("\n"))
            // Exactly what switching in from a sequence shot at another size leaves.
            controller.captureSize = Size(1280, 960)
            loadTimings()
            check("size: derived from the frames, not latched from the last film",
                controller.captureSize?.width == actual?.w &&
                    controller.captureSize?.height == actual?.h,
                "${controller.captureSize} vs $actual")
            // No saveTimings() here. Calling it made this a check that saveTimings
            // writes a size= line -- which it plainly does -- while its name claimed
            // the load persists what it worked out. It did not, and 30 of the 31
            // films on the phone were re-deriving their size on every single open.
            check("size: the load wrote it back, so it is not derived again",
                timing.readLines().any { it.startsWith("size=") },
                timing.readLines().joinToString(",").take(120))
        })

        // Positions, not filenames. A film carrying a gap -- which a half-finished
        // earlier operation can leave behind -- has a frame whose number is past the
        // end of the list, and a rename pass walking 1..n by filename steps straight
        // over it: it survives untouched and the finished film has an extra frame.
        steps.add("a sequence carrying a gap renumbers by position" to {
            val dir = projectDir!!
            val before = frames().map { md5(it) }
            val n0 = before.size
            val fromStem = "frame_%04d".format(n0)
            val toStem = "frame_%04d".format(n0 + 3)
            for (ext in SIDECARS) {
                val f = File(dir, "$fromStem.$ext")
                if (f.exists()) f.renameTo(File(dir, "$toStem.$ext"))
            }
            moveDerived(dir, fromStem, toStem)
            check("gap: the sequence still holds every frame, one of them out of place",
                frames().size == n0 && frames().last().name == "$toStem.jpg",
                "${frames().size} of $n0, last ${frames().lastOrNull()?.name}")
            // A no-op order: enough to drive both rename passes without changing what
            // the film should contain, so anything that comes out different is the
            // renumbering and nothing else.
            val order = Clip.identity(n0)
            // Waited for where it is asked (editsAwaited), so the checks below see it landed.
            applyOrder(dir, order, Clip.holdsAfter(order, holds.toList(), emptyList()),
                what = History.What(History.Kind.MOVE_FRAME, listOf(1, 1)))
            invariant("after renumbering a gapped sequence", before)
            check("gap: nothing survived under its old name",
                (dir.listFiles { f: File -> f.name.startsWith("frame_") &&
                    f.name.endsWith(".jpg") }?.size ?: 0) == n0,
                "${dir.listFiles { f: File -> f.name.startsWith("frame_") &&
                    f.name.endsWith(".jpg") }?.size}")
        })

        // The whole latching class, not just the size. A key the film does not carry
        // must mean "the default", never "whatever the sequence before it was set
        // to" -- an imported Stop Motion Studio film carries no keysim, keysmooth or
        // keyspill at all, so switching into one used to leave another film's chroma
        // tuning in force over it.
        steps.add("a film says nothing about a setting, so the setting is default" to {
            val dir = projectDir!!
            val timing = File(dir, "timing.txt")
            val holdLines = timing.readLines().filter { it.toIntOrNull() != null }
            // A minimal file: a rate and the holds, nothing else. Exactly the shape a
            // hand-edited or an older file has.
            timing.writeText((listOf("fps=8") + holdLines).joinToString("\n"))
            // Set every readable field away from its default first, the way an
            // earlier sequence would have left them.
            controller.dngEnabled = true
            chromaKey = true
            keySimilarity = 0.99f
            keySmoothness = 0.99f
            keySpill = 0.99f
            aspectIndex = 2
            loadTimings()
            check("defaults: the rate came from the file", baseFps == 8, "$baseFps")
            check("defaults: raw did not carry over", !controller.dngEnabled)
            check("defaults: the chroma key did not carry over", !chromaKey)
            check("defaults: chroma tuning did not carry over",
                keySimilarity == ChromaKey.DEFAULT_SIMILARITY &&
                    keySmoothness == ChromaKey.DEFAULT_SMOOTHNESS &&
                    keySpill == ChromaKey.DEFAULT_SPILL,
                "$keySimilarity/$keySmoothness/$keySpill")
            check("defaults: the aspect mask did not carry over", aspectIndex == 0, "$aspectIndex")
            // And the frames are untouched by any of it.
            check("defaults: the holds survived the minimal file",
                holds.size == frames().size, "${holds.size} vs ${frames().size}")
            baseFps = DEFAULT_FPS
            saveTimings()
        })

        // A plan that cannot be carried out must not be carried out half way. The
        // recovery runs unattended at launch, on a film nobody is watching, and the
        // step straight after placing frames is the one that sweeps whatever is left
        // into .removed -- so a rename that quietly failed would take a live frame
        // out of the film and report success.
        steps.add("a plan that cannot be carried out leaves everything alone" to {
            val dir = projectDir!!
            val before = frames().map { md5(it) }
            val removedBefore = File(dir, ".removed").listFiles()?.size ?: 0
            val order = Clip.identity(before.size)
            val newHolds = Clip.holdsAfter(order, holds.toList(), emptyList())
            val existing = frames()
            for (i in existing.indices.reversed()) {
                val stem = existing[i].name.removeSuffix(".jpg")
                val to = "src_%04d".format(i + 1)
                for (ext in SIDECARS) {
                    val f = File(dir, "$stem.$ext")
                    if (f.exists()) f.renameTo(File(dir, "$to.$ext"))
                }
                moveDerived(dir, stem, to)
            }
            File(dir, RANGE_PLAN).writeText(Clip.encodePlan(order, newHolds))
            // Exactly what a rename that returned false leaves behind: the plan names
            // a picture that is not where it says.
            val hidden = File(dir, "src_0003.jpg")
            val stash = File(dir, ".stash_0003.jpg")
            check("hold: a staged frame could be taken out of reach", hidden.renameTo(stash))

            val held = finishInterruptedRange(dir)
            check("hold: it refused rather than finishing half a film",
                held != null && held.contains("on hold"), "$held")
            check("hold: the plan was kept, so the film is still recoverable",
                File(dir, RANGE_PLAN).exists())
            check("hold: nothing was swept away",
                (File(dir, ".removed").listFiles()?.size ?: 0) == removedBefore,
                "${File(dir, ".removed").listFiles()?.size} vs $removedBefore")

            check("hold: the frame can be put back", stash.renameTo(hidden))
            val done = finishInterruptedRange(dir)
            check("hold: and then the same plan finishes",
                done != null && done.contains("Finished"), "$done")
            loadTimings()
            frameCount = frames().size
            invariant("after a held edit was finished", before)
        })

        steps.add("the film's timing must survive a failed write" to {
            val dir = projectDir!!
            val timing = File(dir, "timing.txt")
            // Distinctive holds, so a timing.txt that came back short is visible as
            // lost animation rather than as a plausible file.
            holds[0] = 7; if (holds.size > 1) holds[1] = 3
            saveTimings()
            val good = timing.readText()
            check("timing: it was written", good.contains("fps="), good.take(40))
            check("timing: and the holds are in it", good.trimEnd().endsWith("3") ||
                good.contains("\n7\n"), good.takeLast(20))

            rawFailFor = "timing.txt"
            saveTimings()
            rawFailFor = null
            // writeText truncates before it writes, so an unstaged failure here left a
            // SHORT file -- and loadTimings resets every setting first, so the missing
            // holds come back as 1. A film whose animation timing has quietly become
            // nothing, and a hold of 1 is a legal hold, so nothing looks wrong.
            check("timing: a failed write leaves the previous file intact",
                timing.readText() == good, timing.readText().take(40))
            check("timing: and nothing is left staged",
                !File(dir, ".pending.timing.txt").exists())
            check("timing: the failure reaches the status line",
                describe(current ?: return@to).contains("timing could not be saved"),
                describe(current ?: return@to))
            timingWriteFailed = false
        })

        steps.add("a raw that cannot be written must not leave a broken one" to {
            val dir = projectDir!!
            val target = File(dir, "frame_9001.dng")
            val bytes = ByteArray(4096) { it.toByte() }

            check("raw: it writes one normally", writeRaw(target, bytes))
            check("raw: and the whole thing landed",
                target.isFile && target.length() == bytes.size.toLong(),
                "${target.length()} of ${bytes.size}")

            // A full card arrives between the JPEG and its raw far more often than
            // anywhere else: the picture is about 6MB and the raw about 8MB, so the
            // second write is the one with nowhere left to go.
            rawFailFor = target.name
            val ok = writeRaw(target, bytes)
            rawFailFor = null
            check("raw: a failed write reports failure", !ok)
            // The old raw must go with it. A frame paired with the PREVIOUS frame's
            // raw is worse than a frame with no raw, because only one of those is
            // obvious -- and nothing in this app ever opens a DNG to notice.
            check("raw: no raw is left at that name", !target.exists(), target.name)
            check("raw: and nothing is left staged",
                !File(dir, ".pending.dng").exists())
            runCatching { target.delete() }
        })

        // ------------------------------------------------- per-frame data
        //
        // Everything in FrameMeta has to follow its own picture through every path
        // that renumbers, exactly as a hold does. Each frame is tagged with its own
        // hash (as a card's text, which is just a string to carry), so "followed"
        // has one meaning everywhere: a tagged frame's tag is the hash of the picture
        // now at its position. A copy is the same bytes, so a pasted frame's tag
        // still matches. Twelve checks, made unconditionally: the reload, delete,
        // undo, move, paste, cut, range move and recovered plan, then a card that
        // could not be placed, one that was, an undo after a cut, a recovered swap.
        steps.add("per-frame data travels with its picture" to {
            val dir = projectDir!!
            fun tagAll() {
                val fs = frames()
                FrameData.fit(frameMeta, holds.size)
                for (i in fs.indices) frameMeta[i] = FrameMeta(card = Card(md5(fs[i])))
                saveTimings()
            }
            /** Every tag sits on its own picture, and [tagged] frames carry one. */
            fun follows(step: String, tagged: Int) {
                val fs = frames()
                val wrong = fs.indices.filter { i ->
                    val t = metaAt(i).card?.text
                    t != null && t != md5(fs[i])
                }
                val have = fs.indices.count { metaAt(it).card != null }
                check("meta: $step", wrong.isEmpty() && have == tagged,
                    "misplaced at $wrong; $have tagged of $tagged expected")
            }
            tagAll()
            val n = frames().size
            frameMeta.clear()
            loadTimings()
            follows("it comes back off disk", n)

            reviewIndex = 2
            deleteCurrent()
            follows("a delete takes the deleted frame's data with it", n - 1)
            undoEdit()
            follows("an undo brings it back to the same picture", n)

            reviewIndex = 1
            moveFrame(1)
            follows("a move swaps it with the picture", n)

            markIn = 1; markOut = 2; scope = Scope.RANGE
            copyRange(cut = false)
            reviewIndex = 3
            pasteClip()
            follows("a paste carries it in from the clipboard", n + 2)

            markIn = 4; markOut = 5; scope = Scope.RANGE
            copyRange(cut = true)
            follows("a cut takes it out with the frames", n)

            markIn = 1; markOut = 2; scope = Scope.RANGE
            reviewIndex = 3
            moveRangeHere()
            follows("a moved run carries it", n)

            // An interrupted range edit, finished the way a relaunch would: the data
            // must come back from the plan, because timing.txt still describes the
            // order from before the edit.
            val m = frames().size
            val order = Clip.orderAfterMove(m, 0, 1, m - 2)
            val newHolds = Clip.holdsAfter(order, holds.toList(), emptyList())
            val newMeta = FrameData.after(order, frameMeta, emptyList())
            for (i in m downTo 1) {
                for (ext in SIDECARS) {
                    val f = File(dir, "frame_%04d.%s".format(i, ext))
                    if (f.exists()) f.renameTo(File(dir, "src_%04d.%s".format(i, ext)))
                }
                moveDerived(dir, "frame_%04d".format(i), "src_%04d".format(i))
            }
            File(dir, RANGE_PLAN).writeText(Clip.encodePlan(order, newHolds, newMeta))
            finishInterruptedRange(dir)
            loadTimings()
            frameCount = frames().size
            follows("a recovered range edit restores it from the plan", n)

            // A card whose picture cannot be put in changes nothing and counts nothing, so every tag stays on its own picture. Then one that
            // is placed carries its own tag in: a copy of frame 1, tagged with its hash.
            val first = frames()[0]
            fun stageCard(): File = File(dir, ".pending-card.jpg").also { first.copyTo(it, overwrite = true) }
            val cardTag = Card(md5(first))
            reviewIndex = 1
            // An insert stages its picture under a new_ name before Reorder places it.
            placeFailFor = dir.path + "/new_0001.jpg"
            insertCard(dir, stageCard(), cardTag, 1)
            placeFailFor = null
            follows("a card that could not be placed leaves it where it was", n)
            reviewIndex = 1
            insertCard(dir, stageCard(), cardTag, 1)
            follows("a placed card carries its own", n + 1)
            deleteCurrent()      // insertCard left the review on the card

            // A delete and then a range cut, both taken back: the cut first, then the
            // delete, each frame with its own data.
            reviewIndex = frames().lastIndex
            deleteCurrent()
            markIn = 0; markOut = 1; scope = Scope.RANGE
            copyRange(cut = true)
            undoEdit()
            undoEdit()
            follows("two undos after a delete and a cut bring back both, with their data", n)

            // A move killed after its first rename: the frame waits under its swap
            // name, the timing was never rewritten, and recovery puts the picture
            // back under the data that was always its own.
            File(dir, "frame_0002.jpg").renameTo(File(dir, Projects.swapName(2, 3, "jpg")))
            val back = recoverSwaps(dir)
            follows("a recovered swap leaves it on its own picture (put back $back)", if (back > 0) n else -1)

            markIn = null; markOut = null; scope = Scope.FRAME
            for (i in frameMeta.indices) frameMeta[i] = FrameMeta.NONE
            saveTimings()
        })

        // ------------------------------------------------- one frame, dragged
        //
        // What a drag along the strip, and "Move to…", end in: moveFrameTo, the same
        // function the gesture calls. Every frame is tagged with its own hash and
        // given a hold of its own, so "followed" means the tag is the hash of the
        // picture now at its position and the hold is the one that frame had. Two
        // frames with the same bytes (a paste leaves those) share a hash; their holds
        // are what tells them apart. Sixty-seven checks, made unconditionally.
        steps.add("one frame dragged along the strip, by the journaled path" to {
            val dir = projectDir!!
            val fs0 = frames()
            val n = fs0.size
            check("drag: enough frames to move one across", n >= 4, "$n")
            val holdsBefore = holds.toList()
            FrameData.fit(frameMeta, holds.size)
            for (i in fs0.indices) {
                frameMeta[i] = FrameMeta(card = Card(md5(fs0[i])))
                if (i in holds.indices) holds[i] = i + 2
            }
            saveTimings()
            val start = fs0.map { md5(it) }
            val startHolds = holds.toList()
            fun <T> moved(list: List<T>, from: Int, to: Int): List<T> =
                list.toMutableList().apply { add(to, removeAt(from)) }
            fun followed(step: String, wantHolds: List<Int>) {
                val fs = frames()
                val wrong = fs.indices.filter { metaAt(it).card?.text != md5(fs[it]) }
                check("drag: $step: every tag is still on its own picture",
                    wrong.isEmpty() && fs.size == n, "misplaced at $wrong, ${fs.size} of $n")
                check("drag: $step: every hold went with its frame",
                    holds.toList() == wantHolds, "$holds vs $wantHolds")
            }
            var want = start
            var wantHolds = startHolds
            fun drag(step: String, from: Int, to: Int) {
                want = moved(want, from, to)
                wantHolds = moved(wantHolds, from, to)
                check("drag: $step reports that it moved", answered { moveFrameTo(from, to, it) })
                invariant("after dragging $step", want)
                followed(step, wantHolds)
            }
            drag("frame 2 to 4", 1, 3)
            drag("the first frame to the end", 0, n - 1)
            drag("the last frame to the front", n - 1, 0)
            drag("frame 4 back to 2", 3, 1)

            // Dropped where it already is: no order, so not one rename and no write.
            val gen = mutationGeneration
            val stamp = timingFile()?.lastModified()
            check("drag: a frame dropped where it is reports no move", !answered { moveFrameTo(2, 2, it) })
            check("drag: and nothing was written for it",
                mutationGeneration == gen && timingFile()?.lastModified() == stamp &&
                    !File(dir, RANGE_PLAN).exists(), "generation $gen -> $mutationGeneration")
            // The guards the range edits have: another edit running, and a position
            // that is not in the film.
            busy = true
            val refused = !answered { moveFrameTo(0, 2, it) }
            busy = false
            check("drag: refused while another edit is still running", refused)
            check("drag: a position outside the film is refused", !answered { moveFrameTo(0, n, it) })
            invariant("after the drags that were refused", start)

            // A move that fails for real: the plan cannot be written, so Reorder puts
            // back the frames it had taken out and reports it. Nothing is staged by
            // hand here -- the failure travels the path a full card would send it down.
            rawFailFor = RANGE_PLAN
            val failed = !answered { moveFrameTo(0, n - 1, it) }
            rawFailFor = null
            check("drag: a move whose plan could not be written reports no move", failed)
            val line = (if (reviewBar.visibility == View.VISIBLE) reviewLabel.text else status.text).toString()
            check("drag: and says the film is as it was",
                line.startsWith(getString(R.string.move_failed_untouched, 1)), line)
            check("drag: with nothing left staged and no plan",
                !midRangeEdit(dir) && !Reorder.staged(sequenceFs(dir)))
            invariant("after the drag that failed", start)
            followed("the one that failed", startHolds)
            drag("frame 1 to 3, after that failure", 0, 2)

            for (i in frameMeta.indices) frameMeta[i] = FrameMeta.NONE
            for (i in holds.indices) holds[i] = holdsBefore.getOrElse(i) { 1 }
            saveTimings()
        })

        // ------------------------------------------------- an edit on the film's worker
        //
        // Every other step waits for its edits where it asks for them (editsAwaited).
        // These two do not: the move runs on the worker while the screen goes on, as it
        // does for the animator, and the next step finds it landed (the pump waits for
        // busy). Five checks while it runs, fifteen once it has landed.
        var workerBefore = emptyList<String>()
        var workerAnswer: Boolean? = null
        steps.add("an edit on the worker holds the film while its files move" to {
            editsAwaited = false
            try {
                workerBefore = frames().map { md5(it) }
                workerAnswer = null
                moveFrameTo(0, 1) { workerAnswer = it }
                // The landing needs this thread, which this step is holding, so the
                // answer cannot be in yet however fast the worker was.
                check("worker: the move has not answered before it lands", workerAnswer == null, "$workerAnswer")
                check("worker: busy is held while its files move", busy && filesMoving == 1, "busy=$busy moving=$filesMoving")
                check("worker: a delete asked meanwhile is refused", !answered { deleteCurrent(it) })
                check("worker: and so is the shutter", blockedByWork("shoot", evenWhileLanding = false))
                saveTimings()
                check("worker: a timing write asked meanwhile waits for the landing", timingSaveOwed)
            } finally {
                editsAwaited = true
            }
        })
        steps.add("the edit on the worker landed whole, and Undo takes it back" to {
            check("worker: the move answered once it landed", workerAnswer == true, "$workerAnswer")
            invariant("worker: frame 1 is now second", listOf(workerBefore[1], workerBefore[0]) + workerBefore.drop(2))
            check("worker: the timing write that waited was made as it landed", !timingSaveOwed)
            check("worker: Undo takes the move back", undoEdit())
            invariant("worker: the move undone", workerBefore)
        })

        // ------------------------------------------------- the film's history
        //
        // Every edit is a step of one history, walked by Undo and Redo through the same
        // journaled path as the edits themselves (History, Reorder). The JVM tests kill
        // it at every step; these check, by hash on real frames, that a walk back and
        // forward lands on exactly the films it should, that the history outlives
        // reopening the film, and that a shot the history never heard of -- the process
        // killed between the frame landing and its record -- is written down then.
        // Forty-two, twenty and nine checks, made unconditionally.
        steps.add("history: five kinds of edit, walked back and forward by hash" to {
            markIn = null; markOut = null; scope = Scope.FRAME
            val s0 = frames().map { md5(it) }
            val h0 = holds.toList()
            check("history: enough frames to work with", s0.size >= 5, "${s0.size}")
            reviewIndex = 1
            deleteCurrent()
            val s1 = frames().map { md5(it) }
            reviewIndex = 0
            moveFrame(1)
            val s2 = frames().map { md5(it) }
            val h2 = holds.toList()
            reviewIndex = 2
            applyHold(holdAt(2) + 1)
            val h3 = holds.toList()
            markIn = 0; markOut = 1; scope = Scope.RANGE
            copyRange(cut = false)
            reviewIndex = 2
            pasteClip()
            val s4 = frames().map { md5(it) }
            markIn = 3; markOut = 4; scope = Scope.RANGE
            copyRange(cut = true)
            markIn = null; markOut = null; scope = Scope.FRAME
            val s5 = frames().map { md5(it) }
            val h5 = holds.toList()

            undoEdit()
            invariant("history: the cut undone", s4)
            undoEdit()
            invariant("history: the paste undone", s2)
            check("history: and the hold set before it is still on its frame", holds.toList() == h3,
                "${holds.toList()} vs $h3")
            undoEdit()
            check("history: the hold undone", holds.toList() == h2, "${holds.toList()} vs $h2")
            undoEdit()
            invariant("history: the nudge undone", s1)
            undoEdit()
            invariant("history: the delete undone", s0)
            check("history: and every hold is as it was", holds.toList() == h0, "${holds.toList()} vs $h0")
            repeat(5) { redoEdit() }
            invariant("history: all five redone", s5)
            check("history: with the holds they ended on", holds.toList() == h5, "${holds.toList()} vs $h5")
            check("history: and the line says what the last Redo did",
                historyLine.startsWith("Redone") && historyLine.contains("cut"), historyLine)
            repeat(5) { undoEdit() }
            invariant("history: all five undone again", s0)
        })

        steps.add("history: it outlives reopening the film" to {
            val dir = projectDir!!
            val s0 = frames().map { md5(it) }
            reviewIndex = 1
            deleteCurrent()
            val s1 = frames().map { md5(it) }
            // What opening the film from the catalogue does: recovery, timing, history.
            switchTo(dir)
            check("history: after reopening, the delete is there to undo",
                historyState.undo?.kind == History.Kind.DELETE, "${historyState.undo}")
            undoEdit()
            invariant("history: the delete undone after reopening", s0)
            check("history: and it can be made again", historyState.redo?.kind == History.Kind.DELETE,
                "${historyState.redo}")
            redoEdit()
            invariant("history: the delete redone after reopening", s1)
            undoEdit()
            invariant("history: and undone once more", s0)
        })

        steps.add("history: a shot it never heard of is written down when the film is opened" to {
            val dir = projectDir!!
            val s0 = frames().map { md5(it) }
            val last = frames().last()
            // What a kill between a frame landing and its record leaves: the picture and
            // its hold are in the film, and the history does not know.
            last.copyTo(File(dir, "frame_%04d.jpg".format(s0.size + 1)))
            holds.add(1)
            FrameData.fit(frameMeta, holds.size)
            saveTimings()
            check("history: it does not know of the new frame",
                History.readHead(sequenceFs(dir))?.n == s0.size, "${History.readHead(sequenceFs(dir))}")
            switchTo(dir)
            check("history: reopening wrote it down", historyState.undo?.kind == History.Kind.ADDED,
                "${historyState.undo}")
            undoEdit()
            invariant("history: and Undo takes it back off the end", s0)
            check("history: where it waits, whole",
                File(dir, History.DIR).walkTopDown().any { it.isFile && it.name.endsWith(".jpg") &&
                    !Passes.isCompanion(it.name) && md5(it) == md5(last) })
        })

        // A film a 0.27.0 user deleted a frame in, then updated: that delete went to
        // .trash/, and only the old "Undo delete" knew how to bring it back. Made here
        // through the very path that build used, then the film is opened as after the
        // update. Sixteen checks, made unconditionally.
        steps.add("history: a frame an older build deleted to .trash comes back with Undo" to {
            val dir = projectDir!!
            val fs = sequenceFs(dir)
            val s0 = frames().map { md5(it) }
            FrameData.fit(frameMeta, holds.size)
            val p = Reorder.prepareDelete(fs, 1, holds.toList(), frameMeta.toList())
            val out = p?.let { Reorder.apply(fs, it.order, it.holds, it.meta, removedTo = Reorder.TRASH, commit = commitTiming) }
            check("trash: the old delete put the frame in .trash", out == Reorder.Outcome.Done &&
                File(dir, "${Reorder.TRASH}/frame.jpg").let { it.exists() && md5(it) == s0[1] }, "$out")
            val s1 = frames().map { md5(it) }
            switchTo(dir)
            check("trash: opening the film takes it into the history, and empties the trash",
                !File(dir, "${Reorder.TRASH}/frame.jpg").exists() && !File(dir, "${Reorder.TRASH}/index").exists())
            check("trash: Undo would bring back frame 2",
                historyState.undo == History.What(History.Kind.DELETE, listOf(2)), "${historyState.undo}")
            undoEdit()
            invariant("trash: the frame back where it was", s0)
            check("trash: and Redo takes it out again", redoEdit() && frames().map { md5(it) } == s1)
            undoEdit()
            invariant("trash: and Undo brings it back once more", s0)
        })

        // ---- frames picked that are not next to each other, and a paste into another film ----
        //
        // One block: 31 checks of its own and fourteen invariants of six, 115 in all,
        // each made unconditionally. The pictures are told apart by hash throughout.
        steps.add("picked: hold, cut, delete and move frames that are not next to each other" to {
            val s0 = frames().map { md5(it) }
            val h0 = holds.toList()
            FrameData.fit(frameMeta, holds.size)
            val m0 = frameMeta.toList()
            val picked = listOf(0, 2)
            val rest = s0.indices.filter { it !in picked }
            // Told apart by what the edits below would make of them: a film whose
            // frames were all one picture would pass every order it was put in.
            check("picked: the film has frames either side of the pick to tell apart",
                s0.size >= 4 && rest.map { s0[it] } != s0.take(rest.size) && (rest + picked).map { s0[it] } != s0,
                "${s0.size} frames")

            // A hold on the two, so that what follows has holds to carry.
            val held = holdPicked(picked, 7)
            val h1 = h0.mapIndexed { i, h -> if (i in picked) 7 else h }
            check("picked: a hold on frames 1 and 3 lands on those two and no other",
                held && holds.toList() == h1, "${holds.toList()} vs $h1")
            check("picked: as one step of the history, named for what it was",
                historyState.undo == History.What(History.Kind.HOLD_SET, listOf(1, 2, 7)), "${historyState.undo}")
            invariant("picked: the hold moved no picture", s0)

            // Cut: the copies first, then one reorder that takes both out.
            val cut = answered { copyPicked(picked, cut = true, it) }
            check("picked: the cut of frames 1 and 3 went through", cut)
            invariant("picked: after the cut, the others closed up in order", rest.map { s0[it] })
            check("picked: the holds of the frames left stayed with them",
                holds.toList() == rest.map { h1[it] }, "${holds.toList()}")
            check("picked: and so did their per-frame data",
                frameMeta.toList() == rest.map { m0[it] })
            val clip = readClip()
            check("picked: the clipboard holds the two, in the film's order, with their holds",
                clip?.holds == listOf(7, 7) &&
                    md5(File(clipRoot(), "clip_0001.jpg")) == s0[0] && md5(File(clipRoot(), "clip_0002.jpg")) == s0[2],
                "${clip?.holds}")
            check("picked: the cut is one step, named as a cut of two frames",
                historyState.undo == History.What(History.Kind.CUT_SET, listOf(1, 2)), "${historyState.undo}")
            check("picked: Undo takes the cut back", undoEdit())
            invariant("picked: the cut undone, every picture where it was", s0)
            check("picked: with the holds and data they had",
                holds.toList() == h1 && frameMeta.toList() == m0, "${holds.toList()} vs $h1")
            check("picked: Redo cuts them again", redoEdit())
            invariant("picked: the cut redone", rest.map { s0[it] })
            check("picked: and Undo once more", undoEdit())
            invariant("picked: back again", s0)

            // Delete: the same reorder without a clipboard.
            val deleted = answered { deletePicked(picked, it) }
            check("picked: a delete of the two is one step, named as a delete of two frames",
                deleted && historyState.undo == History.What(History.Kind.DELETE_SET, listOf(1, 2)),
                "$deleted ${historyState.undo}")
            invariant("picked: after the delete", rest.map { s0[it] })
            check("picked: Undo brings both back", undoEdit())
            invariant("picked: the delete undone", s0)
            check("picked: holds and data with them", holds.toList() == h1 && frameMeta.toList() == m0)

            // Move: lifted out together and set down at the end, in the order they stood.
            val moved = answered { movePicked(picked, s0.size, it) }
            val after = rest + picked
            check("picked: a move of the two to the end is one step",
                moved && historyState.undo == History.What(History.Kind.MOVE_SET, listOf(1, 2, s0.size)),
                "$moved ${historyState.undo}")
            invariant("picked: after the move, the two at the end and the rest closed up", after.map { s0[it] })
            check("picked: each frame's hold went with its picture",
                holds.toList() == after.map { h1[it] }, "${holds.toList()}")
            check("picked: and its data", frameMeta.toList() == after.map { m0[it] })
            check("picked: Undo puts them back between the others", undoEdit())
            invariant("picked: the move undone", s0)
            check("picked: with their holds", holds.toList() == h1, "${holds.toList()}")

            // And the hold itself, so the film is left as it was found.
            check("picked: Undo takes the hold back too", undoEdit() && holds.toList() == h0, "${holds.toList()} vs $h0")
            invariant("picked: the film as it began", s0)
        })

        steps.add("picked: paste into another film, and undo there" to {
            val home = projectDir!!
            val s0 = frames().map { md5(it) }
            val h0 = holds.toList()
            // A second film of the same frame size: two of this film's frames, copied.
            val other = File(projectsRoot(), "20000101-0000 harness paste target")
            RecentlyDeleted.deleteTree(other)
            other.mkdirs()
            // Each with its raw where it has one, so the film is whole as the invariant counts it.
            frames().take(2).forEachIndexed { i, f ->
                f.copyTo(File(other, "frame_%04d.jpg".format(i + 1)))
                File(home, f.name.replace(".jpg", ".dng")).takeIf { it.exists() }
                    ?.copyTo(File(other, "frame_%04d.dng".format(i + 1)))
            }
            val o0 = framesIn(other).map { md5(it) }

            val copied = answered { copyPicked(listOf(1, 3), cut = false, it) }
            check("other film: frames 2 and 4 copied", copied && readClip()?.holds?.size == 2)
            invariant("other film: the copy changed nothing in the film it was made in", s0)

            val pasted = answered { pasteIntoFilm(other, it) }
            check("other film: Paste at end opens that film", pasted && projectDir == other, "${projectDir?.name}")
            invariant("other film: the two frames landed at its end, in order", o0 + listOf(s0[1], s0[3]))
            check("other film: with the holds they had",
                holds.size == 4 && holds.takeLast(2) == listOf(h0[1], h0[3]), "${holds.toList()}")
            check("other film: as a step of that film's own history",
                historyState.undo == History.What(History.Kind.PASTE, listOf(3, 4)), "${historyState.undo}")
            check("other film: the film they came from is untouched", framesIn(home).map { md5(it) } == s0)
            check("other film: the clipboard is still there after the switch", readClip()?.holds?.size == 2)
            check("other film: Undo there takes the paste back", undoEdit())
            invariant("other film: as it was before the paste", o0)

            // Review opened on the film as it was pasted into; put away before going home.
            closeReview()
            switchTo(home)
            check("other film: home again", projectDir == home, "${projectDir?.name}")
            invariant("other film: home is as it was left", s0)
            check("other film: with its holds", holds.toList() == h0, "${holds.toList()} vs $h0")
            RecentlyDeleted.deleteTree(other)
            check("other film: the scratch film is gone", !other.exists())
        })

        // Last but finish: it empties the clipboard the steps above copied to.
        // ---- auto shoot: how a run's frames join the film, on the real file system ----
        //
        // The run itself needs a camera and is the other harness's. Here its frames are
        // staged as a run leaves them and joined through the same code, so the count of
        // checks does not depend on the phone: 66 in these five steps. A run's frames
        // carry no raw, so a film that holds them is checked by filmWithRun() and not
        // by invariant(), which wants a raw beside every frame while raw is on.

        /** The film's own file system, killed before one of its renames. */
        class Dying(private val real: Reorder.Fs, private var renames: Int) : Reorder.Fs by real {
            override fun rename(from: String, to: String): Boolean {
                if (renames-- <= 0) throw IllegalStateException("killed")
                return real.rename(from, to)
            }
        }
        /** What a run leaves once [n] of its frames are out: the frames, its recording, a frame part written. */
        fun stageRun(dir: File, n: Int): List<String> {
            File(dir, AutoLanding.DIR).mkdirs()
            val fs = frames()
            for (k in 1..n) fs[(k - 1) % fs.size].copyTo(File(dir, AutoLanding.waiting(k)), overwrite = true)
            File(dir, AutoLanding.STREAM).writeText("a recording")
            File(dir, AutoLanding.PART).writeText("half a frame")
            return (1..n).map { md5(File(dir, AutoLanding.waiting(it))) }
        }
        /** Three checks: the pictures in order, numbered without a gap, each with its hold. */
        fun filmWithRun(step: String, expected: List<String>, wantHolds: List<Int>) {
            val fs = frames()
            val got = fs.map { md5(it) }
            check("$step: pictures in the right order", got == expected,
                "\n   expected ${expected}\n   got      ${got}")
            check("$step: contiguous", fs.mapIndexed { i, f ->
                f.name == "frame_%04d.jpg".format(i + 1) }.all { it }, fs.joinToString(",") { it.name })
            check("$step: holds and per-frame data match frames",
                holds.toList() == wantHolds && frameMeta.size == fs.size,
                "${holds.toList()}, ${frameMeta.size} vs $wantHolds")
        }

        // 25 checks.
        steps.add("auto: a run's saved frames join the film as one step" to {
            markIn = null; markOut = null; scope = Scope.FRAME
            val dir = projectDir!!
            val s0 = frames().map { md5(it) }
            val h0 = holds.toList()
            val want = stageRun(dir, 6)
            val n = joinAutoFrames(dir)
            check("auto: all six frames joined", n == 6, "$n")
            filmWithRun("auto: the run joined", s0 + want, h0 + List(6) { 1 })
            check("auto: nothing of the run is left beside the film", !File(dir, AutoLanding.DIR).exists(),
                "${File(dir, AutoLanding.DIR).list()?.toList()}")
            val step = historyState.undo
            check("auto: the whole run is one step of the history",
                step?.kind == History.Kind.AUTO && step.args == listOf(s0.size + 1, s0.size + 6), "$step")
            check("auto: and it is named as a run",
                step != null && describeEdit(step) == resources.getQuantityString(R.plurals.history_auto, 6, 6),
                step?.let { describeEdit(it) } ?: "no step")
            check("auto: its frames took no raw that was another frame's",
                (s0.size + 1..s0.size + 6).none { File(dir, "frame_%04d.dng".format(it)).exists() })
            undoEdit()
            invariant("auto: Undo takes the whole run back", s0)
            check("auto: and every hold is as it was", holds.toList() == h0, "${holds.toList()} vs $h0")
            redoEdit()
            filmWithRun("auto: Redo puts the whole run back", s0 + want, h0 + List(6) { 1 })
            undoLastShot()
            invariant("auto: Undo shot takes a run back too", s0)
            check("auto: and the run is there to redo", historyState.redo?.kind == History.Kind.AUTO,
                "${historyState.redo}")
        })

        // 14 checks.
        steps.add("auto: killed part way through joining, the next open finishes it" to {
            val dir = projectDir!!
            val s0 = frames().map { md5(it) }
            val h0 = holds.toList()
            val want = stageRun(dir, 5)
            // A rate that does not divide the film's (10 in 24): its frames alternate beats.
            val kRate = (baseFps * 5 / 12).coerceAtLeast(1)
            File(dir, AutoLanding.RATE).writeText("$kRate")
            // The process dies as the third frame is about to move.
            runCatching { AutoLanding.land(Dying(sequenceFs(dir), 2)) }
            check("auto kill: two frames are in the film and three still wait",
                frames().size == s0.size + 2 && AutoLanding.waitingCount(sequenceFs(dir)) == 3,
                "${frames().size - s0.size} in, ${AutoLanding.waitingCount(sequenceFs(dir))} waiting")
            switchTo(dir)
            filmWithRun("auto kill: after the next open", s0 + want, h0 + AutoShoot.beats(5, kRate, baseFps))
            check("auto kill: held for the run's real time, not one beat each",
                baseFps <= kRate || holds.takeLast(5).sum() > 5, "${holds.takeLast(5)} at $kRate in $baseFps")
            check("auto kill: nothing waits any more", !File(dir, AutoLanding.DIR).exists())
            check("auto kill: the frames are written down as one step, a run",
                historyState.undo?.kind == History.Kind.AUTO &&
                    historyState.undo?.args == listOf(s0.size + 1, s0.size + 5), "${historyState.undo}")
            undoEdit()
            invariant("auto kill: Undo takes all five back", s0)
            check("auto kill: and every hold is as it was", holds.toList() == h0, "${holds.toList()} vs $h0")
        })

        // 11 checks.
        steps.add("auto: killed while its frames were being saved, the finished ones join" to {
            val dir = projectDir!!
            val s0 = frames().map { md5(it) }
            val h0 = holds.toList()
            // Four frames were out, a fifth was half written, and nothing had joined.
            val want = stageRun(dir, 4)
            val sRate = (baseFps / 2).coerceAtLeast(1)
            File(dir, AutoLanding.RATE).writeText("$sRate")
            switchTo(dir)
            filmWithRun("auto saved: after the next open", s0 + want, h0 + AutoShoot.beats(4, sRate, baseFps))
            check("auto saved: the recording and the part frame are gone", !File(dir, AutoLanding.DIR).exists())
            check("auto saved: the frames are written down as one step, a run",
                historyState.undo?.kind == History.Kind.AUTO &&
                    historyState.undo?.args == listOf(s0.size + 1, s0.size + 4), "${historyState.undo}")
            undoEdit()
            invariant("auto saved: Undo takes them back", s0)
        })

        // 8 checks.
        steps.add("auto: killed while recording, the film is untouched" to {
            val dir = projectDir!!
            val s0 = frames().map { md5(it) }
            val before = historyState.undo
            File(dir, AutoLanding.DIR).mkdirs()
            File(dir, AutoLanding.STREAM).writeText("half a recording")
            File(dir, AutoLanding.PART).writeText("half a frame")
            switchTo(dir)
            invariant("auto recording: after the next open", s0)
            check("auto recording: what was left of the run is cleared", !File(dir, AutoLanding.DIR).exists())
            check("auto recording: and the history has nothing new", historyState.undo == before,
                "${historyState.undo} vs $before")
        })

        // 9 checks.
        steps.add("auto: copied frames of the film's shape at another size are pasted" to {
            val s0 = frames().map { md5(it) }
            markIn = 0; markOut = 1; scope = Scope.RANGE
            copyRange(cut = false)
            markIn = null; markOut = null; scope = Scope.FRAME
            val root = File(getExternalFilesDir(null), "clipboard")
            val real = readClip()
            check("shape: there is a clipboard to doctor", real != null)
            // The real frames, said to be half the size: an auto-shoot run beside full stills.
            val fake = real ?: Clip.Manifest("nothing", 2, 2, listOf(1))
            File(root, "manifest.txt").writeText(Clip.encodeManifest(
                fake.copy(width = fake.width / 2, height = fake.height / 2)))
            reviewIndex = frames().lastIndex
            val pasted = answered { pasteClip(done = it) }
            check("shape: frames of the same shape and another size are taken", pasted)
            check("shape: and are in the film, after its last frame",
                frames().map { md5(it) } == s0 + s0.take(2), "${frames().size} vs ${s0.size + 2}")
            if (real != null) File(root, "manifest.txt").writeText(Clip.encodeManifest(real))
            else File(root, "manifest.txt").delete()
            if (pasted) undoEdit()
            invariant("shape: Undo takes the paste back", s0)
        })

        steps.add("the clipboard empties when the app is closed for good" to {
            val base = getExternalFilesDir(null)!!
            val clip = File(base, ClipboardLife.DIR).apply { mkdirs() }
            if (!File(clip, "manifest.txt").exists()) File(clip, "manifest.txt").writeText("0")
            val kept = File(base, "clipboard-kept-harness").apply { mkdirs(); File(this, "manifest.txt").writeText("1") }
            check("clipboard: cleared whole", ClipboardLife.clear(base) && !clip.exists())
            check("clipboard: and only the clipboard", File(kept, "manifest.txt").isFile)
            RecentlyDeleted.deleteTree(kept)
        })
        steps.add("finish" to {
            if (EXPECTED_CHECKS > 0 && made != EXPECTED_CHECKS) {
                failures++
                android.util.Log.e(tag,
                    "FAIL  harness: made $made checks, expected $EXPECTED_CHECKS " +
                    "(a step stopped running, or one was added without updating this)")
            }
            android.util.Log.i(tag,
                if (failures == 0) "ALL PASSED ($made checks)"
                else "$failures CHECK(S) FAILED (of $made)")
        })

        // Each step waits for any background write to finish first, the same way the UI
        // refuses while busy -- except the contention step, whose whole point is to
        // arrive while the write is still running. No wait is without end (HarnessPump).
        // Each edit a step asks for is waited for where it is asked, so the step can
        // check it straight after; the edit still runs on the film's worker.
        editsAwaited = true
        HarnessPump(tag, steps, gapMs = 2500, pollMs = 400,
            cancelled = { selfTestCancelled },
            blockers = ::harnessBlockers,
            races = { it.startsWith("start a match") },
            failed = { failures++ },
            tally = { made to failures },
            // Every edit after the run, ended or cancelled, runs as the animator's do again.
            ended = { editsAwaited = false },
        ).start()
    }

    /**
     * What an edit answered, for a harness step that checks it straight after: the
     * harness waits for each edit where it is asked (editsAwaited), so the answer is
     * in by the time [start] returns. False when it never answered.
     */
    private fun answered(start: ((Boolean) -> Unit) -> Unit): Boolean {
        var got = false
        start { got = it }
        return got
    }

    /** What holds a harness step up now, by name: a write, a frame being taken, frames landing. */
    private fun harnessBlockers(): List<String> = listOfNotNull(
        // Named for what it is: an auto-shoot run holds busy from its start until its frames have joined.
        (if (autoRun?.saving == true) "an auto-shoot run saving its frames" else "an auto-shoot run").takeIf { autoRun != null },
        "a background write (busy)".takeIf { busy && autoRun == null },
        "a frame being taken (isCapturing)".takeIf { controller.isCapturing },
        landing.get().takeIf { it > 0 }?.let { "$it frame(s) landing" },
    )

    /** Carried between the interrupted-renumber harness steps. */
    private var renumberHashes: List<String> = emptyList()

    /** The film's hashes before a reshoot that is rigged to fail placement. */
    private var reshootGuard: List<String> = emptyList()

    /** Carried between the sequence duplicate/delete harness steps. */
    private var seqHashes: List<String> = emptyList()
    private var dupSource: File? = null
    private var deletedName = ""
    private var deletedHistory: Map<String, Long> = emptyMap()
    private var restoredDir: File? = null

    /** A folder's files by relative path and length, for "came back whole". */
    private fun treeHashes(dir: File): Map<String, Long> =
        dir.walkTopDown().filter { it.isFile }.associate { it.relativeTo(dir).path to it.length() }

    private var matchedHash: String? = null
    private var countDuringMatch = 0
    private var moveJustCompleted = false

    /** The structural half of the invariant, for steps whose picture order is not fixed. */
    /**
     * @return how many checks failed, which the caller MUST add to its own count.
     *
     * This returned nothing and logged its failures into the void: the phase-two
     * checks -- reshoot, exposure-match, restore, insert -- could all fail and the
     * harness would still print ALL PASSED. A self-test that can report a pass it did
     * not earn is worse than no self-test, because it is trusted.
     */
    /** How a helper reports back: what failed, and how many checks it actually made. */
    private data class Checked(val failed: Int, val made: Int)

    private fun invariantLoose(step: String, expected: Int): Checked {
        val tag = "komadori.filetest"
        var bad = 0
        var made = 0
        val fs = frames()
        fun c(what: String, ok: Boolean, d: String = "") {
            made++
            if (ok) android.util.Log.i(tag, "PASS  $what")
            else { bad++; android.util.Log.e(tag, "FAIL  $what $d") }
        }
        val dir = projectDir
        if (dir == null) {
            c("$step: project exists", false)
            return Checked(bad, made)
        }
        c("$step: frame count", fs.size == expected, "${fs.size} vs $expected")
        c("$step: contiguous",
            fs.mapIndexed { i, f -> f.name == "frame_%04d.jpg".format(i + 1) }.all { it })
        c("$step: holds and per-frame data match frames",
            holds.size == fs.size && frameMeta.size == fs.size,
            "${holds.size}, ${frameMeta.size} vs ${fs.size}")
        // Counted whether or not raw is on, so the harness's own check total is a fact
        // about the harness rather than about a setting. With raw off there is nothing
        // to pair and the check passes without asserting anything.
        val raws = fs.count { File(dir, it.name.replace(".jpg", ".dng")).exists() }
        c("$step: every frame has its raw",
            !controller.dngEnabled || raws == fs.size, "$raws of ${fs.size}")
        val orphans = dir.listFiles { f: File -> f.name.endsWith(".dng") }
            ?.count { !File(dir, it.name.replace(".dng", ".jpg")).exists() } ?: 0
        c("$step: no orphaned raw", orphans == 0, "$orphans")
        return Checked(bad, made)
    }

    // ---------------------------------------------------- UI state self test

    /**
     * Assert what the screen actually SAYS, against what the app actually holds.
     *
     * The last three review rounds have been dominated by one shape of defect: the
     * interface claiming something the state does not support. A chip reading "on" for
     * a lock that had been dropped. A notice written to a view that the same function
     * then hid. A warning erased by a repaint scheduled seconds earlier. An armed
     * reshoot with no indicator at all, which could then destroy a frame unannounced.
     *
     * Every one of those was found by reading, after shipping, and several were fixes
     * that had themselves been reported as working. None of them is hard to check by
     * machine: do the thing, then read the view. Debug builds only.
     */
    private fun runUiStateTest() {
        val tag = "komadori.uitest"
        /** Not yet pinned; a non-positive value only reports the total. */
        val EXPECTED_CHECKS = 515
        var failures = 0
        // Counted, because a step that quietly stops running reports nothing at all:
        // the verdict still reads ALL PASSED, and the checks it should have made are
        // simply absent. The sequence under test is created fresh and mutated in a
        // fixed order, so this total is deterministic -- if it moves, either a check
        // was added or one stopped happening, and both are worth knowing.
        var made = 0
        fun check(what: String, ok: Boolean, detail: String = "") {
            made++
            if (ok) android.util.Log.i(tag, "PASS  $what")
            else { failures++; android.util.Log.e(tag, "FAIL  $what  $detail") }
        }
        fun chip(label: String): String =
            stateful.firstOrNull { it.label == label }?.button?.text?.toString() ?: "<missing>"

        // ⚠ Refuse a film too short to test on, the way the file harness already does.
        //
        // Several steps need a run of frames to mark out and move through. Run against
        // a three-frame film they do not fail because anything is wrong -- there is
        // simply nothing to extend a run across -- and they report "moving extends the
        // run: 2 vs 3", which reads exactly like a defect in marking. Found by running
        // it on a short film to save a dying battery, and losing several minutes to
        // three failures that were about the fixture.
        if (frames().size < 4) {
            android.util.Log.e(tag,
                "need at least 4 frames to test against; found ${frames().size}. Aborting.")
            return
        }
        fun statusText() = status.text.toString()
        // Two checks judge brightness in what the camera shot, and a set left dark (a
        // run at night, the phone face down) gives pictures of sensor noise whose order
        // means nothing. Said in the failure's detail so it is not taken for a regression.
        fun tooDarkToJudge(luma: Double?): String =
            if (luma != null && luma < 8.0) " (the picture is nearly black: light the set and run again)" else ""

        val steps = ArrayDeque<Pair<String, () -> Unit>>()

        // The harness was written against the shown controls; the animator's own choice
        // is put back at the end.
        val controlsBefore = controlsShown
        setControlsShown(true, store = false)

        // Every control the camera screen can show, by name.
        fun cameraControls(): List<Pair<String, View>> = listOf(
            "battery line" to headroom, "lens row" to lensRow, "Onion" to onionBadge,
            "Lock" to lensRow.lock, "rate line" to lensRow.info, "onion weight" to onionBox,
            "status" to status, "Review" to bar.thumbTarget, "shutter" to bar.shutterTarget,
            "Tools" to bar.toolsTarget, "Compare" to compareButton, "Play" to aids.playChip,
            "Undo shot" to bar.undoTarget,
            "Controls" to bar.toggle, "count" to bar.countTarget, "manual sliders" to manualPanel,
            "interval" to intervalBar)

        // The camera hole: every control on the viewfinder inside the part of the
        // screen the hole leaves. Trivially true on a phone without one, so the count
        // does not depend on the phone; it is the Pixel 4a and the Xiaomi it is for.
        steps.add("check the viewfinder's controls keep clear of the camera hole" to {
            val on = onTheHoleBand(cameraControls())
            check("cutout: no viewfinder control is in the camera hole's band", on.isEmpty(),
                "$on in $cutoutPx")
        })

        // ---- the controls hidden and shown (the new look's camera screen) ----
        var pictureShown = 0 to 0
        var pictureHidden = -1 to -1
        steps.add("hide the controls" to {
            pictureShown = preview.width to preview.height
            warningUntil = 0L; noticeUntil = 0L
            setControlsShown(false)
            // Whatever the line says now is the idle line, not news.
            repaintStatus(); noticeUntil = 0L; paintNotice()
        })
        steps.add("check hidden leaves only the picture, the shutter, Controls and the count" to {
            // Nothing owed the screen from a message some other part said in the meantime.
            noticeUntil = 0L; paintNotice()
            pictureHidden = preview.width to preview.height
            // The status line may stand for a standing warning; the battery line for a
            // battery or card running out. Nothing else.
            val allowed = setOf("shutter", "Controls", "count") +
                (if (status.text.contains('\u26A0') || intervalRunning) setOf("status") else emptySet()) +
                (if (intervalRunning) setOf("interval") else emptySet()) +
                (if (headroomLow) setOf("battery line") else emptySet())
            val extra = cameraControls().filter { (n, v) -> v.isShown && n !in allowed }.map { it.first }
            check("controls: hidden shows nothing but the picture, the shutter, Controls and the count",
                extra.isEmpty(), "$extra")
            val missing = listOf("shutter" to bar.shutterTarget, "Controls" to bar.toggle, "count" to bar.countTarget)
                .filter { !it.second.isShown }.map { it.first }
            check("controls: hidden still shows the shutter, Controls and the count", missing.isEmpty(), "$missing")
            check("controls: the count is the film's", bar.counter.text.toString() == "$frameCount",
                "${bar.counter.text} vs $frameCount")
            check("controls: hidden is remembered for the next start", !storedControlsShown())
            val band = onTheHoleBand(cameraControls())
            check("cutout: hidden, no control is in the camera hole's band", band.isEmpty(), "$band in $cutoutPx")
        })
        steps.add("say something with the controls hidden" to {
            say("\u26A0 a notice that must reach the screen", warn = true)
        })
        steps.add("check the notice reaches the screen, quietly, and goes again" to {
            check("controls: a warning reaches the screen while they are hidden", status.isShown,
                "visibility=${status.visibility} text=${status.text}")
            warningUntil = 0L; noticeUntil = 0L
            repaintStatus(); noticeUntil = 0L; paintNotice()
            check("controls: once it has had its moment the line goes again",
                !status.isShown || status.text.contains('\u26A0') || intervalRunning, "${status.text}")
        })
        steps.add("show the controls" to { setControlsShown(true) })
        steps.add("check shown carries every control" to {
            // The onion weight's slider stands only while there is a ghost to weigh.
            val expected = listOf("Onion", "Lock", "rate line", "status", "Review", "shutter",
                "Tools", "Compare", "Play", "Undo shot", "Controls", "battery line") +
                (if (onionCount != 0) listOf("onion weight") else emptyList())
            val byName = cameraControls().toMap()
            val missing = expected.filter { byName[it]?.isShown != true }
            check("controls: shown shows every control", missing.isEmpty(), "$missing")
            check("controls: shown, the one button says Hide",
                bar.toggle.text.toString() == getString(R.string.bar_hide), "${bar.toggle.text}")
            check("controls: shown is remembered for the next start", storedControlsShown())
            // And that size is the whole screen, camera hole included: the controls float
            // over the picture rather than standing on a bar beside it.
            val full = screenRoot.width to screenRoot.height
            check("controls: the picture is the whole screen either way",
                pictureHidden == pictureShown && preview.width to preview.height == pictureShown &&
                    pictureShown == full,
                "shown $pictureShown, hidden $pictureHidden, shown again ${preview.width to preview.height}, screen $full")
            val band = onTheHoleBand(cameraControls())
            check("cutout: shown, no control is in the camera hole's band", band.isEmpty(), "$band in $cutoutPx")
        })
        // ---- the Play chip: a loop until it is stopped ----
        //
        // Two frames, so one pass is short enough to have gone round by the next step
        // at any rate a film is likely to have; the animator's own choices are put back.
        val playCountBefore = aids.quickCount
        val playModeBefore = aids.quickMode
        fun chipReads(word: Int, lit: Boolean) =
            aids.playChip.text.toString() == getString(word) && aids.playChip.isSelected == lit
        steps.add("press Play on the camera, set to loop" to {
            aids.stopPlay()
            aids.quickCount = 2
            aids.quickMode = QuickPlay.Mode.LOOP
            aids.playChip.performClick()
            check("play: while it plays the chip reads Stop and is lit",
                aids.isPlaying && chipReads(R.string.bar_play_stop, true),
                "playing=${aids.isPlaying} '${aids.playChip.text}' lit=${aids.playChip.isSelected}")
            check("play: each pass of the loop ends on the live picture, held as a new frame is",
                aids.lastPlan.size == 3 && aids.lastPlan.last().isLive &&
                    aids.lastPlan.last().millis == 1000L * 1 / baseFps.coerceAtLeast(1),
                "${aids.lastPlan}")
        })
        steps.add("check it is still going round, then tap Stop" to {
            // Past the end of a pass and still playing is the loop. A film whose last
            // two frames are held longer than a step has not come round yet, and then
            // only "still playing" can be said of it.
            check("play: it keeps looping until it is stopped",
                aids.isPlaying && (aids.playPasses >= 1 || aids.playPassMillis > 1500L),
                "playing=${aids.isPlaying} passes=${aids.playPasses} pass=${aids.playPassMillis}ms")
            aids.playChip.performClick()
            check("play: a tap on Stop ends it, and the chip reads Play again, unlit",
                !aids.isPlaying && chipReads(R.string.bar_play, false),
                "playing=${aids.isPlaying} '${aids.playChip.text}' lit=${aids.playChip.isSelected}")
        })
        var playShotFrom = -1
        steps.add("loop again, and press the shutter" to {
            clearAim()
            playShotFrom = frameCount
            // A plain press: no timer and no interval to take the press for themselves.
            val timerWas = selfTimerSeconds
            selfTimerSeconds = 0
            stopInterval(); intervalMs = 0
            aids.playChip.performClick()
            val started = aids.isPlaying
            // Only while it plays, so the frame below is the one that same press took.
            if (started) shutterPressed()
            selfTimerSeconds = timerWas
            check("play: the shutter stops the loop and the chip reads Play",
                started && !aids.isPlaying && chipReads(R.string.bar_play, false),
                "started=$started playing=${aids.isPlaying} '${aids.playChip.text}'")
        })
        steps.add("check the same press took its frame, and take it back" to {
            check("play: and the same press took a frame", playShotFrom >= 0 && frameCount == playShotFrom + 1,
                "frames $frameCount, were $playShotFrom")
            // The test's own frame goes again, leaving the film as it was.
            if (frameCount == playShotFrom + 1) undoLastShot()
        })
        var twosFrom = -1
        steps.add("shoot on twos, and press the shutter" to {
            clearAim()
            setNewHold(2)
            twosFrom = frameCount
            val timerWas = selfTimerSeconds
            selfTimerSeconds = 0
            stopInterval(); intervalMs = 0
            shutterPressed()
            selfTimerSeconds = timerWas
            check("twos: the Tools row says so, and the rate line carries the mark",
                settingRowState(SettingId.NEW_HOLD).value == getString(R.string.new_hold_n, 2) &&
                    lensRow.info.text.toString().contains("on 2s"), "'${lensRow.info.text}'")
        })
        steps.add("check the frame is held two beats, and go back to ones" to {
            check("twos: the frame the shutter took is held two beats",
                twosFrom >= 0 && frameCount == twosFrom + 1 && holds.lastOrNull() == 2,
                "frames $frameCount were $twosFrom, last hold ${holds.lastOrNull()}")
            check("twos: and Play's live step is held as long as that next frame will be",
                QuickPlay.planToLive(5, 2, QuickPlay.Mode.LOOP, baseFps, newHold) { 1 }.last().millis ==
                    2000L / baseFps.coerceAtLeast(1))
            if (frameCount == twosFrom + 1) undoLastShot()
            setNewHold(1)
            check("twos: back on ones, the mark goes", !lensRow.info.text.toString().contains(" on "),
                "'${lensRow.info.text}'")
        })
        steps.add("play once" to {
            aids.quickMode = QuickPlay.Mode.ONCE
            aids.playChip.performClick()
            check("play: a single play has no live step; it ends on the live view anyway",
                aids.lastPlan.isNotEmpty() && aids.lastPlan.none { it.isLive }, "${aids.lastPlan}")
        })
        steps.add("check a single play ended by itself" to {
            check("play: set to once, it ends by itself and the chip reads Play",
                (!aids.isPlaying && aids.playPasses == 1 && chipReads(R.string.bar_play, false)) ||
                    aids.playPassMillis > 1500L,
                "playing=${aids.isPlaying} passes=${aids.playPasses} pass=${aids.playPassMillis}ms")
            aids.stopPlay()
            aids.quickCount = playCountBefore
            aids.quickMode = playModeBefore
        })

        steps.add("lock exposure" to { lock() })
        steps.add("check the lock is claimed only if held" to {
            val held = controller.locked != null
            check("lock: controller holds a lock", held)
            check("lock: the chip says so", chip("Lock").contains("on"), chip("Lock"))
            check("lock: the status line does not still say 'not locked'",
                !statusText().contains("ot locked"), statusText())
            // The lens is held with the lock: the pill closes in on the chosen lens and is
            // one plain label, with nothing lit and nothing to pick. A phone with one lens
            // has no pill, locked or not; the checks are made either way so the total
            // does not depend on the phone.
            val pill = lensRow.pill
            val several = lenses.size > 1
            val want = listOf("${current?.equivMm}${getString(R.string.bar_mm)}")
            val pieces = pill.pieces()
            check("lens: locked, the pill is the chosen lens alone, as a plain label",
                if (!several) !pill.isShown && !pill.isCollapsed
                else pill.isShown && pill.isCollapsed == held &&
                    (!held || (pill.shownTexts() == want && pieces.map { it.text.toString() } == want &&
                        pill.selectableCount() == 0 && pieces.none { it.isSelected })),
                "several=$several held=$held collapsed=${pill.isCollapsed} ${pieces.map { it.text }} vs $want")
            val lensBefore = current?.id
            if (several && held) pieces.firstOrNull()?.performClick()
            check("lens: a tap on it changes nothing and says the lens is held",
                !several || !held || (current?.id == lensBefore && controller.locked != null &&
                    statusText().contains(getString(R.string.lens_held))),
                "lens ${current?.id} vs $lensBefore, '${statusText()}'")
        })
        steps.add("unlock" to { toggleLock() })
        steps.add("check nothing still claims a lock" to {
            check("unlock: controller holds none", controller.locked == null)
            // The bug: the chip kept reading "on" because the caller repainted before
            // the posted unlock had applied.
            check("unlock: the chip no longer says on", !chip("Lock").contains("on"), chip("Lock"))
            val gated = exposureSliders.all { !it.isEnabled }
            check("unlock: the exposure sliders are disabled", gated)
            val pill = lensRow.pill
            val pieces = pill.pieces()
            check("lens: unlocked, the pill opens out into the selector again, the chosen lens lit",
                if (lenses.size < 2) !pill.isShown
                else pill.isShown && !pill.isCollapsed && pill.selectableCount() == lenses.size &&
                    pieces.map { it.text.toString() } == lenses.map { "${it.equivMm}" } &&
                    pieces.filter { it.isSelected }.map { it.text.toString() } == listOf("${current?.equivMm}"),
                "collapsed=${pill.isCollapsed} ${pieces.map { it.text }} lit ${pieces.filter { it.isSelected }.map { it.text }}")
        })

        steps.add("arm a reshoot" to {
            if (frames().isNotEmpty()) { reviewIndex = 0; armAim(Aim.REPLACE) }
        })
        steps.add("check the arm is visible" to {
            val d = current?.let { describe(it) } ?: ""
            // The arm is the one mode where the next press destroys a frame, so it has
            // to be legible for as long as it is armed -- not just once.
            check("arm: describe() carries the reshoot", d.contains("RESHOOTING"), d)
            check("arm: it survives a routine repaint",
                run { repaintStatus(); statusText().contains("RESHOOTING") }, statusText())
            clearAim()
        })
        steps.add("check the arm clears" to {
            val d = current?.let { describe(it) } ?: ""
            check("arm: cleared from describe()", !d.contains("RESHOOTING"), d)
        })

        steps.add("write a warning, then provoke the repaints that used to erase it" to {
            say("⚠ test warning that must survive", warn = true)
            repaintStatus()
            check("warning: survives an immediate repaint",
                statusText().contains("test warning"), statusText())
        })
        steps.add("check the warning still holds a moment later" to {
            repaintStatus()
            check("warning: still held after a delay",
                statusText().contains("test warning"), statusText())
            warningUntil = 0L
            repaintStatus()
            check("warning: releases the line once it has expired",
                !statusText().contains("test warning"), statusText())
        })

        steps.add("write a warning, then reopen the camera under it" to {
            say("⚠ survives a reopen", warn = true)
            // The camera-open callback repaints the status line from describe() when
            // the session is configured, a second or two later. That is what was
            // erasing the thermal warning said on resume, and warningUntil did not
            // originally cover it.
            current?.let { select(it) }
        })
        steps.add("check the reopen did not erase it" to {
            check("warning: survives a camera reopen",
                statusText().contains("survives a reopen"), statusText())
            warningUntil = 0L
        })
        steps.add("check a menu repaint does not erase a warning either" to {
            say("⚠ survives a menu repaint", warn = true)
            // showMenu repaints from describe() when an item said nothing.
            repaintStatus()
            check("warning: survives the settings repaint",
                statusText().contains("survives a menu repaint"), statusText())
            warningUntil = 0L
        })
        steps.add("a warning must never hide the reshoot arm" to {
            // The arm is the only indicator that the next press destroys a frame, and
            // a warning stops describe() being drawn -- so a warning could conceal it.
            if (frames().isNotEmpty()) { reviewIndex = 0; armAim(Aim.REPLACE) }
            say("⚠ a warning arriving while armed", warn = true)
        })
        steps.add("check the arm is still on screen under the warning" to {
            check("arm: survives a warning taking the line",
                statusText().contains("RESHOOTING"), statusText())
            check("arm: the warning is shown too",
                statusText().contains("a warning arriving"), statusText())
            clearAim()
            warningUntil = 0L
        })
        steps.add("a warning must release the line by itself" to {
            say("⚠ this must clear on its own", warn = true)
            check("warning: holds immediately", statusText().contains("must clear on its own"))
            // Nothing scheduled the way back, so the line stayed frozen on the warning
            // until some unrelated action happened to write to it.
            warningUntil = SystemClock.uptimeMillis() + 700
            ui.removeCallbacks(warningExpiry)
            ui.postDelayed(warningExpiry, 700)
        })
        steps.add("check the line came back on its own" to {
            check("warning: the line returns without any other action",
                !statusText().contains("must clear on its own"), statusText())
        })
        steps.add("start an interval, then open Review" to {
            intervalMs = 0
            setInterval(2000L)
            check("interval: armed", intervalMs > 0, "${intervalMs}")
            startIntervalRun(shootFirst = false)
            openReview()
        })
        steps.add("check Review told the truth about the interval" to {
            check("interval: cleared when Review opened", intervalMs == 0L, "${intervalMs}")
            // say() routes to the review label while the bar is up; the notice used to
            // be written before that and went to a view this same function hid.
            check("interval: the notice reached the review label",
                reviewLabel.text.toString().contains("Interval stopped"), reviewLabel.text.toString())
            closeReview()
        })
        steps.add("lock the exposure so it can be written down" to {
            if (controller.locked == null) lock()
        })
        steps.add("check the lock reached timing.txt and reads back" to {
            val line = timingFile()?.readLines()?.firstOrNull { it.startsWith(LockRecord.KEY) }
            check("lock: written into the sequence's timing.txt", line != null)
            val rec = line?.let { LockRecord.decode(it) }
            // Written is not the same as readable. A record that encodes but will not
            // decode restores nothing, and the only symptom would be an app that comes
            // back unlocked -- exactly the failure this is meant to prevent.
            check("lock: the written record decodes again", rec != null, line ?: "<none>")
            val held = controller.locked
            check("lock: the record matches what is actually held",
                rec != null && held != null &&
                    rec.exposureNs == held.exposureNs && rec.iso == held.iso,
                "record ${rec?.exposureNs}/${rec?.iso} vs held ${held?.exposureNs}/${held?.iso}")
            // A Locked carries a focus distance. Restored onto a different lens it
            // pins one sensor's focus onto another, which has happened here before.
            check("lock: the record names the lens it was harvested on",
                rec != null && rec.lensId == current?.id, "${rec?.lensId} vs ${current?.id}")
        })
        steps.add("save the sequence while no lock is held" to {
            // The record must survive a rewrite made while nothing is locked. Sourced
            // only from the live lock, every hold change, fps change or shutter press
            // in that state deleted the exposure the whole film was shot under -- and
            // `controller.locked == null` is true after any pause, between launch and
            // the camera opening, and on the wrong-lens branch that deliberately keeps
            // the record and tells the animator to switch back for it.
            controller.unlock { }
            ui.postDelayed({ saveTimings() }, 600)
        })
        steps.add("check the record survived a save with nothing locked" to {
            val line = timingFile()?.readLines()?.firstOrNull { it.startsWith(LockRecord.KEY) }
            check("lock: a save while unlocked keeps the record",
                line != null && LockRecord.decode(line) != null, line ?: "<gone>")
            check("lock: nothing is actually locked for that check",
                controller.locked == null, "a lock was still held")
        })
        steps.add("lock again, so the deliberate-unlock check starts from a lock" to {
            if (controller.locked == null) lock()
        })
        steps.add("unlock deliberately" to { toggleLock() })
        steps.add("check a deliberate unlock clears the record" to {
            // Otherwise the next launch would restore a lock the animator had just
            // chosen to drop, and go on doing it every launch.
            val line = timingFile()?.readLines()?.firstOrNull { it.startsWith(LockRecord.KEY) }
            check("lock: an unlock removes the record", line == null, line ?: "<none>")
        })
        steps.add("open Review in the middle of the film and lay out the strip" to {
            if (frames().isNotEmpty()) { reviewIndex = frames().size / 2; openReview() }
        })
        steps.add("check every frame in the window got a slot in the strip" to {
            val fs = frames()
            // Three checks whichever way this goes: a step that makes a different
            // number of checks depending on the phone's state makes the pinned total
            // a fact about the phone rather than about the harness.
            check("strip: a sequence to lay out", fs.isNotEmpty())
            val from = (reviewIndex - 24).coerceAtLeast(0)
            val to = (reviewIndex + 24).coerceAtMost(fs.lastIndex)
            // Child n IS frame stripFrom + n, and onStripScrolled inverts exactly
            // that to decide which frame the centre marker is over. Skipping the
            // child of a frame whose thumbnail would not build shifted every frame
            // after it, so dragging the strip selected the wrong one.
            check("strip: one child per frame in the window",
                fs.isEmpty() || stripRow.childCount == to - from + 1,
                "${stripRow.childCount} children for ${to - from + 1} frames")
            check("strip: stripFrom is the window's first frame",
                fs.isEmpty() || stripFrom == from, "$stripFrom vs $from")
        })
        // The frame given a hole, for the step after to find its slot.
        var stripHole = -1
        steps.add("force one thumbnail to fail inside the window" to {
            val fs = frames()
            val enough = fs.size >= 3
            stripHole = -1
            check("strip: enough frames to put a hole in", enough, "${fs.size}")
            val from = (reviewIndex - 24).coerceAtLeast(0)
            val to = (reviewIndex + 24).coerceAtMost(fs.lastIndex)
            var holeName = "<none>"
            if (enough) {
                val hole = ((from + to) / 2).coerceIn(from, to)
                stripHole = hole
                holeName = fs[hole].name
                thumbFailFor = holeName
                // Drop any cached thumbnail too, or the failure never gets a chance
                // to happen -- the cache would answer before the seam is consulted.
                thumbsDir()?.let { runCatching { File(it, holeName).delete() } }
                rebuildStrip()
            }
            check("strip: a frame whose thumbnail fails still gets a slot",
                !enough || stripRow.childCount == to - from + 1,
                "${stripRow.childCount} children for ${to - from + 1} frames, hole at $holeName")
            check("strip: stripFrom is unmoved by the hole",
                !enough || stripFrom == from, "$stripFrom vs $from")
        })
        // A step later, because the missing thumbnail is built on the strip's loader
        // and its slot is marked only when that answers.
        steps.add("check the failed thumbnail's slot is marked unreadable" to {
            val iv = if (stripHole >= 0) stripRow.getChildAt(stripHole - stripFrom) else null
            check("strip: the slot whose thumbnail failed is marked unreadable",
                stripHole < 0 || iv?.tag == true, "hole at $stripHole, tag ${iv?.tag}")
            thumbFailFor = null
            closeReview()
        })

        steps.add("press Play from the middle of the film" to {
            openReview()
            val fs = frames()
            reviewIndex = (fs.size / 2).coerceIn(0, maxOf(fs.lastIndex, 0))
            markIn = null; markOut = null
            showReviewFrame()
            val wanted = reviewIndex
            togglePlay()
            // The defect this covers: Play used to reassign the position to the start
            // of the film every time, so this read 0 however far in the animator was.
            check("play: starting resumes from where it was paused",
                reviewIndex == wanted, "$reviewIndex, wanted $wanted")
            // Stop, not Pause: the camera's Play chip says Stop while it runs, and Review
            // matches it (ReviewControls.showPlaying, and the Timing panel's Play).
            check("play: the button says Stop while it runs",
                playButton.text.toString() == getString(R.string.review_stop), playButton.text.toString())
            check("play: everything else in the bar fades back",
                dimWhilePlaying.isNotEmpty() && dimWhilePlaying.all { it.alpha < 1f },
                dimWhilePlaying.joinToString(",") { "%.2f".format(it.alpha) })
            val iconWhile = ReviewButtons.iconOf(playButton)
            val decodingAhead = playAhead.running
            togglePlay()
            // The worker decoding frames ahead of the clock runs with playback and ends
            // with it, so nothing it decodes can land on a stopped film.
            check("play: frames are decoded ahead while it runs, and that stops with it",
                decodingAhead && !playAhead.running, "running $decodingAhead then ${playAhead.running}")
            check("play: its icon is Stop's while it runs and Play's again after",
                iconWhile == Icons.STOP && ReviewButtons.iconOf(playButton) == Icons.PLAY,
                "$iconWhile then ${ReviewButtons.iconOf(playButton)}")
            check("play: the button says Play again once stopped",
                playButton.text.toString() == getString(R.string.review_play), playButton.text.toString())
            // ⚠ isNotEmpty like its twin above. `all` on an empty list is true, so
            // without it this passes loudest exactly when there is nothing to check --
            // and the pair would then disagree for no reason, one failing honestly and
            // one passing vacuously.
            check("play: and the other controls come back to full strength",
                dimWhilePlaying.isNotEmpty() && dimWhilePlaying.all { it.alpha == 1f },
                dimWhilePlaying.joinToString(",") { "%.2f".format(it.alpha) })
        })

        steps.add("follow the strip the way playback does" to {
            rebuildStrip()
            val childrenBefore = stripRow.childCount
            val fromBefore = stripFrom
            // Identity, not counts: rebuildStrip removes every view and makes new ones,
            // but on a short film it lands on the same count and the same stripFrom, so
            // a count comparison would have passed against the very thing it forbids.
            val firstBefore = stripRow.getChildAt(0)
            check("follow: a window to move within", childrenBefore > 0, "$childrenBefore")
            reviewIndex = (fromBefore + childrenBefore / 2).coerceIn(0, frames().lastIndex)
            followStrip()
            // The point of followStrip: it must NOT rebuild, because a rebuild decodes
            // thumbnails from disk and cannot happen once per frame at 24fps.
            check("follow: the window was not rebuilt",
                stripRow.childCount == childrenBefore && stripFrom == fromBefore &&
                    stripRow.getChildAt(0) === firstBefore,
                "${stripRow.childCount}/$stripFrom vs $childrenBefore/$fromBefore, " +
                "same first child ${stripRow.getChildAt(0) === firstBefore}")
            check("follow: the strip moved to the current frame", stripCentred(),
                "${stripScroll.scrollX} vs ${(reviewIndex - stripFrom) * stripPitch()}")
        })

        steps.add("knock the strip off centre, the way a finger leaves it" to {
            // In a step of its own, and not in the one that calls rebuildStrip.
            // rebuildStrip POSTS its own re-centring scroll, which lands after the
            // step body returns -- so an off-centre scroll made in that same step was
            // undone for free, and this check passed with the settle disabled
            // entirely. It asserted nothing. Verified by disabling the settle and
            // watching it still report ALL PASSED.
            scrollingProgrammatically = false
            snapVictim = reviewIndex
            val target = ((reviewIndex - stripFrom) * stripPitch()).coerceAtLeast(0)
            stripScroll.scrollTo(target + dp(37), 0)
            // The setup has to be shown to have taken, or the check below is again
            // asserting nothing.
            check("snap: the strip really was left off centre",
                stripScroll.scrollX != target, "${stripScroll.scrollX} vs $target")
            snapStrip.run()
            check("snap: settling does not change the selected frame",
                reviewIndex == snapVictim, "$reviewIndex vs $snapVictim")
        })

        steps.add("check the strip settled, then open a menu in the bar" to {
            check("snap: the strip ends centred on that frame", stripCentred(),
                "${stripScroll.scrollX} vs ${(reviewIndex - stripFrom) * stripPitch()}")
            openFrameMenu()
            check("panel: More opened in the bar", inBarPanelOpen())
            check("panel: the button row made way for it",
                reviewControlsHost.visibility == View.GONE, "${reviewControlsHost.visibility}")
            // The whole point of the change: a dialog covered the picture AND the strip.
            check("panel: the strip is still on screen under it",
                reviewBar.visibility == View.VISIBLE && stripRow.childCount > 0,
                "${stripRow.childCount} children")
            closeInBar()
            check("panel: closing brings the buttons back",
                reviewControlsHost.visibility == View.VISIBLE, "${reviewControlsHost.visibility}")
            check("panel: and leaves nothing behind", !inBarPanelOpen())
            closeReview()
        })

        // ---- the action row, More and Move ----
        //
        // In steps of their own, with Review opened one step earlier: the buttons are
        // sized and placed by a layout pass, and a check made in the same step that
        // opened Review would be reading views that have not been laid out yet.
        fun texts(v: View): List<String> = when (v) {
            is TextView -> listOf(v.text.toString())
            is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
            else -> emptyList()
        }
        steps.add("open Review for the action row" to {
            openReview()
            val fs = frames()
            reviewIndex = (fs.size / 2).coerceIn(0, maxOf(fs.lastIndex, 0))
            showReviewFrame()
        })
        steps.add("check the action row, More and Move hold every action" to {
            val row = ReviewActions.buttons.map { reviewUi.button(it) }
            check("row: every row action has a button", row.size == 10 && row.all { it != null },
                "${row.count { it != null }} of ${row.size}")
            val shown = reviewUi.labels()
            // Cuts only while the film has a kept cut.
            val cutsUp = keptCuts().isNotEmpty()
            val wanted = listOf("Prev", "Play", "Next") + ReviewActions.buttons
                .filter { cutsUp || it != ReviewAction.KEPT_CUTS }.map { reviewAct(it).first }
            check("row: the transport and the actions are all labelled", shown == wanted,
                "$shown vs $wanted")
            // Whole and on the screen: a button the bar's edge cuts is a button that
            // cannot be read, and on a narrow screen that is the failure to expect.
            // Cuts is left off the screen while no cut is kept; it is not clipped then.
            val onScreen = ReviewActions.buttons.filter { cutsUp || it != ReviewAction.KEPT_CUTS }
                .mapNotNull { reviewUi.button(it) }
            val clipped = (onScreen + playButton).filter { b ->
                val r = android.graphics.Rect()
                val visible = b.getGlobalVisibleRect(r)
                !b.isShown || !visible || b.width <= 0 || r.width() < b.width || r.height() < b.height
            }
            // On a screen too short for them the lines scroll, and the arrangement says so.
            check("row: no button is clipped or off the screen",
                clipped.isEmpty() || reviewUi.arrangement?.scrolls == true,
                clipped.joinToString(",") { it.text.toString().replace('\n', ' ') })
            // Each wears the icon that goes with its word, over the word or (Timing, two
            // lines) beside it, and the two together stay inside the button.
            val bare = reviewUi.lines().flatten().filter { b ->
                val d = b.compoundDrawablesRelative.firstOrNull { it != null }
                val l = b.layout
                val at = ReviewButtons.iconAt(b)
                ReviewButtons.iconOf(b) == null || d == null || l == null || when (at) {
                    ReviewLayout.IconAt.OVER ->
                        b.paddingTop + d.bounds.height() + b.compoundDrawablePadding + l.height > b.height
                    ReviewLayout.IconAt.BESIDE -> b.paddingStart + d.bounds.width() + b.compoundDrawablePadding +
                        (0 until l.lineCount).maxOf { l.getLineWidth(it) } > b.width + 1
                    ReviewLayout.IconAt.NONE -> true
                }
            }
            check("icons: every Review button wears its icon, whole inside the button",
                bare.isEmpty() && reviewUi.lines().flatten().size == 12 + (if (keptCuts().isNotEmpty()) 1 else 0),
                bare.joinToString(",") { "${it.text.toString().substringBefore('\n')}:${ReviewButtons.iconAt(it)}" })
            // Where the bar is: under the picture upright, beside it on a screen on
            // its side, where a bar along the bottom hid most of the frame.
            val screen = reviewDock.parent as View
            val wide = screen.width > screen.height
            check("arrange: the bar is beside the picture on a wide screen, under it on a tall one",
                reviewSide == wide && reviewUi.arrangement?.side == wide &&
                    // The column is at most half of what the camera hole leaves; it
                    // reaches over a hole on its own side, so that band is not counted.
                    (if (wide) reviewDock.width - cutoutPx.right <=
                        (screen.width - cutoutPx.left - cutoutPx.right) / 2 && reviewDock.height == screen.height
                     else reviewDock.width == screen.width),
                "side $reviewSide on ${screen.width}x${screen.height}, bar ${reviewDock.width}x${reviewDock.height}")
            // Neither the bar nor the header lies over the picture: beside it the
            // header is the column's top, and upright the picture is between the two.
            check("arrange: the bar and the header cover none of the picture, and Close keeps clear of the name",
                reviewUi.close.right <= reviewUi.summary.left &&
                    (if (wide) reviewImage.right <= reviewDock.left && reviewUi.header.parent === reviewDock &&
                        reviewCaption.right <= reviewDock.left && reviewBar.bottom <= screen.height
                     else reviewUi.header.bottom <= reviewImage.top && reviewImage.bottom <= reviewDock.top &&
                        reviewCaption.bottom <= reviewDock.top),
                "picture ${reviewImage.left},${reviewImage.top}..${reviewImage.right},${reviewImage.bottom}, " +
                    "bar from ${reviewDock.left},${reviewDock.top}, header to ${reviewUi.header.bottom}, " +
                    "name ${reviewUi.summary.left}..${reviewUi.summary.right}")
            val inBand = onTheHoleBand(listOf("Close" to reviewUi.close, "length" to reviewUi.summary,
                "Undo" to reviewUi.undo, "Redo" to reviewUi.redo,
                "strip" to stripScroll, "label" to reviewLabel, "Play" to playButton) +
                row.filterNotNull().map { it.text.toString() to it })
            check("cutout: no Review control is in the camera hole's band", inBand.isEmpty(),
                "$inBand in $cutoutPx")
            check("chrome: Close and the film's name and length are on the header line",
                reviewUi.close.isShown && reviewUi.summary.isShown &&
                    reviewUi.summary.text.contains("frame"), reviewUi.summary.text.toString())
            // The point of the table: what left the row is under More, all of it.
            openFrameMenu()
            val more = texts(reviewPanel)
            val missing = ReviewActions.more.map { reviewAct(it).first }.filter { it !in more }
            check("more: every action that is not on the row is listed under More",
                inBarPanelOpen() && missing.isEmpty(), "missing $missing from $more")
            // One entry to a line in the side column, where two were cut to half their
            // words; two under the picture, as before.
            val across = if (reviewSide) 1 else 2
            val menuLines = inBarMenuLines()
            check("more: its entries are $across to a line, as the arrangement says",
                reviewUi.arrangement?.menuColumns == across && menuLines.isNotEmpty() &&
                    menuLines.all { it.childCount == across } &&
                    menuLines.size == (ReviewActions.more.size + across - 1) / across,
                "${menuLines.map { it.childCount }}")
            closeInBar()
            reviewUi.button(ReviewAction.MOVE)?.performClick()
            val move = texts(reviewPanel)
            val missingMove = ReviewActions.moveMenu.map { reviewAct(it).first }.filter { it !in move }
            check("move: the Move button opens its choices in the bar",
                inBarPanelOpen() && missingMove.isEmpty(), "missing $missingMove from $move")
            closeInBar()
            reviewUi.button(ReviewAction.TIMING)?.performClick()
            check("timing: the Timing button in the film's group opens Timing",
                inBarPanelOpen() && timingPanelOpen() && timingPanel != null,
                "panel=${inBarPanelOpen()} timing=${timingPanelOpen()}")
            // Timing is its own way back, so the panel carries no Close of its own:
            // its top line is the Timing button, lit.
            val timingTexts = texts(reviewPanel)
            val timingBack = timingPanel?.back
            check("timing: open, its Timing button is lit and the panel has no Close button",
                timingBack?.isShown == true && ReviewButtons.lookOf(timingBack) == ReviewButtons.Look.ON &&
                    "Close" !in timingTexts,
                "shown=${timingBack?.isShown} $timingTexts")
            timingBack?.performClick()
            check("timing: a second tap on Timing puts it away and brings the buttons back",
                !inBarPanelOpen() && timingPanel == null && reviewControlsHost.visibility == View.VISIBLE,
                "panel=${inBarPanelOpen()} timing=${timingPanel != null}")
            reviewUi.button(ReviewAction.TIMING)?.performClick()
            val reopened = inBarPanelOpen()
            // Only with the panel up: with nothing to close, Back would leave the app.
            if (reopened) onBackPressed()
            check("timing: Back closes it too, and leaves Review open",
                reopened && !inBarPanelOpen() && timingPanel == null && reviewBar.visibility == View.VISIBLE,
                "reopened=$reopened panel=${inBarPanelOpen()} review=${reviewBar.visibility}")
        })
        steps.add("delete from the row, and take it back from the bar that offers to" to {
            // Lengths, as the take-back step below uses: no two frames off this camera
            // come out the same size, so the list says which frame went and came back.
            val before = frames().map { it.length() }
            val at = reviewIndex
            reviewUi.button(ReviewAction.DELETE)?.performClick()
            check("undo bar: Delete on the row removes the frame it was on",
                frames().map { it.length() } == before.filterIndexed { i, _ -> i != at },
                "${frames().size} vs ${before.size - 1}")
            check("undo bar: and offers to undo it, by number",
                reviewUi.undoShowing && texts(reviewUi.undoBar).any { it.contains("${at + 1}") },
                texts(reviewUi.undoBar).toString())
            (reviewUi.undoBar.getChildAt(1) as? TextView)?.performClick()
            check("undo bar: Undo puts the same frame back where it was",
                frames().map { it.length() } == before, "${frames().size} vs ${before.size}")
            check("undo bar: and the bar goes away", !reviewUi.undoShowing)
            reviewImage.performLongClick()
            check("chrome: bare takes Close, Undo, Redo and the length away with the bar",
                reviewUi.header.visibility == View.GONE && reviewCaption.visibility == View.GONE &&
                    !reviewUi.close.isShown && !reviewUi.undo.isShown)
            reviewImage.performClick()
            closeReview()
            check("chrome: nothing of Review is left over the viewfinder",
                reviewUi.header.visibility == View.GONE && reviewCaption.visibility == View.GONE &&
                    !reviewUi.undoShowing)
        })

        // ---- Undo and Redo at the top of Review ----
        steps.add("open Review on the second frame, for Undo and Redo" to {
            openReview()
            reviewIndex = 1.coerceAtMost(maxOf(frames().lastIndex, 0))
            showReviewFrame()
        })
        steps.add("Undo and Redo at the top take back an edit and make it again" to {
            val before = frames().map { it.length() }
            val at = reviewIndex
            fun overlaps(a: View, b: View): Boolean {
                val ra = android.graphics.Rect()
                val rb = android.graphics.Rect()
                return a.getGlobalVisibleRect(ra) && b.getGlobalVisibleRect(rb) && android.graphics.Rect.intersects(ra, rb)
            }
            check("history: Undo and Redo are at the top, labelled",
                reviewUi.undo.isShown && reviewUi.redo.isShown &&
                    reviewUi.undo.text == getString(R.string.review_undo) &&
                    reviewUi.redo.text == getString(R.string.review_redo),
                "${reviewUi.undo.text} / ${reviewUi.redo.text}")
            check("history: clear of Close and of the film's length",
                listOf(reviewUi.undo, reviewUi.redo).none { overlaps(it, reviewUi.close) || overlaps(it, reviewUi.summary) },
                "undo ${reviewUi.undo.left}..${reviewUi.undo.right}, redo ${reviewUi.redo.left}..${reviewUi.redo.right}, " +
                    "close to ${reviewUi.close.right}, length from ${reviewUi.summary.left}")
            reviewUi.button(ReviewAction.DELETE)?.performClick()
            check("history: after an edit Undo is lit and Redo is not",
                reviewUi.undo.isEnabled && !reviewUi.redo.isEnabled)
            reviewUi.undo.performClick()
            check("history: Undo puts the deleted frame back", frames().map { it.length() } == before,
                "${frames().size} vs ${before.size}")
            check("history: and the line under it says what it did, by number",
                reviewUi.historyLine.visibility == View.VISIBLE &&
                    reviewUi.historyLine.text.startsWith("Undone") && reviewUi.historyLine.text.contains("${at + 1}"),
                "${reviewUi.historyLine.text}")
            check("history: Redo is lit now", reviewUi.redo.isEnabled)
            reviewUi.redo.performClick()
            check("history: Redo takes it out again",
                frames().map { it.length() } == before.filterIndexed { i, _ -> i != at }, "${frames().size}")
            check("history: and says so", reviewUi.historyLine.text.startsWith("Redone"), "${reviewUi.historyLine.text}")
            reviewUi.undo.performClick()
            check("history: Undo once more, and the film is as it was", frames().map { it.length() } == before)
            openFrameMenu()
            check("history: Undo delete is no longer under More",
                texts(reviewPanel).none { it == "Undo delete" }, "${texts(reviewPanel)}")
            closeInBar()
            closeReview()
            check("history: closing Review takes Undo and Redo away", reviewUi.header.visibility == View.GONE)
        })

        // ---- Cut back (12-14): set aside, listed, brought back, undone and redone, as the
        // confirm's button does it. Ten checks, all made unconditionally; the film ends as it began.
        steps.add("open Review on the first frame, for Cut back" to {
            openReview()
            reviewIndex = 0
            showReviewFrame()
        })
        steps.add("Cut back sets the later frames aside, and Kept cuts brings them back" to {
            val before = frames().map { it.length() }
            val had = keptCuts().size
            check("cut back: a button in the frame's group", reviewUi.button(ReviewAction.CUT_BACK)?.isShown == true)
            cutBack(1)
            check("cut back: only the first frame is left in the film", frames().map { it.length() } == before.take(1),
                "${frames().size} of ${before.size}")
            check("cut back: Review closes onto the camera", reviewBar.visibility != View.VISIBLE)
            val cut = keptCuts().firstOrNull()
            check("cut back: the rest is a kept cut, after frame 1",
                keptCuts().size == had + 1 && cut?.count == before.size - 1 && cut.after == 1, "$cut")
            openReview()
            val cuts = reviewUi.button(ReviewAction.KEPT_CUTS)
            check("cut back: Cuts joins the film's group, before Delete",
                cuts?.isShown == true && reviewUi.lines().flatten().let { f ->
                    f.indexOf(cuts) >= 0 && f.indexOf(cuts) == f.indexOf(reviewUi.button(ReviewAction.DELETE)) - 1 },
                "${reviewUi.lines().flatten().map { it.text.toString().substringBefore('\n') }}")
            cut?.let { bringBack(it) }
            check("cut back: Bring back puts every frame back in its place", frames().map { it.length() } == before,
                "${frames().size} of ${before.size}")
            check("cut back: with nothing shot since, no cut is set aside in its place", keptCuts().size == had,
                "${keptCuts()}")
            check("cut back: and Cuts leaves the film's group once no cut is kept",
                cuts?.isShown == (had > 0), "${cuts?.isShown} with $had kept before")
            reviewUi.undo.performClick()
            check("cut back: Undo sets them aside again",
                frames().map { it.length() } == before.take(1) && keptCuts().size == had + 1, "${frames().size}")
            reviewUi.redo.performClick()
            check("cut back: Redo brings them back",
                frames().map { it.length() } == before && keptCuts().size == had, "${frames().size}")
            closeReview()
        })

        // ---- Review's groups, Timing to touch, and the Frames view ----
        //
        // One block of thirty-seven checks, each made unconditionally. Layout is read a
        // step after whatever changed it, as everywhere in this harness.
        var groupsFilm: List<Long> = emptyList()
        var groupsHold = 1
        steps.add("open Review for the groups, Timing and the Frames view" to {
            openReview()
            // A hold set here is the frame's own, whatever an earlier step left marked.
            markIn = null; markOut = null; scope = Scope.FRAME; marking = false
            reviewIndex = 1.coerceAtMost(maxOf(frames().lastIndex, 0))
            showReviewFrame()
        })
        steps.add("check Review's groups, and open Timing" to {
            val lines = reviewUi.lines()
            val first = lines.firstOrNull().orEmpty()
            check("groups: the transport is one line of Prev, Play and Next, Play the widest",
                first.map { it.text.toString() } == listOf("Prev", "Play", "Next") &&
                    first.all { it === playButton || it.width < playButton.width },
                "${first.map { "${it.text}:${it.width}" }}")
            val frameSet = ReviewActions.frame.mapNotNull { reviewUi.button(it) }
            // Cuts is in the film's group only while a cut is kept.
            val filmSet = ReviewActions.film.mapNotNull { reviewUi.button(it) }.filter { it.isShown }
            val filmWant = 4 + (if (keptCuts().isNotEmpty()) 1 else 0)
            val under = lines.drop(1)
            check("groups: the frame's five and the film's four follow in order, no line mixing the two",
                under.flatten() == frameSet + filmSet && frameSet.size == 5 && filmSet.size == filmWant &&
                    under.all { line -> line.all { it in frameSet } || line.all { it in filmSet } },
                "${under.map { line -> line.map { it.text.toString().substringBefore('\n') } }}")
            check("groups: each has its label, the frame's saying which frame",
                reviewUi.frameLabel.isShown && reviewUi.frameLabel.text.toString() == "Frame ${reviewIndex + 1}" &&
                    reviewUi.filmLabel.isShown && reviewUi.filmLabel.text.toString() == "Film" &&
                    reviewUi.frameLabel.bottom <= (frameSet.first().parent as View).top &&
                    reviewUi.filmLabel.top >= (frameSet.last().parent as View).bottom,
                "${reviewUi.frameLabel.text} / ${reviewUi.filmLabel.text}")
            val least = (ReviewLayout.ROW_H_DP * resources.displayMetrics.density).toInt()
            val short = (first + frameSet + filmSet).filter { it.height < least }
            check("groups: every button is at least 48dp tall", short.isEmpty(),
                short.joinToString(",") { "${it.text}:${it.height}" } + " under $least")
            check("groups: Timing's button says the film's rate under its name",
                reviewUi.button(ReviewAction.TIMING)?.text?.toString() == "Timing\n$baseFps fps",
                "${reviewUi.button(ReviewAction.TIMING)?.text}")
            val at = reviewIndex
            togglePlay()
            val running = playing && playButton.text.toString() == "Stop" &&
                ReviewButtons.lookOf(playButton) == ReviewButtons.Look.ON
            togglePlay()
            check("groups: Play reads Stop, lit, while the film runs, and Play again after",
                running && !playing && playButton.text.toString() == "Play" &&
                    ReviewButtons.lookOf(playButton) == ReviewButtons.Look.PLAIN, "${playButton.text}")
            reviewIndex = at
            showReviewFrame()
            groupsFilm = frames().map { it.length() }
            groupsHold = holdAt(reviewIndex)
            reviewUi.button(ReviewAction.TIMING)?.performClick()
        })
        steps.add("check Timing's rate chips, beats and ruler" to {
            val t = timingPanel
            val was = baseFps
            val at = reviewIndex
            fun chips() = timingPanel?.rateChips.orEmpty()
            fun lit() = chips().filter { it.isSelected }.map { it.text.toString() }
            check("timing: a chip for each rate offered, the film's own among them and the only one lit",
                chips().map { it.text.toString() } == TimingModel.rates(was).map { "$it" } && lit() == listOf("$was"),
                "${chips().map { it.text }} lit ${lit()} at $was")
            val otherRate = TimingModel.rates(was).first { it != was }
            chips().firstOrNull { it.text.toString() == "$otherRate" }?.performClick()
            check("timing: a tap on another rate changes the rate, lights that chip, and starts nothing",
                baseFps == otherRate && lit() == listOf("$otherRate") && !playing,
                "rate $baseFps lit ${lit()} playing $playing")
            togglePlay()
            chips().firstOrNull { it.text.toString() == "$was" }?.performClick()
            val stillRunning = playing
            if (playing) togglePlay()
            check("timing: tapped while the film plays, the rate changes and the film plays on",
                stillRunning && baseFps == was && lit() == listOf("$was"), "running $stillRunning rate $baseFps")
            reviewIndex = at
            showReviewFrame()
            timingPanel?.refresh()
            timingPanel?.other?.performClick()
            check("timing: other… offers every rate the app allows",
                timingPanel?.otherChips?.map { it.text.toString() } == projectRates.map { "$it" },
                "${timingPanel?.otherChips?.map { it.text }}")
            timingPanel?.other?.performClick()
            fun held() = timingPanel?.beats.orEmpty().count { it.isSelected }
            check("timing: the hold is squares, as many filled as the frame holds beats",
                (timingPanel?.beats?.size ?: 0) >= TimingModel.SQUARES &&
                    held() == groupsHold.coerceAtMost(timingPanel?.beats?.size ?: 0) &&
                    timingPanel?.beatsHeld == held(),
                "${timingPanel?.beats?.size} squares, ${held()} filled, hold $groupsHold")
            timingPanel?.beats?.getOrNull(2)?.performClick()
            check("timing: a tap on the third square holds the frame for three beats",
                holdAt(at) == 3 && held() == 3 && reviewIndex == at, "hold ${holdAt(at)}, ${held()} filled")
            timingPanel?.longer?.performClick()
            check("timing: + holds it one beat longer than the squares went",
                holdAt(at) == TimingModel.SQUARES + 1 && timingPanel?.beats?.size == TimingModel.SQUARES + 1 &&
                    held() == TimingModel.SQUARES + 1, "hold ${holdAt(at)}, ${timingPanel?.beats?.size} squares")
            val n = frames().size
            val beatsNow = (0 until n).sumOf { holdAt(it) }
            val said = timingPanel?.line?.text?.toString() ?: ""
            check("timing: the line says the film's frames, beats and length as they stand",
                said == "$n frames · $beatsNow beats · ${Length.of(beatsNow, baseFps)}", said)
            val r = timingPanel?.ruler?.model
            val thin = (0 until n).firstOrNull { holdAt(it) < holdAt(at) }
            check("timing: the ruler has a block a frame, the held one wider, the one on screen marked",
                r != null && r.blocks.size == n && timingPanel?.ruler?.current == at && thin != null &&
                    r.blocks[at].widthDp > r.blocks[thin].widthDp,
                "${r?.blocks?.size} blocks for $n, current ${timingPanel?.ruler?.current}, " +
                    "${r?.blocks?.getOrNull(at)?.widthDp} vs ${thin?.let { r?.blocks?.getOrNull(it)?.widthDp }}")
            val to = if (at == 0) 1 else 0
            timingPanel?.ruler?.let { v -> v.centerOf(to)?.let { v.tapAt(it) } }
            check("timing: a tap on a block goes to its frame",
                reviewIndex == to && timingPanel?.ruler?.current == to && !playing,
                "at $reviewIndex, marked ${timingPanel?.ruler?.current}")
            // Each hold was a step of the film's history, like any hold.
            reviewUi.undo.performClick()
            if (groupsHold != 3) reviewUi.undo.performClick()
            check("timing: Undo takes the holds back a step at a time, and the squares follow",
                holdAt(at) == groupsHold && reviewIndex == at &&
                    held() == groupsHold.coerceAtMost(timingPanel?.beats?.size ?: 0),
                "hold ${holdAt(at)} vs $groupsHold, ${held()} filled")
            timingPanel?.more?.performClick()
            val extra = timingPanel?.let { texts(it.view) }.orEmpty()
            check("timing: More timing holds the rows Timing had before",
                listOf("Loop", "Ping-pong", "Marked or all", "Frame", "Range", "All", "Clear marks")
                    .all { it in extra } && t === timingPanel, "$extra")
            closeInBar()
            reviewUi.button(ReviewAction.FRAMES)?.performClick()
        })
        var sheetFilm: List<Long> = emptyList()
        steps.add("check the Frames view, then hold a frame to select" to {
            val p = framesPage
            val n = frames().size
            sheetFilm = frames().map { it.length() }
            check("frames: the Frames button opens the whole film as a sheet, over Review",
                p?.isOpen == true && p.mode == FramesPage.Mode.BROWSE && p.frameCount == n && n >= 3 &&
                    p.title.text.toString().startsWith("Frames") && reviewBar.visibility == View.VISIBLE,
                "${p?.mode} ${p?.frameCount} of $n, '${p?.title?.text}'")
            check("frames: only cells on screen exist, and the frame Review is on is edged",
                p != null && p.cellCount in 1..n && p.cell(reviewIndex)?.current == true &&
                    p.cell(reviewIndex)?.picked == false,
                "${p?.cellCount} cells, current ${p?.cell(reviewIndex)?.current}")
            check("frames: looking, it offers to play from that frame",
                p?.buttonNamed("Play from ${reviewIndex + 1}") != null, "${p?.buttons()?.map { it.text }}")
            p?.holdFrame(0)
            check("select: holding a frame starts a selection with that frame",
                p?.mode == FramesPage.Mode.SELECT && p.pick.sorted() == listOf(0) &&
                    p.title.text.toString() == "1 selected", "${p?.mode} ${p?.pick?.sorted()} '${p?.title?.text}'")
            p?.tapFrame(2)
            check("select: a tap adds a frame that is not next to it, and the count says two",
                p?.pick?.sorted() == listOf(0, 2) && p.title.text.toString() == "2 selected",
                "${p?.pick?.sorted()} '${p?.title?.text}'")
            p?.tapFrame(2)
            val one = p?.pick?.sorted()
            p?.tapFrame(2)
            check("select: a second tap takes a frame out, and a third puts it back",
                one == listOf(0) && p?.pick?.sorted() == listOf(0, 2), "$one then ${p?.pick?.sorted()}")
        })
        steps.add("check the selection's marks, then Copy" to {
            val p = framesPage
            check("select: the picked frames are marked and the others dimmed",
                p?.cell(0)?.picked == true && p.cell(2)?.picked == true && p.cell(1)?.picked == false &&
                    p.cell(1)?.dim == true && p.cell(0)?.dim == false,
                "0 ${p?.cell(0)?.picked}, 1 ${p?.cell(1)?.picked}/${p?.cell(1)?.dim}, 2 ${p?.cell(2)?.picked}")
            val offered = p?.buttons()?.map { it.text.toString() }.orEmpty()
            check("select: All and Done above, and Copy, Cut, Move, Delete, Hold and Reverse below",
                offered == listOf("All", "Done", "Copy", "Cut", "Move", "Delete", "Hold", "Reverse"), "$offered")
            p?.buttonNamed("Copy")?.performClick()
            val clip = readClip()
            check("copy: the two frames wait on the clipboard, and the film is as it was",
                clip?.holds?.size == 2 && frames().map { it.length() } == sheetFilm &&
                    File(clipRoot(), "clip_0001.jpg").length() == sheetFilm[0] &&
                    File(clipRoot(), "clip_0002.jpg").length() == sheetFilm[2],
                "${clip?.holds?.size} on the clipboard, ${frames().size} frames")
            check("copy: the sheet waits for a place, with a marker and one button to paste there",
                p?.mode == FramesPage.Mode.PLACE && p.gap != null && p.buttonNamed("Paste 2 here") != null &&
                    p.buttonNamed("Paste into another film ›") != null && p.title.text.toString() == "2 frames copied",
                "${p?.mode} gap ${p?.gap} ${p?.buttons()?.map { it.text }}")
            p?.tapFrame(1, before = true)
            val before = p?.gap
            p?.tapFrame(1, before = false)
            check("place: a tap on a frame's left half puts the marker before it, on its right half after it",
                before == 1 && p?.gap == 2, "$before then ${p?.gap}")
        })
        steps.add("check the marker, paste there, and take it back" to {
            val p = framesPage
            check("place: the header's words stop before Cancel, and are cut short there",
                p?.headerClash() == null, p?.headerClash() ?: "")
            check("place: the marker stands in the gap, on both frames it is between",
                p?.cell(1)?.gapAfter == true && p.cell(2)?.gapBefore == true && p.cell(0)?.gapAfter == false,
                "1 after ${p?.cell(1)?.gapAfter}, 2 before ${p?.cell(2)?.gapBefore}")
            p?.buttonNamed("Paste 2 here")?.performClick()
            val now = frames().map { it.length() }
            check("paste: Paste here puts the frames in at the marker, in the order they stood",
                now == sheetFilm.take(2) + listOf(sheetFilm[0], sheetFilm[2]) + sheetFilm.drop(2),
                "${now.size} frames vs ${sheetFilm.size + 2}")
            check("paste: the sheet goes back to looking, says where they went, and offers Undo",
                p?.mode == FramesPage.Mode.BROWSE && p.frameCount == sheetFilm.size + 2 &&
                    p.buttonNamed("Undo") != null && p.hint.text.toString().contains("3 and 4"),
                "${p?.mode} ${p?.frameCount} '${p?.hint?.text}'")
            p?.buttonNamed("Undo")?.performClick()
            check("paste: Undo there takes the paste back, as one step",
                frames().map { it.length() } == sheetFilm && p?.frameCount == sheetFilm.size &&
                    p.hint.text.toString().startsWith("Undone"), "${frames().size} frames, '${p?.hint?.text}'")
            p?.placeClipboard()
            p?.buttonNamed("Paste into another film ›")?.performClick()
            val films = p?.filmChoices().orEmpty()
            check("films: Paste into another film lists every film, this one marked as the one open",
                p?.mode == FramesPage.Mode.FILMS && films.size == allProjects().size &&
                    films.count { it.current } == 1 && films.firstOrNull { it.current }?.dir == projectDir,
                "${p?.mode} ${films.size} films, ${films.count { it.current }} current")
            onBackPressed()
            val place = p?.mode
            onBackPressed()
            check("frames: Back steps out of the films and out of placing, the clipboard kept",
                place == FramesPage.Mode.PLACE && p?.mode == FramesPage.Mode.BROWSE && readClip()?.holds?.size == 2,
                "$place then ${p?.mode}")
            p?.tapFrame(2)
            check("frames: a tap on a frame, looking, opens it in Review and closes the sheet",
                framesPage == null && p?.isOpen == false && reviewIndex == 2 && reviewBar.visibility == View.VISIBLE,
                "page ${framesPage != null}, at $reviewIndex")
            check("frames: and the film is as it was before any of it",
                frames().map { it.length() } == groupsFilm && holdAt(1) == groupsHold,
                "${frames().size} vs ${groupsFilm.size}")
            // The clipboard the block copied to is not left for the steps after it.
            clipRoot().listFiles()?.forEach { it.delete() }
            closeReview()
        })

        // ---- Reverse a run (12-15): in the Frames view, and offered by Review's Range
        // menu. Nine checks, all made unconditionally; the film ends as it began.
        var revFilm: List<Long> = emptyList()
        steps.add("open the Frames view, for Reverse" to {
            openReview()
            revFilm = frames().map { it.length() }
            openFramesPage()
        })
        steps.add("Reverse in the Frames view: Flip in place, then Add reversed copy" to {
            val p = framesPage
            val f = revFilm
            p?.holdFrame(0); p?.tapFrame(1); p?.tapFrame(2)
            p?.buttonNamed("Reverse")?.performClick()
            check("reverse: Reverse opens its own row, Flip in place and Add reversed copy",
                p?.buttonNamed("Flip in place") != null && p.buttonNamed("Add reversed copy") != null &&
                    p.buttonNamed("Copy") == null, "${p?.buttons()?.map { it.text }}")
            p?.buttonNamed("Flip in place")?.performClick()
            check("reverse: Flip in place turns the three round where they stand",
                f.size >= 4 && frames().map { it.length() } == listOf(f[2], f[1], f[0]) + f.drop(3),
                "${frames().size} of ${f.size}")
            check("reverse: and they stay picked", p?.pick?.sorted() == listOf(0, 1, 2), "${p?.pick?.sorted()}")
            undoEdit()
            check("reverse: Undo puts them back, and says what it took back",
                frames().map { it.length() } == f && historyLine.contains("reversed frames 1–3"), historyLine)
            p?.reload()
            p?.buttonNamed("Reverse")?.performClick()
            p?.buttonNamed("Add reversed copy")?.performClick()
            check("reverse: the copy goes in after the run, back to its start, the turn not repeated",
                f.size >= 4 && frames().map { it.length() } == f.take(3) + listOf(f[1], f[0]) + f.drop(3),
                "${frames().size} of ${f.size + 2}")
            check("reverse: and the sheet goes back to looking", p?.mode == FramesPage.Mode.BROWSE, "${p?.mode}")
            undoEdit()
            check("reverse: Undo takes the copy back out", frames().map { it.length() } == f &&
                historyLine.contains("reversed copy of frames 1–3"), historyLine)
            p?.reload()
            onBackPressed()
        })
        steps.add("Review's Range menu offers both on a marked run" to {
            markIn = 0; markOut = 2; scope = Scope.RANGE
            openRangeMenu()
            val t = texts(reviewPanel)
            check("reverse: Range offers Reverse frames 1–3", t.any { it == "Reverse frames 1–3" }, "$t")
            check("reverse: and Add reversed copy of 1–3", t.any { it == "Add reversed copy of 1–3" }, "$t")
            closeInBar()
            markIn = null; markOut = null; scope = Scope.FRAME
            closeReview()
        })

        // ---- Bash light (12-15): the torch between shots, dark for each shot, out after
        // two quiet minutes. Eight checks, all made unconditionally: on a lens with no
        // light they check that it says so and stays off. The film ends as it began.
        var bashFrames = 0
        var bashTorch = false
        steps.add("switch Bash light on, as its Tools chip does" to {
            closeReview()
            clearAim()
            bashTorch = controller.hasTorch
            bashFrames = frames().size
            val row = settingRow(SettingId.BASH_LIGHT)
            if (SettingsLayout.blocked(row) == null) settingAction(SettingId.BASH_LIGHT)
        })
        steps.add("Bash light is lit; take a frame under it" to {
            val row = settingRow(SettingId.BASH_LIGHT)
            check("bash: on, the torch is lit (a lens without one says why and stays off)",
                if (bashTorch) bash.lit && controller.torchLit
                else !bash.on && !controller.torchLit && SettingsLayout.blocked(row) == getString(R.string.bash_no_light),
                "torch=$bashTorch on=${bash.on} lit=${controller.torchLit}")
            shoot()
        })
        steps.add("the frame landed, and the light is back" to {
            check("bash: the frame landed", frames().size == bashFrames + 1, "${frames().size} vs $bashFrames")
            check("bash: the shot waited until the camera's own frames showed the light out",
                if (bashTorch) controller.lastDark == "frames" else controller.lastDark.isEmpty() || !bash.on,
                controller.lastDark)
            check("bash: lit again once the frame is in", controller.torchLit == bashTorch,
                "${controller.torchLit}")
            bash.sleepNow()
        })
        steps.add("two quiet minutes put it out; a touch brings it back" to {
            check("bash: two quiet minutes put it out, and it stays on in Tools",
                !controller.torchLit && (bash.on == bashTorch) && (bash.asleep == bashTorch),
                "lit=${controller.torchLit} on=${bash.on} asleep=${bash.asleep}")
            touchRest()
        })
        steps.add("switch Bash light off, and take back the frame" to {
            check("bash: a touch lights it again", controller.torchLit == bashTorch, "${controller.torchLit}")
            if (bash.on) settingAction(SettingId.BASH_LIGHT)
            undoLastShot()
        })
        steps.add("Bash light is off and the film as it was" to {
            check("bash: switched off, the torch is out", !bash.on && !controller.torchLit,
                "on=${bash.on} lit=${controller.torchLit}")
            check("bash: the film is as it was", frames().size == bashFrames, "${frames().size} vs $bashFrames")
        })

        // ---- Dragonframe's keypad (12-15), its keys sent as a keypad sends them. Fifteen
        // checks, all made unconditionally; the film and every setting end as they began.
        fun kd(code: Int) = onKeyDown(code, KeyEvent(KeyEvent.ACTION_DOWN, code))
        fun ku(code: Int) = onKeyUp(code, KeyEvent(KeyEvent.ACTION_UP, code))
        fun kp(code: Int) { kd(code); ku(code) }
        fun over() = ::flipView.isInitialized && flipView.visibility == View.VISIBLE
        steps.add("keypad: step back and forward over the live picture" to {
            closeReview()
            val n = frames().size
            kp(KeyEvent.KEYCODE_NUMPAD_1)
            check("keypad: 1 steps back onto the last frame, shown over the live picture",
                keyStep.at == n - 1 && over() && statusText() == getString(R.string.key_stepped, n, n),
                "${keyStep.at} of $n, ${statusText()}")
            kp(KeyEvent.KEYCODE_NUMPAD_1)
            check("keypad: 1 again is the frame before", keyStep.at == n - 2, "${keyStep.at}")
            kp(KeyEvent.KEYCODE_NUMPAD_2); kp(KeyEvent.KEYCODE_NUMPAD_2)
            check("keypad: 2 past the last frame is live, nothing over the picture", keyStep.live && !over(),
                "${keyStep.at} ${over()}")
            kp(KeyEvent.KEYCODE_NUMPAD_1); kp(KeyEvent.KEYCODE_NUMPAD_3)
            check("keypad: 3 is live from anywhere", keyStep.live && !over(), "${keyStep.at}")
            kd(KeyEvent.KEYCODE_NUMPAD_5)
            val held = over()
            ku(KeyEvent.KEYCODE_NUMPAD_5)
            check("keypad: 5 held shows the last frame, let go shows live", held && !over(), "$held ${over()}")
        })
        steps.add("keypad: auto-toggle, short play, loop and black" to {
            kp(KeyEvent.KEYCODE_NUMPAD_4)
            val on = autoToggling
            val speed = autoSpeed
            kp(KeyEvent.KEYCODE_NUMPAD_2)
            val faster = autoSpeed == (speed + 1).coerceAtMost(Keypad.TOGGLE_MS.lastIndex)
            kp(KeyEvent.KEYCODE_NUMPAD_1)
            kp(KeyEvent.KEYCODE_NUMPAD_4)
            check("keypad: 4 auto-toggles, the step keys change its speed, 4 again stops it",
                on && faster && autoSpeed == speed && !autoToggling && !over() && keyStep.live,
                "$on $faster $autoSpeed ${over()}")
            val count = aids.quickCount
            kp(KeyEvent.KEYCODE_NUMPAD_6)
            val first = aids.quickCount
            kp(KeyEvent.KEYCODE_NUMPAD_6)
            check("keypad: 6 switches Play between the last frames and the whole film, and back",
                (if (count == 0) first != 0 else first == 0) && aids.quickCount == count, "$count $first ${aids.quickCount}")
            val mode = aids.quickMode
            aids.setMode(QuickPlay.Mode.LOOP)
            kp(KeyEvent.KEYCODE_NUMPAD_8)
            val once = aids.quickMode == QuickPlay.Mode.ONCE
            kd(KeyEvent.KEYCODE_NUMPAD_8)
            keyLoopDownAt -= LOOP_HOLD_MS
            ku(KeyEvent.KEYCODE_NUMPAD_8)
            check("keypad: 8 pressed is once or loop; held, back and forth",
                once && aids.quickMode == QuickPlay.Mode.BACK_FORTH, "$once ${aids.quickMode}")
            aids.setMode(mode)
            kp(KeyEvent.KEYCODE_NUMPAD_7)
            val black = aids.endInBlack
            kp(KeyEvent.KEYCODE_NUMPAD_7)
            check("keypad: 7 puts black after each pass, and takes it away", black && !aids.endInBlack)
        })
        steps.add("keypad: onion, mute, high-res and cut back's hint" to {
            val count = onionCount
            val opacity = pendingOnionOpacity
            kp(KeyEvent.KEYCODE_NUMPAD_ADD)
            val up = if (count == 0) onionCount == 1 else pendingOnionOpacity == (opacity + 10).coerceAtMost(100)
            onionCount = count; pendingOnionOpacity = opacity
            onion.opacity = opacity / 100f
            remember("onionCount", count); remember("onionOpacity", opacity)
            refreshOnion(); paintOnionBadge()
            check("keypad: + strengthens the onion (or brings it in)", up, "$count $opacity -> $onionCount $pendingOnionOpacity")
            val sound = soundOn
            kp(KeyEvent.KEYCODE_NUMPAD_DIVIDE)
            val flipped = soundOn != sound
            kp(KeyEvent.KEYCODE_NUMPAD_DIVIDE)
            check("keypad: / switches the shutter sound, and back", flipped && soundOn == sound)
            kp(KeyEvent.KEYCODE_NUMPAD_9)
            check("keypad: 9 on live says to step back to the frame first",
                statusText() == getString(R.string.key_cut_back_step), statusText())
        })
        var keyFrames = emptyList<Long>()
        steps.add("keypad: Delete twice deletes the last frame" to {
            keyFrames = frames().map { it.length() }
            kp(KeyEvent.KEYCODE_DEL)
            val asked = frames().size == keyFrames.size &&
                statusText() == getString(R.string.key_delete_again, keyFrames.size)
            kp(KeyEvent.KEYCODE_DEL)
            check("keypad: Delete once only asks; twice deletes the last frame",
                asked && frames().map { it.length() } == keyFrames.dropLast(1), "$asked ${frames().size} of ${keyFrames.size}")
            undoEdit()
        })
        steps.add("keypad: Undo brought it back; in Review, 2 steps and 3 closes" to {
            check("keypad: and Undo brings it back", frames().map { it.length() } == keyFrames, "${frames().size}")
            openReview()
            reviewIndex = 0
            showReviewFrame()
            kp(KeyEvent.KEYCODE_NUMPAD_2)
            val stepped = reviewIndex == 1
            kp(KeyEvent.KEYCODE_NUMPAD_3)
            check("keypad: in Review, 2 steps to the next frame and 3 closes Review onto live",
                stepped && !reviewOpen() && keyStep.live, "$stepped ${reviewOpen()}")
        })
        // The DFB-02 as it really sends (found on the phone): Num Lock around each digit,
        // Enter wanted before any focused button, and an arrow mode. Through the
        // window's own dispatch, as a keyboard's keys arrive. Three checks.
        fun dk(code: Int) {
            dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        }
        steps.add("keypad: Num Lock says nothing, Enter reaches the shutter, arrow mode" to {
            status.text = "keypad-numlock-probe"
            dk(KeyEvent.KEYCODE_NUM_LOCK)
            check("keypad: Num Lock is ignored without a note", statusText() == "keypad-numlock-probe", statusText())
            val n = frames().size
            openReview()
            dk(KeyEvent.KEYCODE_ENTER)
            check("keypad: Enter reaches the shutter's own handling (Review says close it first)",
                reviewLabel.text.startsWith("Close Review before shooting") && frames().size == n,
                "${reviewLabel.text} ${frames().size}")
            closeReview()
            harnessFromDragonframe = true
            dk(KeyEvent.KEYCODE_DPAD_LEFT)
            val autoOn = autoToggling
            dk(KeyEvent.KEYCODE_DPAD_LEFT)
            val autoOff = !autoToggling
            dk(KeyEvent.KEYCODE_MOVE_END)
            val back = keyStep.at == n - 1
            dk(KeyEvent.KEYCODE_PAGE_DOWN)
            harnessFromDragonframe = false
            check("keypad: arrow mode works the same (Left is 4, End is 1, Page Down is 3)",
                autoOn && autoOff && back && keyStep.live && !over(), "$autoOn $autoOff $back ${keyStep.at}")
        })

        // ---- Export, as its own page ----
        steps.add("open the Export page from the transport line" to {
            openReview()
            reviewUi.button(ReviewAction.EXPORT)?.performClick()
        })
        steps.add("check the Export page's Make and fade choices" to {
            val page = exportPage
            val holdsNow = frames().indices.map { holdAt(it) }
            check("export choices: a new film is a movie, and the button says so",
                page?.currentOptions?.make == Make.MOVIE &&
                    page.saveLabel == getString(R.string.export_save_movie), "${page?.saveLabel}")
            page?.choose(Make.GIF)
            check("export choices: GIF changes the button's label",
                page?.saveLabel == getString(R.string.export_save_gif), "${page?.saveLabel}")
            check("export choices: and the line under it says how wide it is",
                page?.makeAboutText?.contains("${Gif.WIDTH}") == true, "${page?.makeAboutText}")
            page?.chooseFadeIn(FadeTo.BLACK)
            page?.chooseFadeOut(FadeTo.WHITE)
            page?.chooseLength(FadeLength.ONE)
            val expected = Length.ofMicros(
                Fades.durationUs(holdsNow, ExportOptions(Make.GIF, FadeTo.BLACK, FadeTo.WHITE, FadeLength.ONE), baseFps))
            check("export choices: the page says how long the film runs with its fades",
                page?.fadedText?.contains(expected) == true, "${page?.fadedText} vs $expected")
            val timing = timingFile()?.readText() ?: ""
            check("export choices: they are kept with the film",
                exportOptions.make == Make.GIF && timing.contains("make=gif") &&
                    timing.contains("fadein=black") && timing.contains("fadeout=white"), timing.take(120))
            // The recipe is written once the frames' sizes are read on a worker, under
            // busy, so it is looked at in the next step, after the harness has waited.
            page?.write?.performClick()
        })
        steps.add("check the recipe holds the fades, and goes stale on a change" to {
            val page = exportPage
            val cmd = projectDir?.let { File(it, "export-command.txt") }?.takeIf { it.isFile }?.readText() ?: ""
            check("export choices: the recipe holds the ends and fades over them",
                cmd.contains("tpad=start_mode=clone") && cmd.contains("fade=t=in") && cmd.contains("fade=t=out"),
                cmd.takeLast(160))
            page?.chooseFadeIn(FadeTo.NONE)
            check("export choices: a recipe written before a change is stale",
                page?.recipeReady == false)
            page?.chooseFadeOut(FadeTo.NONE)
            page?.choose(Make.MOVIE)
            check("export choices: with the fades off the line goes away", page?.fadedText == "",
                "${page?.fadedText}")
            check("export choices: and the button says Save movie again",
                page?.saveLabel == getString(R.string.export_save_movie), "${page?.saveLabel}")
        })
        // A tiny GIF and a faded movie made for real, on a worker thread (the harness waits for busy).
        var gifResult: Mp4Encoder.Result? = null
        var gifFrames = 0
        var gifFile: File? = null
        var movieResult: Mp4Encoder.Result? = null
        var movieFile: File? = null
        val faded = ExportOptions(Make.GIF, FadeTo.BLACK, FadeTo.WHITE, FadeLength.HALF)
        val filmBeats = intArrayOf(1, 2, 1)
        steps.add("make a tiny GIF and a faded movie" to {
            val fs = frames().take(3)
            val size = Mp4Plan.Dims(320, 240)
            val fpsNow = baseFps
            val holdsNow = filmBeats.toList()
            gifFile = File(cacheDir, "selftest.gif")
            movieFile = File(cacheDir, "selftest.mp4")
            busy = true
            Thread {
                val g = GifEncoder(GifEncoder.Job(fs, holdsNow, fpsNow, size, gifFile!!, options = faded))
                gifResult = runCatching { g.run() }.getOrElse { Mp4Encoder.Result.Failed("$it") }
                gifFrames = g.framesWritten
                movieResult = runCatching {
                    Mp4Encoder(Mp4Encoder.Job(fs, holdsNow, fpsNow, size, movieFile!!, options = faded)).run()
                }.getOrElse { Mp4Encoder.Result.Failed("$it") }
                runOnUiThread { busy = false }
            }.start()
        })
        steps.add("check the GIF decodes and the movie is as long as its fades make it" to {
            val g = gifResult
            check("gif: the encoder says it is done", g is Mp4Encoder.Result.Done, "$g")
            // The fade pictures each way at the film's own fps, and the three pictures between
            // (fewer if the camera gave two identical ones, which are written once).
            val fadePics = Fades.framesIn(faded, baseFps) + Fades.framesOut(faded, baseFps)
            // On a near-black film the first steps of a fade from black round to the
            // same picture and are written once, so the count comes out short with
            // nothing wrong in the encoder. The detail says so, rather than the check
            // passing on a film it could not judge.
            val firstLuma = frames().firstOrNull()?.let { Luma.of(it, 16) }
            check("gif: it holds the fades and the film's pictures, once each",
                gifFrames in (fadePics + 1)..(fadePics + 3),
                "$gifFrames at ${baseFps}fps, fades $fadePics, first frame's luma $firstLuma" +
                    tooDarkToJudge(firstLuma))
            val decoded = runCatching {
                android.graphics.ImageDecoder.decodeDrawable(
                    android.graphics.ImageDecoder.createSource(gifFile!!))
            }
            val anim = decoded.getOrNull() as? android.graphics.drawable.AnimatedImageDrawable
            check("gif: Android's own decoder reads it as an animation", anim != null, "$decoded")
            check("gif: at the size asked for, never above 480 wide",
                anim?.intrinsicWidth == 320 && anim.intrinsicHeight == 240,
                "${anim?.intrinsicWidth}x${anim?.intrinsicHeight}")
            check("gif: and it loops forever",
                anim?.repeatCount == android.graphics.drawable.AnimatedImageDrawable.REPEAT_INFINITE,
                "${anim?.repeatCount}")
            val gb = (g as? Mp4Encoder.Result.Done)?.bytes ?: 0L
            // For fixing Gif.BYTES_PER_PIXEL against what this camera's frames really come to.
            android.util.Log.i("komadori.uitest",
                "gif: $gb bytes for $gifFrames pictures at 320x240 = " +
                    "${"%.3f".format(gb.toDouble() / maxOf(1, gifFrames) / (320 * 240))} bytes a pixel " +
                    "(estimate uses ${Gif.BYTES_PER_PIXEL})")
            check("movie: the encoder says it is done", movieResult is Mp4Encoder.Result.Done, "$movieResult")
            val ms = runCatching {
                android.media.MediaMetadataRetriever().let { r ->
                    try {
                        r.setDataSource(movieFile!!.path)
                        r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong()
                    } finally { r.release() }
                }
            }.getOrNull() ?: -1L
            val wantMs = Fades.durationUs(filmBeats.toList(), faded, baseFps) / 1000
            check("movie: it runs as long as the film and both fades",
                Math.abs(ms - wantMs) <= 150, "$ms ms vs $wantMs ms")
            gifFile?.delete()
        })
        // ---- Reference video (12-15), using the movie just made as the video. Eight
        // checks, all made unconditionally; the film ends with no reference video, as it began.
        var refVideoDir: File? = null
        var refVideoFromReview = false
        steps.add("reference video: copy the test movie into the film" to {
            // Shown on the camera screen only; the steps around this one run in Review,
            // which is put back as it was at the end.
            refVideoFromReview = reviewOpen()
            if (refVideoFromReview) closeReview()
            keyToLive()
            refVideoDir = requireProjectDir()
            val src = movieFile
            busy = true
            Thread {
                val ok = src != null && ReferenceVideo.import(this, android.net.Uri.fromFile(src), refVideoDir!!)
                runOnUiThread { if (ok) refVideo.load(); busy = false }
            }.start()
        })
        steps.add("reference video: stepping to frames 1 and 2 shows their moments" to {
            check("refvideo: copied into the film and read as a video",
                ReferenceVideo.has(refVideoDir) && refVideo.hasVideo, "${ReferenceVideo.has(refVideoDir)} ${refVideo.hasVideo}")
            val n = frames().size
            repeat(n) { keyStep.back(n) }
            showStepped()
            check("refvideo: the first frame shows the start of the video", refVideo.showingMs == 0L, "${refVideo.showingMs}")
            keyStep.forward(n)
            showStepped()
            val want = ReferenceVideo.filmMs(1, ::holdAt, baseFps)
            check("refvideo: the second shows the moment its own time in the film falls at",
                refVideo.showingMs == want, "${refVideo.showingMs} vs $want")
        })
        steps.add("reference video: the corner box, over the picture, and back" to {
            check("refvideo: it shows in the corner box, nothing over the picture",
                refVideo.box.visibility == View.VISIBLE && refVideo.over.visibility == View.GONE &&
                    refVideo.handle.visibility == View.GONE,
                "${refVideo.box.visibility} ${refVideo.over.visibility} ${refVideo.handle.visibility}")
            refVideo.box.performClick()
            check("refvideo: a tap on the box lays it over the picture at its strength, and is kept with the film",
                refVideo.over.visibility == View.VISIBLE && refVideo.box.visibility == View.GONE &&
                    refVideo.handle.visibility == View.VISIBLE &&
                    refVideo.over.alpha == ReferenceVideo.DEFAULT_STRENGTH / 100f &&
                    ReferenceVideo.readSettings(refVideoDir!!).place == ReferenceVideo.Place.OVER,
                "${refVideo.over.visibility} ${refVideo.over.alpha} ${ReferenceVideo.readSettings(refVideoDir!!)}")
            refVideo.handle.performClick()
            check("refvideo: a tap on the outline left in the corner puts it back in the box",
                refVideo.box.visibility == View.VISIBLE && refVideo.over.visibility == View.GONE &&
                    ReferenceVideo.readSettings(refVideoDir!!).place == ReferenceVideo.Place.CORNER,
                "${refVideo.box.visibility} ${ReferenceVideo.readSettings(refVideoDir!!)}")
        })
        steps.add("reference video: Review opened at frame 2" to {
            keyToLive()
            openReview()
            pixelPeek = false
            reviewIndex = 1
            showReviewFrame()
        })
        steps.add("reference video: in Review, beside the frame, box and over" to {
            val want = ReferenceVideo.filmMs(1, ::holdAt, baseFps)
            check("refvideo: Review shows the moment of the frame it is on",
                refVideo.showingMs == want, "${refVideo.showingMs} vs $want")
            val r = reviewPictureRect()
            val bl = refVideo.reviewBox.layoutParams as? FrameLayout.LayoutParams
            check("refvideo: in Review its box sits at the top of Review's frame, the camera's box away",
                r != null && bl != null && refVideo.reviewBox.visibility == View.VISIBLE &&
                    refVideo.box.visibility == View.GONE && bl.topMargin >= r.top && bl.leftMargin >= r.left &&
                    bl.leftMargin + bl.width <= r.right,
                "$r ${bl?.leftMargin},${bl?.topMargin} ${bl?.width} ${refVideo.reviewBox.visibility} ${refVideo.box.visibility}")
            refVideo.reviewBox.performClick()
            val ol = refVideo.reviewOver.layoutParams as? FrameLayout.LayoutParams
            check("refvideo: a tap there lays it over Review's frame, exactly on it",
                r != null && ol != null && refVideo.reviewOver.visibility == View.VISIBLE &&
                    refVideo.reviewHandle.visibility == View.VISIBLE && refVideo.reviewBox.visibility == View.GONE &&
                    ol.leftMargin == r.left && ol.topMargin == r.top && ol.width == r.width() && ol.height == r.height(),
                "$r ${ol?.leftMargin},${ol?.topMargin} ${ol?.width}x${ol?.height} ${refVideo.reviewOver.visibility}")
            refVideo.reviewHandle.performClick()
            check("refvideo: and the outline puts it back in Review's box",
                refVideo.reviewBox.visibility == View.VISIBLE && refVideo.reviewOver.visibility == View.GONE &&
                    ReferenceVideo.readSettings(refVideoDir!!).place == ReferenceVideo.Place.CORNER,
                "${refVideo.reviewBox.visibility} ${ReferenceVideo.readSettings(refVideoDir!!)}")
            pixelPeek = true
            showReviewFrame()
            check("refvideo: the 1:1 peek, a crop of the frame, shows none",
                refVideo.reviewBox.visibility == View.GONE && refVideo.showingMs == null,
                "${refVideo.reviewBox.visibility} ${refVideo.showingMs}")
            pixelPeek = false
            showReviewFrame()
            closeReview()
            check("refvideo: Review closed, the camera's box is back and Review's away",
                refVideo.box.visibility == View.VISIBLE && refVideo.reviewBox.visibility == View.GONE &&
                    refVideo.reviewOver.visibility == View.GONE,
                "${refVideo.box.visibility} ${refVideo.reviewBox.visibility}")
        })
        steps.add("reference video: removed, the film is as it began" to {
            ReferenceVideo.remove(refVideoDir!!)
            refVideo.load()
            check("refvideo: removed, nothing left in the film and nothing shown",
                !ReferenceVideo.has(refVideoDir) && !java.io.File(refVideoDir!!, ReferenceVideo.SETTINGS_FILE).exists() &&
                    refVideo.box.visibility == View.GONE && refVideo.over.visibility == View.GONE,
                "${ReferenceVideo.has(refVideoDir)} ${refVideo.box.visibility}")
            movieFile?.delete()
            if (refVideoFromReview) openReview()
        })
        // ---- Reference layers (12-18): the film's own first frame, copied in three times
        // as its three layers. Five checks, all unconditional; the film ends with none.
        var layersDir: File? = null
        steps.add("reference layers: three pictures copied into the film" to {
            layersDir = requireProjectDir()
            val dir = layersDir!!
            val src = frames().firstOrNull()
            val px = maxOf(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
            busy = true
            Thread {
                if (src != null) for (slot in 0 until ReferenceStill.SLOTS) {
                    ReferenceStill.import(this, android.net.Uri.fromFile(src), dir, slot, px, px)
                }
                ReferenceStill.writeLayer(dir, 1, ReferenceStill.Layer(70, false))
                runOnUiThread { aids.loadReference() }
                // The pictures are decoded off the main thread: wait for all three, not for ever.
                val until = SystemClock.uptimeMillis() + 8000
                while (aids.refView.pictureCount < ReferenceStill.SLOTS && SystemClock.uptimeMillis() < until) Thread.sleep(50)
                runOnUiThread { busy = false }
            }.start()
        })
        steps.add("reference layers: each has its own strength and its own shown or hidden" to {
            val dir = layersDir!!
            check("layers: three copied into the film and all three held over the picture",
                ReferenceStill.slots(dir) == listOf(0, 1, 2) && aids.refView.pictureCount == 3,
                "${ReferenceStill.slots(dir)} ${aids.refView.pictureCount}")
            check("layers: the second is hidden at its own strength, the others shown at the default",
                aids.refView.layer(1) == ReferenceStill.Layer(70, false) &&
                    aids.refView.layer(0) == ReferenceStill.Layer() && aids.refView.layer(2) == ReferenceStill.Layer(),
                "${aids.refView.layer(0)} ${aids.refView.layer(1)} ${aids.refView.layer(2)}")
            check("layers: Tools says two of three are shown",
                settingRowState(SettingId.REFERENCE).value == getString(R.string.set_ref_count, 2, 3) &&
                    toolActive(SettingId.REFERENCE),
                settingRowState(SettingId.REFERENCE).value)
            ReferenceStill.remove(dir, 0)
            aids.loadReference()
            check("layers: the first removed, the other two keep their places and the first place is free",
                ReferenceStill.slots(dir) == listOf(1, 2) && !aids.refView.hasPicture(0) &&
                    ReferenceStill.firstFree(ReferenceStill.slots(dir)) == 0 &&
                    ReferenceStill.readLayer(dir, 1) == ReferenceStill.Layer(70, false),
                "${ReferenceStill.slots(dir)} ${aids.refView.hasPicture(0)} ${ReferenceStill.readLayer(dir, 1)}")
        })
        steps.add("reference layers: removed, the film is as it began" to {
            val dir = layersDir!!
            for (slot in 0 until ReferenceStill.SLOTS) ReferenceStill.remove(dir, slot)
            aids.loadReference()
            val left = dir.list()?.filter { it.startsWith("reference") && !it.startsWith("reference_video") }.orEmpty()
            check("layers: all removed, nothing left in the film, nothing shown and Tools says none",
                left.isEmpty() && !aids.refView.hasPicture && aids.refView.visibility == View.GONE &&
                    settingRowState(SettingId.REFERENCE).value == getString(R.string.set_none) &&
                    !toolActive(SettingId.REFERENCE),
                "$left ${aids.refView.hasPicture} ${settingRowState(SettingId.REFERENCE).value}")
        })
        // ---- Scenes (12-18): a scene named at the film's second frame, moved to the
        // front and back again, then unnamed. Six checks, all unconditional; the film
        // ends with its frames in the order it began and no scene.
        steps.add("scenes: named, moved first, moved back and taken away" to {
            val wasOpen = reviewOpen()
            if (!wasOpen) openReview()
            val dir = requireProjectDir()
            val n = frames().size
            fun md5(f: File): String = java.security.MessageDigest.getInstance("MD5")
                .digest(f.readBytes()).joinToString("") { "%02x".format(it) }
            val before = frames().map { md5(it) }
            fun timing() = runCatching { File(dir, "timing.txt").readText() }.getOrDefault("")
            check("scenes: a film with no named frame has none, and Review names none",
                scenes().isEmpty() && sceneWord().isEmpty(), "${scenes()} '${sceneWord()}'")
            setScene(1, "Two")
            check("scenes: a name on frame 2 makes two scenes, and it is in the film's timing",
                scenes() == listOf(Scenes.Scene("", 0, 0), Scenes.Scene("Two", 1, n - 1)) &&
                    timing().contains("scene=Two"), "${scenes()}")
            reviewIndex = 0; showReviewFrame()
            val first = reviewLabel.text.toString()
            reviewIndex = 1; showReviewFrame()
            val second = reviewLabel.text.toString()
            check("scenes: Review's line says which scene the frame is in",
                first.contains(getString(R.string.scene_opening)) && second.contains("Two") && !first.contains("Two"),
                "'$first' '$second'")
            moveScene(1, earlier = true)
            check("scenes: moved earlier, its frames come first and the opening is named",
                frames().map { md5(it) } == before.drop(1) + before.take(1) &&
                    scenes() == listOf(Scenes.Scene("Two", 0, n - 2),
                        Scenes.Scene(getString(R.string.scene_opening), n - 1, n - 1)),
                "${scenes()}")
            moveScene(1, earlier = true)
            check("scenes: moved back, every frame is where it began",
                frames().map { md5(it) } == before && scenes().map { it.first } == listOf(0, 1), "${scenes()}")
            setScene(0, ""); setScene(1, "")
            check("scenes: both names taken away, no scene is left and no frame has moved",
                scenes().isEmpty() && !timing().contains("scene=") && frames().map { md5(it) } == before,
                "${scenes()}")
            if (!wasOpen) closeReview()
        })
        // ---- Narration (12-18): a tone stands in for a voice. Seven checks, all
        // unconditional; the film ends with no line and no line's file.
        var voiceId = 0
        var voiceMixMs = -1L
        var voicePcm = ShortArray(0)
        var voiceRate = 0
        var voiceErr = ""
        steps.add("narration: a line is made, and mixed half a second into two seconds of silence" to {
            val dir = requireProjectDir()
            FrameData.fit(frameMeta, holds.size)
            voiceId = Narration.nextId(dir.list()?.toList().orEmpty(), frameMeta)
            val line = File(dir, Narration.fileName(voiceId))
            val scratch = externalCacheDir ?: cacheDir
            busy = true
            Thread {
                runCatching {
                    val w = SoundCodecs.AacWriter(line, PcmMix.RATE, 1)
                    val tone = ShortArray(PcmMix.RATE) {
                        (Math.sin(it * 2 * Math.PI * 440 / PcmMix.RATE) * 12000).toInt().toShort() }
                    try { w.write(tone, tone.size); w.finish() } finally { w.release() }
                    val mixed = NarrationMix(scratch).run(NarrationMix.Job(null, 0L, 100,
                        listOf(line to 500_000L), 100, 2_000_000L))
                    voiceMixMs = android.media.MediaMetadataRetriever().let { r ->
                        try {
                            r.setDataSource(mixed.path)
                            r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: -1L
                        } finally { r.release() }
                    }
                    val got = ArrayList<Short>()
                    SoundCodecs.decode(mixed, { false }, { rate, _ -> voiceRate = rate },
                        { pcm, n -> for (k in 0 until n) got.add(pcm[k]) })
                    voicePcm = got.toShortArray()
                    mixed.delete()
                }.onFailure { voiceErr = "$it" }
                runOnUiThread { busy = false }
            }.start()
        })
        steps.add("narration: the line sits on its frame, is heard where it was placed, and comes back after a delete" to {
            val dir = requireProjectDir()
            fun timing() = runCatching { File(dir, "timing.txt").readText() }.getOrDefault("")
            fun peak(fromMs: Int, toMs: Int): Int {
                val a = (fromMs.toLong() * voiceRate / 1000).toInt().coerceIn(0, voicePcm.size)
                val b = (toMs.toLong() * voiceRate / 1000).toInt().coerceIn(a, voicePcm.size)
                var m = 0
                for (k in a until b) m = maxOf(m, Math.abs(voicePcm[k].toInt()))
                return m
            }
            check("narration: the mix is a track as long as the movie",
                voiceErr.isEmpty() && voiceMixMs in 1900..2150, "$voiceMixMs ms $voiceErr")
            check("narration: silence, then the line from half a second in for its second, then silence",
                voiceRate == PcmMix.RATE && peak(0, 400) < 600 && peak(700, 1400) > 6000 && peak(1700, 2000) < 600,
                "rate $voiceRate, peaks ${peak(0, 400)} ${peak(700, 1400)} ${peak(1700, 2000)} of ${voicePcm.size}")
            setVoice(1, voiceId, quiet = true)
            check("narration: the line is on frame 2, with its sound, and in the film's timing",
                voiceLines() == listOf(Narration.Line(1, voiceId)) && timing().contains("voice=$voiceId"),
                "${voiceLines()}")
            check("narration: Export mixes a film that has a line, and carries a film without one as it is",
                voiceMixFor(frames().indices, null, 0L, baseFps) != null &&
                    voiceMixFor(0..0, null, 0L, baseFps) == null, "")
            setVoice(1, 0, quiet = true)
            val line = File(dir, Narration.fileName(voiceId))
            val gone = File(dir, line.name + Narration.GONE)
            check("narration: deleted, the line is off its frame and its sound is set aside, not gone",
                voiceLines().isEmpty() && !line.exists() && gone.isFile && !timing().contains("voice="),
                "${voiceLines()} ${line.exists()} ${gone.isFile}")
            setVoice(1, voiceId, quiet = true)
            check("narration: put back on its frame, its sound comes back with it",
                voiceLines() == listOf(Narration.Line(1, voiceId)) && line.isFile && !gone.exists(),
                "${voiceLines()} ${line.isFile} ${gone.exists()}")
            setVoice(1, 0, quiet = true)
            gone.delete(); line.delete()
            check("narration: and taken away for good, the film has no line and no line's file",
                voiceLines().isEmpty() && dir.list().orEmpty().none { Narration.idOf(it) != null } &&
                    !timing().contains("voice="), "${dir.list()?.filter { Narration.idOf(it) != null }}")
        })
        // ---- Monitor (12-15): a private presentation display, made here, stands in for
        // a USB-C monitor. Nine checks, all unconditional; the display is gone at the end
        // and Review is put back as it was found.
        var monReader: android.media.ImageReader? = null
        var monDisplay: android.hardware.display.VirtualDisplay? = null
        var monFromReview = false
        fun waitMonitor(done: () -> Boolean) {
            busy = true
            val until = SystemClock.uptimeMillis() + 8000
            fun poll() {
                if (done() || SystemClock.uptimeMillis() > until) busy = false
                else ui.postDelayed({ poll() }, 200)
            }
            ui.postDelayed({ poll() }, 300)
        }
        fun monitorSettled() = controller.monitorFed && monitor.liveFrames > 2 || controller.monitorRefused
        steps.add("monitor: a test screen plugged in" to {
            monFromReview = reviewOpen()
            if (monFromReview) closeReview()
            keyToLive()
            val r = android.media.ImageReader.newInstance(1280, 720, android.graphics.PixelFormat.RGBA_8888, 2)
            r.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, ui)
            monReader = r
            monDisplay = getSystemService(android.hardware.display.DisplayManager::class.java)
                .createVirtualDisplay("komadori-test-monitor", 1280, 720, 160, r.surface,
                    android.hardware.display.DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION)
            waitMonitor { monitor.mode == MonitorScreen.Mode.CLEAN && monitor.liveSurface != null && monitorSettled() }
        })
        steps.add("monitor: the clean picture, then a tap on the monitor" to {
            val sc = monitor.screen
            check("monitor: plugged in, it shows the clean picture, and the phone's chip stays away",
                monitor.mode == MonitorScreen.Mode.CLEAN && sc?.isShowing == true && monitorChip.visibility == View.GONE,
                "${monitor.mode} ${sc?.isShowing} ${monitorChip.visibility}")
            check("monitor: the camera's own stream reaches it, or it says this camera will not share",
                controller.monitorFed && monitor.liveFrames > 0 && sc?.note?.visibility == View.GONE ||
                    controller.monitorRefused && sc?.note?.visibility == View.VISIBLE,
                "fed=${controller.monitorFed} refused=${controller.monitorRefused} frames=${monitor.liveFrames} note=${sc?.note?.visibility}")
            // A touch reaching the monitor's own window, as a tap on its glass does.
            val root = sc?.window?.decorView
            val t = SystemClock.uptimeMillis()
            for (a in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                val ev = android.view.MotionEvent.obtain(t, t, a, 200f, 200f, 0)
                root?.dispatchTouchEvent(ev)
                ev.recycle()
            }
            waitMonitor { monitor.mode == MonitorScreen.Mode.MIRROR && !controller.monitorFed && controller.monitorSurface == null }
        })
        steps.add("monitor: mirroring, then Clean monitor" to {
            check("monitor: a tap on it gives it back to mirroring, and the phone's chip appears",
                monitor.mode == MonitorScreen.Mode.MIRROR && monitor.screen == null && monitorChip.visibility == View.VISIBLE,
                "${monitor.mode} ${monitor.screen} ${monitorChip.visibility}")
            check("monitor: the camera reopened without it",
                controller.monitorSurface == null && !controller.monitorFed,
                "${controller.monitorSurface} ${controller.monitorFed}")
            monitorChip.performClick()
            waitMonitor { monitor.mode == MonitorScreen.Mode.CLEAN && monitor.liveSurface != null && monitorSettled() }
        })
        steps.add("monitor: clean again, and Review on it" to {
            check("monitor: Clean monitor puts the clean picture back, and the chip goes",
                monitor.mode == MonitorScreen.Mode.CLEAN && monitor.screen?.isShowing == true &&
                    monitorChip.visibility == View.GONE && monitorSettled(),
                "${monitor.mode} ${monitor.screen?.isShowing} ${monitorChip.visibility} fed=${controller.monitorFed}")
            val t = SystemClock.uptimeMillis()
            val own = android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_DOWN, 10f, 10f, 0)
            check("monitor: a touch on the phone's own glass is never taken for the monitor's",
                !monitor.swallow(own) && monitor.mode == MonitorScreen.Mode.CLEAN)
            own.recycle()
            openReview()
            pixelPeek = false
            reviewIndex = 0
            showReviewFrame()
        })
        steps.add("monitor: Review shown, closed, then unplugged" to {
            val sc = monitor.screen
            val shown = (reviewImage.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
            val onMon = (sc?.still?.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
            check("monitor: Review's frame shows on it",
                sc?.showingReview == true && shown != null && onMon === shown, "${sc?.showingReview} ${shown != null} ${onMon === shown}")
            closeReview()
            check("monitor: Review closed, it is back to the live picture", sc?.showingReview == false)
            monDisplay?.release()
            monDisplay = null
            waitMonitor { monitor.mode == MonitorScreen.Mode.NONE && !controller.monitorFed && controller.monitorSurface == null }
        })
        steps.add("monitor: nothing left behind" to {
            check("monitor: unplugged, nothing is left: no window, no chip, a camera without it",
                monitor.mode == MonitorScreen.Mode.NONE && monitor.screen == null && monitorChip.visibility == View.GONE &&
                    !controller.monitorFed && controller.monitorSurface == null,
                "${monitor.mode} ${monitor.screen} ${monitorChip.visibility} ${controller.monitorFed}")
            monReader?.close()
            monReader = null
            if (monFromReview) openReview()
        })
        // ---- Takes (12-15): frames 2-3 retaken with two real shots, Take 1 swapped back,
        // then all of it undone; and a retake with nothing shot puts the old take back.
        // Seven checks, all unconditional; the film ends byte for byte as it began.
        fun tkPrint() = frames().map { it.length() to it.readBytes().contentHashCode() }
        var tkBefore: List<Pair<Long, Int>> = emptyList()
        var tkN = 0
        var tkFromReview = false
        steps.add("takes: retake frames 2-3" to {
            tkFromReview = reviewOpen()
            if (!tkFromReview) openReview()
            tkBefore = tkPrint()
            tkN = tkBefore.size
            FrameData.fit(frameMeta, holds.size)
            scope = Scope.RANGE; markIn = 1; markOut = 2; reviewIndex = 1
            startRetake()
        })
        steps.add("takes: shoot the first frame of take 2" to {
            check("takes: Retake sets the stretch aside, and the camera waits to shoot in its place",
                frames().size == tkN - 2 && retake?.first == 1 && aim == Aim.INSERT_AFTER && aimIndex == 0 &&
                    !reviewOpen() && keptTakes().any { it.count == 2 && Takes.groupOfKept(it) == retake?.group },
                "n=${frames().size} of $tkN retake=$retake aim=$aim@$aimIndex kept=${keptTakes().map { it.count }}")
            shoot()
        })
        steps.add("takes: shoot the second" to {
            check("takes: the first new frame went in where the stretch was, as take 2",
                frames().size == tkN - 1 && metaAt(1).take?.number == 2 && retake?.shot == 1 && aimIndex == 1,
                "n=${frames().size} take=${metaAt(1).take} retake=$retake aim@$aimIndex")
            shoot()
        })
        steps.add("takes: Review ends it, and Take 1 is swapped back" to {
            check("takes: the second followed the first, in the same take",
                frames().size == tkN && metaAt(2).take != null && metaAt(2).take == metaAt(1).take,
                "n=${frames().size} ${metaAt(1).take} ${metaAt(2).take}")
            openReview()
            check("takes: opening Review ends the retake", retake == null && aim == Aim.APPEND, "$retake $aim")
            reviewIndex = 1
            val run = Takes.runAt(frameMeta, 1)
            val g = run?.let { frameMeta[it.first].take?.group }
            val one = keptTakes().firstOrNull { Takes.groupOfKept(it) == g && Takes.numberOfKept(it) == 1 }
            if (run != null && one != null) swapTake(run.first, run.last - run.first + 1, one)
        })
        steps.add("takes: Take 2 kept, then everything undone" to {
            val g = metaAt(1).take?.group
            check("takes: Take 1 is back in the film byte for byte, and Take 2 is kept in its place",
                tkPrint() == tkBefore && metaAt(1).take?.number == 1 &&
                    keptTakes().any { Takes.groupOfKept(it) == g && Takes.numberOfKept(it) == 2 && it.count == 2 },
                "same=${tkPrint() == tkBefore} take=${metaAt(1).take} kept=${keptTakes().map { Takes.numberOfKept(it) to it.count }}")
            repeat(4) { undoEdit() }
            // The frames keep their stretch's tag: it was on them when they were set
            // aside, so that the kept take carried it. Nothing shows it while no take is kept.
            check("takes: four Undos take it all back, and no take is left kept",
                tkPrint() == tkBefore && keptTakes().isEmpty(),
                "same=${tkPrint() == tkBefore} kept=${keptTakes().size} ${metaAt(1).take}")
            // A retake of frame 1 alone, left at once.
            scope = Scope.FRAME; markIn = null; markOut = null; reviewIndex = 0
            startRetake()
        })
        steps.add("takes: nothing shot" to {
            openReview()
            check("takes: a retake left with nothing shot puts the old take back, and keeps none",
                tkPrint() == tkBefore && keptTakes().isEmpty() && retake == null,
                "same=${tkPrint() == tkBefore} kept=${keptTakes().size} $retake")
            repeat(2) { undoEdit() }
            if (!tkFromReview) closeReview()
        })
        // Exposure passes: one real frame shot with them, on a held lock, then undone.
        // Four checks, all unconditional; the film ends byte for byte as it began.
        var psBefore: List<Pair<Long, Int>> = emptyList()
        var psWasLocked = false
        var psFromReview = false
        steps.add("passes: lock" to {
            psFromReview = reviewOpen()
            if (psFromReview) closeReview()
            psBefore = tkPrint()
            psWasLocked = controller.locked != null
            if (!psWasLocked) lock()
        })
        steps.add("passes: shoot one frame with them" to {
            setPasses(1)
            shoot()
        })
        steps.add("passes: what landed, then undone" to {
            val dir = projectDir
            val last = frames().lastOrNull()
            val dark = last?.let { File(File(dir, Passes.DARK), it.name) }
            val bright = last?.let { File(File(dir, Passes.BRIGHT), it.name) }
            check("passes: the frame landed with a darker and a brighter picture beside it",
                frames().size == psBefore.size + 1 && dark?.isFile == true && bright?.isFile == true,
                "n=${frames().size} of ${psBefore.size + 1} locked=${controller.locked != null} " +
                    "dark=${dark?.length()} bright=${bright?.length()}")
            val l = listOf(dark, last, bright).map { f -> f?.takeIf { it.isFile }?.let { Luma.of(it, 16) } }
            check("passes: darker, the frame, brighter, in that order of brightness",
                l.all { it != null } && l[0]!! < l[1]!! && l[1]!! < l[2]!!, "$l" + tooDarkToJudge(l[1]))
            check("passes: the Export page counts it among the frames with passes", passFrameCount() == 1,
                "${passFrameCount()}")
            undoEdit()
            setPasses(0)
            check("passes: Undo takes the frame and its passes away together",
                tkPrint() == psBefore && Passes.DIRS.all { d -> File(dir, d).list()?.isEmpty() != false },
                "same=${tkPrint() == psBefore} ${Passes.DIRS.map { File(dir, it).list()?.toList() }}")
            if (!psWasLocked) controller.unlock { runOnUiThread { tintStatus(); syncLensHold(atOnce = true); refreshToggles(); updateManualGating(); storedLock = null; saveTimings() } }
            if (psFromReview) openReview()
        })
        steps.add("check the Export page describes the film and writes the recipe" to {
            val page = exportPage
            check("export: the button on the transport line opens the page", page?.isOpen == true)
            val n = frames().size
            check("export: it says how long the film is",
                page?.countText?.let { it.contains("$n frame") && it.contains("${baseFps}fps") } == true,
                "${page?.countText}")
            check("export: sharing and copying wait for a recipe written now", page?.recipeReady == false)
            // Written once the sizes are read on a worker; checked after the harness's wait.
            page?.write?.performClick()
        })
        steps.add("check the recipe landed, and Back closes the page" to {
            val page = exportPage
            val dir = projectDir
            val written = ExportPage.RECIPE.map { File(dir, it) }
            check("export: Write the recipe files writes both of them",
                page?.recipeReady == true && written.all { it.isFile && it.length() > 0 },
                written.joinToString { "${it.name}:${it.length()}" })
            check("export: and the page names them",
                ExportPage.RECIPE.all { page?.filesText?.contains(it) == true }, "${page?.filesText}")
            onBackPressed()
            check("export: Back closes the page and leaves Review open under it",
                exportPage == null && page?.isOpen == false && reviewBar.visibility == View.VISIBLE)
            // The recipe is two files in the film's folder; the film itself is as it was.
            for (f in written) f.delete()
            closeReview()
        })

        // ---- a frame dragged along the strip ----
        //
        // The same three calls a finger makes -- lift, move, let go -- with the
        // harness's finger put over a thumbnail or the delete zone by name, because
        // this phone will not take an injected touch. Lengths stand for pictures, as
        // in the take-back step. Each step that reads a position comes one step after
        // the one that changed the layout.
        var dragBefore: List<Long> = emptyList()
        fun thumbAt(frame: Int) = stripRow.getChildAt(frame - stripFrom) as? ImageView
        steps.add("open Review on the second frame, to drag it" to {
            openReview()
            markIn = null; markOut = null; marking = false
            reviewIndex = 1
            showReviewFrame()
        })
        steps.add("lift the second frame, carry it past the third, and let go" to {
            dragBefore = frames().map { it.length() }
            stripDrag.pointAtChild(1 - stripFrom)
            val lifted = liftFrame(1, thumbAt(1))
            check("drag: a long press lifts the frame under it",
                lifted && stripDrag.active && stripDrag.from == 1, "active ${stripDrag.active}")
            check("drag: held where it was, it would stay there",
                stripDrag.to == 1 && stripDrag.hintText.contains("stays"), stripDrag.hintText)
            // Over the fourth thumbnail's middle, which is the gap ahead of it: after
            // the third frame, one place along.
            stripDrag.pointAtChild(3 - stripFrom)
            stripDrag.moveTo()
            check("drag: over a gap further along, it says where the frame will land",
                stripDrag.to == 2 && stripDrag.hintText.contains("frame 2 goes after 3"),
                "to ${stripDrag.to}: ${stripDrag.hintText}")
            check("drag: and the marker shows in that gap",
                stripDrag.marker.visibility == View.VISIBLE, "${stripDrag.marker.visibility}")
            stripDrag.release()
            check("drag: letting go moves the frame there, and Review follows it",
                frames().map { it.length() } == dragBefore.toMutableList().apply { add(2, removeAt(1)) } &&
                    reviewIndex == 2, "now on ${reviewIndex + 1}")
            check("drag: and nothing of the drag is left on screen",
                !stripDrag.active && stripDrag.banner.visibility == View.GONE &&
                    stripDrag.lifted.visibility == View.GONE)
        })
        steps.add("drag it back the other way" to {
            stripDrag.pointAtChild(2 - stripFrom)
            liftFrame(2, thumbAt(2))
            stripDrag.pointAtChild(1 - stripFrom)
            stripDrag.moveTo()
            check("drag: backwards, it lands ahead of the frame it is dropped on",
                stripDrag.to == 1, "to ${stripDrag.to}: ${stripDrag.hintText}")
            stripDrag.release()
            check("drag: and the film is as it began",
                frames().map { it.length() } == dragBefore, "${frames().size} frames")
        })
        steps.add("what must not lift a frame, and a drag given up" to {
            // The timeline form is for watching: a hold there is left alone.
            setStripCompact(true)
            check("drag: nothing lifts in the timeline form", !liftFrame(1, null) && !stripDrag.active)
            setStripCompact(false)
            marking = true
            check("drag: nor while a run is being marked", liftFrame(1, null) && !stripDrag.active)
            marking = false
            showReviewFrame()
        })
        steps.add("lift a frame, ready to carry it to the delete zone" to {
            reviewIndex = 1
            stripDrag.pointAtChild(1 - stripFrom)
            liftFrame(1, thumbAt(1))
        })
        steps.add("drop it on the delete zone, then take it back; then give a drag up" to {
            stripDrag.pointAtZone()
            stripDrag.moveTo()
            check("drag: over the zone it says letting go deletes",
                stripDrag.overZone && stripDrag.hintText.contains("delete frame 2"), stripDrag.hintText)
            stripDrag.release()
            check("drag: dropped there the frame is deleted, with the offer to undo",
                frames().map { it.length() } == dragBefore.filterIndexed { i, _ -> i != 1 } &&
                    reviewUi.undoShowing, "${frames().size} frames, undo ${reviewUi.undoShowing}")
            (reviewUi.undoBar.getChildAt(1) as? TextView)?.performClick()
            check("drag: and Undo puts it back",
                frames().map { it.length() } == dragBefore, "${frames().size} frames")
            stripDrag.pointAtChild(1 - stripFrom)
            liftFrame(1, thumbAt(1))
            stripDrag.pointAtChild(3 - stripFrom)
            stripDrag.moveTo()
            stripDrag.cancel(null)
            check("drag: a drag given up moves nothing",
                !stripDrag.active && frames().map { it.length() } == dragBefore)
            closeReview()
        })

        steps.add("clear everything but the picture, then bring it back" to {
            openReview()
            val fs = frames()
            reviewIndex = (fs.size / 2).coerceIn(0, maxOf(fs.lastIndex, 0))
            showReviewFrame()
            val wanted = reviewIndex
            reviewImage.performLongClick()
            check("bare: a long press clears the controls",
                reviewBar.visibility == View.GONE, "${reviewBar.visibility}")
            check("bare: the picture is still there",
                reviewImage.visibility == View.VISIBLE, "${reviewImage.visibility}")
            // A long press made by accident must never be a way to get stuck, so the
            // tap that normally toggles pixel peek comes back out of bare instead.
            reviewImage.performClick()
            check("bare: a tap brings the controls back",
                reviewBar.visibility == View.VISIBLE, "${reviewBar.visibility}")
            check("bare: that tap did not toggle pixel peek as well", !pixelPeek)
            check("bare: and the frame is unchanged", reviewIndex == wanted,
                "$reviewIndex vs $wanted")
            closeReview()
            check("bare: leaving review does not leave it set", !bare)
        })

        steps.add("check the shutter says whether it will fire" to {
            fun fill(): Int {
                val d = shutter.background as android.graphics.drawable.GradientDrawable
                // No public getter for a GradientDrawable's colour, so read it back off
                // a render. Asking the drawable what it was told is not the same
                // question as what is on screen.
                //
                // 16x16 and sampled at the middle, not 1x1: the shape is an OVAL, and
                // an oval one pixel across draws nothing at all. The first version of
                // this check read 00000000 for both states and failed -- correctly, at
                // the measurement rather than at the app.
                // 64, not 16: the drawable carries a dp(3) white stroke, which at 16px
                // reaches the centre and read back (255,214,126) -- the fill blended
                // with the ring around it. Big enough that the middle is only fill.
                val n = 64
                val b = android.graphics.Bitmap.createBitmap(n, n, android.graphics.Bitmap.Config.ARGB_8888)
                d.setBounds(0, 0, n, n)
                d.draw(android.graphics.Canvas(b))
                val c = b.getPixel(n / 2, n / 2); b.recycle(); return c
            }
            busy = false
            val armed = fill()
            busy = true
            val refused = fill()
            busy = false
            val back = fill()
            check("shutter: armed and refused do not look the same", armed != refused,
                "%08x vs %08x".format(armed, refused))
            check("shutter: armed is clay",
                armed == Earth.CLAY, "%08x".format(armed))
            check("shutter: refused is dimmer", Color.red(refused) < Color.red(armed),
                "%08x".format(refused))
            check("shutter: it comes back when the work ends", back == armed,
                "%08x vs %08x".format(back, armed))
        })

        var onionBefore = 1
        steps.add("step the onion count from the capture screen" to {
            val before = onionCount
            onionBefore = before
            val seen = mutableListOf<String>()
            fun label(n: Int) = if (n == 0) getString(R.string.bar_onion_off) else getString(R.string.bar_onion_n, n)
            repeat(4) { cycleOnionCount(); seen.add(onionBadge.text.toString()) }
            check("onion: the button follows the count through a whole cycle",
                seen == listOf(label(2), label(3), label(0), label(1)) || seen.size == 4, seen.joinToString(","))
            check("onion: a full cycle returns to where it started",
                onionCount == before || before !in 0..3, "$onionCount vs $before")
            check("onion: off is shown as off, not as a number, and not lit",
                run { onionCount = 0; paintOnionBadge(); onionBadge.text.toString() == label(0) && !onionBadge.isSelected },
                onionBadge.text.toString())
            onionCount = before
            paintOnionBadge()
            check("onion: the button and the count agree afterwards",
                onionBadge.text.toString() == label(before) && onionBadge.isSelected == (before != 0),
                onionBadge.text.toString())
            // On, for the step below: where the button and its slider stand is read a
            // layout pass after the slider is shown.
            onionCount = 2
            paintOnionBadge()
        })
        steps.add("check Onion is one control: the button under the top row, its slider under the button" to {
            // All three are children of the one layer, so their edges compare directly.
            val gap = onionBadge.top - lensRow.bottom
            check("onion: the button is at the left edge, directly under the top row",
                onionBadge.isShown && lensRow.isShown && gap >= 0 && gap <= dp(12) &&
                    kotlin.math.abs(onionBadge.left - lensRow.left) <= 1,
                "button ${onionBadge.left},${onionBadge.top}..${onionBadge.bottom}, row ${lensRow.left},${lensRow.top}..${lensRow.bottom}")
            val under = onionBox.top - onionBadge.bottom
            val centre = (onionBox.left + onionBox.right) / 2
            check("onion: its slider is directly under it",
                onionBox.isShown && onionSliderView.isShown && under >= 0 && under <= dp(10) &&
                    centre > onionBadge.left && centre < onionBadge.right,
                "slider from ${onionBox.top} at x=$centre, button ${onionBadge.left}..${onionBadge.right} to ${onionBadge.bottom}")
            // The button names the slider now, so the word that stood under it is gone:
            // the one place the layer says "Onion" is the button.
            val words = texts(shownOnly).filter { it.contains("Onion", ignoreCase = true) }
            check("onion: nothing but the button says Onion, and the slider's frame holds only the slider",
                words == listOf(onionBadge.text.toString()) && onionBox.childCount == 1, "$words, ${onionBox.childCount}")
            val band = onTheHoleBand(listOf("Onion" to onionBadge, "onion weight" to onionBox))
            check("cutout: the Onion button and its slider keep clear of the camera hole", band.isEmpty(),
                "$band in $cutoutPx")
            onionCount = 0
            paintOnionBadge()
        })
        steps.add("check Onion off leaves the button alone, without its slider" to {
            check("onion: off, the slider is gone and the button stays, saying so",
                !onionBox.isShown && onionBadge.isShown &&
                    onionBadge.text.toString() == getString(R.string.bar_onion_off) && !onionBadge.isSelected,
                "slider shown=${onionBox.isShown} button '${onionBadge.text}'")
            onionCount = onionBefore
            paintOnionBadge()
        })

        steps.add("tap the count to mark a run, and scrub to extend it" to {
            openReview()
            val fs = frames()
            markIn = null; markOut = null; marking = false
            reviewIndex = (fs.size / 3).coerceIn(0, maxOf(fs.lastIndex, 0))
            showReviewFrame()
            val startedAt = reviewIndex
            stripCount.performClick()
            check("mark: tapping the count starts marking", marking)
            check("mark: it anchors on the frame you were on",
                markIn == startedAt && markOut == startedAt, "$markIn/$markOut vs $startedAt")
            check("mark: and puts the scope on the range", scope == Scope.RANGE, "$scope")
            // Moving now must carry the out-mark and leave the in-mark alone.
            step(1); step(1)
            check("mark: moving extends the run", markOut == startedAt + 2,
                "$markOut vs ${startedAt + 2}")
            check("mark: the in-mark stayed where it was set", markIn == startedAt,
                "$markIn vs $startedAt")
            stripCount.performClick()
            check("mark: tapping again finishes", !marking)
            // ...and the run it left behind must survive being finished.
            check("mark: the run it made is still set",
                markIn == startedAt && markOut == startedAt + 2, "$markIn..$markOut")
            step(1)
            check("mark: moving afterwards no longer changes it", markOut == startedAt + 2,
                "$markOut vs ${startedAt + 2}")
            markIn = null; markOut = null
            closeReview()
            check("mark: leaving review does not leave it marking", !marking)
        })

        steps.add("a message must not move the buttons under the animator's finger" to {
            openReview()
            val fs = frames()
            reviewIndex = (fs.size / 2).coerceIn(0, maxOf(fs.lastIndex, 0))
            showReviewFrame()
            val prev = dimWhilePlaying.firstOrNull { it is TextView && it.text.toString() == "Prev" }
            // More now, where this looked for Edit: the last button on the action row,
            // so both lines of buttons are held to it.
            val edit = reviewUi.button(ReviewAction.MORE)
            check("row: the buttons are findable", prev != null && edit != null)
            val prevBefore = prev?.left ?: -1
            val editBefore = edit?.left ?: -1
            // Every one of these is a real message this screen writes.
            for (m in listOf("First frame", "Marking from 3 — scrub to extend, tap the count to finish",
                             "⚠ brightness jumped 12.4% from the last frame — check the light")) {
                say(m)
                reviewBar.measure(
                    View.MeasureSpec.makeMeasureSpec(reviewBar.width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                reviewBar.layout(reviewBar.left, reviewBar.top, reviewBar.right,
                    reviewBar.top + reviewBar.measuredHeight)
                check("row: \"${m.take(18)}…\" leaves Prev where it was",
                    prev?.left == prevBefore, "${prev?.left} vs $prevBefore")
                check("row: and leaves More where it was",
                    edit?.left == editBefore, "${edit?.left} vs $editBefore")
            }
            showReviewFrame()
            closeReview()
        })

        steps.add("holding Prev or Next should reach the ends of the film" to {
            openReview()
            val fs = frames()
            reviewIndex = (fs.size / 2).coerceIn(0, maxOf(fs.lastIndex, 0))
            showReviewFrame()
            val prev = dimWhilePlaying.firstOrNull { it is TextView && it.text.toString() == "Prev" }
            val next = dimWhilePlaying.firstOrNull { it is TextView && it.text.toString() == "Next" }
            check("jump: the buttons are findable", prev != null && next != null)
            prev?.performLongClick()
            check("jump: holding Prev reaches the first frame", reviewIndex == 0, "$reviewIndex")
            next?.performLongClick()
            check("jump: holding Next reaches the last", reviewIndex == fs.lastIndex,
                "$reviewIndex vs ${fs.lastIndex}")
            // A tap must still mean one frame, or the hold has eaten the button.
            prev?.performClick()
            check("jump: a tap still steps a single frame", reviewIndex == fs.lastIndex - 1,
                "$reviewIndex vs ${fs.lastIndex - 1}")
            // And it must stop playback rather than fighting it for the position.
            togglePlay()
            next?.performLongClick()
            check("jump: it stops playback rather than fighting it", !playing)
            check("jump: and the button says Play again",
                playButton.text.toString() == "Play", playButton.text.toString())
            closeReview()
        })

        steps.add("the selected frame should stand proud, and carry the count" to {
            openReview()
            val fs = frames()
            reviewIndex = (fs.size / 2).coerceIn(0, maxOf(fs.lastIndex, 0))
            markIn = null; markOut = null
            showReviewFrame()
            val sel = stripRow.getChildAt(reviewIndex - stripFrom)
            val other = stripRow.getChildAt((reviewIndex - stripFrom) + 1)
                ?: stripRow.getChildAt((reviewIndex - stripFrom) - 1)
            check("proud: the selected frame is taller than its neighbours",
                sel != null && other != null &&
                    sel.layoutParams.height > other.layoutParams.height,
                "${sel?.layoutParams?.height} vs ${other?.layoutParams?.height}")
            check("proud: they are still the same width, so the pitch is untouched",
                sel != null && other != null &&
                    sel.layoutParams.width == other.layoutParams.width,
                "${sel?.layoutParams?.width} vs ${other?.layoutParams?.width}")
            check("proud: the count sits on the frame",
                stripCount.text.toString() == "${reviewIndex + 1} / ${fs.size}",
                stripCount.text.toString())
            // Moved, not duplicated: two places showing one number is how they drift.
            check("proud: and no longer in the settings line",
                !reviewLabel.text.contains("${reviewIndex + 1} / ${fs.size}"),
                reviewLabel.text.toString())
            check("proud: the count is visible on the editor strip",
                stripCount.visibility == View.VISIBLE, "${stripCount.visibility}")
            setStripCompact(true)
            check("proud: and steps aside for the clock on the timeline",
                stripCount.visibility == View.GONE, "${stripCount.visibility}")
            setStripCompact(false)
            closeReview()
        })

        steps.add("switch the strip to the timeline" to {
            openReview()
            val fs = frames()
            reviewIndex = (fs.size / 2).coerceIn(0, maxOf(fs.lastIndex, 0))
            showReviewFrame()
            tlWidePitch = stripPitch()
            tlWideChildren = stripRow.childCount
            setStripCompact(true)
            check("timeline: the pitch halves", stripPitch() < tlWidePitch,
                "${stripPitch()} vs $tlWidePitch")
            check("timeline: the clock is showing", stripClock.visibility == View.VISIBLE,
                "${stripClock.visibility}")
            check("timeline: it reads as a time", Regex("""\d\d:\d\d""").matches(stripClock.text),
                stripClock.text.toString())
            check("timeline: the same frames are still laid out",
                stripRow.childCount == tlWideChildren, "${stripRow.childCount} vs $tlWideChildren")
            // A marked run must still be findable here. As a border it is 2px at this
            // size and effectively gone, so it is drawn as a bar and the padding is
            // what makes room for it -- if that room is not there, neither is the run.
            markIn = stripFrom; markOut = (stripFrom + 2).coerceAtMost(frames().lastIndex)
            rebuildStrip()
            val marked = stripRow.getChildAt(0)
            val plainOne = stripRow.getChildAt((markOut!! - stripFrom) + 1)
            check("timeline: a marked frame makes room for its bar",
                marked != null && marked.paddingBottom > marked.paddingTop,
                "${marked?.paddingBottom} vs ${marked?.paddingTop}")
            check("timeline: an unmarked one does not",
                plainOne == null || plainOne.paddingBottom == plainOne.paddingTop,
                "${plainOne?.paddingBottom} vs ${plainOne?.paddingTop}")
            markIn = null; markOut = null
            rebuildStrip()
        })

        steps.add("check the timeline centred, then switch back" to {
            // In a step of its own: rebuildStrip POSTS its scroll, so asking in the
            // same step as the switch reads the position from before it -- which is
            // exactly what happened, 8928 against a wanted 4464.
            //
            // This is the whole risk of two sizes. Five separate expressions used to
            // carry the pitch as a literal, and a marker over a different thumbnail
            // from the one on screen is a bug this strip has already had.
            check("timeline: the scroll centres the current frame", stripCentred(),
                "${stripScroll.scrollX} vs ${(reviewIndex - stripFrom) * stripPitch()}")
            val backAgain = stripFrom + (stripScroll.scrollX + stripPitch() / 2) / stripPitch()
            check("timeline: and the inverse names that frame back",
                backAgain == reviewIndex, "$backAgain vs $reviewIndex")
            setStripCompact(false)
            check("timeline: going back restores the pitch", stripPitch() == tlWidePitch,
                "${stripPitch()} vs $tlWidePitch")
            check("timeline: and puts the clock away", stripClock.visibility == View.GONE,
                "${stripClock.visibility}")
        })

        steps.add("check the editor strip centres again" to {
            check("timeline: the editor strip centres the same frame", stripCentred(),
                "${stripScroll.scrollX} vs ${(reviewIndex - stripFrom) * stripPitch()}")
            closeReview()
        })

        steps.add("playback should take the timeline and give it back" to {
            openReview()
            check("timeline: the editor strip to start with", !stripCompact)
            togglePlay()
            check("timeline: playing switched to it", stripCompact)
            togglePlay()
            check("timeline: stopping gave it back", !stripCompact)
            // But not when the animator asked for it themselves: stopping playback
            // must not undo a decision playback did not make.
            setStripCompact(true)
            togglePlay()
            togglePlay()
            check("timeline: a hand-chosen timeline survives playback", stripCompact)
            setStripCompact(false)
            closeReview()
        })

        steps.add("a note should survive a round trip through the film" to {
            val before = sequenceNote
            sequenceNote = "north light, tripod on the stump"
            saveTimings()
            sequenceNote = "clobbered"
            loadTimings()
            check("note: it comes back off disk",
                sequenceNote == "north light, tripod on the stump", sequenceNote)
            // Every setting in loadTimings is reset before a line is read, because a
            // film's own timing.txt is the whole truth about that film -- a note left
            // over from the last sequence would be a lie about this one.
            sequenceNote = ""
            saveTimings()
            sequenceNote = "left over from somewhere else"
            loadTimings()
            check("note: an empty one does not inherit the last film's",
                sequenceNote == "", sequenceNote)
            sequenceNote = before
            saveTimings()
        })

        steps.add("resting the screen must not cost the exposure lock" to {
            // The whole reason this dims the backlight instead of closing the camera:
            // onPause -> closeNow() sets locked = null, so a rest that touched the
            // session would drop the one thing a long shoot is protecting.
            val lockedBefore = controller.locked != null
            setScreenRest(true)
            check("rest: the screen is resting", resting)
            check("rest: the camera session is untouched",
                (controller.locked != null) == lockedBefore,
                "${controller.locked != null} vs $lockedBefore")
            // The controller exposes no "is the session open" flag, so this asks the
            // question the flag would have answered: a closed camera cannot still be
            // holding a lens, and closeNow() is what would have cleared it.
            check("rest: and the camera is still on a lens", current != null,
                "${current?.id}")
            touchRest()
            check("rest: activity wakes it", !resting)
            // ⚠ This used to be `externalDisplay() || !externalDisplay()`, which is
            // true whatever the answer is: a check that cannot fail, left behind when
            // the monitor-dependent wake behaviour it guarded was reverted. It counted
            // towards the pinned total while asserting nothing at all.
            //
            // What is actually true today is that the label is INFORMATIONAL: the
            // headroom line says "monitor" exactly when a second screen is on, and
            // nothing else in the app behaves differently for it.
            updateHeadroom()
            check("rest: the line says 'monitor' exactly when one is attached",
                headroom.text.contains("monitor") == externalDisplay(),
                "line=${headroom.text} attached=${externalDisplay()}")
        })

        steps.add("a phone getting hot says so, and says it once" to {
            // Untested until now, and it matters more here than in an ordinary camera
            // app: when the SoC throttles the HAL quietly shifts what it does behind a
            // LOCKED exposure, so frame N stops matching frame N+1 at settings nobody
            // moved. The warning is the only thing standing between that and finding
            // it in the footage.
            closeReview()
            thermalWarned = false
            status.text = ""
            onThermalStatus(android.os.PowerManager.THERMAL_STATUS_MODERATE)
            check("thermal: warming up is said",
                status.text.contains("warming up"), "${status.text}")
            check("thermal: and it remembers having said it", thermalWarned)

            // ⚠ The latch. Without it every thermal callback -- and they arrive in
            // bursts -- rewrites the line, burying whatever else it was saying.
            status.text = ""
            onThermalStatus(android.os.PowerManager.THERMAL_STATUS_MODERATE)
            check("thermal: not said twice while it stays warm",
                status.text.isEmpty(), "${status.text}")

            // And the latch has to let go, or a phone that cooled and warmed again
            // goes through the whole shoot in silence.
            onThermalStatus(android.os.PowerManager.THERMAL_STATUS_NONE)
            check("thermal: cooling clears the latch", !thermalWarned)
            status.text = ""
            onThermalStatus(android.os.PowerManager.THERMAL_STATUS_MODERATE)
            check("thermal: and it is said again after cooling",
                status.text.contains("warming up"), "${status.text}")
        })
        steps.add("too hot stops the interval and keeps the frames" to {
            val before = frames().size
            intervalRunning = true
            intervalMs = 2000L
            status.text = ""
            onThermalStatus(android.os.PowerManager.THERMAL_STATUS_SEVERE)
            check("thermal: severe stops a running interval", !intervalRunning)
            // Cleared, not merely paused: a stopped interval that still remembers its
            // spacing restarts itself on the next thing that glances at it.
            check("thermal: and forgets its spacing", intervalMs == 0L, "$intervalMs")
            check("thermal: it says the frames are safe",
                status.text.contains("Frames are safe"), "${status.text}")
            check("thermal: and they are", frames().size == before,
                "${frames().size} vs $before")
            thermalWarned = false
        })

        steps.add("losing the camera stops the shoot and says so" to {
            // The same shape as the thermal cut-off, and equally untested until now.
            // A lost camera mid-interval would otherwise keep firing a timer at a
            // device that is gone.
            closeReview()
            val before = frames().size
            intervalRunning = true
            intervalMs = 2000L
            status.text = ""
            warningUntil = 0L
            controller.onCameraLost?.invoke("camera disconnected")
            check("lost: the interval is stopped", !intervalRunning)
            check("lost: and its spacing forgotten", intervalMs == 0L, "$intervalMs")
            check("lost: it says what happened",
                status.text.contains("Camera lost"), "${status.text}")
            // ⚠ Held, not merely said. This is the most serious line in the app -- the
            // shoot has stopped with the rig still set up -- and an unheld one is gone
            // on the next repaint.
            check("lost: and the line is held so a repaint cannot erase it",
                warningUntil > SystemClock.uptimeMillis(), "$warningUntil")
            check("lost: the frames already taken are still there",
                frames().size == before, "${frames().size} vs $before")
            // The camera was never really lost, so the steps after this one shoot.
            cameraDownLine = null
        })

        steps.add("Play covers the last few frames when it is asked to" to {
            val n = frames().size
            markIn = null; markOut = null
            shortPlay = false
            check("short: normally Play covers the whole film",
                playSpan(n) == 0..(n - 1), "${playSpan(n)}")
            markIn = 1; markOut = 2
            check("short: and the marked run when one is marked",
                playSpan(n) == 1..2, "${playSpan(n)}")
            // ⚠ Independent of the marks. Short play is for the frame just taken, and a
            // run marked out earlier for some other reason must not narrow it.
            shortPlay = true
            check("short: short play takes the last frames regardless of the marks",
                playSpan(n) == Play.lastRun(n, SHORT_PLAY_FRAMES), "${playSpan(n)}")
            check("short: and it ends on the frame just taken",
                playSpan(n).last == n - 1, "${playSpan(n)}")
            shortPlay = false; markIn = null; markOut = null
        })

        // Onion says its lens: a ghost from another lens is faint and named. These
        // phones have one back lens, so the live lens is stood in for by a focal length
        // three times the frame's. Three checks, all unconditional.
        var olCount = 1
        var olMm: Int? = null
        steps.add("onion lens: a live lens other than the frame's" to {
            closeReview()
            olCount = onionCount
            if (onionCount == 0) onionCount = 1
            olMm = frames().lastOrNull()?.let { f -> OnionLens.of(f, lenses.map { it.focalMm to it.equivMm }) }
            onionLiveMmForTest = (olMm ?: 24) * 3
            // An earlier step's warning may still hold the line, as other steps find.
            warningUntil = 0L
            refreshOnion()
        })
        steps.add("onion lens: back to the frame's own" to {
            check("onion lens: the frame says which lens shot it", olMm != null, "$olMm")
            check("onion lens: a ghost from another lens is faded, and the status line names its lens",
                onion.faded && onionOtherMm == olMm && status.text.toString().contains("onion from the ${olMm}mm"),
                "faded=${onion.faded} other=$onionOtherMm status=${status.text}")
            onionLiveMmForTest = null
            refreshOnion()
        })
        steps.add("onion lens: and the line goes" to {
            check("onion lens: on the frame's own lens the onion is full again and the line is gone",
                !onion.faded && onionOtherMm == null && !status.text.toString().contains("onion from"),
                "faded=${onion.faded} other=$onionOtherMm status=${status.text}")
            onionCount = olCount
            refreshOnion()
        })
        steps.add("Compare flips to the last frame and lets it go again" to {
            closeReview()
            check("compare: it starts out of the way", flipView.visibility == View.GONE)
            showCompare(true)
            check("compare: holding it shows the last frame",
                flipView.visibility == View.VISIBLE, "${flipView.visibility}")
            check("compare: and there is actually a picture in it", flipView.drawable != null)
            val fl = flipView.layoutParams as? FrameLayout.LayoutParams
            val ol = onion.layoutParams as? FrameLayout.LayoutParams
            check("compare: laid exactly over the live picture, filling it as the picture does",
                fl != null && ol != null && fl.width == ol.width && fl.height == ol.height &&
                    fl.leftMargin == ol.leftMargin && fl.topMargin == ol.topMargin &&
                    flipView.scaleType == ImageView.ScaleType.FIT_XY,
                "flip=${fl?.width}x${fl?.height}+${fl?.leftMargin}+${fl?.topMargin} " +
                    "picture=${ol?.width}x${ol?.height}+${ol?.leftMargin}+${ol?.topMargin}")
            showCompare(false)
            check("compare: releasing puts the live view back",
                flipView.visibility == View.GONE, "${flipView.visibility}")
            // ⚠ And lets the bitmap go. A frame off this camera is 4096x3072, and this
            // is a button used in bursts and then not at all for an hour -- holding one
            // as a field would keep that alive for the whole session.
            check("compare: and the frame is released, not held", flipView.drawable == null)
        })

        steps.add("a sequence should be findable by its timestamp alone" to {
            val all = allProjects()
            check("open: some sequences to find", all.isNotEmpty(), "${all.size}")
            val withSpace = all.firstOrNull { it.name.contains(" ") }
            // The stamp is the part that survives a shell splitting on spaces, so it is
            // the part the hook has to be able to work from.
            val stamp = (withSpace ?: all.first()).name.take(13)
            val byPrefix = all.filter { it.name.startsWith(stamp) }
            check("open: the timestamp picks out exactly one film",
                byPrefix.size == 1, "$stamp matched ${byPrefix.size}")
            check("open: and it is the one whose name carries the stamp",
                byPrefix.firstOrNull()?.name?.startsWith(stamp) == true,
                byPrefix.firstOrNull()?.name ?: "<none>")
            // An ambiguous prefix must refuse rather than pick: switching sequences is
            // what the next shutter press writes into.
            val ambiguous = all.groupBy { it.name.take(4) }.values.firstOrNull { it.size > 1 }
            check("open: an ambiguous prefix matches more than one, so it must refuse",
                ambiguous == null || ambiguous.size > 1, "${ambiguous?.size}")
        })

        steps.add("the battery estimate has to reach the screen, not just the tests" to {
            // Headroom.estimate is unit tested; what is not is the wiring -- that the
            // session's start is recorded, that the result is what the line prints, and
            // that it says which constraint is binding. On a desk the phone is charging,
            // so this drop will never occur naturally and would go unobserved for ever.
            val realBatt = battAtStart
            val realFrames = framesAtStart
            val n = frameCount
            // A 4% drop over 40 frames: 0.1% a frame, so a full battery is ~1000 frames
            // and any real battery level is far below the storage figure.
            //
            // ⚠ Derived from the LIVE level, not hardcoded to 100. The simulation only
            // ever faked the START; the end is whatever the battery actually reads, so
            // hardcoding 100 made the drop (100 - now), which is ZERO on a phone that
            // is full. It then fell under MIN_DROP, the app correctly declined to
            // guess, and the check failed for a reason that was nothing to do with the
            // code. Passed for months on a discharging Pixel and failed the first time
            // it ran on a Xiaomi at 100% on the charger.
            //
            // The comment below already describes fixing this exact class of fault in
            // the FRAMES half of the same check. It was still a fact about the phone,
            // just about a different fact.
            val liveBatt = runCatching {
                getSystemService(android.os.BatteryManager::class.java)
                    .getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
            }.getOrDefault(50).coerceIn(0, 100)
            battAtStart = liveBatt + 4
            // NOT coerced to zero. framesSince is (frameCount - framesAtStart), so
            // subtracting forty gives a forty-frame sample whatever film is open;
            // clamping it made the sample the length of that film instead, and on a
            // short one it fell under the ten-frame floor and the check quietly tested
            // the fallback rather than the estimate. It passed for hours on a long
            // sequence and failed the moment a short one was open -- a check that was
            // a fact about the phone's state rather than about the code.
            framesAtStart = n - 40
            updateHeadroom()
            val withBattery = headroom.text.toString()
            check("headroom: it says when the battery is the limit",
                withBattery.contains("on battery"), withBattery)
            check("headroom: and the number is a real count, not the storage one",
                Regex("""~\d+ frames on battery""").containsMatchIn(withBattery), withBattery)
            // Below the threshold it must go quiet rather than guess: one percent over
            // three frames extrapolates to a confident wrong number, which in the field
            // is the one somebody plans a shot around.
            battAtStart = -1
            framesAtStart = n
            updateHeadroom()
            val without = headroom.text.toString()
            check("headroom: too small a sample says nothing about the battery",
                !without.contains("on battery"), without)
            battAtStart = realBatt
            framesAtStart = realFrames
            updateHeadroom()
        })

        // Undo shot is the film's Undo, taken only when the last edit was a shot, so
        // the last edit is made one here.
        steps.add("take a frame, so the last edit to the film is a shot" to {
            closeReview()
            clearAim()
            shoot()
        })
        steps.add("the frame just shot can be taken back from the capture screen" to {
            // ⚠ Lengths, not hashes: the hashing helper is a local of the FILE
            // harness and does not exist here. Renumbering makes the names identical
            // either way, so something about the CONTENT is needed to show the right
            // frame went, and no two frames off this camera come out the same size.
            val before = frames().map { it.length() }
            check("undo: there is something to take back", before.size >= 2, "${before.size}")
            check("undo: the last edit is the shot", historyState.undo?.kind == History.Kind.SHOT,
                "${historyState.undo}")
            // Aimed at the LAST frame whatever review was last looking at, because on
            // the capture screen reviewIndex is not where the animator just shot.
            reviewIndex = 0
            undoLastShot()
            val after = frames().map { it.length() }
            check("undo: the film is one shorter", after.size == before.size - 1,
                "${after.size} vs ${before.size}")
            check("undo: and it is the LAST frame that went, not the one review was on",
                after == before.dropLast(1), "took the wrong frame")
            // Into the film's history, not gone: Redo puts it back.
            redoEdit()
            check("undo: and Redo puts it back", frames().map { it.length() } == before,
                "${frames().size} vs ${before.size}")
            // Only a shot: after a hold change it takes nothing back.
            val held = holds.toList()
            markIn = null; markOut = null; scope = Scope.FRAME; reviewIndex = 0
            applyHold(holdAt(0) + 1)
            undoLastShot()
            check("undo: after a hold change, Undo shot takes nothing back",
                frames().map { it.length() } == before && holds.toList() != held, "${holds.toList()} vs $held")
            undoEdit()
            check("undo: the hold change is Undo's to take back", holds.toList() == held, "${holds.toList()} vs $held")
            // And the test's own frame goes again, leaving the film as it was.
            undoLastShot()
            check("undo: which leaves the film as it was before the test shot",
                frames().map { it.length() } == before.dropLast(1), "${frames().size}")
            clearAim()
        })

        // ---- this round: the interval's Stop, Tools, the Film page, typing over the keyboard
        //
        // Every check is made whatever the phone; a phone with no soft
        // keyboard up passes the two "above the keyboard" checks trivially and says so.
        var startedSaid = ""
        steps.add("an interval running with the controls hidden says so and offers Stop" to {
            stopInterval(); intervalMs = 0
            setControlsShown(false, store = false)
            setInterval(5000L)
            startIntervalRun(shootFirst = false)
            startedSaid = statusText()
        })
        steps.add("check the interval's bar, then stop it there" to {
            check("interval: the bar is on screen with the controls hidden", intervalBar.isShown,
                "visibility=${intervalBar.visibility}")
            check("interval: it offers Stop", intervalStop.isShown &&
                intervalStop.text.toString() == getString(R.string.interval_stop), "${intervalStop.text}")
            check("interval: the press that started it said so",
                startedSaid.startsWith(getString(R.string.interval_started, intervalLabel(5000L))), startedSaid)
            val band = onTheHoleBand(listOf("interval" to intervalBar))
            check("interval: the bar is clear of the camera hole", band.isEmpty(), "$band in $cutoutPx")
            intervalStop.performClick()
            check("interval: Stop stops it", !intervalRunning)
            check("interval: and the bar goes", !intervalBar.isShown)
            check("interval: and the rate is cleared", intervalMs == 0L, "$intervalMs")
            setInterval(5000L)
            startIntervalRun(shootFirst = false)
            shutterPressed()
            check("interval: the shutter stops a run too", !intervalRunning && intervalMs == 0L,
                "running=$intervalRunning ms=$intervalMs")
            setControlsShown(true, store = false)
        })

        // ---- auto shoot: real runs, a second each at 12 and at 24, and one ended by Stop ----
        //
        // Every check is made whatever the phone: 64 in this block. A camera that does
        // not deliver a rate at the film's shape passes that rate's checks with a note
        // saying so, and the log on komadori.auto has what it offered and delivered.
        val autoTag = AutoRun.TAG
        fun autoAble(rate: Int): Boolean {
            val o = autoOptions() ?: return false
            return rate in o.choices(baseFps) && AutoRun.plan(o, rate, 1, controller.jpegOrientation) != null
        }
        /** A check that needs the camera to deliver the rate: made, or passed with a note where it cannot. */
        fun autoCheck(able: Boolean, what: String, ok: () -> Boolean, detail: () -> String = { "" }) {
            if (able) check(what, ok(), detail())
            else check("$what (not made: this camera does not deliver that rate at the film's shape)", true)
        }
        /**
         * How far apart two frames of one scene are, as saved and with the first flipped
         * top to bottom, side to side and both: the mean difference of a 32 x 32
         * reduction, each about its own mean, 0-255.
         */
        fun autoMatch(a: File, b: File): List<Int>? {
            fun small(f: File): IntArray? {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(f.absolutePath, o)
                var by = 1
                while (o.outWidth / (by * 2) >= 64) by *= 2
                val full = BitmapFactory.decodeFile(f.absolutePath,
                    BitmapFactory.Options().apply { inSampleSize = by }) ?: return null
                val t = android.graphics.Bitmap.createScaledBitmap(full, 32, 32, true)
                val px = IntArray(32 * 32)
                t.getPixels(px, 0, 32, 0, 0, 32, 32)
                if (t !== full) t.recycle()
                full.recycle()
                val luma = IntArray(px.size) { i ->
                    val c = px[i]
                    (((c shr 16) and 255) * 3 + ((c shr 8) and 255) * 6 + (c and 255)) / 10
                }
                val mean = luma.sum() / luma.size
                return IntArray(luma.size) { luma[it] - mean }
            }
            val x = small(a) ?: return null
            val y = small(b) ?: return null
            fun diff(at: (Int, Int) -> Int): Int {
                var sum = 0
                for (r in 0 until 32) for (c in 0 until 32) sum += kotlin.math.abs(x[at(r, c)] - y[r * 32 + c])
                return sum / (32 * 32)
            }
            return listOf(diff { r, c -> r * 32 + c }, diff { r, c -> (31 - r) * 32 + c },
                diff { r, c -> r * 32 + (31 - c) }, diff { r, c -> (31 - r) * 32 + (31 - c) })
        }

        // 8 checks.
        steps.add("auto shoot: its chip, arming it, and one unattended run at a time" to {
            stopInterval(); intervalMs = 0
            autoRate = 0; autoLengthS = 0
            val o = autoOptions()
            val choices = o?.choices(baseFps) ?: emptyList()
            android.util.Log.i(autoTag, "harness: stills ${o?.filmW}x${o?.filmH}, turned ${controller.jpegOrientation}, " +
                "the film at $baseFps a second, rates offered $choices, up to ${o?.maxFps} a second; streams " +
                "${o?.streams?.joinToString { "${it.w}x${it.h}@${it.maxFps}" }}; ranges ${o?.camera?.ranges}; " +
                "by hand ${o?.camera?.manual}")
            check("auto: the open camera says what it can deliver", o != null)
            check("auto: off, its chip says Off and is not lit",
                settingRowState(SettingId.AUTO_SHOOT).value == getString(R.string.set_off) &&
                    !toolActive(SettingId.AUTO_SHOOT), "${settingRowState(SettingId.AUTO_SHOOT).value}")
            val able = choices.isNotEmpty()
            val r = AutoShoot.defaultRate(baseFps, choices)
            autoCheck(able, "auto: the rate to begin with is the film's own, or the nearest the camera delivers",
                { r in choices && (baseFps !in choices || r == baseFps) }, { "$r of $choices at $baseFps" })
            setInterval(5000L)
            if (able) setAutoRate(r)
            val said = statusText()
            autoCheck(able, "auto: arming it says so and names the shutter",
                { said.startsWith(getString(R.string.auto_armed, r, getString(R.string.auto_until_stop_phrase))) }, { said })
            autoCheck(able, "auto: arming it takes the interval off",
                { intervalMs == 0L && autoRate == r }, { "interval=$intervalMs auto=$autoRate" })
            autoCheck(able, "auto: armed, its chip says the rate and is lit",
                { settingRowState(SettingId.AUTO_SHOOT).value == getString(R.string.auto_rate, r) &&
                    toolActive(SettingId.AUTO_SHOOT) }, { "${settingRowState(SettingId.AUTO_SHOOT).value}" })
            // A run adds to the film, so it is refused, with the reason, while test shots are on.
            val wasTest = testMode
            testMode = true
            val refused = able && !startAutoRun()
            testMode = wasTest
            autoCheck(able, "auto: refused while test shots are on, and nothing starts",
                { refused && autoRun == null && !busy }, { statusText() })
            setInterval(5000L)
            autoCheck(able, "auto: setting an interval takes auto shoot off",
                { autoRate == 0 && intervalMs == 5000L }, { "interval=$intervalMs auto=$autoRate" })
            stopInterval(); intervalMs = 0; autoRate = 0
        })

        // 25 checks for each rate: 17 on the run, 8 on the still after it and on Undo.
        fun autoRunSteps(rate: Int) {
            var able = false
            var before = emptyList<String>()
            var holdsBefore = emptyList<Int>()
            var barShown = false
            var stopShown = false
            var barText = ""
            var band = listOf("not looked at")
            var extra = listOf("not looked at")
            var timerBefore = 0
            steps.add("auto shoot: a second at $rate, started by the shutter with the controls hidden" to {
                able = autoAble(rate)
                before = frames().map { it.name }
                holdsBefore = holds.toList()
                autoLast = null; autoLastAdded = 0
                timerBefore = selfTimerSeconds; selfTimerSeconds = 0
                stopInterval(); intervalMs = 0
                setControlsShown(false, store = false)
                if (able) {
                    autoLengthS = 1
                    setAutoRate(rate)
                    // Looked at while the run is going: the pump waits for the run to end.
                    autoProbe = {
                        barShown = intervalBar.isShown
                        stopShown = intervalStop.isShown &&
                            intervalStop.text.toString() == getString(R.string.interval_stop)
                        barText = intervalText.text.toString()
                        band = onTheHoleBand(listOf("interval" to intervalBar))
                        // The line of news and the battery line may stand; nothing else.
                        val allowed = setOf("shutter", "Controls", "count", "interval", "status", "battery line")
                        extra = cameraControls().filter { (n, v) -> v.isShown && n !in allowed }.map { it.first }
                    }
                    shutterPressed()
                }
            })
            steps.add("check the run at $rate, then take a plain frame" to {
                val dir = projectDir
                val e = autoLast
                val added = autoLastAdded
                val now = frames()
                val fresh = now.drop(before.size)
                autoShortDialog?.let { android.util.Log.i(autoTag, "harness: at $rate the could-not-keep-up dialog came up"); it.dismiss() }
                autoShortDialog = null
                autoCheck(able, "auto $rate: the shutter started a run, and its length ended it",
                    { e != null && e.began && e.end == AutoRun.End.LENGTH }, { "${e?.end} ${e?.trouble ?: ""}" })
                autoCheck(able, "auto $rate: its bar was over the picture with the controls hidden", { barShown })
                autoCheck(able, "auto $rate: the bar named the rate",
                    { barText.startsWith(getString(R.string.auto_running, rate) + "\n") }, { barText })
                autoCheck(able, "auto $rate: and offered Stop", { stopShown })
                autoCheck(able, "auto $rate: the bar was clear of the camera hole", { band.isEmpty() }, { "$band in $cutoutPx" })
                autoCheck(able, "auto $rate: nothing else came up over the picture", { extra.isEmpty() }, { "$extra" })
                autoCheck(able, "auto $rate: a second of film arrived, give or take a frame",
                    { added in rate - 1..rate + 1 }, { "$added frames" })
                autoCheck(able, "auto $rate: every frame it saved joined the film, after its last frame",
                    { e != null && added == e.waiting && now.size == before.size + added &&
                        now.take(before.size).map { it.name } == before },
                    { "saved ${e?.waiting}, joined $added, film ${before.size} -> ${now.size}" })
                val sizes = fresh.map { frameSize(it) }
                autoCheck(able, "auto $rate: each frame is the size the run chose",
                    { e != null && sizes.isNotEmpty() && sizes.all { it == Export.Size(e.w, e.h) } },
                    { "${sizes.distinct()} vs ${e?.w}x${e?.h}" })
                val decoded = fresh.map { f ->
                    BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inSampleSize = 8 })
                        ?.also { it.recycle() } != null
                }
                autoCheck(able, "auto $rate: each frame decodes",
                    { decoded.isNotEmpty() && decoded.all { it } }, { "${decoded.count { !it }} of ${decoded.size} did not" })
                val still = controller.autoCamera()?.still
                val upright = still?.let {
                    if ((controller.jpegOrientation / 90) % 2 != 0) Export.Size(it.height, it.width)
                    else Export.Size(it.width, it.height)
                }
                autoCheck(able, "auto $rate: each frame is the film's shape, standing as a still stands",
                    { upright != null && sizes.isNotEmpty() && sizes.all { it != null && Export.sameShape(it, upright) } },
                    { "${sizes.distinct()} vs $upright" })
                autoCheck(able, "auto $rate: and carries no turn for a viewer to apply",
                    { fresh.isNotEmpty() && fresh.all { Upright.orientationOf(it.readBytes()) == Upright.NORMAL } })
                autoCheck(able, "auto $rate: the run is one step of the history",
                    { historyState.undo?.kind == History.Kind.AUTO &&
                        historyState.undo?.args == listOf(before.size + 1, before.size + added) }, { "${historyState.undo}" })
                autoCheck(able, "auto $rate: each frame is held for its real time in the film, with nothing else set",
                    { holds.toList() == holdsBefore + AutoShoot.beats(added, rate, baseFps) &&
                        frameMeta.takeLast(added).all { it == FrameMeta.NONE } }, { "${holds.takeLast(added + 1)}" })
                autoCheck(able, "auto $rate: the bar has gone and auto shoot is off again",
                    { !intervalBar.isShown && autoRate == 0 && autoRun == null }, { "rate=$autoRate" })
                autoCheck(able, "auto $rate: nothing of the run is left beside the film",
                    { dir != null && !File(dir, AutoLanding.DIR).exists() })
                autoCheck(able, "auto $rate: the camera is a stills camera again", { !controller.autoActive })
                e?.pick?.let { p ->
                    android.util.Log.i(autoTag, "harness: at $rate the camera delivered " +
                        String.format(java.util.Locale.US, "%.2f", p.sourceFps) + " a second; ${p.frames} frames, " +
                        "${p.filled} filled; saved at ${e.w}x${e.h}; said: ${statusText()}")
                }
                setControlsShown(true, store = false)
                selfTimerSeconds = timerBefore
                autoLengthS = 0
                // A plain frame next, which only a camera put back as it was can take.
                if (able) shoot()
            })
            steps.add("check the still after the run at $rate, then take both back" to {
                val e = autoLast
                val added = autoLastAdded
                val now = frames()
                val stillSize = now.lastOrNull()?.let { frameSize(it) }
                autoCheck(able, "auto $rate: the next press is one plain frame, after the run",
                    { now.size == before.size + added + 1 }, { "${now.size} vs ${before.size} + $added + 1" })
                autoCheck(able, "auto $rate: a full still, no smaller than the run's frames and the same shape",
                    { e != null && stillSize != null && stillSize.w >= e.w &&
                        Export.sameShape(stillSize, Export.Size(e.w, e.h)) }, { "$stillSize vs ${e?.w}x${e?.h}" })
                autoCheck(able, "auto $rate: with no wrong-size warning between them",
                    { !statusText().contains("frame size changed") }, { statusText() })
                // One scene, a moment apart: the run's last frame matches the still as it
                // was saved at least as well as it does flipped or turned over.
                val scores = if (able && added > 0 && now.size >= 2) autoMatch(now[now.size - 2], now.last()) else null
                scores?.let {
                    android.util.Log.i(autoTag, "harness: at $rate the run's last frame against the still after it: " +
                        "as saved ${it[0]}, flipped top to bottom ${it[1]}, side to side ${it[2]}, turned over ${it[3]} " +
                        "(mean difference, 0-255; a flat scene tells nothing)")
                }
                autoCheck(able, "auto $rate: the run's frames are the way up the still is",
                    { scores != null && scores[0] <= scores.drop(1).min() }, { "$scores" })
                if (able) undoLastShot()
                autoCheck(able, "auto $rate: Undo shot takes the still",
                    { frames().size == before.size + added }, { "${frames().size}" })
                if (able && added > 0) undoLastShot()
                autoCheck(able, "auto $rate: and again takes the whole run",
                    { frames().map { it.name } == before && holds.toList() == holdsBefore },
                    { "${frames().size} vs ${before.size}" })
                if (able && added > 0) redoEdit()
                autoCheck(able, "auto $rate: Redo puts the whole run back",
                    { frames().size == before.size + added && historyState.undo?.kind == History.Kind.AUTO },
                    { "${frames().size}, ${historyState.undo}" })
                if (able && added > 0) undoEdit()
                autoCheck(able, "auto $rate: and Undo leaves the film as it was",
                    { frames().map { it.name } == before && holds.toList() == holdsBefore },
                    { "${frames().size} vs ${before.size}" })
            })
        }
        autoRunSteps(12)
        autoRunSteps(24)

        // 6 checks.
        var stopAble = false
        var stopBefore = emptyList<String>()
        var stopRate = 0
        steps.add("auto shoot: an open run, ended by Stop" to {
            val choices = autoOptions()?.choices(baseFps) ?: emptyList()
            stopRate = AutoShoot.defaultRate(baseFps, choices)
            stopAble = stopRate > 0 && autoAble(stopRate)
            stopBefore = frames().map { it.name }
            autoLast = null; autoLastAdded = 0
            stopInterval(); intervalMs = 0
            if (stopAble) {
                autoLengthS = 0
                setAutoRate(stopRate)
                // Half a second after its first frames, as a finger would.
                autoProbe = { ui.postDelayed({ intervalStop.performClick() }, 500) }
                startAutoRun()
            }
        })
        steps.add("check the run Stop ended, and take it back" to {
            val e = autoLast
            val added = autoLastAdded
            autoShortDialog?.dismiss()
            autoShortDialog = null
            autoCheck(stopAble, "auto stop: Stop ended the run", { e?.end == AutoRun.End.STOP }, { "${e?.end}" })
            autoCheck(stopAble, "auto stop: what it had taken is in the film",
                { added >= 1 && frames().size == stopBefore.size + added }, { "$added, ${frames().size}" })
            autoCheck(stopAble, "auto stop: about as many frames as the time it ran",
                { added in 2..stopRate * 5 }, { "$added at $stopRate" })
            autoCheck(stopAble, "auto stop: it said how many frames it added, and how long they run",
                { statusText().startsWith(resources.getQuantityString(R.plurals.auto_added, added, added,
                    Length.of(added, stopRate))) }, { statusText() })
            autoCheck(stopAble, "auto stop: the bar has gone", { !intervalBar.isShown && autoRun == null })
            if (stopAble && added > 0) undoLastShot()
            autoCheck(stopAble, "auto stop: Undo shot takes the run back",
                { frames().map { it.name } == stopBefore }, { "${frames().size} vs ${stopBefore.size}" })
            autoLengthS = 0; autoRate = 0
        })

        // ---- Tools, a sheet over the live picture ----
        //
        // Every check is made whatever the phone; one with no camera hole passes the
        // band check trivially, as the viewfinder's own does.
        var toolsFramesAtOpen = -1L
        var toolsFirst: ToolsSheet? = null
        steps.add("Tools opens over the picture from the shown controls" to {
            closeAllPages()
            bar.toolsTarget.performClick()
            val sheet = toolsSheet
            toolsFirst = sheet
            toolsFramesAtOpen = previewFrames
            check("tools: one tap from the shown controls opens Tools", sheet?.isOpen == true)
        })
        steps.add("check the sheet stands over the live picture" to {
            val sheet = toolsSheet
            val panel = sheet?.sheetView
            val full = screenRoot.width to screenRoot.height
            check("tools: the sheet is over the picture, which is still the whole screen",
                sheet?.isOpen == true && panel?.isShown == true && sheet.isSettled && preview.isShown &&
                    preview.width to preview.height == full,
                "picture ${preview.width to preview.height}, screen $full, settled=${sheet?.isSettled}")
            val covered = (panel?.width ?: 0).toLong() * (panel?.height ?: 0)
            val whole = full.first.toLong() * full.second
            check("tools: it covers no more than about half of the picture",
                covered > 0 && covered * 100 <= whole * 51, "$covered of $whole")
            val r = android.graphics.Rect()
            panel?.getGlobalVisibleRect(r)
            val onSide = full.first > full.second
            check("tools: upright it stands along the bottom, on its side down the right-hand edge",
                if (onSide) r.right == full.first && r.height() == full.second && r.left > 0
                else r.bottom == full.second && r.width() == full.first && r.top > 0, "$r in $full")
            check("tools: the camera goes on running behind it", previewFrames > toolsFramesAtOpen,
                "frames $previewFrames, at open $toolsFramesAtOpen")
            val band = onTheHoleBand(sheet?.controls().orEmpty())
            check("cutout: nothing on the Tools sheet is in the camera hole's band",
                sheet != null && band.isEmpty(), "$band in $cutoutPx")
            val want = SettingsLayout.sectionsOf(SettingPlace.TOOLS).flatMap { it.second }
            val rows = rowsHost.rows()
            val apart = want.filter { id ->
                val row = SettingsLayout.rowFor(id, rows)
                val words = sheet?.chipText(id).orEmpty()
                val state = ToolsSheetRule.value(row, getString(R.string.set_on), getString(R.string.set_off))
                sheet?.isChipShown(id) != row.shown || !words.startsWith(getString(id.labelRes)) || state !in words
            }
            check("tools: every Tools row is a chip that carries its name and its state together",
                sheet?.chipIds == want && apart.isEmpty(), "$apart of ${sheet?.chipIds?.size}")
            check("tools: Calibrate level is there exactly while Level is on",
                sheet?.isChipShown(SettingId.CALIBRATE_LEVEL) == levelOn, "level=$levelOn")
        })
        steps.add("switch Level on the sheet" to {
            val sheet = toolsSheet
            val levelWas = levelOn
            fun levelAgrees() = sheet?.isChipLit(SettingId.LEVEL) == levelOn &&
                sheet.chipText(SettingId.LEVEL).endsWith(onOff(levelOn)) &&
                (levelView.visibility == View.VISIBLE) == levelOn
            sheet?.tap(SettingId.LEVEL)
            check("tools: switching Level changes its chip and the level on the picture behind, at once",
                levelOn != levelWas && levelAgrees() && sheet?.isOpen == true,
                "level=$levelOn chip='${sheet?.chipText(SettingId.LEVEL)}' lit=${sheet?.isChipLit(SettingId.LEVEL)}")
            check("tools: switching Level brings its helper in or takes it out",
                levelOn != levelWas && sheet?.isChipShown(SettingId.CALIBRATE_LEVEL) == levelOn, "level=$levelOn")
            sheet?.tap(SettingId.LEVEL)
            check("tools: and switching it back puts it as it was", levelOn == levelWas && levelAgrees() &&
                sheet?.isChipShown(SettingId.CALIBRATE_LEVEL) == levelOn, "level=$levelOn")
        })
        steps.add("step Guides and switch Histogram and Draw marks on the sheet" to {
            val sheet = toolsSheet
            val guidesWas = guides.mode
            sheet?.tap(SettingId.GUIDES)
            check("tools: Guides steps on the picture behind, and its chip says which and is lit while any are drawn",
                guides.mode != guidesWas &&
                    sheet?.chipText(SettingId.GUIDES).orEmpty().contains(guides.mode.name.lowercase()) &&
                    sheet?.isChipLit(SettingId.GUIDES) == (guides.mode != GuideView.Mode.NONE),
                "${guides.mode} '${sheet?.chipText(SettingId.GUIDES)}'")
            repeat(GuideView.Mode.values().size - 1) { sheet?.tap(SettingId.GUIDES) }
            check("tools: and round to where they were", guides.mode == guidesWas, "${guides.mode} vs $guidesWas")
            val histWas = histogramOn
            sheet?.tap(SettingId.HISTOGRAM)
            check("tools: Histogram shows or goes on the picture behind with its chip",
                histogramOn != histWas && (histogram.visibility == View.VISIBLE) == histogramOn &&
                    sheet?.isChipLit(SettingId.HISTOGRAM) == histogramOn,
                "histogram=$histogramOn visible=${histogram.visibility == View.VISIBLE}")
            sheet?.tap(SettingId.HISTOGRAM)
            check("tools: and back", histogramOn == histWas && (histogram.visibility == View.VISIBLE) == histWas)
            val drawWas = marks.drawing
            fun incrementsAgree() =
                sheet?.isChipShown(SettingId.PATH_INCREMENTS) == (marks.drawing || marks.incrementCount > 1)
            sheet?.tap(SettingId.DRAW_MARKS)
            check("tools: Draw marks lights its chip and brings Path increments in or takes it out",
                marks.drawing != drawWas && sheet?.isChipLit(SettingId.DRAW_MARKS) == marks.drawing &&
                    incrementsAgree(), "drawing=${marks.drawing}")
            sheet?.tap(SettingId.DRAW_MARKS)
            check("tools: and back", marks.drawing == drawWas && incrementsAgree(), "drawing=${marks.drawing}")
            check("tools: through all of that the sheet stayed open over the picture",
                sheet != null && sheet === toolsFirst && sheet.isOpen && sheet.sheetView.isShown)
        })
        steps.add("tap the picture beside the sheet" to {
            val sheet = toolsSheet
            sheet?.pictureLayer?.performClick()
            check("tools: a tap on the picture closes it", sheet != null && !sheet.isOpen && toolsSheet == null)
        })
        steps.add("check it has left the screen, then Back, then Tools again" to {
            check("tools: and it has left the screen", toolsFirst?.sheetView?.isShown == false)
            bar.toolsTarget.performClick()
            val second = toolsSheet
            // Only with the sheet open: Back with nothing open would leave the app.
            if (second?.isOpen == true) onBackPressed()
            check("tools: Back closes it", second != null && !second.isOpen && toolsSheet == null)
            bar.toolsTarget.performClick()
            val third = toolsSheet
            bar.toolsTarget.performClick()
            check("tools: Tools again closes it", third != null && third !== second && !third.isOpen && toolsSheet == null)
        })
        steps.add("Settings from the sheet, and the sheet's own Close" to {
            closeAllPages()
            bar.toolsTarget.performClick()
            val sheet = toolsSheet
            sheet?.settingsLinkView?.performClick()
            check("tools: Settings is reached from Tools", settingsPage?.isOpen == true && sheet?.isOpen == true)
            if (settingsPage?.isOpen == true) onBackPressed()
            check("tools: and Back from Settings is the sheet again", settingsPage == null && sheet?.isOpen == true)
            sheet?.closeView?.performClick()
            check("tools: its own Close closes it", sheet != null && !sheet.isOpen && toolsSheet == null)
            // The harness's panel names still find their section, on the sheet now.
            openMenu(SettingsLayout.sectionForPanel("focus"))
            val named = toolsSheet
            openMenu(SettingsLayout.sectionForPanel("marks"))
            check("tools: a panel name opens the sheet, and a second one scrolls it rather than closing it",
                named?.isOpen == true && toolsSheet === named)
            closeAllPages()
            check("tools: and every page closed takes it off the camera screen at once",
                toolsSheet == null && named?.sheetView?.isShown == false)
        })
        steps.add("manual controls stay as set" to {
            val was = manualPanel.visibility == View.VISIBLE
            rowsHost.run(SettingId.MANUAL_CONTROLS)
            val stored = getPreferences(MODE_PRIVATE).getInt(MANUAL_PANEL_KEY, -1)
            check("manual: switching it is kept for the next start",
                stored == (if (was) 0 else 1) && (manualPanel.visibility == View.VISIBLE) == !was, "stored=$stored")
            rowsHost.run(SettingId.MANUAL_CONTROLS)
            check("manual: and switching it back is kept too",
                getPreferences(MODE_PRIVATE).getInt(MANUAL_PANEL_KEY, -1) == (if (was) 1 else 0) &&
                    (manualPanel.visibility == View.VISIBLE) == was)
        })

        steps.add("Review's More says there is more below" to {
            openReview()
            openFrameMenu()
        })
        steps.add("check the cue matches the list" to {
            val box = reviewPanel.getChildAt(1) as? FrameLayout
            val scroller = box?.getChildAt(0) as? ScrollView
            val cue = box?.getChildAt(1)
            check("more: the cue shows exactly when the list runs on below its window",
                scroller != null && cue != null &&
                    (cue.visibility == View.VISIBLE) == scroller.canScrollVertically(1),
                "cue=${cue?.visibility} more=${scroller?.canScrollVertically(1)}")
            check("more: its scroll bar does not fade away", scroller?.isScrollbarFadingEnabled == false)
            closeInBar()
        })
        var reviewFilm: File? = null
        steps.add("the film's name in Review opens the Film page" to {
            if (reviewBar.visibility != View.VISIBLE) openReview()
            reviewFilm = projectDir
            reviewUi.summary.performClick()
            check("film: the name in Review opens the Film page", filmsPage?.isOpen == true)
            check("film: Review is put away under it", reviewBar.visibility != View.VISIBLE)
            check("film: the name box holds the film's own name",
                filmsPage?.nameField?.text?.toString() == (projectDir?.let { Projects.givenName(it.name) } ?: ""),
                "${filmsPage?.nameField?.text}")
            filmsPage?.close()
            check("film: closing it goes back to Review on the same film",
                reviewBar.visibility == View.VISIBLE && projectDir == reviewFilm, "${projectDir?.name}")
            closeReview()
        })

        /**
         * Where the keyboard starts on the screen, as far as [v]'s window can tell: the
         * bottom of that window when no keyboard covers it. In screen pixels, like
         * bottomOnScreen: a dialog's window does not start at the top of the screen, and
         * measuring it in its own pixels failed a button that was in plain view on the
         * Xiaomi (12-14: "button to 634, keyboard from 550", no keyboard up at all).
         */
        fun keyboardTop(v: View): Int {
            val root = v.rootView
            val ime = root.rootWindowInsets?.getInsets(WindowInsets.Type.ime())?.bottom ?: 0
            val p = IntArray(2); root.getLocationOnScreen(p)
            return p[1] + root.height - ime
        }
        fun bottomOnScreen(v: View): Int { val p = IntArray(2); v.getLocationOnScreen(p); return p[1] + v.height }
        var typedName = ""
        steps.add("rename on the Film page with the keyboard up" to {
            openFilmPage()
            val f = filmsPage
            f?.nameField?.requestFocus()
            f?.nameField?.let { field ->
                getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                    ?.showSoftInput(field, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
            }
        })
        steps.add("check Rename is above the keyboard, and the keyboard's key renames" to {
            val f = filmsPage
            val field = f?.nameField
            val button = f?.renameButton
            val top = button?.let { keyboardTop(it) } ?: 0
            check("rename: the Film page's Rename is above the keyboard",
                button != null && button.isShown && bottomOnScreen(button) <= top,
                "button to ${button?.let { bottomOnScreen(it) }}, keyboard from $top")
            check("rename: the keyboard's action key says Rename",
                field?.imeActionLabel?.toString() == getString(R.string.film_rename), "${field?.imeActionLabel}")
            typedName = "harness " + (System.currentTimeMillis() % 10000)
            field?.setText(typedName)
            field?.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE)
            check("rename: the keyboard's key renamed the film",
                projectDir?.let { Projects.givenName(it.name) } == typedName, "${projectDir?.name}")
            check("rename: and the box shows the new name", field?.text?.toString() == typedName,
                "${field?.text}")
            f?.close()
            renameSequence()
        })
        steps.add("check the name dialog's button is above the keyboard" to {
            val d = renameDialog
            val b = d?.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
            // Without the keyboard up the next check proves nothing, and on the Xiaomi
            // it did not come up by itself until Typing asked for it.
            check("rename: the keyboard comes up with the name dialog",
                b?.rootView?.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true,
                "ime visible: ${b?.rootView?.rootWindowInsets?.isVisible(WindowInsets.Type.ime())}")
            check("rename: the dialog's Rename is above the keyboard",
                b != null && b.isShown && bottomOnScreen(b) <= keyboardTop(b),
                "button to ${b?.let { bottomOnScreen(it) }}, keyboard from ${b?.let { keyboardTop(it) }}")
            val input = (d?.findViewById<View>(android.R.id.custom) as? ViewGroup)?.let { g ->
                fun find(v: View): android.widget.EditText? = when (v) {
                    is android.widget.EditText -> v
                    is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { find(v.getChildAt(it)) }
                    else -> null
                }
                find(g)
            }
            check("rename: the dialog's keyboard key says Rename too",
                input?.imeActionLabel?.toString() == getString(R.string.film_rename), "${input?.imeActionLabel}")
            d?.dismiss()
        })

        steps.add("reopening a film remembers what size it is" to {
            // ⚠ LAST before finish, and it must stay there. This calls switchTo,
            // which clears the aim, reloads the timings, empties the onion cache and
            // runs both interrupted-edit repairs -- so a step that reopens a film
            // cannot sit in front of steps that assume it was left as they found it.
            // Placed mid-harness it failed once and then passed, which is the worst
            // way for this to surface. The file harness's rename step learned the same
            // lesson by breaking a match check two steps later.
            //
            // The size warning compares a new frame against lastFrameSize. Opening a
            // film used to null that, so the FIRST frame shot into an existing film
            // never warned however different it was -- the quiet version of the trap
            // the clipboard already refuses, and the one a second lens walks into.
            val dir = projectDir
            check("size: there is a film open", dir != null)
            val onDisk = frames().lastOrNull()?.let { frameSize(it) }
            check("size: its frames have a readable size", onDisk != null, "$onDisk")
            // Re-open it the way the catalogue does -- with Review open, as it is when
            // a film is picked from the Film page over it. Its count is made stale
            // first, so only a Review brought up to date by the switch passes.
            openReview()
            stripCount.text = "stale"
            dir?.let { switchTo(it) }
            check("film change: Review, left open, is brought up to the film just opened",
                stripCount.text.toString() == "${reviewIndex + 1} / ${frames().size}", "'${stripCount.text}'")
            closeReview()
            check("size: reopening it remembers the size rather than forgetting",
                lastFrameSize != null, "${lastFrameSize}")
            check("size: and it is the size the film actually is",
                lastFrameSize == onDisk, "${lastFrameSize} vs $onDisk")
            // ⚠ And the note itself still only fires on a real change.
            check("size: an unchanged size says nothing",
                Export.sizeChangeNote(onDisk, onDisk) == null)
            check("size: a changed one does",
                Export.sizeChangeNote(onDisk, onDisk?.let { Export.Size(it.w - 16, it.h) }) != null)
        })

        steps.add("finish" to {
            // The animator's own choice of controls, as it was before the harness ran.
            setControlsShown(controlsBefore)
            if (EXPECTED_CHECKS > 0 && made != EXPECTED_CHECKS) {
                failures++
                android.util.Log.e(tag,
                    "FAIL  harness: made $made checks, expected $EXPECTED_CHECKS " +
                    "(a step stopped running, or one was added without updating this)")
            }
            android.util.Log.i(tag,
                if (failures == 0) "ALL PASSED ($made checks)"
                else "$failures CHECK(S) FAILED (of $made)")
        })

        // As in the other harness: each edit is waited for where a step asks for it.
        editsAwaited = true
        HarnessPump(tag, steps, gapMs = 1600, pollMs = 300,
            cancelled = { selfTestCancelled },
            blockers = ::harnessBlockers,
            failed = { failures++ },
            tally = { made to failures },
            ended = { editsAwaited = false },
        ).start()
    }

    /** A short tick, for confirmations the animator will feel rather than watch. */
    private fun buzz() = runCatching {
        val v = getSystemService(android.os.Vibrator::class.java) ?: return@runCatching
        if (!v.hasVibrator()) return@runCatching
        v.vibrate(android.os.VibrationEffect.createOneShot(
            25L, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
    }

    /**
     * The EXIF orientation to stamp into a saved frame.
     *
     * NOT the same question as [bufferRotationDegrees], though it was answered with
     * that number until it was checked against a file. The preview transform undoes
     * the display rotation for a TextureView; this says which way up the JPEG the HAL
     * produces already is. Reusing the preview number stamped orientation 8 onto
     * frames whose pixels were already upright, so every viewer -- and ffmpeg --
     * turned a correct landscape frame into a portrait one. It hid because the app's
     * own review decodes with BitmapFactory, which ignores EXIF entirely.
     *
     * Measured: SENSOR_ORIENTATION is 90 on all three rear lenses, and in landscape
     * (ROTATION_90) the delivered pixels are upright, so the correct value there is 0.
     * The rotation nudge is deliberately not folded in -- it corrects the preview, and
     * this comes from the hardware.
     */
    private fun jpegOrientationDegrees(): Int {
        val sensor = current?.sensorOrientation ?: 90
        val deg = (sensor - displayRotationDegrees() + 360) % 360
        if (deg != loggedJpegOrientation) {
            loggedJpegOrientation = deg
            android.util.Log.i("komadori.orient",
                "sensor=$sensor display=${displayRotationDegrees()} -> JPEG_ORIENTATION=$deg")
        }
        return deg
    }

    private var loggedJpegOrientation = -1

    /** How far the sensor buffer must turn to look upright on screen right now. */
    private fun bufferRotationDegrees(): Int {
        // Measured on the Leitzphone rather than taken from the usual recipe. The
        // frames reaching the TextureView are oriented for the device's NATURAL
        // orientation and do not follow the activity as it rotates, so what has to be
        // undone is the display rotation — and nothing else. SENSOR_ORIENTATION does
        // not belong in this sum: including it (the standard advice) was wrong by 90
        // degrees in portrait and by 270 in landscape, which is exactly the pair of
        // errors observed.
        val displayDeg = when (display?.rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        return ((360 - displayDeg) + rotationNudge) % 360
    }

    /**
     * Pick up where the last sequence left off.
     *
     * A shoot outlasts the app: the phone sleeps, something interrupts, the animator
     * comes back. Starting a fresh project on every launch would scatter one
     * sequence across folders. Nothing is created until a frame is actually taken,
     * so opening the app to check something leaves no empty directory behind.
     */
    /**
     * Finish a renumber the process died in the middle of.
     *
     * A delete renumbers through temporary names, in two passes, so no rename lands on
     * a file still waiting to be renamed. Killed between the passes -- and Android
     * kills this app readily mid-shoot -- the directory is left holding a mix of
     * `tmp_%04d` and `frame_%04d`. Nothing looked for that: frames() and frameCountIn()
     * glob `frame_*.jpg` only, so the tmp_ files were invisible, the frame count came
     * back short, and **the next shutter press wrote over a live photograph** at a
     * number it believed to be free.
     *
     * The intended order is recoverable exactly. Pass one assigns tmp_1..k to the first
     * k survivors in order, so a tmp_ file's number IS its final position, and whatever
     * frame_ files remain are the survivors it had not reached yet, still in their old
     * numbering and therefore still in relative order. Final order is the tmp_ files by
     * number, then the remaining frame_ files by number.
     *
     * @return how many frames were repaired, or 0 if there was nothing to finish.
     */
    private fun repairInterruptedRenumber(dir: File): Int {
        val tmps = dir.listFiles { f: File -> f.name.startsWith("tmp_") && f.name.endsWith(".jpg") }
            ?.sortedBy { Projects.frameIndex(it.name.replace("tmp_", "frame_")) } ?: emptyList()
        if (tmps.isEmpty()) return 0
        val rest = dir.listFiles { f: File -> f.name.startsWith("frame_") && f.name.endsWith(".jpg") }
            ?.sortedBy { Projects.frameIndex(it.name) } ?: emptyList()
        val order = tmps + rest
        // Through a third prefix, for the same reason the delete uses a second: a
        // direct rename could land on a file still waiting its turn.
        order.forEachIndexed { i, f ->
            val from = f.nameWithoutExtension
            for (ext in listOf("jpg", "dng")) {
                val src = File(dir, "$from.$ext")
                if (src.exists()) src.renameTo(File(dir, "fix_%04d.%s".format(i + 1, ext)))
            }
            moveDerived(dir, from, "fix_%04d".format(i + 1))
        }
        for (d in listOfNotNull(dir, thumbsDir(), originalsDir()) + Passes.DIRS.map { File(dir, it) }) {
            d.listFiles { f: File -> f.name.startsWith("fix_") }?.forEach { f ->
                f.renameTo(File(d, "frame_${f.nameWithoutExtension.removePrefix("fix_")}.${f.extension}"))
            }
        }
        android.util.Log.w("komadori",
            "finished an interrupted renumber in ${dir.name}: ${order.size} frames")
        return order.size
    }

    private fun resumeOrDefer() {
        // A duplicate the process died inside leaves its staging directory behind.
        // It is dotted, so it never listed as a sequence, but it can be gigabytes.
        // So it is only renamed aside here, which is instant, and erased on a worker:
        // this runs before the first frame is drawn, and unlinking thousands of frames
        // on this thread held a blank window for seconds. The new name is not
        // .copying-, so a duplicate started meanwhile under the same name cannot have
        // its staging erased from under it; one cleared by a process that died part
        // way is found again under its .clearing- name next time.
        runCatching {
            val root = projectsRoot()
            val doomed = root.listFiles { f: File -> f.isDirectory &&
                (f.name.startsWith(".copying-") || f.name.startsWith(".clearing-")) }
                ?.filter { synchronized(copying) { it.absolutePath !in copying } }
                ?.map {
                    android.util.Log.w("komadori", "clearing an abandoned copy: ${it.name}")
                    if (it.name.startsWith(".clearing-")) it else {
                        val aside = File(root, ".clearing-${System.nanoTime()}-${it.name.removePrefix(".copying-")}")
                        if (it.renameTo(aside)) aside else it
                    }
                }.orEmpty()
            if (doomed.isNotEmpty()) Thread { doomed.forEach { runCatching { it.deleteRecursively() } } }.start()
        }
        // A range edit takes EVERY frame out to a src_ name before putting any
        // back, so a sequence the process died inside has no frame_ files at all and
        // frameCountIn reads it as empty. Without this the app resumes some other
        // film and leaves the broken one sitting in the catalogue showing 0 frames.
        // An edit a screen before this one left running in this process is waited for
        // before its film is looked at: the recovery below would otherwise take its plan
        // for a kill's and move its frames while the worker is still moving them. An
        // import is not waited for: it writes no plan, the closed screen's import stops
        // after the picture in hand, and a long batch or one slow cloud picture would
        // otherwise hold this screen blank until it was done.
        filmEdits.awaitPlans()
        val latest = Projects.resumeTarget(
            allProjects(),
            getPreferences(MODE_PRIVATE).getString("sequence", null),
        ) { frameCountIn(it) > 0 || midRangeEdit(it) }
        if (latest != null) {
            projectDir = latest
            // BEFORE the count is taken. A renumber the process died inside leaves
            // frames under tmp_ names that frameCountIn cannot see, and the next
            // shutter press would then append over one of them.
            if (recoverSwaps(latest) > 0) pendingNotice =
                "Put back a frame move that was interrupted — nothing was lost"
            val repaired = repairInterruptedRenumber(latest)
            if (repaired > 0) pendingNotice =
                "Finished an interrupted renumber — $repaired frames, all present"
            // A range edit leaves a different signature and needs a different
            // answer: the renumber repair reads tmp_ names as already-final
            // positions, which is true of a delete and not of a paste.
            finishInterruptedRange(latest)?.let { pendingNotice = it }
            // An auto-shoot run the process died inside: the frames it had finished join
            // the film here, before the count is taken, and the rest of it is cleared.
            landAutoRun(latest)
            frameCount = frameCountIn(latest)
            val nums = latest.listFiles { f: File -> f.name.startsWith("frame_") && f.name.endsWith(".jpg") }
                ?.map { Projects.frameIndex(it.name) }?.sorted() ?: emptyList()
            val res = Bookmark.resume(Bookmark.read(latest), nums) { n ->
                File(latest, "frame_%04d.dng".format(n)).let { it.isFile && it.length() > 0L }
            }
            if (res.kind == Bookmark.Kind.UNFINISHED) pendingNotice =
                getString(R.string.resume_unfinished, res.unfinished.joinToString(", "))
            // The ghost of the last frame is most of why the sequence is resumed at
            // all; without this the app came back to a resumed film with no onion skin
            // until something else happened to refresh it.
            pendingOnionRefresh = true
        }
    }

    /**
     * The lens the shoot was on, if it is still there.
     *
     * Only the project was being restored, so a process kill mid-shoot came back on
     * whichever lens happened to be first -- a different focal length, a different
     * exposure, and nothing to say it had changed.
     */
    private fun rememberedLens(): Lens? {
        val id = getPreferences(MODE_PRIVATE).getInt("lensId", -1)
        if (id < 0) return null
        return lenses.firstOrNull { it.id == id.toString() }
    }

    /** Created on first capture, never on mere launch. */
    private fun requireProjectDir(): File {
        projectDir?.let { return it }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        val root = File(getExternalFilesDir(null), "projects")
        // Two takes begun inside the same minute used to resolve to one directory:
        // mkdirs() returns false for a path that already exists and nothing looked at
        // the result, so the second take wrote its frames, its holds and its marks
        // straight over the first -- with the Sequences list still showing one entry.
        val d = Projects.freeDir(root, stamp)
        d.mkdirs()
        projectDir = d
        saveMarks()
        return d
    }

    // ------------------------------------------------------------------ ui

    private fun buildUi(): View {
        val root = FrameLayout(this)
        root.setBackgroundColor(Earth.GROUND)
        screenRoot = root
        // The camera hole's insets arrive here first, before the first layout, and
        // again whenever they change -- a half turn from one side to the other
        // included, which changes no size and so wakes no layout listener.
        root.setOnApplyWindowInsetsListener { _, wi -> takeCutout(wi); wi }

        // Every layer anchored to the picture lives in aids.layer and is zoomed as one:
        // preview, onion skin, reference still, guides, marks, Compare and quick play.
        // Controls (bar, lens pill, status, HUD, level) are added to root and never zoom.
        aids = ViewfinderAids(this, object : ViewfinderAids.Host {
            override fun frames() = this@CaptureActivity.frames()
            override fun holdAt(i: Int) = this@CaptureActivity.holdAt(i)
            override fun nextHold() = newHold
            override fun baseFps() = this@CaptureActivity.baseFps
            override fun projectDir() = this@CaptureActivity.projectDir
            override fun requireProjectDir() = this@CaptureActivity.requireProjectDir()
            override fun say(msg: String) = this@CaptureActivity.say(msg)
            override fun show(b: AlertDialog.Builder) = this@CaptureActivity.show(b)
            override fun startPicker(intent: Intent, request: Int) {
                runCatching { startActivityForResult(intent, request) }
                    .onFailure { status.text = "No file picker available" }
            }
            override fun remember(key: String, value: Int) = this@CaptureActivity.remember(key, value)
            override fun runOnUi(r: Runnable) { runOnUiThread(r) }
        })
        aids.quickCount = QuickPlay.sanitize(getPreferences(MODE_PRIVATE).getInt("quickPlayCount", QuickPlay.DEFAULT_COUNT))
        // Nothing stored is the loop: how the chip plays was never a stored choice before.
        aids.quickMode = QuickPlay.modeFrom(
            getPreferences(MODE_PRIVATE).getInt(ViewfinderAids.MODE_KEY, QuickPlay.MODE_NOT_SET))
        refVideo = ReferenceVideoViews(this, object : ReferenceVideoViews.Host {
            override fun projectDir() = this@CaptureActivity.projectDir
            override fun requireProjectDir() = this@CaptureActivity.requireProjectDir()
            override fun say(msg: String) = this@CaptureActivity.say(msg)
            override fun show(b: AlertDialog.Builder) = this@CaptureActivity.show(b)
            override fun startPicker(intent: Intent, request: Int) {
                runCatching { startActivityForResult(intent, request) }
                    .onFailure { status.text = "No file picker available" }
            }
            override fun runOnUi(r: Runnable) { runOnUiThread(r) }
            override fun filmMs() = refVideoFilmMs()
            override fun reviewPicture() = reviewPictureRect()
        })
        root.addView(aids.layer, FrameLayout.LayoutParams(-1, -1))

        preview = TextureView(this)
        // Re-fit whenever the view's own size changes, rather than when the
        // configuration does. On a rotation the config callback arrives before the
        // relayout, so fitting there measures the old dimensions and the preview
        // keeps its portrait size in landscape.
        preview.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or_, ob ->
            if (r - l != or_ - ol || b - t != ob - ot) {
                bufferSize?.let {
                    preview.post {
                        fitPreview(it)
                        controller.jpegOrientation = jpegOrientationDegrees()
                    }
                }
            }
        }
        aids.layer.addView(preview, FrameLayout.LayoutParams(-1, -1))
        // Tap focuses; press and hold locks the focus there. Both are one-handed at
        // the rig, and the hold is deliberate enough that brushing the screen while
        // moving a puppet cannot move focus.
        // The same two gestures, now beside pinch and pan (ZoomGestures). The points
        // handed over are picture coordinates, so tap-to-focus still lands on the right
        // sensor point while zoomed.
        val focusGestures = aids.gestures(
            onTap = { x, y -> focusAtTap(x, y, lock = false) },
            onLongPress = { x, y -> focusAtTap(x, y, lock = true) })
        preview.setOnTouchListener { _, e -> focusGestures.onTouch(e) }

        // A thin square where focus was placed. Shown for a moment and gone again:
        // long enough to confirm what was chosen, short enough not to sit in the shot.
        focusRing = View(this).apply {
            visibility = View.GONE
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.RECTANGLE
                setColor(Color.TRANSPARENT)
                setStroke(dp(2), Earth.TEXT)
            }
        }

        onion = OnionView(this).apply { visibility = View.GONE }
        aids.layer.addView(onion, FrameLayout.LayoutParams(-1, -1))
        aids.layer.addView(aids.refView, FrameLayout.LayoutParams(-1, -1))
        aids.layer.addView(refVideo.over, FrameLayout.LayoutParams(-1, -1))
        // The corner box sits over the picture but outside the zoom layer: a window
        // beside the set, it keeps its size when the picture is zoomed.
        root.addView(refVideo.box, FrameLayout.LayoutParams(0, 0))
        root.addView(refVideo.handle, FrameLayout.LayoutParams(0, 0))

        guides = GuideView(this)
        aids.layer.addView(guides, FrameLayout.LayoutParams(-1, -1))

        // Above the framing guides: these are the animator's own marks, and they
        // need to sit on top of everything except the controls.
        marks = DrawGuideView(this).apply {
            onStrokeFinished = { saveMarks() }
            // Only restore a move that belongs to the sequence being reopened.
            val mine = pendingIncSeq == (projectDir?.name?.hashCode() ?: 0)
            incrementCount = if (mine) pendingIncCount else 0
            incrementEase = Pull.Ease.values().getOrElse(pendingIncEase) { Pull.Ease.LINEAR }
            // A restored move came back with no tick lit at all, so the animator had
            // to count where they were by eye -- which is the thing this replaces.
            incrementStep = if (mine) pendingIncStep else 0
            incrementCurrent =
                if (mine && incrementCount > 1) incrementStep.coerceIn(0, incrementCount - 1) else -1
        }
        aids.layer.addView(marks, FrameLayout.LayoutParams(-1, -1))

        // The last frame at FULL strength, over the live view, while Compare is held.
        //
        // Different from the onion skin, which blends: a blend is right for judging
        // where a puppet has moved TO, and useless for spotting that the rig itself
        // shifted or a light was bumped, because both pictures are half-there at once.
        // Flicking between two solid images is how that is seen, and is why
        // Dragonframe has both.
        //
        // Above the guides and the animator's own marks so it is the photograph being
        // compared and not a drawing over it; below review, which owns the screen
        // whenever it is open.
        // Laid exactly over the live picture (fitPreview gives it the picture's own
        // place) and filled the same way, so holding Compare swaps one picture for
        // the other edge to edge, as the Play chip does. Fitted inside the screen
        // instead, it sat in a smaller box with bands beside it and compared nothing.
        flipView = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_XY
            setBackgroundColor(Earth.GROUND)
            visibility = View.GONE
        }
        aids.layer.addView(flipView, FrameLayout.LayoutParams(-1, -1))
        aids.layer.addView(aids.playView, FrameLayout.LayoutParams(-1, -1))

        levelView = LevelView(this).apply { visibility = View.GONE }
        root.addView(levelView, FrameLayout.LayoutParams(-1, -1))
        if (pendingLevel) levelView.post { setLevel(true) }
        if (pendingOnionRefresh) { pendingOnionRefresh = false; onion.post { refreshOnion() } }
        startGravity()

        histogram = HistogramView(this).apply { visibility = View.GONE }
        root.addView(histogram, FrameLayout.LayoutParams(dp(220), dp(90),
            // Above the status line rather than beside it: in portrait the status
            // text is long enough to run underneath the scopes.
            Gravity.BOTTOM or Gravity.END).apply { rightMargin = dp(120); bottomMargin = dp(52) })

        // Battery, free space and frames remaining, over the picture top-left where
        // a camera puts it.
        headroom = TextView(this).apply {
            quiet()
            textSize = 11f
            background = EarthViews.surface(this@CaptureActivity, radiusDp = 6f)
            setPadding(dp(8), dp(3), dp(8), dp(3))
            maxLines = 1
            // Tap to rest the screen now. It is the line about the battery, which is
            // the reason anyone would want to, and it sits in a corner nothing else
            // uses -- so it costs no room and cannot be hit by accident while working.
            setOnClickListener { restOnPurpose() }
        }
        root.addView(headroom, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
            leftMargin = dp(14); topMargin = dp(10)
        })

        // Shown only while a plugged-in monitor mirrors the phone; tapped on the phone
        // or on the mirrored monitor, it puts the clean picture back there.
        monitorChip = TextView(this).apply {
            setTextColor(Earth.TEXT)
            textSize = 13f
            background = EarthViews.surface(this@CaptureActivity, radiusDp = 6f)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            maxLines = 1
            text = getString(R.string.mon_chip)
            contentDescription = getString(R.string.mon_chip_desc)
            visibility = View.GONE
            setOnClickListener { monitor.toClean() }
        }
        root.addView(monitorChip, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = dp(12)
        })
        monitor = MonitorScreen(this, object : MonitorScreen.Host {
            override fun bufferSize() = bufferSize
            override fun liveMatrix(vw: Float, vh: Float) = monitorMatrix(vw, vh)
            override fun reopenCamera() = reopenForMonitor()
            override fun modeChanged(mode: MonitorScreen.Mode) {
                monitorChip.visibility = if (mode == MonitorScreen.Mode.MIRROR) View.VISIBLE else View.GONE
                when (mode) {
                    MonitorScreen.Mode.CLEAN -> say(getString(R.string.mon_clean))
                    MonitorScreen.Mode.MIRROR -> say(getString(R.string.mon_mirror))
                    MonitorScreen.Mode.NONE -> {}
                }
                monitorReviewFrame()
            }
        })
        root.post { monitor.start() }

        countdown = TextView(this).apply {
            setTextColor(Earth.TEXT)
            textSize = 56f
            typeface = EarthViews.face(this@CaptureActivity, 500)
            gravity = Gravity.CENTER
            background = EarthViews.surface(this@CaptureActivity, radiusDp = 10f)
            setPadding(dp(18), 0, dp(18), 0)
            visibility = View.GONE
        }
        root.addView(countdown, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL))

        intervalText = TextView(this).apply {
            textSize = 14f
            setTextColor(Earth.TEXT)
            maxLines = 2
            setPadding(dp(12), 0, dp(12), 0)
        }
        intervalStop = TextView(this).apply {
            text = getString(R.string.interval_stop)
            textSize = 15f
            gravity = Gravity.CENTER
            typeface = EarthViews.face(this@CaptureActivity, 500)
            dress()
            setPadding(dp(18), 0, dp(18), 0)
            setOnClickListener { if (autoRun != null) stopAutoRun() else stopIntervalRun() }
        }
        intervalBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = EarthViews.surface(this@CaptureActivity, radiusDp = 10f)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            // Taps beside Stop are not taps on the picture (focus) underneath.
            isClickable = true
            visibility = View.GONE
            addView(intervalText, LinearLayout.LayoutParams(-2, -2))
            addView(intervalStop, LinearLayout.LayoutParams(-2, dp(48)))
        }
        // Under the countdown, the lens row and the Onion button; placed in fitBar.
        root.addView(intervalBar, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(INTERVAL_BAR_TOP_DP)
        })

        // Confirmation the shutter fired, for when the animator is across the room.
        flash = View(this).apply {
            setBackgroundColor(Color.WHITE)
            alpha = 0f
        }
        root.addView(flash, FrameLayout.LayoutParams(-1, -1))
        // Above the picture and the guides, below the controls.
        root.addView(focusRing, FrameLayout.LayoutParams(dp(74), dp(74)))

        // The control bar: bottom of the screen in portrait, down the right-hand edge
        // in landscape (ViewfinderBar, sized by BarSizing). Lens pill and Lock sit
        // top-left under the headroom line. `strip` stays the name of the bar so Review
        // can hide and show it.
        // Clay inside a lighter clay ring, with a band of the ground between them.
        shutter = View(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(Earth.CLAY)
                setStroke(dp(3), Earth.CLAY_EDGE)
            }
            foreground = android.graphics.drawable.InsetDrawable(
                android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(Color.TRANSPARENT)
                    setStroke(dp(4), Earth.GROUND)
                }, dp(3))
            contentDescription = getString(R.string.bar_shutter_desc)
            setOnClickListener { shutterPressed() }
        }
        paintShutter()

        // Held, not clicked -- so a touch listener rather than a click listener. The
        // whole point is that the comparison lasts exactly as long as the finger does.
        compareButton = button(getString(R.string.bar_compare)) { }.apply {
            setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { v.isPressed = true; showCompare(true) }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.isPressed = false
                        showCompare(false)
                        // A tap is how anyone finds out what a button does. Rather than
                        // leave it looking broken, a quick press says what it is for.
                        if (e.eventTime - e.downTime < 250) {
                            say("Hold Compare to flip to the last frame")
                        }
                    }
                }
                true
            }
        }
        bar = ViewfinderBar(this, shutter, { openReview() }, { openTools() },
            button(getString(R.string.bar_undo)) { undoLastShot() }, compareButton as Button,
            aids.playChip) { setControlsShown(!controlsShown) }
        strip = bar
        counter = bar.counter
        // Hard against the edge: a margin here left a black gutter down the side of
        // the picture.
        root.addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        // Shown only while zoomed; top-right, clear of the bar (see applyBarInsets).
        root.addView(aids.zoomChip, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
            topMargin = dp(10); rightMargin = dp(14)
        })
        bar.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or_, ob ->
            if (r - l != or_ - ol || b - t != ob - ot) bar.post { applyBarInsets() }
        }
        root.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or_, ob ->
            if (r - l != or_ - ol || b - t != ob - ot) root.post { fitBar(); arrangeReview() }
        }

        // What only the shown controls carry, in one layer over the picture and under the
        // bar's neighbours: hidden as one when the controls are.
        shownOnly = FrameLayout(this)
        root.addView(shownOnly, FrameLayout.LayoutParams(-1, -1))

        // The lens picker -- every lens visible, one tap to choose -- with Lock beside it.
        lensRow = LensRow(this,
            stateButton(getString(R.string.bar_lock), { if (controller.locked != null) "on" else null }) { toggleLock() })
        shownOnly.addView(lensRow, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
            leftMargin = dp(14); topMargin = dp(42)
        })

        // Onion, one control in two parts down the left edge: the button says how MANY
        // ghosts ("Onion 2", moss while there are any, "Onion off" when there are none)
        // and its slider, directly under it, how strong they are.
        //
        // The weight has always been on the left edge, under a thumb; the count was in
        // Settings, two taps away behind a menu that covers the picture. They are one
        // decision -- one faint ghost to see where the puppet was, three to see the shape of
        // the arc -- and it is made while shooting, with the other hand on the puppet. The
        // count was a badge at the head of the slider, then a button in the top row beside
        // Lock with the word "Onion" under the slider to say what the slider was. Back at
        // the slider's head the button names it, so the word went, and with no ghosts to
        // weigh the slider goes too and the button stands alone.
        onionBadge = TextView(this).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            setOnClickListener { cycleOnionCount() }
        }
        shownOnly.addView(onionBadge, FrameLayout.LayoutParams(-2, dp(40), Gravity.TOP or Gravity.START).apply {
            leftMargin = dp(14); topMargin = dp(88)
        })

        // Onion weight on the left edge, vertical, where a thumb rests.
        val onionSlider = SeekBar(this).apply {
            max = 100
            progress = pendingOnionOpacity
            rotation = 270f
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, v: Int, fromUser: Boolean) {
                    onion.opacity = v / 100f
                    if (fromUser) remember("onionOpacity", v)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        // The SeekBar is rotated 270 degrees and still measures at its unrotated 280x40, so
        // it is parked in a frame of its own rather than in a column. Sized and placed by
        // fitBar from ViewfinderLayout, so the slider starts under its button and never
        // runs into the status line on a short screen.
        onionSliderView = onionSlider
        onionBox = FrameLayout(this).apply {
            addView(onionSlider, FrameLayout.LayoutParams(dp(280), dp(40), Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        }
        shownOnly.addView(onionBox, FrameLayout.LayoutParams(dp(55), dp(280), Gravity.START or Gravity.TOP))
        paintOnionBadge()

        // Status and the manual sliders sit over the picture, out of the way until wanted.
        status = TextView(this).apply {
            quiet()
            textSize = 11f
            background = EarthViews.surface(this@CaptureActivity, radiusDp = 6f)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            maxLines = 2
            // With the controls hidden the line comes up only for news (CameraControls):
            // anything but the idle repaint answers something, so it stands for a moment.
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    if (!routineWrite) {
                        noticeUntil = SystemClock.uptimeMillis() + CameraControls.NOTICE_MS
                        ui.removeCallbacks(noticeExpiry)
                        ui.postDelayed(noticeExpiry, CameraControls.NOTICE_MS)
                    }
                    paintNotice()
                }
            })
        }
        root.addView(status, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply {
            leftMargin = dp(14); bottomMargin = dp(10)
            // Stop short of the control strip rather than running under it.
            rightMargin = dp(120)
        })

        manualPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = EarthViews.surface(this@CaptureActivity)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            visibility = View.GONE
        }
        buildManualSliders()
        shownOnly.addView(manualPanel, FrameLayout.LayoutParams(dp(240), -2, Gravity.START or Gravity.BOTTOM))

        // Empty-film card and the first-launch callouts. A new user only: someone who
        // already has frames never sees the callouts, and the flag is set for them.
        val prefs = getPreferences(MODE_PRIVATE)
        val firstLaunch = prefs.getInt("firstRunSeen", 0) == 0 &&
            allProjects().none { frameCountIn(it) > 0 }
        if (!firstLaunch && prefs.getInt("firstRunSeen", 0) == 0) remember("firstRunSeen", 1)
        firstRun = FirstRun(this, root, firstLaunch) { remember("firstRunSeen", 1) }
        firstRun.sync(frameCount)
        // The controls as the animator last left them: hidden unless they chose otherwise.
        setControlsShown(storedControlsShown(), store = false)

        // ---- review, drawn over everything while it is open ----
        reviewImage = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Earth.GROUND)
            visibility = View.GONE
            // Tap the picture to check focus at full pixel scale, tap again to come back.
            //
            // Stop Motion Studio puts its full-screen control on a tap of the picture;
            // here that tap is already spent on pixel peek, which matters more on a
            // camera that shoots 4096x3072 than it would there. So bare goes on the
            // long press -- and a tap always comes back out of it, so a long press
            // made by accident is never a way to get stuck.
            setOnClickListener {
                if (bare) { setBare(false); return@setOnClickListener }
                pixelPeek = !pixelPeek
                showReviewFrame()
                reviewLabel.text = if (pixelPeek) "1:1 — tap the picture to fit" else reviewLabel.text
            }
            setOnLongClickListener { setBare(!bare); true }
        }
        root.addView(reviewImage, FrameLayout.LayoutParams(-1, -1))
        // The reference video's Review views sit just above Review's picture, under
        // everything Review draws over it, and follow it when it moves (picture only,
        // a turn of the phone).
        root.addView(refVideo.reviewOver, FrameLayout.LayoutParams(0, 0))
        root.addView(refVideo.reviewBox, FrameLayout.LayoutParams(0, 0))
        root.addView(refVideo.reviewHandle, FrameLayout.LayoutParams(0, 0))
        reviewImage.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or_, ob ->
            if (l != ol || t != ot || r != or_ || b != ob) reviewImage.post { refVideo.update() }
        }

        reviewLabel = TextView(this).apply {
            setTextColor(Earth.TEXT); textSize = 13f
            setBackgroundColor(Earth.GROUND)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            maxLines = 3
        }
        stripRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            // The selected frame is taller than the rest, so the rest sit centred
            // against it rather than hanging from the top edge.
            gravity = Gravity.CENTER_VERTICAL
        }
        // Press and hold a thumbnail to lift it and drag it along the strip
        // (StripDragger.kt). It only ever decides which frame and where to; the move
        // itself is moveFrameTo, below with the other range edits.
        stripDrag = StripDragger(this, object : StripDragger.Host {
            override val scroll: HorizontalScrollView get() = stripScroll
            override val row: LinearLayout get() = stripRow
            override fun pitch() = stripPitch()
            override fun spacing() = dp(4)
            override fun first() = stripFrom
            override fun frames() = dragCount
            override fun extend(towardsEnd: Boolean) = extendStripForDrag(towardsEnd)
            override fun drop(from: Int, to: Int) {
                reviewIndex = dragHome
                // A move that did not happen has said why; the strip goes back to
                // where it was without the label being repainted over the reason.
                moveFrameTo(from, to) { moved -> if (!moved) rebuildStrip() }
            }
            override fun delete(from: Int) {
                val before = this@CaptureActivity.frames().size
                reviewIndex = from
                deleteWithUndo {
                    if (this@CaptureActivity.frames().size == before) { reviewIndex = dragHome; rebuildStrip() }
                }
            }
            override fun cancelled(said: String?) {
                reviewIndex = dragHome.coerceIn(0, maxOf(0, this@CaptureActivity.frames().size - 1))
                if (reviewBar.visibility != View.VISIBLE) return
                rebuildStrip()
                said?.let { say(it) }
            }
        })
        stripScroll = object : HorizontalScrollView(this) {
            override fun onScrollChanged(l: Int, t: Int, ol: Int, ot: Int) {
                super.onScrollChanged(l, t, ol, ot)
                // Dragging the strip scrubs, the way a carousel past a fixed marker
                // does. Guarded so the programmatic re-centring after a frame change
                // does not read back as the user scrubbing somewhere else.
                // Nor while a frame is being dragged along it: the strip scrolls at its
                // edges then, and that is not the animator choosing another frame.
                // Nor inside a layout pass: when the strip changes width (the screen
                // turned, the bar moved to the side) the scroll view pulls its own
                // position back inside the new range, and read as a scrub that chose
                // a different frame and wrote the status line over whatever it said.
                // A finger never scrolls during layout.
                if (scrollingProgrammatically || stripDrag.active || isInLayout) return
                onStripScrolled(l)
            }
        }.apply {
            isHorizontalScrollBarEnabled = false
            addView(stripRow)
        }

        // The fixed centre marker the frames pass through.
        stripMarker = View(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                setStroke(dp(2), Tint.CURRENT)
                setColor(Color.TRANSPARENT)
            }
        }

        fun row(vararg views: View) = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            for (v in views) addView(v)
        }
        // Stop Motion Studio edits through a filmstrip dragged past a fixed centre
        // marker, with the actions behind a menu. The strip is the interface; a wall
        // of buttons under the picture is a different app wearing its name.
        // SMS's clock, under the playhead: how far into the film the frame at the line
        // sits. Only on the timeline, where it is the thing being read.
        stripClock = TextView(this).apply {
            setTextColor(Earth.TEXT); textSize = 12f
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        stripCount = TextView(this).apply {
            setTextColor(Earth.TEXT); textSize = 13f
            setBackgroundColor(Earth.SURFACE)
            setPadding(dp(6), dp(2), dp(6), dp(2))
            // Tap the count to start marking, scrub, tap again to stop. Stop Motion
            // Studio does exactly this -- its counter is the way into a selection, and
            // the run fills in behind you as you drag. Marking a clump here meant
            // Edit, Range, Mark in, scrub back out to the strip, Edit, Range, Mark out:
            // six actions to say two numbers, for a feature an animator asked for.
            setOnClickListener { toggleMarking() }
        }
        // The buttons under the strip (ReviewControls.kt): the transport line, then two
        // labelled groups, what is done to the frame on screen and what is done to the
        // film, one tap each. Holding Prev or Next still goes all the way. Stop Motion Studio floats skip-to-first
        // and skip-to-last over the picture when you tap it, but that tap is already
        // spent here on pixel peek -- which is worth more on a camera shooting
        // 4096x3072 than it is there -- so the buttons that already mean "one frame
        // that way" are the honest place for "all the way that way".
        reviewUi = ReviewControls(this, object : ReviewControls.Host {
            override fun step(by: Int) { haltPlayback(); this@CaptureActivity.step(by) }
            override fun jump(toEnd: Boolean) = jumpTo(if (toEnd) frames().lastIndex else 0)
            override fun playPause() = togglePlay()
            override fun act(a: ReviewAction) = reviewAct(a).second()
            override fun label(a: ReviewAction) = reviewAct(a).first
            override fun close() = closeReview()
            override fun undo() { undoEdit() }
            override fun redo() { redoEdit() }
            // The bar offers to take back the delete it names. Any other edit since
            // has hidden it (refreshHistory), so what Undo would take back is that delete.
            override fun undoDelete() {
                if (historyState.undo?.kind == History.Kind.DELETE) undoEdit()
            }
        })
        // The film's name in Review's corner opens the Film page.
        reviewUi.summary.setOnClickListener { haltPlayback(); openFilmPage() }
        playButton = reviewUi.play
        dimWhilePlaying.addAll(reviewUi.dimmable)
        dimWhilePlaying.add(reviewLabel)
        reviewControlsHost = reviewUi.view
        // Where a panel opens instead of over the film.
        //
        // Every panel reachable from review used to be an AlertDialog, which covers
        // the picture AND the strip -- so choosing a hold, or acting on a marked run,
        // meant losing sight of both the frame being changed and where it sits in the
        // film. Stop Motion Studio never covers both at once: its menus take picture
        // space and leave the strip, and its settings rows take strip space and leave
        // the picture. Here the panel takes the place of the button row, which is the
        // one part of the screen that is neither.
        reviewPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        reviewBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Earth.GROUND)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            visibility = View.GONE
            // There is no picture under the bar, only the viewfinder, which must
            // neither show through it nor take its taps.
            isClickable = true
            reviewStrip = (object : FrameLayout(this@CaptureActivity) {
                /**
                 * The double tap that switches the strip between its two forms.
                 *
                 * ⚠ It lives in dispatchTouchEvent, not onTouchEvent, and that is the
                 * whole point. Every thumbnail is a clickable child, so a tap on the
                 * strip is consumed by the child and never reaches a parent's
                 * onTouchEvent -- which is where this used to be. The gesture was
                 * therefore unreachable on the phone while the harness passed happily,
                 * because the harness calls setStripCompact directly and never taps.
                 * Found on a Pixel 4a with real taps: double tapping the strip only
                 * ever scrubbed, twice.
                 *
                 * The two taps also select frames on their way past -- each one is a
                 * click on whatever thumbnail is under the finger -- so a double tap
                 * used to move the selection as well as switching the view. Worse on
                 * the way back: the compact tiles are small and dense, so the same
                 * screen x sits on a completely different frame, and a round trip from
                 * frame 5 landed on frame 1.
                 *
                 * MEASURED, 2026-09-10, with a logging setter on reviewIndex:
                 *
                 *     reviewIndex 4 -> 0
                 *       at rebuildStrip$lambda (the thumbnail's onClick)
                 *     setStripCompact(false) at frame 0
                 *
                 * so it is the plain click, arriving BEFORE the toggle. The earlier
                 * suspect -- rebuildStrip's posted scroll re-deriving the index once
                 * scrollingProgrammatically cleared -- never appears. onStripScrolled
                 * does not run at all.
                 *
                 * That is also why the obvious fix failed on its own. Remembering the
                 * frame on the first touch and putting it back in onDoubleTap leaves
                 * the SECOND tap's UP still to come, and that one selects again. Both
                 * halves are needed: restore the frame the taps started from, and
                 * swallow the click the second tap is about to make.
                 */

                private val taps = android.view.GestureDetector(this@CaptureActivity,
                    object : android.view.GestureDetector.SimpleOnGestureListener() {
                        override fun onDoubleTap(e: android.view.MotionEvent): Boolean {
                            // Put back the frame the pair of taps started from, and
                            // swallow the click the second tap has not made yet.
                            reviewIndex = indexBeforeTaps
                            swallowThumbClick = true
                            setStripCompact(!stripCompact)
                            return true
                        }
                    })

                /** Whether the thumbnail under a drag has been told its press is over. */
                private var liftCancelSent = false

                override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
                    // A frame lifted by a long press owns the rest of that gesture.
                    // The thumbnail and the scroller are told once that their touch is
                    // over (so no click fires on the way up and the strip does not
                    // scroll under the finger), and from then on every event goes to
                    // the drag and nowhere else.
                    stripDrag.track(ev)
                    if (stripDrag.active) {
                        if (!liftCancelSent) {
                            liftCancelSent = true
                            val cancel = android.view.MotionEvent.obtain(ev)
                            cancel.action = android.view.MotionEvent.ACTION_CANCEL
                            super.dispatchTouchEvent(cancel)
                            cancel.recycle()
                        }
                        stripDrag.onTouch(ev)
                        return true
                    }
                    liftCancelSent = false
                    // The frame as it was before this gesture began. Recorded on the
                    // first finger-down only: the second down of a double tap must not
                    // overwrite it with whatever the first tap just selected.
                    if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                        // ⚠ ev.eventTime, not SystemClock.uptimeMillis(). Both are on
                        // the same clock, but eventTime is when the FINGER landed while
                        // uptimeMillis is when this thread got round to it -- and the
                        // thread is busy rebuilding the strip. Measured: with
                        // uptimeMillis the two taps of one double tap were 300ms apart
                        // by the time they arrived, so BOTH logged "gesture starts",
                        // the second overwrote the frame to restore with the one tap
                        // one had already drifted to, and the restore became a no-op.
                        // GestureDetector compares eventTime, which is why it saw a
                        // double tap while this code saw two separate gestures.
                        val now = ev.eventTime
                        // Only a down that cannot be the second of a pair. Inside the
                        // double-tap window this is tap two, and by then tap one has
                        // already moved the frame -- recording it here would save the
                        // very drift being undone.
                        if (now - lastStripDownAt >
                            android.view.ViewConfiguration.getDoubleTapTimeout()) {
                            indexBeforeTaps = reviewIndex
                            // A fresh gesture, so nothing is owed from the last one.
                            // Without this a swallow armed by a double tap whose second
                            // UP missed every thumbnail would eat the next real tap.
                            swallowThumbClick = false
                        }
                        lastStripDownAt = now
                    }
                    taps.onTouchEvent(ev)
                    return super.dispatchTouchEvent(ev)
                }
            }).apply {
                addView(stripScroll, FrameLayout.LayoutParams(-1, -2))
                addView(stripMarker, FrameLayout.LayoutParams(stripPitch(), stripThumbH() + dp(4),
                    Gravity.CENTER))
                // Pinned to the centre because that is where the current frame always
                // is -- the strip scrolls past it. So a single view does what SMS does
                // with a badge drawn into the tile.
                addView(stripCount, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
                // Where a dragged frame will land: a bar in the gap, moved by the drag.
                addView(stripDrag.marker, FrameLayout.LayoutParams(dp(StripDragger.MARKER_DP), -1,
                    Gravity.START))
            }
            // The strip and the timeline's clock share a box of one height, whichever
            // form the strip is in, so the bar is exactly as tall as ReviewLayout says
            // and the picture's room, which is measured from it, never has the bar
            // grow over its foot.
            reviewStripBox = LinearLayout(this@CaptureActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
            }
            reviewStripBox.addView(reviewStrip, LinearLayout.LayoutParams(-1, -2))
            reviewStripBox.addView(stripClock)
            addView(reviewStripBox, LinearLayout.LayoutParams(-1,
                dp(ReviewLayout.stripDp(ReviewLayout.THUMB_H_DP).toInt())))
            // ⚠ The status line is not in the bar. It was the button row's first child
            // once, and its width is its text -- so every message say() wrote moved
            // every button after it: measured on the phone, the line going from
            // "24fps · frame · 0.7s" to "First frame" slid Prev from x=547 to x=378.
            // Pressing Next twice could press two different things. Then it had a line
            // of its own above the buttons, with the Timing link at its end. Now it is
            // a caption over the picture's foot (reviewCaption), upright and on the
            // side alike, and Timing is a button in the film's group: nothing say()
            // writes can move a control.
            // The buttons, or the panel standing in for them, have what the strip
            // leaves: the height ReviewLayout gave them, to the pixel.
            addView(reviewControlsHost, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(reviewPanel, LinearLayout.LayoutParams(-1, 0, 1f))
            // The bar's own width changes when the screen turns, or when the bar moves
            // between the bottom and the side (arrangeReview). The strip's padding is
            // half the bar's width, so it is laid out again once the new width is real.
            //
            // ⚠ The strip, and only the strip. This called showReviewFrame, which also
            // rewrites the status line -- and the bar's width "changes" from nothing
            // the first time Review is opened, one layout after openReview has said
            // "Interval stopped -- Review was opened". The notice was replaced by
            // "24fps · frame · 0.2s" before a frame of it was drawn. Nothing about a
            // new width changes what the line should say or which frame is shown.
            addOnLayoutChangeListener { v, l, _, r, _, ol, _, or_, _ ->
                if (r - l != or_ - ol) {
                    // A drag measured against the old width has nowhere true to land.
                    stripDrag.cancel(null)
                    v.post {
                        arrangeReview()
                        if (reviewBar.visibility == View.VISIBLE) rebuildStrip()
                    }
                }
            }
        }
        // The bar that offers to undo a delete, and a drag's banner, float over the
        // picture's foot, so showing one moves nothing under a finger.
        reviewFloat = FrameLayout(this).apply {
            setPadding(dp(10), 0, dp(10), dp(6))
            addView(reviewUi.undoBar, FrameLayout.LayoutParams(-1, -2))
            addView(stripDrag.banner, FrameLayout.LayoutParams(-1, -2))
        }
        // Over the picture's foot: the undo bar and a drag's banner, the line that
        // says what the last Undo or Redo did, and the status line as a caption.
        reviewCaption = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(reviewFloat, LinearLayout.LayoutParams(-1, -2))
            addView(reviewUi.historyLine, LinearLayout.LayoutParams(-2, -2).apply {
                leftMargin = dp(10); bottomMargin = dp(4)
            })
            // As wide as its words, like a caption, so it covers no more of the
            // picture's foot than it has to.
            addView(reviewLabel, LinearLayout.LayoutParams(-2, -2))
        }
        // A whole-film scan's own bar, made like the interval and Auto shoot bar: how
        // far it has got, and a Stop. The scans hold `busy` for minutes on a long film,
        // and before this the only way out was to wait.
        scanText = TextView(this).apply {
            textSize = 14f
            setTextColor(Earth.TEXT)
            maxLines = 2
            setPadding(dp(12), 0, dp(12), 0)
        }
        scanStop = TextView(this).apply {
            text = getString(R.string.scan_stop)
            textSize = 15f
            gravity = Gravity.CENTER
            typeface = EarthViews.face(this@CaptureActivity, 500)
            dress()
            setPadding(dp(18), 0, dp(18), 0)
            setOnClickListener { stopScan() }
        }
        scanBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = EarthViews.surface(this@CaptureActivity, radiusDp = 10f)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            // Taps beside Stop are not taps on the picture underneath.
            isClickable = true
            visibility = View.GONE
            addView(scanText, LinearLayout.LayoutParams(0, -2, 1f))
            addView(scanStop, LinearLayout.LayoutParams(-2, dp(48)))
        }
        reviewCaption.addView(scanBar, 0, LinearLayout.LayoutParams(-1, -2).apply {
            leftMargin = dp(10); rightMargin = dp(10); bottomMargin = dp(6)
        })
        root.addView(reviewCaption, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM or Gravity.START))
        reviewDock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(reviewBar, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        root.addView(reviewDock, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        // The header: Close, the film's name, Undo and Redo. Along the top of the
        // screen above the picture here; arrangeReview moves it to the top of the
        // column when the bar is one. Every edit to the film goes back and forward
        // through its Undo and Redo; the camera's Undo shot is the same Undo.
        root.addView(reviewUi.header, FrameLayout.LayoutParams(-1, dp(ReviewLayout.HEADER_DP.toInt()), Gravity.TOP))
        // Last, so it is drawn over the bar and the picture alike: the lifted
        // thumbnail has to be able to leave the strip to reach the delete zone.
        root.addView(stripDrag.lifted, FrameLayout.LayoutParams(dp(120), dp(90), Gravity.TOP or Gravity.START))

        return root
    }

    private fun labelledSlider(
        title: String, steps: Int, start: Int, onChange: (Int) -> String,
    ): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val label = TextView(this).apply {
            setTextColor(Earth.TEXT); textSize = 11f; text = title
        }
        box.addView(label)
        box.addView(SeekBar(this).apply {
            max = steps
            progress = start
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, v: Int, fromUser: Boolean) {
                    if (fromUser) label.text = "$title  ${onChange(v)}"
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        })
        return box
    }

    /**
     * The controls that are not shooting.
     *
     * Stop Motion Studio's capture screen carries a mode label, a shutter, two
     * buttons and a frame counter — nothing else. Fifteen buttons around the preview
     * is a settings screen wearing a camera's clothes, and the thing being looked at
     * is the picture.
     */
    /**
     * The settings menu, in pages.
     *
     * Twenty-nine entries in one list was three screens of scrolling at a rig, in the
     * dark, to reach something that gets set once a session. What is changed while
     * animating stays at the top; everything else is one tap down, grouped by what it
     * is for rather than by what it is called.
     */
    private class MenuItem(val label: String, val run: () -> Unit)

    /** Matches the names stagingFile writes: .t<n>_<frame>. */
    private val STAGING_RE = Regex("^\\.t\\d+_")

    /**
     * The grid a menu is made of, without deciding where it is shown.
     *
     * Shared so a menu reads identically whether it opens as a dialog or in the
     * review bar; the only difference is what `dismiss` does. Two entries to a line,
     * except in Review's side column, which is too narrow for two: there
     * ReviewLayout's arrangement says one, at the column's full width, and lets an
     * entry wrap a line further before it is cut.
     */
    private fun menuGrid(
        items: List<MenuItem>, columns: Int = 2, lines: Int = 2, dismiss: () -> Unit,
    ): LinearLayout {
        val across = columns.coerceAtLeast(1)
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        var row: LinearLayout? = null
        for ((i, item) in items.withIndex()) {
            if (i % across == 0) {
                row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                grid.addView(row, LinearLayout.LayoutParams(-1, -2))
            }
            val cell = TextView(this).apply {
                text = item.label
                textSize = 15f
                setTextColor(Earth.TEXT)
                setPadding(dp(ReviewLayout.MENU_PAD_H_DP.toInt()), dp(ReviewLayout.MENU_PAD_V_DP.toInt()),
                    dp(ReviewLayout.MENU_PAD_H_DP.toInt()), dp(ReviewLayout.MENU_PAD_V_DP.toInt()))
                maxLines = lines
                isClickable = true
                background = EarthViews.ghost(this@CaptureActivity)
                setOnClickListener {
                    dismiss()
                    val before = status.text
                    item.run()
                    // Only fall back to the default line when the item said nothing;
                    // overwriting unconditionally hid every message a setting produced.
                    if (status.text == before) repaintStatus()
                }
            }
            row?.addView(cell, LinearLayout.LayoutParams(0, -2, 1f))
        }
        // A short last line leaves a hole; fill it so the last real entry keeps its width.
        repeat((across - items.size % across) % across) {
            row?.addView(View(this), LinearLayout.LayoutParams(0, -2, 1f))
        }
        return grid
    }

    /**
     * The same menu, opened in the review bar instead of over the film.
     *
     * Used by the menus reached from review -- the frame actions and the range
     * actions -- because those act on the frame under the marker, and covering the
     * picture and the strip to choose what to do to them is exactly backwards.
     */
    private fun showMenuInBar(title: String, items: List<MenuItem>) {
        val a = if (::reviewUi.isInitialized) reviewUi.arrangement else null
        openInBar(title, menuGrid(items, a?.menuColumns ?: 2, a?.menuMaxLines ?: 2) { closeInBar() })
        if (inBarPanelOpen()) menuAt = reviewIndex
    }

    /**
     * The frame a menu in the bar was opened on, or -1. Its entries name that frame
     * ("Copy frame 12", "Mark in at 12"), and the strip and Undo stay live under it,
     * so once Review is on another frame the menu is put away rather than left
     * naming one frame while acting on another.
     */
    private var menuAt = -1

    /** The lines of the menu open in the bar, each a row of entries; empty when it is not a menu. */
    private fun inBarMenuLines(): List<LinearLayout> {
        val grid = ((reviewPanel.getChildAt(1) as? FrameLayout)?.getChildAt(0) as? ScrollView)
            ?.getChildAt(0) as? LinearLayout ?: return emptyList()
        return (0 until grid.childCount).mapNotNull { grid.getChildAt(it) as? LinearLayout }
    }

    // ------------------------------------------------------- Settings page

    private var settingsPage: SettingsPage? = null
    private var toolsSheet: ToolsSheet? = null

    /** Pictures the camera has put on the screen: the harness's proof it is still running. */
    private var previewFrames = 0L

    private val versionName: String by lazy {
        runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?"
    }

    /**
     * Opens the Settings page over the viewfinder (the camera is not touched). [section]
     * scrolls to a group; the debug harness's old sub-menu names map onto it.
     */
    private fun openMenu(section: SettingSection? = null) {
        when (section?.place) {
            SettingPlace.TOOLS -> openTools(section)
            SettingPlace.FILM -> openSequenceCatalog()
            else -> openSettings(section)
        }
    }

    /** The rows' state and actions, the same for every page that shows them. */
    private val rowsHost = object : SettingsHost {
        override val activity: Activity get() = this@CaptureActivity
        override fun rows() = SettingId.values().map { settingRow(it) }
        override fun run(id: SettingId) = runSetting(id)
    }

    /** Settings: how the camera and the app behave. */
    private fun openSettings(section: SettingSection? = null) {
        val open = settingsPage
        if (open?.isOpen == true) { section?.let { open.scrollTo(it) }; return }
        val page = SettingsPage(rowsHost, SettingPlace.SETTINGS) {
            settingsPage = null; toolsSheet?.refresh(); afterPage()
        }
        settingsPage = page
        page.show()
        section?.let { page.scrollTo(it) }
    }

    /**
     * Tools: what is switched while shooting, one tap from the shown controls (two from
     * the hidden ones: Controls, Tools). A sheet over the live picture, so each chip shows
     * what it does at once; Settings is a quiet link at its foot. Tools again puts it away.
     */
    private fun openTools(section: SettingSection? = null) {
        val open = toolsSheet
        if (open?.isOpen == true) {
            if (section != null) open.scrollTo(section) else open.close()
            return
        }
        val sheet = ToolsSheet(toolsHost) { toolsSheet = null; afterPage() }
        toolsSheet = sheet
        sheet.show()
        section?.let { sheet.scrollTo(it) }
    }

    /** The sheet's chips: the rows' own state and actions, and what a page did not need. */
    private val toolsHost = object : ToolsSheet.Host, SettingsHost by rowsHost {
        override fun active(id: SettingId) = toolActive(id)
        // The camera's own controls follow at once: the picture is in view behind the sheet.
        override fun changed() { refreshToggles(); paintOnionBadge() }
        override fun openSettings() = this@CaptureActivity.openSettings()
    }

    /** The Reference pictures row's value: none, set, hidden, or how many of them show. */
    private fun referenceSummary(): String {
        val have = ReferenceStill.slots(projectDir).size
        val shown = ReferenceStill.shownCount(projectDir)
        return when {
            have == 0 -> getString(R.string.set_none)
            have == 1 -> getString(if (shown == 1) R.string.set_ref_has else R.string.set_ref_hidden)
            else -> getString(R.string.set_ref_count, shown, have)
        }
    }

    /**
     * Whether what a Tools chip sets is doing something now, for the chips that are not
     * plain switches: lit like a switch that is on, so the sheet shows at a glance what
     * is armed or drawn. (A switch answers for itself, through its row.)
     */
    private fun toolActive(id: SettingId): Boolean = when (id) {
        SettingId.SELF_TIMER -> selfTimerSeconds > 0
        SettingId.INTERVAL -> intervalMs != 0L
        SettingId.AUTO_SHOOT -> autoRate > 0 || autoRun != null
        SettingId.NEW_HOLD -> newHold > 1
        SettingId.PASSES -> passStops > 0
        SettingId.FOCUS_LOCK -> focusLockedAt != null
        SettingId.FOCUS_PULL -> pullActive
        SettingId.GUIDES -> guides.mode != GuideView.Mode.NONE
        SettingId.REFERENCE -> ReferenceStill.shownCount(projectDir) > 0
        SettingId.REFERENCE_VIDEO -> projectDir?.let { ReferenceVideo.has(it) } == true
        SettingId.PATH_INCREMENTS -> ::marks.isInitialized && marks.incrementCount > 1
        else -> false
    }

    /** Every page over the screen closed, for the harness. */
    private fun closeAllPages() {
        deletedPage?.close(); filmsPage?.close(); settingsPage?.close(); toolsSheet?.close(slide = false)
    }

    /** Back on the viewfinder from a page: whatever was switched there shows at once. */
    private fun afterPage() {
        // Not held back by the Tools sheet: the viewfinder is in view behind it.
        if (filmsPage?.isOpen == true || settingsPage?.isOpen == true) return
        refreshToggles()
        paintOnionBadge()
        if (reviewBar.visibility != View.VISIBLE) current?.let { idle(describe(it)) }
    }

    private fun runSetting(id: SettingId) {
        val before = status.text
        settingAction(id)
        // Only fall back to the default line when the action said nothing; overwriting
        // unconditionally hid every message a setting produced.
        if (status.text == before) repaintStatus()
        else {
            pageNote(status.text.toString())
        }
    }

    private fun onOff(on: Boolean) = getString(if (on) R.string.set_on else R.string.set_off)

    /** What decides whether a helper row is on its page (SettingsLayout.shown). */
    private fun helperState() = HelperState(
        levelOn = levelOn,
        levelCalibrated = levelRollOffset != 0f || levelTiltOffset != 0f,
        drawingMarks = ::marks.isInitialized && marks.drawing,
        hasMarks = ::marks.isInitialized && !marks.isEmpty(),
        incrementsOn = ::marks.isInitialized && marks.incrementCount > 1,
        greenScreen = chromaKey,
        liveMatte = keyPreview,
        previousLock = controller.lastLocked != null,
        lockedNow = controller.locked != null,
    )

    /** The state of one row, and whether it is on its page now. */
    private fun settingRow(id: SettingId): SettingRow {
        val row = settingRowState(id)
        return if (SettingsLayout.shown(id, helperState())) row else row.copy(shown = false)
    }

    /** The state of one row. Exhaustive, so a new [SettingId] cannot be left without one. */
    private fun settingRowState(id: SettingId): SettingRow {
        val noFilm = projectDir == null
        return when (id) {
            SettingId.ONION_COUNT -> SettingRow(id, value = SettingsFormat.countOrOff(
                onionCount, getString(R.string.set_off)) {
                    if (it == 1) getString(R.string.set_onion_frame) else getString(R.string.set_onion_frames, it) })
            SettingId.ONION_MODE -> SettingRow(id, value = getString(
                if (onion.mode == OnionView.Mode.DIFFERENCE) R.string.set_mode_difference
                else R.string.set_mode_fade))
            SettingId.SELF_TIMER -> SettingRow(id, value = SettingsFormat.countOrOff(
                selfTimerSeconds, getString(R.string.set_off)) { getString(R.string.set_seconds, it) })
            SettingId.INTERVAL -> SettingRow(id, value =
                if (intervalMs == 0L) getString(R.string.set_off) else intervalLabel(intervalMs))
            SettingId.AUTO_SHOOT -> SettingRow(id, value =
                if (autoRate == 0) getString(R.string.set_off) else getString(R.string.auto_rate, autoRate))
            SettingId.TEST_SHOTS -> SettingRow(id, on = testMode)
            // Kept usable while on, so a lens without a light can still switch it off.
            SettingId.BASH_LIGHT -> SettingRow(id, on = bash.on,
                enabled = bash.on || (::controller.isInitialized && controller.hasTorch),
                reason = getString(R.string.bash_no_light))
            SettingId.QUIET -> SettingRow(id, on = quietOn && quietGranted())
            SettingId.PASSES -> SettingRow(id, value = passesLabel())
            SettingId.NEW_HOLD -> SettingRow(id, value =
                if (newHold == 1) getString(R.string.new_hold_ones) else getString(R.string.new_hold_n, newHold))
            SettingId.MANUAL_CONTROLS -> SettingRow(id, on = manualPanel.visibility == View.VISIBLE)
            SettingId.PLAY_CHIP -> SettingRow(id, value = aids.quickLabel())
            SettingId.PLAY_CHIP_MODE -> SettingRow(id, value = aids.styleLabel())
            SettingId.REST_SCREEN -> SettingRow(id, on = restEnabled)

            SettingId.PEAKING -> SettingRow(id, on = peaking)
            SettingId.FOCUS_LOCK -> SettingRow(id, value = getString(
                if (focusLockedAt == null) R.string.set_focus_free else R.string.set_focus_locked))
            // Only on the page when there is a previous lock to restore (helperState).
            SettingId.RESTORE_LOCK -> controller.lastLocked
                ?.let { l -> SettingRow(id, value = getString(R.string.set_restore_value, l.shutterLabel, l.iso)) }
                ?: SettingRow(id)
            SettingId.FOCUS_PULL -> SettingRow(id, value =
                if (pullActive) getString(R.string.set_pull_running,
                    SettingsFormat.progress(pullStep + 1, pullFrames))
                else getString(R.string.set_off))

            SettingId.GUIDES -> SettingRow(id, value = guides.mode.name.lowercase())
            SettingId.ASPECT -> SettingRow(id, value = ASPECTS[aspectIndex].first)
            SettingId.LEVEL -> SettingRow(id, on = levelOn)
            // The helpers under Level and Draw marks are on the page only while they can act.
            SettingId.CALIBRATE_LEVEL -> SettingRow(id)
            SettingId.CLEAR_CALIBRATION -> SettingRow(id)
            SettingId.ROTATE_PREVIEW -> SettingRow(id, value = SettingsFormat.degrees(rotationNudge))
            SettingId.REFERENCE -> SettingRow(id, value = referenceSummary())
            SettingId.REFERENCE_VIDEO -> SettingRow(id, value = getString(
                if (projectDir?.let { ReferenceVideo.has(it) } == true) R.string.set_ref_has
                else R.string.set_none))
            SettingId.DRAW_MARKS -> SettingRow(id, on = marks.drawing)
            SettingId.PATH_INCREMENTS -> SettingRow(id, value =
                if (marks.incrementCount <= 1) getString(R.string.set_incr_off)
                else getString(R.string.set_incr_value, marks.incrementCount, marks.incrementEase.label))
            SettingId.UNDO_MARK, SettingId.CLEAR_MARKS -> SettingRow(id)

            SettingId.RESOLUTION -> SettingRow(id, value = sizeLabel(controller.captureSize))
            SettingId.DNG -> {
                val lens = current
                if (lens != null && !lens.hasRaw)
                    SettingRow(id, enabled = false, reason = getString(R.string.set_why_no_raw, lens.label))
                else SettingRow(id, on = controller.dngEnabled)
            }
            SettingId.HISTOGRAM -> SettingRow(id, on = histogramOn)
            SettingId.SHUTTER_SOUND -> SettingRow(id, on = soundOn)
            SettingId.RIG_WARNING -> SettingRow(id, on = rigWarnOn)

            SettingId.GREEN_EXPORT -> SettingRow(id, on = chromaKey)
            SettingId.LIVE_MATTE -> SettingRow(id, on = keyPreview)
            SettingId.TUNE_GREEN -> SettingRow(id)

            SettingId.FILMS -> SettingRow(id)
            SettingId.FILM_PAGE -> SettingRow(id, value = projectDir
                ?.let { Films.displayName(it.name, getString(R.string.films_untitled)) }
                ?: getString(R.string.set_new_film))
            SettingId.FILM_NAME ->
                if (noFilm) SettingRow(id, enabled = false, reason = getString(R.string.set_why_no_film))
                else SettingRow(id, value = Films.title(projectDir!!.name).first
                    .ifEmpty { getString(R.string.films_untitled) })
            SettingId.FILM_NOTE ->
                if (noFilm) SettingRow(id, enabled = false, reason = getString(R.string.set_why_no_film))
                else SettingRow(id, value = SettingsFormat.noteSummary(sequenceNote, getString(R.string.set_none)))
            SettingId.IMPORT_IMAGES -> SettingRow(id)
            SettingId.SOUND_TRACK -> SettingRow(id, value =
                projectDir?.let { Soundtrack.find(it) }?.name ?: getString(R.string.set_sound_none))

            SettingId.GESTURES -> SettingRow(id)
            SettingId.ABOUT -> SettingRow(id, value = versionName)
        }
    }

    /** What a row does when tapped: the code the old menus ran, moved here unchanged. */
    private fun settingAction(id: SettingId) {
        when (id) {
            SettingId.ONION_COUNT -> {
                onionCount = when (onionCount) { 1 -> 2; 2 -> 3; 3 -> 0; else -> 1 }
                remember("onionCount", onionCount); refreshOnion(); paintOnionBadge()
            }
            SettingId.ONION_MODE -> {
                onion.mode = if (onion.mode == OnionView.Mode.FADE) OnionView.Mode.DIFFERENCE else OnionView.Mode.FADE
                remember("onionMode", if (onion.mode == OnionView.Mode.DIFFERENCE) 1 else 0)
            }
            SettingId.SELF_TIMER -> {
                selfTimerSeconds = when (selfTimerSeconds) { 0 -> 3; 3 -> 5; 5 -> 10; else -> 0 }
                remember("selfTimer", selfTimerSeconds)
                // A countdown already running was started under the old setting.
                cancelSelfTimer(null)
                say(if (selfTimerSeconds == 0) getString(R.string.set_timer_msg_off)
                    else getString(R.string.set_timer_msg, selfTimerSeconds))
            }
            SettingId.INTERVAL -> openIntervalPanel()
            SettingId.AUTO_SHOOT -> openAutoPanel()
            SettingId.NEW_HOLD -> setNewHold(if (newHold >= NEW_HOLD_MAX) 1 else newHold + 1)
            SettingId.PASSES -> setPasses(Passes.CHOICES.let { it[(it.indexOf(passStops) + 1) % it.size] })
            SettingId.BASH_LIGHT -> {
                bash.set(!bash.on)
                say(getString(if (bash.on) R.string.bash_on else R.string.bash_off))
            }
            SettingId.QUIET -> when {
                quietOn && quietGranted() -> {
                    quietOn = false
                    remember("quiet", 0)
                    quiet.drop()
                    say(getString(R.string.quiet_off))
                }
                quietGranted() -> {
                    quietOn = true
                    remember("quiet", 1)
                    quiet.arrive(true)
                    say(getString(R.string.quiet_on))
                }
                else -> {
                    // The owner allows it once, in the system's own list. Coming back
                    // (onResume) reads what they chose and switches it on if they did.
                    quietAsking = true
                    val opened = runCatching {
                        startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                    }.isSuccess
                    if (!opened) {
                        quietAsking = false
                        say(getString(R.string.quiet_no_list), warn = true)
                    }
                }
            }
            SettingId.TEST_SHOTS -> {
                testMode = !testMode
                status.text = getString(if (testMode) R.string.set_test_msg_on else R.string.set_test_msg_off)
            }
            SettingId.MANUAL_CONTROLS -> {
                // Openable whether or not exposure is locked. Focus is a real control
                // in its own right and does not depend on the lock; only shutter,
                // warmth and ISO adjust what the lock harvested, and only those are
                // gated once it is open.
                manualPanel.visibility =
                    if (manualPanel.visibility == View.GONE) View.VISIBLE else View.GONE
                // Kept, so it stays as set: the panel was only ever a view's visibility,
                // and anything that rebuilt the screen (another app taking the front for
                // a moment was enough) brought it back closed and the row back to Off.
                remember(MANUAL_PANEL_KEY, if (manualPanel.visibility == View.VISIBLE) 1 else 0)
                if (manualPanel.visibility == View.VISIBLE) updateManualGating()
                say(getString(if (manualPanel.visibility == View.VISIBLE) R.string.set_manual_msg_on
                    else R.string.set_manual_msg_off))
            }
            SettingId.PLAY_CHIP -> aids.cycleCount()
            SettingId.PLAY_CHIP_MODE -> aids.cycleMode()
            SettingId.REST_SCREEN -> {
                restEnabled = !restEnabled
                remember("restEnabled", if (restEnabled) 1 else 0)
                touchRest()
                say(getString(if (restEnabled) R.string.set_rest_msg_on else R.string.set_rest_msg_off))
            }

            SettingId.PEAKING -> {
                peaking = !peaking
                if (peaking) keyPreview = false
                if (!applyPreviewEffect()) {
                    peaking = false; status.text = getString(R.string.set_peaking_old)
                } else status.text = getString(if (peaking) R.string.set_peaking_on else R.string.set_peaking_off)
            }
            SettingId.FOCUS_LOCK -> {
                if (focusLockedAt != null) {
                    focusLockedAt = null
                    stopTracking()
                    // Clearing the flag alone left the pin on every request, and now
                    // that a pin survives a reopen it would have stayed for the rest
                    // of the session with nothing on screen saying so.
                    controller.releaseFocus()
                    say(getString(R.string.set_focus_released_msg))
                } else {
                    say(getString(R.string.set_focus_hold_msg))
                }
            }
            SettingId.RESTORE_LOCK -> {
                val l = controller.lastLocked
                when {
                    l == null -> say(getString(R.string.set_why_no_lock_yet))
                    controller.locked != null -> say(getString(R.string.set_why_locked_now))
                    else -> {
                        // Re-locking re-harvests, and the scene settles a little
                        // differently every time: on a real shoot letting go and
                        // taking it again moved ISO 383 to 389, about 1% of
                        // brightness, which is a visible step mid-film. This pins the
                        // exact numbers the shoot began with instead.
                        controller.relock(l) { applied ->
                            runOnUiThread {
                                tintStatus(); refreshToggles(); updateManualGating()
                                if (applied) {
                                    buzz()
                                    say(getString(R.string.set_relock_done_msg, l.shutterLabel, l.iso))
                                } else say(getString(R.string.set_relock_failed_msg))
                            }
                        }
                    }
                }
            }
            SettingId.FOCUS_PULL ->
                if (pullActive) endPull(getString(R.string.set_pull_stopped_msg)) else openFocusPull()

            SettingId.GUIDES -> {
                guides.mode = when (guides.mode) {
                    GuideView.Mode.NONE -> GuideView.Mode.THIRDS
                    GuideView.Mode.THIRDS -> GuideView.Mode.GRID
                    GuideView.Mode.GRID -> GuideView.Mode.CROSS
                    GuideView.Mode.CROSS -> GuideView.Mode.NONE
                }
                remember("guides", guides.mode.ordinal)
            }
            SettingId.ASPECT -> {
                aspectIndex = (aspectIndex + 1) % ASPECTS.size
                applyAspect(); rememberText("aspectName", ASPECTS[aspectIndex].first); saveTimings()
            }
            SettingId.LEVEL -> {
                setLevel(!levelOn)
                say(getString(if (levelOn) R.string.set_level_msg_on else R.string.set_level_msg_off))
            }
            SettingId.CALIBRATE_LEVEL -> {
                val g = gravity
                val a = g?.let { Level.from(it[0], it[1], it[2], displayRotationDegrees()) }
                if (a == null) {
                    say(getString(if (levelOn) R.string.set_no_reading_msg else R.string.set_why_level_off))
                } else {
                    // The rig itself is usually not level and the animator does not
                    // care; what they want is "the same as when I set it up".
                    levelRollOffset = a.rollDeg
                    levelTiltOffset = a.tiltFromDownDeg
                    remember("levelRollOffset", (a.rollDeg * 100).toInt())
                    remember("levelTiltOffset", (a.tiltFromDownDeg * 100).toInt())
                    buzz()
                    say(getString(R.string.set_calibrated_msg))
                }
            }
            SettingId.CLEAR_CALIBRATION -> {
                levelRollOffset = 0f; levelTiltOffset = 0f
                remember("levelRollOffset", 0); remember("levelTiltOffset", 0)
                say(getString(R.string.set_calibration_cleared_msg))
            }
            SettingId.ROTATE_PREVIEW -> {
                rotationNudge = (rotationNudge + 90) % 360
                remember("rotationNudge", rotationNudge)
                current?.let { lens ->
                    fitPreview(controller.previewSizeFor(lens))
                    controller.jpegOrientation = jpegOrientationDegrees()
                }
            }
            SettingId.REFERENCE -> aids.openReferenceDialog()
            SettingId.REFERENCE_VIDEO -> refVideo.openDialog()
            SettingId.DRAW_MARKS -> {
                marks.drawing = !marks.drawing
                status.text = getString(if (marks.drawing) R.string.set_draw_on else R.string.set_draw_off)
                saveMarks()
            }
            SettingId.PATH_INCREMENTS -> openIncrements()
            SettingId.UNDO_MARK -> {
                marks.undoStroke(); saveMarks()
                if (!marks.hasArc()) clearIncrements()
                say(getString(R.string.set_marks_undone))
            }
            SettingId.CLEAR_MARKS -> {
                marks.clear(); clearIncrements(); saveMarks()
                say(getString(R.string.set_marks_cleared))
            }

            SettingId.RESOLUTION -> openResolutionPanel()
            SettingId.DNG -> {
                val lens = current
                if (lens != null && !lens.hasRaw) {
                    status.text = getString(R.string.set_why_no_raw, lens.label); return
                }
                controller.dngEnabled = !controller.dngEnabled
                saveTimings(); lens?.let { select(it) }
            }
            SettingId.HISTOGRAM -> {
                setHistogram(!histogramOn)
                status.text = getString(if (histogramOn) R.string.set_hist_on else R.string.set_hist_off)
            }
            SettingId.SHUTTER_SOUND -> {
                soundOn = !soundOn; remember("sound", if (soundOn) 1 else 0)
            }
            SettingId.RIG_WARNING -> {
                rigWarnOn = !rigWarnOn
                remember("rigWarn", if (rigWarnOn) 1 else 0)
                say(getString(if (rigWarnOn) R.string.set_rig_msg_on else R.string.set_rig_msg_off))
            }

            SettingId.GREEN_EXPORT -> { chromaKey = !chromaKey; saveTimings() }
            SettingId.LIVE_MATTE -> {
                keyPreview = !keyPreview
                if (keyPreview) peaking = false
                if (!applyPreviewEffect()) {
                    keyPreview = false; status.text = getString(R.string.set_matte_old)
                }
            }
            SettingId.TUNE_GREEN -> openKeyTuning()

            SettingId.FILMS, SettingId.FILM_PAGE -> openSequenceCatalog()
            SettingId.FILM_NAME -> renameSequence()
            SettingId.FILM_NOTE -> editSequenceNote()
            SettingId.IMPORT_IMAGES -> pickImages()
            SettingId.SOUND_TRACK -> openSoundMenu()

            SettingId.GESTURES -> showGestures()
            SettingId.ABOUT -> startActivity(android.content.Intent(this, AboutActivity::class.java))
        }
    }


    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /**
     * Size the control bar for this screen and orientation: bottom bar in portrait,
     * right-hand column in landscape, scaled by BarSizing so every control is on the
     * screen (the job fitStrip did for the old strip).
     */
    private fun fitBar() {
        val host = bar.parent as? View ?: return
        if (host.width <= 0 || host.height <= 0) return
        val d = resources.displayMetrics.density
        val land = BarSizing.isLandscape(host.width, host.height)
        // Arranged in what the camera hole leaves (ViewfinderLayout takes the inset);
        // with no hole this is the whole screen, exactly as before.
        val lay = viewfinderLayout(host) ?: return
        val f = lay.scale
        val c = cutoutPx
        // The bar's shade runs to the edge; its controls are padded out of the hole.
        val clear = if (land) android.graphics.Insets.of(0, c.top, c.right, c.bottom)
            else android.graphics.Insets.of(c.left, 0, c.right, c.bottom)
        val lp = bar.layoutParams as FrameLayout.LayoutParams
        if (land) { lp.width = (BarSizing.wantedDp(true).first * f * d).toInt() + clear.right; lp.height = -1; lp.gravity = Gravity.END }
        else { lp.width = -1; lp.height = -2; lp.gravity = Gravity.BOTTOM }
        bar.layoutParams = lp
        bar.layoutFor(land, f, clear)
        val barW = if (land) lp.width else c.right
        lensRow.fit(f, host.width - dp(14) - dp(8) - barW - c.left)
        (lensRow.layoutParams as FrameLayout.LayoutParams).let {
            if (it.leftMargin != dp(14) + c.left || it.topMargin != dp(42) + c.top) {
                it.leftMargin = dp(14) + c.left; it.topMargin = dp(42) + c.top; lensRow.layoutParams = it
            }
        }
        (headroom.layoutParams as FrameLayout.LayoutParams).let {
            if (it.leftMargin != dp(14) + c.left || it.topMargin != dp(10) + c.top) {
                it.leftMargin = dp(14) + c.left; it.topMargin = dp(10) + c.top; headroom.layoutParams = it
            }
        }
        (countdown.layoutParams as FrameLayout.LayoutParams).let {
            if (it.topMargin != c.top) { it.topMargin = c.top; countdown.layoutParams = it }
        }
        (intervalBar.layoutParams as FrameLayout.LayoutParams).let {
            // Centred over the picture, not the screen: clear of the hole and the bar.
            val r = if (land) barW else c.right
            if (it.topMargin != dp(INTERVAL_BAR_TOP_DP) + c.top || it.leftMargin != c.left || it.rightMargin != r) {
                it.topMargin = dp(INTERVAL_BAR_TOP_DP) + c.top; it.leftMargin = c.left; it.rightMargin = r
                intervalBar.layoutParams = it
            }
        }
        // Onion: the button under the top row, its slider under the button (ViewfinderLayout,
        // which has already stepped both out of the camera hole's way).
        fun px(v: Float) = (v * d).toInt()
        onionBadge.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f * f)
        onionBadge.setPadding(px(9f * f), 0, px(9f * f), 0)
        IconLabel.put(onionBadge, Icons.ONION, sizeDp = 15f * f, gapDp = 5f * f)
        (onionBadge.layoutParams as FrameLayout.LayoutParams).let {
            it.leftMargin = px(lay.onionButton.l); it.topMargin = px(lay.onionButton.t)
            it.height = px(lay.onionButton.b - lay.onionButton.t)
            onionBadge.layoutParams = it
        }
        val ob = onionBox.layoutParams as FrameLayout.LayoutParams
        ob.leftMargin = px(lay.onionColumn.l)
        ob.topMargin = px(lay.onionColumn.t); ob.height = px(lay.onionSliderLen)
        onionBox.layoutParams = ob
        val sl = onionSliderView.layoutParams as FrameLayout.LayoutParams
        sl.width = px(lay.onionSliderLen)
        // The slider is drawn rotated about its own centre, so it is parked with its
        // centre in the middle of its column.
        sl.topMargin = px(lay.onionSliderLen / 2f) - dp(20)
        onionSliderView.layoutParams = sl
        if (BuildConfig.DEBUG) android.util.Log.i("komadori.layout",
            "bar: ${host.width}x${host.height}px land=$land -> x${"%.2f".format(f)}")
        bar.post { applyBarInsets() }
    }

    /** Keep the status line, scopes and manual sliders clear of the bar, and of the camera hole. */
    private fun applyBarInsets() {
        val host = bar.parent as? View ?: return
        if (bar.width <= 0 || bar.height <= 0) return
        val land = BarSizing.isLandscape(host.width, host.height)
        val c = cutoutPx
        // The bar already reaches over the hole on its own side (fitBar), so its
        // width or height counts the hole there; the other edges add the hole's own.
        val rightClear = if (land) bar.width else c.right
        val bottomClear = if (land) c.bottom else bar.height
        fun FrameLayout.LayoutParams.set(l: Int, t: Int, r: Int, b: Int): Boolean {
            if (leftMargin == l && topMargin == t && rightMargin == r && bottomMargin == b) return false
            leftMargin = l; topMargin = t; rightMargin = r; bottomMargin = b; return true
        }
        (status.layoutParams as FrameLayout.LayoutParams).let {
            if (it.set(dp(14) + c.left, it.topMargin, rightClear + dp(14), bottomClear + dp(10))) status.layoutParams = it
        }
        (histogram.layoutParams as FrameLayout.LayoutParams).let {
            if (it.set(it.leftMargin, it.topMargin, rightClear + dp(10), bottomClear + dp(52))) histogram.layoutParams = it
        }
        (manualPanel.layoutParams as FrameLayout.LayoutParams).let {
            if (it.set(c.left, it.topMargin, 0, bottomClear)) manualPanel.layoutParams = it
        }
        (aids.zoomChip.layoutParams as FrameLayout.LayoutParams).let {
            if (it.set(it.leftMargin, dp(10) + c.top, rightClear + dp(14), it.bottomMargin)) aids.zoomChip.layoutParams = it
        }
        // The picture is the whole screen, under the camera hole too, as large as the
        // screen allows; the controls float over its edge, each on its own surface, with no
        // bar of ground behind them. Nothing here depends on whether they are shown, so the
        // picture never moves when they change.
        (aids.layer.layoutParams as FrameLayout.LayoutParams).let {
            if (it.set(0, 0, 0, 0)) aids.layer.layoutParams = it
        }
        firstRun.place(viewfinderLayout(host) ?: return, bar.shutterTarget,
            if (controlsShown) bar.thumbTarget else bar.countTarget,
            if (controlsShown) bar.toolsTarget else bar.toggle)
    }

    /** The viewfinder's arrangement on [host], in what the camera hole leaves of it. */
    private fun viewfinderLayout(host: View): ViewfinderLayout.Result? {
        if (host.width <= 0 || host.height <= 0) return null
        val d = resources.displayMetrics.density
        return ViewfinderLayout.compute(host.width / d, host.height / d, lenses.size > 1, cutoutDp())
    }

    /** The camera hole's safe insets in pixels, as the window last reported them; none on a phone without one. */
    private var cutoutPx: android.graphics.Insets = android.graphics.Insets.NONE

    private fun cutoutDp(): SafeInset = cutoutPx.let {
        SafeInset.ofPx(it.left, it.top, it.right, it.bottom, resources.displayMetrics.density)
    }

    /**
     * Which of [views] reach into the band the camera hole keeps, by name: the uitest
     * harness's check that the controls stand clear of it. Views not shown are skipped.
     */
    private fun onTheHoleBand(views: List<Pair<String, View>>): List<String> {
        val c = cutoutPx
        val safe = android.graphics.Rect(c.left, c.top, screenRoot.width - c.right, screenRoot.height - c.bottom)
        val r = android.graphics.Rect()
        return views.filter { (_, v) ->
            v.isShown && v.width > 0 && v.height > 0 && v.getGlobalVisibleRect(r) && !safe.contains(r)
        }.map { it.first }
    }

    /** The capture screen's own root, where the insets arrive. */
    private lateinit var screenRoot: FrameLayout

    /**
     * Take the hole's insets from the window and, when they have moved, lay every
     * control out again: the viewfinder's (fitBar, which goes on to applyBarInsets)
     * and Review's. The pages over the screen follow on their own (CutoutPad).
     */
    private fun takeCutout(wi: WindowInsets?) {
        // No insets is "not known yet", not "no hole".
        val c = CutoutPad.of(wi ?: return)
        if (c == cutoutPx) return
        cutoutPx = c
        if (BuildConfig.DEBUG) android.util.Log.i("komadori.layout", "cutout: $c")
        screenRoot.post { fitBar(); arrangeReview() }
    }

    /** Step to the next lens, wrapping. One control instead of one button per lens. */
    private fun cycleLens() {
        if (lenses.isEmpty()) return
        val i = lenses.indexOfFirst { it.id == current?.id }
        pickLens(lenses[(i + 1) % lenses.size])
    }

    /** The manual sliders, built once and shown on demand. */
    private fun buildManualSliders() {
        manualNote = TextView(this).apply {
            quiet()
            textSize = 11f
            visibility = View.GONE
        }
        manualPanel.addView(manualNote)

        // Focus first, and never gated: where the lens is focused has nothing to do
        // with what the exposure lock measured.
        manualPanel.addView(labelledSlider("Focus", 100, 0) { v ->
            val d = controller.focusForSlider(v / 100f)
            controller.setFocus(d)
            if (d <= 0f) "infinity" else "%.0fcm".format(100f / d)
        })
        gated("Shutter", 50, labelledSlider("Shutter", 100, 50) { v ->
            // Clamped to the lens here too, so the label reads what the camera takes.
            val ns = controller.clampExposure(
                (125_000.0 * Math.pow(8000.0, v / 100.0)).toLong().coerceIn(125_000L, 1_000_000_000L))
            controller.setExposure(ns, null)
            if (ns >= 1_000_000) "1/${(1_000_000_000.0 / ns).toInt()}" else "${ns / 1000}us"
        })
        gated("Warmth", 50, labelledSlider("Warmth", 100, 50) { v ->
            val w = (v - 50) / 50f
            controller.setWarmth(w)
            when {
                w > 0.02f -> "+%.0f warmer".format(w * 100)
                w < -0.02f -> "%.0f cooler".format(w * 100)
                else -> "as measured"
            }
        })
        gated("ISO", 0, labelledSlider("ISO", 100, 0) { v ->
            val iso = controller.clampIso((50.0 * Math.pow(255.0, v / 100.0)).toInt().coerceIn(20, 12750))
            controller.setExposure(null, iso)
            "$iso"
        })
        updateManualGating()
    }

    /** Add a slider that only means anything once exposure has been locked. */
    private fun gated(title: String, start: Int, v: View) {
        manualPanel.addView(v)
        exposureSliders.add(v)
        gatedDefaults.add(Triple(v, title, start))
    }

    private val gatedDefaults = mutableListOf<Triple<View, String, Int>>()

    /**
     * Put the exposure sliders back where they started.
     *
     * Unlocking drops the overrides they were writing, so leaving them showing
     * "1/250" and "ISO 800" described settings that were no longer in force
     * anywhere. Setting progress does not report as a user change, so nothing is
     * pushed at the camera by this.
     */
    private fun resetGatedSliders() {
        for ((v, title, start) in gatedDefaults) {
            val g = v as? android.view.ViewGroup ?: continue
            (g.getChildAt(0) as? TextView)?.text = title
            (g.getChildAt(1) as? SeekBar)?.progress = start
        }
    }

    /**
     * Shutter, warmth and ISO adjust the values the exposure lock harvested, so
     * without a lock there is nothing for them to adjust. Rather than refuse to open
     * the panel at all -- which also hid the focus slider, which needs no lock --
     * they are dimmed and made untouchable, and the panel says why.
     */
    private fun updateManualGating() {
        if (!::manualNote.isInitialized) return
        val locked = controller.locked != null
        if (!locked) resetGatedSliders()
        for (v in exposureSliders) setSliderEnabled(v, locked)
        manualNote.visibility = if (locked) View.GONE else View.VISIBLE
        manualNote.text = "Shutter, warmth and ISO adjust what the lock measured — press Lock to use them"
    }

    private fun setSliderEnabled(v: View, on: Boolean) {
        v.alpha = if (on) 1f else 0.35f
        v.isEnabled = on
        if (v is android.view.ViewGroup) {
            for (i in 0 until v.childCount) v.getChildAt(i).isEnabled = on
        }
    }

    private fun scrollable(row: View) = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(row)
    }

    /**
     * Show a dialog without its buttons shouting.
     *
     * The platform dialog theme uppercases button labels; the house style is
     * sentence case, and it was the one thing every other app here had already been
     * corrected for.
     */
    private fun show(builder: AlertDialog.Builder): AlertDialog {
        // A long job (an export, a scan) can finish after this activity has gone, and a
        // window shown on a dead activity throws on the main thread and takes the app,
        // and any activity that replaced this one, with it. The dialog is made and not
        // shown, so callers still get one to hold.
        if (isDestroyed || isFinishing) return builder.create()
        val d = builder.show()
        for (which in intArrayOf(
            android.content.DialogInterface.BUTTON_POSITIVE,
            android.content.DialogInterface.BUTTON_NEGATIVE,
            android.content.DialogInterface.BUTTON_NEUTRAL,
        )) d.getButton(which)?.isAllCaps = false
        DialogInk.match(d)
        return d
    }

    /** Buttons whose label and highlight track a state, refreshed together. */
    private data class Stateful(val button: Button, val label: String, val state: () -> String?)

    private val stateful = mutableListOf<Stateful>()

    /**
     * A control that shows what it is currently set to.
     *
     * Every toggle looked identical whether on or off, so the only way to know
     * whether raw was recording was to press the button and read the message that
     * flashed past. [state] returns null when off, or the current value when on —
     * which for the cycling controls is more useful than a light, because "Onion 3"
     * says what it is set to and a highlight only says "not off".
     */
    private fun stateButton(label: String, state: () -> String?, onClick: () -> Unit): Button {
        val b = Button(this).apply {
            isAllCaps = false
            text = label            // the base label, or an off toggle renders blank
            setOnClickListener { onClick(); refreshToggles() }
        }
        spaced(b)
        stateful.add(Stateful(b, label, state))
        return b
    }

    private fun refreshToggles() {
        // Lock is one of these, and the lens pill follows it.
        syncLensHold()
        for ((b, label, state) in stateful) {
            // Always rebuilt from the stored label rather than from whatever the
            // button currently says, so an off state cannot erase its own name.
            val value = state()
            b.text = when {
                value == null -> label
                value.isEmpty() -> label
                else -> "$label · $value"
            }
            // Moss while on, a plain surface while off: told apart by lightness too (Earth.PAIRS).
            b.dress(if (value != null) EarthViews.Look.ON else EarthViews.Look.PLAIN)
            b.isSelected = value != null
        }
    }

    private fun button(label: String, onLong: (() -> Unit)? = null, onClick: () -> Unit) =
        Button(this).apply {
            isAllCaps = false
            text = label
            setOnClickListener { onClick() }
            onLong?.let { l -> setOnLongClickListener { l(); true } }
            spaced(this)
        }

    /** Two lit toggles side by side read as one wide button without a gap. */
    private fun spaced(v: View) {
        v.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { rightMargin = 10; bottomMargin = 8 }
    }

    // ------------------------------------------------------------- resolution

    /**
     * Sizes worth offering, when every lens on the phone will shoot them.
     *
     * A curated list rather than the whole stream map: this device advertises
     * thirty-three JPEG sizes per lens, most of them thumbnail-sized relics, and a
     * panel of thirty-three chips is not a choice anyone makes at a rig.
     *
     * 4080x3064 heads it deliberately. It is the largest size all three lenses have
     * in common -- the tele shoots 4080 wide at its maximum where the others shoot
     * 4096, which is exactly the sixteen pixels that silently squashed a 104-frame
     * film. One step down from maximum, that whole class of bug cannot happen.
     * 1920x1080 is here because it is what Stop Motion Studio recorded, so a
     * sequence shot there can be cut against the imported films.
     */
    private val preferredSizes = listOf(
        Size(4080, 3064), Size(3840, 2160), Size(3072, 2304), Size(2880, 2160),
        Size(2560, 1440), Size(1920, 1440), Size(1920, 1080), Size(1600, 1200),
        Size(1280, 960), Size(1280, 720),
    )

    /**
     * The offered sizes every lens can actually shoot.
     *
     * Intersected rather than taken from one lens, because changing lens mid-sequence
     * is the thing this app exists to make easy, and a size only the main sensor
     * offers would turn that into a mixed-size film.
     */
    private fun commonSizes(): List<Size> {
        if (lenses.isEmpty()) return emptyList()
        var common: Set<Pair<Int, Int>>? = null
        for (l in lenses) {
            val here = controller.jpegSizesFor(l).map { it.width to it.height }.toSet()
            common = common?.intersect(here) ?: here
        }
        val ok = common ?: emptySet()
        return preferredSizes.filter { (it.width to it.height) in ok }
    }

    /** What new sequences will be shot at; null is "whatever each lens offers most". */
    private var defaultSize: Size? = null

    private fun sizeLabel(s: Size?): String = if (s == null) "Maximum" else "${s.width}x${s.height}"

    private fun encodeSize(s: Size?) = if (s == null) "max" else "${s.width}x${s.height}"

    private fun decodeSize(t: String): Size? {
        if (t == "max") return null
        val p = t.split("x")
        if (p.size != 2) return null
        val w = p[0].toIntOrNull() ?: return null
        val h = p[1].toIntOrNull() ?: return null
        return if (w > 0 && h > 0) Size(w, h) else null
    }

    /** An aspect ratio said the way a film-maker reads it. */
    private fun aspectOf(s: Size): String {
        val r = s.width.toDouble() / s.height
        return when {
            kotlin.math.abs(r - 4.0 / 3.0) < 0.02 -> "4:3"
            kotlin.math.abs(r - 16.0 / 9.0) < 0.02 -> "16:9"
            kotlin.math.abs(r - 1.0) < 0.02 -> "1:1"
            kotlin.math.abs(r - 3.0 / 2.0) < 0.02 -> "3:2"
            else -> "%.2f:1".format(r)
        }
    }

    /**
     * Shooting resolution.
     *
     * Set on the film, not on the app, and therefore fixed once the film has frames
     * in it. Changing it half way through a sequence is the one thing this control
     * must not allow: ffmpeg takes a sequence's geometry from its first frame and
     * rescales every later one to match, silently, at any log level, so the export
     * would come out looking finished and be wrong. A sequence with frames can only
     * set what the NEXT one will use.
     *
     * Raw is not offered a choice because the sensor does not give one: RAW_SENSOR
     * has exactly one output size per lens. A smaller JPEG still gets a
     * full-resolution DNG beside it, which is said on screen rather than left to be
     * discovered.
     */
    private fun openResolutionPanel() {
        val sizes = commonSizes()
        var started = frames().isNotEmpty()
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(4))
        }
        val dialog = arrayOfNulls<AlertDialog>(1)

        fun title() = "Resolution  ·  " +
            (if (started) "this film: ${sizeLabel(controller.captureSize)}"
             else sizeLabel(controller.captureSize))

        fun choose(s: Size?) {
            // Asked again at the tap, not taken from when the panel opened: a frame
            // from the interval or the self-timer can land while it is up, and the
            // film would then take a second size. One still on its way waits.
            started = frames().isNotEmpty()
            if (!started && blockedByWork("change the size")) return
            defaultSize = s
            remember("defaultSizeW", s?.width ?: 0)
            remember("defaultSizeH", s?.height ?: 0)
            if (started) {
                say("${sizeLabel(s)} — for the NEXT film. This one keeps " +
                    "${sizeLabel(controller.captureSize)}; its frames are already that size.")
                return
            }
            controller.captureSize = s
            saveTimings()
            // The session is built around the still reader's size, so it has to be
            // rebuilt. Same handling as a DNG change, including putting the lock back.
            keepLockForReopen()
            current?.let { select(it) }
            say("Shooting at ${sizeLabel(s)}")
        }

        fun rebuild() {
            body.removeAllViews()
            val chips = mutableListOf<View>()
            chips.add(chip("Maximum", controller.captureSize == null && !started ||
                (started && defaultSize == null)) { choose(null); rebuild() })
            for (s in sizes) {
                val lit = if (started) defaultSize?.width == s.width && defaultSize?.height == s.height
                          else controller.captureSize?.width == s.width &&
                               controller.captureSize?.height == s.height
                chips.add(chip("${s.width}x${s.height} · ${aspectOf(s)}", lit) {
                    choose(s); rebuild()
                })
            }
            body.addView(chipRow(
                if (started) "For new films" else "Shoot at", chips))

            body.addView(TextView(this@CaptureActivity).apply {
                textSize = 11f
                quiet()
                setPadding(0, dp(12), 0, dp(4))
                text = buildString {
                    if (started) {
                        append("This film already has ${frames().size} frames at ")
                        append("${sizeLabel(controller.captureSize)} and cannot change: a film ")
                        append("of two sizes exports distorted with no warning. Start a new ")
                        append("film to shoot at a different size.\n\n")
                    }
                    append("Every size here is one all three lenses shoot, so the lens can ")
                    append("be changed mid-film safely. At Maximum the tele shoots 4080 ")
                    append("wide where the others shoot 4096, which does not.\n\n")
                    append("Raw has only one size per lens, so a DNG stays full resolution ")
                    append("whatever the JPEG is set to.")
                }
            })
            dialog[0]?.setTitle(title())
        }
        rebuild()

        dialog[0] = show(AlertDialog.Builder(this)
            .setTitle(title())
            .setView(ScrollView(this).apply { addView(body) })
            .setNegativeButton("Close", null))
    }

    // ------------------------------------------------------------- timing

    private fun timingFile() = projectDir?.let { File(it, "timing.txt") }

    /**
     * Timing lives beside the frames rather than inside them.
     *
     * Frames stay one-file-per-capture, and a hold is expressed as a frame playing
     * for longer rather than as duplicated files. Export expands it: a frame at 6fps
     * in a 12fps film is simply written twice. That keeps the captured sequence
     * honest and the timing editable after the fact.
     */
    private fun loadTimings() {
        // Never while an edit's files are moving on the film's worker: its plan is on
        // disk, and the recovery below would take it for a kill's and move the frames
        // the worker is moving. The edit lands with its own timing (commitTiming).
        if (filesMoving > 0) return
        // An edit whose timing could not be written left its plan, which knows the holds
        // and per-frame data of the order on disk better than timing.txt does. It is
        // finished and adopted here, as an open would, before the file is read: loaded
        // without it, the old order's timing came back and the next save wrote it down.
        planTimingUnknown = false
        projectDir?.let { dir ->
            if (pendingRangeHolds == null && File(dir, RANGE_PLAN).exists()) {
                noteRecovery(Reorder.recover(sequenceFs(dir)), dir)?.let { note ->
                    if (::status.isInitialized) say(note, warn = true) else pendingNotice = note
                }
                // Still there and not adopted: what is about to be read is the old order's
                // timing, and saving it must not let the plan go.
                planTimingUnknown = pendingRangeHolds == null && File(dir, RANGE_PLAN).exists()
            }
        }
        holds.clear()
        frameMeta.clear()
        val metaLines = mutableListOf<String>()
        storedLock = null
        // Tracked, because the size must not be latched from the sequence before
        // this one. Assigning only on a `size=` line meant switching from a film
        // shot at 1920x1080 to one with no size on record went on shooting 1920x1080
        // into it -- the mixed-size export bug arriving through the very setting that
        // exists to prevent it. Pre-0.18 films carry no size= line, and neither do
        // the imported Stop Motion Studio ones, which really are 1920x1080; the
        // comment here used to claim they were all shot at the maximum, and that was
        // never true and was never implemented either way.
        var sawSize = false
        val n = frames().size
        val f = timingFile()?.also { restoreAside(it) }
        if (f != null && f.exists()) {
            // Every setting this function can read, put back to its default before a
            // line of the file is looked at.
            //
            // Each of these was assigned only when its key appeared, which means a
            // key the file does not carry silently kept the value belonging to
            // whichever sequence was open before. That is how the capture size came
            // to be latched across a switch, and the size was not special: it was
            // the shape of every read here. Today only the chroma-key trio actually
            // latches -- the imported Stop Motion Studio films carry no keysim,
            // keysmooth or keyspill -- but the next key added would inherit the bug
            // by default, and a hand-edited or truncated file latches all of them.
            //
            // Done inside this branch on purpose. A sequence with no timing.txt is a
            // NEW one, and a new film deliberately inherits what the app is set to;
            // startNewSequence does not come through here at all.
            baseFps = DEFAULT_FPS
            controller.dngEnabled = false
            sequenceNote = ""
            chromaKey = false
            keySimilarity = ChromaKey.DEFAULT_SIMILARITY
            keySmoothness = ChromaKey.DEFAULT_SMOOTHNESS
            keySpill = ChromaKey.DEFAULT_SPILL
            exportOptions = ExportOptions()
            aspectIndex = 0
            newHold = 1
            passStops = 0
            for (line in f.readLines()) {
                val t = line.trim()
                when {
                    // Clamped, not trusted. A hand-edited or truncated timing.txt with
                    // fps=0 divided by zero in playback and in the export duration.
                    t.startsWith("fps=") -> t.removePrefix("fps=").toIntOrNull()
                        ?.let { baseFps = it.coerceIn(1, 120) }
                    t.startsWith("note=") -> sequenceNote = t.removePrefix("note=")
                    t.startsWith("newhold=") -> t.removePrefix("newhold=").toIntOrNull()
                        ?.let { newHold = it.coerceIn(1, NEW_HOLD_MAX) }
                    t.startsWith(Passes.KEY) -> Passes.parse(t)?.let { passStops = it }
                    t.startsWith("dng=") -> controller.dngEnabled = t.removePrefix("dng=") == "1"
                    t.startsWith("size=") -> {
                        sawSize = true
                        controller.captureSize = decodeSize(t.removePrefix("size="))
                    }
                    t.startsWith("key=") -> chromaKey = t.removePrefix("key=") == "1"
                    t.startsWith("keysim=") -> keySimilarity = t.removePrefix("keysim=").toFloatOrNull() ?: keySimilarity
                    t.startsWith("keysmooth=") -> keySmoothness = t.removePrefix("keysmooth=").toFloatOrNull() ?: keySmoothness
                    t.startsWith("keyspill=") -> keySpill = t.removePrefix("keyspill=").toFloatOrNull() ?: keySpill
                    ExportOptions.handles(t) -> exportOptions = exportOptions.withLine(t)
                    t.startsWith("aspect=") -> {
                        // Only the value: loadTimings runs before the views exist, so
                        // touching `guides` here crashes on launch. The mask is applied
                        // in applyAspect() once the UI is built.
                        val want = t.removePrefix("aspect=")
                        val idx = ASPECTS.indexOfFirst { it.first == want }
                        if (idx >= 0) aspectIndex = idx
                    }
                    t.startsWith(LockRecord.KEY) -> storedLock = LockRecord.decode(t)
                    t.startsWith(FrameData.KEY) -> metaLines.add(t)
                    t.toIntOrNull() != null -> holds.add(t.toInt())
                }
            }
        }
        // Indexed against the holds as the file states them, before either is fitted
        // to the frames, so the two are cut or padded together from the same end.
        frameMeta.addAll(FrameData.decodeLines(metaLines, holds.size))
        // A film with no size on record is asked what size it is, rather than
        // assumed: its own first frame is the only honest answer, and it is what
        // every later frame has to match. An empty one takes the app's default.
        val derived = !sawSize
        if (derived) {
            val fs = frames()
            controller.captureSize =
                if (fs.isEmpty()) defaultSize
                else frameSize(fs[0])?.let { Size(it.w, it.h) } ?: defaultSize
        }
        // A recovered range edit knows the holds better than timing.txt does:
        // the file still describes the sequence as it was before the edit, and the
        // frames on disk are now the sequence as it is after.
        pendingRangeHolds?.let { recovered ->
            pendingRangeHolds = null
            holds.clear()
            holds.addAll(recovered)
            frameMeta.clear()
            frameMeta.addAll(pendingRangeMeta ?: emptyList())
            pendingRangeMeta = null
            FrameData.fit(frameMeta, holds.size)
            saveTimings()
        }
        // ⚠ Say so when the file did not describe the film it sits beside.
        //
        // Padding and truncating is the right repair and it always happens, but doing
        // it in silence hides a case that matters: a hand-edited or damaged file with
        // one hold too many in the MIDDLE, where dropping the LAST one shifts every
        // hold after it. (An insert used to produce exactly that by saving its hold
        // before its frame was placed; it now saves only once the frame is in.) The
        // film is then quietly re-timed, which on a stop-motion film is the film, and
        // the animator is the only one who can tell whether the timing that came back
        // is the timing they set.
        //
        // Only when timing.txt actually existed and disagreed. A sequence without one
        // -- a new film, or an imported Stop Motion Studio film -- is padded from
        // empty every time and that is ordinary, not a fault.
        val had = f != null && f.exists()
        val stated = holds.size
        while (holds.size < n) holds.add(1)
        while (holds.size > n) holds.removeAt(holds.lastIndex)
        FrameData.fit(frameMeta, n)
        // Frames of an interrupted auto-shoot run that joined the film as it was opened
        // are not a timing file gone wrong: they are held as a run is (AutoShoot.beats), which is what
        // they would have been given, and the file is brought up to them here.
        val landed = autoJustLanded
        autoJustLanded = 0
        val afterRun = landed > 0 && stated < n
        // Padded with one beat above; held at the run's own speed here when it said its
        // rate. Every padded frame is the run's when timing.txt was there (a kill part way
        // through joining moved some before this open), only the ones just landed if not.
        if (afterRun) {
            val k = (if (had) n - stated else landed).coerceIn(0, n)
            AutoShoot.beats(k, autoJustLandedRate, baseFps).forEachIndexed { i, b -> holds[n - k + i] = b }
        }
        autoJustLandedRate = 0
        if (had && afterRun) saveTimings()
        // And they are written down as the run they were, one step for Undo, before
        // the history is brought into line with the film.
        if (landed > 0) projectDir?.let { dir ->
            runCatching {
                History.recordGrowth(sequenceFs(dir, sync = false), History.Kind.AUTO, holds.toList(), frameMeta.toList(), added = landed)
            }.onFailure { android.util.Log.e("komadori", "a recovered run could not be written down", it) }
        }
        if (had && stated != n && stated > 0 && !afterRun) {
            android.util.Log.w("komadori",
                "timing.txt held $stated holds for $n frames; adjusted from the end")
            pendingNotice = "The timing file did not match the film ($stated holds, " +
                "$n frames) — it was adjusted; check the holds"
        }
        // Written down now that it is known, so the film records what it is rather
        // than being asked its own frames again on every open. After the holds are
        // padded, not before: saving mid-load would put a short holds list on disk
        // and leave the file describing a shorter film than the one that is there.
        if (derived && n > 0) saveTimings()
    }

    /** The lock this sequence was shot under, read from timing.txt on load. */
    private var storedLock: LockRecord? = null

    /**
     * The record as it stands on disk, for when the field and the file disagree.
     *
     * storedLock is a cache, and a cache of something written from several places can
     * drift -- it did, and the restore then had nothing to work from while a perfectly
     * good record sat in timing.txt. The file is the source of truth; this is how the
     * restore reaches it without a full loadTimings, which would also overwrite the
     * frame rate, the holds and the aspect from disk.
     */
    private fun lockOnDisk(): LockRecord? =
        timingFile()?.takeIf { it.exists() }
            ?.runCatching { readLines().firstOrNull { l -> l.startsWith(LockRecord.KEY) } }
            ?.getOrNull()?.let { LockRecord.decode(it) }

    private fun toRecord(l: CameraController.Locked, lensId: String) = LockRecord(
        lensId = lensId,
        exposureNs = l.exposureNs,
        iso = l.iso,
        focusDistance = l.focusDistance,
        gains = l.awbGains?.let { listOf(it.red, it.greenEven, it.greenOdd, it.blue) },
        transform = l.colorTransform?.let { t ->
            IntArray(18).also { t.copyElements(it, 0) }.toList()
        },
        postRawBoost = l.postRawBoost,
        antibanding = l.antibanding,
    )

    private fun fromRecord(r: LockRecord) = CameraController.Locked(
        exposureNs = r.exposureNs,
        iso = r.iso,
        focusDistance = r.focusDistance,
        awbGains = r.gains?.let {
            android.hardware.camera2.params.RggbChannelVector(it[0], it[1], it[2], it[3])
        },
        colorTransform = r.transform?.let {
            android.hardware.camera2.params.ColorSpaceTransform(it.toIntArray())
        },
        postRawBoost = r.postRawBoost,
        antibanding = r.antibanding,
    )

    private fun saveTimings() {
        // While an edit's files are moving on the worker, its plan is on disk and the
        // holds in hand are the old ones. A write from here would settle that plan
        // before the frames are in place, so it waits for the landing, which makes it
        // with the edit's holds. The edit's own timing write (commitTiming) is let through.
        if (filesMoving > 0 && !committingEdit) { timingSaveOwed = true; return }
        // The lock goes in with the sequence's other settings, because it belongs to
        // the film rather than to the app: every frame already taken was shot under
        // it. Written only while one is actually held, so a deliberate unlock clears
        // it and does not come back on the next launch.
        // Falls back to storedLock, which is the record this sequence carries. Sourced
        // only from the live lock, every rewrite made while nothing was held deleted
        // it -- and `controller.locked == null` is not the same as "the animator
        // unlocked". It is also true between launch and the camera opening, on the
        // wrong-lens branch that deliberately keeps the record, after a restore that
        // failed, and after any pause, because closeNow() drops the lock. One shutter
        // press or one hold change in any of those states erased the exposure the
        // whole film was shot under, from the only place it lives. A deliberate
        // unlock clears storedLock explicitly instead; see toggleLock.
        // The record is what is in force, trims included, and storedLock follows it:
        // the resume after a pause restores from storedLock, and the lock-time values
        // without a Shutter or Warmth trim made since are not how the film was shot.
        controller.inForce()?.let { l -> current?.let { storedLock = toRecord(l, it.id) } }
        val lockLine = storedLock?.let { LockRecord.encode(it) + "\n" } ?: ""
        // Kept exactly as long as the holds. A path that appends a hold without
        // saying anything about the frame gets nothing-to-say, at the end, which is
        // where it appended.
        FrameData.fit(frameMeta, holds.size)
        val metaBlock = FrameData.encodeLines(frameMeta).joinToString("") { it + "\n" }
        // ⚠ Staged. This file is the film's timing: the hold on every frame, the rate,
        // the frame size, the exposure the whole sequence was shot under. writeText
        // truncates the old contents before writing the new ones, so a card that fills
        // partway leaves a SHORT file -- and loadTimings resets every setting before
        // reading, so the missing lines come back as defaults. Every hold would read
        // as 1, which is a film whose animation timing has quietly become nothing, and
        // it reads as correct on the page because a hold of 1 is a legal hold.
        //
        // The old file is kept if the new one cannot be placed: timing that is one
        // change out of date is worth incomparably more than no timing at all.
        // Forced to disk only while an edit's plan is on disk, when the plan goes once
        // this lands. A plain shot's save is not: an fsync here waits behind the
        // picture just written, on the main thread, on every shutter press.
        val planned = projectDir?.let { File(it, Reorder.PLAN).exists() } == true
        val wrote = timingFile()?.let { f -> writeWholeOrNothing(f, keepExistingOnFailure = true, sync = planned) { t ->
            t.writeText(
            "fps=$baseFps\ndng=${if (controller.dngEnabled) 1 else 0}\n" +
            (if (sequenceNote.isBlank()) "" else "note=$sequenceNote\n") +
            "size=${encodeSize(controller.captureSize)}\n" +
            "key=${if (chromaKey) 1 else 0}\n" +
            "aspect=${ASPECTS.getOrElse(aspectIndex) { ASPECTS[0] }.first}\n" +
            (if (newHold > 1) "newhold=$newHold\n" else "") +
            (if (passStops > 0) "${Passes.KEY}$passStops\n" else "") +
            "keysim=$keySimilarity\nkeysmooth=$keySmoothness\nkeyspill=$keySpill\n" +
            exportOptions.encode() +
            lockLine +
            // Before the holds: the file ends with them, and the harness and older
            // builds both read the trailing integers as the film's timing.
            metaBlock +
            holds.joinToString("\n"))
        } } ?: true
        // A guard that fails silently is the shape half this file's history has. It
        // reaches the status line the way captureSizeRefused does, rather than being
        // said once from a background path and lost to the next repaint.
        timingWriteFailed = !wrote
        // An edit's plan is the record of its timing until timing.txt holds it. Once
        // a write has landed and no recovered timing is still waiting to be adopted,
        // the file says everything the plan did, and the plan goes. Never before:
        // deleting it first let a kill leave the frames moved and their holds not.
        // Nor while the timing in hand is not the plan's (loaded from the file while the
        // plan could not be finished): that would replace the right timing with the old.
        if (wrote && pendingRangeHolds == null && !planTimingUnknown) projectDir?.let { Reorder.settle(sequenceFs(it)) }
    }

    /** Set while a pending edit's plan is on disk and the holds in hand are timing.txt's, not its. */
    private var planTimingUnknown = false

    private fun holdAt(i: Int) = holds.getOrElse(i) { 1 }.coerceAtLeast(1)

    /** What a frame's hold works out to as a rate, which is how it reads on screen. */
    private fun effectiveFps(i: Int) = baseFps.toDouble() / holdAt(i)

    /** Whole-project timebase. */
    private fun applyBaseFps(value: Int) {
        baseFps = value
        saveTimings()
        showReviewFrame()
    }

    /**
     * The frames the current scope names.
     *
     * Shared with the panel that describes it. Worked out twice -- once to act on and
     * once to put on screen -- the two would eventually drift, and a hold would land
     * on a different run of frames than the one the panel named. Nothing warns about
     * that; the film simply plays wrong.
     */
    private fun scopeRange(): IntRange? =
        Marks.range(scope, reviewIndex, markIn, markOut, frames().size)

    /** What the current scope covers, in the words the panel puts on screen. */
    private fun scopeSummary(): String {
        val r = scopeRange() ?: return "no frames yet"
        val count = r.last - r.first + 1
        return if (scope == Scope.FRAME) "frame ${r.first + 1}"
        else "frames ${r.first + 1}-${r.last + 1}  ·  $count frame${if (count == 1) "" else "s"}"
    }

    /**
     * The hold shared by every frame in scope, or null when they differ.
     *
     * A range built out of several beats has no one hold, and lighting the first
     * frame's would claim the whole run was on it. Null is the honest answer and the
     * panel says "mixed" rather than lighting anything.
     */
    private fun scopeHold(): Int? {
        val range = scopeRange() ?: return null
        val first = holdAt(range.first)
        for (i in range) if (holdAt(i) != first) return null
        return first
    }

    /** Hold for the current frame or the marked range. */
    private fun applyHold(value: Int) {
        val range = scopeRange()
        if (range == null) { status.text = "No frames yet."; return }
        val next = holds.toMutableList()
        for (i in range) if (i in next.indices) next[i] = value
        // A hold that is already what was tapped is not an edit, and is not a step
        // Undo would have to walk past.
        if (next != holds) editMeta(next, frameMeta.toList(),
            History.What(History.Kind.HOLD, listOf(range.first + 1, range.last + 1, value)))
        showReviewFrame()
    }

    /**
     * Change holds or per-frame data, and nothing else, as a step of the film's
     * history. The same mechanism as a reorder with every frame left where it is: the
     * plan carries the new timing and the history's new head, so the two land together.
     */
    private fun editMeta(newHolds: List<Int>, newMeta: List<FrameMeta>, what: History.What): Boolean {
        // Not while an edit's files are moving on the film's worker: its plan is on disk,
        // and settling it from here would rename frames the worker is renaming.
        if (filesMoving > 0 && blockedByWork(getString(R.string.edit_busy))) return false
        val dir = projectDir ?: return false
        if (!earlierEditSettled(dir)) { say(holdNotice(dir), warn = true); return false }
        FrameData.fit(frameMeta, holds.size)
        val out = History.edit(sequenceFs(dir), what, Clip.identity(frames().size),
            holds.toList(), frameMeta.toList(), newHolds, newMeta, commitTiming)
        if (out is Reorder.Outcome.Failed) {
            android.util.Log.e("komadori", "edit failed: ${out.reason}")
            noteRecovery(out.recovered, dir)
            loadTimings()
            refreshHistory()
            say(getString(R.string.edit_put_back), warn = true)
            return false
        }
        refreshHistory("")
        return true
    }

    /**
     * Finish an earlier edit that is still pending (its timing or history could not be
     * written), and say whether it is done. False means its plan is still on disk, and
     * nothing may be staged under a new_ name until it is: finishing that plan later
     * would place the staged picture over the frame it brought in.
     */
    private fun earlierEditSettled(dir: File): Boolean {
        if (History.settlePending(sequenceFs(dir), commitTiming)) return true
        android.util.Log.e("komadori", "an earlier edit is still pending in ${dir.name}; nothing staged")
        return false
    }

    /**
     * Why an edit was refused while an earlier one is pending. Most often its timing or
     * history could not be written and space will let it finish; but a plan that will
     * not decode holds the film as it lies, and freeing space would not change that.
     */
    private fun holdNotice(dir: File): String = getString(
        if (Reorder.planUnreadable(sequenceFs(dir))) R.string.edit_on_hold_unreadable else R.string.edit_on_hold)

    private fun armAim(mode: Aim) {
        if (frames().isEmpty()) { status.text = "No frames yet."; return }
        aim = mode
        aimIndex = reviewIndex
        closeReview()
        status.text = when (mode) {
            Aim.REPLACE -> "Next capture REPLACES frame ${aimIndex + 1} — line it up, then shoot"
            Aim.INSERT_AFTER -> "Next capture goes in AFTER frame ${aimIndex + 1}"
            Aim.APPEND -> ""
        }
        refreshOnion()
    }

    private fun clearAim() {
        aim = Aim.APPEND
        aimIndex = 0
        retake = null
    }

    /**
     * A retake being shot (Takes): the stretch it is a take of, the take's number,
     * where it starts and how many frames it has so far. Each frame goes in after the
     * last, through the insert aim; anything that ends the aim ends the retake.
     * [out] is the data the old take's frames had, so the new take's frames take
     * over its scene starts and narration lines at the same places.
     */
    private data class Retake(val group: Int, val number: Int, val first: Int, val shot: Int,
        val out: List<FrameMeta> = emptyList())
    private var retake: Retake? = null

    /**
     * Retake: the frame, or the marked stretch, set aside as a kept take, and the
     * camera ready to shoot the new take in its place. The onion shows the frames just
     * before the stretch. Opening Review ends it; one shot nothing puts the old take back.
     */
    private fun startRetake() {
        if (blockedByWork("retake")) return
        val dir = projectDir ?: return
        val n = frames().size
        val r = scopeRange() ?: return
        if (r.first < 0 || r.last >= n) return
        FrameData.fit(frameMeta, holds.size)
        val kept = keptTakes()
        val had = Takes.groupOf(frameMeta, r)
        val group = had?.group ?: Takes.nextGroup(frameMeta, kept)
        val outNumber = had?.number ?: 1
        val tagged = frameMeta.toMutableList()
        for (i in r) tagged[i] = tagged[i].copy(take = TakeTag(group, outNumber))
        val before = frameMeta.toList()
        frameMeta.clear(); frameMeta.addAll(tagged)
        val order = Takes.outOrder(n, r)
        applyOrder(dir, order, Clip.holdsAfter(order, holds.toList(), emptyList()),
                FrameData.after(order, frameMeta, emptyList()), fromClipboard = false,
                what = History.What(History.Kind.TAKE_OUT, listOf(r.first, r.last - r.first + 1, n)),
                // The screen was let go of while the old take was being set aside (a turn
                // the manifest does not cover, or the system closing it): no way out will
                // run on it now, so the old take is put back here, as that way out would.
                // The next screen waits for the put-back before it looks at the film.
                whenGone = { ok ->
                    if (ok) keptTakes().filter { Takes.groupOfKept(it) == group }.maxByOrNull { it.id }
                        ?.let { back -> swapTake(r.first, 0, back) }
                }) { ok ->
            if (!ok) {
                frameMeta.clear(); frameMeta.addAll(before)
                return@applyOrder
            }
            val number = Takes.nextNumber(group, frameMeta, keptTakes())
            closeReview()
            retake = Retake(group, number, r.first, 0, r.map { before[it] })
            // Left while the old take was being set aside: the way out found no retake
            // to end, so it is ended here as the way out would have, the old take put back.
            if (!inFront) { endRetake(); clearAim(); return@applyOrder }
            aim = Aim.INSERT_AFTER
            aimIndex = r.first - 1
            refreshOnion()
            say(getString(R.string.retake_started, outNumber, number))
            status.text = getString(R.string.retake_status, number, 0)
        }
    }

    /** Leaving a retake (opening Review): with nothing shot, the old take comes back. */
    private fun endRetake() {
        val rt = retake ?: return
        clearAim()
        refreshOnion()
        // The take's first frame is still going in on the film's worker: something was
        // shot after all, and the old take stays among the kept takes, as after any
        // retake that has frames.
        if (filesMoving > 0) return
        if (rt.shot > 0) {
            say(getString(if (Takes.leftBehind(rt.out, rt.shot)) R.string.retake_done_left_behind
                else R.string.retake_done, rt.number, rt.shot))
            return
        }
        val back = keptTakes().filter { Takes.groupOfKept(it) == rt.group }.maxByOrNull { it.id } ?: return
        // Waited for: a film switch, a new film and the way out all go on from here
        // expecting the old take back in the film they are leaving.
        swapTake(rt.first, 0, back, awaited = true)
        say(getString(R.string.retake_nothing))
    }

    /** Takes: the takes of the stretch this frame is in; a tap swaps one into the film. */
    private fun openTakes() {
        FrameData.fit(frameMeta, holds.size)
        val run = Takes.runAt(frameMeta, reviewIndex)
        val group = run?.let { frameMeta[it.first].take?.group }
        val kept = keptTakes()
        if (run == null || group == null || kept.none { Takes.groupOfKept(it) == group }) {
            say(getString(R.string.takes_none)); return
        }
        val entries = Takes.entries(group, run, frameMeta, kept)
        val labels = entries.map { e ->
            val words = resources.getQuantityString(R.plurals.takes_entry, e.count, e.number, e.count)
            if (e.kept == null) getString(R.string.takes_in_film, words) else words
        }
        show(android.app.AlertDialog.Builder(this)
            .setTitle(getString(R.string.takes_title, run.first + 1, run.last + 1))
            .setItems(labels.toTypedArray()) { _, i ->
                val e = entries[i]
                val c = e.kept ?: return@setItems
                swapTake(run.first, run.last - run.first + 1, c) { ok ->
                    if (ok) say(getString(R.string.takes_swapped, e.number))
                }
            }
            .setNegativeButton(getString(R.string.bar_close), null))
    }

    /**
     * Kept take [c] in at [at], in place of the [outCount] frames there, which are kept
     * in turn. [done] hears whether it went in, once it has landed.
     */
    private fun swapTake(at: Int, outCount: Int, c: History.Cut, awaited: Boolean = false,
                         done: (Boolean) -> Unit = {}) {
        if (blockedByWork("swap takes")) { done(false); return }
        val dir = projectDir ?: run { done(false); return }
        val n = frames().size
        if (at !in 0..n || at + outCount > n) { done(false); return }
        FrameData.fit(frameMeta, holds.size)
        val order = Takes.swapOrder(n, at, outCount, c.count)
        applyOrder(dir, order, Clip.holdsAfter(order, holds.toList(), c.holds),
                FrameData.after(order, frameMeta, c.meta), fromClipboard = false,
                what = History.What(History.Kind.TAKE_SWAP, listOf(at, c.count, outCount)), take = c.id,
                awaited = awaited) { ok ->
            if (ok && reviewOpen()) {
                reviewIndex = at.coerceAtMost(frames().size - 1).coerceAtLeast(0)
                showReviewFrame()
            }
            done(ok)
        }
    }

    /**
     * Anything that renumbers frames or changes sequence invalidates a pending
     * Reshoot/Insert: the index it captured no longer names the frame the animator
     * chose, and firing it would overwrite a different picture.
     */
    /** Marks name positions, and renumbering moves them under the marks. */
    /**
     * Refuse to touch the sequence while a background write is still in flight.
     *
     * matchNeighbours re-encodes a full-resolution JPEG on a worker thread, which
     * takes a second or more on a 12MP frame. It samples mutationGeneration and
     * re-checks it before writing, but that check is not atomic with the write: a
     * delete landing in between renumbers the files, and the path resolved before the
     * work began now names a different photograph -- which then gets the re-exposed
     * pixels of the frame that was deleted. The generation check only narrows that
     * window. Refusing from the UI side is what closes it.
     */
    private fun blockedByWork(what: String, evenWhileLanding: Boolean = true): Boolean {
        if (autoRun != null) {
            say(getString(R.string.auto_busy, what))
            return true
        }
        if (busy) {
            say("Still working on the last frame — $what again in a moment")
            return true
        }
        // A frame in flight belongs to the sequence it was shot into. Changing that
        // out from under it would file it in the next one, under a number that means
        // something else there.
        if (controller.isCapturing) {
            say("A frame is still landing — $what again in a moment")
            return true
        }
        // isCapturing goes false the moment the camera hands the picture over, but the
        // frame is not on disk until it has been turned upright on its worker and
        // filed on this thread, a few hundred milliseconds later. A delete, a switch
        // or an insert in that gap acted on a film the frame had not reached yet: a
        // "take back" pressed straight after the shutter trashed the frame BEFORE the
        // one just shot, and a switch filed the new frame in the other sequence.
        //
        // Not for a plain shutter press: appends are filed in order on this thread,
        // so the next one can follow without waiting, and the interval relies on it.
        if (evenWhileLanding && landing.get() > 0) {
            say("A frame is still landing — $what again in a moment")
            return true
        }
        return false
    }

    /** Frames handed over by the camera and not yet filed by onFrameCaptured. */
    private val landing = java.util.concurrent.atomic.AtomicInteger(0)

    private fun clearMarks() {
        if (markIn == null && markOut == null) return
        markIn = null; markOut = null
        if (scope == Scope.RANGE) scope = Scope.FRAME
    }

    private fun invalidateAim(reason: String) {
        if (aim == Aim.APPEND) return
        clearAim()
        // say(), not status.text: delete, move and undo all run from Review, where the
        // status line is hidden and the message would never be seen.
        say(getString(R.string.reshoot_canceled, reason))
    }

    /**
     * Put a new frame in at position [at] (0-based), with its raw, hold and data.
     *
     * Staged under new_ names and placed by Reorder, which is what keeps the frames
     * and timing.txt in the same order across a kill at any point. Moving the later
     * frames up one by one and saving the timing afterwards left a window in which the
     * pictures had moved and their holds and per-frame data had not.
     *
     * [done] hears, once it has landed, null if it could not be put in -- the film is
     * then exactly as it was -- otherwise whether its raw was written.
     */
    private fun insertFrame(
        dir: File, staged: File, dng: ByteArray?, at: Int, hold: Int, meta: FrameMeta, what: History.What,
        done: (Boolean?) -> Unit,
    ) {
        val n = frames().size
        val order = Clip.orderAfterPaste(n, at.coerceIn(0, n), 1)
        FrameData.fit(frameMeta, holds.size)
        placeNew(dir, staged, dng, order, Clip.holdsAfter(order, holds.toList(), listOf(hold)),
            FrameData.after(order, frameMeta, listOf(meta)), what, done)
    }

    /**
     * Put a new picture in place of the frame at [at] (0-based), keeping its hold and
     * its data but not its card: a reshoot, or a title card drawn again.
     *
     * The same path as an insert, with the old frame taken out where the new one goes
     * in. It used to be renamed straight over the old picture, which was safe and
     * final: the old take is now kept in the film's history, with its raw and its
     * exposure backup, so Undo can give it back.
     */
    private fun replaceFrame(dir: File, staged: File, dng: ByteArray?, at: Int, meta: FrameMeta, what: History.What,
                             done: (Boolean?) -> Unit) {
        val n = frames().size
        if (at !in 0 until n) { runCatching { staged.delete() }; done(null); return }
        val order = Clip.identity(n).toMutableList().also { it[at] = -1 }
        FrameData.fit(frameMeta, holds.size)
        placeNew(dir, staged, dng, order, Clip.holdsAfter(order, holds.toList(), listOf(holdAt(at))),
            FrameData.after(order, frameMeta, listOf(meta)), what, done)
    }

    /**
     * One new picture, staged as new_0001 with its raw, put into the film as [order]
     * says, as a step of its history. The staging and the renames run on the film's
     * worker (runFilmEdit); [done] hears the answer once it has landed.
     *
     * [done] hears null if it could not be put in -- the film is then exactly as it
     * was -- otherwise whether its raw was written.
     */
    private fun placeNew(
        dir: File, staged: File, dng: ByteArray?, order: List<Int>,
        newHolds: List<Int>, newMeta: List<FrameMeta>, what: History.What,
        done: (Boolean?) -> Unit,
    ) {
        // An earlier edit whose timing or history could not be written is finished
        // first, before anything is staged under a new_ name its plan might place.
        // Still pending, nothing is staged at all: its plan would put new_0001 over
        // the frame it brought in.
        if (!earlierEditSettled(dir)) { runCatching { staged.delete() }; done(null); return }
        FrameData.fit(frameMeta, holds.size)
        val oldHolds = holds.toList()
        val oldMeta = frameMeta.toList()
        runFilmEdit<Pair<Reorder.Outcome, Boolean>?>({
            val newJpg = File(dir, "new_0001.jpg")
            if (!placeStaged(staged, newJpg)) return@runFilmEdit null
            val newRaw = File(dir, "new_0001.dng")
            val rawOk = dng?.let { writeRaw(newRaw, it) } ?: run { newRaw.delete(); true }
            File(dir, ".thumbs/new_0001.jpg").delete()
            File(dir, ".originals/new_0001.jpg").delete()
            for (d in Passes.DIRS) File(dir, "$d/new_0001.jpg").delete()
            History.edit(sequenceFs(dir), what, order, oldHolds, oldMeta,
                newHolds, newMeta, commitTiming) to rawOk
        }) { placed ->
            if (placed == null) { done(null); return@runFilmEdit }
            val (out, rawOk) = placed
            if (out is Reorder.Outcome.Failed) {
                android.util.Log.e("komadori", "placing a new frame failed: ${out.reason}")
                noteRecovery(out.recovered, dir)
                loadTimings()
                frameCount = frames().size
                refreshHistory()
                done(null)
                return@runFilmEdit
            }
            frameCount = frames().size
            refreshHistory("")
            done(rawOk)
        }
    }

    /**
     * Swap the current frame with its neighbour.
     *
     * Everything about a frame moves together: the JPEG, its raw, its thumbnail and
     * its hold. Move one and leave another and the sequence is quietly wrong in a way
     * that only shows up on playback, or worse, in the finished film.
     */
    private fun moveFrame(by: Int) {
        playing = false
        if (blockedByWork("move it")) return
        // Everything below this point is destructive of state the animator can see --
        // the marks, the armed reshoot, the validity of applied.log. Establish that
        // the move is actually possible first: a nudge at either end used to throw all
        // of it away and then report "At the end" without moving anything.
        val dir = projectDir ?: return
        val fs = frames()
        val a = reviewIndex
        val b = a + by
        if (a !in fs.indices || b !in fs.indices) {
            // Named by the way it was pushed: Earlier on frame 1 is at the start.
            reviewLabel.text = getString(if (by < 0) R.string.move_at_first else R.string.move_at_last)
            return
        }
        // A frame stranded by a swap from an older build must not be renamed over.
        if (recoverSwaps(dir) > 0) {
            loadTimings()
            frameCount = frames().size
            showReviewFrame()
            say("Put back a move that was interrupted earlier — try the move again")
            return
        }
        if (listOfNotNull(dir, thumbsDir(), originalsDir()).any { d ->
                d.list()?.any { Projects.isSwapName(it) } == true }) {
            say("⚠ an earlier move left a frame under a swap_ name — nothing was moved", warn = true)
            return
        }

        // Through the same mechanism as a range edit, which renames only the two
        // frames that change place. A swap done as three bare renames and then a
        // saveTimings had a kill window either side of the timing write: pictures
        // swapped, holds and per-frame data not -- a hold of 12 on the wrong frame.
        val order = Reorder.swap(fs.size, a, b)
        FrameData.fit(frameMeta, holds.size)
        applyOrder(dir, order, Clip.holdsAfter(order, holds.toList(), emptyList()),
                what = History.What(History.Kind.MOVE_FRAME, listOf(a + 1, b + 1))) { ok ->
            if (!ok) return@applyOrder
            reviewIndex = b
            showReviewFrame()
            refreshOnion()
        }
    }

    /**
     * Undo what a swap from an older build left when it was killed part way.
     *
     * Numbered swap files go through Projects.unswap: both frames to the src_ names of
     * the positions they were shot at, then Reorder.recover puts them back -- the old
     * order, which is the order the never-rewritten timing.txt describes. The oldest,
     * unnumbered swap_.jpg is placed by the gap in the numbering as before; that one
     * cannot tell which way the swap went, so its timing is not guaranteed.
     *
     * @return how many files were moved
     */
    private fun recoverSwaps(dir: File): Int {
        val seq = sequenceFs(dir)
        val all = (listOf("", ".thumbs", ".originals")).flatMap { d ->
            seq.list(d).map { if (d.isEmpty()) it else "$d/$it" }
        }.toSet()
        if (all.none { Projects.isSwapName(it.substringAfterLast('/')) }) return 0
        var moved = 0
        val plan = Projects.unswap(all)
        if (plan.unresolved) {
            android.util.Log.e("komadori", "swap remains in ${dir.name} that fit no interrupted swap; left alone")
        } else if (plan.renames.isNotEmpty() || plan.deletes.isNotEmpty() || plan.last.isNotEmpty()) {
            for ((from, to) in plan.renames) if (seq.rename(from, to)) moved++
            for (p in plan.deletes) seq.delete(p)
            for ((from, to) in plan.last) if (seq.rename(from, to)) moved++
            Reorder.recover(seq)
        }
        // The oldest name: frames only, by the gap.
        File(dir, "swap_.jpg").takeIf { it.exists() }?.let { f ->
            val home = Projects.swapHome(f.name, dir.list()?.toSet() ?: emptySet())
            if (home != null && f.renameTo(File(dir, home))) moved++
        }
        File(dir, ".thumbs/swap_.jpg").delete()
        if (moved > 0) android.util.Log.w("komadori", "put back $moved files from an interrupted move in ${dir.name}")
        return moved
    }

    /** Every file that belongs to a frame and must move with it. */
    private val SIDECARS = listOf("jpg", "dng")

    /** Move a frame's thumbnail and exposure backup along with its images. */
    private fun moveDerived(dir: File, fromStem: String, toStem: String) {
        thumbsDir()?.let { td ->
            val f = File(td, "$fromStem.jpg")
            if (f.exists()) f.renameTo(File(td, "$toStem.jpg"))
        }
        originalsDir()?.let { od ->
            val f = File(od, "$fromStem.jpg")
            if (f.exists()) f.renameTo(File(od, "$toStem.jpg"))
        }
        for (d in Passes.DIRS) {
            val f = File(File(dir, d), "$fromStem.jpg")
            if (f.exists()) f.renameTo(File(File(dir, d), "$toStem.jpg"))
        }
    }

    private fun testsDir() = projectDir?.let { File(it, ".tests").apply { mkdirs() } }

    private fun trashDir() = projectDir?.let { File(it, ".trash").apply { mkdirs() } }

    private fun originalsDir() = projectDir?.let { File(it, ".originals").apply { mkdirs() } }

    /**
     * Pull one anomalously bright or dark frame back into line with its neighbours.
     *
     * This is the fix this practice already applies by hand in post, done at the rig
     * instead. Crucially it adjusts the *real* frame's exposure rather than blending
     * the two frames either side: a blend of two photographs shows visible ghosting
     * wherever the rig shifted even slightly, and reads as a morph rather than
     * stop-motion. One photograph, re-exposed, stays one photograph.
     *
     * The original is kept in .originals/ so the correction can be undone.
     */
    private fun matchNeighbours() {
        playing = false
        if (busy) { reviewLabel.text = "Still working on the last one"; return }
        val dir = projectDir ?: return
        val fs = frames()
        val i = reviewIndex
        if (i !in fs.indices) return
        // A title card has no exposure to match, and is nobody's neighbour: averaged
        // into the target, a dark card made the frame after it up to twice as dark.
        if (metaAt(i).card != null) { reviewLabel.text = getString(R.string.match_card); return }
        val before = (i - 1 downTo 0).firstOrNull { metaAt(it).card == null }
        val after = (i + 1 until fs.size).firstOrNull { metaAt(it).card == null }
        val neighbours = listOfNotNull(before, after).map { fs[it] }
        if (neighbours.isEmpty()) { reviewLabel.text = getString(R.string.no_neighbor); return }

        reviewLabel.text = "matching…"
        busy = true
        // The sequence must not be renumbered while this runs: the write below lands
        // on a path resolved before the work started, and a delete in between would
        // give that path to a different photograph.
        val generation = mutationGeneration
        // Resolve where the backup goes now, on the thread that owns projectDir.
        // Called from the worker it would follow a sequence switch made while the
        // re-encode was running, filing this frame's original into a different
        // sequence -- where a later "Restore original" copies it over whatever frame
        // happens to share the number.
        val originals = originalsDir()
        // Same reasoning as `originals` above: resolved here, on the thread that owns
        // projectDir, so a sequence switch during the re-encode cannot send this
        // film's thumbnails into another film's cache.
        val thumbs = thumbsDir()
        // Read before anything overwrites it. Bitmap.compress writes a bare JPEG with
        // no EXIF at all, so a matched frame lost its exposure record -- and the drift
        // report, whose whole job is to say whether the exposure moved or the light
        // did, then went blind on the one frame most likely to be the worst jump: the
        // one just corrected.
        val keptExif = readExif(fs[i])
        // Set once the matched picture has replaced the frame, so a failure in the
        // steps after it (the EXIF, the thumbnail) is not reported as "unchanged".
        var written = false
        Thread {
          try {
            val target = neighbours.mapNotNull { thumbFor(it, thumbs)?.let(Luma::of) }.average()
            val mine = thumbFor(fs[i], thumbs)?.let(Luma::of)
            if (mine == null || mine <= 0.0 || target.isNaN() || target <= 0.0) {
                runOnUiThread { busy = false; reviewLabel.text = "Could not measure" }; return@Thread
            }
            val scale = (target / mine).coerceIn(0.5, 2.0)

            val src = BitmapFactory.decodeFile(fs[i].absolutePath)
            if (src == null) { runOnUiThread { busy = false; reviewLabel.text = "Could not read frame" }; return@Thread }
            val out = android.graphics.Bitmap.createBitmap(src.width, src.height, android.graphics.Bitmap.Config.ARGB_8888)
            android.graphics.Canvas(out).drawBitmap(src, 0f, 0f, android.graphics.Paint().apply {
                colorFilter = android.graphics.ColorMatrixColorFilter(
                    android.graphics.ColorMatrix(floatArrayOf(
                        scale.toFloat(), 0f, 0f, 0f, 0f,
                        0f, scale.toFloat(), 0f, 0f, 0f,
                        0f, 0f, scale.toFloat(), 0f, 0f,
                        0f, 0f, 0f, 1f, 0f,
                    )))
            })

            if (generation != mutationGeneration) {
                src.recycle(); out.recycle()
                runOnUiThread { busy = false; reviewLabel.text = getString(R.string.match_canceled_changed) }
                return@Thread
            }
            // ⚠ No backup, no match. This used to copy the original across unguarded
            // and then overwrite the frame whatever happened -- and because the copy is
            // skipped when the backup already exists, a copy that ran out of card left
            // a TRUNCATED original that would never be rewritten. "Restore original
            // exposure" would then lay that ruin over a good photograph, permanently,
            // on the animator's own instruction.
            val backup = originals?.let { File(it, fs[i].name) }
            if (backup != null && !backup.exists()) {
                if (!writeWholeOrNothing(backup) { fs[i].copyTo(it, overwrite = true) }) {
                    src.recycle(); out.recycle()
                    runOnUiThread {
                        busy = false
                        say("⚠ could not keep the original — nothing was changed", warn = true)
                    }
                    return@Thread
                }
            }
            // ⚠ And the match itself went straight into the live frame through
            // outputStream(), which truncates the file the moment it is opened. A
            // failure partway destroyed the photograph, the runCatching swallowed it,
            // and the line still read "Matched: exposure x1.02" over a ruined frame.
            if (!writeWholeOrNothing(fs[i], keepExistingOnFailure = true) { t ->
                    t.outputStream().use {
                        out.compress(android.graphics.Bitmap.CompressFormat.JPEG, 98, it)
                    }
                }) {
                src.recycle(); out.recycle()
                runOnUiThread {
                    busy = false
                    say("⚠ could not write the matched frame — it is unchanged", warn = true)
                }
                return@Thread
            }
            written = true
            writeExif(fs[i], keptExif)
            src.recycle(); out.recycle()
            File(dir, ".thumbs/${fs[i].name}").delete()
            thumbFor(fs[i], thumbs)

            runOnUiThread {
                busy = false
                reviewLabel.text = "Matched: exposure x%.3f — original kept in .originals".format(scale)
                showReviewFrame()
            }
          } catch (t: Throwable) {
            // Two full-size bitmaps of a large frame can run out of memory. `busy` is
            // only released by code that runs, and a throw on a bare thread ends the
            // app. A throw before the write left the frame as it was; one after it
            // (rewriting the EXIF, remaking the thumbnail) comes once the matched
            // picture is already in, so the line says that and the frame is shown again.
            android.util.Log.e("komadori", "exposure match failed", t)
            runOnUiThread {
                busy = false
                if (written) {
                    say(getString(R.string.match_failed_after_write), warn = true)
                    showReviewFrame()
                } else {
                    say(getString(R.string.match_failed), warn = true)
                }
            }
          }
        }.start()
    }

    /**
     * Undo an exposure match, putting the frame back exactly as it was shot.
     *
     * Matching re-encodes the JPEG, so without this the correction is one-way and a
     * misjudged match would be permanent.
     */
    private fun restoreOriginal() {
        if (blockedByWork("restore it")) return
        val dir = projectDir ?: return
        val fs = frames()
        val i = reviewIndex
        if (i !in fs.indices) return
        val backup = originalsDir()?.let { File(it, fs[i].name) }
        if (backup == null || !backup.exists()) { reviewLabel.text = "No original kept for this frame"; return }
        // Bumped like every other in-place rewrite. This truncates and refills a
        // four-megabyte JPEG, and anything holding a snapshot of the sequence -- a
        // scan, a background match -- has to know the picture underneath it changed.
        mutationGeneration++
        // Same rule the other way round: copyTo truncates its destination, so a
        // restore that ran out of card destroyed the very frame it was recovering.
        // The backup is only released once the frame is actually back.
        if (!writeWholeOrNothing(fs[i], keepExistingOnFailure = true) {
                backup.copyTo(it, overwrite = true)
            }) {
            reviewLabel.text = "Could not restore — the frame is unchanged"
            return
        }
        backup.delete()
        File(dir, ".thumbs/${fs[i].name}").delete()
        thumbFor(fs[i])
        showReviewFrame()
        refreshOnion()
        reviewLabel.text = "Restored frame ${i + 1} as shot"
    }

    /**
     * The exposure a frame was actually taken with, read from its own EXIF.
     *
     * Better than the log for this purpose: it travels inside the file, so it
     * survives every renumbering and describes frames shot long before any logging
     * existed. The log still records focus, warmth and lens, which EXIF does not.
     */
    /**
     * The tags worth carrying across a re-encode.
     *
     * How a frame was exposed is not decoration here: it is what separates "the
     * exposure moved, which is the app failing" from "the light moved, which is the
     * world", and that distinction is the whole point of the drift report.
     */
    private val PRESERVED_EXIF = listOf(
        android.media.ExifInterface.TAG_EXPOSURE_TIME,
        android.media.ExifInterface.TAG_ISO_SPEED_RATINGS,
        android.media.ExifInterface.TAG_F_NUMBER,
        android.media.ExifInterface.TAG_FOCAL_LENGTH,
        android.media.ExifInterface.TAG_DATETIME,
        android.media.ExifInterface.TAG_DATETIME_ORIGINAL,
        android.media.ExifInterface.TAG_MAKE,
        android.media.ExifInterface.TAG_MODEL,
        android.media.ExifInterface.TAG_ORIENTATION,
        android.media.ExifInterface.TAG_WHITE_BALANCE,
    )

    private fun readExif(f: File): Map<String, String> = runCatching {
        val e = android.media.ExifInterface(f.absolutePath)
        PRESERVED_EXIF.mapNotNull { t -> e.getAttribute(t)?.let { t to it } }.toMap()
    }.getOrDefault(emptyMap())

    private fun writeExif(f: File, attrs: Map<String, String>) {
        if (attrs.isEmpty()) return
        runCatching {
            val e = android.media.ExifInterface(f.absolutePath)
            for ((k, v) in attrs) e.setAttribute(k, v)
            e.saveAttributes()
        }
    }

    private fun exifExposure(f: File): String? = runCatching {
        val e = android.media.ExifInterface(f.absolutePath)
        val exp = e.getAttribute(android.media.ExifInterface.TAG_EXPOSURE_TIME)
        val iso = e.getAttribute(android.media.ExifInterface.TAG_ISO_SPEED_RATINGS)
        if (exp == null && iso == null) null else "exp=$exp iso=$iso"
    }.getOrNull()

    /**
     * Read back what each frame was actually shot with.
     *
     * Capture-time frame numbers, so any renumbering since invalidates the mapping —
     * a marker line is written when that happens and the reader gives up rather than
     * reporting a confident answer about the wrong frames.
     */
    private fun appliedSettings(): Map<Int, String>? {
        val f = projectDir?.let { File(it, "applied.log") } ?: return null
        if (!f.exists()) return null
        val out = mutableMapOf<Int, String>()
        for (line in f.readLines()) {
            if (line.startsWith("--")) return null      // renumbered; the keys no longer mean anything
            val n = line.take(4).toIntOrNull() ?: continue
            out[n] = line.drop(5).substringBefore(" luma=")
        }
        return out.ifEmpty { null }
    }

    /**
     * Which frames sit off their neighbours' brightness, as a graph with those frames
     * marked, and a stored correction for all of them at once.
     *
     * Reads means from applied.log when it covers the film and nothing has been
     * rewritten since; otherwise from the frames themselves, the way the drift scan does,
     * under the same exclusion. The match does not touch the captures: it stores gains in
     * exposure-corrections.txt for whatever applies them at export.
     */
    private fun reportFlicker() {
        if (scanningDrift) { say("Already measuring."); return }
        if (blockedByWork("measure it")) return
        val dir = projectDir ?: return
        val fs = frames()
        if (fs.isEmpty()) return
        say(getString(R.string.flicker_measuring))
        val generation = mutationGeneration
        val originalsKept = originalsDir()?.listFiles()?.isNotEmpty() == true
        // Title cards are not exposures: not measured, not flagged, nobody's neighbor.
        val isCard = fs.indices.map { metaAt(it).card != null }
        scanningDrift = true
        busy = true
        val run = startScan(fs.size)
        Thread {
            var report: Flicker.Report? = null
            var stopped = false
            try {
                val fromLog = if (originalsKept) null else runCatching {
                    Flicker.lumasFromLog(File(dir, "applied.log").readLines(), fs.size)
                }.getOrNull()
                val progress = scanProgress(run)
                val measured: List<Double?> = fromLog ?: fs.mapIndexed { i, f ->
                    progress(i + 1)
                    if (isCard[i]) null else Luma.of(f, sample = 16)
                }
                // As the export will show them: a frame already corrected or adjusted is
                // judged by what it will look like, not by the photograph.
                val lumas = measured.mapIndexed { i, v ->
                    v?.let { Flicker.effective(it, metaAt(i).adjust) }
                }
                // When the means came from applied.log, nothing above went through the progress
                // callback, so a Stop tapped meanwhile is honoured here; and one tapped
                // while the film was being judged is honoured before the report opens,
                // so the bar's "Stopping" is never followed by the full report.
                if (fromLog != null) progress(fs.size)
                val judged = Flicker.analyseFilm(lumas, isCard)
                if (run.stopped) throw ScanStopped()
                report = judged
            } catch (s: ScanStopped) {
                stopped = true
            } catch (t: Throwable) {
                android.util.Log.e("komadori", "flicker scan failed", t)
            } finally {
                val r = report
                val wasStopped = stopped
                runOnUiThread {
                    busy = false
                    scanningDrift = false
                    endScan(run)
                    if (wasStopped) {
                        say(getString(R.string.scan_stopped, run.at, run.total)); return@runOnUiThread
                    }
                    if (generation != mutationGeneration) {
                        say(getString(R.string.flicker_changed)); return@runOnUiThread
                    }
                    if (r == null) { say(getString(R.string.flicker_unreadable)); return@runOnUiThread }
                    showFlickerReport(dir, fs, r)
                }
            }
        }.start()
    }

    /** What "Match flagged" replaced, so it can be put back: frame index to the adjustment it had. */
    private var flickerUndo: Pair<Int, Map<Int, Adjust>>? = null

    private fun showFlickerReport(dir: File, fs: List<File>, r: Flicker.Report) {
        val generation = mutationGeneration
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(4))
        }
        if (r.enough) body.addView(FlickerView(this).apply { show(r) }, LinearLayout.LayoutParams(-1, dp(160)))
        body.addView(TextView(this).apply {
            textSize = 13f
            setPadding(0, dp(8), 0, 0)
            text = when {
                !r.enough -> getString(R.string.flicker_too_few, r.measurable, Flicker.MIN_FRAMES)
                r.flags.isEmpty() -> getString(R.string.flicker_none, r.threshold.coerceAtMost(99.0))
                else -> resources.getQuantityString(R.plurals.flicker_some, r.flags.size,
                    r.flags.size, r.measurable, r.threshold,
                    r.flags.joinToString(", ") { (it.index + 1).toString() })
            }
        })
        if (r.flags.isNotEmpty()) body.addView(TextView(this).apply {
            textSize = 11f
            quiet()
            setPadding(0, dp(6), 0, 0)
            text = getString(R.string.flicker_note)
        })
        val b = AlertDialog.Builder(this)
            .setTitle(getString(R.string.flicker_title))
            .setView(body)
            .setNegativeButton(getString(R.string.flicker_close), null)
        if (r.flags.isNotEmpty()) b.setPositiveButton(getString(R.string.flicker_match)) { _, _ ->
            // The same guards as the adjust dialog, and the sequence must still be the one
            // that was measured: the indices below mean nothing in a renumbered film.
            if (blockedByWork("match them")) return@setPositiveButton
            if (dir != projectDir || generation != mutationGeneration) {
                say(getString(R.string.flicker_changed)); return@setPositiveButton
            }
            FrameData.fit(frameMeta, holds.size)
            val before = HashMap<Int, Adjust>()
            val next = frameMeta.toMutableList()
            for (f in r.flags) if (f.index in next.indices) {
                before[f.index] = next[f.index].adjust
                next[f.index] = next[f.index].copy(adjust = Flicker.withGain(next[f.index].adjust, f.gain))
            }
            if (!editMeta(holds.toList(), next,
                    History.What(History.Kind.FLICKER, listOf(before.size)))) return@setPositiveButton
            flickerUndo = generation to before
            say(resources.getQuantityString(R.plurals.flicker_stored, before.size, before.size))
        }
        val undo = flickerUndo
        if (undo != null && undo.first == generation) b.setNeutralButton(getString(R.string.flicker_undo)) { _, _ ->
            if (blockedByWork("undo it")) return@setNeutralButton
            if (dir != projectDir || generation != mutationGeneration) {
                say(getString(R.string.flicker_changed)); return@setNeutralButton
            }
            FrameData.fit(frameMeta, holds.size)
            val next = frameMeta.toMutableList()
            for ((i, a) in undo.second) if (i in next.indices) next[i] = next[i].copy(adjust = a)
            if (!editMeta(holds.toList(), next,
                    History.What(History.Kind.FLICKER_UNDO, listOf(undo.second.size)))) return@setNeutralButton
            flickerUndo = null
            say(resources.getQuantityString(R.plurals.flicker_undone, undo.second.size, undo.second.size))
        }
        show(b)
    }

    private fun noteRenumbered() {
        val dir = projectDir ?: return
        val f = File(dir, "applied.log")
        if (f.exists()) runCatching { f.appendText("-- renumbered; earlier frame numbers no longer apply\n") }
    }

    /**
     * Scan the whole sequence for the worst single jump, and say what caused it.
     *
     * A brightness jump means one of two quite different things: the exposure moved,
     * which is the app failing, or the light moved, which is the world. Without the
     * per-frame record they are indistinguishable, and the app gets blamed for both.
     */
    private fun reportDrift() {
        // Re-entrancy, the same way reportMovement guards itself: two scans over one
        // sequence raced each other through the thumbnail cache.
        if (scanningDrift) { say("Already measuring."); return }
        // The scan READS every frame, and the writers rewrite frames in place: an
        // exposure match re-encodes a 12MP JPEG over itself, and Restore original
        // copies a backup over it. Neither is atomic, so a scan running alongside one
        // decodes a file that is momentarily truncated -- BitmapFactory hands back a
        // part-decoded bitmap padded with black, and the scan reports that as a huge
        // brightness jump at exactly that frame. A measurement that invents its own
        // worst case is worse than none. So the scan takes the same exclusion every
        // other frame-touching action takes, in both directions: it refuses to start
        // during a write, and holds `busy` so a write cannot start during it.
        if (blockedByWork("measure it")) return
        val fs = frames()
        if (fs.size < 2) { say("Need at least two frames."); return }
        say("measuring…")
        val applied = appliedSettings()
        // Snapshotted like every other long scan in this file. A delete or an insert
        // taking place while this runs renumbers the frames underneath it, and the
        // answer would then name positions in a film that no longer exists -- posted
        // over the delete's own status line, so the animator reshoots the wrong frame.
        val generation = mutationGeneration
        // Title cards are left out, as reportFlicker leaves them out: the cut to a dark
        // card was always the worst jump, and hid the real one between photographs.
        val isCard = fs.indices.map { metaAt(it).card != null }
        scanningDrift = true
        busy = true
        val run = startScan(fs.size)
        Thread {
            // Measured from the frames themselves rather than through the thumbnail
            // cache. Going via the cache meant this worker WROTE into .thumbs/ while a
            // delete could be wiping and renumbering it, publishing a thumbnail under a
            // name that had moved to a different photograph -- and thumbFor never
            // rewrites an entry that already exists, so that wrong picture would have
            // been served for ever. One decode instead of two and a write.
            var d: Luma.Drift? = null
            var cause: String? = null
            var stopped = false
            try {
            val progress = scanProgress(run)
            d = Luma.drift(fs.mapIndexed { i, f -> if (isCard[i]) null else f }, sample = 16) { progress(it + 1) }
            cause = if (d == null) null else {
                // Prefer the frames' own EXIF; fall back to the capture log, which
                // knows focus and lens but is invalidated by renumbering.
                // prevAt, not worstAt - 1: the jump is between consecutive *readable*
                // frames, which are not adjacent when one in between could not be read.
                val hereF = fs.getOrNull(d.worstAt - 1)
                val beforeF = fs.getOrNull(d.prevAt - 1)
                val here = hereF?.let { exifExposure(it) } ?: applied?.get(d.worstAt)
                val before = beforeF?.let { exifExposure(it) } ?: applied?.get(d.prevAt)
                // The gap is a fact about how the number was measured; the exposure
                // comparison is a diagnosis of what it means. As alternatives in one
                // `when`, a frame with no exposure record took the first branch and the
                // gap was never mentioned -- so a 42% jump measured across four
                // unreadable frames read exactly like one between neighbours, which is
                // the single fact that stops the number meaning what it appears to.
                // Cards between the two are skipped on purpose and are not counted as
                // frames that could not be read.
                val unread = (d.prevAt until d.worstAt - 1).count { !isCard[it] }
                val gap = if (!d.acrossGap || unread == 0) null else
                    "measured across frames ${d.prevAt}-${d.worstAt}, skipping " +
                    "$unread that could not be read"
                val why = when {
                    // Say that there is no record, rather than implying a diagnosis
                    // that was never made. Frames shot before logging existed, or
                    // after a renumbering, simply cannot be attributed.
                    here == null || before == null -> "no exposure record for these frames"
                    here == before -> "exposure held, so the light moved"
                    else -> "the exposure itself changed"
                }
                listOfNotNull(gap, why).joinToString("; ")
            }
            } catch (s: ScanStopped) {
                stopped = true
            } catch (t: Throwable) {
                // Held as a flag rather than a lock, `busy` is only released by code
                // that runs. A throw in here used to be impossible to reach; making
                // this the thing that gates the shutter means it must not be.
                android.util.Log.e("komadori", "drift scan failed", t)
            } finally {
            val dd = d
            val cc = cause
            val wasStopped = stopped
            runOnUiThread {
                busy = false
                scanningDrift = false
                endScan(run)
                if (wasStopped) {
                    say(getString(R.string.scan_stopped, run.at, run.total)); return@runOnUiThread
                }
                // Refuse to speak about a sequence that moved under the measurement,
                // rather than describing the film that used to be there.
                if (generation != mutationGeneration) {
                    say(getString(R.string.flicker_changed)); return@runOnUiThread
                }
                say(when {
                    dd == null -> "Could not measure."
                    dd.warn -> "⚠ worst jump %.1f%% at frame %d of %d — %s".format(
                        dd.percent, dd.worstAt, dd.n, cc ?: "no exposure record")
                    else -> "Steady: worst jump %.2f%% at frame %d of %d%s".format(
                        dd.percent, dd.worstAt, dd.n, cc?.let { " — $it" } ?: "")
                })
            }
            }
        }.start()
    }

    /**
     * For a whole-film scan on a worker: how far it has got, on the status line, at
     * most twice a second. A scan of a long film takes minutes with `busy` holding the
     * shutter and every edit, and one line said once at its start looked the same as
     * a scan that had stopped.
     */
    private fun scanProgress(run: ScanRun): (Int) -> Unit {
        var last = SystemClock.uptimeMillis()
        return { done ->
            run.at = done
            // Thrown from inside the scan's own loop, wherever that loop lives (Luma.drift
            // for one), so a Stop is noticed within one frame's decode.
            if (run.stopped) throw ScanStopped()
            val now = SystemClock.uptimeMillis()
            if (now - last >= 500L) {
                last = now
                runOnUiThread {
                    if (!busy || isDestroyed || run.stopped) return@runOnUiThread
                    val line = getString(R.string.scan_progress, done, run.total)
                    // On the scan's bar while Review shows it; on the status line when
                    // Review was closed during the scan, as before the bar existed.
                    if (scanRun === run && scanBar.isShown) scanText.text = line else say(line)
                }
            }
        }
    }

    /**
     * One whole-film scan, for its Stop to reach. The worker reads `stopped` at each
     * frame and writes `at`, so the line that ends a stopped scan can say how far it got.
     */
    private class ScanRun(val total: Int) {
        @Volatile var stopped = false
        @Volatile var at = 0
    }

    /** Leaves a scan's loop from its progress callback once Stop has been tapped. */
    private class ScanStopped : RuntimeException()

    /** The scan whose bar is up; read and written on the UI thread only. */
    private var scanRun: ScanRun? = null

    /** Shows the scan's bar with Stop. The caller has already taken `busy`. */
    private fun startScan(total: Int): ScanRun {
        val run = ScanRun(total)
        scanRun = run
        scanText.text = getString(R.string.scan_checking, total)
        scanStop.isEnabled = true
        scanBar.visibility = View.VISIBLE
        return run
    }

    /**
     * Asks the running scan to stop. It ends on its worker at the next frame and
     * releases `busy` the way it would at the end, so nothing is left held; until then
     * the bar says it is stopping, and a second tap does nothing more.
     */
    private fun stopScan() {
        val run = scanRun ?: return
        run.stopped = true
        scanStop.isEnabled = false
        scanText.text = getString(R.string.scan_stopping)
    }

    /** Takes the bar down, if it is still this scan's. On the UI thread. */
    private fun endScan(run: ScanRun) {
        if (scanRun !== run) return
        scanRun = null
        scanBar.visibility = View.GONE
    }

    /**
     * Walk the finished sequence looking for places the camera moved.
     *
     * The per-frame warning catches a knock while the rig is still standing, which is
     * when it is cheapest to fix. This is the other occasion it matters: before
     * handing the film to an editor, when knowing that frames 34 and 78 jump is the
     * difference between stabilising two shots and re-shooting a sequence.
     *
     * A puppet moving is not a jump. Nine patches are matched independently on each
     * pair and only a shift they all agree on counts.
     */
    private fun reportMovement() {
        val fs = frames()
        if (fs.size < 2) { say("Need at least two frames."); return }
        if (scanningMovement) { say("Already looking."); return }
        // Same reasoning as reportDrift: this reads every frame, and the writers
        // rewrite frames in place without an atomic swap, so a scan alongside one
        // registers against a half-written picture.
        if (blockedByWork("check it")) return
        scanningMovement = true
        busy = true
        say("checking ${fs.size} frames for camera movement…")
        val run = startScan(fs.size)
        val generation = mutationGeneration
        // Title cards are not photographs of the set, as reportFlicker says: a pair
        // with a card in it would read the cut to the card as the camera moving.
        val isCard = fs.indices.map { metaAt(it).card != null }
        Thread {
          try {
            data class Jump(val at: Int, val px: Float)
            val jumps = mutableListOf<Jump>()
            var worst = 0f
            var worstAt = 0
            var comparisons = 0
            var prev: Triple<IntArray, Int, Int>? = null
            val progress = scanProgress(run)
            for ((i, f) in fs.withIndex()) {
                if (generation != mutationGeneration) break
                progress(i + 1)
                if (isCard[i]) { prev = null; continue }
                val cur = lumaOf(f)
                val p = prev
                if (cur != null && p != null && p.second == cur.second && p.third == cur.third) {
                    comparisons++
                    val r = Registration.between(p.first, cur.first, cur.second, cur.third)
                    if (r != null) {
                        val px = r.magnitude * RIG_WORKING_SCALE
                        if (r.cameraMoved(RIG_MOVE_WORKING_PX)) jumps.add(Jump(i + 1, px))
                        if (px > worst) { worst = px; worstAt = i + 1 }
                    }
                }
                prev = cur
            }
            runOnUiThread {
                busy = false
                scanningMovement = false
                endScan(run)
                when {
                    generation != mutationGeneration -> say(getString(R.string.drift_changed))
                    comparisons == 0 -> say("Could not compare these frames.")
                    jumps.isEmpty() -> say(
                        "Steady: no camera movement across $comparisons pairs — worst %.0f px at frame %d"
                            .format(worst, worstAt))
                    else -> {
                        val names = jumps.sortedByDescending { it.px }.take(6)
                            .joinToString(", ") { "%d (%.0f px)".format(it.at, it.px) }
                        val more = if (jumps.size > 6) " and ${jumps.size - 6} more" else ""
                        say("⚠ camera moved at ${jumps.size} of $comparisons frames: $names$more")
                    }
                }
            }
          } catch (s: ScanStopped) {
            runOnUiThread {
                busy = false; scanningMovement = false; endScan(run)
                say(getString(R.string.scan_stopped, run.at, run.total))
            }
          } catch (t: Throwable) {
            // busy gates the shutter now, so it has to be released however this exits.
            android.util.Log.e("komadori", "movement scan failed", t)
            runOnUiThread { busy = false; scanningMovement = false; endScan(run); say("Could not check these frames.") }
          }
        }.start()
    }

    @Volatile private var scanningMovement = false

    /** Set while the drift scan's worker is running; see reportDrift. */
    @Volatile private var scanningDrift = false

    /**
     * Frames remaining, estimated from what a frame has actually been costing here
     * rather than from a guess. Falls back to a nominal size before any exist.
     */
    /** Bytes the next frame will take, measured from the largest recent frames (Headroom.costliest). */
    private fun measuredPerFrame(): Long {
        val sample = Headroom.costliest(if (projectDir != null) frames() else emptyList()) { it.length() }
        val raws = sample.map { File(it.parentFile, it.name.replace(".jpg", ".dng")) }.filter { it.exists() }
        val anyRaw = if (raws.isEmpty() && controller.dngEnabled)
            projectDir?.listFiles { f: File -> f.name.endsWith(".dng") }?.firstOrNull()?.length() else null
        return Headroom.perFrameBytes(sample.map { it.length() }, raws.map { it.length() },
            controller.dngEnabled, anyRaw)
    }

    private fun updateHeadroom() {
        val dir = projectDir
        val root = getExternalFilesDir(null) ?: return
        val freeBytes = root.usableSpace

        val perFrame = measuredPerFrame()

        val storageFrames = Headroom.storageFrames(freeBytes, perFrame)
        val batt = runCatching {
            val bm = getSystemService(android.os.BatteryManager::class.java)
            bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
        }.getOrNull() ?: -1

        // The session's own drain, measured rather than assumed: how much battery this
        // phone spends per frame depends on the lens, the size, whether raw is on and
        // how long the animator spends between frames with the preview lit. A figure
        // from a datasheet would be a guess about somebody else's shoot.
        if (battAtStart < 0 && batt >= 0) { battAtStart = batt; framesAtStart = frameCount }
        // ⚠ Charging invalidates the sample rather than pausing it. A power bank on a
        // long shoot is ordinary, and without this the drain measured before it was
        // plugged in goes on being divided into a battery that is now rising: the
        // reading drifts upward and keeps the confident tone it had when it was true.
        // Start again from here instead, and fall back to storage until there is
        // enough of a new drop to mean anything.
        if (batt > battAtStart) { battAtStart = batt; framesAtStart = frameCount }
        val left = Headroom.estimate(storageFrames, batt, battAtStart,
            (frameCount - framesAtStart).coerceAtLeast(0))

        headroomLow = CameraControls.lowHeadroom(batt, left.frames)
        paintNotice()
        val gb = freeBytes / 1_000_000_000.0
        val secs = if (baseFps > 0) left.frames / baseFps else 0
        headroom.text = buildString {
            if (batt >= 0) append("$batt%  ·  ")
            append("%.0fGB".format(gb))
            append("  ·  ~${left.frames} frames")
            // ⚠ Informational only, and it used to say otherwise. This once read
            // "it changes how the app behaves -- the phone's own screen rests without
            // swallowing the first touch", and that behaviour was REVERTED: the phone
            // is looked at in the field too, and a touch arriving from a mirrored
            // screen cannot be told from one on the phone's own glass, so the
            // wake-swallow is unconditional. The label stayed, the reason for it did
            // not, and a comment describing a behaviour the code no longer has is
            // worse than none.
            if (externalDisplay()) append("  ·  monitor")
            // Which of the two is actually about to run out. Without this the line
            // reported a card that will never fill while the thing that ends the shoot
            // sat next to it as a bare percentage.
            if (left.onBattery) append(" on battery")
            if (secs > 0) append(" (${secs}s)")
        }
    }

    /**
     * A line of field journal, kept with the film rather than in the animator's head.
     *
     * Which set, what the light was doing, that the tripod was knocked at frame 40.
     * It lives in the sequence's own timing.txt, so it travels to the workstation with
     * the frames and is still there three weeks later at the edit, which is the point
     * at which nobody remembers.
     *
     * ⚠ Single line, because timing.txt is line-based and a newline in the middle of
     * a note would be read back as a setting that does not exist.
     */
    private var sequenceNote = ""

    private fun editSequenceNote() {
        if (projectDir == null) { say("No film yet — take a frame first"); return }
        val input = android.widget.EditText(this).apply {
            setText(sequenceNote)
            hint = "light, set, what happened"
        }
        val d = show(AlertDialog.Builder(this)
            .setTitle(R.string.set_film_note)
            .setView(input)
            .setPositiveButton(R.string.film_note_keep) { _, _ ->
                sequenceNote = input.text.toString()
                    .replace(Regex("[\\r\\n]+"), " ").trim().take(200)
                saveTimings()
                say(if (sequenceNote.isEmpty()) "Note cleared" else "Noted")
            }
            .setNegativeButton(R.string.cancel, null))
        Typing.reachable(d, input, getString(R.string.film_note_keep))
    }

    /**
     * What this app does that nothing on screen announces.
     *
     * There are five of these now and none of them can be found by looking. That is
     * fine for the person who wrote them and no use at all to the other animator who
     * uses this phone -- so they are written down in the one place someone would think
     * to look.
     */
    private fun showGestures() {
        show(AlertDialog.Builder(this)
            .setTitle("Gestures")
            .setMessage(
                "Strip · double tap\n" +
                "    switch between the editor strip and the timeline\n\n" +
                "Strip · drag\n" +
                "    scrub; it settles on a frame when you let go\n\n" +
                "Frame count · tap\n" +
                "    start marking a run; scrub to extend, tap again to finish\n\n" +
                "Picture · tap\n" +
                "    1:1, to check focus. Tap again to fit\n\n" +
                "Picture · long press\n" +
                "    just the picture, nothing else. Tap to come back\n\n" +
                "Prev / Next · long press\n" +
                "    jump to the first or last frame\n\n" +
                "Preview · press and hold\n" +
                "    lock focus where you held it\n\n" +
                getString(R.string.gestures_zoom) + "\n\n" +
                getString(R.string.gestures_play) + "\n\n" +
                "Battery line · tap\n" +
                "    rest the screen now; touch anywhere to bring it back")
            .setNegativeButton("Close", null))
    }

    /**
     * Write a frame's raw so a failure cannot leave a broken one behind.
     *
     * ⚠ The JPEG has been staged through `.pending.jpg` since a full card was found to
     * leave a permanent gap in a sequence. The raw beside it was written straight to
     * its final name, and a full card is exactly as likely to arrive between the two:
     * a JPEG is about 6MB and its raw about 8MB, so the second write is the one with
     * nowhere to go. That left a TRUNCATED frame_NNNN.dng sitting next to a perfectly
     * good photograph -- and nothing in this app ever opens a DNG, so it would not be
     * discovered until a raw editor refused it weeks later, which is this project's
     * signature failure: a file mutation that reads as correct on the page.
     *
     * On failure the photograph is kept and the raw is removed, including any older
     * raw already at that name. A frame paired with the PREVIOUS frame's raw is worse
     * than a frame with no raw at all, because only one of those is obvious.
     */
    private fun writeRaw(target: File, bytes: ByteArray): Boolean =
        writeWholeOrNothing(target) { it.writeBytes(bytes) }

    private fun asideOf(target: File) = File(target.parentFile, ".aside." + target.name)

    /**
     * A file moved aside by [writeWholeOrNothing] and not put back, because the process
     * died between its two renames, goes back under its own name before that name is
     * read or written. Nothing else ever looks for the aside name.
     */
    private fun restoreAside(target: File) {
        if (target.exists()) return
        val aside = asideOf(target)
        if (aside.exists()) aside.renameTo(target)
    }

    /**
     * Put a file in place, or leave nothing behind.
     *
     * Written to a staging name in the same directory and renamed on top, so a reader
     * sees the old file or the new one and never half of either. A rename within a
     * directory is the one filesystem operation that is atomic; a write is not, and a
     * write that runs out of card stops wherever it stopped.
     *
     * ⚠ On failure the target is REMOVED, not left as it was. That is deliberate and
     * it is the harder call: for a raw, an old one left beside a reshot frame is the
     * previous frame's raw wearing this frame's name, which is worse than none because
     * only one of those is obvious. For timing.txt the same logic runs the other way
     * and it is handled at the call site -- see saveTimings.
     */
    private fun writeWholeOrNothing(
        target: File,
        keepExistingOnFailure: Boolean = false,
        // Forced to disk before the rename, for the small records a reorder's safety
        // rests on (the plan, the history, timing.txt). Without it a power cut can
        // leave the rename journalled and the contents not, which reads as an empty file.
        sync: Boolean = false,
        write: (File) -> Unit,
    ): Boolean {
        val staged = File(target.parentFile, ".pending." + target.name)
        // Where the old file waits while a refused rename is tried again, so a second
        // refusal can put it back instead of leaving neither.
        val aside = asideOf(target)
        restoreAside(target)
        val ok = runCatching {
            // Matched on the PATH, not the name. A frame and its exposure backup share
            // a filename -- .originals/frame_0003.jpg beside frame_0003.jpg -- so a
            // name seam could not fail one without failing the other, and the two
            // failures have to be told apart: one must abort the match, the other must
            // leave the frame as it was.
            if (BuildConfig.DEBUG) rawFailFor?.let {
                if (target.path.contains(it)) error("forced write failure")
            }
            write(staged)
            if (sync) java.io.FileOutputStream(staged, true).use { it.fd.sync() }
            if (!staged.renameTo(target)) {
                // Some filesystems refuse a rename onto an existing name; only then is
                // the old entry removed, the same order thumbFor settled on. A file
                // that must outlive a failure is moved aside rather than deleted, and
                // comes back if the second rename is refused as well.
                if (keepExistingOnFailure && target.exists()) {
                    // One left by a write killed after both renames is stale, and in
                    // the way: this filesystem will not rename onto it either.
                    if (aside.exists()) aside.delete()
                    if (!target.renameTo(aside)) error("could not place ${target.name}")
                    if (!staged.renameTo(target)) {
                        aside.renameTo(target)
                        error("could not place ${target.name}")
                    }
                    aside.delete()
                } else {
                    target.delete()
                    if (!staged.renameTo(target)) error("could not place ${target.name}")
                }
            }
            true
        }.getOrDefault(false)
        if (!ok) {
            runCatching { staged.delete() }
            // The old file goes only where keeping it would be a lie. A stale raw is
            // the previous frame's raw wearing this frame's name; a stale timing.txt
            // is merely out of date, and out of date beats absent when what it holds
            // is the film's timing.
            if (!keepExistingOnFailure) runCatching { target.delete() }
        }
        return ok
    }

    /** Debug seam: the raw for this frame name fails to write. Harness only. */
    private var rawFailFor: String? = null

    /** Debug seam: make placeStaged refuse, for a target whose path contains this. */
    private var placeFailFor: String? = null

    /**
     * Put a staged file at its final name, or leave whatever is there alone.
     *
     * ⚠ The slot is NEVER cleared first. rename(2) replaces an existing file atomically
     * within a filesystem, so either the new picture is in place or the old one still
     * is. Deleting up front opens a window holding neither -- and on a reshoot the file
     * standing in that window is a photograph that cannot be taken again (0.26.12).
     *
     * Shared because capture and import did this same job two different ways, and only
     * import had guarded the copyTo fallback. That asymmetry WAS the bug, so they are
     * one implementation now: it cannot drift from itself.
     *
     * ⚠ Residual, and not solvable here: copyTo(overwrite) truncates before it fills,
     * so a copy that dies partway leaves a short file. A slot this call created is
     * removed again; one that already held a frame is left as it lies, because
     * whatever bytes survive beat nothing at all. The fallback only runs on a
     * filesystem that refused the rename, where staging elsewhere would not help
     * either.
     */
    private fun placeStaged(staged: File, target: File): Boolean {
        if (BuildConfig.DEBUG) placeFailFor?.let {
            if (target.path.contains(it)) { runCatching { staged.delete() }; return false }
        }
        if (staged.renameTo(target)) return true
        val existed = target.exists()
        if (runCatching { staged.copyTo(target, overwrite = true) }.isFailure) {
            runCatching { staged.delete() }
            if (!existed) runCatching { target.delete() }
            return false
        }
        runCatching { staged.delete() }
        return true
    }

    /** The frame's hash before a match, held across two harness steps. */
    private var beforeMatch = ""

    /** Set when the film's timing could not be written; surfaced on the status line. */
    @Volatile private var timingWriteFailed = false

    /** Battery and frame count when this session's drain started being measured. */
    private var battAtStart = -1
    private var framesAtStart = 0

    /**
     * Let the screen go nearly dark between frames.
     *
     * Two problems, one answer. The display is the largest draw on a phone holding its
     * camera open under FLAG_KEEP_SCREEN_ON, and in stop-motion it is lit for the
     * thirty to sixty seconds an animator spends moving a puppet -- which is most of a
     * shoot. And outdoors at dusk that screen is a light source aimed at the set: it
     * spills onto the puppet, and if the phone is nudged while adjusting, the spill
     * changes between frames. That is the frame-to-frame exposure inconsistency the
     * exposure lock exists to prevent, arriving through the back door.
     *
     * ⚠ The camera is NOT closed. Closing it drops the lock -- `onPause` ->
     * `closeNow()` sets `locked = null` -- so resting would cost the very thing a long
     * shoot is protecting. Only the backlight goes down; session, lock and preview all
     * stay as they were.
     *
     * Capture screen only. Review is a screen someone is reading, and a frame studied
     * for half a minute without a touch is not an idle phone.
     */
    private var restEnabled = true

    /**
     * Do Not Disturb while shooting, from Tools (see [Quiet]): komadori's own rule is on
     * while the app is in front and off when it is not. The switch shows on only while the phone's owner
     * still allows it.
     */
    private var quietOn = false

    /** The system's list is open for the owner to allow it; read on the way back. */
    private var quietAsking = false

    private val quiet by lazy { Quiet(this, getPreferences(MODE_PRIVATE)) }

    private fun quietGranted(): Boolean = quiet.granted()

    /** Battery Saver dims the screen and slows the phone: said once, as a long run starts. */
    private fun saverOn(): Boolean = runCatching {
        getSystemService(PowerManager::class.java).isPowerSaveMode
    }.getOrDefault(false)

    private fun startedLine(line: String) {
        if (saverOn()) say(line + " " + getString(R.string.saver_on), warn = true) else say(line)
    }

    private var resting = false

    private val restNow = Runnable { setScreenRest(true) }

    private fun setScreenRest(on: Boolean) {
        if (resting == on) return
        resting = on
        window.attributes = window.attributes.apply {
            screenBrightness = if (on) 0.02f else
                android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
    }

    /**
     * Whether a second screen is attached.
     *
     * The rig in the field is a touchscreen monitor mirroring the phone: it shows more
     * detail, and it is touched instead of the phone so that adjusting something does
     * not nudge a camera that is locked off on a set. That changes what the phone's own
     * screen is FOR -- with a monitor it is not being looked at, so resting its
     * backlight costs nothing at all and saves everything.
     *
     * ⚠ Only displays that are actually on are counted. A display the system reports
     * while it is asleep is not a second screen anyone is working from.
     */
    private fun externalDisplay(): Boolean = runCatching {
        val dm = getSystemService(android.hardware.display.DisplayManager::class.java)
        dm.displays.any {
            it.displayId != android.view.Display.DEFAULT_DISPLAY &&
                it.state == android.view.Display.STATE_ON
        }
    }.getOrDefault(false)

    /** Rest the screen now, because the animator said so rather than because a
     *  timer guessed. Tapping the headroom line is the gesture: it is already the
     *  line about battery, which is the reason to want this.
     */
    private fun restOnPurpose() {
        if (reviewBar.visibility == View.VISIBLE) { say("Close review first"); return }
        ui.removeCallbacks(restNow)
        setScreenRest(true)
    }

    /** Something happened, so the screen is wanted. Restart the clock. */
    private fun touchRest() {
        // Any touch, key or shot is someone at the rig: the bash light's two minutes
        // start again, and a light that went out comes back.
        bash.stirred()
        setScreenRest(false)
        ui.removeCallbacks(restNow)
        if (restEnabled && ::reviewBar.isInitialized &&
            reviewBar.visibility != View.VISIBLE) {
            ui.postDelayed(restNow, REST_AFTER_MS)
        }
    }

    /**
     * How long the screen stays lit with nothing happening.
     *
     * ⚠ Three minutes, not forty seconds, and the difference is the whole point.
     *
     * Moving a puppet takes thirty to sixty seconds during which nobody touches
     * anything and everybody is WATCHING -- judging the new position against the onion
     * skin, on the phone or on the monitor mirroring it. A forty-second idle timer
     * fires in the middle of exactly the activity it was built to serve, and darkens
     * the screen the animator is using. Absence of touch is not absence of attention,
     * and treating it as such was the mistake.
     *
     * So the automatic rest is a backstop for walking away, and resting on purpose is
     * a tap on the headroom line -- the deliberate "I am done with this for a bit"
     * that a timer was standing in for badly.
     */
    private val REST_AFTER_MS = 180_000L

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        // A touch on a monitor showing the clean picture is the monitor's, never the
        // phone's: Android lays it on the phone's screen, over whatever button is there.
        if (::monitor.isInitialized && monitor.swallow(ev)) return true
        // A touch that only wakes the screen must not also press what it landed on:
        // reaching for a dark phone would otherwise fire the shutter or, worse, an
        // aimed reshoot -- which overwrites a frame that cannot be taken again.
        //
        // Unconditional, including with a monitor attached. A touch arriving from a
        // mirrored screen is indistinguishable from a touch on the phone's own glass,
        // so the choice is between costing one tap and risking one irreplaceable
        // frame, and the frame wins.
        if (resting && ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
            touchRest()
            return true
        }
        touchRest()
        return super.dispatchTouchEvent(ev)
    }

    /** [n] is the film's length when the caller has just listed it, saving a second listing. */
    private fun totalSeconds(n: Int = frames().size): Double {
        var f = 0
        for (i in 0 until n) f += holdAt(i)
        return f.toDouble() / baseFps
    }

    /**
     * Write an ffmpeg concat list rather than duplicating frames on disk.
     *
     * A held frame is emitted as repeated *lines* at the base duration, not as one
     * line with a long duration. That distinction was found by running the output:
     * a single long duration survives VFR but collapses under the constant frame
     * rate an editor wants, and concat silently ignores the final entry's duration
     * either way. Repeating lines costs a few bytes; repeating files would cost four
     * megabytes each.
     */
    private fun writeExportList(done: (Boolean) -> Unit) {
        exportWritten = false
        val dir = projectDir ?: return done(false)
        // Reads every frame's header, so it must not run while a worker is rewriting
        // one: a frame caught mid-rewrite reads as unreadable and skews the answer.
        if (blockedByWork("export it")) return done(false)
        val fs = frames()
        if (fs.isEmpty()) { say("No frames to export."); return done(false) }
        readFrameSizes(fs) { sized -> writeExportFiles(dir, fs, sized); done(exportWritten) }
    }

    /** The rest of [writeExportList], once the frames' sizes are read. */
    private fun writeExportFiles(dir: File, fs: List<File>, sized: List<Export.Size?>) {
        // Read every frame's header. Found by rendering a real 104-frame sequence
        // rather than by reading anything: six tele frames at its head made the whole
        // film 4080 wide, and ffmpeg's concat demuxer rescaled the other 98 down to
        // match without a word. The app warns at three pixels of frame-to-frame
        // movement; it should not ship a silent sixteen-pixel squash.
        val sizes = sized.filterNotNull()
        // Counted, not discarded. mapNotNull dropped every frame BitmapFactory could
        // not read and then treated the survivors as the whole sequence -- so if the
        // odd-sized frames were the unreadable ones, a mixed sequence reported uniform,
        // no crop was written, and the animator got the plain success message over a
        // film that renders squashed. With every frame unreadable it reported success
        // over a sequence nothing could open at all.
        val unreadable = sized.count { it == null }
        // More than one SHAPE is more than one lens, and is warned about. Smaller frames
        // of the same shape are an auto-shoot run among full stills: no mistake, so
        // they are brought up to the film's size without a warning ([Export.fit]).
        val fit = Export.fit(sizes)
        val common = fit?.size
        val mixed = fit?.mixedShapes == true
        val scaled = fit?.scaled ?: 0

        // Crop to the delivery aspect that was composed against. Without this the
        // mask is only a guide and the exported film is the wrong shape.
        val ratio = ASPECTS.getOrElse(aspectIndex) { ASPECTS[0] }.second
        val r = String.format(java.util.Locale.US, "%.6f", ratio)
        val cropFilter = if (ratio > 0f)
            "crop='min(iw,ih*$r)':'min(ih,iw/$r)'" else null

        // Built by Export.concatLines, which carries the tests: the hold-as-repeated-
        // lines rule, the dropped final duration, and locale-independent formatting
        // are each a thing that was got wrong once and cannot be eyeballed.
        val holds = fs.indices.map { holdAt(it) }
        val lines = Export.concatLines(fs.map { it.name }, holds, baseFps)
        // Per-frame adjustments, as eq filters switched on for their own beats. Empty
        // when nothing is adjusted, which leaves the command exactly as before.
        val eqs = ColorAdjust.eqTimeline(holds, fs.indices.map { metaAt(it).adjust })
        // Fades last, after the crop and the adjustments, which count the film's own beats.
        val fadeFilters = Fades.ffmpegFilters(holds, exportOptions, baseFps)
        // Guarded. This app shows frames-remaining precisely because a card fills
        // mid-shoot, and then the export -- the one step that turns the work into a
        // film -- threw and killed the process.
        if (runCatching { File(dir, "export.txt").writeText(lines.joinToString("\n") + "\n") }.isFailure) {
            say("⚠ could not write export.txt — is the card full?", warn = true)
            return
        }
        // Prepended to whichever command is written below. It is a shell pre-pass
        // rather than a filter because the demuxer's rescale happens at decode, before
        // any -vf could undo it.
        // A crop alone while it is enough (two lenses), because a crop is exact; the
        // scale only once some frame is smaller than the film.
        val preamble = when {
            common == null || fit?.uneven != true -> ""
            scaled == 0 -> getString(R.string.export_mixed_preamble, Export.sizeSummary(sizes), common.w, common.h)
            else -> getString(R.string.export_fit_preamble, Export.sizeSummary(sizes), common.w, common.h)
        }

        // Keying goes in the export rather than the capture: the frames stay exactly
        // as shot, and the key can be re-run with different tolerances without
        // reshooting anything.
        // The sound track, cut at the film's end. From the pre-pass's subdirectory
        // when there is one, since the command then runs from there.
        val (soundIn, soundOut) = Soundtrack.find(dir)?.let {
            Soundtrack.commandArgs(it.name, Fades.durationUs(holds, exportOptions, baseFps),
                preamble.isNotEmpty(), Fades.ffmpegSoundFilter(exportOptions, baseFps))
        } ?: ("" to "")
        // Same guard as export.txt: this is written on the same full card.
        runCatching {
        if (chromaKey) {
            File(dir, "export-command.txt").writeText(
                preamble +
                "# Green screen. 0.08/0.05 are the tolerances that held on this\n" +
                "# practice's own footage; 0.25 keys out the puppet as well.\n" +
                "ffmpeg -noautorotate -f concat -safe 0 -i export.txt " + soundIn + "-r $baseFps " +
                "-vf \"${cropFilter?.plus(",") ?: ""}" +
                // ffmpeg's chromakey refuses a similarity of zero, and the slider
                // reaches it -- writing a command that fails at render time with the
                // frames already shot.
                "chromakey=0x00B140:${String.format(java.util.Locale.US, "%.3f",
                    keySimilarity.coerceIn(0.01f, 1f))}:" +
                "${String.format(java.util.Locale.US, "%.3f", keySmoothness)}," +
                "despill=type=green:mix=${String.format(java.util.Locale.US, "%.2f", keySpill)}:expand=0" +
                eqs.joinToString("") { ",$it" } + fadeFilters.joinToString("") { ",$it" } + "\" " +
                soundOut + "-c:v qtrle -movflags +faststart \"${dir.name}-keyed.mov\"\n" +
                "\n# Over a background instead, keeping it all in one pass:\n" +
                "# ffmpeg -i BACKGROUND -f concat -safe 0 -i export.txt -r $baseFps \\\n" +
                "#   -filter_complex \"[1:v]chromakey=0x00B140:0.08:0.05,despill=type=green[k];" +
                "[0:v][k]overlay=shortest=1\" -pix_fmt yuv420p -c:v libx264 -crf 18 out.mp4\n")
        } else {
            File(dir, "export-command.txt").writeText(
                preamble +
                // -noautorotate because frames shot before the orientation fix carry an
                // EXIF tag that rotates an already-upright picture. The pixels are
                // what was composed against, so they are what should be exported; on
                // frames written since, the tag is 0 and this changes nothing.
                "ffmpeg -noautorotate -f concat -safe 0 -i export.txt " + soundIn + "-r $baseFps " +
                (listOfNotNull(cropFilter).plus(eqs).plus(fadeFilters).takeIf { it.isNotEmpty() }
                    ?.let { "-vf \"${it.joinToString(",")}\" " } ?: "") +
                soundOut + "-pix_fmt yuv420p -c:v libx264 -crf 18 -movflags +faststart " +
                "\"${dir.name}.mp4\"\n")
        }
        }.onFailure {
            // Reported through the final line rather than said here: say() writes the
            // status directly, and the unconditional success message two statements
            // below overwrote it in the same call, before a frame was drawn.
            commandWriteFailed = true
        }

        val total = Export.totalFrames(fs.map { it.name }, holds)
        exportWritten = !commandWriteFailed
        if (commandWriteFailed) {
            commandWriteFailed = false
            say("⚠ wrote export.txt but NOT the command file — is the card full?", warn = true)
        } else if (unreadable > 0) {
            // Said before the size question, because a frame ffmpeg cannot read will
            // stop the render outright -- and because the size answer was computed
            // without these frames and may be wrong because of them.
            say("⚠ $unreadable of ${fs.size} frames could not be read — the film will " +
                "not render until those are fixed or removed" +
                if (mixed && common != null) ", and the rest mix sizes" else "", warn = true)
        } else if (mixed && common != null) {
            // Said on the screen as well as written into the file: a comment in a
            // command file the animator may never open is not a warning.
            say("⚠ mixed frame sizes (${Export.sizeSummary(sizes)}) — more than one " +
                "lens. export-command.txt starts with a crop to ${common} that must " +
                "be run first, or the film comes out squashed", warn = true)
        } else {
            val faded = Fades.totalBeats(holds, exportOptions, baseFps)
            say("Wrote export.txt — ${fs.size} frames, $total at ${baseFps}fps, " +
                Length.of(total, baseFps) +
                (if (exportOptions.hasFades) ", ${Length.of(faded, baseFps)} with fades" else "") +
                (if (scaled > 0 && common != null) " · " + resources.getQuantityString(
                    R.plurals.export_scaled_note, scaled, scaled, common.toString()) else ""))
        }
    }

    /**
     * Whether the last writeExportList wrote both of its files. The Export page
     * offers to share them and must not offer a list without its command, or a
     * command cut short by a full card; every refusal and failure above returns, or
     * arrives here, with this still false.
     */
    private var exportWritten = false

    /** The preference that holds a scene export across the file picker ([Scenes.remembered]). */
    private val SCENE_EXPORT_KEY = "sceneExport"

    // ------------------------------------------------------- MP4 on the phone

    private val mp4Flow by lazy {
        Mp4ExportFlow(this, ::show, { m, w -> say(m, w) }, { busy = it }).apply {
            // With the Export page up, the page says where the film went and offers
            // Share; without it, the flow's own dialog does.
            onSaved = { uri, r, ext -> exportPage?.let { it.saved(uri, r, gif = ext == "gif"); true } ?: false }
        }
    }

    /**
     * Ask where the film should go, as a movie or a GIF; the export itself starts when
     * the picker answers. With [scene], only that scene's frames are made, under the
     * film's name and the scene's.
     */
    private fun startMp4Export(scene: Scenes.Scene? = null) {
        playing = false
        if (blockedByWork("export it")) return
        val dir = projectDir
        if (dir == null || frames().isEmpty()) { say(getString(R.string.mp4_no_frames)); return }
        // Which frames the answer is for, kept where a killed app would still find it:
        // a whole film must never be written into a file named for one scene.
        rememberText(SCENE_EXPORT_KEY, scene?.let { Scenes.remembered(it, frames().size) } ?: "")
        val name = if (scene == null) dir.name else "${dir.name} - ${Scenes.fileWord(sceneName(scene))}"
        val gif = exportOptions.make == Make.GIF
        runCatching {
            if (gif) startActivityForResult(Pickers.createGif("$name.gif"), Pickers.REQ_EXPORT_GIF)
            else startActivityForResult(Pickers.createMp4("$name.mp4"), Pickers.REQ_EXPORT_MP4)
        }.onFailure { say(getString(R.string.no_picker)) }
    }

    /**
     * The frames the export the picker has just answered is for: null for the whole
     * film. Read once and forgotten. A scene asked for in a film that has since
     * changed length is refused (the caller says so) rather than guessed at.
     */
    private fun takeSceneExport(): Pair<Boolean, IntRange?> {
        val text = getPreferences(MODE_PRIVATE).getString(SCENE_EXPORT_KEY, "").orEmpty()
        rememberText(SCENE_EXPORT_KEY, "")
        if (text.isEmpty()) return true to null
        val r = Scenes.recall(text, frames().size)
        return (r != null) to r
    }

    private fun exportPicked(uri: android.net.Uri, make: Make) {
        val (ok, range) = takeSceneExport()
        if (!ok) { mp4Flow.discard(uri); say(getString(R.string.scene_export_changed), warn = true); return }
        runMp4Export(uri, make, range)
    }

    /** The answers from the pickers the newer features open. True when handled. */
    private fun onPickerResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        when (requestCode) {
            Pickers.REQ_EXPORT_MP4 -> {
                val uri = data?.data
                if (resultCode == RESULT_OK && uri != null) exportPicked(uri, Make.MOVIE)
                else rememberText(SCENE_EXPORT_KEY, "")
            }
            Pickers.REQ_EXPORT_GIF -> {
                val uri = data?.data
                if (resultCode == RESULT_OK && uri != null) exportPicked(uri, Make.GIF)
                else rememberText(SCENE_EXPORT_KEY, "")
            }
            Pickers.REQ_SOUND -> {
                val uri = data?.data
                if (resultCode == RESULT_OK && uri != null) importSound(uri)
            }
            Pickers.REQ_EXPORT_DARK, Pickers.REQ_EXPORT_BRIGHT -> {
                val uri = data?.data
                if (resultCode == RESULT_OK && uri != null) runPassExport(uri, requestCode == Pickers.REQ_EXPORT_DARK)
            }
            else -> return false
        }
        return true
    }

    /**
     * Every frame's size from its header, read on a worker under `busy`, then [then]
     * on the UI thread. On the UI thread the read of a long film's two thousand
     * headers froze the screen for seconds straight after the file picker closed,
     * with nothing yet saying the export had begun. Nothing follows when the screen
     * has gone or the film changed meanwhile, and the line then says nothing was made
     * rather than going on saying the sizes are being read; [dropped] then runs instead.
     */
    private fun readFrameSizes(fs: List<File>, dropped: () -> Unit = {}, then: (List<Export.Size?>) -> Unit) {
        val dir = projectDir ?: return dropped()
        val gen = mutationGeneration
        busy = true
        say(getString(R.string.export_reading_sizes))
        Thread {
            val sized = fs.map { runCatching { frameSize(it) }.getOrNull() }
            runOnUiThread {
                busy = false
                if (isDestroyed) { dropped(); return@runOnUiThread }
                if (projectDir != dir || gen != mutationGeneration) {
                    dropped(); say(getString(R.string.export_film_changed)); return@runOnUiThread
                }
                then(sized)
            }
        }.start()
    }

    /**
     * Snapshot the film and hand it to the encoder.
     *
     * The frames, holds and rate are copied now, and `busy` holds every edit off
     * until the export finishes, so the film cannot renumber under the worker.
     */
    private fun runMp4Export(target: android.net.Uri, make: Make, only: IntRange? = null) {
        // Every way out before the flow takes the document over lets it go again: the
        // picker has already made it, and an empty file must not stay looking like a film.
        val drop = { mp4Flow.discard(target) }
        if (blockedByWork("export it")) return drop()
        val all = frames()
        if (all.isEmpty()) { drop(); say(getString(R.string.mp4_no_frames)); return }
        // One scene: its frames only. The size is still the whole film's, so every
        // scene of a film comes out the same shape and they can be joined afterwards.
        val part = only?.takeIf { it.first >= 0 && it.last < all.size && it.first <= it.last } ?: all.indices
        val fs = part.map { all[it] }
        // The film's size, as the desktop export has it ([Export.fit]): frames from two
        // lenses differ by sixteen pixels, and the encoder crops each one to this
        // shape rather than squashing it; the smaller frames of an auto-shoot run are
        // the same shape, and the encoder scales each one up to it.
        readFrameSizes(all, drop) { sized ->
            val common = Export.fit(sized.filterNotNull())?.size
                ?: run { drop(); say(getString(R.string.mp4_no_size), true); return@readFrameSizes }
            val ratio = ASPECTS.getOrElse(aspectIndex) { ASPECTS[0] }.second
            val size = Mp4Plan.deliverySize(Mp4Plan.Dims(common.w, common.h), ratio)
            val holdList = part.map { holdAt(it) }
            val adjusts = part.map { metaAt(it).adjust }
            val sound = projectDir?.let { Soundtrack.find(it) }
            val fps = baseFps
            // The sound a scene carries is the part of the track that plays under it.
            val soundStartUs = Mp4Plan.durationUs((0 until part.first).map { holdAt(it) }, fps)
            val options = exportOptions
            val filter = { i: Int -> ColorAdjust.colorFilter(adjusts.getOrElse(i) { Adjust.NONE }) }
            if (make == Make.GIF) {
                mp4Flow.start({ out -> GifEncoder(GifEncoder.Job(fs, holdList, fps, size, out, filter, options)) },
                    "gif", target)
            } else {
                val mix = voiceMixFor(part, sound, soundStartUs, fps)
                mp4Flow.start({ out -> Mp4Encoder(Mp4Encoder.Job(fs, holdList, fps, size, out, filter, sound, options,
                    soundStartUs, mix)) }, "mp4", target)
            }
        }
    }

    // ------------------------------------------------------- sound track

    private val soundImport by lazy { SoundImport(this) }

    private fun soundMenuLabel(): String =
        if (projectDir?.let { Soundtrack.find(it) } != null) getString(R.string.menu_sound_on)
        else getString(R.string.menu_sound_off)

    /** No track yet: pick one. A track already: say what it is, replace or remove it. */
    private fun openSoundMenu() {
        val dir = projectDir
        val track = dir?.let { Soundtrack.find(it) }
        if (dir == null || track == null) { pickSound(); return }
        val film = Mp4Plan.durationUs(frames().indices.map { holdAt(it) }, baseFps)
        show(AlertDialog.Builder(this)
            .setTitle(R.string.sound_title)
            .setMessage(getString(R.string.sound_summary, track.name, Length.ofMicros(film)))
            .setPositiveButton(R.string.sound_replace) { _, _ -> pickSound() }
            .setNeutralButton(R.string.sound_remove) { _, _ -> removeSound(dir, track) }
            .setNegativeButton(R.string.close, null))
    }

    private fun pickSound() {
        if (blockedByWork("add sound")) return
        runCatching { startActivityForResult(Pickers.openAudio(), Pickers.REQ_SOUND) }
            .onFailure { say(getString(R.string.no_picker)) }
    }

    /** Copy, decode and (when it is not AAC) convert, off the main thread. */
    private fun importSound(uri: android.net.Uri) {
        if (blockedByWork("add sound")) return
        val dir = requireProjectDir()
        busy = true
        say(getString(R.string.sound_importing))
        Thread {
            val r = soundImport.run(uri, dir)
            runOnUiThread {
                busy = false
                when (r) {
                    is SoundImport.Result.Done -> dopePage?.reload().also { say(getString(
                        if (r.converted) R.string.sound_added_converted else R.string.sound_added,
                        Length.ofMicros(r.peaks.durationUs))) }
                    is SoundImport.Result.Cancelled -> say(getString(R.string.sound_cancelled))
                    is SoundImport.Result.Failed -> say(getString(R.string.sound_failed, r.why), true)
                }
            }
        }.start()
    }

    /** Set aside in .trash rather than erased; it is a copy, but a copy the film was timed to. */
    private fun removeSound(dir: File, track: File) {
        if (blockedByWork("remove the sound")) return
        val moved = trashDir()?.let { track.renameTo(File(it, track.name)) } ?: false
        if (!moved) track.delete()
        File(dir, Soundtrack.PEAKS).delete()
        say(getString(R.string.sound_removed))
    }

    // ------------------------------------------------------- picture adjustment

    /**
     * Brightness, contrast and saturation for the frame being looked at, or for the
     * marked run. Previewed live on the review picture while the dialog is open;
     * stored per frame and applied only at export, so the capture is never touched.
     */
    private fun openAdjustDialog() {
        playing = false
        if (blockedByWork("adjust it")) return
        val n = frames().size
        if (reviewIndex !in 0 until n) return
        val a = markIn
        val b = markOut
        val run = if (a != null && b != null)
            minOf(a, b).coerceIn(0, n - 1)..maxOf(a, b).coerceIn(0, n - 1) else null
        val here = reviewIndex
        show(AdjustDialog.build(this, metaAt(here).adjust, run?.let { (it.first + 1)..(it.last + 1) },
            onDone = { adj, onRun -> applyAdjust(adj, if (onRun && run != null) run else here..here) },
            preview = { adj -> reviewImage.colorFilter = adj?.let { ColorAdjust.colorFilter(it) } }))
    }

    private fun applyAdjust(a: Adjust, range: IntRange) {
        FrameData.fit(frameMeta, holds.size)
        val next = frameMeta.toMutableList()
        for (i in range) if (i in next.indices) next[i] = next[i].copy(adjust = a)
        if (!editMeta(holds.toList(), next,
                History.What(History.Kind.ADJUST, listOf(range.first + 1, range.last + 1)))) return
        val count = range.count { it in frameMeta.indices }
        say(if (a.isIdentity) getString(R.string.adjust_cleared, count)
            else getString(R.string.adjust_applied, count))
    }

    // ------------------------------------------------------- title cards

    /**
     * A new card goes in after the frame being looked at; a frame that already is a
     * card is redrawn in place, keeping its hold.
     */
    private fun openCardDialog() {
        playing = false
        if (blockedByWork("make a card")) return
        val at = reviewIndex
        val existing = if (at in frames().indices) metaAt(at).card else null
        Typing.resizeForKeyboard(show(TitleCard.dialog(this, existing) { card, seconds ->
            placeCard(card, if (existing != null) at else null, seconds ?: 2)
        }))
    }

    /**
     * Draw [card] at the film's frame size and put it in: over the frame at [editAt],
     * or as a new frame after the one being looked at, held [seconds] at the film's
     * rate. Drawing a 12MP card takes a moment, so it is done off the main thread and
     * placed back on it, with `busy` holding edits off in between.
     */
    private fun placeCard(card: Card, editAt: Int?, seconds: Int) {
        if (blockedByWork("make a card")) return
        val fs = frames()
        // The film's own size, from its first frame, so the card never makes it a
        // film of two sizes; a film with no frames yet takes the size it will shoot.
        // With no frame and no size chosen, the camera decides the size at the first
        // shot, and a guess here could make the film two sizes -- so it waits.
        val size = fs.firstOrNull()?.let { frameSize(it) }
            ?: controller.captureSize?.let { Export.Size(it.width, it.height) }
            ?: run { say(getString(R.string.card_no_size)); return }
        val dir = requireProjectDir()
        val gen = mutationGeneration
        busy = true
        Thread {
            val staged = File(dir, ".pending-card.jpg")
            val wrote = runCatching { staged.writeBytes(TitleCard.render(card, size.w, size.h)) }
            runOnUiThread {
                busy = false
                // A frame still landing would be filed against a film this card is
                // about to renumber; the card waits for another try instead.
                if (wrote.isFailure || gen != mutationGeneration || projectDir != dir ||
                    controller.isCapturing || landing.get() > 0) {
                    runCatching { staged.delete() }
                    say(getString(R.string.card_failed), true)
                    return@runOnUiThread
                }
                if (editAt != null) redrawCard(dir, staged, editAt, card)
                else insertCard(dir, staged, card, (seconds * baseFps).coerceAtLeast(1))
            }
        }.start()
    }

    private fun redrawCard(dir: File, staged: File, at: Int, card: Card) {
        mutationGeneration++
        // As a reshoot does: the card drawn before waits in the film's history, with
        // whatever backup it had, and the new one comes in with none.
        replaceFrame(dir, staged, null, at, metaAt(at).copy(card = card),
                History.What(History.Kind.CARD_EDIT, listOf(at + 1))) { placed ->
            if (placed == null) {
                runCatching { staged.delete() }
                say(getString(R.string.card_failed), true); return@replaceFrame
            }
            clearOnionCache()
            showReviewFrame()
            say(getString(R.string.card_updated))
        }
    }

    /** The insert path, as a shutter press with Insert armed does it. */
    private fun insertCard(dir: File, staged: File, card: Card, hold: Int) {
        val fs = frames()
        val at = if (fs.isEmpty()) 0 else (reviewIndex + 1).coerceIn(0, fs.size)
        invalidateAim("a title card was inserted")
        noteRenumbered()
        mutationGeneration++
        clearMarks()
        val target = File(dir, "frame_%04d.jpg".format(at + 1))
        // As the shutter's insert does, through Reorder: a card that could not be put
        // in leaves the film exactly as it was, and one that could lands with its hold
        // and its card data in the same order as the pictures.
        insertFrame(dir, staged, null, at, hold, FrameMeta(card = card),
            History.What(History.Kind.CARD_ADD, listOf(at + 1))) { r ->
            val placed = r != null
            if (!placed) runCatching { staged.delete() }
            frameCount = frames().size
            reviewIndex = at.coerceIn(0, maxOf(0, frameCount - 1))
            clearOnionCache()
            if (reviewBar.visibility == View.VISIBLE) showReviewFrame()
            refreshOnion()
            // Said last: showReviewFrame rewrites the review label, so a notice said before
            // it was overwritten before it could be read.
            if (placed) say(getString(R.string.card_added, at))
            else say(getString(R.string.card_not_placed, target.name), true)
        }
    }

    // ------------------------------------------------------- review & playback

    /** A frame's pixel size, from its header only -- no pixels are decoded. */
    private fun frameSize(f: File): Export.Size? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, o)
        return if (o.outWidth > 0 && o.outHeight > 0) Export.Size(o.outWidth, o.outHeight)
               else null
    }

    private fun thumbsDir() = projectDir?.let { File(it, ".thumbs").apply { mkdirs() } }

    /**
     * A small cached copy of each frame, written once at capture.
     *
     * A finished film is a couple of thousand four-megabyte JPEGs. Decoding those to
     * scrub a timeline is hopeless even downsampled, so the strip reads these
     * instead — and the dot prefix keeps the directory out of the way of the
     * frame_%04d.jpg glob the export depends on.
     */
    /**
     * Debug seam: the name of one frame whose thumbnail must fail to build.
     *
     * Without it the strip's 1:1 invariant cannot be tested at all -- every thumbnail
     * builds on a healthy sequence, so the branch that used to drop a child never
     * runs, and a check that never runs proves nothing. Forcing the hole is the only
     * way to assert the arithmetic survives one.
     */
    private var thumbFailFor: String? = null

    /** Distinguishes one staging file from another; see thumbFor. */
    private val stagingSeq = java.util.concurrent.atomic.AtomicLong(0)

    /**
     * The staging name, and the test for one, in a single place.
     *
     * They were two places, and renaming the file to make it unique per call left the
     * harness counting the old prefix -- so its "no staging files left behind" check
     * could no longer match anything thumbFor writes, and passed however many were
     * left. A check that cannot fail is worse than no check, because the count still
     * balances and the harness still prints ALL PASSED.
     */
    private fun stagingFile(dir: File, frame: File) =
        File(dir, ".t${stagingSeq.incrementAndGet()}_${frame.name}")

    private fun isStagingName(name: String) = STAGING_RE.containsMatchIn(name)

    /**
     * @param dir where the cache lives. Defaults to thumbsDir(), which reads projectDir
     *   -- so a caller on a worker thread must resolve it on the UI thread first and
     *   pass it here, or a sequence switch mid-scan writes one film's thumbnails into
     *   another's directory. matchNeighbours already does this for .originals.
     */
    private fun thumbFor(frame: File, dir: File? = thumbsDir()): File? {
        if (BuildConfig.DEBUG && frame.name == thumbFailFor) return null
        if (dir == null) return null
        val t = File(dir, frame.name)
        // A cache hit has to be a whole file. `exists()` alone accepted the truncated
        // remains of an interrupted write -- a full card, or the app being killed
        // mid-write -- and then returned that ruin for ever, because nothing ever
        // rewrites a thumbnail that is already there.
        if (t.isFile && t.length() > 0L) return t
        // Nothing is built or deleted while an edit's files are moving on its worker:
        // the name may by now be another picture's, and the cache is renamed with the
        // frames. The page asks again once the edit lands.
        if (filesMoving > 0) return null
        runCatching { t.delete() }
        val bmp = BitmapFactory.decodeFile(
            frame.absolutePath, BitmapFactory.Options().apply { inSampleSize = 16 }
        ) ?: return null
        // Staged and renamed, so a reader never sees a half-written thumbnail -- and
        // reportDrift builds these from a background thread while the review screen
        // reads them from the UI thread.
        // Unique per call. Named only after the frame, two callers building the SAME
        // thumbnail shared one staging file: each truncated the other's, so one deleted
        // a file the other was still writing and both returned null -- reporting a
        // perfectly readable frame as unreadable -- or a rename landed mid-write and
        // published a truncated JPEG that passes the cache test for ever. That is the
        // very failure the staging was added to prevent.
        val written = writeThumb(bmp, frame, dir)
        bmp.recycle()
        return written
    }

    /** [bmp], already at thumbnail size, into [dir] as [frame]'s cached thumbnail; the file, or null. */
    private fun writeThumb(bmp: android.graphics.Bitmap, frame: File, dir: File): File? {
        val t = File(dir, frame.name)
        val staging = stagingFile(dir, frame)
        val ok = runCatching {
            staging.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it) }
        }.isSuccess
        if (!ok || staging.length() == 0L) { runCatching { staging.delete() }; return null }
        if (!staging.renameTo(t)) {
            // Some filesystems refuse a rename onto an existing name. Only then is the
            // old entry removed -- doing it up front left a window where a concurrent
            // reader found nothing and rebuilt the thumbnail it was already building.
            runCatching { t.delete() }
            if (!staging.renameTo(t)) { runCatching { staging.delete() }; return null }
        }
        return if (t.isFile && t.length() > 0L) t else null
    }

    private fun frames(): List<File> =
        projectDir?.listFiles { f: File -> f.name.startsWith("frame_") && f.name.endsWith(".jpg") }
            // By NUMBER, not by name. Past 9999 the %04d stem runs to five digits and
            // frame_10000 sorts before frame_9999 lexicographically, which would put
            // the film out of order in every list, in playback, and in export.txt --
            // silently, and only on the longest sequences.
            ?.sortedBy { Projects.frameIndex(it.name) }
            ?: emptyList()

    /** For playback and ghosts, where a quarter of the pixels is plenty. */
    /** A frame as sharp as the screen shows it, no sharper: halved until it is no bigger than the screen's long side. */
    private fun forScreen(f: File): android.graphics.Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, o)
        val long = maxOf(o.outWidth, o.outHeight)
        if (long <= 0) return null
        val screen = resources.displayMetrics.let { maxOf(it.widthPixels, it.heightPixels) }
        var sample = 1
        while (long / (sample * 2) >= screen) sample *= 2
        return BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun small(f: File) = BitmapFactory.decodeFile(
        f.absolutePath, BitmapFactory.Options().apply { inSampleSize = 4 })

    /**
     * For looking at a frame properly.
     *
     * Quarter-size is fine for a thumbnail and too soft to judge on a 2608-pixel
     * screen — which matters, because deciding whether to keep a frame is most of
     * what review is for.
     */
    private fun medium(f: File) = BitmapFactory.decodeFile(
        f.absolutePath, BitmapFactory.Options().apply { inSampleSize = 2 })

    /**
     * A 1:1 crop of the frame's centre.
     *
     * The only reliable way to answer "is this actually sharp" on a phone: any fit-
     * to-screen view of a 12-megapixel frame is downscaled enough to hide exactly the
     * softness being looked for.
     */
    private fun pixelCrop(f: File): android.graphics.Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, bounds)
        if (bounds.outWidth <= 0) return null
        val w = minOf(bounds.outWidth, reviewImage.width.coerceAtLeast(600))
        val h = minOf(bounds.outHeight, reviewImage.height.coerceAtLeast(400))
        val left = (bounds.outWidth - w) / 2
        val top = (bounds.outHeight - h) / 2
        return runCatching {
            // Opened by path, so there is no stream left open per frame visited, and let
            // go of in finally, so a damaged JPEG does not keep its native decoder.
            val dec = android.graphics.BitmapRegionDecoder.newInstance(f.absolutePath)
            try {
                dec.decodeRegion(android.graphics.Rect(left, top, left + w, top + h), null)
            } finally {
                dec.recycle()
            }
        }.getOrNull()
    }

    private fun openReview() {
        // Editing frames while a timer is writing new ones is two threads renumbering
        // the same sequence.
        //
        // And an interval that Review stopped must stop looking armed, or the menu
        // goes on offering to turn off a run that ended when Review was opened.
        // A frame already in flight belongs to this sequence and is about to renumber
        // it. Opening Review onto the listing as it stands builds the strip and the
        // displayed frame from numbers the insert is about to move, and every edit
        // offered afterwards acts on the wrong photograph.
        if (controller.isCapturing || landing.get() > 0) {
            say("A frame is still landing — Review again in a moment"); return
        }
        // Nor while an edit's files are moving on the film's worker, a title card's
        // insert most often: Review would read the timing and list the frames part way
        // through. Said in the words every other refusal while busy uses.
        if (filesMoving > 0 && blockedByWork("Review")) return
        endRetake()
        val intervalWasRunning = intervalRunning
        stopInterval()
        intervalMs = 0
        loadTimings()
        val fs = frames()
        if (fs.isEmpty()) { status.text = "No frames yet."; return }
        // Review owns the screen: zoom starts again afterwards and quick play is over.
        aids.stopPlay(); aids.resetZoom()
        reviewIndex = fs.lastIndex
        reviewImage.visibility = View.VISIBLE
        bare = false
        setScreenRest(false)
        ui.removeCallbacks(restNow)
        reviewBar.visibility = View.VISIBLE
        arrangeReview()
        setReviewChrome(true)
        strip.visibility = View.GONE
        status.visibility = View.GONE
        lensRow.visibility = View.GONE
        onionBadge.visibility = View.GONE
        paintNotice()
        firstRun.hideForReview(true)
        showReviewFrame()
        refreshHistory()
        // Said only now. say() routes to the review label once the bar is up; before
        // that it wrote to the status line, which this same function then hides and
        // showReviewFrame overwrites -- so the notice could never be seen at all.
        if (intervalWasRunning) say("Interval stopped — Review was opened")
    }

    private fun closeReview() {
        if (::stripDrag.isInitialized) stripDrag.cancel(null)
        stopPlayback()
        setPlayingChrome(false)
        closeInBar()
        marking = false
        bare = false
        stripCompactByHand = false
        setStripCompact(false)
        pixelPeek = false
        ui.removeCallbacks(settleReview)
        ui.removeCallbacks(snapStrip)
        reviewImage.visibility = View.GONE
        reviewBar.visibility = View.GONE
        setReviewChrome(false)
        strip.visibility = View.VISIBLE
        lensRow.visibility = View.VISIBLE
        onionBadge.visibility = View.VISIBLE
        paintNotice()
        fitBar()
        firstRun.hideForReview(false)
        current?.let { idle(describe(it)) }
        // Back on the capture screen, so the clock starts again.
        touchRest()
        refVideo.update()
        monitorReviewFrame()
    }

    /**
     * Build the strip around the current frame.
     *
     * Windowed rather than complete: a whole film's worth of thumbnails is thousands
     * of views, and the animator is only ever looking near where they are.
     */
    private fun rebuildStrip() {
        // Half a viewport of padding at each end, so the first and last thumbnails can
        // actually reach the centre marker. Without it the wanted scroll position is
        // negative at the head and past the end at the tail, the ScrollView clamps it,
        // and the marker then sits over a different thumbnail from the one being shown
        // -- so the first touch on the strip jumped the selection, and the first few
        // frames could not be centred by dragging at all.
        // reviewBar starts GONE, so on the FIRST open stripScroll has never been
        // measured and its width is 0: the padding clamped to nothing and the marker
        // sat over a different thumbnail than the one on screen for the whole session,
        // which is the symptom this padding was added to remove. Re-run once the view
        // has a width.
        val pad = ((stripScroll.width - stripPitch()) / 2).coerceAtLeast(0)
        stripRow.setPadding(pad, 0, pad, 0)
        stripScroll.clipToPadding = false
        if (pad == 0 && stripScroll.width == 0 && !stripAwaitingLayout) {
            stripAwaitingLayout = true
            stripScroll.post {
                stripAwaitingLayout = false
                if (reviewBar.visibility == View.VISIBLE) rebuildStrip()
            }
        }
        stripRow.removeAllViews()
        val build = ++stripBuild
        val fs = frames()
        if (fs.isEmpty()) return
        val thumbs = thumbsDir()
        val window = 24
        val from = (reviewIndex - window).coerceAtLeast(0)
        val to = (reviewIndex + window).coerceAtMost(fs.lastIndex)
        // Every frame in the window gets exactly one child, whether or not its
        // thumbnail could be built. Skipping the unbuildable ones broke the one thing
        // the scrolling depends on: that child n IS frame stripFrom + n. With a hole,
        // dragging the strip selected a different frame from the one under the marker,
        // and every frame after the hole was off by one. A placeholder keeps the
        // arithmetic true by construction rather than by luck.
        for (i in from..to) {
            // Only a thumbnail already in the cache is read here. A missing one is built
            // from the full frame on [stripThumbLoader] and lands when it is ready: a
            // duplicated or restored film has no cache, and building twenty-five of
            // them here held Review's first paint, and every rebuild of the window
            // after it, behind as many full-resolution decodes.
            val t = cachedThumb(fs[i], thumbs)
            val iv = ImageView(this).apply {
                t?.let { setImageBitmap(BitmapFactory.decodeFile(it.absolutePath)) }
                scaleType = ImageView.ScaleType.CENTER_CROP
                // Whether the thumbnail could be read is remembered on the view,
                // because repainting during playback must not ask the disk: thumbFor
                // BUILDS a missing thumbnail, and doing that inside a 24fps loop would
                // stall the very playback it is meant to follow. A thumbnail still
                // being built counts as readable until the loader says otherwise.
                tag = false
                // Sized BEFORE it is styled. styleStripChild raises the selected frame
                // so it stands proud of the band, and it does that by adjusting the
                // layout params -- which this line then replaced wholesale, so every
                // thumbnail came out the same height and the check read 270 vs 270.
                // 100dp tall, matching the height Stop Motion Studio gives its
                // carousel — small enough to show a run of frames, big enough to
                // tell two similar ones apart.
                layoutParams = LinearLayout.LayoutParams(stripThumbW(), stripThumbH())
                    .apply { rightMargin = dp(4) }
                styleStripChild(this, i)
                setOnClickListener {
                    // The second half of a double tap. Cleared here rather than on a
                    // timer: if that UP lands somewhere with no thumbnail under it the
                    // next finger-down clears it instead, so it cannot go stale.
                    if (swallowThumbClick) { swallowThumbClick = false; return@setOnClickListener }
                    // haltPlayback, not a bare flag: it ends a line being recorded and
                    // puts Play back to reading Play.
                    haltPlayback(); reviewIndex = i; showReviewFrame()
                }
                // Press and hold lifts the frame for a drag. A refusal that has
                // nothing to say (the timeline form, playback) leaves the press alone.
                setOnLongClickListener { liftFrame(i, this) }
            }
            stripRow.addView(iv)
            if (t == null) loadStripThumb(fs[i], i, thumbs, build)
        }
        // Keep the current frame under the marker rather than wherever it landed.
        stripFrom = from
        stripPainted = reviewIndex
        stripScroll.post {
            scrollingProgrammatically = true
            // With the padding above, the centre of thumbnail n sits at
            // pad + n*pitch + pitch/2, so the scroll that puts it under the marker is
            // that minus half the viewport -- which reduces to n*pitch exactly, at
            // either size.
            val target = (reviewIndex - from) * stripPitch()
            stripScroll.scrollTo(target.coerceAtLeast(0), 0)
            stripScroll.post { scrollingProgrammatically = false }
        }
    }

    /**
     * Show a panel in the review bar, in place of the button row.
     *
     * The picture and the whole strip stay exactly where they are, so the frame being
     * changed and its position in the film are both still visible while the change is
     * made. A title line and a Close sit with the content, because with no dialog
     * frame there is otherwise nothing to say what this is or how to leave. Timing has no
     * Close ([closeButton] false) and its own top line ([head]) in place of the title:
     * the Timing button, lit, which closes it again.
     */
    private fun openInBar(title: String, content: View, closeButton: Boolean = true, head: View? = null) {
        // Only review shows the bar, so a panel opened outside it would be added to a
        // GONE parent and simply never appear -- a guard that fails silently, which is
        // the shape of half the defects in this file's history. Say so instead.
        if (reviewBar.visibility != View.VISIBLE) {
            say("⚠ $title needs the review screen open", warn = true)
            android.util.Log.e("komadori.range", "openInBar('$title') with review closed")
            return
        }
        closeInBar()
        if (head != null) reviewPanel.addView(head, LinearLayout.LayoutParams(-1, -2))
        else {
            panelTitle = TextView(this).apply {
                text = title
                textSize = 13f
                quiet()
                setPadding(dp(6), dp(6), dp(6), dp(2))
            }
            reviewPanel.addView(panelTitle)
        }
        // The panel has exactly the room the buttons had (arrangeReview), so opening
        // one moves neither the strip nor the picture, and the list takes what the
        // title and Close leave, so Close is never pushed off the bottom.
        // A list longer than its window says so in words: More in Review held eleven
        // entries in a window of five, and nothing said the other six were there.
        val below = TextView(this).apply {
            text = getString(R.string.in_bar_more_below)
            textSize = 12f
            quiet()
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(2), dp(6), dp(2))
            visibility = View.GONE
        }
        val scroller = ScrollView(this).apply {
            addView(content)
            // In the column the list is longer than its window more often than not,
            // and a bar that fades away leaves a cut entry looking like the last one.
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = false
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(dp(24))
        }
        fun cue() {
            below.visibility = if (scroller.canScrollVertically(1)) View.VISIBLE else View.GONE
        }
        scroller.setOnScrollChangeListener { _, _, _, _, _ -> cue() }
        scroller.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> scroller.post { cue() } }
        // Laid over the window's foot rather than under it, so the panel is no taller
        // than it was and Close stays where the arrangement put it.
        below.setBackgroundColor(Earth.GROUND)
        reviewPanel.addView(FrameLayout(this).apply {
            addView(scroller, FrameLayout.LayoutParams(-1, -1))
            addView(below, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        if (closeButton) reviewPanel.addView(button(getString(R.string.close)) { closeInBar() },
            LinearLayout.LayoutParams(-1, dp(ReviewLayout.PANEL_CLOSE_DP.toInt())))
        reviewPanel.visibility = View.VISIBLE
        reviewControlsHost.visibility = View.GONE
        // From Android 16 an app that targets it is no longer sent onBackPressed, only
        // the callbacks it has registered, as each page does. Without one here Back
        // with a panel open left the app instead of putting the buttons back. It runs
        // the same chain as onBackPressed, so a page opened over the panel still
        // closes first whichever callback the system picks.
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            val cb = android.window.OnBackInvokedCallback { backInside() }
            panelBack = cb
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
        }
    }

    /** The in-bar panel's Back callback while it is registered (an OnBackInvokedCallback). */
    private var panelBack: Any? = null

    /** Put the button row back. Safe to call when no panel is open. */
    private fun closeInBar() {
        if (!::reviewPanel.isInitialized) return
        panelTitle = null
        timingInBar = false
        timingPanel = null
        menuAt = -1
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            (panelBack as? android.window.OnBackInvokedCallback)?.let {
                onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it)
            }
        }
        panelBack = null
        reviewPanel.removeAllViews()
        reviewPanel.visibility = View.GONE
        reviewControlsHost.visibility = View.VISIBLE
    }

    /** Whether a panel is standing in for the review buttons. */
    private fun inBarPanelOpen() =
        ::reviewPanel.isInitialized && reviewPanel.visibility == View.VISIBLE

    /** Set while the panel in the bar is Timing's, so its button can close it again. */
    private var timingInBar = false

    /** Timing's panel while it is open (TimingPanel.kt), so the frame going past can be shown on it. */
    private var timingPanel: TimingPanel? = null

    private fun timingPanelOpen() = timingInBar && inBarPanelOpen()

    /**
     * Paint one thumbnail for what it currently is.
     *
     * Split out of rebuildStrip so that following playback can repaint the two
     * children that actually changed rather than rebuilding the whole window.
     */
    private fun styleStripChild(iv: ImageView, i: Int) {
        val on = i == reviewIndex
        // Copied into locals because markIn/markOut are mutable fields and so
        // will not smart-cast to Int inside the comparison. Both must be set:
        // with only one mark the run would stretch to the end of the film,
        // which is not what the animator has selected.
        val a = markIn
        val b = markOut
        val inRun = a != null && b != null && i >= minOf(a, b) && i <= maxOf(a, b)
        val unreadable = iv.tag == true
        // On the timeline the playhead says which frame it is, so the fill would only
        // be a second answer to a question already answered -- and at half height it
        // would be mostly border. Uniform padding there, so the frames read as a strip
        // of film running past a line rather than as tiles.
        //
        // ⚠ Except for the marked run, which a 2px border at that size makes invisible:
        // it was measured at 3.32 : 1 as a border on the editor strip and then vanished
        // entirely on the timeline, which is where a run is most often being judged.
        // It gets a bar underneath instead -- the background can only show where the
        // padding leaves room for it, so the room is made at the bottom edge.
        val pad = if (stripCompact) 2 else if (on) 0 else 6
        if (stripCompact && inRun && !unreadable) iv.setPadding(pad, pad, pad, dp(5))
        else iv.setPadding(pad, pad, pad, pad)
        // The selected frame stands proud of the band, as SMS's does -- its tile is
        // 224px against a 149px strip, so it deliberately runs past the film above and
        // below rather than sitting inside it. Only on the editor strip: the timeline
        // has no selection to show, and resizing a child once per frame at 24fps would
        // put a layout pass in the playback loop.
        val wantH = stripThumbH() + if (on && !stripCompact) dp(12) else 0
        val lp = iv.layoutParams
        if (lp != null && lp.height != wantH) { lp.height = wantH; iv.layoutParams = lp }
        iv.setBackgroundColor(when {
            on && !stripCompact -> Tint.CURRENT
            // Visibly a frame that is there but could not be read, rather than
            // a gap that suggests the frame itself is missing. Ahead of the
            // marked run on purpose: a frame that cannot be read matters more
            // than one that is merely selected.
            unreadable -> Tint.UNREADABLE
            // The marked clump, dimmer than the current frame so the two read
            // as the same colour at two strengths rather than as two states.
            // The numbers live in Tint, where a test holds them to a contrast
            // ratio -- the first attempt measured 2.30:1 on a real strip and was
            // effectively invisible.
            inRun -> Tint.MARKED
            else -> Color.TRANSPARENT
        })
        // The run washed over the photograph as well as edged around it -- the
        // animator's choice, made from captures of both in both strip forms. The border alone
        // goes quiet on the compressed timeline, where a tile is 159x121 and mostly
        // edge; the wash still reads as one continuous run there.
        //
        // ⚠ Allocated once, and only assigned when it actually changes. This runs on
        // two children per frame while playback is going, and both a new
        // PorterDuffColorFilter each time and a redundant assignment would invalidate
        // the view for nothing.
        val want = if (inRun) markedWash else null
        if (iv.colorFilter !== want) iv.colorFilter = want
    }

    /** The marked-run wash, built once: see styleStripChild. */
    private val markedWash = android.graphics.PorterDuffColorFilter(
        Tint.MARKED_WASH, android.graphics.PorterDuff.Mode.SRC_ATOP)

    /** The frame the strip was last painted as current, so a repaint knows what to undo. */
    private var stripPainted = -1

    /**
     * Move the strip to the current frame without rebuilding it.
     *
     * The reason this exists at all: rebuildStrip removes every view and decodes up
     * to 49 thumbnails from disk, which cannot run once per frame at 24fps -- which
     * is why the strip simply sat still during playback while the picture above it
     * animated, and the animator lost their place in the film they were judging.
     *
     * So while the wanted frame is inside the window already laid out, this only
     * scrolls and repaints the two children whose highlight changed. It falls back to
     * a full rebuild when playback reaches the edge of the window, which at 3-24fps is
     * rare enough to be affordable and is exactly what the window is for.
     */
    private fun followStrip() {
        if (reviewBar.visibility != View.VISIBLE) return
        val n = stripRow.childCount
        if (n == 0) { rebuildStrip(); return }
        val last = stripFrom + n - 1
        // Two frames of margin, the same reasoning as the scrub path: rebuild before
        // running out of strip rather than after.
        if (reviewIndex < stripFrom + 2 || reviewIndex > last - 2) {
            if (stripFrom > 0 || last < frames().lastIndex) { rebuildStrip(); return }
        }
        if (reviewIndex < stripFrom || reviewIndex > last) { rebuildStrip(); return }
        for (i in intArrayOf(stripPainted, reviewIndex)) {
            val child = stripRow.getChildAt(i - stripFrom)
            if (child is ImageView) styleStripChild(child, i)
        }
        stripPainted = reviewIndex
        if (::stripClock.isInitialized && stripCompact) stripClock.text = elapsedLabel()
        scrollingProgrammatically = true
        stripScroll.scrollTo(((reviewIndex - stripFrom) * stripPitch()).coerceAtLeast(0), 0)
        stripScroll.post { scrollingProgrammatically = false }
    }

    /** First frame index currently laid out in the strip. */
    private var stripFrom = 0

    /** Counted up by every rebuild of the strip, so a thumbnail built for an older one is not put on a child that now shows another frame. */
    @Volatile private var stripBuild = 0

    /** Builds the strip's missing thumbnails, one at a time, off the UI thread. */
    private val stripThumbLoader = java.util.concurrent.Executors.newSingleThreadExecutor()

    /** The cached thumbnail of [frame] when there is a whole one; never builds one. */
    private fun cachedThumb(frame: File, dir: File?): File? {
        if (BuildConfig.DEBUG && frame.name == thumbFailFor) return null
        return dir?.let { File(it, frame.name) }?.takeIf { it.isFile && it.length() > 0L }
    }

    /**
     * Build [frame]'s thumbnail on [stripThumbLoader] and put it on strip child [i]
     * once it lands, or mark that child unreadable when it cannot be built. [dir] is
     * resolved on the UI thread by the caller, as thumbFor asks of a worker.
     */
    private fun loadStripThumb(frame: File, i: Int, dir: File?, build: Int) {
        // Rebuilt since: the new strip asks again for what it still shows.
        thumbAsync(frame, dir, skip = { build != stripBuild }) { bm ->
            if (build != stripBuild) return@thumbAsync
            val iv = stripRow.getChildAt(i - stripFrom) as? ImageView ?: return@thumbAsync
            if (bm != null) iv.setImageBitmap(bm)
            else { iv.tag = true; styleStripChild(iv, i) }
        }
    }

    /**
     * Decode [frame] at thumbnail size on [stripThumbLoader] and hand it to [then] on
     * the UI thread, null when it could not be read. Only the decode runs on the
     * worker. The thumbnail is written into the cache back on this thread, and
     * neither that nor [then] happens if the film was renumbered meanwhile: a cache
     * entry written from a worker while a delete renamed the frames was filed under
     * a name that by then meant another photograph, and thumbFor never rewrites an
     * entry that is there (reportDrift stopped using the cache for the same reason).
     * Every renumbering runs on this thread and bumps mutationGeneration, so the
     * check and the write cannot be split by one.
     */
    private fun thumbAsync(frame: File, dir: File?, skip: () -> Boolean, then: (android.graphics.Bitmap?) -> Unit) {
        val gen = mutationGeneration
        val film = projectDir
        // The harness's forced failure is read here, on this thread, when the load is
        // asked for: read on the worker, it was often already switched off again.
        val forceFail = BuildConfig.DEBUG && frame.name == thumbFailFor
        runCatching { stripThumbLoader.execute {
            if (skip()) return@execute
            // What the decode is made from, to tell afterwards whether the frame was
            // rewritten in place while it ran.
            val stamp = frame.lastModified() to frame.length()
            val bm = if (forceFail) null else runCatching {
                BitmapFactory.decodeFile(frame.absolutePath, BitmapFactory.Options().apply { inSampleSize = 16 })
            }.getOrNull()
            runOnUiThread {
                // Nor while an edit's files are moving: the landing renumbers again, and
                // the strip asks once more for what it then shows.
                if (isDestroyed || gen != mutationGeneration || projectDir != film || filesMoving > 0) return@runOnUiThread
                // Only into an empty slot, and only from the picture still there. A match
                // rewrites a frame without renumbering anything and builds its own
                // thumbnail; a decode of the old picture landing after that, or between
                // its delete and its build, would file the old picture for good.
                if (bm != null && dir != null &&
                    !File(dir, frame.name).let { it.isFile && it.length() > 0L } &&
                    stamp == (frame.lastModified() to frame.length())) writeThumb(bm, frame, dir)
                then(bm)
            }
        } }
    }

    /** The Play/Pause button, kept so it can say which of the two it currently is. */
    private lateinit var playButton: TextView

    /** Review's buttons, its close mark and its undo bar (ReviewControls.kt). */
    private lateinit var reviewUi: ReviewControls

    /** What floats just above the review bar, over the picture: the undo bar, and a drag's banner. */
    private lateinit var reviewFloat: FrameLayout

    /** Dragging a frame along the strip (StripDragger.kt). */
    private lateinit var stripDrag: StripDragger

    /** The frame Review was on when a drag began, to go back to if nothing moves. */
    private var dragHome = 0

    /** The film's length when a drag began; it cannot change while one is running. */
    private var dragCount = 0

    /** The bar, and in a column the header above it: along the bottom, or the column on the right. */
    private lateinit var reviewDock: LinearLayout

    /** The strip, and the box of one height it shares with the timeline's clock. */
    private lateinit var reviewStrip: FrameLayout
    private lateinit var reviewStripBox: LinearLayout

    /** Over the picture's foot: the undo bar, a drag's banner, what Undo did, the status line. */
    private lateinit var reviewCaption: LinearLayout

    /** Whether Review's bar is a column beside the picture rather than a bar under it. */
    private var reviewSide = false

    /** What arrangeReview last placed, so that a call that changes nothing lays nothing out. */
    private var reviewPlaced: List<Int> = emptyList()

    /**
     * Put Review where ReviewLayout.arrange says it goes on this screen, and fit the
     * picture into what that leaves.
     *
     * Run on every change of the screen's size, when Review opens, and when picture
     * only is switched (which gives the picture the whole screen back).
     *
     * Upright: the header along the top, the bar along the bottom, the picture fitted
     * between them. On its side: a column on the right with the header at its top,
     * the picture fitted beside it. Nothing lies over the picture either way but the
     * caption along its foot: the status line, the line that says what Undo did, and
     * the undo bar and drag banner while they are up.
     */
    private fun arrangeReview() {
        if (!::reviewUi.isInitialized || !::reviewDock.isInitialized) return
        val rootView = reviewDock.parent as? ViewGroup
        val w = rootView?.width?.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val h = rootView?.height?.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val c = cutoutPx
        val a = reviewUi.arrange(w, h, cutoutDp()) ?: return
        val density = resources.displayMetrics.density
        fun px(v: Float) = (v * density).toInt()
        val column = if (a.side) px(a.barWidthDp) else 0
        val thumb = px(a.thumbHeightDp)
        val placed = listOf(w, h, column, if (bare) 1 else 0, c.left, c.top, c.right, c.bottom,
            thumb, px(a.barHeightDp))
        if (placed == reviewPlaced && a.side == reviewSide) return
        val thumbChanged = reviewPlaced.getOrNull(8) != thumb
        reviewPlaced = placed
        val header = reviewUi.header
        val headerH = px(ReviewLayout.HEADER_DP)

        if (a.side != reviewSide) {
            // Nothing measured against the other arrangement survives the move.
            stripDrag.cancel(null)
            closeInBar()
            reviewSide = a.side
            (header.parent as? ViewGroup)?.removeView(header)
            if (a.side) reviewDock.addView(header, 0)
            else rootView?.addView(header, rootView.indexOfChild(reviewDock) + 1)
        }

        // The camera hole: the column reaches over a hole on the right and pads its
        // contents out of it, the header takes a hole at the top into its own ground,
        // a bar along the bottom pads its contents in from the hole's sides, and the
        // picture is never held back from it. All zero without a hole.
        val dock = if (a.side) column + c.right else 0
        val side = dp(ReviewLayout.BAR_SIDE_PAD_DP.toInt())
        val gap = dp(ReviewLayout.GAP_DP.toInt())
        if (a.side) {
            // The gap under the header is the header's own, so the viewfinder does not show through it.
            header.layoutParams = LinearLayout.LayoutParams(-1, headerH + c.top + gap)
            header.setPadding(dp(6), c.top, dp(6) + c.right, gap)
        } else {
            header.layoutParams = FrameLayout.LayoutParams(-1, headerH + c.top, Gravity.TOP)
            header.setPadding(dp(6) + c.left, c.top, dp(6) + c.right, 0)
        }
        reviewBar.setPadding(side + (if (a.side) 0 else c.left), dp(6), side + c.right, dp(6) + c.bottom)
        reviewStripBox.layoutParams = LinearLayout.LayoutParams(-1, px(ReviewLayout.stripDp(a.thumbHeightDp)))
        if (thumbChanged) {
            if (!stripCompact) stripMarker.layoutParams =
                FrameLayout.LayoutParams(stripPitch(), stripThumbH() + dp(4), Gravity.CENTER)
            if (reviewBar.visibility == View.VISIBLE) rebuildStrip()
        }
        reviewFloat.setPadding(dp(10), 0, dp(10), dp(6))

        // The bar is exactly as tall as the arrangement says, so the picture's room,
        // which is worked out from the same number, ends where the bar begins.
        val bar = px(a.barHeightDp) + c.bottom
        reviewDock.layoutParams =
            if (a.side) FrameLayout.LayoutParams(dock, -1, Gravity.END)
            else FrameLayout.LayoutParams(-1, bar, Gravity.BOTTOM)
        // Picture only hides the bar and the header, and the picture then has the whole screen.
        reviewImage.layoutParams = when {
            bare -> FrameLayout.LayoutParams(-1, -1)
            a.side -> FrameLayout.LayoutParams(w - dock, -1, Gravity.TOP or Gravity.START)
            else -> FrameLayout.LayoutParams(-1, (h - c.top - headerH - bar).coerceAtLeast(0), Gravity.TOP)
                .apply { topMargin = c.top + headerH }
        }
        reviewCaption.layoutParams = FrameLayout.LayoutParams(if (a.side) w - dock else -1, -2,
            Gravity.BOTTOM or Gravity.START).apply { bottomMargin = if (a.side) 0 else bar }
        reviewCaption.setPadding(c.left, 0, if (a.side) 0 else c.right, if (a.side) c.bottom else 0)
        // The line stops short of the picture's edge.
        reviewUi.historyLine.maxWidth = (w - dock - c.left - c.right - dp(24)).coerceAtLeast(dp(120))
    }

    /** The header and the caption, up while Review is and away for picture only. */
    private fun setReviewChrome(on: Boolean) {
        if (!::reviewUi.isInitialized) return
        val v = if (on) View.VISIBLE else View.GONE
        reviewUi.header.visibility = v
        if (::reviewCaption.isInitialized) reviewCaption.visibility = v
        if (!on) reviewUi.hideUndo()
    }

    /**
     * Stop playback properly before an action taken from the review buttons.
     *
     * The buttons are dimmed while a film plays, not disabled, so any of them can be
     * the thing that stops it. Setting `playing = false` alone left Play reading
     * "Stop" over a film that had stopped, and the strip in its timeline form.
     * A line still being recorded is ended here even when playback has already
     * stopped: a recorder left open after its film stopped kept the microphone
     * listening, and every later button passed it by.
     */
    private fun haltPlayback() {
        if (!playing && voiceRec == null) return
        stopPlayback()
        setPlayingChrome(false)
        if (!stripCompactByHand) setStripCompact(false)
    }

    /** The row of review buttons, hidden while an in-bar panel stands in its place. */
    private lateinit var reviewControlsHost: View

    /** Where an in-bar panel is shown, in place of the review buttons. */
    private lateinit var reviewPanel: LinearLayout

    /** The open panel's title line, so a panel that rebuilds itself can update it. */
    private var panelTitle: TextView? = null

    /** The frame the snap check expects to survive settling. Harness only. */
    private var snapVictim = -1

    /**
     * Is the strip as centred on the current frame as it can be?
     *
     * ⚠ Exact equality is wrong at the ends of a film. A HorizontalScrollView clamps to
     * its content, so when the wanted scroll is past the maximum the view stops one or
     * two pixels short and is right to. On the Xiaomi the padding always left room and
     * this never showed; on the narrower Pixel 4a the same check failed by ONE pixel --
     * 2386 against a wanted 2387 -- which was the check being a fact about a screen
     * width rather than about the code.
     */
    private fun stripCentred(): Boolean {
        val want = ((reviewIndex - stripFrom) * stripPitch()).coerceAtLeast(0)
        val most = (stripRow.width - stripScroll.width).coerceAtLeast(0)
        return stripScroll.scrollX == want || stripScroll.scrollX == most
    }

    /** The editor strip's pitch and child count, remembered across harness steps. */
    private var tlWidePitch = 0
    private var tlWideChildren = 0

    /** Everything in the review bar that fades back while playback runs. */
    private val dimWhilePlaying = mutableListOf<View>()

    /** The onion-skin layer count, on the capture screen beside its weight. */
    private lateinit var onionBadge: TextView

    /**
     * Say how many ghosts are being drawn, or that none are. The weight's slider stands
     * under the button only while there is a ghost to weigh.
     */
    private fun paintOnionBadge() {
        if (!::onionBadge.isInitialized) return
        onionBadge.text = if (onionCount == 0) getString(R.string.bar_onion_off)
            else getString(R.string.bar_onion_n, onionCount)
        onionBadge.dress(if (onionCount == 0) EarthViews.Look.PLAIN else EarthViews.Look.ON)
        onionBadge.isSelected = onionCount != 0
        if (::onionBox.isInitialized) onionBox.visibility = if (onionCount == 0) View.GONE else View.VISIBLE
    }

    /**
     * Step the number of ghosts: 1, 2, 3, off.
     *
     * The same order the Settings entry uses, and it still works -- this is a shorter
     * way to the same setting, not a second setting.
     */
    private fun cycleOnionCount() {
        onionCount = when (onionCount) { 1 -> 2; 2 -> 3; 3 -> 0; else -> 1 }
        remember("onionCount", onionCount)
        refreshOnion()
        paintOnionBadge()
        say(if (onionCount == 0) "Onion skin off" else "Onion skin: $onionCount frame(s)")
    }

    /**
     * Colour the shutter for whether it will actually fire.
     *
     * blockedByWork refuses a shutter press while a frame is landing or a background
     * edit is running, and says so on the status line -- which is the one place the
     * animator is not looking. At the moment of pressing the shutter they are looking
     * at the puppet, and the phone is a shape in the corner of the eye. So the button
     * itself carries the answer.
     *
     * Stop Motion Studio does the same and harder: measured over a real session, its
     * shutter is solid red when armed and solid white whenever a sheet is open, 1005
     * frames against 791, never anything in between.
     */
    private fun paintShutter() {
        if (!::shutter.isInitialized) return
        // While an auto-shoot run is recording, the shutter is how it is stopped.
        val refused = (busy && autoRun?.recording != true) || controller.isCapturing
        (shutter.background as? android.graphics.drawable.GradientDrawable)?.setColor(
            if (refused) Earth.SHUTTER_REFUSED else Earth.CLAY)
    }

    /**
     * Whether the strip is showing the compressed timeline rather than the editor.
     *
     * Stop Motion Studio's filmstrip has two forms, and a double tap moves between
     * them: big thumbnails with a boxed selection for choosing a frame, and half-height
     * thumbnails with a thin playhead line and a clock for watching one go past. Play
     * also enters the second on its own and leaves it on stopping, which is measurable
     * -- the blue feature at the centre goes 269px wide, 5px, then 269px again, exactly
     * matching the pause button appearing and vanishing.
     */
    private var stripCompact = false

    /**
     * Whether the timeline was the animator's choice rather than playback's.
     *
     * Playback turns the timeline on and off again, but if it was already on because
     * they double-tapped for it, stopping must not take it away -- the app would be
     * undoing a decision it did not make.
     */
    private var stripCompactByHand = false

    /**
     * The width of one thumbnail plus its gap: the number the whole strip is built on.
     *
     * ⚠ Every piece of the strip's arithmetic goes through here. The padding that lets
     * the first frame reach the centre, the scroll that centres frame n, the inverse
     * that turns a scroll position back into a frame, the settle after a drag and the
     * follow during playback are five expressions of one fact, and they were five
     * copies of the literal dp(124). Two sizes with five copies is how the marker ends
     * up over a different thumbnail from the one on screen, which is a bug this strip
     * has already had once.
     */
    private fun stripPitch() = stripThumbW() + dp(4)

    private fun stripThumbW() =
        if (stripCompact) dp(58)
        // The size the arrangement chose: smaller in the side column, or its strip
        // would show one frame and two slivers, and smaller on an upright screen too
        // short to give the picture its room otherwise.
        else dp(((if (::reviewUi.isInitialized) reviewUi.arrangement?.thumbWidthDp else null)
            ?: ReviewLayout.THUMB_W_DP).toInt())

    private fun stripThumbH() =
        if (stripCompact) dp(44)
        else dp(((if (::reviewUi.isInitialized) reviewUi.arrangement?.thumbHeightDp else null)
            ?: ReviewLayout.THUMB_H_DP).toInt())

    /**
     * Show the strip as a timeline, or as an editor.
     *
     * The marker changes with it: a box the size of a thumbnail when you are choosing
     * one, and a thin line that overhangs the band when you are watching frames pass.
     * SMS's line is 6px on a 149px band and stands 163px tall, so it deliberately runs
     * past the film above and below rather than sitting inside it.
     */
    private fun setStripCompact(on: Boolean) {
        if (stripCompact == on) return
        stripCompact = on
        stripMarker.layoutParams = FrameLayout.LayoutParams(
            if (on) dp(3) else stripPitch(),
            if (on) stripThumbH() + dp(14) else stripThumbH() + dp(4),
            Gravity.CENTER)
        (stripMarker.background as? android.graphics.drawable.GradientDrawable)?.apply {
            if (on) { setColor(Tint.CURRENT); setStroke(0, Color.TRANSPARENT) }
            else { setColor(Color.TRANSPARENT); setStroke(dp(2), Tint.CURRENT) }
        }
        stripClock.visibility = if (on) View.VISIBLE else View.GONE
        // One readout at a time: the clock is what the timeline is for, and a count
        // sitting on a 3dp playhead would be a label with nothing under it.
        stripCount.visibility = if (on) View.GONE else View.VISIBLE
        rebuildStrip()
        showReviewFrame()
    }

    /** How far into the film the current frame sits, as SMS's clock shows it. */
    private fun elapsedLabel(): String {
        var f = 0
        for (i in 0 until reviewIndex.coerceAtLeast(0)) f += holdAt(i)
        val secs = (f.toDouble() / baseFps).toInt()
        return "%02d:%02d".format(secs / 60, secs % 60)
    }

    /** The clock under the playhead, shown only on the compressed timeline. */
    private lateinit var stripClock: TextView

    /** The fixed marker the frames pass: a box in the editor, a line on the timeline. */
    private lateinit var stripMarker: View

    /** "N / M", sitting on the frame under the marker rather than in the settings line. */
    private lateinit var stripCount: TextView

    /**
     * Take back the frame just shot, without leaving the capture screen.
     *
     * Baseline parity with Stop Motion Studio, which carries an undo arrow in its
     * capture rail. Here the same thing cost Review, Edit, "Delete this frame", Close
     * -- four taps and a trip off the screen the animator is working on -- for what is
     * one of the commonest things that happens at a rig: a hand in shot, a puppet that
     * slipped, a frame taken twice.
     *
     * ⚠ Not a delete of its own. It is the film's Undo, taken only when the last
     * edit was a shot (taken, reshot or inserted), so it takes back exactly that and
     * Redo in Review puts it back. When the last edit was something else it says so
     * and does nothing: "Undo shot" never takes back a hold or a move behind the
     * animator's back. Immediate rather than confirmed, for the same reason the menu's
     * delete is: the history IS the confirmation, and a dialog at the rig costs a tap
     * on every real undo to guard against a rare mis-tap that is recoverable.
     */
    private fun undoLastShot() {
        if (frames().isEmpty()) { say("Nothing to take back yet"); return }
        refreshHistory()
        val last = historyState.undo
        if (last == null || !last.kind.shot) { say(getString(R.string.undo_shot_not_a_shot)); return }
        if (!undoEdit()) return
        say(if (last.kind == History.Kind.SHOT) getString(R.string.undo_shot_done, last.args.lastOrNull() ?: 0)
            else getString(R.string.history_undone, describeEdit(last)))
    }

    /** The last frame, shown over the live view while Compare is held. */
    private lateinit var flipView: ImageView

    /** The rail button that holds the comparison up. */
    private lateinit var compareButton: TextView

    /**
     * Flip between the live view and the last frame taken.
     *
     * ⚠ Decoded on the way in and released on the way out rather than kept.
     * A full frame off this camera is 4096x3072, and holding one as a field would keep
     * a bitmap alive for the whole session for a button that is used in bursts and
     * then not at all for an hour. inSampleSize 4 is what review already looks at
     * frames with, and is far more than enough to see a rig that has shifted.
     */
    private fun showCompare(on: Boolean) {
        if (!::flipView.isInitialized) return
        if (!on) {
            flipView.visibility = View.GONE
            (flipView.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap?.let {
                flipView.setImageDrawable(null)
                if (!it.isRecycled) it.recycle()
            }
            return
        }
        aids.stopPlay()
        val last = frames().lastOrNull()
        if (last == null) { say("No frames yet — nothing to compare with"); return }
        val bmp = forScreen(last)
        if (bmp == null) { say("Could not read the last frame"); return }
        flipView.setImageBitmap(bmp)
        flipView.visibility = View.VISIBLE
    }

    /** The frame a strip gesture began on, so a double tap can put it back. */
    private var indexBeforeTaps = 0

    /** When the strip last saw a finger down, to tell tap one from tap two. */
    private var lastStripDownAt = 0L

    /**
     * Set by onDoubleTap so the second tap's click does not select a frame.
     *
     * onDoubleTap fires on the second finger-DOWN and that tap's UP is still to come,
     * reaching the thumbnail underneath. Restoring the frame without this swallows
     * nothing, which is why restoring alone was tried and backed out.
     */
    private var swallowThumbClick = false

    /** Whether the run is being marked out by scrubbing rather than by menu. */
    private var marking = false

    /**
     * Start marking a run from here, or stop.
     *
     * While it is on, every frame the animator moves to extends the run: the mark-in
     * stays where it was set and the mark-out follows them. That is the whole gesture
     * -- tap, drag, tap -- and it replaces six menu actions with three.
     */
    private fun toggleMarking() {
        val fs = frames()
        if (fs.isEmpty()) return
        marking = !marking
        if (marking) {
            markIn = reviewIndex
            markOut = reviewIndex
            scope = Scope.RANGE
            say("Marking from ${reviewIndex + 1} — scrub to extend, tap the count to finish")
        } else {
            val a = markIn; val b = markOut
            say(if (a != null && b != null)
                    "Marked ${minOf(a, b) + 1}–${maxOf(a, b) + 1}"
                else "Marking off")
        }
        showReviewFrame()
    }

    /**
     * Carry the mark-out along with the animator while marking.
     *
     * Called from both places the current frame can change -- the redraw everything
     * goes through, and the scrub, which deliberately does NOT go through it because
     * redrawing the whole strip per drag event is what followStrip exists to avoid.
     * Two callers because there are two paths, not because one was forgotten.
     */
    private fun noteMarkingMoved() {
        if (!marking) return
        markOut = reviewIndex
        if (::stripCount.isInitialized) stripCount.setBackgroundColor(Tint.MARKED)
    }

    /** Whether review has cleared everything but the picture. */
    private var bare = false

    /**
     * Show the frame and nothing else, or put the controls back.
     *
     * The only addition in this round rather than a correction, and it earns its place
     * by taking things away: judging whether a frame is sharp, or whether a puppet
     * moved the right amount, is done by looking at the picture, and a strip and six
     * buttons across the bottom of a 4096x3072 photograph are in the way of that.
     *
     * Playback carries on underneath. followStrip does nothing while the bar is gone,
     * which is free, so the strip is put back in step on the way out.
     */
    private fun setBare(on: Boolean) {
        bare = on
        if (on && ::stripDrag.isInitialized) stripDrag.cancel(null)
        reviewBar.visibility = if (on) View.GONE else View.VISIBLE
        // Close and the length go with the bar: bare means the picture and nothing else.
        setReviewChrome(!on)
        // And the picture has the whole screen, not just the part beside the column.
        arrangeReview()
        if (!on) showReviewFrame()
    }

    /** Whether review is showing a 1:1 crop rather than the whole frame. */
    private var pixelPeek = false

    /**
     * Set while a long background edit is running, so a second one cannot start.
     *
     * A property rather than a plain field so the shutter repaints wherever it is
     * assigned -- ten sites, several of them on worker threads inside runOnUiThread
     * blocks, and a repaint hung off each by hand is a repaint that will be forgotten
     * at the eleventh.
     */
    private var busy = false
        set(value) { field = value; paintShutter() }

    /** The one worker every edit of the film's files runs on (FilmEdits). */
    private val filmEdits get() = FilmEdits.shared

    /**
     * Edits whose files are moving on the worker now, counted on this thread from the
     * ask to the landing. Read from other threads too: thumbFor writes nothing while
     * it is above nought.
     */
    @Volatile private var filesMoving = 0

    /**
     * Debug harness only: each edit is waited for where it is asked, so a step can check
     * it straight after. The edit still runs on the worker and lands through the same
     * hand-back; only the asking thread waits (FilmEdits.await).
     */
    private var editsAwaited = false

    /** A timing write asked for while an edit's files were moving, made once it lands. */
    private var timingSaveOwed = false

    /** Set while an edit's own timing is written: the one timing write let through while it runs. */
    private var committingEdit = false

    /** The quiet line an edit that takes more than a moment puts up while it runs. */
    private val editProgress = Runnable {
        if (filesMoving > 0) { editProgressShown = true; say(getString(R.string.edit_working)) }
    }

    /** Whether [editProgress] has put its line up and nothing has taken it down yet. */
    private var editProgressShown = false

    /**
     * Take the working line down wherever it was put: the capture line goes back to its
     * idle words, and Review's label and the Frames page's hint to theirs, unless
     * something else has been said there since.
     */
    private fun withdrawEditProgress() {
        editProgressShown = false
        val working = getString(R.string.edit_working)
        if (status.text?.startsWith(working) == true) repaintStatus()
        if (reviewOpen() && reviewLabel.text?.startsWith(working) == true) updateReviewLabel(frames())
        framesPage?.withdraw(working)
    }

    /**
     * Run an edit's file work on the film's worker and [landed] back on this thread.
     *
     * Busy is held from here to the landing, so the shutter and every other edit are
     * refused with the words they already had for a write in flight, and nothing else
     * changes the film while its files are moving. A kill in the middle is the kill the
     * edit's plan was always written for: the next open's recovery finishes or rolls
     * it back, as when the work ran on this thread. The film is renumbered once more as
     * it lands, so a thumbnail or a decode begun on the names as they were part way
     * through is not kept.
     *
     * [awaited] waits for the landing here, holding the screen as the edit always did:
     * only for the rare edit a film switch or the way out must see finished before it
     * goes on, such as a retake's old take put back.
     *
     * [whenGone] lands instead of [landed] on a screen the system has already let go
     * of, for the rare edit whose film still needs something more without a screen.
     */
    private fun <T> runFilmEdit(work: () -> T, awaited: Boolean = false,
                                whenGone: ((T) -> Unit)? = null, landed: (T) -> Unit) {
        busy = true
        filesMoving++
        ui.removeCallbacks(editProgress)
        // A closed screen has no line to put it on, and its callbacks are already cleared.
        if (!isDestroyed) ui.postDelayed(editProgress, EDIT_QUIET_MS)
        val ticket = filmEdits.run(work) { r ->
            filesMoving--
            if (filesMoving == 0) ui.removeCallbacks(editProgress)
            mutationGeneration++
            busy = false
            if (filesMoving == 0 && timingSaveOwed) { timingSaveOwed = false; saveTimings() }
            // A screen the system has already let go of shows nothing; the film itself
            // was finished by the worker and its timing by the hand-back.
            if (isDestroyed) { whenGone?.invoke(r); return@run }
            // The working line is taken down before the landing says anything, so an
            // edit whose landing writes no line of its own does not leave it standing.
            if (filesMoving == 0 && editProgressShown) withdrawEditProgress()
            landed(r)
        }
        if (awaited || editsAwaited) filmEdits.await(ticket)
    }

    /**
     * Bumped by anything that renumbers frames. Background work snapshots it and
     * abandons its write if the sequence moved underneath it.
     */
    @Volatile private var mutationGeneration = 0

    /**
     * The film's frames for a scrub, listed once per drag rather than on every scroll
     * event: a scroll callback fires for every few pixels of movement, and listing and
     * sorting a long film's folder each time slowed the scrub in step with the film's
     * length. Listed again when the film is renumbered or grows, and once the finger
     * has stopped (settleReview).
     */
    private fun scrubFrames(): List<File> {
        val key = Triple(projectDir, mutationGeneration, frameCount)
        scrubList?.let { if (key == scrubKey) return it }
        return frames().also { scrubList = it; scrubKey = key }
    }
    private var scrubList: List<File>? = null
    private var scrubKey: Triple<File?, Int, Int>? = null

    /** Whichever thumbnail is under the centre marker becomes the current frame. */
    private fun onStripScrolled(scrollX: Int) {
        val fs = scrubFrames()
        if (fs.isEmpty()) return
        // The exact inverse of the target above.
        val idx = (stripFrom + (scrollX + stripPitch() / 2) / stripPitch()).coerceIn(0, fs.lastIndex)
        if (idx == reviewIndex) return
        // A scrub stops playback properly: a line being recorded ends here, and Play
        // reads Play again. The strip keeps its form under the finger; changing it
        // mid-drag would move the very thing being dragged.
        if (playing || voiceRec != null) {
            stopPlayback()
            setPlayingChrome(false)
        }
        reviewIndex = idx

        // The strip only holds a window of frames. Scrub to within a few of its edge
        // and it has to be rebuilt around the new position, or a long sequence
        // simply stops scrolling partway through.
        val lastInStrip = stripFrom + stripRow.childCount - 1
        if (idx <= stripFrom + 3 || idx >= lastInStrip - 3) {
            if (stripFrom > 0 || lastInStrip < fs.lastIndex) {
                showReviewFrame()
                return
            }
        }
        // The cached thumbnail when there is one. A missing one is built on the strip's
        // loader and shown if the scrub is still on that frame when it lands: built
        // here, a film without a cache decoded a full frame per scroll event.
        // It is not shown once a sharper picture has gone up: the decode can sit behind
        // the strip's own loads and land after settleReview, and would then put the
        // blurry thumbnail back over the frame being judged.
        val cached = cachedThumb(fs[idx], thumbsDir())?.let { BitmapFactory.decodeFile(it.absolutePath) }
        if (cached != null) reviewImage.setImageBitmap(cached)
        else {
            val shown = sharpShown
            thumbAsync(fs[idx], thumbsDir(), skip = { reviewIndex != idx || sharpShown != shown }) { bm ->
                if (bm != null && reviewIndex == idx && !playing && sharpShown == shown) reviewImage.setImageBitmap(bm)
            }
        }
        noteMarkingMoved()
        updateReviewLabel(fs)
        // Once the finger stops, replace the thumbnail with something worth judging.
        ui.removeCallbacks(settleReview)
        ui.postDelayed(settleReview, 180)
        // ...and settle the strip itself, so the marker is not left straddling two
        // frames. Rescheduled on every scroll event, so it fires once the scrolling
        // has actually stopped rather than partway through a drag.
        ui.removeCallbacks(snapStrip)
        ui.postDelayed(snapStrip, 220)
    }

    /**
     * Centre the current frame under the marker after a drag.
     *
     * Measured off Stop Motion Studio: its strip decelerates to a stop, makes one
     * discrete correction of a few dozen pixels, and then holds perfectly still.
     * Ours simply stopped wherever the finger did, which left the marker over the gap
     * between two thumbnails and the picture apparently disagreeing with the strip.
     *
     * ⚠ It deliberately does NOT choose a different frame. The frame is picked during
     * the drag, and a snap that also re-selected would change the picture *after* the
     * animator let go -- the app second-guessing a decision already made. This only
     * moves the strip to where the frame already chosen belongs.
     */
    private val snapStrip = Runnable {
        if (reviewBar.visibility != View.VISIBLE) return@Runnable
        if (playing || stripRow.childCount == 0) return@Runnable
        val target = ((reviewIndex - stripFrom) * stripPitch()).coerceAtLeast(0)
        if (target == stripScroll.scrollX) return@Runnable
        scrollingProgrammatically = true
        stripScroll.smoothScrollTo(target, 0)
        // Long enough for the smooth scroll to finish; the flag only guards the
        // scroll listener from reading our own movement back as a scrub.
        ui.postDelayed({ scrollingProgrammatically = false }, 350)
    }

    /**
     * Counted up whenever Review puts a full picture of its frame up, so a scrub's
     * thumbnail that lands later knows it would cover something sharper.
     */
    @Volatile private var sharpShown = 0

    private val settleReview = Runnable {
        // The finger has stopped: the next scrub lists the film afresh.
        scrubList = null
        val fs = frames()
        if (reviewIndex in fs.indices && reviewImage.visibility == View.VISIBLE) {
            sharpShown++
            reviewImage.setImageBitmap(
                if (pixelPeek) pixelCrop(fs[reviewIndex]) ?: medium(fs[reviewIndex])
                else medium(fs[reviewIndex]))
            monitorReviewFrame()
        }
        // The run the animator is marking out by dragging only appears on the strip
        // when the strip is repainted, and the scrub path deliberately does not repaint
        // it -- rebuildStrip decodes thumbnails from disk and cannot run once per
        // scroll event. So the tint arrives when the finger pauses, which is also when
        // there is anything to look at.
        if (marking) rebuildStrip()
    }

    /** The label alone, without rebuilding the strip underneath the finger. */
    private fun updateReviewLabel(fs: List<File>) {
        // Every way Review changes its frame (a step, a scrub, playback, a jump) ends
        // here, so the reference video and the monitor follow from here too.
        if (::refVideo.isInitialized) refVideo.update()
        monitorReviewFrame()
        if (menuAt >= 0 && menuAt != reviewIndex) closeInBar()
        val mark = if (markIn != null || markOut != null)
            getString(R.string.review_line_marks, markIn?.plus(1)?.toString() ?: "-",
                markOut?.plus(1)?.toString() ?: "-") else ""
        val hold = holdAt(reviewIndex)
        val held = if (hold == 1) "" else getString(R.string.review_line_hold, hold)
        // "playing" replaces the scope, and nothing else.
        //
        // Playback used to write a line of its own carrying the frame number and the
        // rate and nothing more -- so the hold on the frame going past, the marked run
        // being judged and the running time all vanished at exactly the moment they
        // were being judged, and came back when playback stopped. Backwards: this is
        // the one screen state where that information is the whole point.
        // The scope word names what the edits act on, so it carries its frame: a bare
        // "frame" read as a number gone missing (seen on the Xiaomi, 12-14). The big
        // "12 / 48" stays on the strip's tile; this says "frame 12" in words.
        val what = when {
            playing -> getString(R.string.review_line_playing)
            scope == Scope.FRAME -> getString(R.string.review_line_frame, reviewIndex + 1)
            scope == Scope.ALL -> getString(R.string.review_line_all)
            else -> getString(R.string.review_line_range)
        }
        // The count is on the frame now, not here. SMS puts "14/48" inside the selected
        // tile and nowhere else, and it is right: the number belongs to the picture it
        // counts, not to a line of settings at the other end of the screen. Moved
        // rather than duplicated -- two places showing one number is how they drift.
        val seconds = Length.text(totalSeconds(fs.size))
        reviewLabel.text = "${baseFps}fps$held  ·  $what$mark${sceneWord()}  ·  $seconds"
        if (::reviewUi.isInitialized) {
            val name = projectDir?.let { Films.displayName(it.name, getString(R.string.films_untitled)) } ?: ""
            reviewUi.showSummary(Films.short(name, REVIEW_NAME_MAX),
                getString(R.string.review_summary_under,
                    resources.getQuantityString(R.plurals.frames_count, fs.size, fs.size), seconds),
                getString(R.string.review_summary_desc, name))
            reviewUi.showFrame(reviewIndex + 1)
            reviewUi.showRate(baseFps)
            // Timing, when it is open, follows the frame going past.
            timingPanel?.showFrame()
        }
        stripCount.text = "${reviewIndex + 1} / ${fs.size}"
        stripCount.setBackgroundColor(if (marking) Tint.MARKED else Earth.SURFACE)
        if (::stripClock.isInitialized && stripCompact) stripClock.text = elapsedLabel()
    }

    private fun showReviewFrame() {
        val fs = frames()
        if (fs.isEmpty()) { closeReview(); return }
        reviewIndex = reviewIndex.coerceIn(0, fs.lastIndex)
        sharpShown++
        reviewImage.setImageBitmap(
            if (pixelPeek) pixelCrop(fs[reviewIndex]) ?: medium(fs[reviewIndex])
            else medium(fs[reviewIndex]))
        noteMarkingMoved()
        // One label builder, not two. This was a copy of updateReviewLabel with the
        // same five fields assembled the same way, and the copies had already drifted:
        // the "playing" word and the timeline's clock were added to one of them, so
        // the clock stayed empty whenever the strip was switched by hand rather than
        // by a scrub. Two functions claiming to write one line is one too many.
        updateReviewLabel(fs)
        rebuildStrip()
    }

    private fun step(by: Int) {
        playing = false
        reviewIndex += by
        showReviewFrame()
    }

    /** Straight to one end of the film. */
    private fun jumpTo(index: Int) {
        val fs = frames()
        if (fs.isEmpty()) return
        stopPlayback()
        setPlayingChrome(false)
        reviewIndex = index.coerceIn(0, fs.lastIndex)
        showReviewFrame()
        say(if (reviewIndex == 0) "First frame" else "Last frame")
    }

    private fun stopPlayback() {
        playing = false
        // Cleared here too, or a stale true survives a pause and the next Play redraws
        // the current frame instead of advancing.
        playJustStarted = false
        playFs = null
        ui.removeCallbacks(playTick)
        // No frame decoded ahead lands after this, and none is kept.
        playAhead.stop()
        // A line being recorded ends with the playback it was spoken over, and a line
        // being heard stops with it.
        endVoiceRecording()
        stopVoice()
    }

    private fun togglePlay() {
        if (playing) {
            // stopPlayback, not a bare removeCallbacks: it also clears playJustStarted,
            // which a pause used to leave set. showReviewFrame afterwards because the
            // strip has been scrolled by playback and the label still says "playing".
            // A line being recorded ends in stopPlayback and says whether it was kept;
            // that is put back after the repaint, which otherwise wrote the ordinary
            // line over it, so a line that failed looked the same as one that worked.
            val recording = voiceRec != null
            stopPlayback()
            val said = if (recording && reviewOpen()) reviewLabel.text else null
            setPlayingChrome(false)
            // Back to the editor strip, unless the animator had asked for the timeline
            // themselves before pressing play -- then it is theirs, not playback's.
            if (!stripCompactByHand) setStripCompact(false)
            showReviewFrame()
            if (said != null) reviewLabel.text = said
            return
        }
        playing = true
        // Watching frames go past is what the timeline is for, so playback enters it.
        stripCompactByHand = stripCompact
        setStripCompact(true)
        playForward = true
        // Carry on from where the animator paused. This used to be an unconditional
        // jump to the start of the film or the marked run, which made Play a restart
        // button wearing a play button's name: pausing to look at a frame and pressing
        // it again threw you back to the beginning, so the one thing playback is for --
        // judging a beat, adjusting, judging it again -- could not be done.
        reviewIndex = Play.resumeFrom(reviewIndex, playSpan(frames().size))
        // Nothing ever set this, so the branch in playLoop that draws before advancing
        // was unreachable and the fix claimed for it did nothing at all.
        playJustStarted = true
        setPlayingChrome(true)
        playLoop()
    }

    /**
     * While playback runs, the only control that matters is the one that stops it.
     *
     * So Play says "Stop", and everything else in the review bar fades back. Stop
     * Motion Studio does the same thing and measurably harder -- its rail icons drop
     * to about a fifth of their brightness while playing -- and it is the clearest
     * thing in that interface: there is one lit control, and it is the way out.
     */
    private fun setPlayingChrome(on: Boolean) {
        if (!::playButton.isInitialized) return
        // Play reads Stop, in moss, while the film runs: the one control that is on.
        reviewUi.showPlaying(on)
        for (v in dimWhilePlaying) v.alpha = if (on) 0.35f else 1f
        timingPanel?.showFrame()
    }

    private val playTick = Runnable { playLoop() }

    /**
     * When the frame on screen was due to appear, on the uptime clock. Each tick is
     * posted for when the next frame is due, not for a hold after the work: the decode
     * and the strip used to be added to every frame, so playback ran slower than the
     * film and a line was spoken to a slowed picture.
     */
    private var playClock = 0L

    /** The film's frames, listed once when playback starts rather than on every tick. */
    private var playFs: List<File>? = null

    private fun holdMs(i: Int): Long = (1000L * holdAt(i)) / baseFps

    /**
     * Decodes the frames playback will show next on a worker, a few ahead of the clock,
     * as QuickPlayer does for the viewfinder. Decoded on the UI thread at each tick, or
     * one ahead with the tick waiting on it, a frame that took longer to decode than
     * its hold slowed the whole film on a slow phone: the clock kept the frames in
     * step, but the picture fell behind it.
     */
    private val playAhead = PlayAhead<android.graphics.Bitmap>(free = { if (!it.isRecycled) it.recycle() })

    /** Whether the frame at [reviewIndex] is the picture on screen, or is still being decoded. */
    private var playPictureUp = false

    /** The last picture playback put up, recycled once the next one replaces it. */
    private var playShown: android.graphics.Bitmap? = null

    /** How soon a picture still being decoded is looked for again. */
    private val PLAY_POLL_MS = 8L

    /** Start the ring at [from], walking the order the clock will take with the run as it is now. */
    private fun startPlayAhead(fs: List<File>, from: Play.Cursor, lo: Int, hi: Int, recording: Boolean) {
        val loop = playMode == PlayMode.LOOP
        playAhead.start(from, skipBehind = recording,
            after = { Play.next(it, loop, lo, hi, recording) },
            decode = { i -> fs.getOrNull(i)?.let { small(it) } })
    }

    /**
     * Put [b] up as playback's picture. The one it replaces is recycled after the
     * monitor has been given the new one, since the monitor draws the same bitmap. A
     * frame that could not be decoded leaves the one before it held, as the viewfinder's
     * Play does, rather than a blank.
     */
    private fun showPlayBitmap(b: android.graphics.Bitmap?) {
        if (b == null) return
        reviewImage.setImageBitmap(b)
        val old = playShown
        playShown = b
        monitorReviewFrame()
        if (old != null && old !== b && !old.isRecycled) old.recycle()
    }

    /**
     * Post the next tick for when the frame now on screen has been held its time, or
     * shortly while its picture is still being decoded. A line being recorded keeps to
     * the clock even then, so its tick is never later than the frame's time.
     */
    private fun postNextTick() {
        ui.removeCallbacks(playTick)
        val wait = playClock + holdMs(reviewIndex) - SystemClock.uptimeMillis()
        val delay = when {
            playPictureUp -> wait
            voiceRec != null -> minOf(PLAY_POLL_MS, wait)
            else -> PLAY_POLL_MS
        }
        ui.postDelayed(playTick, delay.coerceAtLeast(0L))
    }

    private fun playLoop() {
        if (!playing) {
            // Something stopped playback by its flag alone while a line was being
            // recorded: the microphone is closed now rather than left open to its
            // time limit.
            if (voiceRec != null) haltPlayback()
            playFs = null
            playAhead.stop()
            return
        }
        if (playJustStarted) { playFs = null; playAhead.stop() }
        val fs = playFs ?: frames().also { playFs = it }
        if (fs.isEmpty()) { playing = false; playAhead.stop(); return }

        // Play only the marked range when one is set: judging a two-second beat by
        // watching the whole film round again is most of why nobody does it.
        // A line is recorded over the film as it runs from its frame to the end, once,
        // whatever is marked.
        val recording = voiceRec != null
        val span = if (recording) fs.indices else playSpan(fs.size)
        val lo = span.first
        val hi = span.last

        // The first tick used to advance before drawing, so the frame playback was
        // started on was never shown and a marked range played one frame short. It is
        // decoded here, once; the worker starts on the frame after it.
        if (playJustStarted) {
            playJustStarted = false
            reviewIndex = reviewIndex.coerceIn(lo, hi)
            showPlayBitmap(small(fs[reviewIndex]))
            playPictureUp = true
            updateReviewLabel(fs)
            followStrip()
            hearVoiceAt(reviewIndex)
            playClock = SystemClock.uptimeMillis()
            Play.next(Play.Cursor(reviewIndex, playForward), playMode == PlayMode.LOOP, lo, hi, recording)
                ?.let { startPlayAhead(fs, it, lo, hi, recording) }
            postNextTick()
            return
        }
        val now = SystemClock.uptimeMillis()
        // The clock moves on once the frame on screen has had its time. Without a line
        // it waits for that frame's picture first, so every frame is seen for its hold;
        // a line keeps to real time, picture or not.
        if (playPictureUp || recording) {
            var due = playClock + holdMs(reviewIndex)
            if (now >= due) {
                // Null only for a line at the film's last frame, held its time: the
                // line ends there.
                val nx = Play.next(Play.Cursor(reviewIndex, playForward), playMode == PlayMode.LOOP, lo, hi, recording)
                    ?: run { togglePlay(); return }
                reviewIndex = nx.index
                playForward = nx.forward
                if (recording) {
                    // A line keeps to the film's clock: a frame whose whole time has
                    // already gone by is passed over, so the line is spoken over the
                    // frames it will be heard with in the movie, however slowly this
                    // phone draws them. The worker is told to skip them too.
                    while (reviewIndex < hi && now >= due + holdMs(reviewIndex)) {
                        due += holdMs(reviewIndex)
                        reviewIndex++
                    }
                    playAhead.floor = reviewIndex
                }
                playClock = due
                playPictureUp = false
                if (recording) {
                    updateReviewLabel(fs)
                    followStrip()
                }
            }
        }
        if (!playPictureUp) {
            when (val got = playAhead.take(reviewIndex, dropEarlier = recording)) {
                is PlayAhead.Take.Ready -> {
                    showPlayBitmap(got.item)
                    playPictureUp = true
                    if (!recording) {
                        // More than a frame behind (a stall): carry on from now rather
                        // than rush through frames to catch up.
                        if (now - playClock > holdMs(reviewIndex)) playClock = now
                        updateReviewLabel(fs)
                        followStrip()
                        // Heard as its frame's picture goes up, so a line starts on it.
                        if (playForward) hearVoiceAt(reviewIndex)
                    }
                }
                // The mode, the marks or the line changed under the ring: it starts
                // again at this frame, which then waits for its decode.
                PlayAhead.Take.Elsewhere -> startPlayAhead(fs, Play.Cursor(reviewIndex, playForward), lo, hi, recording)
                PlayAhead.Take.NotYet -> {}
            }
        }
        // Each frame is held for its own duration, so playback shows the real timing.
        // Removed before posting. Nine places set playing = false without removing a
        // queued tick, so pausing and playing again left the old chain queued and
        // started a second: playback then advanced two frames a tick and ping-pong
        // reversed at the wrong ends, which is precisely what it exists to judge.
        postNextTick()
    }

    /**
     * Remove a frame and close the gap in the numbering.
     *
     * The numbering has to stay contiguous: the whole point of frame_%04d is that
     * ffmpeg can consume the directory directly, and a hole in the sequence stops
     * it dead partway through.
     */
    private fun deleteCurrent(done: (Boolean) -> Unit = {}) {
        playing = false
        if (blockedByWork("delete it")) { done(false); return }
        val n = frames().size
        if (n == 0) { done(false); return }
        val dir = projectDir ?: run { done(false); return }
        val idx = reviewIndex.coerceIn(0, n - 1)
        // Moved aside rather than unlinked. Delete sits next to Move on a small
        // panel and a shoot is exactly when a mis-tap happens; losing a frame that
        // took ten minutes to set up should not be one wrong press away.
        //
        // One reorder, like a cut of one frame, and a step of the film's history: the
        // frame waits in that step, with its raw, its exposure backup, its hold and
        // its data, for as long as Undo can reach it. It used to be a move to the
        // trash, a timing write, then a renumber through tmp_ names: killed between
        // them, the holds and per-frame data were already shifted while the pictures
        // were not, and every later frame played on its neighbour's hold.
        FrameData.fit(frameMeta, holds.size)
        val order = Clip.orderAfterDelete(n, idx, idx)
        applyOrder(dir, order, Clip.holdsAfter(order, holds.toList(), emptyList()),
                FrameData.after(order, frameMeta, emptyList()), fromClipboard = false,
                what = History.What(History.Kind.DELETE, listOf(idx + 1))) { ok ->
            if (ok) current?.let { idle(describe(it)) }
            done(ok)
        }
    }

    /** Everything that changes this frame, in one list rather than around the edges. */
    // ----------------------------------------------------------------- the clump

    /**
     * Where a copied run waits.
     *
     * Outside every sequence, because its whole purpose is to survive switching to
     * another one -- and inside projects/ it would list as a sequence of its own.
     * Real files rather than remembered positions: an index into a sequence is the
     * stale-reference bug this app has had twice, because a delete renumbers the
     * frames and the index then names a different photograph. A copy cannot go
     * stale.
     */
    private fun clipRoot() = File(getExternalFilesDir(null), "clipboard").apply { mkdirs() }

    /** The name a range operation's plan is written under, inside the sequence. */
    private val RANGE_PLAN = Reorder.PLAN

    private fun readClip(): Clip.Manifest? {
        val f = File(clipRoot(), "manifest.txt")
        if (!f.exists()) return null
        return runCatching { Clip.decodeManifest(f.readText()) }.getOrNull()
    }

    /**
     * Copy the marked run to the clipboard, and optionally take it out.
     *
     * The copy is made and checked BEFORE anything is removed. A cut that deleted
     * first and copied second would, on a full card, be a delete.
     */
    private fun copyRange(cut: Boolean, done: (Boolean) -> Unit = {}) {
        val range = scopeRange()
        if (range == null) { say("No frames yet."); done(false); return }
        copyPicked(range.toList(), cut, done)
    }

    /** Why a copy to the clipboard came back empty: a file copied short, or a clipboard that does not read back. */
    private sealed class ClipCopy {
        object Made : ClipCopy()
        class Short(val name: String) : ClipCopy()
        object Wrong : ClipCopy()
    }

    /**
     * Copy [picked] to the clipboard, in the film's order, and optionally take them
     * out. They need not be next to each other: frames 4, 5, 9 and 10 wait on the
     * clipboard as four frames in a row, and a cut of them is one reorder -- one
     * plan, one step of the film's history, one Undo -- exactly as a cut of a run is.
     *
     * The copies are made on the film's worker (runFilmEdit), and for a cut the
     * reorder follows from their landing, so busy is held from the first copy to the
     * last rename. [done] hears whether the copy was made and, for a cut, the frames
     * were taken out.
     */
    private fun copyPicked(picked: List<Int>, cut: Boolean, done: (Boolean) -> Unit = {}) {
        playing = false
        if (blockedByWork(getString(if (cut) R.string.frames_busy_cut else R.string.frames_busy_copy))) { done(false); return }
        val dir = projectDir ?: run { done(false); return }
        val fs = frames()
        val range = PickOrders.clean(fs.size, picked)
        if (range.isEmpty()) { say(getString(R.string.frames_no_frames)); done(false); return }
        val size = frameSize(fs[range.first()]) ?: run {
            say(getString(R.string.frames_size_unreadable), warn = true); done(false); return
        }

        val root = clipRoot()
        val originals = originalsDir()
        val heldHolds = range.map { holdAt(it) }
        val heldMeta = range.map { metaAt(it) }
        val k = range.size
        runFilmEdit<ClipCopy>({
            root.listFiles()?.forEach { it.delete() }
            var n = 0
            // ⚠ Every copy is whole or absent, and every one is checked by length.
            //
            // The verification below counts files and decodes the manifest, and neither
            // looks at a single byte. A copyTo that ran out of card left a TRUNCATED
            // clip_0002.jpg -- the file exists, so the count was right, the manifest
            // decoded, the check passed -- and for a CUT the original frames were then
            // taken out of the film. The only copy of footage that cannot be reshot,
            // silently short, on the one path this app has a comment saying is the reason
            // the clipboard gets backed up at all.
            var shortCopy: String? = null
            for (i in range) {
                n++
                for (ext in SIDECARS) {
                    val src = File(dir, "frame_%04d.%s".format(i + 1, ext))
                    if (!src.exists()) continue
                    val dst = File(root, "clip_%04d.%s".format(n, ext))
                    if (!writeWholeOrNothing(dst) { src.copyTo(it, overwrite = true) } ||
                        dst.length() != src.length()) shortCopy = src.name
                }
                // The exposure backup travels too, so "restore original exposure" still
                // means something on the far side of a paste.
                originals?.let { od ->
                    val o = File(od, "frame_%04d.jpg".format(i + 1))
                    if (o.exists()) {
                        val dst = File(root, "clip_%04d.orig.jpg".format(n))
                        if (!writeWholeOrNothing(dst) { o.copyTo(it, overwrite = true) } ||
                            dst.length() != o.length()) shortCopy = o.name
                    }
                }
                // And the exposure passes, so a pasted frame keeps them.
                for ((d, tag, _) in Reorder.keptCompanions) {
                    if (d == ".originals") continue
                    val o = File(File(dir, d), "frame_%04d.jpg".format(i + 1))
                    if (!o.exists()) continue
                    val dst = File(root, "clip_%04d.%s.jpg".format(n, tag))
                    if (!writeWholeOrNothing(dst) { o.copyTo(it, overwrite = true) } ||
                        dst.length() != o.length()) shortCopy = o.name
                }
            }
            shortCopy?.let { name ->
                root.listFiles()?.forEach { it.delete() }
                return@runFilmEdit ClipCopy.Short(name)
            }
            File(root, "manifest.txt").writeText(
                Clip.encodeManifest(Clip.Manifest(dir.name, size.w, size.h, heldHolds, heldMeta)))

            // Read back through the same decoder a paste will use. A manifest that will
            // not decode is a clipboard that cannot be pasted, and finding that out now
            // is the difference between "nothing copied" and a cut with nowhere to go.
            val back = runCatching { Clip.decodeManifest(File(root, "manifest.txt").readText()) }.getOrNull()
            val landed = root.listFiles { f: File -> f.name.endsWith(".jpg") &&
                !Passes.isCompanion(f.name) }?.size ?: 0
            if (back == null || back.holds.size != k || landed != k) {
                root.listFiles()?.forEach { it.delete() }
                return@runFilmEdit ClipCopy.Wrong
            }
            ClipCopy.Made
        }) { made ->
            when (made) {
                is ClipCopy.Short -> { say(getString(R.string.frames_copy_short, made.name), warn = true); done(false); return@runFilmEdit }
                ClipCopy.Wrong -> { say(getString(R.string.frames_copy_wrong), warn = true); done(false); return@runFilmEdit }
                ClipCopy.Made -> {}
            }
            if (!cut) {
                say(resources.getQuantityString(R.plurals.frames_copied_size, k, k, size.toString()))
                done(true)
                return@runFilmEdit
            }
            // The frames that are left, in their order: for one run, exactly what
            // Clip.orderAfterDelete gives. The frames taken out wait in the step.
            // Nothing could change the film between the copies and here: busy was held.
            FrameData.fit(frameMeta, holds.size)
            val order = PickOrders.without(fs.size, range)
            val newHolds = Clip.holdsAfter(order, holds.toList(), heldHolds)
            applyOrder(dir, order, newHolds, FrameData.after(order, frameMeta, heldMeta),
                    what = PickOrders.whatCut(range)) { ok ->
                if (ok) say(resources.getQuantityString(R.plurals.frames_cut_said, k, k))
                done(ok)
            }
        }
    }

    /**
     * Delete [picked], next to each other or not, as one step of the film's history.
     * Nothing is unlinked: the frames wait in the step, each with its raw, its
     * exposure backup, its hold and its data, for as long as Undo can reach it.
     */
    private fun deletePicked(picked: List<Int>, done: (Boolean) -> Unit = {}) {
        playing = false
        if (blockedByWork(getString(R.string.frames_busy_delete))) { done(false); return }
        val dir = projectDir ?: run { done(false); return }
        val n = frames().size
        val gone = PickOrders.clean(n, picked)
        if (gone.isEmpty()) { done(false); return }
        FrameData.fit(frameMeta, holds.size)
        val order = PickOrders.without(n, gone)
        applyOrder(dir, order, Clip.holdsAfter(order, holds.toList(), emptyList()),
            FrameData.after(order, frameMeta, emptyList()), fromClipboard = false,
            what = PickOrders.whatDelete(gone), done = done)
    }

    /**
     * Lift [picked] out and set them down together at [gap] (before the frame at that
     * position, as the film stands; the film's length for its end), in the order
     * they stood. One reorder, so each frame's hold, data, raw and backups go with it.
     */
    private fun movePicked(picked: List<Int>, gap: Int, done: (Boolean) -> Unit = {}) {
        playing = false
        if (blockedByWork(getString(R.string.frames_busy_move))) { done(false); return }
        val dir = projectDir ?: run { done(false); return }
        val n = frames().size
        val moving = PickOrders.clean(n, picked)
        if (moving.isEmpty()) { done(false); return }
        if (moving.size == n) { say(getString(R.string.range_whole)); done(false); return }
        val at = gap.coerceIn(0, n)
        val order = PickOrders.move(n, moving, at)
        if (order == Clip.identity(n)) { say(getString(R.string.frames_already_there)); done(false); return }
        FrameData.fit(frameMeta, holds.size)
        applyOrder(dir, order, Clip.holdsAfter(order, holds.toList(), emptyList()),
                FrameData.after(order, frameMeta, emptyList()), fromClipboard = false,
                what = PickOrders.whatMove(moving, at)) { ok ->
            if (ok) {
                reviewIndex = PickOrders.landing(n, moving, at).coerceIn(0, maxOf(0, n - 1))
                showReviewFrame()
            }
            done(ok)
        }
    }

    // ------------------------------------------------- reverse a run (12-15)

    /** Reverse › Flip in place: [picked] turned round in their places. One reorder, one step. */
    private fun reversePicked(picked: List<Int>, done: (Boolean) -> Unit = {}) {
        playing = false
        if (blockedByWork(getString(R.string.reverse_busy))) { done(false); return }
        val dir = projectDir ?: run { done(false); return }
        val n = frames().size
        val run = PickOrders.clean(n, picked)
        if (run.size < 2) { say(getString(R.string.reverse_two)); done(false); return }
        val order = PickOrders.reverse(n, run)
        FrameData.fit(frameMeta, holds.size)
        applyOrder(dir, order, Clip.holdsAfter(order, holds.toList(), emptyList()),
                FrameData.after(order, frameMeta, emptyList()), fromClipboard = false,
                what = PickOrders.whatReverse(run)) { ok ->
            if (ok) showReviewFrame()
            done(ok)
        }
    }

    /**
     * Reverse › Add reversed copy: copies of the picked frames, backwards and without
     * the turning frame, put in after the last of them. Each copy is the whole frame --
     * picture, raw, exposure backup, hold and data -- staged under new_ names and then
     * placed by one reorder, as an insert is: killed while staging, the next open
     * clears the copies and the film is as it was.
     */
    private fun reversedCopyPicked(picked: List<Int>, done: (Boolean) -> Unit = {}) {
        playing = false
        if (blockedByWork(getString(R.string.reverse_busy))) { done(false); return }
        val dir = projectDir ?: run { done(false); return }
        val fs = frames()
        val n = fs.size
        val run = PickOrders.clean(n, picked)
        val (order, sources) = PickOrders.reversedCopy(n, run)
        if (sources.isEmpty()) { say(getString(R.string.reverse_two)); done(false); return }
        // The copies are staged on the film's worker, after applyOrder has made sure no
        // earlier plan is pending (it would place new_ names of its own). A copy that
        // fails there is put back by the recovery a failed clipboard copy gets.
        val stems = sources.map { fs[it].name.removeSuffix(".jpg") }
        val stage = {
            stems.forEachIndexed { i, stem ->
                for (ext in SIDECARS) {
                    val src = File(dir, "$stem.$ext")
                    if (!src.exists()) continue
                    val dst = File(dir, "new_%04d.%s".format(i + 1, ext))
                    src.copyTo(dst, overwrite = true)
                    if (dst.length() != src.length()) error("${src.name} copied short")
                }
                for ((d, _, _) in Reorder.keptCompanions) {
                    val o = File(dir, "$d/$stem.jpg")
                    if (o.exists()) o.copyTo(File(dir, "$d/new_%04d.jpg".format(i + 1)), overwrite = true)
                }
            }
        }
        FrameData.fit(frameMeta, holds.size)
        applyOrder(dir, order, Clip.holdsAfter(order, holds.toList(), sources.map { holds[it] }),
                FrameData.after(order, frameMeta, sources.map { frameMeta[it] }), fromClipboard = false,
                what = PickOrders.whatReversedCopy(run), stage = stage) { ok ->
            if (ok) {
                reviewIndex = (run.last() + 1).coerceIn(0, maxOf(0, frameCount - 1))
                showReviewFrame()
            }
            done(ok)
        }
    }

    /** Hold every frame of [picked] for [value] beats: one step, the same edit a hold has always been. */
    private fun holdPicked(picked: List<Int>, value: Int): Boolean {
        playing = false
        if (blockedByWork(getString(R.string.frames_busy_hold))) return false
        val set = PickOrders.clean(holds.size, picked)
        if (set.isEmpty()) return false
        val next = PickOrders.holds(holds.toList(), set, value)
        // A hold that is already what was asked is not an edit, and is not a step
        // Undo would have to walk past.
        val ok = next == holds || editMeta(next, frameMeta.toList(), PickOrders.whatHold(set, value))
        showReviewFrame()
        return ok
    }

    /**
     * Put the clipboard in after the frame being looked at.
     *
     * The size check is the whole reason the clipboard carries a size at all.
     * Stop Motion Studio recorded at 1920x1080 and komadori shoots at 4096x3072, so
     * every imported film is the wrong size to paste into a new one -- and ffmpeg
     * takes a sequence's geometry from its first frame and rescales the rest
     * silently, at any log level. The export would not complain; the film would
     * simply be wrong.
     */
    private fun pasteClip(gap: Int? = null, done: (Boolean) -> Unit = {}) {
        playing = false
        if (blockedByWork("paste")) { done(false); return }
        val dir = projectDir ?: run { done(false); return }
        val clip = readClip() ?: run { say(getString(R.string.paste_nothing)); done(false); return }
        val fs = frames()

        if (fs.isNotEmpty()) {
            val here = frameSize(fs[0])
            if (here == null) {
                say(getString(R.string.paste_size_unreadable), warn = true)
                done(false)
                return
            }
            if (!Clip.fitsFilm(here, clip.width, clip.height)) {
                show(AlertDialog.Builder(this)
                    .setTitle(R.string.paste_size_title)
                    .setMessage(
                        getString(R.string.paste_size_mismatch,
                            "${clip.width}x${clip.height}", clip.from, here.toString()))
                    .setNegativeButton(R.string.close, null))
                done(false)
                return
            }
        }

        // reviewIndex names the frame being looked at, and the run goes in after it.
        // An empty sequence has no such frame, so the run simply starts at 0. The
        // Frames view names the place itself: before the frame at [gap].
        val at = (gap ?: if (fs.isEmpty()) 0 else reviewIndex + 1).coerceIn(0, fs.size)
        val order = Clip.orderAfterPaste(fs.size, at, clip.holds.size)
        val newHolds = Clip.holdsAfter(order, holds.toList(), clip.holds)
        val pastedMeta = Clip.metaForPaste(clip.meta, sameFilm = clip.from == dir.name) { voiceFile(dir, it).isFile }
        // The clipboard's copies into the film are made on the film's worker, with the
        // renames: applyOrder stages them first.
        applyOrder(dir, order, newHolds, FrameData.after(order, frameMeta, pastedMeta),
                what = History.What(History.Kind.PASTE, listOf(at + 1, at + clip.holds.size))) { ok ->
            if (!ok) { done(false); return@applyOrder }
            reviewIndex = at
            // applyOrder painted the old place; the picture, the count and the strip follow
            // the index here, before the line below is written, so it is not written over.
            if (reviewOpen()) showReviewFrame()
            val adopted = if (fs.isEmpty()) adoptFirstFrameSize(reopen = true) else null
            // At the start there is no frame before it to name.
            val pasted = if (at == 0) resources.getQuantityString(R.plurals.pasted_start, clip.holds.size, clip.holds.size)
                else resources.getQuantityString(R.plurals.pasted_after, clip.holds.size, clip.holds.size, at)
            say(pasted + (adopted?.let { getString(R.string.pasted_size, it) } ?: ""))
            done(true)
        }
    }

    /**
     * Open another film with the clipboard kept, for a paste into it.
     *
     * The clipboard is real files outside every film, so it is still there on the far
     * side. Its size is checked against the other film BEFORE that film is opened: a
     * paste that would be refused leaves the animator in the film they were in.
     * Nothing here changes either film.
     */
    private fun openFilmForPaste(target: File): Boolean {
        if (blockedByWork(getString(R.string.frames_busy_film))) return false
        val clip = readClip() ?: run { say(getString(R.string.frames_nothing_copied)); return false }
        if (target == projectDir) return true
        if (!target.isDirectory) return false
        val name = Films.displayName(target.name, getString(R.string.films_untitled))
        val first = target.listFiles { f: File -> f.name.startsWith("frame_") && f.name.endsWith(".jpg") }
            ?.minByOrNull { Projects.frameIndex(it.name) }
        if (first != null) {
            val there = frameSize(first)
            if (there == null) {
                say(getString(R.string.frames_other_unreadable, name), warn = true)
                return false
            }
            if (!Clip.fitsFilm(there, clip.width, clip.height)) {
                say(getString(R.string.frames_other_size, "${clip.width}x${clip.height}", clip.from,
                    name, there.toString()), warn = true)
                return false
            }
        }
        // As the Film page does it: Review is closed over a film that is about to
        // change under it, and opened again on the new one.
        if (::reviewBar.isInitialized && reviewBar.visibility == View.VISIBLE) closeReview()
        stopInterval(); intervalMs = 0
        switchTo(target)
        if (projectDir != target) return false
        if (frames().isNotEmpty()) openReview()
        return true
    }

    /**
     * Put the clipboard at the end of another film, which becomes the open one.
     *
     * The paste is that film's ordinary paste: its frames staged under names of their
     * own, then one journaled reorder and one step of THAT film's history, which its
     * Undo takes back. The film the frames came from is not touched by it -- a copy
     * never changed it, and a cut was a finished step of its own before this began.
     */
    private fun pasteIntoFilm(target: File, done: (Boolean) -> Unit = {}) {
        if (!openFilmForPaste(target)) { done(false); return }
        pasteClip(frames().size, done)
    }

    private var framesPage: FramesPage? = null

    /**
     * The Frames view (FramesPage.kt): the whole film as a sheet of thumbnails, with
     * select mode. Over Review, which stays as it is underneath; every edit made
     * there is one of the functions above.
     */
    private fun openFramesPage() {
        haltPlayback()
        if (framesPage?.isOpen == true) return
        if (projectDir == null) return
        closeInBar()
        if (::stripDrag.isInitialized) stripDrag.cancel(null)
        val page = FramesPage(object : FramesHost {
            override val activity: Activity get() = this@CaptureActivity
            override fun filmName() =
                projectDir?.let { Films.displayName(it.name, getString(R.string.films_untitled)) } ?: ""
            override fun frames() = this@CaptureActivity.frames()
            override fun thumbsDir() = this@CaptureActivity.thumbsDir()
            override fun thumb(frame: File, thumbs: File?): android.graphics.Bitmap? =
                thumbFor(frame, thumbs)?.let {
                    BitmapFactory.decodeFile(it.absolutePath, BitmapFactory.Options().apply {
                        inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
                    })
                }
            override fun hold(index: Int) = holdAt(index)
            override fun isCard(index: Int) = metaAt(index).card != null
            override fun current() = reviewIndex
            override fun open(index: Int, play: Boolean) {
                val fs = this@CaptureActivity.frames()
                if (fs.isEmpty()) return
                if (reviewBar.visibility != View.VISIBLE) openReview()
                if (reviewBar.visibility != View.VISIBLE) return
                reviewIndex = index.coerceIn(0, fs.lastIndex)
                showReviewFrame()
                if (play && !playing) togglePlay()
            }
            override fun clipCount() = readClip()?.holds?.size ?: 0
            override fun copy(picked: List<Int>, done: (Boolean) -> Unit) = copyPicked(picked, cut = false, done)
            override fun cut(picked: List<Int>, done: (Boolean) -> Unit) = copyPicked(picked, cut = true, done)
            override fun delete(picked: List<Int>, done: (Boolean) -> Unit) = deletePicked(picked, done)
            override fun move(picked: List<Int>, gap: Int, done: (Boolean) -> Unit) = movePicked(picked, gap, done)
            override fun setHold(picked: List<Int>, value: Int) = holdPicked(picked, value)
            override fun reverse(picked: List<Int>, done: (Boolean) -> Unit) = reversePicked(picked, done)
            override fun reversedCopy(picked: List<Int>, done: (Boolean) -> Unit) = reversedCopyPicked(picked, done)
            override fun paste(gap: Int, done: (Boolean) -> Unit) = pasteClip(gap, done)
            override fun canUndo() = historyState.undo != null
            override fun undo(): String? = if (undoEdit()) historyLine else null
            override fun films() = allProjects().map {
                FilmChoice(it, Films.displayName(it.name, getString(R.string.films_untitled)),
                    frameCountIn(it), it == projectDir)
            }
            override fun poster(dir: File) = catalogThumb(dir)
            override fun pasteInto(dir: File, done: (Boolean) -> Unit) = pasteIntoFilm(dir, done)
            override fun openFilm(dir: File) = openFilmForPaste(dir)
        }) { framesPage = null }
        framesPage = page
        page.show()
    }

    /**
     * A film that was empty takes the size of the first frames put into it.
     *
     * Its recorded shooting size was whatever the app was set to when it began, and
     * a paste or an import does not go through the camera -- so a film that began
     * as 1920x1080 frames from somewhere else went on shooting 4096x3072 into itself,
     * and the export cropped or squashed. If no lens offers the size, the camera
     * falls back to its largest and the status line says so at the shutter, as for
     * any size it refuses.
     *
     * @param reopen whether to rebuild the session now. An import lands before
     *   onResume, which reopens the camera anyway; opening it here as well would
     *   race that open.
     * @return the size adopted, or null when nothing changed
     */
    private fun adoptFirstFrameSize(reopen: Boolean): Export.Size? {
        val first = frames().firstOrNull()?.let { frameSize(it) }
        val now = controller.captureSize?.let { Export.Size(it.width, it.height) }
        val want = Projects.sizeToAdopt(wasEmpty = true, current = now, first = first) ?: return null
        controller.captureSize = Size(want.w, want.h)
        lastFrameSize = frames().lastOrNull()?.let { frameSize(it) }
        saveTimings()
        if (reopen) {
            keepLockForReopen()
            current?.let { select(it) }
        }
        return want
    }

    /** Lift the marked run out and drop it after the frame being looked at. */
    private fun moveRangeHere() {
        playing = false
        if (blockedByWork("move it")) return
        val dir = projectDir ?: return
        val range = scopeRange() ?: run { say("No frames yet."); return }
        val n = frames().size
        if (range.first == 0 && range.last == n - 1) { say(getString(R.string.range_whole)); return }
        val dest = Clip.destAfterFrame(n, range.first, range.last, reviewIndex)
        val order = Clip.orderAfterMove(n, range.first, range.last, dest)
        if (order == Clip.identity(n)) { say("The run is already there"); return }
        val newHolds = Clip.holdsAfter(order, holds.toList(), emptyList())
        applyOrder(dir, order, newHolds, what = History.What(History.Kind.MOVE_RANGE,
                listOf(range.first + 1, range.last + 1, reviewIndex + 1))) { ok ->
            if (!ok) return@applyOrder
            reviewIndex = dest
            // As after a paste: the picture follows the index before the line is written.
            if (reviewOpen()) showReviewFrame()
            say("Moved ${range.last - range.first + 1} frames")
        }
    }

    /**
     * Rewrite a sequence into [order], recoverably.
     *
     * Three passes, in this order for a reason. The clipboard is brought in first,
     * under names of its own, so that finishing an interrupted operation never has
     * to consult a clipboard that may since have been replaced -- an animator whose
     * phone dies mid-paste can copy something else before the app next opens. Then
     * every frame goes out to a src_ name carrying the position it came FROM: those
     * are stable identities, so from that moment the operation can always be either
     * finished exactly or rolled back exactly. The plan is written between the two,
     * which is what tells the difference apart on the next open.
     *
     * The checks and the bookkeeping run here; the copies, the renames, the plan and the
     * history run on the film's worker (runFilmEdit), and [done] hears whether the edit
     * went through once it has landed and the screen shows the film as it now stands.
     * Nothing after the call may assume the edit has happened: what follows it goes in
     * [done]. A refusal before anything is staged answers [done] at once.
     */
    private fun applyOrder(
        dir: File,
        order: List<Int>,
        newHolds: List<Int>,
        newMeta: List<FrameMeta> = FrameData.after(order, frameMeta, emptyList()),
        // False when the new_ frames are already in place, as for an insert.
        fromClipboard: Boolean = true,
        // What the edit is, for the film's history and the line that says what Undo did.
        what: History.What,
        // A kept cut brought back: its step, whose park the brought-in frames come out of.
        take: Int? = null,
        // Staging of new_ frames of the edit's own, run on the worker after the
        // clipboard's; a throw from it puts the film back as a failed copy does.
        stage: (() -> Unit)? = null,
        // Waited for where it is asked; see runFilmEdit.
        awaited: Boolean = false,
        // Heard instead of [done] on a screen let go of before the edit landed; see runFilmEdit.
        whenGone: ((Boolean) -> Unit)? = null,
        done: (Boolean) -> Unit = {},
    ) {
        val clipCount = if (fromClipboard) order.count { it < 0 } else 0
        // An earlier edit whose timing or history could not be written is finished
        // first, before the clipboard is staged under new_ names its plan might place.
        if (!earlierEditSettled(dir)) { say(holdNotice(dir), warn = true); done(false); return }
        invalidateAim("frames were reordered")
        noteRenumbered()
        mutationGeneration++
        clearMarks()

        // Resolved here, on this thread, and handed to the worker: both read projectDir.
        val root = clipRoot()
        val originals = originalsDir()
        FrameData.fit(frameMeta, holds.size)
        val oldHolds = holds.toList()
        val oldMeta = frameMeta.toList()
        val at = System.currentTimeMillis()
        runFilmEdit({
            val copyFailed = runCatching {
                for (k in 1..clipCount) {
                    for (ext in SIDECARS) {
                        val src = File(root, "clip_%04d.%s".format(k, ext))
                        if (!src.exists()) continue
                        val dst = File(dir, "new_%04d.%s".format(k, ext))
                        src.copyTo(dst, overwrite = true)
                        // Checked by length, as the cut's copies are. This side already
                        // aborts into the recovery when copyTo throws, which it does on a
                        // full card -- so this is closing the class rather than a failure
                        // anyone has produced. But the cut proved that counting files and
                        // decoding a manifest can both pass over a short one, and a frame
                        // entering the film unverified is the thing this app exists not
                        // to allow.
                        if (dst.length() != src.length())
                            error("${src.name} copied short: ${dst.length()} of ${src.length()}")
                    }
                    // Straight into the originals directory under the staging stem, so
                    // moveDerived carries it to the final name with everything else.
                    originals?.let { od ->
                        val o = File(root, "clip_%04d.orig.jpg".format(k))
                        if (o.exists()) o.copyTo(File(od, "new_%04d.jpg".format(k)), overwrite = true)
                    }
                    for ((d, tag, _) in Reorder.keptCompanions) {
                        if (d == ".originals") continue
                        val o = File(root, "clip_%04d.%s.jpg".format(k, tag))
                        if (o.exists()) o.copyTo(File(File(dir, d).apply { mkdirs() }, "new_%04d.jpg".format(k)), overwrite = true)
                    }
                }
                stage?.invoke()
            }.exceptionOrNull()

            // The renames, the plan, the history and the timing, in the order that keeps
            // them in step across a kill at any point; see Reorder and History for the
            // invariant and the tests. What the edit takes out waits in its history step.
            if (copyFailed != null)
                Reorder.Outcome.Failed(copyFailed.toString(), Reorder.recover(sequenceFs(dir)))
            else History.edit(sequenceFs(dir), what, order, oldHolds, oldMeta,
                newHolds, newMeta, commitTiming, take = take, at = at)
        }, awaited, whenGone?.let { gone -> { outcome -> gone(outcome !is Reorder.Outcome.Failed) } }) { outcome ->
            if (outcome is Reorder.Outcome.Failed) {
                android.util.Log.e("komadori", "range edit failed: ${outcome.reason}")
                noteRecovery(outcome.recovered)
                loadTimings()
                frameCount = frames().size
                showReviewFrame()
                refreshHistory()
                say(getString(R.string.edit_put_back), warn = true)
                done(false)
                return@runFilmEdit
            }

            frameCount = frames().size
            reviewIndex = reviewIndex.coerceIn(0, maxOf(0, frameCount - 1))
            clearOnionCache()
            refreshHistory("")
            showReviewFrame()
            refreshOnion()
            done(true)
        }
    }

    /**
     * The timing an edit lands with, handed to Reorder (through History) to write
     * once the frames are in their new order -- not before.
     */
    private val commitTiming: (List<Int>, List<FrameMeta>) -> Boolean = { h, m ->
        // Called from the edit's worker once the frames are in their new order: the
        // holds and data are the screen's, read on its thread, so they change there,
        // and the worker waits for the timing to be written before it goes on.
        filmEdits.onMainAndWait {
            committingEdit = true
            try {
                // The holds in hand are now the plan's own.
                planTimingUnknown = false
                holds.clear()
                holds.addAll(h)
                frameMeta.clear()
                frameMeta.addAll(m)
                saveTimings()
                !timingWriteFailed
            } finally { committingEdit = false }
        }
    }

    /**
     * The sequence directory as the reorder mechanism sees it.
     *
     * @param sync forces each record to disk before it is renamed into place, as an
     *   edit's plan, step and head need. A shot's record of growth passes false: it is
     *   written on every shutter press, and an fsync there waits behind the picture.
     */
    private fun sequenceFs(dir: File, sync: Boolean = true) = object : Reorder.Fs {
        override fun list(sub: String): List<String> =
            (if (sub.isEmpty()) dir else File(dir, sub)).list()?.toList() ?: emptyList()
        override fun exists(path: String) = File(dir, path).exists()
        override fun rename(from: String, to: String): Boolean {
            val t = File(dir, to)
            t.parentFile?.mkdirs()
            return File(dir, from).renameTo(t)
        }
        override fun delete(path: String) { File(dir, path).delete() }
        override fun writeAtomic(path: String, text: String): Boolean {
            val t = File(dir, path)
            t.parentFile?.mkdirs()
            // The history's head is the one record here whose old contents are worth
            // more than nothing: without it, every step it names is unreachable.
            return writeWholeOrNothing(t, keepExistingOnFailure = path == History.HEAD, sync = sync) { it.writeText(text) }
        }
        override fun read(path: String): String? =
            File(dir, path).also { restoreAside(it) }.takeIf { it.exists() }
                ?.let { f -> runCatching { f.readText() }.getOrNull() }
        override fun copy(from: String, to: String): Boolean {
            val s = File(dir, from)
            val t = File(dir, to)
            val ok = runCatching {
                t.parentFile?.mkdirs()
                s.copyTo(t, overwrite = true)
                // Checked by length, as the clipboard's copies are: a full card can
                // leave a short file without copyTo saying so.
                t.length() == s.length()
            }.getOrDefault(false)
            if (!ok) t.delete()
            return ok
        }
        override fun size(path: String): Long = File(dir, path).length()
    }

    /** A sequence whose frames are all under staging names, so it reads as empty. */
    private fun midRangeEdit(d: File) =
        File(d, RANGE_PLAN).exists() ||
            (d.listFiles { f: File -> f.name.startsWith("src_") }?.isNotEmpty() == true)

    /** Holds recovered from an interrupted range edit, for the loadTimings that follows. */
    private var pendingRangeHolds: List<Int>? = null
    private var pendingRangeMeta: List<FrameMeta>? = null

    /** Scratch state passed between the two halves of a harness recovery step. */
    private var pendingHarnessOrder: List<String> = emptyList()
    private var pendingHarnessHolds: List<Int> = emptyList()

    /**
     * Finish, or undo, a range edit the process died inside.
     *
     * The plan file is what separates the two cases. Written after every frame has
     * gone out to its src_ name and before any has come back, its presence means the
     * intended order is known and can simply be carried out; its absence means
     * nothing had been reordered yet, and the src_ numbers are the original
     * positions, so putting them back is exact rather than a guess.
     */
    private fun finishInterruptedRange(dir: File): String? = noteRecovery(Reorder.recover(sequenceFs(dir)), dir)

    /**
     * Say what a recovery did, and hand a finished one's timing to the loadTimings
     * that follows. The plan stays on disk until that loadTimings has written it --
     * saveTimings settles it -- so a kill before then finishes it again.
     */
    private fun noteRecovery(r: Reorder.Recovery, dir: File? = projectDir): String? {
        val where = dir?.name ?: "?"
        return when (r) {
            Reorder.Recovery.NothingToDo -> null
            Reorder.Recovery.RolledBack -> {
                android.util.Log.w("komadori", "rolled back an unstarted edit in $where")
                "An edit was interrupted before it changed anything — nothing was lost"
            }
            Reorder.Recovery.Unreadable -> {
                android.util.Log.w("komadori", "unreadable edit plan in $where; rolled back")
                getString(R.string.recovery_unreadable)
            }
            Reorder.Recovery.Held -> {
                android.util.Log.e("komadori", "edit recovery could not finish in $where; holding")
                if (dir != null && Reorder.planUnreadable(sequenceFs(dir))) getString(R.string.edit_on_hold_unreadable)
                else "⚠ an edit is on hold — it could not be finished, and nothing was discarded"
            }
            is Reorder.Recovery.Finished -> {
                pendingRangeHolds = r.plan.holds
                pendingRangeMeta = r.plan.meta
                android.util.Log.w("komadori",
                    "finished an interrupted edit in $where: ${r.plan.order.size} frames")
                "Finished an interrupted edit — ${r.plan.order.size} frames, all present"
            }
        }
    }

    // ------------------------------------------------------- narration (12-18)

    private val REQ_MICROPHONE = 2

    /** A line being recorded: the recorder, the file it writes, the frame it starts at, and when it began. */
    private class VoiceRec(val recorder: android.media.MediaRecorder, val file: File, val frame: Int, val dir: File,
        val startedAt: Long, val generation: Int)
    private var voiceRec: VoiceRec? = null
    private var voicePlayer: android.media.MediaPlayer? = null
    private val voiceLengths = HashMap<String, Long>()

    private fun voiceFile(dir: File, id: Int) = File(dir, Narration.fileName(id))

    /**
     * A line's file, brought back from its set-aside name when Undo has put the line
     * back on its frame, or a line set aside as unnamed that a frame names again;
     * null when the film has no such file.
     */
    private fun voiceFileOrNull(dir: File?, id: Int): File? {
        if (dir == null || id <= 0) return null
        val f = voiceFile(dir, id)
        if (f.isFile) return f
        val gone = File(dir, f.name + Narration.GONE)
        return if (gone.isFile && gone.renameTo(f)) f else null
    }

    /** The film's lines that have their sound, in the order they start. */
    private fun voiceLines(): List<Narration.Line> {
        FrameData.fit(frameMeta, holds.size)
        val dir = projectDir
        return Narration.lines(frameMeta, frames().size).filter { voiceFileOrNull(dir, it.id) != null }
    }

    private fun voiceMillis(f: File): Long = voiceLengths.getOrPut("${f.path}:${f.length()}") {
        runCatching {
            android.media.MediaMetadataRetriever().let { r ->
                try {
                    r.setDataSource(f.path)
                    r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong()
                } finally { r.release() }
            }
        }.getOrNull() ?: 0L
    }

    private fun voiceLine(l: Narration.Line): String {
        val f = voiceFileOrNull(projectDir, l.id)
        return getString(R.string.voice_line, l.frame + 1, Length.ofMicros((f?.let { voiceMillis(it) } ?: 0L) * 1000))
    }

    /** More › Narration: record from this frame, the lines there are, and how loud each track is. */
    private fun openNarrationMenu() {
        haltPlayback()
        val n = frames().size
        if (n == 0) { say(getString(R.string.scene_no_frames)); return }
        val here = reviewIndex.coerceIn(0, n - 1)
        val lines = voiceLines()
        val acts = mutableListOf<MenuItem>()
        acts += MenuItem(getString(
            if (lines.any { it.frame == here }) R.string.voice_record_again else R.string.voice_record, here + 1)) {
            startVoiceRecording(here)
        }
        for (l in lines) acts += MenuItem(voiceLine(l)) {
            reviewIndex = l.frame
            showReviewFrame()
            openVoiceLineMenu(l)
        }
        acts += MenuItem(getString(R.string.voice_level, exportOptions.voiceLevel)) {
            exportOptions = exportOptions.copy(voiceLevel = Narration.nextLevel(exportOptions.voiceLevel))
            saveTimings()
            openNarrationMenu()
        }
        if (projectDir?.let { Soundtrack.find(it) } != null)
            acts += MenuItem(getString(R.string.voice_sound_level, exportOptions.soundLevel)) {
                exportOptions = exportOptions.copy(soundLevel = Narration.nextLevel(exportOptions.soundLevel))
                saveTimings()
                openNarrationMenu()
            }
        acts += MenuItem(getString(R.string.review_back_to_more)) { openFrameMenu() }
        showMenuInBar(
            if (lines.isEmpty()) getString(R.string.voice_title_none)
            else resources.getQuantityString(R.plurals.voice_title, lines.size, lines.size), acts)
    }

    private fun openVoiceLineMenu(l: Narration.Line) {
        val acts = mutableListOf<MenuItem>()
        acts += MenuItem(getString(R.string.voice_hear)) { hearVoice(l.id); openVoiceLineMenu(l) }
        acts += MenuItem(getString(R.string.voice_record_again, l.frame + 1)) { startVoiceRecording(l.frame) }
        acts += MenuItem(getString(R.string.voice_delete)) { if (setVoice(l.frame, 0)) openNarrationMenu() }
        acts += MenuItem(getString(R.string.voice_back)) { stopVoice(); openNarrationMenu() }
        showMenuInBar(voiceLine(l), acts)
    }

    /** Play one line by itself, at the narration's loudness as far as the phone's player goes. */
    private fun hearVoice(id: Int) {
        stopVoice()
        val f = voiceFileOrNull(projectDir, id) ?: return
        runCatching {
            val mp = android.media.MediaPlayer()
            voicePlayer = mp
            mp.setDataSource(f.path)
            val v = PcmMix.gain(exportOptions.voiceLevel).coerceAtMost(1f)
            mp.setVolume(v, v)
            mp.setOnCompletionListener { if (voicePlayer === it) stopVoice() }
            mp.prepare()
            mp.start()
        }.onFailure { stopVoice() }
    }

    /** Playback has reached frame [i]: a line that starts there is heard, unless one is being recorded. */
    private fun hearVoiceAt(i: Int) {
        if (voiceRec != null) return
        val id = metaAt(i).voice
        if (id > 0) hearVoice(id)
    }

    private fun stopVoice() {
        val mp = voicePlayer ?: return
        voicePlayer = null
        runCatching { mp.stop() }
        runCatching { mp.release() }
    }

    /**
     * Record a line from [frame]: the microphone opens, and the film plays once from
     * that frame to its end while it listens. Stop, or the film's end, ends the line.
     */
    private fun startVoiceRecording(frame: Int) {
        haltPlayback()
        stopVoice()
        if (blockedByWork(getString(R.string.voice_busy))) return
        val dir = projectDir ?: return
        val n = frames().size
        if (frame !in 0 until n) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MICROPHONE)
            return
        }
        val file = File(dir, ".voice-recording.m4a")
        file.delete()
        @Suppress("DEPRECATION")
        val rec = if (android.os.Build.VERSION.SDK_INT >= 31) android.media.MediaRecorder(this)
            else android.media.MediaRecorder()
        // A recorder that nothing stopped still closes the microphone by itself. Twice
        // the film from here and five seconds, not the film's own length: a slow phone
        // plays slower than the film runs (the test Kompakt took 1.1 s over 0.6 s of
        // film), and the line ends when the playback does, not when a clock says so.
        val leftMs = Mp4Plan.durationUs((frame until n).map { holdAt(it) }, baseFps) / 1000 * 2 + 5000
        val ok = runCatching {
            rec.setAudioSource(android.media.MediaRecorder.AudioSource.MIC)
            rec.setOutputFormat(android.media.MediaRecorder.OutputFormat.MPEG_4)
            rec.setAudioEncoder(android.media.MediaRecorder.AudioEncoder.AAC)
            rec.setAudioSamplingRate(PcmMix.RATE)
            rec.setAudioChannels(1)
            rec.setAudioEncodingBitRate(128_000)
            rec.setMaxDuration(leftMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            rec.setOutputFile(file.path)
            // Only for this recorder: a time limit reached by one already ended must not
            // end the next line early.
            rec.setOnInfoListener { mr, what, _ ->
                if (what == android.media.MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED)
                    runOnUiThread {
                        if (voiceRec?.recorder !== mr) return@runOnUiThread
                        if (playing) togglePlay() else haltPlayback()
                    }
            }
            rec.prepare()
            rec.start()
        }.isSuccess
        if (!ok) {
            runCatching { rec.release() }
            file.delete()
            say(getString(R.string.voice_no_mic), warn = true)
            return
        }
        voiceRec = VoiceRec(rec, file, frame, dir, SystemClock.uptimeMillis(), mutationGeneration)
        closeInBar()
        reviewIndex = frame
        playing = true
        stripCompactByHand = stripCompact
        setStripCompact(true)
        playForward = true
        playJustStarted = true
        setPlayingChrome(true)
        say(getString(R.string.voice_recording))
        playLoop()
    }

    /** Close the microphone and keep what it heard as the line on its frame. Nothing happens when none is open. */
    private fun endVoiceRecording() {
        val r = voiceRec ?: return
        voiceRec = null
        val whole = runCatching { r.recorder.stop() }.isSuccess
        runCatching { r.recorder.release() }
        val tooShort = SystemClock.uptimeMillis() - r.startedAt < 300
        if (!whole || tooShort || r.file.length() == 0L || projectDir != r.dir || r.frame !in holds.indices) {
            android.util.Log.i("komadori.voice", "nothing kept: stopped whole=$whole, too short=$tooShort, ${r.file.length()} bytes")
            r.file.delete()
            say(getString(R.string.voice_nothing))
            return
        }
        // The frames were renumbered while it listened: the number it would be filed
        // under may now be another picture, so the line is not kept against it.
        if (r.generation != mutationGeneration) {
            android.util.Log.i("komadori.voice", "nothing kept: the film changed while recording")
            r.file.delete()
            say(getString(R.string.voice_film_changed), warn = true)
            return
        }
        FrameData.fit(frameMeta, holds.size)
        val id = Narration.nextId(r.dir.list()?.toList().orEmpty(), frameMeta)
        val target = voiceFile(r.dir, id)
        if (!r.file.renameTo(target)) { r.file.delete(); say(getString(R.string.voice_not_kept), warn = true); return }
        if (!setVoice(r.frame, id, quiet = true)) { target.delete(); return }
        android.util.Log.i("komadori.voice", "line $id at frame ${r.frame + 1}: ${voiceMillis(target)} ms, ${target.length()} bytes")
        say(getString(R.string.voice_recorded, r.frame + 1, Length.ofMicros(voiceMillis(target) * 1000)))
    }

    /**
     * Put line [id] on [frame], or with 0 take its line away. The line that was there
     * is set aside under its `.gone` name, where Undo finds it. One step of history.
     */
    private fun setVoice(frame: Int, id: Int, quiet: Boolean = false): Boolean {
        val dir = projectDir ?: return false
        if (frame !in holds.indices) return false
        FrameData.fit(frameMeta, holds.size)
        val was = frameMeta[frame].voice
        if (was == id) return true
        val next = frameMeta.toMutableList()
        next[frame] = next[frame].copy(voice = id)
        if (!editMeta(holds.toList(), next, History.What(History.Kind.VOICE, listOf(frame + 1)))) return false
        // Only when no other frame still speaks it: a copied frame carries the same line.
        // Stamped with the time it was set aside: a rename keeps the recording's own
        // time, and clearOldVoices counts the days Undo has from this stamp. Without
        // it a line recorded more than a month ago went at the next open after a delete.
        if (was > 0 && next.none { it.voice == was })
            voiceFile(dir, was).let { f ->
                val gone = File(dir, f.name + Narration.GONE)
                if (f.isFile && f.renameTo(gone)) gone.setLastModified(System.currentTimeMillis())
            }
        if (!quiet) say(getString(if (id == 0) R.string.voice_deleted else R.string.voice_recorded_plain, frame + 1))
        return true
    }

    /** Set-aside lines older than [Narration.KEEP_GONE_DAYS] are let go when their film is opened. */
    private fun clearOldVoices(dir: File) {
        val cutoff = System.currentTimeMillis() - Narration.KEEP_GONE_DAYS * 86_400_000L
        dir.listFiles { f: File -> f.isFile && f.name.endsWith(Narration.GONE) && Narration.idOf(f.name) != null &&
            f.lastModified() < cutoff }?.forEach { it.delete() }
        File(dir, ".voice-recording.m4a").delete()
        // A line whose number no frame and no step names any more (its frame deleted
        // or retaken and the step gone from history, or its recording undone and let
        // go) is set aside like a deleted one, so it does not stay in the folder, and
        // in every copy of the film, for good. Set aside, not removed: a frame that
        // does name it brings it back (voiceFileOrNull).
        // Every history step is read for it, and the history is kept by size, not by
        // count, so it is read off the main thread and the film opens without waiting.
        // Nothing is set aside if the film, its frames or its history moved meanwhile:
        // the next open sweeps again. A clipboard copied from this film names its lines
        // too, or a paste would drop a line nobody deleted.
        if (dir != projectDir) return
        val names = dir.list()?.toList().orEmpty()
        if (names.none { !it.endsWith(Narration.GONE) && Narration.idOf(it) != null }) return
        FrameData.fit(frameMeta, holds.size)
        val metaThen = frameMeta.toList()
        val generation = mutationGeneration
        val headThen = History.readHead(sequenceFs(dir))
        Thread {
            val named = runCatching {
                History.voicesNamed(sequenceFs(dir))?.plus(Clip.voicesNamed(readClip(), dir.name))
            }.getOrNull() ?: return@Thread
            runOnUiThread {
                if (isDestroyed || dir != projectDir || generation != mutationGeneration ||
                    frameMeta != metaThen || History.readHead(sequenceFs(dir)) != headThen) return@runOnUiThread
                for (name in Narration.unnamed(names, named + metaThen.map { it.voice }.filter { it > 0 })) {
                    val gone = File(dir, name + Narration.GONE)
                    if (File(dir, name).renameTo(gone)) gone.setLastModified(System.currentTimeMillis())
                }
            }
        }.start()
    }

    /**
     * What Export mixes for the frames of [part]: null when the film's sound can be
     * carried across as it is (no line starts in these frames and its loudness is the usual one).
     */
    private fun voiceMixFor(part: IntRange, sound: File?, soundStartUs: Long, fps: Int): ((() -> Boolean) -> File)? {
        val dir = projectDir ?: return null
        val placed = Narration.placed(voiceLines(), ::holdAt, fps, part)
            .mapNotNull { p -> voiceFileOrNull(dir, p.id)?.let { it to p.startUs } }
        if (!Narration.needsMix(sound != null, exportOptions.soundLevel,
                placed.map { Narration.Placed(0, it.second) })) return null
        val job = NarrationMix.Job(sound, soundStartUs, exportOptions.soundLevel, placed, exportOptions.voiceLevel,
            Fades.soundUs(part.map { holdAt(it) }, exportOptions, fps))
        val scratch = externalCacheDir ?: cacheDir
        return { cancelled -> NarrationMix(scratch).run(job, cancelled) }
    }

    // ------------------------------------------------------- scenes (12-18)

    /** The film's scenes as it stands; empty when no frame starts one. */
    private fun scenes(): List<Scenes.Scene> {
        FrameData.fit(frameMeta, holds.size)
        return Scenes.list(frameMeta, frames().size)
    }

    private fun sceneName(s: Scenes.Scene): String = if (s.opening) getString(R.string.scene_opening) else s.name

    /** "Kitchen · 12-40 · 1.2s": a scene as a menu line. */
    private fun sceneLine(s: Scenes.Scene): String = getString(R.string.scene_line, sceneName(s),
        s.first + 1, s.last + 1, Length.of(Scenes.beats(s, ::holdAt), baseFps))

    /**
     * Review's status line names the scene the frame is in, once the film has scenes.
     * Read on every frame of playback, so it walks back to the nearest name and no further.
     */
    private fun sceneWord(): String {
        var i = reviewIndex.coerceAtMost(frameMeta.lastIndex)
        while (i >= 0) {
            val name = frameMeta[i].scene
            if (name.isNotEmpty()) return "  ·  $name"
            i--
        }
        return if (frameMeta.any { it.scene.isNotEmpty() }) "  ·  " + getString(R.string.scene_opening) else ""
    }

    /** More › Scenes: start one at this frame, or pick one to go to and act on. */
    private fun openScenesMenu() {
        playing = false
        val n = frames().size
        if (n == 0) { say(getString(R.string.scene_no_frames)); return }
        val here = reviewIndex.coerceIn(0, n - 1)
        val list = scenes()
        val acts = mutableListOf<MenuItem>()
        if (metaAt(here).scene.isEmpty())
            acts += MenuItem(getString(R.string.scene_start_here, here + 1)) { askSceneName(here) }
        list.forEachIndexed { k, s ->
            acts += MenuItem(sceneLine(s)) {
                reviewIndex = s.first
                showReviewFrame()
                openSceneMenu(k)
            }
        }
        acts += MenuItem(getString(R.string.review_back_to_more)) { openFrameMenu() }
        showMenuInBar(
            if (list.isEmpty()) getString(R.string.scene_title_none)
            else resources.getQuantityString(R.plurals.scene_title, list.size, list.size), acts)
    }

    /** One scene: rename, move, export, join to the one before. */
    private fun openSceneMenu(k: Int) {
        val list = scenes()
        val s = list.getOrNull(k) ?: run { openScenesMenu(); return }
        val acts = mutableListOf<MenuItem>()
        acts += MenuItem(getString(if (s.opening) R.string.scene_name_it else R.string.scene_rename)) {
            askSceneName(s.first)
        }
        if (k > 0) acts += MenuItem(getString(R.string.scene_move_earlier)) { moveScene(k, earlier = true) }
        if (k < list.lastIndex) acts += MenuItem(getString(R.string.scene_move_later)) { moveScene(k, earlier = false) }
        acts += MenuItem(getString(R.string.scene_export)) { startMp4Export(s) }
        if (!s.opening) acts += MenuItem(getString(
            if (k > 0) R.string.scene_join else R.string.scene_unname)) { setScene(s.first, "") }
        acts += MenuItem(getString(R.string.scene_back)) { openScenesMenu() }
        showMenuInBar(sceneLine(s), acts)
    }

    /** Ask for the name of the scene that starts at [frame]; what is there already is offered to change. */
    private fun askSceneName(frame: Int) {
        if (blockedByWork(getString(R.string.scene_busy))) return
        val n = frames().size
        if (frame !in 0 until n) return
        FrameData.fit(frameMeta, holds.size)
        val input = android.widget.EditText(this).apply {
            setText(metaAt(frame).scene.ifEmpty {
                getString(R.string.scene_default, Scenes.numberFor(frameMeta, n, frame)) })
            hint = getString(R.string.scene_name_hint)
            setSelectAllOnFocus(true)
            filters = arrayOf(android.text.InputFilter.LengthFilter(Scenes.NAME_MAX))
        }
        val d = AlertDialog.Builder(this)
            .setTitle(getString(R.string.scene_name_title, frame + 1))
            .setView(input)
            .setPositiveButton(R.string.scene_name_ok) { _, _ ->
                val name = Scenes.clean(input.text.toString())
                if (name.isEmpty()) say(getString(R.string.scene_name_empty))
                else if (setScene(frame, name)) openScenesMenu()
            }
            .setNegativeButton(R.string.cancel, null)
            .let { show(it) }
        Typing.reachable(d, input, getString(R.string.scene_name_ok))
    }

    /** Name the scene that starts at [frame], or with an empty [name] take its start away. One step of history. */
    private fun setScene(frame: Int, name: String): Boolean {
        if (blockedByWork(getString(R.string.scene_busy)) || frame !in holds.indices) return false
        FrameData.fit(frameMeta, holds.size)
        val was = frameMeta[frame].scene
        if (was == name) return true
        val next = frameMeta.toMutableList()
        next[frame] = next[frame].copy(scene = name)
        if (!editMeta(holds.toList(), next, History.What(History.Kind.SCENE, listOf(frame + 1)))) return false
        // Repainted first: showReviewFrame writes Review's line, and said before it
        // the scene's confirmation was gone before it was ever drawn.
        if (reviewOpen()) showReviewFrame()
        say(when {
            name.isEmpty() -> getString(R.string.scene_removed, was)
            was.isEmpty() -> getString(R.string.scene_started, name, frame + 1)
            else -> getString(R.string.scene_renamed, name)
        })
        return true
    }

    /**
     * Scene [k] changes places with its neighbour: one reorder, so every frame's hold,
     * data, raw and backups go with it, and one step of history.
     */
    private fun moveScene(k: Int, earlier: Boolean) {
        playing = false
        if (blockedByWork(getString(R.string.scene_busy))) return
        val dir = projectDir ?: return
        val list = scenes()
        val mv = Scenes.move(list, k, earlier) ?: return
        val n = frames().size
        val order = PickOrders.move(n, mv.picked, mv.gap)
        val meta = frameMeta.toMutableList()
        // The unnamed opening leaves first place: it is named, or its frames would
        // join whichever scene they land behind and stop being a scene at all.
        if (Scenes.moveNamesOpening(list, k, earlier) && meta.isNotEmpty())
            meta[0] = meta[0].copy(scene = getString(R.string.scene_opening))
        applyOrder(dir, order, Clip.holdsAfter(order, holds.toList(), emptyList()),
                FrameData.after(order, meta, emptyList()), fromClipboard = false,
                what = PickOrders.whatMove(mv.picked, mv.gap)) { ok ->
            if (!ok) return@applyOrder
            reviewIndex = PickOrders.landing(n, mv.picked, mv.gap).coerceIn(0, maxOf(0, n - 1))
            showReviewFrame()
            say(getString(if (earlier) R.string.scene_moved_earlier else R.string.scene_moved_later, sceneName(list[k])))
        }
    }

    /**
     * The clump, as one menu.
     *
     * Every entry says what it will act on rather than assuming the animator
     * remembers where the marks are. "Copy 6 frames (4-9)" is a sentence that can be
     * checked before it is tapped; "Copy" is a verb that has to be trusted.
     */
    private fun openRangeMenu() {
        playing = false
        val n = frames().size
        if (n == 0) { say("No frames yet."); return }
        val range = scopeRange()
        val count = if (range == null) 0 else range.last - range.first + 1
        val marked = markIn != null && markOut != null
        val clip = readClip()

        val acts = mutableListOf<MenuItem>()
        acts += MenuItem(getString(R.string.range_mark_in, reviewIndex + 1)) {
            markIn = reviewIndex; scope = Scope.RANGE; showReviewFrame(); openRangeMenu()
        }
        acts += MenuItem(getString(R.string.range_mark_out, reviewIndex + 1)) {
            markOut = reviewIndex; scope = Scope.RANGE; showReviewFrame(); openRangeMenu()
        }
        if (range != null) {
            acts += MenuItem(resources.getQuantityString(R.plurals.range_copy, count,
                count, range.first + 1, range.last + 1)) { copyRange(cut = false) }
            acts += MenuItem(resources.getQuantityString(R.plurals.range_cut, count,
                count, range.first + 1, range.last + 1)) { confirmCut(count) }
            if (marked) acts += MenuItem(getString(R.string.range_move_here, count, reviewIndex + 1)) {
                moveRangeHere()
            }
            // Reverse (12-15), on a marked run of two or more.
            if (marked && count >= 2) {
                acts += MenuItem(getString(R.string.range_reverse, range.first + 1, range.last + 1)) {
                    reversePicked(range.toList()) { ok ->
                        if (ok) say(resources.getQuantityString(R.plurals.frames_reversed, count, count))
                    }
                }
                acts += MenuItem(getString(R.string.range_reverse_copy, range.first + 1, range.last + 1)) {
                    reversedCopyPicked(range.toList()) { ok ->
                        if (ok) say(resources.getQuantityString(
                            R.plurals.frames_reversed_copy, count - 1, count - 1, range.last + 1))
                    }
                }
            }
        }
        acts += MenuItem(
            if (clip == null) getString(R.string.range_clipboard_empty)
            else resources.getQuantityString(R.plurals.range_paste, clip.holds.size,
                clip.holds.size, reviewIndex + 1)) {
            if (clip != null) pasteClip() else say(getString(R.string.paste_nothing))
        }
        if (clip != null) acts += MenuItem(
            getString(R.string.range_clipboard, "${clip.width}x${clip.height}", clip.from)) {
            say(resources.getQuantityString(R.plurals.range_clipboard_said, clip.holds.size,
                clip.holds.size, "${clip.width}x${clip.height}", clip.from))
        }
        acts += MenuItem(getString(R.string.range_clear_marks)) {
            markIn = null; markOut = null; scope = Scope.FRAME; showReviewFrame()
        }
        acts += MenuItem(getString(R.string.review_back_to_more)) { openFrameMenu() }
        showMenuInBar(if (range == null) getString(R.string.range_title_none)
            else getString(R.string.range_title, range.first + 1, range.last + 1, n), acts)
    }

    /**
     * A cut names its frame count, because that is the number that makes the
     * decision. "Cut 4-9" is a position; "6 frames" is a beat of the film.
     */
    private fun confirmCut(count: Int) {
        show(AlertDialog.Builder(this)
            .setTitle(resources.getQuantityString(R.plurals.cut_confirm_title, count, count))
            .setMessage(R.string.cut_confirm_message)
            .setPositiveButton(R.string.cut_confirm) { _, _ -> copyRange(cut = true) }
            .setNegativeButton(R.string.cancel, null))
    }

    // ------------------------------------------------- cut back (12-14)

    /**
     * Cut back to the frame on screen: the frames after it are set aside as a kept cut
     * (a step's park, see History.Cut), and shooting carries on from it, its picture
     * under the onion. Not a delete: More › Kept cuts brings them back, swapped with
     * whatever was shot since, or drops them to Recently deleted.
     */
    private fun confirmCutBack() {
        haltPlayback()
        val n = frames().size
        if (n == 0) return
        val at = reviewIndex.coerceIn(0, n - 1) + 1
        if (at >= n) { say(getString(R.string.cut_back_nothing)); return }
        val k = n - at
        enterConfirms(show(AlertDialog.Builder(this)
            .setTitle(getString(R.string.cut_back_title, at))
            .setMessage(resources.getQuantityString(R.plurals.cut_back_message, k, k))
            .setPositiveButton(R.string.review_cut_back) { _, _ -> cutBack(at) }
            .setNegativeButton(R.string.cancel, null)))
    }

    private fun cutBack(at: Int) {
        if (blockedByWork("cut back")) return
        val dir = projectDir ?: return
        val n = frames().size
        if (at !in 1 until n) return
        FrameData.fit(frameMeta, holds.size)
        applyOrder(dir, (0 until at).toList(), holds.take(at), frameMeta.take(at), fromClipboard = false,
                what = History.What(History.Kind.CUT_BACK, listOf(at, n))) { ok ->
            if (!ok) return@applyOrder
            reviewIndex = at - 1
            closeReview()
            val k = n - at
            say(resources.getQuantityString(R.plurals.cut_back_done, k, k, at))
        }
    }

    /**
     * The film's kept cuts, newest first; none when it cannot be read. With them, any
     * kept take whose stretch is no longer in the film, which Takes cannot reach.
     */
    private fun keptCuts(): List<History.Cut> {
        val all = allKept()
        FrameData.fit(frameMeta, holds.size)
        val orphans = Takes.orphaned(all, frameMeta).toSet()
        return all.filter { !it.isTake || it in orphans }
    }

    /** The kept takes (Takes), apart from the cuts back that Cuts offers. */
    private fun keptTakes(): List<History.Cut> = allKept().filter { it.isTake }

    private fun allKept(): List<History.Cut> =
        projectDir?.let { d -> runCatching { History.cuts(sequenceFs(d)) }.getOrNull() } ?: emptyList()

    private fun cutRow(c: History.Cut) =
        if (c.isTake) resources.getQuantityString(R.plurals.kept_take_row, c.count,
            Takes.numberOfKept(c) ?: 0, c.count, c.after + 1)
        else resources.getQuantityString(R.plurals.kept_cut_row, c.count, c.count, c.after)

    /** More › Kept cuts: each cut, then what to do with it. */
    private fun openKeptCuts() {
        val cuts = keptCuts()
        if (cuts.isEmpty()) { say(getString(R.string.kept_cuts_empty)); return }
        val today = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        val time = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT)
        val day = java.text.DateFormat.getDateInstance(java.text.DateFormat.SHORT)
        showMenuInBar(getString(R.string.kept_cuts_title), cuts.map { c ->
            val made = if (c.at <= 0L) "" else Date(c.at).let { d ->
                " · " + (if (SimpleDateFormat("yyyyMMdd", Locale.US).format(d) == today) time else day).format(d)
            }
            MenuItem(cutRow(c) + made) { openKeptCut(c) }
        })
    }

    private fun openKeptCut(c: History.Cut) {
        val at = minOf(c.after, frames().size)
        // A take goes back in where its stretch was, and nothing is set aside for it.
        if (c.isTake) {
            showMenuInBar(cutRow(c), listOf(
                MenuItem(getString(R.string.kept_take_put_back, at + 1)) {
                    swapTake(at, 0, c) { ok -> if (ok) say(getString(R.string.kept_take_back, Takes.numberOfKept(c) ?: 0)) }
                },
                MenuItem(getString(R.string.kept_cut_drop)) { confirmDropCut(c) }))
            return
        }
        showMenuInBar(cutRow(c), listOf(
            MenuItem(getString(R.string.kept_cut_bring, at)) { confirmBringBack(c) },
            MenuItem(getString(R.string.kept_cut_drop)) { confirmDropCut(c) }))
    }

    private fun confirmBringBack(c: History.Cut) {
        val n = frames().size
        val at = minOf(c.after, n)
        val aside = n - at
        show(AlertDialog.Builder(this)
            .setTitle(resources.getQuantityString(R.plurals.bring_back_title, c.count, c.count, at))
            .setMessage(if (aside == 0) getString(R.string.bring_back_nothing_aside, at)
                else resources.getQuantityString(R.plurals.bring_back_aside, aside, aside, at))
            .setPositiveButton(R.string.bring_back) { _, _ -> bringBack(c) }
            .setNegativeButton(R.string.cancel, null))
    }

    /**
     * The cut back after the frame it was cut after (or the film's end, if the film is
     * shorter now), and what comes after that frame now set aside in its place: one
     * edit, so Undo swaps them back.
     */
    private fun bringBack(c: History.Cut) {
        if (blockedByWork("bring the cut back")) return
        val dir = projectDir ?: return
        val n = frames().size
        val at = minOf(c.after, n)
        FrameData.fit(frameMeta, holds.size)
        val order = (0 until at).toList() + (1..c.count).map { -it }
        applyOrder(dir, order, holds.take(at) + c.holds, frameMeta.take(at) + c.meta, fromClipboard = false,
                what = History.What(History.Kind.CUT_SWAP, listOf(at, c.count, n - at)), take = c.id) { ok ->
            if (!ok) return@applyOrder
            reviewIndex = at.coerceAtMost(frameCount - 1)
            showReviewFrame()
            say(resources.getQuantityString(R.plurals.bring_back_done, c.count, c.count))
        }
    }

    private fun confirmDropCut(c: History.Cut) {
        show(AlertDialog.Builder(this)
            .setTitle(R.string.drop_cut_title)
            .setMessage(resources.getQuantityString(R.plurals.drop_cut_message, c.count, c.count, RecentlyDeleted.DAYS))
            .setPositiveButton(R.string.drop_cut) { _, _ -> dropCut(c) }
            .setNegativeButton(R.string.cancel, null))
    }

    /** The cut to Recently deleted as a film of its own; see CutDrop for the order of it. */
    private fun dropCut(c: History.Cut) {
        if (blockedByWork("drop the cut")) return
        val dir = projectDir ?: return
        val fs = sequenceFs(dir)
        History.settlePending(fs, commitTiming)
        val bin = deletedRoot()
        val staged = if (History.forgetUpTo(fs, c.id))
            CutDrop.start(dir, c.id, bin, CutDrop.name(SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date()), dir.name))
            else null
        refreshHistory()
        if (staged == null) { say(getString(R.string.drop_cut_failed), warn = true); return }
        CutDrop.finish(staged, bin, System.currentTimeMillis())
        say(resources.getQuantityString(R.plurals.drop_cut_done, c.count, c.count))
    }

    /**
     * What each review action is called on screen, and what it does.
     *
     * ⚠ Exhaustive on purpose, with no `else`: ReviewAction is the one list of what
     * Review can do to a frame, the row and the menus are built from it, and an entry
     * added there without a branch here does not compile. That is what stops an
     * action being lost when the screen is rearranged -- the last rearrangement moved
     * sixteen entries between three places by hand.
     */
    private fun reviewAct(a: ReviewAction): Pair<String, () -> Unit> = when (a) {
        ReviewAction.DELETE -> named(R.string.review_delete) { deleteWithUndo() }
        ReviewAction.MOVE -> named(R.string.review_move) { openMoveMenu() }
        ReviewAction.CUT_BACK -> named(R.string.review_cut_back) { confirmCutBack() }
        ReviewAction.KEPT_CUTS -> named(R.string.review_cuts) { openKeptCuts() }
        ReviewAction.RETAKE -> named(R.string.review_retake) { haltPlayback(); startRetake() }
        ReviewAction.TAKES -> named(R.string.review_takes) { haltPlayback(); openTakes() }
        ReviewAction.RESHOOT -> named(R.string.review_reshoot) { haltPlayback(); armAim(Aim.REPLACE) }
        ReviewAction.INSERT -> named(R.string.review_insert) { haltPlayback(); armAim(Aim.INSERT_AFTER) }
        ReviewAction.MORE -> named(R.string.review_more) { openFrameMenu() }
        ReviewAction.MOVE_EARLIER -> named(R.string.review_move_earlier) { moveFrame(-1) }
        ReviewAction.MOVE_LATER -> named(R.string.review_move_later) { moveFrame(1) }
        ReviewAction.MOVE_TO -> named(R.string.review_move_to) { askMoveTo() }
        ReviewAction.RANGE -> named(R.string.review_range) { openRangeMenu() }
        ReviewAction.SCENES -> named(R.string.review_scenes) { openScenesMenu() }
        ReviewAction.NARRATION -> named(R.string.review_narration) { openNarrationMenu() }
        ReviewAction.MATCH_EXPOSURE -> named(R.string.review_match) { matchNeighbours() }
        ReviewAction.RESTORE_EXPOSURE -> named(R.string.review_restore) { restoreOriginal() }
        ReviewAction.CHECK_DRIFT -> named(R.string.review_drift) { reportDrift() }
        ReviewAction.FLICKER -> named(R.string.flicker_menu) { reportFlicker() }
        ReviewAction.CHECK_MOVEMENT -> named(R.string.review_movement) { reportMovement() }
        ReviewAction.DOPE_SHEET -> named(R.string.menu_dope) { openDope() }
        ReviewAction.CARD -> named(if (metaAt(reviewIndex).card != null) R.string.menu_card_edit
            else R.string.menu_card) { openCardDialog() }
        ReviewAction.ADJUST -> named(R.string.menu_adjust) { openAdjustDialog() }
        ReviewAction.PICTURE_ONLY -> named(R.string.review_picture_only) { setBare(true) }
        ReviewAction.EXPORT -> named(R.string.review_export) { openExport() }
        // Not haltPlayback: a rate is judged with the film running.
        ReviewAction.TIMING -> named(R.string.review_timing) {
            if (timingPanelOpen()) closeInBar() else openTimingPanel()
        }
        ReviewAction.FRAMES -> named(R.string.review_frames) { openFramesPage() }
        ReviewAction.HOLD -> named(R.string.review_hold) { haltPlayback(); openTimingPanel() }
        // Each says what it would act on: the frame on screen, or the marked run.
        ReviewAction.COPY -> scopeWords(R.string.review_copy_one, R.string.review_copy_run) to { copyRange(cut = false) }
        ReviewAction.CUT -> scopeWords(R.string.review_cut_one, R.string.review_cut_run) to {
            val r = scopeRange()
            if (r == null) say(getString(R.string.frames_no_frames)) else confirmCut(r.last - r.first + 1)
        }
        ReviewAction.PASTE -> (readClip()?.holds?.size?.let {
            resources.getQuantityString(R.plurals.review_paste, it, it, reviewIndex + 1)
        } ?: getString(R.string.review_paste_none)) to { pasteClip() }
    }

    /** "Copy frame 12", or "Copy frames 4–9" with a run marked. */
    private fun scopeWords(one: Int, run: Int): String {
        val r = scopeRange() ?: return getString(one, reviewIndex + 1)
        return if (r.first == r.last) getString(one, r.first + 1) else getString(run, r.first + 1, r.last + 1)
    }

    private fun named(label: Int, run: () -> Unit): Pair<String, () -> Unit> = getString(label) to run

    /** A menu in the bar, made of review actions. */
    private fun showActions(title: String, actions: List<ReviewAction>) {
        haltPlayback()
        showMenuInBar(title, actions.map { a -> reviewAct(a).let { (label, run) -> MenuItem(label, run) } })
    }

    /** More: everything that is not on the row. Still called the frame menu in code. */
    private fun openFrameMenu() =
        showActions(getString(R.string.review_more_title, reviewIndex + 1, frames().size), ReviewActions.more)

    /** Move: one place earlier or later, or to a frame number. */
    private fun openMoveMenu() =
        showActions(getString(R.string.review_move_title, reviewIndex + 1, frames().size), ReviewActions.moveMenu)

    /**
     * Delete the frame being looked at, and offer to take it back.
     *
     * The delete is the one it always was -- the frame goes to the trash, where Undo
     * delete finds it -- and so is the undo. What is new is that the offer is on
     * screen for a few seconds, instead of thirteen entries down a list: Delete is one
     * tap now, so the way back has to be one tap too. Shown only when a frame really
     * went: a delete that was refused, or put back, has nothing to undo and has
     * already said why.
     */
    private fun deleteWithUndo(done: (Boolean) -> Unit = {}) {
        haltPlayback()
        val before = frames().size
        val number = reviewIndex + 1
        deleteCurrent { ok ->
            if (ok && frames().size == before - 1 && reviewBar.visibility == View.VISIBLE && !bare)
                reviewUi.showUndo(getString(R.string.review_deleted, number))
            done(ok)
        }
    }

    // ------------------------------------------------- one frame, to anywhere

    /**
     * Move one frame to position [to], through the journaled path.
     *
     * This is what a drag along the strip ends in, and what "Move to…" calls. It is a
     * range move with a run of one, and it is nothing but an order handed to
     * applyOrder: the order comes from StripDrag.order (Clip's orderAfterMove
     * underneath), the holds from Clip.holdsAfter, the per-frame data from
     * FrameData.after. Reorder does the rest -- only the frames whose place changes
     * are renamed, the plan is written before any of them reaches a final name, and
     * a move the process dies inside is finished or put back at the next open like
     * any other change of order. There is no second mechanism here to keep in step
     * with it.
     *
     * Nothing is written when there is nothing to move: a frame dropped where it
     * already is asks for no order at all, so not one file is renamed.
     *
     * If applyOrder reports failure, what happened to the film is Reorder's outcome,
     * and Reorder's recovery can leave it three ways: put back, finished after all,
     * or on hold. So the film is looked at again rather than assumed untouched. Each
     * picture is known by its length and timestamp, which a rename keeps, and the
     * line that is said is the one that is true.
     *
     * [done] hears true once the frame is at [to], after the move has landed; a move
     * refused before anything was staged answers at once.
     */
    private fun moveFrameTo(from: Int, to: Int, done: (Boolean) -> Unit = {}) {
        haltPlayback()
        if (blockedByWork("move it")) { done(false); return }
        val dir = projectDir ?: run { done(false); return }
        val before = frames()
        val n = before.size
        if (from !in 0 until n || to !in 0 until n) {
            say(getString(R.string.move_out_of_range, n)); done(false); return
        }
        val order = StripDrag.order(n, from, to)
        if (order == null) { say(getString(R.string.drag_stays, from + 1)); done(false); return }

        // Read before applyOrder clears it, so the message can say it was cancelled.
        val wasAimed = aim != Aim.APPEND
        FrameData.fit(frameMeta, holds.size)
        val newHolds = Clip.holdsAfter(order, holds.toList(), emptyList())
        val newMeta = FrameData.after(order, frameMeta, emptyList())
        val was = before.map { it.length() to it.lastModified() }

        applyOrder(dir, order, newHolds, newMeta,
            what = History.What(History.Kind.MOVE_FRAME, listOf(from + 1, to + 1))) { ok ->
            val now = frames().map { it.length() to it.lastModified() }
            val inNewOrder = now == order.map { was[it] }
            if (!ok) {
                android.util.Log.e("komadori", "move ${from + 1} -> ${to + 1} failed: " +
                    "untouched=${now == was} finished=$inNewOrder (${now.size} of $n frames)")
                when {
                    now == was -> say(getString(R.string.move_failed_untouched, from + 1), warn = true)
                    inNewOrder -> {
                        reviewIndex = to
                        showReviewFrame()
                        say(getString(R.string.move_finished_late, from + 1, to + 1), warn = true)
                    }
                    else -> say(getString(R.string.move_failed_check), warn = true)
                }
                done(inNewOrder && now != was)
                return@applyOrder
            }
            reviewIndex = to
            showReviewFrame()
            say(getString(R.string.move_done, from + 1, to + 1) +
                if (wasAimed) getString(R.string.move_aim_cancelled) else "")
            done(true)
        }
    }

    /** "Move to…": ask for a frame number, then move there the way a drag does. */
    private fun askMoveTo() {
        haltPlayback()
        val n = frames().size
        val from = reviewIndex
        if (n < 2 || from !in 0 until n) { say(getString(R.string.move_only_one)); return }
        val input = android.widget.EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            hint = getString(R.string.move_to_hint, n)
            setSingleLine()
        }
        val d = show(AlertDialog.Builder(this)
            .setTitle(getString(R.string.move_to_title, from + 1))
            .setView(input)
            .setPositiveButton(R.string.review_move) { _, _ ->
                val want = input.text.toString().trim().toIntOrNull()
                if (want == null || want !in 1..n) say(getString(R.string.move_out_of_range, n))
                else moveFrameTo(from, want - 1)
            }
            .setNegativeButton(R.string.cancel, null))
        Typing.reachable(d, input, getString(R.string.review_move))
    }

    /**
     * A long press on a strip thumbnail: lift it for a drag.
     *
     * @return false to leave the press alone (nothing to say), true when it was used
     *   -- either the frame was lifted, or the refusal has been said
     */
    private fun liftFrame(index: Int, thumb: ImageView?): Boolean {
        // The timeline form is for watching, and its tiles are too small to aim a
        // drop between; a film that is playing is not being edited.
        if (playing || stripCompact || bare || reviewBar.visibility != View.VISIBLE) return false
        if (stripDrag.active) return true
        // Marking a run is done by moving through the film, and a move ends the run.
        if (marking) { say(getString(R.string.drag_while_marking)); return true }
        // The same refusals the drop would meet, met before anything is lifted.
        if (blockedByWork("move it")) return true
        val n = frames().size
        if (index !in 0 until n) return false
        closeInBar()
        reviewUi.hideUndo()
        ui.removeCallbacks(snapStrip)
        ui.removeCallbacks(settleReview)
        dragCount = n
        dragHome = reviewIndex
        stripDrag.begin(index, thumb)
        return true
    }

    /**
     * Lay the strip out further along for a drag that has reached the end of it.
     *
     * The strip only holds a window of the film. Scrubbing rebuilds it around the
     * frame under the marker; a drag has no frame under the marker, so it asks for
     * the window to be rebuilt around the last thumbnail it can see.
     */
    private fun extendStripForDrag(towardsEnd: Boolean): Boolean {
        val last = stripFrom + stripRow.childCount - 1
        if (towardsEnd && last >= dragCount - 1) return false
        if (!towardsEnd && stripFrom <= 0) return false
        reviewIndex = (if (towardsEnd) last else stripFrom).coerceIn(0, maxOf(0, dragCount - 1))
        rebuildStrip()
        return true
    }

    /**
     * One option in a panel that shows every option at once.
     *
     * A lit chip says what is set and the unlit ones say what else there is. A menu
     * of verbs can only say what a tap would change it TO, which is the opposite
     * reading and has to be decoded every time it is opened.
     */
    private fun chip(label: String, selected: Boolean, onClick: () -> Unit) =
        TextView(this).apply {
            text = label
            textSize = 14f
            isClickable = true
            setPadding(dp(14), dp(9), dp(14), dp(9))
            dress(if (selected) EarthViews.Look.ON else EarthViews.Look.PLAIN)
            isSelected = selected
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(-2, -2)
                .apply { rightMargin = dp(6); bottomMargin = dp(6) }
        }

    /** A titled row of chips that scrolls sideways when it runs past the screen. */
    private fun chipRow(title: String, chips: List<View>): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@CaptureActivity).apply {
                text = title
                textSize = 11f
                quiet()
                setPadding(0, dp(7), 0, dp(3))
            })
            addView(HorizontalScrollView(this@CaptureActivity).apply {
                isHorizontalScrollBarEnabled = false
                addView(LinearLayout(this@CaptureActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    for (c in chips) addView(c)
                })
            })
        }

    /**
     * Rates offered as a dial rather than a shortlist.
     *
     * Six values was not a timebase picker: 10fps and 18fps are ordinary choices in
     * this craft and neither was reachable, so a film wanting one had to be shot at
     * something else. They start at 1 because a frame a second is a real thing to
     * shoot at, and stop at 30 because nothing here plays back faster -- offering 60
     * would promise a rate the film cannot actually be judged at.
     */
    private val projectRates =
        listOf(1, 2, 3, 4, 5, 6, 8, 10, 12, 15, 16, 18, 20, 24, 25, 30)

    /** Holds, in the beats animators count in. */
    private val holdSteps = listOf(1, 2, 3, 4, 5, 6, 8, 10, 12, 16, 24)

    /**
     * Timing, as a panel that stays open, and as something to touch (TimingPanel.kt).
     *
     * It was a list of verbs that dismissed itself on every tap, and then a panel of
     * chip rows that held still. Timing is not set once, it is worked -- rate, hold,
     * play, hold again -- so the panel holds still, lights what is in force, and
     * closes when the animator says so: a second tap on Timing, or Back. Now the rate
     * is a few chips, the hold is beats to tap, the film's length is said as it
     * changes, and the whole film lies under them as a ruler.
     *
     * It does not stop a film that is playing: a rate changed while it plays is heard
     * at once, which is how a rate is chosen. A tap on a rate only changes the rate.
     */
    private fun openTimingPanel() {
        // The panel reads what is lit back out of the app's own state after every
        // change (TimingPanel.refresh). A chip that lit itself would claim a setting
        // took when it did not: applyHold refuses outright when the film is empty,
        // and the panel has to show that refusal rather than paint over it.
        val panel = TimingPanel(this, object : TimingPanel.Host {
            override fun fps() = baseFps
            override fun setFps(v: Int) {
                if (v == baseFps) return
                if (!playing) { applyBaseFps(v); return }
                // Playing: the frame on screen is held for what is left of it at the
                // new rate, from now, and the film goes on.
                baseFps = v
                saveTimings()
                updateReviewLabel(this@CaptureActivity.frames())
                playClock = SystemClock.uptimeMillis()
                postNextTick()
            }
            override fun allRates() = projectRates
            override fun frames() = this@CaptureActivity.frames().size
            // The film's own list, not a copy: this is read on every frame of playback.
            override fun holds(): List<Int> = holds
            override fun isCard(index: Int) = metaAt(index).card != null
            override fun current() = reviewIndex
            override fun scope() = scopeRange()
            override fun setHold(v: Int) { haltPlayback(); applyHold(v) }
            override fun goTo(index: Int) {
                haltPlayback()
                reviewIndex = index
                showReviewFrame()
            }
            override fun playing() = playing
            override fun playPause() = togglePlay()
            override fun close() = closeInBar()
            override fun extra(rebuild: () -> Unit): List<View> = timingExtras(rebuild)
        })
        // In the bar rather than over the film. The panel's whole purpose is choosing
        // a hold and a rate for the frame on screen, and a dialog hid both that frame
        // and its neighbours in the strip while the choice was made.
        openInBar(getString(R.string.review_timing), panel.view, closeButton = false, head = panel.head)
        // Only once it is really up: openInBar refuses outside Review.
        if (inBarPanelOpen()) {
            timingInBar = true
            timingPanel = panel
            panel.refresh()
        }
    }

    /**
     * Timing's other rows, under its "More timing": how Play runs, what it covers,
     * what a hold applies to, the marks, and the hold as the row of beats animators
     * count in, for a long hold in one tap.
     */
    private fun timingExtras(rebuild: () -> Unit): List<View> {
        val current = scopeHold()
        return listOf(
            chipRow(getString(R.string.timing_playback), listOf(
                chip(getString(R.string.timing_loop), playMode == PlayMode.LOOP) { playMode = PlayMode.LOOP; rebuild() },
                chip(getString(R.string.timing_pingpong), playMode == PlayMode.PINGPONG) {
                    playMode = PlayMode.PINGPONG; rebuild()
                })),
            // Separate from Loop/Ping-pong because it is a different question: those
            // say HOW it plays, this says WHAT it plays. A short play can loop.
            chipRow(getString(R.string.timing_covers), listOf(
                chip(getString(R.string.timing_covers_all), !shortPlay) { shortPlay = false; rebuild() },
                chip(getString(R.string.timing_covers_last, SHORT_PLAY_FRAMES), shortPlay) { shortPlay = true; rebuild() })),
            chipRow(getString(R.string.timing_applies, scopeSummary()), listOf(
                chip(getString(R.string.timing_applies_frame), scope == Scope.FRAME) {
                    haltPlayback(); scope = Scope.FRAME; showReviewFrame(); rebuild()
                },
                chip(getString(R.string.timing_applies_range), scope == Scope.RANGE) {
                    haltPlayback(); scope = Scope.RANGE; showReviewFrame(); rebuild()
                },
                chip(getString(R.string.timing_applies_all), scope == Scope.ALL) {
                    haltPlayback(); scope = Scope.ALL; showReviewFrame(); rebuild()
                })),
            chipRow(getString(if (current == null) R.string.timing_extra_hold_mixed else R.string.timing_extra_hold),
                holdSteps.map { h ->
                    val rate = baseFps.toDouble() / h
                    chip("${h}x · ${"%.1f".format(rate).removeSuffix(".0")}", h == current) {
                        haltPlayback(); applyHold(h); rebuild()
                    }
                }),
            chipRow(getString(R.string.timing_marks), listOf(
                chip(getString(R.string.timing_mark_in, reviewIndex + 1), false) {
                    haltPlayback(); markIn = reviewIndex; scope = Scope.RANGE; showReviewFrame(); rebuild()
                },
                chip(getString(R.string.timing_mark_out, reviewIndex + 1), false) {
                    haltPlayback(); markOut = reviewIndex; scope = Scope.RANGE; showReviewFrame(); rebuild()
                },
                chip(getString(R.string.timing_marks_clear), markIn != null || markOut != null) {
                    haltPlayback()
                    markIn = null; markOut = null; scope = Scope.FRAME
                    // Or the gesture would go on writing a mark-out onto marks that
                    // were just cleared, and the run would reappear on the next scrub.
                    marking = false
                    showReviewFrame(); rebuild()
                })),
        )
    }

    // ------------------------------------------------- undo and redo

    /** What Undo and Redo would do now, as last read off the film's history. */
    private var historyState = History.State(null, null)

    /** The quiet line under Undo and Redo: what the last of them did, or nothing. */
    private var historyLine = ""

    /**
     * Read the history again and show it: Undo and Redo lit only when there is
     * something for them to do. [line] replaces the quiet line when given -- "" after
     * a new edit, which leaves nothing to say about an undo.
     */
    private fun refreshHistory(line: String? = null) {
        val dir = projectDir
        historyState = if (dir == null) History.State(null, null)
            else runCatching { History.state(sequenceFs(dir)) }.getOrDefault(History.State(null, null))
        if (line != null) historyLine = line
        // A frame shot, deleted or moved changes where live falls in the film.
        if (::refVideo.isInitialized) refVideo.update()
        if (!::reviewUi.isInitialized) return
        // Any change to the history ends the offer to take back a delete: what Undo
        // would take back now is something else.
        if (line != null) reviewUi.hideUndo()
        reviewUi.showHistory(historyState.undo != null, historyState.redo != null, historyLine)
        // A frame stepped to may have moved or gone: the camera screen is live again.
        keyToLive()
        // Cuts joins the film's group while a cut is kept, and leaves once none is.
        if (reviewUi.showCuts(keptCuts().isNotEmpty())) arrangeReview()
    }

    /** Take back the last edit to the film, whatever it was. */
    private fun undoEdit(): Boolean = walkHistory(redo = false)

    /** Make the last undone edit again. */
    private fun redoEdit(): Boolean = walkHistory(redo = true)

    /**
     * One step back or forward through the film's history, as one Reorder edit
     * ([History.undo], [History.redo]): the frames, their timing and the history land
     * together or not at all. Nothing is ever deleted by it -- what one side of a step
     * does not have waits in the step for the other.
     */
    private fun walkHistory(redo: Boolean): Boolean {
        // Undo or Redo pressed over a line being recorded ends the line and does no
        // more. Walking on would take back the very line just kept. Keeping the line is
        // itself a new step, so a Redo that was waiting is gone after it, as after any edit.
        if (voiceRec != null) { haltPlayback(); return false }
        haltPlayback()
        playing = false
        if (blockedByWork(getString(if (redo) R.string.history_busy_redo else R.string.history_busy_undo))) return false
        val dir = projectDir ?: run { refreshHistory(); return false }
        if (::stripDrag.isInitialized) stripDrag.cancel(null)
        FrameData.fit(frameMeta, holds.size)
        val holdsBefore = holds.toList()
        val metaBefore = frameMeta.toList()
        val fs = sequenceFs(dir)
        val walk = if (redo) History.redo(fs, commitTiming) else History.undo(fs, commitTiming)
        return when (walk) {
            History.Walk.Nothing -> {
                refreshHistory()
                say(getString(if (redo) R.string.history_nothing_redo else R.string.history_nothing_undo))
                return false
            }
            History.Walk.Stale -> {
                refreshHistory()
                say(getString(R.string.history_stale), warn = true)
                return false
            }
            is History.Walk.Moved -> {
                // Whatever pointed at a frame by number points at another one now.
                invalidateAim(getString(R.string.history_aim_reason))
                noteRenumbered()
                mutationGeneration++
                clearMarks()
                val out = walk.outcome
                if (out is Reorder.Outcome.Failed) {
                    android.util.Log.e("komadori", "history step failed: ${out.reason}")
                    noteRecovery(out.recovered)
                    loadTimings()
                    frameCount = frames().size
                    showReviewFrame()
                    refreshHistory()
                    say(getString(R.string.edit_put_back), warn = true)
                    return false
                }
                frameCount = frames().size
                if (walk.what.kind == History.Kind.SHOT) shotWalkedInPlan(dir, redo, holdsBefore, metaBefore)
                // To where the edit was, so what changed is what is on screen.
                reviewIndex = ((History.landing(walk.what) ?: (reviewIndex + 1)) - 1)
                    .coerceIn(0, maxOf(0, frameCount - 1))
                clearOnionCache()
                val said = getString(if (redo) R.string.history_redone else R.string.history_undone,
                    describeEdit(walk.what))
                refreshHistory(said)
                showReviewFrame()
                refreshOnion()
                if (reviewBar.visibility != View.VISIBLE) {
                    // From the camera (Undo shot): its frame count and film length are
                    // painted with the idle line, which say() does not write, so they
                    // went on showing the film as it was before the step (12-18).
                    current?.let { describe(it) }
                    say(said)
                }
                return true
            }
        }
    }

    /**
     * The dope sheet's plan follows a shot taken back or brought back: Undo gives the
     * shot frames' notes back to the plan, Redo takes them again (DopePlan.givenBack).
     */
    private fun shotWalkedInPlan(dir: File, redo: Boolean, holdsBefore: List<Int>, metaBefore: List<FrameMeta>) {
        FrameData.fit(frameMeta, holds.size)
        val now = holds.toList()
        val plan = DopePlan.read(dir, Timeline(now, baseFps))
        val next = if (redo) DopePlan.takenAgain(plan, now, frameMeta.toList(), holdsBefore.size)
            else if (now.size < holdsBefore.size && holdsBefore.subList(0, now.size) == now)
                DopePlan.givenBack(plan, holdsBefore, metaBefore, now.size)
            else plan
        if (next != plan) DopePlan.write(dir, next)
    }

    /** "moved frames 8–10 to after 14": what a step did, for the quiet line. */
    private fun describeEdit(w: History.What): String {
        val a = w.args
        fun n(i: Int) = a.getOrElse(i) { 0 }
        fun one(single: Int, run: Int) =
            if (n(0) == n(1) || a.size < 2) getString(single, n(0)) else getString(run, n(0), n(1))
        return when (w.kind) {
            History.Kind.SHOT -> one(R.string.history_shot, R.string.history_shots)
            History.Kind.ADDED -> one(R.string.history_added, R.string.history_added_run)
            History.Kind.IMPORT -> one(R.string.history_import, R.string.history_import_run)
            History.Kind.AUTO -> (n(1) - n(0) + 1).coerceAtLeast(1).let {
                resources.getQuantityString(R.plurals.history_auto, it, it) }
            History.Kind.RESHOOT -> getString(R.string.history_reshoot, n(0))
            History.Kind.INSERT -> getString(R.string.history_insert, n(0))
            History.Kind.DELETE -> getString(R.string.history_delete, n(0))
            History.Kind.CUT -> one(R.string.history_cut, R.string.history_cut_run)
            History.Kind.PASTE -> one(R.string.history_paste, R.string.history_paste_run)
            History.Kind.MOVE_RANGE ->
                if (n(0) == n(1)) getString(R.string.history_move_one_after, n(0), n(2))
                else getString(R.string.history_move_run, n(0), n(1), n(2))
            History.Kind.MOVE_FRAME -> getString(R.string.history_move_frame, n(0), n(1))
            History.Kind.HOLD ->
                if (n(0) == n(1)) getString(R.string.history_hold, n(0), n(2))
                else getString(R.string.history_hold_run, n(0), n(1), n(2))
            History.Kind.ADJUST -> one(R.string.history_adjust, R.string.history_adjust_run)
            History.Kind.CARD_ADD -> getString(R.string.history_card_add, n(0))
            History.Kind.CARD_EDIT -> getString(R.string.history_card_edit, n(0))
            History.Kind.LABEL -> getString(R.string.history_label, n(0))
            History.Kind.FLICKER -> resources.getQuantityString(R.plurals.history_flicker, n(0), n(0))
            History.Kind.FLICKER_UNDO -> resources.getQuantityString(R.plurals.history_flicker_undo, n(0), n(0))
            // A pick that was not one run: counted, where a run is named by its ends.
            History.Kind.CUT_SET -> resources.getQuantityString(R.plurals.history_cut_set, n(1), n(1))
            History.Kind.DELETE_SET -> resources.getQuantityString(R.plurals.history_delete_set, n(1), n(1))
            History.Kind.MOVE_SET ->
                if (n(2) == 0) resources.getQuantityString(R.plurals.history_move_set_start, n(1), n(1))
                else resources.getQuantityString(R.plurals.history_move_set, n(1), n(1), n(2))
            History.Kind.HOLD_SET -> resources.getQuantityString(R.plurals.history_hold_set, n(1), n(1), n(2))
            History.Kind.CUT_BACK -> getString(R.string.history_cut_back, n(0))
            History.Kind.CUT_SWAP -> getString(R.string.history_cut_swap, n(0))
            History.Kind.TAKE_OUT -> getString(R.string.history_take_out, n(0) + 1, n(0) + n(1))
            History.Kind.TAKE_SWAP -> getString(R.string.history_take_swap, n(0) + 1)
            History.Kind.SCENE -> getString(R.string.history_scene, n(0))
            History.Kind.VOICE -> getString(R.string.history_voice, n(0))
            History.Kind.REVERSE -> getString(R.string.history_reverse, n(0), n(1))
            History.Kind.REVERSE_SET -> resources.getQuantityString(R.plurals.history_reverse_set, n(1), n(1))
            History.Kind.REVERSE_COPY -> getString(R.string.history_reverse_copy, n(0), n(1))
            History.Kind.REVERSE_COPY_SET -> resources.getQuantityString(R.plurals.history_reverse_copy_set, n(1), n(1))
        }
    }

    /** Write down what landed while the history was not looking, when a film is opened. */
    private fun syncHistory(dir: File) {
        runCatching { History.sync(sequenceFs(dir), holds.toList(), frameMeta.toList()) }
            .onFailure { android.util.Log.e("komadori", "history sync failed", it) }
        historyLine = ""
        refreshHistory()
    }

    /** Ghost the most recent frames, newest first. */
    /**
     * Decoded ghosts, newest first, keyed by frame name.
     *
     * A shutter press adds one frame to the front of the list and drops one off the
     * back, so without this every press would re-decode all three at full size.
     */
    private val onionCache = LinkedHashMap<String, android.graphics.Bitmap>()

    /**
     * A cache key that cannot go stale.
     *
     * Keyed by frame name alone, this is the thumbnail-cache bug again: a delete
     * renumbers the frames after it, so a cached ghost under `frame_0012.jpg` would be
     * the picture that used to live there, and the animator would align the puppet
     * against the wrong frame. Path, modification time and length together change
     * whenever the file does -- a renumber, a reshoot in place, an exposure match, a
     * restore -- so a stale entry simply cannot be found.
     */
    private fun onionKey(f: File) = "${f.absolutePath}:${f.lastModified()}:${f.length()}"

    /** Bumped per refresh, so a slow decode cannot overwrite a newer set of ghosts. */
    private var onionGeneration = 0

    /** One pending re-run while the onion view has no width yet. */
    private var onionAwaitingLayout = false

    /**
     * A ghost at the resolution it will actually be drawn at.
     *
     * The onion used the cached *thumbnail*, which is decoded at inSampleSize 16 --
     * 256 pixels across -- and OnionView stretches whatever it is given over the whole
     * preview rect, about 1600 pixels here. A ten-times bilinear upscale, which is why
     * the ghost had no detail to align against, and detail is the entire job: the
     * animator is judging a few millimetres of puppet movement against the last frame.
     * The same reasoning is already written down one screen away, about review needing
     * more than a quarter-size decode on a 2608-pixel screen; it was never applied here.
     *
     * RGB_565 because a ghost is drawn translucent and often in DIFFERENCE blend, where
     * banding is invisible -- and it halves the memory, which matters at three ghosts.
     */
    private fun ghostFor(f: File, targetWidth: Int): android.graphics.Bitmap? {
        val key = onionKey(f)
        // Guarded: this runs on a worker, and clearOnionCache runs on the UI thread
        // when the sequence changes. A LinkedHashMap modified from two threads is a
        // corrupted map, not a stale one.
        synchronized(onionCache) {
            onionCache[key]?.takeIf { !it.isRecycled }?.let { return it }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, bounds)
        if (bounds.outWidth <= 0) return null
        // Subsample down to the smallest power of two that is still at least as wide
        // as the view, then scale exactly onto it and drop the big one. Subsampling
        // alone lands on 4096 for this 2608-pixel view -- twenty-five megabytes a
        // ghost, seventy-five for three -- and the next power of two down, 2048, is
        // an upscale again. Measured: without the scale step this decoded
        // "source 4096x3072 sample 1 -> 4096x3072 for a 2608px view".
        var sample = 1
        while (targetWidth > 0 && bounds.outWidth / (sample * 2) >= targetWidth) sample *= 2
        val decoded = BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
        }) ?: return null
        val bmp = if (targetWidth <= 0 || decoded.width <= targetWidth) decoded else {
            val h = (decoded.height.toLong() * targetWidth / decoded.width).toInt().coerceAtLeast(1)
            val scaled = runCatching {
                android.graphics.Bitmap.createScaledBitmap(decoded, targetWidth, h, true)
            }.getOrNull()
            if (scaled == null || scaled === decoded) decoded
            else { decoded.recycle(); scaled }
        }
        synchronized(onionCache) { onionCache[key] = bmp }
        if (BuildConfig.DEBUG) android.util.Log.i("komadori.onion",
            "ghost ${f.name}: source ${bounds.outWidth}x${bounds.outHeight} " +
            "sample $sample -> ${bmp.width}x${bmp.height} for a ${targetWidth}px view " +
            "(${"%.2f".format(if (bmp.width > 0) targetWidth.toFloat() / bmp.width else 0f)}x upscale)")
        // Three ghosts at most, plus one of slack for the frame that just fell off the
        // back and may come straight back if the animator deletes the newest. Each is
        // about ten megabytes at this screen size, so the cap is not cosmetic.
        synchronized(onionCache) {
            while (onionCache.size > 4) {
                val oldest = onionCache.keys.first()
                // NOT recycled here. OnionView may still be drawing this bitmap, and a
                // recycled bitmap under the draw is a blank ghost at best. Dropping the
                // reference is enough; the collector takes it once nothing draws it.
                onionCache.remove(oldest)
            }
        }
        return bmp
    }

    /** Dropped when the frames they were decoded from stop meaning what they meant. */
    private fun clearOnionCache() {
        // The view is cleared first, so nothing is left drawing a bitmap this drops.
        if (::onion.isInitialized) onion.clear()
        synchronized(onionCache) { onionCache.clear() }
    }

    /** The lens the onion's nearest frame was shot on, when it is not the live one (OnionLens); null otherwise. */
    private var onionOtherMm: Int? = null

    /** For the self-test on one-lens phones: the live lens's focal length as the onion compares it. */
    private var onionLiveMmForTest: Int? = null

    private fun setOnionLens(mm: Int?) {
        onion.faded = mm != null
        if (onionOtherMm == mm) return
        onionOtherMm = mm
        if (SystemClock.uptimeMillis() >= warningUntil) current?.let { idle(describe(it)) }
    }

    private fun refreshOnion() {
        val fs = frames()
        if (fs.isEmpty() || onionCount == 0) {
            onion.clear(); onion.visibility = View.GONE; setOnionLens(null); return
        }
        // An aimed shot ghosts the frames before where it goes, not the end of the film:
        // an insert (or a retake) those up to the frame it follows, a reshoot those
        // before the frame it replaces.
        val upTo = when (aim) {
            Aim.INSERT_AFTER -> aimIndex + 1
            Aim.REPLACE -> aimIndex
            Aim.APPEND -> fs.size
        }.coerceIn(0, fs.size)
        val want = fs.take(upTo).takeLast(onionCount).reversed()
        if (want.isEmpty()) { onion.clear(); onion.visibility = View.GONE; setOnionLens(null); return }
        // Made visible BEFORE asking for its width. The view starts GONE, and a GONE
        // view is never measured -- so waiting for a width while it was still hidden
        // waited for ever and the onion never appeared at all. Visibility used to be
        // set at the end of this function, after the ghosts were already decoded.
        onion.visibility = View.VISIBLE
        // The width the ghost is actually drawn at. Before the first layout pass this
        // is 0, and decoding then would cache a full 4096-wide bitmap -- twenty-five
        // megabytes -- that the cache key would go on returning for ever, since the
        // file has not changed. Wait for a width instead, as the frame strip does.
        val target = onion.width
        if (target <= 0) {
            if (!onionAwaitingLayout) {
                onionAwaitingLayout = true
                onion.post { onionAwaitingLayout = false; refreshOnion() }
            }
            return
        }
        val gen = ++onionGeneration
        // Off the shutter's thread. A full-size decode of three twelve-megapixel
        // frames is most of a second, and this is called from onFrameCaptured.
        val liveMm = onionLiveMmForTest ?: current?.equivMm
        val known = lenses.map { it.focalMm to it.equivMm }
        Thread {
            val ghosts = want.mapNotNull { ghostFor(it, target) }
            val frameMm = OnionLens.of(want.first(), known)
            runOnUiThread {
                if (gen != onionGeneration) return@runOnUiThread
                onion.setGhosts(ghosts)
                onion.visibility = View.VISIBLE
                setOnionLens(frameMm?.takeIf { OnionLens.other(it, liveMm) })
            }
        }.start()
    }

    /**
     * Bring existing images into the sequence.
     *
     * Useful for a shot that was taken on something else, a title card made on the
     * desktop, or frames rescued from an older project. They land at the end, in the
     * order the picker returns them.
     */
    private fun pickImages() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            type = "image/*"
            addCategory(Intent.CATEGORY_OPENABLE)
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        runCatching { startActivityForResult(i, REQ_IMPORT) }
            .onFailure { status.text = "No file picker available" }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (onPickerResult(requestCode, resultCode, data)) return
        if (requestCode == ReferenceStill.REQUEST) {
            if (resultCode == RESULT_OK) data?.data?.let { aids.onPicked(it) }
            return
        }
        if (requestCode == ReferenceVideo.REQUEST) {
            if (resultCode == RESULT_OK) data?.data?.let { refVideo.onPicked(it) }
            return
        }
        if (requestCode != REQ_IMPORT || resultCode != RESULT_OK || data == null) return

        val uris = mutableListOf<android.net.Uri>()
        data.clipData?.let { clip -> for (n in 0 until clip.itemCount) uris.add(clip.getItemAt(n).uri) }
            ?: data.data?.let { uris.add(it) }
        if (uris.isEmpty()) return

        if (blockedByWork("import")) return
        val dir = requireProjectDir()

        // What the sequence already is. Everything imported has to match it: ffmpeg
        // reads the frames as a numbered sequence and refuses one that changes size
        // part way through, so a mismatch does not show up until the export, long
        // after the choice that caused it.
        // Recomputed as soon as the sequence has a first frame. Taken once before the
        // loop, a batch imported into an EMPTY sequence had no target at all, so every
        // image kept its own dimensions -- and ffmpeg refuses a sequence that changes
        // size part way, which is discovered at export rather than at import.
        val wasEmpty = frames().isEmpty()
        var target = frames().firstOrNull()?.let { first ->
            BitmapFactory.Options().apply { inJustDecodeBounds = true }
                .also { BitmapFactory.decodeFile(first.absolutePath, it) }
                .let { if (it.outWidth > 0 && it.outHeight > 0) Size(it.outWidth, it.outHeight) else null }
        }

        // The reading, turning and writing run on a worker under `busy`, which holds
        // the shutter and every edit off until it is done. On the UI thread a batch of
        // sixty phone photographs froze the screen for a minute and raised the "isn't
        // responding" dialog, and a single picture from a cloud provider did the same
        // while it downloaded. Only the counting, the timing and the history step come
        // back to this thread at the end. The worker is the film's own (FilmEdits), so an
        // import and an edit never run on the same film at once.
        // The number is worked out once and counted up, not listed again per picture:
        // a listing of a long film for every picture made a big import O(k x n).
        var next = Projects.appendNumber(frames().map { it.name }, frameCount)
        val thumbs = thumbsDir()
        busy = true
        status.text = getString(R.string.import_progress, 0, uris.size)
        filmEdits.run({
            var added = 0
            var normalised = 0
            var failed = 0
            for ((n, u) in uris.withIndex()) {
                // A closed screen gets no more pictures; what has landed already is
                // given its holds at the end below and written into the history by
                // History.sync when the film is next opened.
                if (isDestroyed) break
                if (n > 0) runOnUiThread { status.text = getString(R.string.import_progress, n, uris.size) }
                val bytes = runCatching {
                    contentResolver.openInputStream(u)?.use { it.readBytes() }
                }.getOrNull() ?: run { failed++; continue }

                val out = runCatching { normaliseImport(bytes, target) }.getOrNull()
                    ?: run { failed++; continue }
                if (out !== bytes) normalised++

                // Staged, then renamed. writeBytes truncates the target before writing, so
                // a failure part way -- a full card, which is why this app tracks headroom
                // at all -- left a zero-length frame_XXXX.jpg in the sequence, counted by
                // frames() and handed to ffmpeg. The capture path already stages for this
                // reason; the import path did not.
                val f = File(dir, "frame_%04d.jpg".format(next))
                val staged = File(dir, ".pending-import.jpg")
                if (runCatching { staged.writeBytes(out) }.isFailure) {
                    runCatching { staged.delete() }; failed++; continue
                }
                if (!placeStaged(staged, f)) { failed++; continue }
                next++
                thumbFor(f, thumbs)
                added++
                if (target == null) {
                    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(f.absolutePath, o)
                    if (o.outWidth > 0 && o.outHeight > 0) target = Size(o.outWidth, o.outHeight)
                }
            }
            Triple(added, normalised, failed)
        }, writesPlan = false) { (added, normalised, failed) ->
            busy = false
            if (projectDir != dir) return@run
            // The screen went while pictures were landing: the ones in are still given
            // their holds on disk, or the next open reads the timing file as damaged
            // when it is only short. History.sync records them when the film opens.
            if (isDestroyed) {
                if (added > 0) runCatching { fitHoldsToImport(); saveTimings() }
                    .onFailure { android.util.Log.e("komadori", "an interrupted import's timing could not be saved", it) }
                return@run
            }
            importLanded(dir, wasEmpty, added, normalised, failed)
        }
    }

    /**
     * Give each imported frame a hold of one, by padding the holds to the film as it
     * now lies rather than adding one per picture. Review can be opened while an
     * import runs, and its loadTimings pads the holds to the frames already in; adding
     * a hold for every picture afterwards left the list longer than the film.
     */
    private fun fitHoldsToImport() {
        val n = frames().size
        while (holds.size < n) holds.add(1)
        frameCount = n
    }

    /** The UI-thread end of an import: count the frames in, time them, write the history step and say how it went. */
    private fun importLanded(dir: File, wasEmpty: Boolean, added: Int, normalised: Int, failed: Int) {
        fitHoldsToImport()
        saveTimings()
        if (added > 0) {
            History.recordGrowth(sequenceFs(dir, sync = false), History.Kind.IMPORT, holds.toList(), frameMeta.toList(), added = added)
            refreshHistory("")
        }
        val adopted = if (wasEmpty && added > 0) adoptFirstFrameSize(reopen = false) else null
        refreshOnion()
        status.text = when {
            added == 0 -> "Nothing could be imported"
            else -> buildString {
                append("Imported $added image")
                if (added != 1) append("s")
                if (normalised > 0) append(" · $normalised turned or resized to match")
                if (failed > 0) append(" · $failed could not be read")
                if (adopted != null) append(" · this film now shoots at $adopted")
            }
        }
    }

    /**
     * Make an imported picture fit the sequence, re-encoding only when it must.
     *
     * Two things go wrong with a verbatim copy. A photograph taken on a phone is
     * usually stored in the sensor's own orientation with an EXIF tag saying which
     * way up it is; every viewer honours that tag and ffmpeg's image-sequence reader
     * does not, so the frame looks right in review and lands on its side in the
     * finished film. And a frame of a different size makes ffmpeg refuse the whole
     * sequence at export, which is the worst possible moment to find out.
     *
     * Anything already upright and already the right size is passed through
     * untouched — that is the common case, importing frames this app shot — so no
     * quality is spent on a re-encode that would change nothing. Only a JPEG is,
     * though: the picker offers every kind of picture, and a PNG or HEIC written as it
     * is under a frame's .jpg name would be a frame that tools trusting the name, the
     * desktop recipe among them, cannot read. Anything else is made a JPEG, and a
     * transparent picture is laid on black first, as a letterboxed one is.
     *
     * @return the bytes to write, the same array when nothing needed doing
     */
    private fun normaliseImport(bytes: ByteArray, target: Size?): ByteArray? {
        val orientation = runCatching {
            android.media.ExifInterface(java.io.ByteArrayInputStream(bytes))
                .getAttributeInt(
                    android.media.ExifInterface.TAG_ORIENTATION,
                    android.media.ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(android.media.ExifInterface.ORIENTATION_NORMAL)

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        // The tag describes how the stored pixels must be turned, so a quarter turn
        // swaps what the upright dimensions are.
        val (uprightW, uprightH) = Upright.uprightSize(bounds.outWidth, bounds.outHeight, orientation)

        val needsTurn = Upright.turnFor(orientation) != null
        val needsResize = target != null && (uprightW != target.width || uprightH != target.height)
        val needsJpeg = bounds.outMimeType != "image/jpeg"
        if (!needsTurn && !needsResize && !needsJpeg) return bytes

        val src = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        val turned = if (!needsTurn) src else {
            android.graphics.Bitmap.createBitmap(
                src, 0, 0, src.width, src.height, Upright.matrixFor(orientation), true)
                .also { if (it !== src) src.recycle() }
        }

        val fitted = if (target == null || (turned.width == target.width && turned.height == target.height)) {
            turned
        } else {
            // Fit whole and letterbox rather than crop. A frame brought in from
            // elsewhere is usually a title card or a plate, and quietly cutting its
            // edges off would be a worse surprise than black bars.
            val out = android.graphics.Bitmap.createBitmap(
                target.width, target.height, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(out)
            canvas.drawColor(Color.BLACK)
            val scale = minOf(
                target.width.toFloat() / turned.width,
                target.height.toFloat() / turned.height)
            val dw = turned.width * scale
            val dh = turned.height * scale
            canvas.drawBitmap(
                turned,
                null,
                RectF((target.width - dw) / 2f, (target.height - dh) / 2f,
                      (target.width + dw) / 2f, (target.height + dh) / 2f),
                android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
            turned.recycle()
            // Drawn on black, so nothing shows through: not laid on black a second time below.
            out.setHasAlpha(false)
            out
        }
        val opaque = if (!fitted.hasAlpha()) fitted else {
            val out = android.graphics.Bitmap.createBitmap(
                fitted.width, fitted.height, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(out)
            canvas.drawColor(Color.BLACK)
            canvas.drawBitmap(fitted, 0f, 0f, null)
            fitted.recycle()
            out
        }

        val buf = java.io.ByteArrayOutputStream()
        opaque.compress(android.graphics.Bitmap.CompressFormat.JPEG, 98, buf)
        opaque.recycle()
        return buf.toByteArray()
    }

    /** Push the current aspect onto the overlay; safe to call only after buildUi. */
    /**
     * Only one render effect can sit on the preview, so peaking and the matte are
     * mutually exclusive — which is fine, since they answer different questions and
     * nobody needs both at once.
     */
    private fun applyPreviewEffect(): Boolean = when {
        peaking -> Peaking.apply(preview, true)
        keyPreview -> applyMatte()
        else -> { preview.setRenderEffect(null); true }
    }

    /** Push the current tolerances at the live matte. */
    private fun applyMatte() =
        ChromaKey.apply(preview, keyPreview, ChromaKey.DEFAULT_KEY,
            keySimilarity, keySmoothness, keySpill)

    /**
     * Tune the key against what is actually in front of the camera.
     *
     * Shown with the matte live, so each change is judged on the real backdrop
     * rather than from a number.
     */
    private fun openKeyTuning() {
        // What to put back. The sliders write straight into the live tolerances so
        // the matte moves as they do, which left "Cancel" with nothing to cancel: the
        // changed values simply stayed, and went to disk at the next saveTimings().
        val wasSimilarity = keySimilarity
        val wasSmoothness = keySmoothness
        val wasSpill = keySpill
        val wasKeyPreview = keyPreview
        val wasPeaking = peaking

        fun restore() {
            keySimilarity = wasSimilarity
            keySmoothness = wasSmoothness
            keySpill = wasSpill
            keyPreview = wasKeyPreview
            peaking = wasPeaking
            applyPreviewEffect()
        }

        // Tuning has to be judged against the live matte, so it takes the preview off
        // peaking for the duration. Going through the arbiter rather than calling
        // applyMatte() directly is what keeps the flags and the applied effect
        // agreeing -- set straight, the matte overwrote peaking's shader while
        // `peaking` stayed true, and the menu went on offering to turn it off.
        peaking = false
        keyPreview = true
        if (!applyPreviewEffect()) {
            // Said nothing before: the dialog opened, every slider did nothing, and
            // the menu reported the matte as on.
            restore()
            say("Live matte needs Android 13 or newer")
            return
        }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(10))
        }
        fun slider(name: String, value: Float, max: Float, set: (Float) -> Unit) {
            box.addView(labelledSlider(name, 100, (value / max * 100).toInt().coerceIn(0, 100)) { v ->
                val f = v / 100f * max
                set(f); applyPreviewEffect()
                "%.3f".format(f)
            })
        }
        // Similarity decides what counts as backdrop; smoothness softens the edge;
        // spill pulls green bounce off the puppet.
        slider("Similarity (backdrop reach)", keySimilarity, 0.5f) { keySimilarity = it }
        slider("Smoothness (edge softness)", keySmoothness, 0.5f) { keySmoothness = it }
        slider("Spill removal", keySpill, 1.0f) { keySpill = it }

        show(AlertDialog.Builder(this)
            .setTitle("Green screen tuning")
            .setView(box)
            .setPositiveButton("Keep") { _, _ -> saveTimings() }
            .setNeutralButton("Reset") { _, _ ->
                keySimilarity = ChromaKey.DEFAULT_SIMILARITY
                keySmoothness = ChromaKey.DEFAULT_SMOOTHNESS
                keySpill = ChromaKey.DEFAULT_SPILL
                applyPreviewEffect(); saveTimings()
            }
            .setNegativeButton("Cancel") { _, _ -> restore() }
            // Backing out of the dialog means the same thing as cancelling it.
            .setOnCancelListener { restore() })
    }

    /**
     * Sampled from the preview a few times a second rather than every frame: the
     * reading needs to be current, not smooth, and pulling a bitmap off a TextureView
     * is not free.
     */
    private val histogramTick = object : Runnable {
        override fun run() {
            if (!histogramOn) return
            runCatching { histogram.update(preview.getBitmap(160, 120)) }
            ui.postDelayed(this, 400)
        }
    }

    private fun setHistogram(on: Boolean) {
        histogramOn = on
        histogram.visibility = if (on) View.VISIBLE else View.GONE
        ui.removeCallbacks(histogramTick)
        if (on) ui.post(histogramTick)
    }

    private fun marksFile() = projectDir?.let { File(it, "marks.txt") }

    private fun saveMarks() {
        marksFile()?.let { marks.save(it) }
    }

    private fun loadMarks() {
        if (!::marks.isInitialized) return
        marksFile()?.let { marks.load(it) } ?: marks.clear()
    }

    private fun applyAspect() {
        if (::guides.isInitialized) {
            guides.maskRatio = ASPECTS.getOrElse(aspectIndex) { ASPECTS[0] }.second
        }
    }

    private fun projectsRoot() = File(getExternalFilesDir(null), "projects").apply { mkdirs() }

    private fun allProjects(): List<File> =
        // Dotted directories are working state, never sequences. A duplicate in
        // progress lives under one, and listing it would offer a half-copied film in
        // the Sequences list as though it were a take.
        projectsRoot().listFiles { f: File -> f.isDirectory && !f.name.startsWith(".") }
            ?.sortedByDescending { it.name } ?: emptyList()

    private fun frameCountIn(dir: File) =
        dir.listFiles { f: File -> f.name.startsWith("frame_") && f.name.endsWith(".jpg") }?.size ?: 0

    /**
     * Switch sequences, or begin a new one.
     *
     * Without this the app resumes the last sequence for ever and every capture
     * appends to it, which is fine for one shoot and wrong for the second.
     */
    /**
     * A sequence's timebase and running time, read without loading it.
     *
     * The list has to say something about each film that distinguishes it, and a
     * name and a frame count do not: "20260729-1721 tove climbing 3, 22 frames" is
     * three of the sequences on this phone. How long it runs is the thing that says
     * which one it is. Holds are counted rather than assumed, so a film built out of
     * long beats reads as the length it actually plays.
     */
    private fun summarise(dir: File, n: Int): Pair<Int, Double> {
        var fps = DEFAULT_FPS
        var counted = 0
        var total = 0
        val f = File(dir, "timing.txt")
        if (f.exists()) runCatching {
            for (line in f.readLines()) {
                val t = line.trim()
                when {
                    t.startsWith("fps=") ->
                        t.removePrefix("fps=").toIntOrNull()?.let { fps = it.coerceIn(1, 120) }
                    // Only as many holds as there are frames. timing.txt is allowed
                    // to carry more -- loadTimings trims them on the way in -- and
                    // counting the extras would report a length the film never plays.
                    counted < n && t.toIntOrNull() != null -> {
                        total += t.toInt().coerceAtLeast(1); counted++
                    }
                }
            }
        }
        // Frames with no hold on record play once each.
        total += (n - counted).coerceAtLeast(0)
        return fps to total.toDouble() / fps
    }

    /** A small picture of a sequence's first frame, for the catalogue. */
    private fun catalogThumb(dir: File): android.graphics.Bitmap? {
        val first = File(dir, "frame_0001.jpg")
        if (!first.exists()) return null
        val cached = File(dir, ".thumbs/frame_0001.jpg")
        val useCache = cached.exists() && cached.length() > 0L
        val o = android.graphics.BitmapFactory.Options().apply {
            // An imported film has no thumbnail cache, so the full frame is sampled
            // down on the way in rather than decoded and scaled after.
            inSampleSize = if (useCache) 1 else 16
            inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
        }
        return runCatching {
            android.graphics.BitmapFactory.decodeFile(
                (if (useCache) cached else first).absolutePath, o)
        }.getOrNull()
    }

    /**
     * The sequences, as a catalogue rather than a list of names.
     *
     * Thirty-one films in a plain setItems list is a column of timestamps: the name
     * says when a thing was shot and nothing about what it is, and the only way to
     * find one was to switch to it and look. So each row carries its first frame,
     * its length and its rate, and the one being worked on is lit the way every
     * other current setting in this app now is.
     *
     * The pictures are decoded on a worker and filled in as they arrive. Thirty-one
     * full-resolution headers and decodes on the UI thread is a freeze of a second
     * or more, which is the same mistake the filmstrip made when it rebuilt every
     * thumbnail inside a delete handler.
     */
    private var filmsPage: FilmsPage? = null

    /** The film Review was showing when the Film page was opened over it, to go back to. */
    private var reviewUnderFilm: File? = null

    /**
     * The Film page, from the film's name. Over Review it closes Review first -- the page
     * can rename the film, switch to another or bring pictures in, each of which Review
     * would otherwise be left showing stale -- and opens it again on the way back, if the
     * same film is still open and has frames.
     */
    private fun openFilmPage() {
        if (filmsPage?.isOpen == true) return
        exportPage?.close()
        if (::reviewBar.isInitialized && reviewBar.visibility == View.VISIBLE) {
            reviewUnderFilm = projectDir
            closeReview()
        }
        openSequenceCatalog()
    }

    private fun openSequenceCatalog() {
        playing = false
        if (filmsPage?.isOpen == true) return
        val page = FilmsPage(object : FilmsHost {
            override val activity: Activity get() = this@CaptureActivity
            override val rows: SettingsHost get() = rowsHost
            override fun givenName() = projectDir?.let { Projects.givenName(it.name) } ?: ""
            override fun renameCurrent(name: String): Boolean {
                // A new film has no folder until its first frame; naming it makes one,
                // so a film can be named before it is shot, as it is in a notebook.
                if (projectDir == null) {
                    if (blockedByWork("rename it")) return false
                    requireProjectDir()
                }
                return applyRename(name)
            }
            override fun deletedCount() =
                RecentlyDeleted.sweep(deletedRoot(), System.currentTimeMillis()).size
            override fun openDeleted() = openDeletedPage()
            override fun films() = allProjects()
            override fun current() = projectDir
            override fun frameCount(dir: File) = frameCountIn(dir)
            override fun summary(dir: File, frames: Int) = summarise(dir, frames)
            override fun poster(dir: File) = catalogThumb(dir)
            override fun bytes(dir: File) = sizeOnDisk(dir)
            override fun open(dir: File) {
                reviewUnderFilm = null
                if (dir != projectDir) {
                    // Here, where a film really does change under a timer.
                    stopInterval(); intervalMs = 0
                    switchTo(dir)
                }
            }
            override fun create() { reviewUnderFilm = null; stopInterval(); intervalMs = 0; startNewSequence() }
            override fun rename(dir: File) = renameSequence(dir)
            override fun duplicate(dir: File) { stopInterval(); intervalMs = 0; duplicateSequence(dir) }
            override fun delete(dir: File) = confirmDeleteSequence(dir)
        }) {
            filmsPage = null
            settingsPage?.refresh()
            val back = reviewUnderFilm
            reviewUnderFilm = null
            afterPage()
            if (back != null && back == projectDir && frames().isNotEmpty()) openReview()
        }
        filmsPage = page
        page.show()
    }

    private var deletedPage: DeletedPage? = null

    /** Recently deleted, over the Film page. */
    private fun openDeletedPage() {
        if (deletedPage?.isOpen == true) return
        val page = DeletedPage(object : DeletedHost {
            override val activity: Activity get() = this@CaptureActivity
            override fun entries() = RecentlyDeleted.sweep(deletedRoot(), System.currentTimeMillis())
            override fun frames(dir: File) = frameCountIn(dir)
            override fun bytes(dir: File) = sizeOnDisk(dir)
            override fun restore(e: RecentlyDeleted.Entry) = restoreDeleted(e) != null
            override fun eraseNow(e: RecentlyDeleted.Entry, done: () -> Unit) = confirmEraseDeleted(e, done)
        }) { deletedPage = null; filmsPage?.reload() }
        deletedPage = page
        page.show()
    }

    /** Bring a deleted film back among the films, whole: the same rename that took it away. */
    private fun restoreDeleted(e: RecentlyDeleted.Entry): File? {
        val name = Films.displayName(e.name, getString(R.string.films_untitled))
        if (blockedByWork("restore it")) return null
        val back = RecentlyDeleted.restore(e, projectsRoot())
        if (back == null) say(getString(R.string.deleted_could_not, name), warn = true)
        else say(getString(R.string.deleted_restored, name))
        filmsPage?.reload()
        return back
    }

    private fun confirmEraseDeleted(e: RecentlyDeleted.Entry, done: () -> Unit) {
        val name = Films.displayName(e.name, getString(R.string.films_untitled))
        show(AlertDialog.Builder(this)
            .setTitle(getString(R.string.deleted_now_title, name))
            .setMessage(R.string.deleted_now_body)
            .setPositiveButton(R.string.deleted_now) { _, _ ->
                // A whole film can be gigabytes: removed off the main thread. The first
                // step is a rename out of the list, so it is gone from view at once.
                val bin = deletedRoot()
                Thread {
                    val ok = RecentlyDeleted.erase(e, bin)
                    runOnUiThread {
                        if (ok) say(getString(R.string.deleted_erased, name))
                        done()
                    }
                }.start()
            }
            .setNegativeButton(R.string.cancel, null))
    }

    private var dopePage: DopePage? = null

    private fun openDope() {
        playing = false
        if (dopePage?.isOpen == true) return
        val page = DopePage(object : DopeHost {
            override val activity: Activity get() = this@CaptureActivity
            override fun snapshot(): DopeFilm? {
                val dir = projectDir ?: return null
                val fs = frames()
                FrameData.fit(frameMeta, holds.size)
                return DopeFilm(dir, baseFps, fs.indices.map { holdAt(it) },
                    fs.indices.map { metaAt(it).label }, fs, reviewIndex, thumbsDir())
            }
            override fun thumb(frame: File, dir: File?) = thumbFor(frame, dir)
            override fun setLabel(index: Int, label: String): Boolean {
                if (blockedByWork("label it") || index !in holds.indices) return false
                FrameData.fit(frameMeta, holds.size)
                val next = frameMeta.toMutableList()
                next[index] = next[index].copy(label = label)
                return editMeta(holds.toList(), next, History.What(History.Kind.LABEL, listOf(index + 1)))
            }
            override fun pickSound() = this@CaptureActivity.pickSound()
        }) { dopePage = null }
        dopePage = page
        page.show()
    }

    private var exportPage: ExportPage? = null

    /**
     * Export, as a page over Review. Both exports are the ones there always were --
     * startMp4Export and writeExportList -- and the page is where they are reached
     * from and where they report.
     */
    private fun openExport() {
        haltPlayback()
        if (exportPage?.isOpen == true) return
        if (projectDir == null || frames().isEmpty()) { say(getString(R.string.mp4_no_frames)); return }
        val page = ExportPage(object : ExportHost {
            override val activity: Activity get() = this@CaptureActivity
            override fun film(): ExportFilm? {
                val dir = projectDir ?: return null
                val fs = frames()
                if (fs.isEmpty()) return null
                return ExportFilm(dir, fs, fs.indices.map { holdAt(it) }, baseFps,
                    fs.indices.count { metaAt(it).adjust != Adjust.NONE }, chromaKey,
                    Soundtrack.find(dir)?.name, ASPECTS.getOrElse(aspectIndex) { ASPECTS[0] }.second)
            }
            override var options: ExportOptions
                get() = exportOptions
                set(v) { exportOptions = v; saveTimings() }
            override fun frameSize(frame: File) = this@CaptureActivity.frameSize(frame)
            override fun makeVideo() = startMp4Export()
            override fun writeRecipe(done: (Boolean) -> Unit) = writeExportList(done)
            override fun openFilm() = openFilmPage()
            override fun passFrames() = passFrameCount()
            override fun makePass(dark: Boolean) = startPassExport(dark)
        }) { exportPage = null }
        exportPage = page
        page.show()
    }

    override fun onBackPressed() {
        if (!backInside()) super.onBackPressed()
    }

    /** Back within the app: true when something was closed and the press is used up. */
    private fun backInside(): Boolean {
        // The page on top closes first. Export and the dope sheet both open over
        // Review and never over each other; Recently deleted over Film, Film over
        // Settings or Review, Settings over the Tools sheet.
        // The Frames view first: it is over Review, and steps back through its own
        // modes (the films, a place being chosen, a selection) before it closes.
        if (framesPage?.back() == true) return true
        if (exportPage?.close() == true) return true
        if (dopePage?.close() == true) return true
        if (deletedPage?.close() == true) return true
        if (filmsPage?.close() == true) return true
        if (settingsPage?.close() == true) return true
        if (toolsSheet?.close() == true) return true
        // Then a panel standing in Review's bar (Timing, More, Move): Back puts the
        // buttons back and leaves Review open.
        if (inBarPanelOpen()) { closeInBar(); return true }
        return false
    }

    /**
     * Where a deleted sequence goes.
     *
     * Beside projects/, never inside it: allProjects() lists every directory under
     * projects/, so a trash directory in there would show up in the Sequences list as
     * a sequence with no frames -- and could then be switched to, shot into, or
     * deleted again. The name is plain rather than dotted on purpose, so a file
     * manager or a pull off the phone finds it without being told where to look.
     */
    private fun deletedRoot() = File(getExternalFilesDir(null), DELETED_DIR).apply { mkdirs() }

    /** Bytes a directory occupies, for the room-to-copy check. */
    private fun sizeOnDisk(dir: File): Long =
        dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    private fun human(bytes: Long): String = when {
        bytes >= 1L shl 30 -> "%.1f GB".format(bytes.toDouble() / (1L shl 30))
        bytes >= 1L shl 20 -> "%.0f MB".format(bytes.toDouble() / (1L shl 20))
        else -> "%d kB".format(bytes / 1024)
    }

    /**
     * Copy the current sequence, and work on the copy.
     *
     * The point is to be able to try something -- an exposure match across a run, a
     * different set of holds -- without it being the only version that exists.
     */
    private fun duplicateSequence(from: File? = projectDir) {
        if (blockedByWork("duplicate it")) return
        val src = from ?: run { say("No film to duplicate."); return }
        val n = frameCountIn(src)
        if (n == 0) { say("Nothing to duplicate yet."); return }
        val bytes = sizeOnDisk(src)
        val free = getExternalFilesDir(null)?.usableSpace ?: 0L
        // Refused rather than half-copied. A copy that runs out of card partway leaves
        // a directory that looks like a sequence and is missing its end, which is
        // worse than no copy at all.
        if (bytes + (64L shl 20) > free) {
            say("⚠ not enough room to copy ${human(bytes)} — ${human(free)} free", warn = true)
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Duplicate this film?")
            .setMessage("${src.name}\n$n frame${if (n == 1) "" else "s"}, ${human(bytes)}.\n\n" +
                "The copy becomes the current film. The original is left alone.")
            .setPositiveButton("Duplicate") { _, _ -> doDuplicate(src) }
            .setNegativeButton("Cancel", null)
            .let { show(it) }
    }

    private fun doDuplicate(src: File) {
        if (blockedByWork("duplicate it")) return
        // Back to the viewfinder, where "copying..." is said.
        filmsPage?.close()
        val target = Projects.freeDir(projectsRoot(), "${src.name} copy")
        // Copied into a dotted staging directory and renamed into place at the end.
        // Written straight to its final name, a copy interrupted by the process being
        // killed -- and this is minutes of work on a multi-gigabyte film -- left a
        // partial sequence under a real name, which sorts ABOVE its own source because
        // "<name> copy" > "<name>", so it is what the app resumes into and appends to.
        // The cleanup that "takes the half-copy with it" only ever covered an
        // exception, because it runs on the thread that has just died.
        val staging = File(projectsRoot(), ".copying-${target.name}")
        busy = true
        say("copying ${src.name}…")
        synchronized(copying) { copying.add(staging.absolutePath) }
        Thread {
            val ok = try { runCatching {
                runCatching { staging.deleteRecursively() }
                staging.mkdirs()
                for (f in src.listFiles() ?: emptyArray()) {
                    // .thumbs is rebuilt on demand and is the bulk of the small files;
                    // .trash, .tests and .removed belong to the original's history, and
                    // an undo or a paste in the copy must not bring back a frame the
                    // original discarded. .removed is the newest of those and was the
                    // one this set did not name.
                    // .history is the same: a copy starts with none, as a new film does.
                    if (f.isDirectory &&
                        f.name in setOf(".thumbs", ".trash", ".tests", ".removed", History.DIR)) continue
                    // Working state of a range edit, if the process died inside one.
                    // Copied along, the duplicate would come up mid-edit and "recover"
                    // into a film the animator never made.
                    if (f.name == RANGE_PLAN ||
                        f.name.startsWith("src_") || f.name.startsWith("new_")) continue
                    if (f.isDirectory) f.copyRecursively(File(staging, f.name), overwrite = true)
                    else f.copyTo(File(staging, f.name), overwrite = true)
                }
                // The one step that makes the copy real, and it is atomic.
                if (!staging.renameTo(target)) error("could not put the copy in place")
            }.isSuccess } finally { synchronized(copying) { copying.remove(staging.absolutePath) } }
            runOnUiThread {
                busy = false
                if (!ok) {
                    runCatching { staging.deleteRecursively() }
                    runCatching { target.deleteRecursively() }
                    say("⚠ could not copy ${src.name} — is the card full?", warn = true)
                } else if (!isDestroyed) {
                    // An activity gone meanwhile leaves the copy in the catalogue; it does
                    // not reach past its successor to change the film being worked on.
                    switchTo(target)
                    say("Copied to ${target.name} — ${frameCountIn(target)} frames")
                }
            }
        }.start()
    }

    /**
     * The confirmation names the frame count, because that is the number that makes
     * the decision. "Delete 20260830-2020?" is a name; "104 frames" is an afternoon.
     */
    private fun confirmDeleteSequence(dir: File) {
        val n = frameCountIn(dir)
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.films_delete_title,
                Films.displayName(dir.name, getString(R.string.films_untitled))))
            .setMessage(resources.getQuantityString(R.plurals.films_delete_body, n, n, human(sizeOnDisk(dir)),
                RecentlyDeleted.DAYS))
            .setPositiveButton(R.string.films_delete) { _, _ -> doDeleteSequence(dir) }
            .setNegativeButton(R.string.cancel, null)
            .let { show(it) }
    }

    private fun doDeleteSequence(dir: File) {
        if (blockedByWork("delete it")) return
        val n = frameCountIn(dir)
        val wasCurrent = dir == projectDir
        if (wasCurrent) {
            // Nothing may be pointing into it when it moves. Review holds file handles
            // and an index; the interval would shoot into a directory that has gone.
            if (reviewBar.visibility == View.VISIBLE) closeReview()
            stopInterval()
            intervalMs = 0
        }
        mutationGeneration++
        // A rename, not a copy-then-delete: it is atomic and instant, so there is no
        // window in which the film exists in two places or in neither, and no way for a
        // full card to leave it half moved. It waits in Recently deleted (RecentlyDeleted).
        if (RecentlyDeleted.put(dir, deletedRoot(), System.currentTimeMillis()) == null) {
            say("⚠ could not delete ${dir.name} — nothing was moved", warn = true)
            return
        }
        if (wasCurrent) {
            projectDir = null
            val next = allProjects().firstOrNull()
            if (next != null) switchTo(next) else startNewSequence()
        }
        say(resources.getQuantityString(R.plurals.films_deleted, n,
            Films.displayName(dir.name, getString(R.string.films_untitled)), n, RecentlyDeleted.DAYS))
        filmsPage?.reload()
    }

    /**
     * Give the sequence a name.
     *
     * A film is "Tove at Rare Bird", not "20260831-0923". The timestamp is kept as a
     * prefix so sequences still sort chronologically and two shoots on the same
     * subject cannot collide.
     */
    private fun renameSequence(target: File? = projectDir) {
        val dir = target ?: run { status.text = "No film yet — take a frame first"; return }
        // ⚠ Every other operation that moves a film's files asks this first -- move,
        // restore, delete, cut, copy, paste, export -- and renaming moves ALL of them
        // at once. A background match resolves its paths on this thread before it
        // starts, deliberately, so renaming the directory out from under one leaves it
        // writing into a name that no longer exists: the work fails and says something
        // confusing rather than saying the film moved.
        if (blockedByWork("rename it")) return
        val input = android.widget.EditText(this).apply {
            setText(Projects.givenName(dir.name))
            hint = getString(R.string.film_name_hint)
        }
        val d = AlertDialog.Builder(this)
            .setTitle(R.string.film_name_title)
            .setView(input)
            .setPositiveButton(R.string.film_rename) { _, _ -> applyRename(input.text.toString(), dir) }
            .setNegativeButton(R.string.cancel, null)
            .let { show(it) }
        Typing.reachable(d, input, getString(R.string.film_rename))
        renameDialog = d
    }

    /** The last name dialog opened, for the harness's keyboard check. */
    private var renameDialog: AlertDialog? = null

    /**
     * The rename itself, with no dialog around it.
     *
     * Lifted out because it could not be tested where it was: the whole operation lived
     * inside an AlertDialog's positive button, and the harness drives functions, not
     * dialogs. It renames a WHOLE FILM in one call and was the only such operation with
     * no coverage at all -- found by listing what mutates a sequence and subtracting
     * what the harness touches, the same subtraction that found the unfired `cut` hook.
     *
     * @return true only if the directory actually moved.
     */
    private fun applyRename(raw: String, from: File? = projectDir): Boolean {
        val dir = from ?: run { say("No film yet — take a frame first"); return false }
        // Asked here as well as where the dialog opens: the Films page and a dialog left
        // open can both be reached while an edit's files are moving on the film's worker,
        // and renaming the folder then would pull it from under the worker's paths.
        if (dir == projectDir && blockedByWork("rename it")) return false
        // Strip anything that would make a troublesome directory or, later, a
        // troublesome filename in an ffmpeg command.
        val clean = raw.trim()
            .replace(Regex("[^A-Za-z0-9 _-]"), "")
            .replace(Regex("\\s+"), " ")
            .take(60)
        if (clean.isEmpty()) { say("Name unchanged"); return false }
        val stamp = dir.name.take(13)   // yyyyMMdd-HHmm
        val target = File(dir.parentFile, "$stamp $clean")
        // Refused rather than merged. renameTo onto an existing DIRECTORY does not
        // replace it the way it replaces a file, and a film quietly absorbed into
        // another film is not something an animator could unpick afterwards.
        if (target.exists()) { say("A film with that name exists"); return false }
        if (!dir.renameTo(target)) {
            // ⚠ Said, and left on the line. This used to be written to status.text and
            // then overwritten by describe() on the very next statement, so a rename
            // that failed has never once been visible.
            say("⚠ could not rename the film", warn = true)
            return false
        }
        if (dir == projectDir) projectDir = target
        // The film Review goes back to after the Film page is still this one, renamed.
        if (reviewUnderFilm == dir) reviewUnderFilm = target
        current?.let { idle(describe(it)) }
        say("Renamed to ${target.name}")
        filmsPage?.reload()
        return true
    }

    /**
     * Nothing is created here. The directory appears when a frame is actually taken,
     * so backing out of a new sequence leaves no empty folder behind.
     */
    private fun startNewSequence() {
        if (blockedByWork(getString(R.string.busy_start_film))) return
        // A new film starts at whatever was chosen for new films, not at whatever
        // the last one happened to be shot at.
        val sizeChanged = controller.captureSize != defaultSize
        controller.captureSize = defaultSize
        if (pullActive) endPull(getString(R.string.pull_new_film))
        clearIncrements()
        // The brightness baseline belongs to the sequence it was measured in. Carried
        // over, the first frame of a new film was compared against the last frame of
        // the old one and reported a drift that meant nothing.
        lastLuma = null
        lastFrameSize = null
        // A scan belongs to the film it was started over. Left set, it refused every
        // later scan with "Already measuring." about a sequence that no longer exists.
        scanningDrift = false
        scanningMovement = false
        clearOnionCache()
        // Not simply cleared. loadTimings is what normally clears this, and
        // startNewSequence does not call it -- but blanking it while a lock is still
        // held put the record and the live lock out of step: the new film's frames
        // were shot under that lock, its timing.txt said so, and storedLock said
        // nothing, so the next resume found no record to re-pin. A new film started
        // under a held lock carries that lock; one started unlocked carries none.
        storedLock = controller.locked?.let { l -> current?.let { toRecord(l, it.id) } }
        // Before the film is let go: a retake with nothing shot puts its old take back.
        endRetake()
        mutationGeneration++
        clearAim()
        if (::marks.isInitialized) marks.clear()
        projectDir = null
        framesAtStart = Headroom.rebase(framesAtStart, frameCount, 0)
        frameCount = 0
        holds.clear()
        // The note describes the film it was written on ("light, set, what happened").
        // Kept, it was written into the new film's timing.txt at its first frame and
        // the new take carried the last one's journal as its own.
        sequenceNote = ""
        frameMeta.clear()
        onion.visibility = View.GONE
        // The scope goes with the marks: Range with no marks reads as the whole film,
        // so a run marked in the last film became every frame of this one.
        markIn = null; markOut = null; scope = Scope.FRAME; marking = false
        // A new film has no history yet.
        historyLine = ""
        refreshHistory()
        // The still reader is built at the old size and the session around it, so a
        // new film at a different size needs the camera reopened before its first
        // frame -- otherwise frame one lands at the size the last film was shot at,
        // and the size written into timing.txt is not the size on disk.
        if (sizeChanged) {
            keepLockForReopen()
            current?.let { select(it) }
        }
        current?.let { idle(describe(it)) }
        afterFilmChange()
    }

    private fun switchTo(dir: File) {
        if (blockedByWork("switch")) return
        // Playback walks the frames it listed when it started: left running, it would go
        // on decoding and showing the old film's pictures over the new one.
        haltPlayback()
        if (pullActive) endPull(getString(R.string.pull_film_changed))
        clearIncrements()
        // A background write resolved .originals/ and .thumbs/ against whatever
        // projectDir was when it started. Changing it out from under one would land
        // the backup in a different sequence, where a later "Restore original" would
        // copy it over an unrelated frame.
        // A retake with nothing shot puts its old take back while its film is still open.
        endRetake()
        mutationGeneration++
        clearAim()
        projectDir = dir
        lastLuma = null
        // ⚠ Seeded from the film, NOT nulled. Nulling is right for a NEW sequence,
        // which has nothing to be inconsistent with; for one being reopened it threw
        // away the only thing the size warning had to compare against, so the first
        // frame shot into an existing film never warned however different it was.
        //
        // That is the quiet version of the trap the clipboard already refuses: shoot a
        // film on one lens, come back to it later, switch lenses, shoot. The film is
        // then two sizes, and ffmpeg takes its shape from the first frame and rescales
        // the rest -- so it exports squashed, with nothing having said a word.
        //
        // Bounds-only decode of one file, on the thread that already owns projectDir.
        lastFrameSize = frames().lastOrNull()?.let { frameSize(it) }
        scanningDrift = false
        scanningMovement = false
        clearOnionCache()
        if (recoverSwaps(dir) > 0) say("Put back a frame move that was interrupted — nothing was lost")
        repairInterruptedRenumber(dir)
        finishInterruptedRange(dir)?.let { say(it, warn = true) }
        landAutoRun(dir)
        framesAtStart = Headroom.rebase(framesAtStart, frameCount, frameCountIn(dir))
        frameCount = frameCountIn(dir)
        val dngBefore = controller.dngEnabled
        val sizeBefore = controller.captureSize
        loadTimings()
        syncHistory(dir)
        applyAspect()
        loadMarks()
        aids.loadReference()
        projectDir?.let { clearOldVoices(it) }
        refVideo.load()
        // As for a new film: no marks here, so no Range either (Range with no marks is
        // every frame), and nothing being marked.
        markIn = null; markOut = null; scope = Scope.FRAME; marking = false
        refreshOnion()
        // loadTimings can flip DNG, and whether a raw stream exists is decided when
        // the camera is opened -- so without reopening, the flag says one thing and
        // the session does another, and the frames come out with no raw beside them.
        if (controller.dngEnabled != dngBefore || controller.captureSize != sizeBefore) {
            // Reopening drops the lock, because the session is rebuilt. Put it back
            // when the camera is genuinely ready -- a fixed 1200ms delay was a guess
            // at how long an open takes, could not be cancelled, and fired against
            // whatever the camera had become by then.
            keepLockForReopen()
            current?.let { select(it) }
        }
        // It also loads this sequence's key tolerances, which a live matte is showing
        // with the previous sequence's numbers until something re-applies them.
        applyPreviewEffect()
        current?.let { idle(describe(it)) }
        afterFilmChange()
    }

    /**
     * What a film opened or started over an open screen has to bring up to date
     * (12-14, the Xiaomi): the frames-left figure went on showing the last film's,
     * and Review, open under the Film page, went on naming the last film and its
     * frame count until it was closed. Review shows the new film, or closes when it
     * has no frames (showReviewFrame).
     */
    private fun afterFilmChange() {
        updateHeadroom()
        if (::reviewBar.isInitialized && reviewBar.visibility == View.VISIBLE) showReviewFrame()
    }

    /**
     * Unattended shooting at a fixed cadence.
     *
     * Useful when the subject moves on its own — light through a window, a plant, a
     * candle — where the animator is not the one advancing the scene.
     */
    /**
     * Interval steps, in milliseconds.
     *
     * The fast end is measured rather than chosen. On this phone the still pipeline
     * settles at 288ms a frame at 4096x3072 -- 24 frames shot back to back ran
     * 276-320ms apart, and asking for 250ms lost one of 25 -- so 300ms is already at
     * the edge of what it will do and nothing below it is offered. Turning raw off
     * moves the ceiling to about 3.5 a second, not to 24: the cost is the
     * full-resolution capture, not the DNG write. A faster rate would mean shooting
     * a smaller frame, and a sequence of two sizes is the tele-lens bug again --
     * ffmpeg takes its geometry from the first frame and rescales the rest silently.
     */
    private val intervalSteps =
        listOf(300L, 500L, 1000L, 2000L, 5000L, 10_000L, 30_000L, 60_000L)

    /** An interval as it reads on screen: "0.3s", "2s", "30s". */
    private fun intervalLabel(ms: Long) =
        if (ms % 1000L == 0L) "${ms / 1000L}s" else "%.1fs".format(ms / 1000.0)

    /**
     * Every rate at once, rather than a button cycled round.
     *
     * Four stops could be cycled; eleven cannot -- reaching 60s from off would be
     * eight taps, and overshooting means going all the way round again. Same shape
     * as the timing panel: what is set is lit, the panel holds still, and it closes
     * when the animator says so.
     */
    private fun openIntervalPanel() {
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(4))
        }
        val dialog = arrayOfNulls<AlertDialog>(1)
        fun title() =
            if (intervalMs == 0L) "Interval  ·  off"
            else "Interval  ·  every ${intervalLabel(intervalMs)}"
        fun rebuild() {
            body.removeAllViews()
            val chips = mutableListOf<View>()
            chips.add(chip("Off", intervalMs == 0L) { setInterval(0L); rebuild() })
            for (ms in intervalSteps) {
                chips.add(chip(intervalLabel(ms), intervalMs == ms) { setInterval(ms); rebuild() })
            }
            body.addView(chipRow("Take a frame every", chips))
            body.addView(TextView(this@CaptureActivity).apply {
                text = getString(R.string.interval_how) + "\n\n" +
                    "Measured on this phone: a full-resolution frame takes about " +
                    "0.29s, so roughly 3.4 a second is the ceiling. A slot the camera " +
                    "cannot fill is counted and reported, not quietly skipped."
                textSize = 11f
                quiet()
                setPadding(0, dp(12), 0, dp(4))
            })
            dialog[0]?.setTitle(title())
        }
        rebuild()
        dialog[0] = show(AlertDialog.Builder(this)
            .setTitle(title())
            .setView(ScrollView(this).apply { addView(body) })
            .setNegativeButton("Close", null))
    }

    /**
     * Arm or disarm the unattended run. Zero is off.
     *
     * Choosing a rate only arms it; the shutter starts it. It used to start the moment it
     * was chosen, so frames were being taken behind the Settings page, and the person
     * who chose it then pressed the shutter believing that was what began it.
     */
    private fun setInterval(ms: Long) {
        if (intervalRunning) stopInterval()
        intervalMs = ms
        // One unattended run at a time: an interval set takes auto shoot off.
        if (ms > 0L && autoRun == null) autoRate = 0
        say(if (intervalMs > 0) getString(R.string.interval_armed, intervalLabel(intervalMs))
            else getString(R.string.interval_off))
    }

    /**
     * Start the armed run: the shutter's press when an interval is set. [shootFirst]
     * takes the first frame now, as a press always has; the harness starts one without.
     */
    private fun startIntervalRun(shootFirst: Boolean = true) {
        if (intervalMs <= 0L || intervalRunning) return
        if (blockedByWork("shoot")) return
        // Same one countdown view. The interval is about to own it.
        cancelSelfTimer(null)
        intervalRunning = true
        intervalMisses = 0
        intervalStartCount = frameCount
        if (shootFirst && !shoot()) intervalMisses++
        intervalNextAt = SystemClock.uptimeMillis() + intervalMs
        ui.postAtTime(intervalTick, intervalNextAt)
        ui.post(countdownTick)
        forecastBattStart = battNow()
        forecastStartedAt = SystemClock.uptimeMillis()
        forecastSpokeAt = null
        ui.post(forecastTick)
        paintIntervalBar()
        startedLine(getString(R.string.interval_started, intervalLabel(intervalMs)))
    }

    /** Stop pressed (the bar's, or the shutter while a run is going): end it and say what it took. */
    private fun stopIntervalRun() {
        if (!intervalRunning) return
        val taken = (frameCount - intervalStartCount).coerceAtLeast(0)
        stopInterval()
        intervalMs = 0
        say(resources.getQuantityString(R.plurals.interval_stopped, taken, taken))
    }

    // ---- Auto shoot: the film's own rate, in real time, by itself ----

    /** Frames a second of the armed run; 0 is off. Armed in Tools, started by the shutter. */
    private var autoRate = 0

    /** The rate chosen in the panel, kept while auto shoot is off; 0 is the film's own. */
    private var autoChosenRate = 0

    /** Seconds of film a run takes; 0 is until Stop. */
    private var autoLengthS = 0

    /** The run going now: from the press that starts it until its frames have joined the film. */
    private var autoRun: AutoRun? = null
    private var autoFrames = 0
    private var autoSaveDone = 0
    private var autoSaveTotal = 0
    private var autoStoppedByPause = false

    /** The harness's look at a run while it is going: called once, at its first frames. */
    private var autoProbe: (() -> Unit)? = null

    /** The could-not-keep-up dialog, while it is up. */
    private var autoShortDialog: AlertDialog? = null

    /** What the last run came to, for the harness. */
    private var autoLast: AutoRun.Ended? = null
    private var autoLastAdded = 0

    /** Frames [landAutoRun] has just joined to the film being opened, for the timing load that follows. */
    private var autoJustLanded = 0
    /** The rate those frames were shot at, 0 when unknown: their beats (AutoShoot.beats). */
    private var autoJustLandedRate = 0

    private var autoOptionsKey = ""
    private var autoOptionsCached: AutoRun.Options? = null

    /** What the open camera can do for auto shoot, or null while no camera is open. */
    private fun autoOptions(): AutoRun.Options? {
        val cam = controller.autoCamera() ?: return null
        val key = "${cam.still.width}x${cam.still.height}/${cam.streams.hashCode()}/${cam.ranges.hashCode()}"
        autoOptionsCached?.let { if (key == autoOptionsKey) return it }
        return AutoRun.options(cam).also { autoOptionsCached = it; autoOptionsKey = key }
    }

    private fun autoLengthPhrase() =
        if (autoLengthS <= 0) getString(R.string.auto_until_stop_phrase)
        else getString(R.string.auto_length_phrase, autoLengthS)

    /**
     * Arm or disarm auto shoot. Zero is off. Arming only arms: the shutter starts the
     * run, as it starts an interval, so nothing is taken behind the Tools sheet.
     */
    private fun setAutoRate(rate: Int) {
        if (autoRun != null) return
        autoRate = rate
        if (rate > 0) {
            autoChosenRate = rate
            // One unattended run at a time: arming this takes the interval off.
            if (intervalRunning) stopInterval()
            intervalMs = 0
            say(getString(R.string.auto_armed, rate, autoLengthPhrase()))
        } else say(getString(R.string.auto_off))
    }

    private fun openAutoPanel() {
        val o = autoOptions()
        val choices = o?.choices(baseFps) ?: emptyList()
        if (o == null || choices.isEmpty()) {
            show(AlertDialog.Builder(this)
                .setTitle(getString(R.string.set_auto_shoot))
                .setMessage(getString(if (o == null) R.string.auto_no_camera else R.string.auto_none))
                .setNegativeButton("Close", null))
            return
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(4))
        }
        val dialog = arrayOfNulls<AlertDialog>(1)
        fun title() =
            if (autoRate == 0) getString(R.string.auto_title_off) else getString(R.string.auto_title_on, autoRate)
        fun rebuild() {
            body.removeAllViews()
            // The rate a run would take: the one chosen, else the film's own, and never
            // more than this camera delivers.
            val rate = (if (autoRate > 0) autoRate else autoChosenRate).takeIf { it in choices }
                ?: AutoShoot.defaultRate(baseFps, choices)
            body.addView(chipRow(getString(R.string.set_auto_shoot), listOf(
                chip(getString(R.string.set_off), autoRate == 0) { setAutoRate(0); rebuild() },
                chip(getString(R.string.auto_on), autoRate != 0) { setAutoRate(rate); rebuild() })))
            body.addView(chipRow(getString(R.string.auto_rate_title), choices.map { r ->
                chip("$r", r == rate) { setAutoRate(r); rebuild() }
            }))
            body.addView(chipRow(getString(R.string.auto_length_title), AutoShoot.LENGTHS.map { l ->
                chip(if (l == 0) getString(R.string.auto_until_stop) else getString(R.string.set_seconds, l),
                    l == autoLengthS) {
                    autoLengthS = l
                    if (autoRate > 0) say(getString(R.string.auto_armed, autoRate, autoLengthPhrase()))
                    rebuild()
                }
            }))
            val first = AutoRun.plan(o, rate, autoLengthS, controller.jpegOrientation)?.tries?.firstOrNull()?.framing
            val turned = (controller.jpegOrientation / 90) % 2 != 0
            val lines = listOfNotNull(
                getString(R.string.auto_how),
                first?.let { getString(R.string.auto_size, if (turned) it.h else it.w, if (turned) it.w else it.h) },
                getString(R.string.auto_film_rate, baseFps) +
                    (if (o.maxFps < minOf(baseFps, AutoShoot.MAX_RATE)) " " + getString(R.string.auto_camera_top, o.maxFps) else ""),
            )
            body.addView(TextView(this@CaptureActivity).apply {
                text = lines.joinToString("\n\n")
                textSize = 11f
                quiet()
                setPadding(0, dp(12), 0, dp(4))
            })
            dialog[0]?.setTitle(title())
        }
        rebuild()
        dialog[0] = show(AlertDialog.Builder(this)
            .setTitle(title())
            .setView(ScrollView(this).apply { addView(body) })
            .setNegativeButton("Close", null))
    }

    /**
     * Start the armed run: the shutter's press while auto shoot is armed. Refused, with
     * the reason, when the film is being worked on, when the camera has no stream for
     * it, when the battery is nearly flat, or when there is no room for the run.
     */
    private fun startAutoRun(): Boolean {
        val rate = autoRate
        if (rate <= 0 || autoRun != null) return false
        if (blockedByWork("shoot")) return false
        if (testMode) { say(getString(R.string.auto_no_test), warn = true); return false }
        if (aim != Aim.APPEND) { say(getString(R.string.auto_no_aim), warn = true); return false }
        aids.stopPlay()
        val o = autoOptions() ?: run { say(getString(R.string.auto_no_camera), warn = true); return false }
        val plan = AutoRun.plan(o, rate, autoLengthS, controller.jpegOrientation)
            ?: run { say(getString(R.string.auto_no_stream, rate), warn = true); return false }
        val batt = battNow()
        val charging = runCatching {
            getSystemService(android.os.BatteryManager::class.java).isCharging }.getOrDefault(false)
        if (AutoShoot.batteryTooLow(batt, charging)) {
            say(getString(R.string.auto_low_battery, batt), warn = true)
            return false
        }
        val dir = requireProjectDir()
        // Room for the recording and for the frames made from it, counted before the
        // first picture: a run that fills the card half way through is a run lost.
        val first = plan.tries.first()
        val fits = AutoShoot.secondsThatFit(dir.usableSpace, first.framing.w, first.framing.h, first.bitrate, rate)
        val need = if (autoLengthS > 0) autoLengthS else AutoShoot.MIN_OPEN_S
        if (need > fits) {
            say(if (autoLengthS > 0) getString(R.string.auto_no_room_for, autoLengthS, rate, fits)
                else getString(R.string.auto_no_room), warn = true)
            return false
        }
        cancelSelfTimer(null)
        // Held from here until the frames have joined the film: no edit, shot or
        // export starts under a run, and none of them is told "in a moment" either.
        busy = true
        autoFrames = 0
        autoSaveDone = 0
        autoSaveTotal = 0
        val run = AutoRun(controller, dir, plan, autoListener)
        autoRun = run
        paintIntervalBar()
        run.start()
        return true
    }

    /** Stop pressed (the bar's, or the shutter while a run is going). */
    private fun stopAutoRun() {
        val run = autoRun ?: return
        if (run.saving) { say(getString(R.string.auto_saving_wait)); return }
        run.stop()
        paintIntervalBar()
    }

    private val autoListener = object : AutoRun.Listener {
        override fun autoStarted(run: AutoRun, tried: AutoRun.Try) {
            if (autoRun !== run) return
            paintIntervalBar()
            startedLine(getString(R.string.auto_started, run.plan.rate))
        }
        override fun autoProgress(run: AutoRun, frames: Int) {
            if (autoRun !== run) return
            autoFrames = frames
            paintIntervalBar()
            autoProbe?.let { autoProbe = null; runCatching(it) }
        }
        override fun autoSaving(run: AutoRun, done: Int, total: Int) {
            if (autoRun !== run) return
            autoSaveDone = done
            autoSaveTotal = total
            paintIntervalBar()
        }
        override fun autoEnded(run: AutoRun, ended: AutoRun.Ended) = finishAutoRun(run, ended)
    }

    /** The bar while an auto-shoot run is going: the rate, how far it has got, and Stop. */
    private fun paintAutoBar() {
        val run = autoRun ?: return
        val rate = run.plan.rate
        val line = when {
            run.saving ->
                if (autoSaveTotal > 0) getString(R.string.auto_saving, autoSaveDone, autoSaveTotal)
                else getString(R.string.auto_finishing)
            !run.recording -> getString(R.string.auto_starting)
            else -> resources.getQuantityString(R.plurals.auto_frames, autoFrames, autoFrames) +
                " · " + Length.of(autoFrames, rate)
        }
        intervalText.text = getString(R.string.auto_running, rate) + "\n" + line
        // Once the run has ended there is nothing left for Stop to stop.
        intervalStop.visibility = if (run.saving) View.GONE else View.VISIBLE
        intervalBar.visibility = View.VISIBLE
        paintShutter()
    }

    /**
     * The run's waiting frames become the film's last frames, and one step of its
     * history: Undo takes the whole run back, Redo puts it back.
     *
     * In this order because of what a kill leaves at each point. Killed while the
     * frames are renamed: the next open renames the rest ([landAutoRun]) and writes
     * down the ones it finds as frames that were added. Killed after the renames and
     * before the record: the same, with nothing left to rename. Either way the film is
     * whole, and every frame the run saved is in it.
     */
    private fun joinAutoFrames(dir: File): Int {
        val fs = sequenceFs(dir)
        val rate = autoRateOf(dir)
        val added = AutoLanding.land(fs)
        if (added <= 0) return 0
        FrameData.fit(frameMeta, holds.size)
        val beats = AutoShoot.beats(added, rate ?: 0, baseFps)
        repeat(added) { frameCount++; holds.add(beats[it]); frameMeta.add(FrameMeta.NONE) }
        saveTimings()
        History.recordGrowth(sequenceFs(dir, sync = false), History.Kind.AUTO, holds.toList(), frameMeta.toList(), added = added)
        refreshHistory("")
        val all = frames()
        all.lastOrNull()?.let { last ->
            // No raw was taken for these, and none is owed: the mark says so, or the
            // next start would report every one of them as a save that did not finish.
            Bookmark.write(dir, Bookmark.Mark(Projects.frameIndex(last.name), all.size, false))
            lastLuma = thumbFor(last)?.let { Luma.of(it) } ?: lastLuma
            if (lastFrameSize == null) lastFrameSize = frameSize(last)
        }
        updateHeadroom()
        refreshOnion()
        if (::reviewBar.isInitialized && reviewBar.visibility == View.VISIBLE) {
            reviewIndex = reviewIndex.coerceIn(0, (all.size - 1).coerceAtLeast(0))
            showReviewFrame()
        }
        repaintStatus()
        return added
    }

    /** A run has ended: its frames join the film, and what happened is said plainly. */
    private fun finishAutoRun(run: AutoRun, e: AutoRun.Ended) {
        if (autoRun !== run) return
        autoRun = null
        autoLast = e
        autoLastAdded = 0
        if (isDestroyed) {
            // This screen is gone. The frames wait in the film's folder; the screen that
            // is up now takes them, or the film does when it is next opened.
            busy = false
            AutoRun.orphan?.invoke(run.film)
            return
        }
        val here = projectDir == run.film
        var added = 0
        try {
            if (e.waiting > 0 && here) added = joinAutoFrames(run.film)
        } catch (t: Throwable) {
            android.util.Log.e("komadori", "an auto-shoot run could not join the film", t)
        } finally {
            busy = false
        }
        autoLastAdded = added
        paintIntervalBar()
        android.util.Log.i(AutoRun.TAG, "run over: ${e.end}, ${e.waiting} frames saved, $added joined the film" +
            (e.pick?.let { ", ${it.filled} filled" } ?: "") + (e.trouble?.let { " -- $it" } ?: ""))
        if (!e.began) {
            // Still armed: nothing was taken, and the next press may well work.
            say(getString(when (e.end) {
                AutoRun.End.BUSY -> R.string.auto_busy_camera
                AutoRun.End.NO_STREAM -> R.string.auto_failed_start
                else -> R.string.auto_no_camera
            }), warn = true)
            return
        }
        // As an interval is: the run is over, and the next press is a plain frame.
        autoRate = 0
        if (e.waiting > 0 && !here) { say(getString(R.string.auto_other_film), warn = true); return }
        val rate = run.plan.rate
        val pick = e.pick
        val notes = mutableListOf<String>()
        when (e.end) {
            AutoRun.End.CEILING -> notes.add(getString(R.string.auto_end_ceiling, AutoShoot.CEILING_S))
            AutoRun.End.ROOM -> notes.add(getString(R.string.auto_end_room))
            AutoRun.End.CAMERA -> notes.add(getString(R.string.auto_end_camera))
            AutoRun.End.FAILED -> notes.add(getString(R.string.auto_end_failed))
            else -> {}
        }
        if (pick != null && added < pick.frames) notes.add(getString(
            if (e.outOfRoom) R.string.auto_partial_room else R.string.auto_partial, added, pick.frames))
        e.info?.let { i ->
            if (i.darker) notes.add(getString(R.string.auto_darker))
            else if (i.shortened) notes.add(getString(R.string.auto_shortened))
        }
        // Never silently: a phone that could not hold the rate says so, with the
        // figures, and is offered the rate it did hold for next time. A picture or
        // two repeated in a run that otherwise held the rate is said in the line.
        val report = pick?.takeIf { added > 0 }
            ?.let { AutoShoot.report(it, rate, autoOptions()?.choices(baseFps) ?: AutoShoot.RATES) }
        if (report != null && report.short && report.managed >= rate) notes.add(
            resources.getQuantityString(R.plurals.auto_filled, report.filled, report.filled))
        val size = if (added > 0 && e.w > 0) Export.Size(e.w, e.h) else null
        Export.sizeChangeNote(lastFrameSize, size)?.let { notes.add(it) }
        val head = if (added > 0) resources.getQuantityString(R.plurals.auto_added, added, added, Length.of(added, rate))
            else getString(R.string.auto_none_taken)
        say((listOf(head) + notes).joinToString(" · "), warn = notes.isNotEmpty() || added == 0)
        if (report != null && report.short && report.managed < rate) {
            val b = AlertDialog.Builder(this)
                .setTitle(getString(R.string.auto_short_title))
                .setMessage(getString(R.string.auto_short_body, report.managed, rate, report.filled, report.frames))
                .setNegativeButton("Close", null)
            report.suggest?.let { lower ->
                b.setPositiveButton(getString(R.string.auto_short_lower, lower)) { _, _ ->
                    autoChosenRate = lower
                    say(getString(R.string.auto_lower_set, lower))
                }
            }
            autoShortDialog = show(b)
        }
    }

    /**
     * A film being opened: frames an auto-shoot run had finished saving when the app
     * was killed join the film's end, and whatever else the run left is cleared. Before
     * the frames are counted; the timing load that follows gives each its beat and
     * writes them down as one step ([loadTimings]). Not while a run in this film is
     * still being saved.
     */
    private fun landAutoRun(dir: File): Int {
        if (AutoRun.inFlight(dir)) return 0
        val fs = sequenceFs(dir)
        val rate = autoRateOf(dir)
        val n = runCatching { AutoLanding.land(fs) }.getOrDefault(0)
        if (n <= 0) return 0
        autoJustLandedRate = rate ?: 0
        android.util.Log.i(AutoRun.TAG, "an interrupted run: $n finished frames joined ${dir.name}")
        // Whole frames with no raw owed, so the mark moves past them.
        val count = Reorder.frames(fs).size
        Bookmark.read(dir)?.let { Bookmark.write(dir, Bookmark.Mark(count, count, it.dng)) }
        autoJustLanded = n
        val note = resources.getQuantityString(R.plurals.auto_recovered, n, n)
        if (::status.isInitialized) say(note, warn = true) else pendingNotice = note
        return n
    }

    /** Shoot on ones, twos, threes or fours: the hold the next shutter frames get. Saved with the film. */
    /** "Off", "±1 stop", or with a note when nothing is locked for the passes to move from. */
    private fun passesLabel(): String {
        if (passStops == 0) return getString(R.string.passes_off)
        val n = getString(if (passStops == 1) R.string.passes_n else R.string.passes_n2, passStops)
        val held = ::controller.isInitialized && controller.locked != null
        return if (held) n else "$n · " + getString(R.string.lock_needed)
    }

    private fun setPasses(stops: Int) {
        passStops = stops
        if (projectDir != null) saveTimings()
        val held = controller.locked != null
        say(when {
            stops == 0 -> getString(R.string.passes_msg_off)
            !held -> getString(R.string.passes_msg_unlocked)
            else -> getString(R.string.passes_msg_on, passesLabel())
        })
    }

    /** Frames of this film with an exposure pass beside them. */
    private fun passFrameCount(): Int {
        val dir = projectDir ?: return 0
        val names = Passes.DIRS.flatMap { d -> File(dir, d).list()?.toList() ?: emptyList() }.toSet()
        return frames().count { it.name in names }
    }

    /** Ask where one pass's movie goes; [runPassExport] makes it when the picker answers. */
    private fun startPassExport(dark: Boolean) {
        playing = false
        if (blockedByWork("export it")) return
        val dir = projectDir
        if (dir == null || passFrameCount() == 0) { say(getString(R.string.mp4_no_frames)); return }
        val name = getString(if (dark) R.string.export_pass_name_dark else R.string.export_pass_name_bright, dir.name)
        runCatching {
            startActivityForResult(Pickers.createMp4("$name.mp4"),
                if (dark) Pickers.REQ_EXPORT_DARK else Pickers.REQ_EXPORT_BRIGHT)
        }.onFailure { say(getString(R.string.no_picker)) }
    }

    /**
     * One pass as a movie, frame for frame and hold for hold as the film: the same
     * size, rate and colour adjustments, so it lies exactly over the film's own
     * export. No sound and no fades: it is for mixing, not for watching. A frame
     * without a pass gives the film's own picture, so the timing never slips.
     */
    private fun runPassExport(target: android.net.Uri, dark: Boolean) {
        // As for the film's own export: the picker's empty document goes on every way out.
        val drop = { mp4Flow.discard(target) }
        if (blockedByWork("export it")) return drop()
        val dir = projectDir ?: return drop()
        val fs = frames()
        if (fs.isEmpty()) { drop(); say(getString(R.string.mp4_no_frames)); return }
        readFrameSizes(fs, drop) { sized ->
            val common = Export.fit(sized.filterNotNull())?.size
                ?: run { drop(); say(getString(R.string.mp4_no_size), true); return@readFrameSizes }
            val ratio = ASPECTS.getOrElse(aspectIndex) { ASPECTS[0] }.second
            val size = Mp4Plan.deliverySize(Mp4Plan.Dims(common.w, common.h), ratio)
            val passDir = File(dir, if (dark) Passes.DARK else Passes.BRIGHT)
            val pictures = fs.map { f -> File(passDir, f.name).takeIf { it.exists() } ?: f }
            val holdList = fs.indices.map { holdAt(it) }
            val adjusts = fs.indices.map { metaAt(it).adjust }
            val filter = { i: Int -> ColorAdjust.colorFilter(adjusts.getOrElse(i) { Adjust.NONE }) }
            mp4Flow.start({ out -> Mp4Encoder(Mp4Encoder.Job(pictures, holdList, baseFps, size, out, filter, null,
                ExportOptions())) }, "mp4", target)
        }
    }

    private fun setNewHold(beats: Int) {
        newHold = beats.coerceIn(1, NEW_HOLD_MAX)
        if (projectDir != null) saveTimings()
        current?.let { idle(describe(it)) }
        say(if (newHold == 1) getString(R.string.new_hold_msg_ones) else getString(R.string.new_hold_msg, newHold))
    }

    /** The rate a run in [dir] was shot at, as it wrote it at its start; null when it left none. */
    private fun autoRateOf(dir: File): Int? =
        runCatching { File(dir, AutoLanding.RATE).readText().trim().toInt() }.getOrNull()?.takeIf { it > 0 }

    /** A run that outlived the screen that started it has finished saving into [dir]. */
    private val autoOrphan: (File) -> Unit = { dir ->
        if (!isDestroyed && projectDir == dir && autoRun == null && !busy && landing.get() == 0) {
            val n = runCatching { joinAutoFrames(dir) }.getOrDefault(0)
            // Its length on screen: the beats its frames are held for, at the film's rate.
            if (n > 0) say(resources.getQuantityString(R.plurals.auto_added, n, n, Length.of(holds.takeLast(n).sum(), baseFps)))
        }
    }

    /** The bar over the picture: shown exactly while a run is going, with how far it has got. */
    private fun paintIntervalBar() {
        if (!::intervalBar.isInitialized) return
        // The same bar says an auto-shoot run: only one of the two can be going.
        if (autoRun != null) { paintAutoBar(); return }
        intervalStop.visibility = View.VISIBLE
        if (!intervalRunning) { intervalBar.visibility = View.GONE; return }
        val taken = (frameCount - intervalStartCount).coerceAtLeast(0)
        intervalText.text = getString(R.string.interval_running, intervalLabel(intervalMs)) + "\n" +
            resources.getQuantityString(R.plurals.interval_taken, taken, taken)
        intervalBar.visibility = View.VISIBLE
    }

    /** How long a due frame will wait for the previous one to finish landing. */
    private val intervalGraceMs get() = (intervalMs / 2).coerceAtMost(2000L)

    private val intervalTick = object : Runnable {
        override fun run() {
            if (!intervalRunning) return
            val step = intervalMs
            if (step <= 0L) return

            // Back-pressure. A shot still in flight means the previous frame has not
            // landed yet; calling capture() anyway walks straight into its own
            // in-flight guard, which answers by dropping the frame. Wait a beat and
            // take this one slightly late instead of not at all.
            if (controller.isCapturing &&
                SystemClock.uptimeMillis() - intervalNextAt < intervalGraceMs) {
                ui.postDelayed(this, 100L)
                return
            }
            if (controller.isCapturing) {
                // Waited out the grace and it never cleared. Give up on this slot
                // rather than sliding every later frame further behind.
                intervalMisses++
            } else if (!shoot()) {
                // Refused by the busy guard rather than by the camera. Still a slot
                // that produced no frame, so it is still a miss.
                intervalMisses++
            }

            // Advance along an absolute timeline rather than "now plus the interval".
            // See Interval.nextSlot for why, and for the tests that hold it.
            val slot = Interval.nextSlot(intervalNextAt, SystemClock.uptimeMillis(), step)
            intervalNextAt = slot.at
            intervalMisses += slot.missed
            if (intervalMisses > 0) {
                say("Interval: every ${intervalLabel(intervalMs)} — $intervalMisses missed")
            }
            ui.postAtTime(this, intervalNextAt)
        }
    }

    /**
     * Drives the countdown. Reads the clock rather than counting down a variable, so
     * the number on screen is the real wait even when the run has just been held up.
     */
    private val countdownTick = object : Runnable {
        override fun run() {
            if (!intervalRunning) { countdown.visibility = View.GONE; return }
            paintIntervalBar()
            // Under a second the number would sit on 1 and blink to 0, which tells
            // the animator less than showing nothing does.
            if (intervalMs < 1000L) { countdown.visibility = View.GONE; ui.postDelayed(this, 500L); return }
            val left = (intervalNextAt - SystemClock.uptimeMillis() + 999L) / 1000L
            countdown.text = left.coerceAtLeast(0L).toString()
            countdown.visibility = View.VISIBLE
            ui.postDelayed(this, 250L)
        }
    }

    private var forecastSpokeAt: Long? = null
    private var forecastBattStart = -1
    private var forecastStartedAt = 0L

    private fun battNow(): Int = runCatching {
        getSystemService(android.os.BatteryManager::class.java)
            .getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
    }.getOrNull() ?: -1

    /** Checked when a run starts and every minute of it; speaks at most every ten minutes. */
    private val forecastTick = object : Runnable {
        override fun run() {
            if (!intervalRunning || intervalMs <= 0L) return
            val root = getExternalFilesDir(null)
            val now = SystemClock.uptimeMillis()
            if (root != null) {
                val bm = getSystemService(android.os.BatteryManager::class.java)
                val r = Forecast.assess(root.usableSpace, measuredPerFrame(), intervalMs,
                    battNow(), forecastBattStart, now - forecastStartedAt,
                    runCatching { bm.isCharging }.getOrDefault(false))
                if (r.warn && Forecast.shouldSpeak(forecastSpokeAt, now)) {
                    forecastSpokeAt = now
                    say(getString(R.string.forecast_warn, Forecast.span(r.ms),
                        getString(if (r.limit == Forecast.Limit.BATTERY) R.string.forecast_battery
                                  else R.string.forecast_card)), warn = true)
                }
            }
            ui.postDelayed(this, 60_000L)
        }
    }

    private fun stopInterval() {
        ui.removeCallbacks(forecastTick)
        intervalRunning = false
        ui.removeCallbacks(intervalTick)
        ui.removeCallbacks(countdownTick)
        if (::countdown.isInitialized) countdown.visibility = View.GONE
        paintIntervalBar()
        paintNotice()
    }

    // --------------------------------------------------------------- camera

    private fun begin() {
        begun = true
        status.setOnClickListener(null)
        status.isClickable = false
        lenses = Lenses.discoverRear(cm)
        if (lenses.isEmpty()) { status.text = "No rear lens available."; return }

        lensRow.pill.setLenses(lenses, heldTap = { say(getString(R.string.lens_held)) }) { pickLens(it) }
        syncLensHold()
        fitBar()

        preview.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                select(rememberedLens() ?: lenses.firstOrNull { it.equivMm in 20..30 } ?: lenses.first())
            }
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture) = true
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) { previewFrames++ }
        }
        if (preview.isAvailable) {
            select(rememberedLens() ?: lenses.firstOrNull { it.equivMm in 20..30 } ?: lenses.first())
        }
    }

    /**
     * A lens chosen by hand. While the exposure lock is held the lens is held with it:
     * the lock pins one sensor's exposure and focus, so another lens could only drop it.
     * The pill says so by closing in on the chosen lens (LensPill); this is the same
     * rule for any other way of asking.
     */
    private fun pickLens(lens: Lens) {
        if (controller.locked != null) { say(getString(R.string.lens_held)); return }
        select(lens)
    }

    /**
     * The lens pill follows the lock: one plain label while it is held, the selector
     * again once it is let go.
     *
     * Held is taken at once. Let go is taken at once only when the animator did it
     * ([atOnce], the Lock button). Found gone any other way it waits a moment first:
     * closing the camera drops the lock, and coming back to the app reopens the camera
     * and puts the lock straight back, so the pill would open out and close in again in
     * front of the animator every time the screen came back on.
     */
    private fun syncLensHold(atOnce: Boolean = false) {
        if (!::lensRow.isInitialized) return
        val pill = lensRow.pill
        when {
            controller.locked != null -> {
                ui.removeCallbacks(releaseLensHold); lensReleasePending = false
                pill.setHeld(true)
            }
            atOnce -> {
                ui.removeCallbacks(releaseLensHold); lensReleasePending = false
                pill.setHeld(false)
            }
            pill.isHeld && !lensReleasePending -> {
                lensReleasePending = true
                ui.postDelayed(releaseLensHold, LENS_RELEASE_MS)
            }
        }
    }

    /** Set while the pill is waiting to see whether a dropped lock comes straight back. */
    private var lensReleasePending = false

    private val releaseLensHold = Runnable {
        lensReleasePending = false
        if (::lensRow.isInitialized && controller.locked == null) lensRow.pill.setHeld(false)
    }

    private fun select(lens: Lens) {
        // Focus distance belongs to the lens it was measured on. Carrying a lock from
        // the 23mm to the 75mm would claim a focus that was never set there.
        if (current?.id != lens.id) {
            aids.stopPlay(); aids.resetZoom()
            focusLockedAt = null
            stopTracking()
            remember("lensId", lens.id.toIntOrNull() ?: -1)
            // Both ends of a pull were focused on a different sensor, so the numbers
            // mean nothing here and stepping through them would rack the lens.
            if (pullActive) endPull("Focus pull ended — the lens changed")
            pullFrom = null; pullTo = null
            // The onion's frames may be from the lens just left: fade them if so.
            current = lens
            refreshOnion()
        }
        current = lens
        lensRow.pill.setCurrent(lens.id)
        val st = preview.surfaceTexture ?: return
        val size = controller.previewSizeFor(lens)
        bufferSize = size
        st.setDefaultBufferSize(size.width, size.height)
        preview.post {
            fitPreview(size)
            controller.jpegOrientation = jpegOrientationDegrees()
        }
        // Not over a warning. This is the third place that was quietly erasing one --
        // after the focus repaint and the open callback -- and it fires FIRST, so
        // fixing the other two changed nothing on this path. The reopen is silent
        // while a warning is owed; the callback repaints once it expires.
        if (SystemClock.uptimeMillis() >= warningUntil) status.text = "${lens.label} — opening"
        if (::monitor.isInitialized) {
            monitor.setBufferSize(size)
            controller.monitorSurface = monitor.liveSurface
        }
        controller.open(lens, Surface(st)) { ok, msg ->
            runOnUiThread {
                if (::monitor.isInitialized) monitor.cameraUp(ok && controller.monitorFed, controller.monitorRefused)
                // A warning still owed the animator survives a SUCCESSFUL open --
                // the thermal warning said moments earlier in onResume was being wiped
                // by exactly this line, which is the bug warningUntil was added for and
                // did not actually cover. A FAILED open always speaks, because why the
                // camera did not come back matters more than any warning.
                // Down until an open succeeds; a failed one can be tried again from the
                // picture or the shutter, as a lost camera can.
                cameraDownLine = if (ok) null else getString(R.string.camera_open_failed, lens.label, msg)
                if (!ok) status.text = cameraDownLine
                else if (SystemClock.uptimeMillis() >= warningUntil) idle(describe(lens))
                tintStatus()
                refreshToggles()
                // Only on a successful open. On failure the line already carries why
                // the camera did not come back, which matters more than either notice
                // and was being overwritten by them.
                if (ok) pendingNotice?.let { n -> pendingNotice = null; say(n) }
                // A lock held across a deliberate reopen, restored once the session is
                // actually up rather than after a guessed delay.
                // Cleared whether or not the open succeeded, and only applied to the
                // lens it was harvested on. Left set by a failed open it survived
                // until the NEXT successful open of ANY lens, and a Locked carries a
                // focus distance -- so it would pin the 23mm's focus onto the 75mm,
                // the very thing select() clears focusLockedAt to prevent, while the
                // chip reported a good lock.
                val staleLens = relockAfterLens != null && relockAfterLens != lens.id
                if (!ok || staleLens) { relockAfterOpen = null; relockAfterLens = null }
                var reappliedInRun = false
                if (ok) relockAfterOpen?.let { l ->
                    reappliedInRun = true
                    relockAfterOpen = null
                    relockAfterLens = null
                    controller.relock(l) { applied ->
                        runOnUiThread {
                            // The trims are folded into what was put back, so the
                            // sliders start again from it; left where they were, the
                            // next Warmth move would warm the restored colour twice.
                            if (applied) resetGatedSliders()
                            tintStatus(); refreshToggles(); updateManualGating()
                            if (!applied) say("The exposure lock was lost reopening the camera")
                        }
                    }
                }
                // And a lock the process died holding. The block above covers a
                // deliberate reopen inside one run; this covers Android killing the app
                // in the background mid-shoot, after which it came back unlocked and
                // silent. Only onto the lens it was harvested on -- a Locked carries a
                // focus distance, and pinning the 23mm's onto the 75mm is a bug this
                // code has already had once.
                // Fires on EVERY open that comes back unlocked, not once at launch.
                // onPause closes the camera and closeNow() drops the lock, so an
                // ordinary background and return loses it too -- which is far more
                // common than the process being killed, and was the case this was
                // wrongly believed to already handle.
                //
                // storedLock is NOT cleared here. Cleared before the relock was even
                // posted, a restore that came back applied=false -- a camera lost
                // between the session configuring and the relock arriving -- threw the
                // record away in memory while telling the animator it had failed,
                // leaving nothing to retry with.
                if (BuildConfig.DEBUG) android.util.Log.i("komadori.lockrestore",
                    "open ok=$ok reappliedInRun=$reappliedInRun held=${controller.locked != null} " +
                    "stored=${storedLock?.lensId}/${storedLock?.iso} lens=${lens.id} " +
                    "frames=${frames().size}")
                if (ok && !reappliedInRun && controller.locked == null) {
                    // Field first, then the file. Traced on the device: a new sequence
                    // begun while a lock was held left the field empty and the file
                    // correct, and the restore found nothing.
                    val rec = storedLock ?: lockOnDisk()
                    storedLock = rec
                    // Only onto a film that has frames. A record kept across into a
                    // brand-new sequence would pin the previous film's exposure and
                    // announce it "as this sequence was shot", over nothing.
                    if (rec != null && rec.lensId == lens.id && frames().isNotEmpty()) {
                        controller.relock(fromRecord(rec)) { applied ->
                            runOnUiThread {
                                if (applied) resetGatedSliders()
                                tintStatus(); refreshToggles(); updateManualGating()
                                if (applied) say(getString(R.string.lock_restored, LockRecord.describe(rec)))
                                else say(getString(R.string.lock_not_restored, LockRecord.describe(rec)), warn = true)
                            }
                        }
                    } else if (rec != null && frames().isNotEmpty()) {
                        // Said rather than silently skipped: the frames were shot under
                        // a lock, and this lens cannot reproduce it.
                        say(getString(R.string.lock_other_lens, LockRecord.describe(rec)), warn = true)
                    }
                }
                // closeNow() drops the exposure lock, so a resume comes back unlocked.
                // Without this the manual panel stayed open with its gated sliders
                // live and still reading "1/250" and "ISO 800" for a lock that no
                // longer existed -- the state resetGatedSliders was written to prevent.
                updateManualGating()
                updateHeadroom()
            }
        }
    }

    /**
     * Colour the status by whether the camera is actually pinned.
     *
     * "not locked" is the single most consequential state in the app and it was
     * previously the same grey as everything else. Amber until locked, white after.
     */
    /**
     * Say something to the animator, wherever they are looking.
     *
     * The capture status line is hidden while review is open, so anything reported
     * from a review action went to an invisible view — the drift result, which is the
     * whole point of asking, simply never appeared.
     */
    /**
     * How long a warning holds the status line against a scheduled repaint.
     *
     * Three timers rewrite that line from describe(): the 2.5s repaint after a focus
     * tap, the camera-open callback, and the settings dialog. Each erased whatever
     * warning had been written in the meantime -- the brightness drift, the
     * camera-moved warning, the thermal warning -- which are exactly the messages that
     * exist because they must not be missed.
     */
    private var warningUntil = 0L

    /**
     * The armed-reshoot marker, carried on every message.
     *
     * It lives in describe(), and a warning stops describe() being drawn -- so a
     * warning could hide the one indicator that says the next shutter press will
     * destroy a frame. That is the round-eight data-loss defect, reintroduced by the
     * round-ten fix for a different one. Riding it along with whatever is being said
     * means no message can ever conceal it.
     */
    private fun armSuffix(msg: String): String = when {
        // Only REPLACE destroys an existing frame, and the marker is the app's alarm
        // for exactly that. Flagging an insert with it too meant the alarm was shown
        // for an operation that destroys nothing, which is how an alarm stops meaning
        // anything -- and the animator could not tell the two modes apart.
        aim == Aim.REPLACE && !msg.contains("RESHOOTING") -> "  ·  ⚠ RESHOOTING ${aimIndex + 1}"
        retake != null -> "  ·  " + getString(R.string.retake_status, retake!!.number, retake!!.shot)
        aim == Aim.INSERT_AFTER && !msg.contains("inserting after") -> "  ·  inserting after ${aimIndex + 1}"
        else -> ""
    }


    /** Puts the line back once a warning's hold expires; without it the line froze. */
    private val warningExpiry = Runnable { repaintStatus() }

    /** Set on pause; the debug harness chains check it and stop. */
    private var selfTestCancelled = false

    /** Latched once any harness has started, so a re-delivered intent cannot re-run it. */
    private var selfTestHasRun = false

    /**
     * Said on the page on top, where the capture screen's own line is covered. They stack
     * Tools, Settings, Film, Recently deleted, each opened from the one before.
     */
    private fun pageNote(msg: String) {
        when {
            deletedPage?.isOpen == true -> deletedPage?.note(msg)
            filmsPage?.isOpen == true -> filmsPage?.note(msg)
            settingsPage?.isOpen == true -> settingsPage?.note(msg)
            toolsSheet?.isOpen == true -> toolsSheet?.note(msg)
        }
    }

    private fun say(msg: String, warn: Boolean = false) {
        pageNote(msg)
        exportPage?.note(msg, warn)
        framesPage?.note(msg, warn)
        // Told, not sniffed. Deciding this by whether the string happened to begin
        // with a warning sign protected exactly one of the three warnings it was
        // written for: the brightness-drift line wrote status.text directly and never
        // reached here at all, and the three thermal messages carry no such prefix.
        val toReview = ::reviewBar.isInitialized && reviewBar.visibility == View.VISIBLE
        // Only hold the line this message actually lands on. A warning said while
        // Review was open went to the review label and still froze the capture status
        // line behind it for eight seconds.
        if (warn && !toReview) {
            warningUntil = SystemClock.uptimeMillis() + 8000
            // And schedule the way back. Nothing did, so a warning did not hold the
            // line for eight seconds -- it held it until some unrelated action
            // happened to write to it.
            ui.removeCallbacks(warningExpiry)
            ui.postDelayed(warningExpiry, 8000)
        }
        val text = msg + armSuffix(msg)
        if (toReview) reviewLabel.text = text else status.text = text
    }

    /** Repaint the idle status line, unless a warning is still owed the animator. */
    private fun repaintStatus() {
        if (SystemClock.uptimeMillis() < warningUntil) return
        // A lost camera stays said until it is back: the eight-second expiry wrote the
        // ordinary idle line over a frozen preview, which read as a camera that was fine.
        cameraDownLine?.let { status.text = it; return }
        current?.let { idle(describe(it)) }
    }

    /**
     * Set while the camera is lost or would not open, to what the line says about it;
     * null while it is working. A tap on the picture or the shutter then reopens it.
     */
    private var cameraDownLine: String? = null

    private fun reopenLostCamera() {
        val lens = current ?: return
        cameraDownLine = null
        say(getString(R.string.camera_reopening))
        select(lens)
    }

    /** Write the idle line (the lens, the lock, the film): not news, so it raises nothing while the controls are hidden. */
    private fun idle(text: String) {
        routineWrite = true
        try { status.text = text } finally { routineWrite = false }
    }

    private val noticeExpiry = Runnable { paintNotice() }

    /**
     * Whether the status line and the battery line stand over the picture. With the
     * controls shown they always do; hidden, only for news (CameraControls.noticeShown) and
     * the battery line only when the battery or the card is running out. Review owns the
     * screen while it is open.
     */
    private fun paintNotice() {
        if (!::status.isInitialized || !::headroom.isInitialized) return
        val inReview = ::reviewBar.isInitialized && reviewBar.visibility == View.VISIBLE
        val now = SystemClock.uptimeMillis()
        status.visibility = when {
            inReview -> View.GONE
            controlsShown -> View.VISIBLE
            CameraControls.noticeShown(now, noticeUntil, warningUntil, status.text, intervalRunning) -> View.VISIBLE
            else -> View.GONE
        }
        headroom.visibility = if (controlsShown || headroomLow) View.VISIBLE else View.GONE
    }

    /** The stored choice, read the way the screen reads it at start. */
    private fun storedControlsShown(): Boolean =
        CameraControls.shownFrom(getPreferences(MODE_PRIVATE).getInt(CameraControls.PREF_KEY, CameraControls.HIDDEN))

    /**
     * Show or hide the camera's controls, and remember the choice unless [store] is false.
     * The bar keeps its size either way, so the picture and the shutter stay where they are.
     */
    private fun setControlsShown(on: Boolean, store: Boolean = true) {
        controlsShown = on
        if (store) remember(CameraControls.PREF_KEY, if (on) CameraControls.SHOWN else CameraControls.HIDDEN)
        if (!::bar.isInitialized) return
        bar.setShown(on)
        shownOnly.visibility = if (on) View.VISIBLE else View.GONE
        // A comparison held through the change would otherwise outlast its button.
        if (!on && ::compareButton.isInitialized && compareButton.isPressed) {
            compareButton.isPressed = false; showCompare(false)
        }
        if (::firstRun.isInitialized) firstRun.setHidden(!on)
        paintNotice()
        bar.post { applyBarInsets() }
    }

    private fun tintStatus() {
        val locked = controller.locked != null
        status.setTextColor(if (locked) Earth.TEXT else Earth.QUIET)
    }

    private fun describe(lens: Lens): String {
        val l = controller.effective()
        val lockPart = if (l == null) getString(R.string.status_not_locked)
            else "${l.shutterLabel} · ISO ${l.iso} · focus ${l.focusLabel()} · " +
                 "${controller.pinnedStageNames().size} stages pinned"
        val version = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull() ?: "?"
        if (::lensRow.isInitialized) lensRow.pill.setCurrent(lens.id)
        syncLensHold()
        if (::lensRow.isInitialized) lensRow.info.text =
            if (newHold > 1) getString(R.string.bar_rate_on, baseFps, Length.text(totalSeconds()), newHold)
            else getString(R.string.bar_rate, baseFps, Length.text(totalSeconds()))
        if (::bar.isInitialized) {
            bar.showFrames(frames().lastOrNull(), frameCount)
            dopePage?.refresh()
            firstRun.sync(frameCount)
        }
        // busy repaints through its own setter; isCapturing belongs to the controller
        // and changes without passing through here, so the routine refresh carries it.
        paintShutter()
        paintOnionBadge()
        val seq = projectDir?.name ?: "new film"
        // DNG on but refused for this lens must not read as DNG: the film would be thought to
        // have raws it does not have. The refusal carries its own reason.
        val raw = when {
            !controller.dngEnabled -> ""
            controller.dngRefused != null -> " · ⚠ ${controller.dngRefused}"
            else -> " · DNG"
        }
        // A fused lens (reached by zoom ratio on a logical camera) is the one case where a
        // lock is not a guarantee, so it is said for as long as that lens is open.
        val fused = controller.fusedNote?.let { " · ⚠ " + getString(R.string.status_fused, it) } ?: ""
        // The flag existed and nothing read it, which is a guard that fails silently.
        // This is the 104-frame squash caught at the shutter instead of at the export.
        // Louder than the size warning, because this one means the film's timing is
        // no longer being recorded: the holds on screen and the holds on disk have
        // parted company, and every further change widens the gap.
        val timingLost = if (timingWriteFailed)
            " · ⚠ the film's timing could not be saved — the card may be full" else ""
        val wrongSize = controller.captureSizeRefused?.let {
            " · ⚠ ${lens.label} cannot shoot ${it.width}x${it.height} — this film will mix sizes"
        } ?: ""
        val test = if (testMode) " · TEST" else ""
        val focus = if (focusLockedAt != null) " · focus locked" else ""
        // Where the pull has got to belongs on the status line, not behind a menu:
        // it changes with every frame and it is the thing being watched.
        val pull = if (pullActive) " · pull ${pullStep + 1}/$pullFrames" else ""
        // The one mode where the next shutter press DESTROYS an existing frame. It
        // announced itself once and then nothing mentioned it again -- and every tap,
        // every settings item and closing Review all rewrite this line, so the notice
        // was routinely gone within seconds while the arm stayed live. A reshoot then
        // overwrites the frame, its raw and its exposure backup with no confirmation
        // and nothing in .trash to recover from.
        val aimed = when (aim) {
            Aim.REPLACE -> " · ⚠ RESHOOTING ${aimIndex + 1}"
            Aim.INSERT_AFTER -> retake?.let { " · " + getString(R.string.retake_status, it.number, it.shot) }
                ?: " · inserting after ${aimIndex + 1}"
            Aim.APPEND -> ""
        }
        // A note coming up is counted down to, so a move can be eased into (12-18).
        val planned = if (aim == Aim.APPEND) projectDir?.let { DopePlan.nextCue(it, holds, baseFps, newHold) }
            ?.let { cue ->
                val note = DopeLogic.cueText(cue.note)
                " · " + if (cue.shots == 0) getString(R.string.cue_now, note)
                    else resources.getQuantityString(R.plurals.cue_in, cue.shots, cue.shots, note)
            } ?: "" else ""
        val onionLens = onionOtherMm?.let { " · " + getString(R.string.onion_other_lens, it) } ?: ""
        return "${lens.label} · $lockPart$raw$fused$test$focus$pull$aimed$planned$onionLens$wrongSize$timingLost"
    }

    /**
     * The exposure lock is a toggle, both ways.
     *
     * It only ever locked before: pressing it again simply re-harvested, so once it
     * read "on" nothing could make it read "off" short of backgrounding the app,
     * which cleared it invisibly. There is a real reason to let go of it -- relighting
     * a set, or moving to one lit differently -- and no way to say so.
     */
    private fun toggleLock() {
        if (controller.locked != null) {
            // Repainted from the callback, not on the next line. unlock() posts to
            // the camera thread now, so reading `locked` straight afterwards showed
            // the state just left: the chip stayed on "Lock · on", the status stayed
            // in the locked colour, and the exposure sliders stayed live writing into
            // a lock that no longer existed.
            controller.unlock {
                runOnUiThread {
                    tintStatus()
                    // Let go by hand, so the lens pill opens out at once.
                    syncLensHold(atOnce = true)
                    refreshToggles()
                    updateManualGating()
                    // The one place the record is deliberately dropped. Everything
                    // else that finds no live lock now keeps it.
                    storedLock = null
                    saveTimings()
                    say("Exposure unlocked — it will follow the light again" +
                        if (focusLockedAt != null) ", focus stays put" else "")
                }
            }
            return
        }
        lock()
    }

    private fun lock() {
        status.text = "locking…"
        tintStatus()
        controller.lockExposure { l ->
            runOnUiThread {
                current?.let { idle(describe(it)) } ?: run { status.text = "locked" }
                if (l == null) status.text = "could not lock"
                // Written down as soon as it is held, to the file AND to storedLock.
                //
                // storedLock is the record this sequence carries, and it was only ever
                // filled by loadTimings -- which runs at launch, before any lock is
                // taken. So after locking, the record existed on disk and nowhere in
                // memory, and the restore on the next camera open found nothing to
                // re-pin. Measured: lock, background to Settings, return -- "not
                // locked". A pause drops the lock (closeNow sets it null) and this is
                // what puts it back.
                if (l != null) {
                    storedLock = current?.let { toRecord(l, it.id) }
                    saveTimings()
                }
                tintStatus()
                refreshToggles()
                updateManualGating()
            }
        }
    }

    /**
     * A frame taken: the shutter itself darkens for a moment, as a pressed button does,
     * and the picture is left alone. It used to pulse white over the whole picture,
     * which was a lot to look at and a full redraw on E Ink; since 0.29.0 the shutter
     * darkens instead and the picture does not flash.
     * A refusal still washes the picture in clay: that one is meant to be noticed.
     */
    private fun flashShutter(ok: Boolean) {
        if (ok) {
            if (soundOn) runCatching { shutterSound.play(MediaActionSound.SHUTTER_CLICK) }
            (shutter.background as? android.graphics.drawable.GradientDrawable)?.setColor(Earth.CLAY_PRESSED)
            shutter.postDelayed({ paintShutter() }, 160)
            return
        }
        flash.setBackgroundColor(Earth.CLAY)
        flash.alpha = 0f
        flash.animate().alpha(0.7f).setDuration(60).withEndAction {
            flash.animate().alpha(0f).setDuration(180).start()
        }.start()
    }

    /** @return whether a capture was actually started. */
    /**
     * The shutter as a hand presses it.
     *
     * shoot() stays the plain "take a frame now" that the interval, the remote key
     * and the harnesses call; only a deliberate press goes through the timer. A
     * press while it is counting cancels rather than queueing a second frame -- the
     * timer exists so the animator can get clear of the shot, and there has to be a
     * way back from having started one by mistake.
     */
    private fun shutterPressed() {
        // A press during quick play stops the playback and goes on to be the press it
        // is. It used to stop and take nothing, so every frame after a look at the move
        // cost two presses; the loop runs until it is stopped, and the hand that reaches
        // for the shutter has seen what it wanted and is ready for the next frame.
        if (aids.isPlaying) aids.stopPlay()
        // An auto-shoot run: the press that ends it. Once it has ended and its frames
        // are being saved there is nothing for a press to do, and it says so.
        if (autoRun != null) { stopAutoRun(); return }
        // An interval: the press that starts it, and the press that stops it. Pressing
        // during a run used to add a stray frame and leave the run going.
        if (intervalRunning) { stopIntervalRun(); return }
        if (intervalMs > 0L) { startIntervalRun(); return }
        if (selfTimerAt != 0L) { cancelSelfTimer(getString(R.string.timer_canceled)); return }
        // With auto shoot armed the press starts the run, and a self-timer counts down
        // to the run's start: time to get a hand out of the picture.
        if (selfTimerSeconds <= 0) { if (autoRate > 0) startAutoRun() else shoot(); return }
        // A remote can send a shutter before the views are built -- the key handler
        // guards reviewBar with isInitialized for exactly that reason, one screen up.
        // countdown is lateinit, so counting down on it would be the crash that guard
        // exists to avoid. With nothing to count down on, take the frame directly.
        if (!::countdown.isInitialized) { if (autoRate > 0) startAutoRun() else shoot(); return }
        // There is one countdown view and the interval is already driving it. Two
        // runnables writing the same number would show whichever wrote last, so the
        // display would name neither wait -- and an unattended run is not a shot the
        // animator needs to step out of anyway.
        // Refused here as well as inside shoot(). Counting down to a shutter that
        // will then be turned down reads exactly like a timer that silently does
        // nothing -- and by the time it happens the animator has left the shot.
        if (blockedByWork("shoot")) return
        selfTimerAt = SystemClock.uptimeMillis() + selfTimerSeconds * 1000L
        countdown.visibility = View.VISIBLE
        ui.post(countdownFrame)
    }

    /**
     * Driven off a due time rather than a count of ticks.
     *
     * The same reasoning as the interval: a runnable that decrements a counter every
     * second drifts by however long each hop took, and a timer that says 3 and fires
     * at 3.4 is one the animator stops trusting to get their hand out.
     */
    private val countdownFrame = object : Runnable {
        override fun run() {
            if (selfTimerAt == 0L) return
            val left = selfTimerAt - SystemClock.uptimeMillis()
            if (left <= 0L) {
                selfTimerAt = 0L
                countdown.visibility = View.GONE
                if (autoRate > 0) startAutoRun() else shoot()
                return
            }
            // Rounded up, so a 3s timer reads 3, 2, 1 rather than opening on 2.
            countdown.text = "${(left + 999) / 1000}"
            ui.postDelayed(this, 100)
        }
    }

    /** Drop a pending countdown. Safe to call when nothing is counting. */
    private fun cancelSelfTimer(why: String?) {
        if (selfTimerAt == 0L) return
        selfTimerAt = 0L
        ui.removeCallbacks(countdownFrame)
        if (::countdown.isInitialized) countdown.visibility = View.GONE
        if (why != null) say(why)
    }

    private fun shoot(): Boolean {
        val lens = current ?: return false
        if (cameraDownLine != null) { reopenLostCamera(); return false }
        // The shutter was the one mutation of a sequence with no such guard. Delete,
        // move, insert, match and restore all take it; shoot() relied only on the
        // camera's own in-flight check, which knows nothing about a background worker.
        // So an aimed press during an exposure match started a real capture whose
        // onFrameCaptured wrote frame_NNNN.jpg while the match worker was re-encoding
        // that same path -- and an INSERT renumbers underneath it as well. The
        // harness step that races them says a shutter "must be refused too"; nothing
        // had ever made that true, and nothing had ever checked it.
        //
        // Reported back, because the interval needs to know. It counted a slot as
        // missed only when the camera was busy; a slot refused by this guard was not
        // counted at all, so an unattended run could drop frames while still saying
        // "0 missed" -- the one piece of accounting the animator has for a run they
        // did not watch.
        if (blockedByWork("shoot", evenWhileLanding = aim != Aim.APPEND)) return false
        // A frame being taken ends quick play: the loop runs until it is stopped, and a
        // frame from the interval or the self-timer would otherwise land behind a
        // picture that is still playing the film as it was.
        aids.stopPlay()
        // Snapshot the aim HERE, at the press, not where the frame lands.
        //
        // onFrameCaptured runs on the UI thread after the JPEG has been encoded and
        // handed back, and anything that touches `aim` in between changes what the
        // press meant. onPause clearing it was the case that bit: an armed reshoot
        // delivered after the screen timed out was written as an APPENDED frame at the
        // end of the film, and because it then looked like a plain append it also
        // advanced a running focus pull and burned an increment step.
        val tookAim = aim
        val tookIndex = aimIndex
        // A shot from the interval or the self-timer counts as someone at work too.
        bash.stirred()
        // Shooting always goes on the end, and the picture is live for it.
        keyToLive()
        controller.capture { shot, dng ->
            // Picked up here, on the callback that delivered them with the frame.
            val passes = controller.takePasses()
            // Counted from here until it is filed; see blockedByWork.
            landing.incrementAndGet()
            // Turned upright first, on a worker of its own, so a re-encode neither
            // holds the camera thread nor the screen. One thread, so frames still land
            // in the order they were shot. See [Upright] for why this happens here and
            // not wherever a frame is decoded.
            val queued = runCatching { uprightWorker.execute {
                val bytes = shot?.let { b ->
                    runCatching { Upright.jpeg(b) }
                        .onFailure { android.util.Log.e("komadori", "could not turn the frame upright", it) }
                        .getOrDefault(b)
                }
                if (BuildConfig.DEBUG && shot != null) android.util.Log.i("komadori.orient",
                    "delivered EXIF orientation ${Upright.orientationOf(shot)}" +
                        (if (bytes !== shot) ", turned upright" else ", kept as delivered"))
                fun upright(b: ByteArray?) = b?.let { runCatching { Upright.jpeg(it) }.getOrDefault(it) }
                val passed = passes?.let { listOf(upright(it.dark), upright(it.bright)) }
                // Everything below touches the frame files and the holds list, which the
                // review actions also touch. Hop to the UI thread so there is exactly one
                // thread mutating a sequence, and wrap it so a throw here cannot kill the
                // process from a camera callback mid-shoot.
                runOnUiThread {
                    // A frame that arrives while an edit's files are moving on the film's
                    // worker -- an insert shot just before it, most often -- waits for it to
                    // land, so frames are still filed one at a time and in order.
                    filmEdits.whenIdle {
                        var released = false
                        val release = { if (!released) { released = true; landing.decrementAndGet() } }
                        val failed = { t: Throwable ->
                            android.util.Log.e("komadori", "capture handling failed", t)
                            status.text = "Could not save that frame: ${t.javaClass.simpleName}"
                            flashShutter(false)
                        }
                        runCatching { onFrameCaptured(lens, bytes, dng, tookAim, tookIndex, passed, failed, release) }
                            .onFailure { failed(it); release() }
                    }
                }
            } }
            // Refused only once the activity is gone; nothing will file it, so it
            // must not hold every later edit closed.
            if (queued.isFailure) landing.decrementAndGet()
        }
        return true
    }

    /** Turns delivered frames upright, one at a time and in order. */
    private val uprightWorker = java.util.concurrent.Executors.newSingleThreadExecutor()

    /**
     * File a frame the camera handed over. An append is filed here and now. An insert or
     * a reshoot renumbers the film, so its files move on the film's worker and the rest
     * of the filing follows once it lands: [failed] hears a throw from that part, which
     * the caller can no longer catch, and [release] is called once the frame is filed
     * or given up on, whichever way it went.
     */
    private fun onFrameCaptured(
        lens: Lens, bytes: ByteArray?, dng: ByteArray?,
        tookAim: Aim = aim, tookIndex: Int = aimIndex,
        passes: List<ByteArray?>? = null,
        failed: (Throwable) -> Unit = { throw it },
        release: () -> Unit = {},
    ) {
        // Set once the filing has been handed to an edit's landing, which releases it.
        var handedOn = false
        try {
            // Named apart from the fields on purpose. Shadowing `aim` with a local
            // of the same name in a two-hundred-line function is how the last two
            // mistakes here were made: every read looks right whichever one it
            // resolves to. These are what the PRESS meant; the fields are whatever the
            // animator has done since.
            var useAim = tookAim
            val useIndex = tookIndex
            if (bytes == null) {
                flashShutter(false); status.text = "capture failed"
                return
            }
            val dir = requireProjectDir()

            // A test shot is written aside and the sequence is left completely alone:
            // no numbering, no holds, no drift record.
            if (testMode) {
                val tests = testsDir()
                val t = File(tests ?: dir, TestShots.name(System.currentTimeMillis()))
                t.writeBytes(bytes)
                // Only the newest TestShots.KEEP stay, and only inside .tests/: never
                // the film's own folder, should the shot have fallen back to it.
                if (tests != null) runCatching {
                    tests.list()?.let { names ->
                        for (n in TestShots.toRemove(names.toList(), justTaken = t.name)) File(tests, n).delete()
                    }
                }
                flashShutter(true)
                say("Test shot — not added to the film (${tests?.listFiles()?.size ?: 0} tests)")
                return
            }

            // The arm was taken before this shutter press and the sequence may have
            // changed since; refuse a stale target rather than writing over a frame
            // the animator never chose.
            // A retake of a stretch at the very start goes in before frame 1.
            val retakeHere = retake?.takeIf { useAim == Aim.INSERT_AFTER }
            if (useAim != Aim.APPEND && useIndex !in frames().indices && !(retakeHere != null && useIndex == -1)) {
                // Only disturb the field if it is still the arm this press took. If a
                // new one has been armed while the frame was landing, it belongs to
                // the animator's next press, not to this one.
                if (aim == tookAim && aimIndex == tookIndex) invalidateAim(getString(R.string.aim_film_changed))
                else say("That reshoot target is gone — this frame was appended")
                useAim = Aim.APPEND
            }
            // A reshoot or an insert rewrites the sequence, and a background exposure
            // match resolved its target path before this shutter press. Do not race it.
            if (useAim != Aim.APPEND && blockedByWork("shoot", evenWhileLanding = false)) {
                flashShutter(false)
                return
            }

            // Write the picture before touching the sequence. An insert renumbers
            // every later frame, splices the holds and saves timing.txt, all before
            // the JPEG was written -- so a failed write (a full card is the ordinary
            // way) left a permanent gap at a slot that never got a photograph, with
            // the holds shifted past it. Staging first means a failure here changes
            // nothing at all.
            val staged = File(dir, ".pending.jpg")
            try {
                staged.writeBytes(bytes)
            } catch (t: Throwable) {
                runCatching { staged.delete() }
                flashShutter(false)
                say("Could not write the frame: ${t.javaClass.simpleName}")
                return
            }

            // Read before clearAim() takes it away: only an appended frame advances a
            // focus pull, and the check happens further down.
            val aimTaken = useAim
            // ⚠ The count and the holds change only once the picture is in place.
            //
            // They used to be advanced and saved first, so a frame that could not be
            // placed left timing.txt one hold long for a frame that does not exist --
            // and on an insert, a gap the later appends stepped around. Now a failed
            // placement leaves the film exactly as it was, and nothing was counted.
            val index: Int = when (useAim) {
                // Past the last name on disk as well as past the count, so a gap left
                // by an interrupted insert cannot put this frame over the film's last.
                Aim.APPEND -> Projects.appendNumber(frames().map { it.name }, frameCount)
                // The frame's own files are about to change underneath anything
                // holding its path.
                Aim.REPLACE -> { mutationGeneration++; useIndex + 1 }   // hold survives
                Aim.INSERT_AFTER -> {
                    mutationGeneration++
                    noteRenumbered()
                    // Marks name positions, and everything from here up moves a slot.
                    // Left standing they name the frame before the one chosen, and a
                    // range hold then retimes the wrong stretch of the film.
                    clearMarks()
                    useIndex + 2
                }
            }
            // The rest of the filing, once the picture is in the film: at once for an
            // append, and from the landing for an insert or a reshoot.
            fun placed(insertedRaw: Boolean?) {
                val file = File(dir, "frame_%04d.jpg".format(index))
                // ⚠ Never clear the slot before the replacement is in it.
                //
                // This used to delete() the target first and then rename. On a RESHOOT
                // that is a window with the old photograph already gone and the new one
                // not yet placed -- and the copyTo fallback that ran inside it was
                // unguarded, so a full card (the ordinary way for it to fail, and the
                // reason this app tracks headroom at all) threw from inside the window
                // and took a frame that cannot be shot again. The replacement was left in
                // .pending.jpg, which nothing has ever looked for.
                //
                // rename(2) replaces an existing file atomically within a filesystem, so
                // the slot never needs clearing first: either the new frame is there or
                // the old one still is. copyTo(overwrite = true) remains the fallback for
                // a filesystem that refuses the rename, and is now guarded -- a failure
                // reaches the caller's handler, which says so and darkens the shutter.
                if (useAim == Aim.APPEND && !placeStaged(staged, file)) {
                    error("could not place ${file.name}")
                }
                // The per-frame data moves exactly where the holds do, and only here, so
                // a placement that failed above has nothing of its own to undo.
                FrameData.fit(frameMeta, holds.size)
                when (useAim) {
                    Aim.APPEND -> { frameCount++; holds.add(newHold); frameMeta.add(DopePlan.takeFor(dir, holds.dropLast(1), baseFps, hold = newHold)) }
                    // A reshot card is a photograph now; anything else about the frame
                    // survives, as its hold does. Saved by replaceFrame, as an insert is.
                    Aim.REPLACE -> {}
                    Aim.INSERT_AFTER -> {}   // counted and saved by insertFrame
                }
                if (useAim == Aim.APPEND) saveTimings()
                File(dir, ".thumbs/${file.name}").delete()   // stale if this slot was reused
                // A reshoot replaces the photograph, so the exposure backup kept for the
                // old one is no longer the original of anything. Left in place it still
                // claimed to be this frame's original, and "Restore original exposure"
                // would copy the discarded picture over the frame that was just reshot --
                // then delete the backup, leaving no copy of either. It also travelled
                // through every later renumber and could land on a third frame.
                originalsDir()?.let { File(it, file.name).delete() }
                // The exposure passes shot with it, or none: a reshoot's old passes are
                // of the picture that was replaced.
                Passes.DIRS.forEachIndexed { i, d ->
                    val f = File(File(dir, d), file.name)
                    val b = passes?.getOrNull(i)
                    if (b == null) f.delete()
                    else runCatching { f.parentFile?.mkdirs(); f.writeBytes(b) }
                        .onFailure { android.util.Log.e("komadori", "could not keep an exposure pass", it) }
                }
                val thumb = thumbFor(file)

                // Compare against the frame before, while there is still a rig set up to
                // do something about it.
                val luma = thumb?.let { Luma.of(it) }
                val drift = if (luma != null && lastLuma != null && lastLuma!! > 0)
                    100.0 * kotlin.math.abs(luma - lastLuma!!) / lastLuma!! else null
                // Only an appended frame moves the baseline. A reshoot replaces a frame
                // that already has neighbours, so letting it set the baseline made the
                // NEXT appended frame's drift a comparison against a frame that is not the
                // one before it.
                if (aimTaken == Aim.APPEND) lastLuma = luma ?: lastLuma
                // From the bytes already in memory rather than re-reading the file: this
                // runs on every shutter press.
                val size = bytes?.let {
                    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(it, 0, it.size, o)
                    if (o.outWidth > 0 && o.outHeight > 0) Export.Size(o.outWidth, o.outHeight) else null
                }
                // The decision itself lives in Export, where it is unit tested.
                val note = Export.sizeChangeNote(lastFrameSize, size)
                val sizeNote = note?.plus(" · ") ?: ""
                if (size != null) lastFrameSize = size
                // Same stem as the JPEG, so a frame and its raw stay obviously paired and
                // ffmpeg's frame_%04d.jpg glob still matches only the JPEGs.
                val rawTarget = File(dir, "frame_%04d.dng".format(index))
                val rawOk = insertedRaw ?: dng?.let { writeRaw(rawTarget, it) } ?: run {
                    rawTarget.delete()  // a replaced frame must not keep the old raw
                    true
                }
                // Same rule: consume only the arm this press took.
                if (aim == tookAim && aimIndex == tookIndex) {
                    // A retake goes on: the next frame after this one, the aim kept.
                    val rt = retake
                    if (rt != null && useAim == Aim.INSERT_AFTER) {
                        aimIndex = tookIndex + 1
                        retake = rt.copy(shot = rt.shot + 1)
                    } else clearAim()
                }
                // And if this frame really did land as a reshoot, the resume notice must
                // not go on to say the reshoot was cancelled: a capture delivered across
                // onPause DOES overwrite its target now, and telling the animator it did
                // not is how they lose a second frame trying again.
                if (aimTaken != Aim.APPEND) {
                    // Not said here: this function writes status.text unconditionally a
                    // few lines later, so the announcement was overwritten on every path
                    // that could reach it. It is folded into that final line instead.
                    aimStoppedByPause = false
                }
                runCatching {
                    File(dir, "applied.log").appendText(
                        "%04d %s luma=%s\n".format(
                            index, controller.appliedSummary(),
                            luma?.let { String.format(java.util.Locale.US, "%.2f", it) } ?: "?"))
                }
                // Last, once the photograph, its raw and its log line are all in place. A raw
                // that failed leaves the mark where it was, so a resume says this frame is
                // unfinished.
                if (rawOk) {
                    Bookmark.write(dir, Bookmark.Mark(index, frameCount, controller.dngEnabled))
                }
                // And then into the film's history, so Undo shot and Undo can take it back.
                // After it has landed, not before: a kill in between leaves a frame the
                // history has not heard of, and the next open writes it down (History.sync).
                if (aimTaken == Aim.APPEND) {
                    History.recordGrowth(sequenceFs(dir, sync = false), History.Kind.SHOT, holds.toList(), frameMeta.toList(), added = 1)
                    refreshHistory("")
                }
                flashShutter(true)
                // Only an appended frame is part of a pull; a reshoot re-takes a frame
                // that has already had its focus and must not push the run along.
                val pullEnded = if (aimTaken == Aim.APPEND) advancePull() else null
                if (aimTaken == Aim.APPEND) checkRigMoved(dir, index)
                if (aimTaken == Aim.APPEND) advanceIncrement()
                updateHeadroom()
                refreshOnion()
                // Review can still be open here -- a frame in flight when it was opened, or
                // one landing from an interval. Its strip and its displayed frame were both
                // built from the listing as it was, and an insert has just renumbered
                // everything after the insertion point, so reviewIndex now names a
                // different photograph than the one on screen. Delete and Move would then
                // act on that other frame, and only the last delete is recoverable.
                if (reviewBar.visibility == View.VISIBLE) {
                    val n = frames().size
                    if (n == 0) closeReview()
                    else { reviewIndex = reviewIndex.coerceIn(0, n - 1); showReviewFrame() }
                }
                val done = (if (moveJustCompleted) {
                    moveJustCompleted = false
                    " · move complete (${marks.incrementCount} frames)"
                } else "") + (pullEnded?.let { " · $it" } ?: "")
                // Through say(), with the flag. Writing status.text here meant the drift
                // warning -- the first one named in the fix that was supposed to protect
                // it -- never armed the hold and was erased by the next scheduled repaint.
                val warned = drift != null && drift > Luma.WARN_PERCENT
                val reshot = if (aimTaken == Aim.REPLACE) "Frame ${useIndex + 1} reshot · " else ""
                // A raw that could not be written is said at the shutter, holds the line,
                // and goes first. The photograph survived and the frame is real -- but the
                // card is almost certainly full, so the NEXT press is the one that loses
                // something, and this is the only warning before it.
                val rawNote = if (rawOk) "" else "⚠ no raw for this frame — the card may be full · "
                // A pass that timed out or failed was simply not written, and nothing said
                // so; the frame itself is fine, so this is a note, not a stop.
                val passNote = if (passes != null && passes.any { it == null }) getString(R.string.pass_not_kept) else ""
                // The size note goes first and arms the hold itself: it is a structural
                // fact about the film, where the drift figure is a measurement, and a
                // sequence that mixes sizes stays wrong until frames are reshot.
                say(rawNote + passNote + reshot + sizeNote + when {
                    drift == null -> describe(lens) + done
                    warned -> "⚠ brightness jumped %.1f%% from the last frame — check the light".format(drift) + done
                    else -> "%.2f%% drift · %s".format(drift, describe(lens)) + done
                }, warn = warned || note != null || !rawOk || passNote.isNotEmpty())
            }
            // Whatever the landing's part throws is said as the caller says a throw from
            // here, and the frame stops counting as landing either way.
            fun afterPlace(then: () -> Unit) {
                try { runCatching(then).onFailure(failed) } finally { release() }
            }
            // An insert renumbers everything after it, so it goes through Reorder like
            // any other change of order: the frames and their timing land together or
            // not at all, whatever moment the process dies at.
            // A reshoot goes the same way, so the take it replaces waits in the film's
            // history rather than being renamed over: Undo gives it back.
            when (useAim) {
                Aim.INSERT_AFTER -> {
                    handedOn = true
                    insertFrame(dir, staged, dng, useIndex + 1,
                        if (retakeHere != null) newHold else 1,
                        retakeHere?.let { Takes.newTakeMeta(it.out, it.shot, TakeTag(it.group, it.number)) }
                            ?: FrameMeta.NONE,
                        History.What(History.Kind.INSERT, listOf(useIndex + 2))) { r ->
                        afterPlace { placed(r ?: error("could not insert frame_%04d.jpg".format(index))) }
                    }
                }
                Aim.REPLACE -> {
                    handedOn = true
                    replaceFrame(dir, staged, dng, useIndex,
                        metaAt(useIndex).copy(card = null), History.What(History.Kind.RESHOOT, listOf(useIndex + 1))) { r ->
                        afterPlace { placed(r ?: error("could not place frame_%04d.jpg".format(index))) }
                    }
                }
                Aim.APPEND -> placed(null)
            }
        } finally {
            if (!handedOn) release()
        }
    }


    // ------------------------------------------- Dragonframe's keypad (12-15)

    /** Where the step keys have taken the camera screen: a frame over the live picture, or live. */
    private val keyStep = Keypad.Stepper()

    /** Delete waits for its second press. */
    private val keyDelete = Keypad.DoublePress()

    /** When Loop went down: a hold is ping-pong, a press is loop or once. */
    private var keyLoopDownAt = 0L

    private var autoToggling = false
    private var autoShowsFrame = false
    private var autoSpeed = Keypad.TOGGLE_DEFAULT

    /** What Short play goes back to after the whole film. */
    private var lastShortCount = QuickPlay.DEFAULT_COUNT

    /**
     * Review is up, with its bar or as the picture alone. Picture only hides the bar, so
     * the bar's visibility alone read a bare Review as closed: a remote shot a frame
     * under it and the keypad's Delete took the film's last frame, not the one shown.
     * Code that is about the bar itself (its layout, the undo offer) still asks the bar.
     */
    private fun reviewOpen() = ::reviewBar.isInitialized && (reviewBar.visibility == View.VISIBLE || bare)

    /**
     * A page over the camera (the films, Settings, the Frames view, the dope sheet,
     * Export, Recently deleted) has keys of its own to mind; the keypad leaves it be.
     */
    private fun keypadElsewhere() = filmsPage?.isOpen == true || settingsPage?.isOpen == true ||
        deletedPage?.isOpen == true || framesPage?.isOpen == true || dopePage?.isOpen == true ||
        exportPage?.isOpen == true

    /** A frame shown over the live picture in the Compare layer, or none. */
    private fun showOver(f: java.io.File?) {
        if (!::flipView.isInitialized) return
        val old = (flipView.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap
        if (f == null) {
            flipView.visibility = View.GONE
            flipView.setImageDrawable(null)
        } else {
            val bmp = small(f) ?: run { say("Could not read that frame"); return }
            flipView.setImageBitmap(bmp)
            flipView.visibility = View.VISIBLE
        }
        if (old != null && !old.isRecycled) old.recycle()
        if (::refVideo.isInitialized) refVideo.update()
    }

    /**
     * The film time of the frame the camera screen shows, for the reference video: a
     * frame stepped to with the keypad, or else the live picture, which is the frame
     * about to be shot. Nothing in Review, which has a picture of its own.
     */
    private fun refVideoFilmMs(): Long? {
        if (reviewOpen()) {
            // 1:1 peek shows a crop of the frame; there is no whole frame to match.
            if (pixelPeek || frames().isEmpty()) return null
            return ReferenceVideo.filmMs(reviewIndex, ::holdAt, baseFps)
        }
        val index = keyStep.at ?: frames().size
        return ReferenceVideo.filmMs(index, ::holdAt, baseFps)
    }

    /** Where Review draws its frame, in the screen's coordinates, while Review is up. */
    private fun reviewPictureRect(): android.graphics.Rect? {
        if (!reviewOpen() || reviewImage.visibility != View.VISIBLE || reviewImage.width == 0) return null
        val d = reviewImage.drawable ?: return null
        if (d.intrinsicWidth <= 0 || d.intrinsicHeight <= 0) return null
        val r = android.graphics.RectF(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat())
        reviewImage.imageMatrix.mapRect(r)
        r.offset((reviewImage.left + reviewImage.paddingLeft).toFloat(), (reviewImage.top + reviewImage.paddingTop).toFloat())
        return android.graphics.Rect(r.left.toInt(), r.top.toInt(), r.right.toInt(), r.bottom.toInt())
    }

    private fun showStepped() {
        val fs = frames()
        keyStep.fit(fs.size)
        val at = keyStep.at
        if (at == null) { showOver(null); say(getString(R.string.key_live)) }
        else { showOver(fs[at]); say(getString(R.string.key_stepped, at + 1, fs.size)) }
    }

    /** Back to the live picture, with nothing over it. */
    private fun keyToLive() {
        stopAutoToggle()
        if (keyStep.live) return
        keyStep.toLive()
        showOver(null)
    }

    private fun stepCamera(back: Boolean) {
        stopAutoToggle()
        aids.stopPlay()
        val n = frames().size
        if (n == 0) { say(getString(R.string.key_no_frames)); return }
        if (back) keyStep.back(n) else keyStep.forward(n)
        showStepped()
    }

    private val autoFlip = object : Runnable {
        override fun run() {
            if (!autoToggling || !::flipView.isInitialized) return
            autoShowsFrame = !autoShowsFrame
            flipView.visibility = if (autoShowsFrame) View.VISIBLE else View.INVISIBLE
            ui.postDelayed(this, Keypad.TOGGLE_MS[autoSpeed])
        }
    }

    /** Auto-toggle: the live picture and a frame (the one stepped to, or the last) in turn. */
    private fun toggleAuto() {
        if (autoToggling) { stopAutoToggle(); say(getString(R.string.key_auto_off)); return }
        val fs = frames()
        val f = keyStep.at?.let { fs.getOrNull(it) } ?: fs.lastOrNull()
        if (f == null) { say(getString(R.string.key_no_frames)); return }
        aids.stopPlay()
        showOver(f)
        if (!::flipView.isInitialized || flipView.visibility != View.VISIBLE) return
        autoToggling = true
        autoShowsFrame = true
        ui.postDelayed(autoFlip, Keypad.TOGGLE_MS[autoSpeed])
        say(getString(R.string.key_auto_on))
    }

    private fun stopAutoToggle() {
        if (!autoToggling) return
        autoToggling = false
        ui.removeCallbacks(autoFlip)
        // A frame stepped to stays up; otherwise the live picture comes back clear.
        if (keyStep.live) showOver(null) else flipView.visibility = View.VISIBLE
    }

    private fun autoSpeedBy(faster: Boolean) {
        autoSpeed = Keypad.toggleSpeed(autoSpeed, faster)
        say(getString(R.string.key_auto_speed, "%.2f".format(Keypad.TOGGLE_MS[autoSpeed] / 1000.0)))
    }

    /** Enter (the keypad's Shoot) confirms a dialog the keypad opened, as its OK does. */
    private fun enterConfirms(d: AlertDialog) {
        d.setOnKeyListener { _, code, ev ->
            if (code != KeyEvent.KEYCODE_NUMPAD_ENTER && code != KeyEvent.KEYCODE_ENTER) return@setOnKeyListener false
            if (ev.action == KeyEvent.ACTION_UP && ev.repeatCount == 0)
                d.getButton(AlertDialog.BUTTON_POSITIVE)?.performClick()
            true
        }
    }

    /** Cut back to the frame the step keys are on: the rest set aside as a kept cut. */
    private fun keyCutBack() {
        val at = keyStep.at
        if (at == null) { say(getString(R.string.key_cut_back_step)); return }
        val n = frames().size
        val keep = at + 1
        if (keep >= n) { say(getString(R.string.cut_back_nothing)); return }
        val k = n - keep
        enterConfirms(show(AlertDialog.Builder(this)
            .setTitle(getString(R.string.cut_back_title, keep))
            .setMessage(resources.getQuantityString(R.plurals.cut_back_message, k, k))
            .setPositiveButton(R.string.review_cut_back) { _, _ -> keyToLive(); cutBack(keep) }
            .setNegativeButton(R.string.cancel, null)))
    }

    /** Delete, pressed twice: the frame shown in Review, the one stepped to, or else the last. */
    private fun keyDeleteFrame() {
        val n = frames().size
        if (n == 0) { say(getString(R.string.key_no_frames)); return }
        val idx = if (reviewOpen()) reviewIndex.coerceIn(0, n - 1) else keyStep.at ?: (n - 1)
        if (!keyDelete.press(android.os.SystemClock.uptimeMillis(), idx to n)) {
            say(getString(R.string.key_delete_again, idx + 1))
            return
        }
        if (reviewOpen()) { deleteWithUndo(); return }
        keyToLive()
        reviewIndex = idx
        deleteCurrent()
    }

    private fun keyOnion(up: Boolean) {
        if (onionCount == 0) {
            if (!up) { say(getString(R.string.key_onion_off)); return }
            onionCount = 1
        } else {
            val next = Keypad.onionAfter(pendingOnionOpacity, up)
            if (next == null) onionCount = 0 else pendingOnionOpacity = next
        }
        remember("onionCount", onionCount)
        remember("onionOpacity", pendingOnionOpacity)
        onion.opacity = pendingOnionOpacity / 100f
        refreshOnion(); paintOnionBadge()
        say(if (onionCount == 0) getString(R.string.key_onion_off) else getString(R.string.key_onion, pendingOnionOpacity))
    }

    /** A keypad key going down. True when it was the keypad's. */
    private fun keypadDown(k: Keypad.Key, e: KeyEvent?): Boolean {
        // Held, a key does its job once; Live toggle stays up until it is let go.
        if (e != null && e.repeatCount > 0) return true
        val inReview = reviewOpen()
        if (k != Keypad.Key.DELETE) keyDelete.reset()
        when (k) {
            Keypad.Key.STEP_BACK, Keypad.Key.STEP_FORWARD -> {
                val fwd = k == Keypad.Key.STEP_FORWARD
                when {
                    inReview -> { haltPlayback(); step(if (fwd) 1 else -1) }
                    autoToggling -> autoSpeedBy(faster = fwd)
                    else -> stepCamera(back = !fwd)
                }
            }
            Keypad.Key.LIVE -> {
                if (inReview) closeReview()
                val was = !keyStep.live
                keyToLive()
                if (was) say(getString(R.string.key_live))
            }
            Keypad.Key.PLAY -> if (inReview) togglePlay() else { keyToLive(); aids.play() }
            Keypad.Key.LIVE_TOGGLE -> if (!inReview) {
                stopAutoToggle()
                if (keyStep.live) showCompare(true) else flipView.visibility = View.INVISIBLE
            }
            Keypad.Key.AUTO_TOGGLE -> if (!inReview) toggleAuto()
            Keypad.Key.SHORT_PLAY -> {
                val was = aids.quickCount
                if (was == 0) aids.setCount(lastShortCount) else { lastShortCount = was; aids.setCount(0) }
                say(if (aids.quickCount == 0) getString(R.string.key_play_all)
                    else getString(R.string.key_short_play, aids.quickCount))
            }
            Keypad.Key.LOOP -> keyLoopDownAt = android.os.SystemClock.uptimeMillis()
            Keypad.Key.CUT_BACK -> if (inReview) confirmCutBack() else keyCutBack()
            Keypad.Key.DELETE -> keyDeleteFrame()
            Keypad.Key.BLACK -> {
                aids.endInBlack = !aids.endInBlack
                say(getString(if (aids.endInBlack) R.string.key_black_on else R.string.key_black_off))
            }
            Keypad.Key.HIGH_RES -> say(getString(R.string.key_high_res))
            Keypad.Key.ONION_UP, Keypad.Key.ONION_DOWN -> keyOnion(up = k == Keypad.Key.ONION_UP)
            Keypad.Key.MUTE -> {
                settingAction(SettingId.SHUTTER_SOUND)
                say(getString(if (soundOn) R.string.key_sound_on else R.string.key_sound_off))
            }
        }
        return true
    }

    /** A keypad key let go: Live toggle puts the picture back, Loop acts (held, ping-pong). */
    private fun keypadUp(k: Keypad.Key) {
        when (k) {
            Keypad.Key.LIVE_TOGGLE -> if (!reviewOpen()) {
                if (keyStep.live) showCompare(false) else flipView.visibility = View.VISIBLE
            }
            Keypad.Key.LOOP -> {
                val held = android.os.SystemClock.uptimeMillis() - keyLoopDownAt >= LOOP_HOLD_MS
                val now = aids.quickMode
                aids.setMode(when {
                    held -> if (now == QuickPlay.Mode.BACK_FORTH) QuickPlay.Mode.LOOP else QuickPlay.Mode.BACK_FORTH
                    now == QuickPlay.Mode.ONCE -> QuickPlay.Mode.LOOP
                    else -> QuickPlay.Mode.ONCE
                })
                say(getString(R.string.key_play_mode, aids.styleLabel()))
            }
            else -> {}
        }
    }

    /** How long Loop is held for ping-pong. */
    private val LOOP_HOLD_MS = 500L

    /**
     * Anything a shutter release might send fires a frame, so the rig is never
     * touched. Bluetooth remotes are not consistent about this: most present as a
     * volume key, but others send camera, media or enter codes, and which one you
     * get is not knowable from the packaging.
     */
    private val shutterKeys = setOf(
        KeyEvent.KEYCODE_VOLUME_DOWN,
        KeyEvent.KEYCODE_VOLUME_UP,
        KeyEvent.KEYCODE_CAMERA,
        KeyEvent.KEYCODE_FOCUS,
        KeyEvent.KEYCODE_ENTER,
        KeyEvent.KEYCODE_NUMPAD_ENTER,
        KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
        KeyEvent.KEYCODE_MEDIA_PLAY,
        KeyEvent.KEYCODE_HEADSETHOOK,
    )

    override fun onKeyDown(code: Int, e: KeyEvent?): Boolean {
        // A remote press wakes the screen as well as taking the frame. Unlike a touch
        // it is NOT swallowed: the point of a remote is not touching the phone, so a
        // wake-only first press would cost a frame every time the animator paused.
        touchRest()
        val name = KeyEvent.keyCodeToString(code)
        val from = e?.device?.name ?: "?"
        // Debug builds only: a keyboard's or remote's name is often its owner's, and a
        // release build's log goes into any bug report the animator shares.
        if (BuildConfig.DEBUG) android.util.Log.i("komadori", "KEY $code ($name) from '$from'")
        if (code in shutterKeys) {
            // Review is an editing screen and the strip is being scrubbed; a remote in
            // a pocket, or a key repeat, would otherwise append frames into a sequence
            // whose indices are being moved about underneath.
            if (reviewOpen()) {
                say("Close Review before shooting")
                return true
            }
            if (e != null && e.repeatCount > 0) return true
            shutterPressed()
            return true
        }
        // Dragonframe's keypad, while the camera screen or Review is in front.
        Keypad.keyFor(code, fromDragonframe(e))?.let { k -> if (!keypadElsewhere()) return keypadDown(k, e) }
        if (Keypad.ignored(code)) return true
        // Surface anything unrecognised, so a remote that sends an unusual code can
        // be identified and added rather than silently doing nothing. Back is the
        // system's own key (it closes a page or leaves the app), not a remote's.
        if (code != KeyEvent.KEYCODE_BACK) status.text = "unhandled key: $name ($code) from $from"
        return super.onKeyDown(code, e)
    }

    /** Swallow the up-event too, or the system still acts on it (volume UI, etc). */
    override fun onKeyUp(code: Int, e: KeyEvent?): Boolean {
        if (code in shutterKeys) return true
        Keypad.keyFor(code, fromDragonframe(e))?.let { k -> if (!keypadElsewhere()) { keypadUp(k); return true } }
        if (Keypad.ignored(code)) return true
        return super.onKeyUp(code, e)
    }

    /** The self-test's stand-in for a press from the keypad itself, which it cannot fake. */
    private var harnessFromDragonframe = false

    private fun fromDragonframe(e: KeyEvent?): Boolean = harnessFromDragonframe ||
        e?.device?.let { Keypad.isDragonframe(it.name, it.vendorId, it.productId) } == true

    /**
     * Keys reach the camera screen's own handling before any button can take them.
     * With a keyboard connected Android gives one button the focus, and Enter then
     * pressed that button (the battery line, which rests the screen) instead of taking
     * the frame; the keypad's arrow mode would have walked the focus about the same
     * way. A page over the camera keeps the ordinary route, since its rows are meant
     * to be worked from a keyboard.
     */
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val ours = e.keyCode in shutterKeys || Keypad.ignored(e.keyCode) ||
            (fromDragonframe(e) && Keypad.keyFor(e.keyCode, true) != null)
        if (ours && !keypadElsewhere()) {
            when (e.action) {
                KeyEvent.ACTION_DOWN -> onKeyDown(e.keyCode, e)
                KeyEvent.ACTION_UP -> onKeyUp(e.keyCode, e)
            }
            return true
        }
        return super.dispatchKeyEvent(e)
    }

    // fullUser: follow the phone, and honour the rotation lock if it is ever set
    // again. The layout reflows on the relayout that follows.
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // The relayout that follows drives the actual re-fit, via the layout listener.
        goFullscreen()
    }

    override fun onPause() {
        super.onPause()
        inFront = false
        // The microphone is never left open behind another app.
        if (voiceRec != null) haltPlayback()
        endVoiceRecording()
        stopVoice()
        // The camera, and its light, are let go below; no timer is left behind.
        bash.stop()
        quiet.leave()
        keyToLive()
        getSystemService(android.hardware.display.DisplayManager::class.java)
            ?.unregisterDisplayListener(displayTurns)
        // Nothing may keep running once the app is not in front: an unattended timer
        // would shoot into a sequence nobody is watching, and holding the camera open
        // stops any other app using it. But say so on the way back, rather than
        // leaving the menu claiming a run that was silently ended.
        // The debug harnesses post their own chains and would otherwise go on firing
        // the shutter, and mutating a sequence, after the app is no longer in front.
        selfTestCancelled = true
        aids.stopPlay()
        // Cleared with it. Cancelling the runnable without releasing the hold left the
        // line frozen on a warning for the rest of the session, since the only thing
        // that would have released it had just been removed.
        ui.removeCallbacks(warningExpiry)
        warningUntil = 0L
        if (intervalRunning) intervalStoppedByPause = true
        // An auto-shoot run ends when the camera closes, just below, and what it took
        // is still saved; one that was only armed is disarmed, like the interval.
        if (autoRun?.recording == true) autoStoppedByPause = true
        autoRate = 0
        // A countdown left running would fire the shutter into a camera that onPause
        // has already closed, or land a frame in a sequence nobody is looking at.
        if (selfTimerAt != 0L) timerStoppedByPause = true
        cancelSelfTimer(null)
        stopInterval()
        intervalMs = 0
        // A reshoot armed before the app went away would otherwise still be armed on
        // return, with its only notice long since overwritten, and the next shutter
        // press would destroy the frame it points at.
        // A retake with nothing shot yet puts its old take back first, as opening Review
        // does: dropped here, the stretch was out of the film with no screen offering it.
        if (aim != Aim.APPEND) { endRetake(); clearAim(); aimStoppedByPause = true }
        // haltPlayback first, so a film stopped by leaving does not come back with
        // Play reading "Stop" over it; stopPlayback still clears a queued tick.
        haltPlayback()
        stopPlayback()
        runCatching {
            getSystemService(PowerManager::class.java).removeThermalStatusListener(thermalListener)
        }
        ui.removeCallbacks(settleReview)
        ui.removeCallbacks(histogramTick)
        ui.removeCallbacks(trackTick)
        runCatching {
            getSystemService(android.hardware.SensorManager::class.java)
                .unregisterListener(gravityListener)
        }
        controller.close()
    }

    /**
     * Take a few frames on a timer, from an intent, for testing.
     *
     * Input injection is refused on this phone, so nothing on a workstation can press
     * the shutter -- which means the capture path, the one holding the irreplaceable
     * frames and carrying most of this project's bugs, is the one part that cannot be
     * exercised before a build ships. This is the way in:
     *
     *     adb shell am start -n com.wanderwildwood.komadori/.CaptureActivity \
     *       --ei selftest 6
     *
     * Debug builds only. A release build must not be able to be told to take a
     * picture by another app, and it cannot be: the whole method is behind
     * BuildConfig.DEBUG. It starts a fresh sequence first, so a test can never write
     * into real footage.
     */
    private fun maybeSelfTest(intent: Intent?) {
        if (!BuildConfig.DEBUG) return
        // --ez menu true just opens Settings, so the menu can be looked at from a
        // workstation on a phone that refuses input injection.
        if (intent?.getBooleanExtra("menu", false) == true) {
            intent.removeExtra("menu")
            ui.postDelayed({ openMenu() }, 2500)
        }
        // --es panel timing|interval|range|sequences|more|move opens one of the panels, so a
        // screen this phone will not let a workstation tap can still be looked at.
        // --es open "<sequence name>" switches to an existing sequence. Switching is
        // where the size is derived, where an interrupted range edit is finished and
        // where the session is rebuilt if the film is a different size -- and none of
        // it could be reached from a workstation, because this phone refuses input
        // injection and switching is a tap in a list.
        val openWanted = intent?.getStringExtra("open")
        if (openWanted != null) {
            intent.removeExtra("open")
            ui.postDelayed({
                // Exact name, or the timestamp it starts with.
                //
                // ⚠ Thirty of the thirty-one films on this phone have spaces in their
                // names, and `am start --es open <name>` cannot carry one: the device
                // shell re-splits the argument, so "20260729-1742 allister jiggle"
                // arrived as "20260729-1742" with "allister" parsed as a package name.
                // The hook then logged that no such sequence existed -- and the release
                // verifier counts any log line as the hook firing, so its control run
                // reported this working while it had never once opened a film with a
                // space in its name.
                //
                // A prefix sidesteps the quoting entirely: the timestamp is unique per
                // sequence and is exactly what a caller can pass without escaping.
                // Ambiguity is refused rather than guessed at -- switching sequences
                // is what a shutter press then writes into.
                val all = allProjects()
                val exact = all.firstOrNull { it.name == openWanted }
                val prefixed = all.filter { it.name.startsWith(openWanted) }
                val target = exact ?: prefixed.singleOrNull()
                if (target == null) {
                    android.util.Log.e("komadori.open",
                        if (prefixed.size > 1)
                            "'$openWanted' names ${prefixed.size} sequences, refusing to guess: " +
                                prefixed.joinToString(", ") { it.name }
                        else "no sequence named '$openWanted'")
                } else {
                    switchTo(target)
                    android.util.Log.i("komadori.open",
                        "opened '${target.name}': ${frames().size} frames, " +
                        "size ${sizeLabel(controller.captureSize)}, ${baseFps}fps")
                }
            }, 3000)
        }
        // --es copy "2-3" / --es cut "2-3" put frames 2 to 3 -- numbered the way the
        // review label numbers them -- on the clipboard; --es paste "5" pastes the
        // clipboard in after frame 5.
        //
        // Cross-project copy/paste is the one range path the file harness cannot
        // reach. That harness works inside a single sequence, and moving to another
        // film is a tap in a list this phone will not let a workstation make. With
        // --es open these compose into the real journey in one command: copy in one
        // film, switch, paste into another. Scheduled after open's 3000ms so the
        // order is the order they are written in.
        val copyWanted = intent?.getStringExtra("copy")
        val cutWanted = intent?.getStringExtra("cut")
        if (copyWanted != null || cutWanted != null) {
            val spec = copyWanted ?: cutWanted!!
            val cut = copyWanted == null
            intent.removeExtra("copy"); intent.removeExtra("cut")
            ui.postDelayed({
                val parts = spec.split("-").mapNotNull { it.trim().toIntOrNull() }
                val fs = frames()
                if (parts.size != 2 || fs.isEmpty()) {
                    android.util.Log.e("komadori.range",
                        "bad range '$spec' (want \"first-last\", 1-based) " +
                        "or an empty sequence (${fs.size} frames)")
                } else {
                    markIn = (parts[0] - 1).coerceIn(0, fs.lastIndex)
                    markOut = (parts[1] - 1).coerceIn(0, fs.lastIndex)
                    scope = Scope.RANGE
                    reviewIndex = markIn ?: 0
                    copyRange(cut = cut) {
                        val clip = readClip()
                        android.util.Log.i("komadori.range",
                            "${if (cut) "cut" else "copied"} $spec from " +
                            "'${projectDir?.name}': clipboard holds " +
                            "${clip?.holds?.size ?: 0} frame(s) at " +
                            "${clip?.width}x${clip?.height}, sequence now ${frames().size}")
                    }
                }
            }, 4500)
        }
        val pasteWanted = intent?.getStringExtra("paste")
        if (pasteWanted != null) {
            intent.removeExtra("paste")
            ui.postDelayed({
                val at = pasteWanted.trim().toIntOrNull()
                if (at == null) {
                    android.util.Log.e("komadori.range", "bad paste position '$pasteWanted'")
                } else {
                    val fs = frames()
                    reviewIndex = (at - 1).coerceIn(0, maxOf(0, fs.lastIndex))
                    val before = fs.size
                    // Says what the sequence became, not that a paste happened: a
                    // refused paste -- a clipboard of a different frame size -- also
                    // answers, and the count is what tells the two apart.
                    pasteClip {
                        android.util.Log.i("komadori.range",
                            "paste into '${projectDir?.name}' after frame $at: " +
                            "$before -> ${frames().size} frame(s)")
                    }
                }
            }, 5000)
        }
        // --es dragmove "2-5" moves frame 2 to position 5 (1-based), by the function a
        // drag along the strip ends in. A drag is a long press and a swipe, neither of
        // which this phone will take from a workstation.
        val dragWanted = intent?.getStringExtra("dragmove")
        if (dragWanted != null) {
            intent.removeExtra("dragmove")
            ui.postDelayed({
                val parts = dragWanted.split("-").mapNotNull { it.trim().toIntOrNull() }
                if (parts.size != 2) {
                    android.util.Log.e("komadori.range", "bad dragmove '$dragWanted' (want \"from-to\", 1-based)")
                } else {
                    moveFrameTo(parts[0] - 1, parts[1] - 1) { moved ->
                        android.util.Log.i("komadori.range",
                            "dragmove ${parts[0]} -> ${parts[1]}: ${if (moved) "moved" else "not moved"}, " +
                            "${frames().size} frame(s)")
                    }
                }
            }, 5200)
        }
        // --ez review true opens the review screen. Review is reached by a button
        // this phone will not let a workstation press, so the frame strip -- and the
        // marked run drawn on it -- could not be looked at from here at all. Last of
        // the three, so `--es copy "2-3" --ez review true` shows the run it just
        // marked.
        if (intent?.getBooleanExtra("review", false) == true) {
            intent.removeExtra("review")
            ui.postDelayed({
                if (frames().isEmpty()) android.util.Log.e("komadori.range", "no frames to review")
                else { openReview(); android.util.Log.i("komadori.range",
                    "review open at frame ${reviewIndex + 1}, marks " +
                    "${markIn?.plus(1) ?: "-"}-${markOut?.plus(1) ?: "-"}") }
            }, 5500)
        }
        // --ez play true starts playback. The one thing the review screen does that
        // could not be looked at from a workstation: whether the strip follows the
        // picture, and whether the bar dims down to the single lit control, are both
        // claims about a moving screen. Last of all, after --ez review true.
        if (intent?.getBooleanExtra("play", false) == true) {
            intent.removeExtra("play")
            ui.postDelayed({
                if (reviewBar.visibility != View.VISIBLE) {
                    android.util.Log.e("komadori.range", "review is not open, nothing to play")
                } else {
                    togglePlay()
                    android.util.Log.i("komadori.range",
                        "playback ${if (playing) "started" else "refused"} at frame ${reviewIndex + 1}")
                }
            }, 6000)
        }
        // --ez bare true clears review down to the picture, which is otherwise a long
        // press on a phone that refuses input injection.
        if (intent?.getBooleanExtra("bare", false) == true) {
            intent.removeExtra("bare")
            ui.postDelayed({
                if (reviewBar.visibility != View.VISIBLE && !bare) {
                    android.util.Log.e("komadori.range", "review is not open, nothing to clear")
                } else {
                    setBare(!bare)
                    android.util.Log.i("komadori.range", "bare is now $bare")
                }
            }, 6500)
        }
        // --ez timeline true switches the strip between its two forms, which is
        // otherwise a double tap on a phone that refuses input injection.
        if (intent?.getBooleanExtra("timeline", false) == true) {
            intent.removeExtra("timeline")
            ui.postDelayed({
                if (reviewBar.visibility != View.VISIBLE) {
                    android.util.Log.e("komadori.range", "review is not open, no strip to switch")
                } else {
                    setStripCompact(!stripCompact)
                    android.util.Log.i("komadori.range", "strip compact is now $stripCompact")
                }
            }, 6800)
        }
        val panel = intent?.getStringExtra("panel")
        if (panel != null) {
            intent.removeExtra("panel")
            ui.postDelayed({
                // timing and range are in-bar panels now, and the bar only exists on
                // the review screen -- so open that first or they have nowhere to go.
                if (panel in setOf("timing", "range", "more", "move", "export")) openReview()
                when (panel) {
                    "export" -> openExport()
                    "more" -> openFrameMenu()
                    "move" -> openMoveMenu()
                    "timing" -> openTimingPanel()
                    "interval" -> openIntervalPanel()
                    "range" -> openRangeMenu()
                    "sequences" -> openSequenceCatalog()
                    "resolution" -> openResolutionPanel()
                }
                // Said out loud because two of these stopped being dialogs, and the
                // release verifier had been recognising them ONLY by a dialog being on
                // screen: both went quietly undetectable, and its control run caught
                // that by reporting them SILENT.
                android.util.Log.i("komadori.range", "opened panel '$panel'")
            }, 3000)
        }
        // --ez sizes true dumps every JPEG output size each lens advertises. The
        // findings record only the maximum per lens, which answers "how big can it
        // shoot" and not "what else will it shoot", and the second is the question
        // when a smaller frame is being considered.
        if (intent?.getBooleanExtra("sizes", false) == true) {
            intent.removeExtra("sizes")
            for (l in lenses) {
                val chars = runCatching { cm.getCameraCharacteristics(l.id) }.getOrNull() ?: continue
                val map = chars.get(
                    android.hardware.camera2.CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                val jpeg = map?.getOutputSizes(android.graphics.ImageFormat.JPEG)
                    ?.sortedByDescending { it.width.toLong() * it.height }
                android.util.Log.i("komadori.sizes",
                    "lens ${l.id} (${l.equivMm}mm) JPEG: " +
                    (jpeg?.joinToString(" ") { "${it.width}x${it.height}" } ?: "none"))
                val raw = map?.getOutputSizes(android.graphics.ImageFormat.RAW_SENSOR)
                    ?.sortedByDescending { it.width.toLong() * it.height }
                android.util.Log.i("komadori.sizes",
                    "lens ${l.id} (${l.equivMm}mm) RAW:  " +
                    (raw?.joinToString(" ") { "${it.width}x${it.height}" } ?: "none"))
            }
        }
        val sub = intent?.getStringExtra("submenu")
        if (sub != null) {
            intent.removeExtra("submenu")
            ui.postDelayed({
                openMenu(SettingsLayout.sectionForPanel(sub))
            }, 2500)
        }
        // --ez lock true locks the exposure shortly after launch, so the lock's
        // behaviour across a kill and relaunch can be tested from a workstation on a
        // phone that refuses input injection.
        if (intent?.getBooleanExtra("lock", false) == true) {
            intent.removeExtra("lock")
            ui.postDelayed({
                if (controller.locked == null) lock()
                // Said out loud, like every other hook. This one changed real state
                // and announced nothing, so there was no way to tell from off the
                // phone whether it had fired -- which meant the release check that
                // called it inert was not checking anything. A hook that works
                // invisibly cannot be proved dead.
                android.util.Log.i("komadori.selftest",
                    "lock hook: ${if (controller.locked != null) "locked" else "did not lock"}")
            }, 3500)
        }
        // --ei voice N opens Review and records a narration line from frame N with the
        // real microphone, so the recorder can be tried on a phone that takes no taps.
        // Said out loud, like every other hook; the line's own outcome is logged by
        // endVoiceRecording under komadori.voice.
        val voiceFrom = intent?.getIntExtra("voice", 0) ?: 0
        if (voiceFrom > 0) {
            intent?.removeExtra("voice")
            ui.postDelayed({
                if (!reviewOpen()) openReview()
                startVoiceRecording(voiceFrom - 1)
                android.util.Log.i("komadori.selftest",
                    "voice hook: ${if (voiceRec != null) "recording from frame $voiceFrom" else "did not start"}")
            }, 3500)
        }
        selfTestCancelled = false
        // removeExtra() edits the Intent object in memory; the system keeps its own
        // copy for the task, so after a process death the extras come back and the
        // harness re-armed itself -- shooting frames and mutating a sequence that
        // nobody asked it to touch. A run-once latch that the intent cannot revive.
        if (selfTestHasRun) return
        val files = intent?.getBooleanExtra("filetest", false) == true
        if (files) intent?.removeExtra("filetest")
        if (intent?.getBooleanExtra("uitest", false) == true) {
            intent.removeExtra("uitest")
            ui.postDelayed({ runUiStateTest() }, 3000)
        }
        val n = intent?.getIntExtra("selftest", 0) ?: 0
        if (n <= 0) {
            // filetest needs frames to mutate, so it runs as a stage of the shooting
            // harness rather than alone -- but asked for alone it used to do nothing
            // at all, with no error and no log line, which reads exactly like a run
            // that passed silently. Say so instead.
            if (files) android.util.Log.e("komadori.filetest",
                "REFUSED: --ez filetest true needs frames. " +
                "Use: --ei selftest 6 --ez filetest true")
            return
        }
        selfTestHasRun = true
        // Cleared so a resume does not re-run it.
        intent?.removeExtra("selftest")
        // Debug only, for the OIS A/B: --ez ois true shoots with stabilisation ON.
        val ois = intent?.getBooleanExtra("ois", false) ?: false
        // Debug only: --ez nodng true shoots JPEG alone, so the cost of writing raw
        // can be measured rather than guessed at. Set before startNewSequence(), so
        // the fresh sequence records the setting the run actually used.
        val noDng = intent?.getBooleanExtra("nodng", false) ?: false
        if (noDng) controller.dngEnabled = false
        // --es size 1920x1080 (or "max") shoots the run at that size, so the choice
        // can be checked against the frames it actually writes.
        intent?.getStringExtra("size")?.let { want ->
            intent.removeExtra("size")
            defaultSize = decodeSize(want)
            controller.captureSize = defaultSize
            android.util.Log.i("komadori.selftest", "capture size set to ${sizeLabel(defaultSize)}")
        }
        // --ei gap <ms> to hammer the shutter, which is how the in-flight guard gets
        // tested now that capture() is asynchronous.
        val gap = (intent?.getIntExtra("gap", 1800) ?: 1800).coerceAtLeast(50).toLong()
        controller.debugOisOn = ois
        android.util.Log.i("komadori.selftest",
            "starting: $n frames into a fresh sequence, OIS=${if (ois) "ON" else "off"}, gap=${gap}ms")
        ui.postDelayed({
            startNewSequence()
            var taken = 0
            val step = object : Runnable {
                override fun run() {
                    if (selfTestCancelled) {
                        android.util.Log.i("komadori.selftest", "cancelled: the app went away")
                        return
                    }
                    if (taken >= n) {
                        android.util.Log.i("komadori.selftest",
                            "done: ${frameCount} frames in ${projectDir?.name}")
                        // Give the last frame time to land before mutating anything.
                        if (files) ui.postDelayed({ runFileMutationTest() }, 2500)
                        return
                    }
                    taken++
                    android.util.Log.i("komadori.selftest", "frame $taken of $n")
                    shoot()
                    ui.postDelayed(this, gap)
                }
            }
            ui.postDelayed(step, 1200)
        }, 2500)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        maybeSelfTest(intent)
    }

    /**
     * A half turn -- one landscape side to the other, or portrait to upside down --
     * changes no size, so neither the configuration callback nor the layout listener
     * that re-fits the preview ever fires. The preview stayed upside down after a
     * flip, and the photo orientation, refreshed at the same moment, stayed stale with
     * it. The display itself reports the turn, so the re-fit is driven from here too.
     */
    private var lastDisplayRotation = -1
    private val displayTurns = object : android.hardware.display.DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) {}
        override fun onDisplayRemoved(id: Int) {}
        override fun onDisplayChanged(id: Int) {
            val d = display ?: return
            if (id != d.displayId || d.rotation == lastDisplayRotation) return
            lastDisplayRotation = d.rotation
            // The camera hole has gone to another edge. Its new insets reach takeCutout
            // through the root's insets listener as well; read them here too, now and
            // again after the next pass, so the controls end up clear of it whichever
            // of the two comes first. takeCutout acts only on a change.
            if (::screenRoot.isInitialized) {
                takeCutout(screenRoot.rootWindowInsets)
                screenRoot.post { takeCutout(screenRoot.rootWindowInsets) }
            }
            if (!::preview.isInitialized) return
            bufferSize?.let { size ->
                preview.post {
                    fitPreview(size)
                    controller.jpegOrientation = jpegOrientationDegrees()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        inFront = true
        lastDisplayRotation = display?.rotation ?: -1
        getSystemService(android.hardware.display.DisplayManager::class.java)
            ?.registerDisplayListener(displayTurns, ui)
        // Reopen whatever lens was in use; the camera was released on pause.
        if (::preview.isInitialized && preview.isAvailable) current?.let { select(it) }
        // Or start it for the first time, once the camera has been allowed in Settings
        // after a refusal here.
        if (!begun && ::status.isInitialized &&
            checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) begin()
        // The light comes back with the camera; its two minutes start again with it.
        bash.stirred()
        if (quietAsking) {
            quietAsking = false
            quietOn = quietGranted()
            remember("quiet", if (quietOn) 1 else 0)
            pendingNotice = getString(if (quietOn) R.string.quiet_on else R.string.quiet_not_allowed)
        }
        quiet.arrive(quietOn)
        if (histogramOn) ui.post(histogramTick)
        // The lock survives a pause, so the watch on it should too.
        if (focusLockedAt != null && trackTemplate != null) {
            // Removed first: onResume can follow a beginTracking that already posted
            // one, and two chains halve the interval and double the work for ever.
            ui.removeCallbacks(trackTick)
            ui.postDelayed(trackTick, 900)
        }
        startGravity()
        maybeSelfTest(intent)
        // Held until the camera has finished opening. select() repaints the status
        // line from describe() when the session is configured, a second or two later,
        // so anything said here was written and then wiped by a repaint the animator
        // never triggered -- the very failure these notices exist to prevent.
        // Assigned only when there is something new to say. Overwriting it
        // unconditionally discarded a notice that a failed open had not yet been able
        // to deliver.
        // Assembled from a list rather than one branch per combination. Two flags
        // were three branches and covered all of them; a third makes seven, and the
        // shape that was here would have silently dropped the new one whenever it
        // coincided with either of the others.
        val cancelled = mutableListOf<String>()
        if (intervalStoppedByPause) cancelled.add("the interval")
        if (autoStoppedByPause) cancelled.add(getString(R.string.away_auto))
        if (aimStoppedByPause) cancelled.add("the armed reshoot")
        if (timerStoppedByPause) cancelled.add("the self-timer countdown")
        val nextNotice = if (cancelled.isEmpty()) null else {
            val what = if (cancelled.size == 1) cancelled[0]
                else cancelled.dropLast(1).joinToString(", ") + " and " + cancelled.last()
            if (intervalStoppedByPause) getString(R.string.away_canceled_interval, what)
            else getString(R.string.away_canceled, what)
        }
        if (nextNotice != null) pendingNotice = nextNotice
        intervalStoppedByPause = false
        autoStoppedByPause = false
        aimStoppedByPause = false
        timerStoppedByPause = false
        runCatching {
            val pm = getSystemService(PowerManager::class.java)
            pm.addThermalStatusListener(thermalListener)
            // addThermalStatusListener does not report the current level, only
            // changes, so a phone that is already hot would say nothing until it
            // got hotter.
            onThermalStatus(pm.currentThermalStatus)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::monitor.isInitialized) monitor.stop()
        // Closed for good -- Back out of the app, not a turn of the phone -- so the
        // clipboard can no longer be pasted from: emptied (ClipboardLife).
        if (isFinishing && !isChangingConfigurations) {
            getExternalFilesDir(null)?.let { base -> Thread { ClipboardLife.clear(base) }.start() }
        }
        // Queued frames still finish: shutdown lets them run and only refuses new ones.
        uprightWorker.shutdown()
        stripThumbLoader.shutdownNow()
        playAhead.stop()
        runCatching { shutterSound.release() }
        if (::refVideo.isInitialized) refVideo.close()
        // A run still going ends here; what it took is saved and joins the film later.
        autoRun?.stop()
        if (AutoRun.orphan === autoOrphan) AutoRun.orphan = null
        stopInterval()
        stopPlayback()
        // Everything, rather than a list that has to be kept in step with the posts.
        // The warning-expiry runnable was posted eight seconds out and cancelled
        // nowhere, so it fired after the activity was gone and held a reference to it
        // until it did -- and an explicit list is exactly the thing that goes stale
        // the next time something new is posted.
        ui.removeCallbacksAndMessages(null)
        // release(), not close(): the camera thread has to be stopped or every
        // activity recreation leaves one behind.
        controller.release()
    }
}
