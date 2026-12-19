package com.wanderwildwood.komadori

import android.annotation.SuppressLint
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.graphics.Rect
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.RggbChannelVector
import android.hardware.camera2.DngCreator
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.graphics.SurfaceTexture
import android.util.Size
import android.view.Surface
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executor

/**
 * Drives exactly one lens at a time.
 *
 * Only ever opens a single camera id. While a logical camera is open the service
 * reports its physicals as conflicting clients, so holding several is not an option
 * anyway — and one sensor per session is what makes a locked exposure stay locked.
 */
class CameraController(private val cm: CameraManager) {

    /** A one-line record of the settings a frame was taken with. */
    fun appliedSummary(): String {
        val l = effective() ?: return "auto"
        // A camera's hold has no numbers of its own to record: what is the same from
        // frame to frame is that it was held, and the focus that was placed.
        if (l.heldByCamera) return "held=camera focus=${l.focusDistance} lens=${openLens?.label ?: "?"}" +
            (openRoute?.zoom?.let { " fused@${"%.2f".format(java.util.Locale.US, it)}x" } ?: "")
        return "shutter=${l.exposureNs}ns iso=${l.iso} focus=${l.focusDistance} " +
            "warmth=${warmthValue()} lens=${openLens?.label ?: "?"}" +
            // A fused lens is a frame the phone may have shot on another sensor;
            // the record says so, so a drift report can say why.
            (openRoute?.zoom?.let { " fused@${"%.2f".format(java.util.Locale.US, it)}x" } ?: "")
    }

    /** What is currently pinned, including any manual override. */
    fun effective(): Locked? {
        val l = locked ?: return null
        return l.copy(
            exposureNs = exposureOverride ?: l.exposureNs,
            iso = isoOverride ?: l.iso,
            focusDistance = focusOverride ?: l.focusDistance,
        )
    }

    /**
     * What is pinned with every trim folded in: the overrides, and the warmth baked
     * into the white-balance gains.
     *
     * This is what a reopen has to put back. openNow clears the trims and closeNow
     * drops the lock, so restoring the harvested base after a pause, a DNG or size
     * change or a monitor attaching quietly went back to the lock-time shutter and
     * colour -- two stops darker after a Shutter trim -- while the status said the
     * lock was restored as the film was shot.
     */
    fun inForce(): Locked? {
        val l = effective() ?: return null
        val w = warmth
        if (w == 0f) return l
        return l.copy(awbGains = l.awbGains?.let { warmed(it, w) })
    }

    /** The settings actually applied to a frame, harvested from the sensor itself. */
    data class Locked(
        val exposureNs: Long,
        val iso: Int,
        val focusDistance: Float,
        val awbGains: RggbChannelVector?,
        /**
         * The colour matrix that went with those gains. Setting TRANSFORM_MATRIX mode
         * and supplying only the gains left the matrix itself to the device, which is
         * free to keep re-deciding it -- so two frames at identical exposure could
         * still be graded differently.
         */
        val colorTransform: android.hardware.camera2.params.ColorSpaceTransform? = null,
        /** Gain applied after the raw read. If it drifts, JPEG brightness drifts at a fixed ISO. */
        val postRawBoost: Int? = null,
        /** Held so the mains-flicker filter cannot switch band mid-shoot. */
        val antibanding: Int? = null,
        /**
         * Held by the camera's own exposure and colour locks, on a lens without manual
         * sensor control ([LockKind.CAMERA_HOLD]). The shutter and ISO are only what the
         * camera reported as it took the hold, or 0 where it reported nothing; nothing
         * pins them.
         */
        val heldByCamera: Boolean = false,
    ) {
        /** Focus as a distance a person can read, rather than dioptres. */
        fun focusLabel(): String =
            if (focusDistance <= 0f) "inf" else "%.0fcm".format(100f / focusDistance)

        val shutterLabel: String
            get() = if (exposureNs >= 1_000_000) "1/${(1_000_000_000.0 / exposureNs).toInt()}"
                    else "${exposureNs / 1000}µs"
    }

    private val thread = HandlerThread("camera").apply { start() }
    private val handler = Handler(thread.looper)
    private val executor = Executor { handler.post(it) }

    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var stillReader: ImageReader? = null
    private var rawReader: ImageReader? = null
    private var previewSurface: Surface? = null

    /**
     * A second screen's live picture (MonitorScreen), or null. It is fed from the
     * preview's own stream by surface sharing, so it costs no extra stream; read when
     * a session is made, so set it and reopen. A camera that will not share is not
     * argued with: the session is made again as it always was, without it, and
     * [monitorRefused] says so.
     */
    @Volatile var monitorSurface: Surface? = null

    /** The monitor surface the running session feeds, or null. */
    @Volatile private var sessionMonitor: Surface? = null

    /** Whether the running session feeds the monitor. */
    val monitorFed get() = sessionMonitor != null

    /** This camera, opened last, would not share its preview with the monitor. */
    @Volatile var monitorRefused = false
        private set

    private fun wantMonitor() = monitorSurface != null && !monitorRefused

    /**
     * Exposure passes (Passes): this many stops either side of each frame, taken in
     * the same press straight after it, or 0 for none. Only with the exposure locked:
     * a pass is the lock's own exposure, moved.
     */
    @Volatile var passStops = 0

    /** The passes taken with the frame just delivered, picked up once by [takePasses]. */
    class PassShots(val dark: ByteArray?, val bright: ByteArray?)
    @Volatile private var lastPasses: PassShots? = null

    /** The passes that came with the frame just delivered (on its own callback), once. */
    fun takePasses(): PassShots? = lastPasses.also { lastPasses = null }

    /**
     * One still for a pass: JPEG only, the lock's settings at [ns] and [iso]. Null if it
     * could not be had.
     *
     * Belongs to capture [seq] and answers nothing once that capture is over: closeNow
     * bumps the number, and a pass that went on answering afterwards cleared the
     * in-flight guard of whatever capture was running by then and overwrote its passes.
     */
    private fun capturePass(
        seq: Int, d: CameraDevice, s: CameraCaptureSession, reader: ImageReader, l: Locked,
        ns: Long, iso: Int, then: (ByteArray?) -> Unit,
    ) {
        var done = false
        var watchdog: Runnable? = null
        val staleAtOrBefore = lastBufferStamp
        // The pass's own shutter time, as the frame keeps one (startedAt), so its
        // buffer is matched on it and a pass given up on moves the staleness bar past
        // itself. Without that a pass abandoned by its watchdog, still exposing, could
        // land in the next frame's listener and be filed as that frame.
        var passStartedAt = -1L
        fun finish(b: ByteArray?) {
            if (done) return
            done = true
            watchdog?.let { handler.removeCallbacks(it) }
            if (seq != captureSeq) return
            reader.setOnImageAvailableListener(null, null)
            if (b == null) giveUpOn(passStartedAt)
            then(b)
        }
        drain(reader)
        reader.setOnImageAvailableListener({ rd ->
            var stamp = -1L
            val bytes = rd.acquireNextImage()?.use { i ->
                stamp = i.timestamp
                val buf = i.planes[0].buffer
                ByteArray(buf.remaining()).also { buf.get(it) }
            }
            if (stamp > 0L && stamp <= staleAtOrBefore) return@setOnImageAvailableListener
            if (stamp > 0L) lastBufferStamp = maxOf(lastBufferStamp, stamp)
            if (passStartedAt > 0L && stamp > 0L && stamp != passStartedAt) return@setOnImageAvailableListener
            finish(bytes)
        }, handler)
        watchdog = Runnable { Log.w("komadori", "an exposure pass timed out"); finish(null) }
        // Scaled by the exposure: a bright pass at a long shutter is seconds long.
        handler.postDelayed(watchdog, CaptureWait.ms(4000, ns, exposureOverride ?: l.exposureNs))
        runCatching {
            val r = d.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
            r.addTarget(reader.surface)
            applyLock(r, l)
            r.set(CaptureRequest.SENSOR_EXPOSURE_TIME, ns)
            r.set(CaptureRequest.SENSOR_SENSITIVITY, iso)
            r.set(CaptureRequest.JPEG_QUALITY, 98.toByte())
            r.set(CaptureRequest.JPEG_ORIENTATION, jpegOrientation)
            s.capture(r.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureStarted(
                    cs: CameraCaptureSession, rq: CaptureRequest,
                    timestamp: Long, frameNumber: Long,
                ) {
                    if (!done) passStartedAt = timestamp
                }
                override fun onCaptureFailed(cs: CameraCaptureSession, rq: CaptureRequest, f: CaptureFailure) = finish(null)
            }, handler)
        }.onFailure { Log.w("komadori", "an exposure pass could not be asked for", it); finish(null) }
    }

    /** The preview's output, shared with the monitor when [withMonitor]. */
    private fun previewOut(preview: Surface, withMonitor: Boolean): OutputConfiguration =
        OutputConfiguration(preview).apply {
            openRoute?.physical?.let { setPhysicalCameraId(it) }
            val m = monitorSurface
            if (withMonitor && m != null) { enableSurfaceSharing(); addSurface(m) }
        }

    /** Every request that feeds the preview feeds the monitor with it. */
    private fun targetPreview(b: CaptureRequest.Builder, preview: Surface) {
        b.addTarget(preview)
        sessionMonitor?.let { b.addTarget(it) }
    }
    private var rawImage: android.media.Image? = null
    private var openLens: Lens? = null
    private var captureWatchdog: Runnable = Runnable {}

    /**
     * Whether to write a DNG beside each JPEG. Set per project, not per frame:
     * with distortion correction on, JPEG and DNG do not share geometry, so a
     * sequence mixing the two would not register against itself under onion skin.
     *
     * Costs roughly 25 MB a frame on this sensor, against 4 MB for the JPEG.
     */
    var dngEnabled = false

    /**
     * The JPEG size to shoot, or null for the largest this lens offers.
     *
     * Belongs to the film rather than to the app, and is therefore refused once a
     * sequence has frames in it: a sequence of two sizes exports distorted with no
     * warning, because ffmpeg takes its geometry from the first frame and rescales
     * everything after it.
     *
     * Worth having at all because the maximum is not always the right answer. Below
     * the top size every lens on this phone offers the same list, so a non-maximum
     * sequence can mix lenses safely -- at 4096x3072 the tele shoots 4080 wide and
     * silently squashes the rest of the film. And 1920x1080 is what Stop Motion
     * Studio recorded, so a sequence shot there can be cut with the imported films.
     */
    @Volatile
    var captureSize: Size? = null

    /**
     * Set when [captureSize] named a size the open lens does not offer.
     *
     * Never silently substituted without being flagged: quietly shooting a different
     * size than the one asked for is the mixed-size bug arriving through the very
     * control that exists to prevent it.
     */
    @Volatile
    var captureSizeRefused: Size? = null

    /**
     * Post-processing stages this lens will let us pin, discovered per lens.
     *
     * Pinning exposure is only half of frame-to-frame consistency. Shading, chromatic
     * aberration, distortion and hot-pixel correction are all free to re-solve on
     * every frame, and a stage that re-solves is a stage that can render two
     * identical scenes differently. Setting a mode the HAL does not advertise is
     * ignored at best, so each is gated on its availability key.
     */
    private var pinnableModes: Set<CaptureRequest.Key<Int>> = emptySet()

    private fun discoverPinnableModes(chars: CameraCharacteristics) {
        val out = mutableSetOf<CaptureRequest.Key<Int>>()
        // Only where FAST itself is on the list, since FAST is the value applyStages
        // sets. A non-empty list was taken as enough, and distortion and aberration
        // correction commonly list OFF alone, so the still carried a mode the lens does
        // not offer, which a strict HAL answers with a failed capture.
        fun considerIf(available: IntArray?, key: CaptureRequest.Key<Int>, fast: Int) {
            if (available != null && available.contains(fast)) out.add(key)
        }
        considerIf(chars.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES), CaptureRequest.EDGE_MODE,
            CameraMetadata.EDGE_MODE_FAST)
        considerIf(chars.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES), CaptureRequest.NOISE_REDUCTION_MODE,
            CameraMetadata.NOISE_REDUCTION_MODE_FAST)
        considerIf(chars.get(CameraCharacteristics.SHADING_AVAILABLE_MODES), CaptureRequest.SHADING_MODE,
            CameraMetadata.SHADING_MODE_FAST)
        considerIf(chars.get(CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES), CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE,
            CameraMetadata.COLOR_CORRECTION_ABERRATION_MODE_FAST)
        considerIf(chars.get(CameraCharacteristics.DISTORTION_CORRECTION_AVAILABLE_MODES), CaptureRequest.DISTORTION_CORRECTION_MODE,
            CameraMetadata.DISTORTION_CORRECTION_MODE_FAST)
        considerIf(chars.get(CameraCharacteristics.HOT_PIXEL_AVAILABLE_HOT_PIXEL_MODES), CaptureRequest.HOT_PIXEL_MODE,
            CameraMetadata.HOT_PIXEL_MODE_FAST)
        pinnableModes = out
        canTonemapFast = chars.get(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES)
            ?.contains(CameraMetadata.TONEMAP_MODE_FAST) == true

        fun offers(available: IntArray?, wanted: Int) =
            available != null && available.contains(wanted)

        // Stabilisation is the one that actually moves the picture. On a tripod OIS
        // floats the lens element and re-centres it between frames, so a locked-off
        // shot is not locked off at all -- successive frames are offset by a little,
        // which is exactly the shimmer stop-motion cannot have. Off whenever the
        // hardware admits off.
        canDisableOis = offers(
            chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION),
            CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF)
        canDisableEis = offers(
            chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES),
            CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
        canDisableScene = offers(
            chars.get(CameraCharacteristics.CONTROL_AVAILABLE_SCENE_MODES),
            CameraMetadata.CONTROL_SCENE_MODE_DISABLED)
        canDisableEffect = offers(
            chars.get(CameraCharacteristics.CONTROL_AVAILABLE_EFFECTS),
            CameraMetadata.CONTROL_EFFECT_MODE_OFF)
        // BLACK_LEVEL_LOCK comes with manual sensor control, which every rear lens
        // here has. Without it the black point is recomputed frame to frame.
        canLockBlackLevel = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
            ?.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) == true
        canPinRawBoost =
            chars.get(CameraCharacteristics.CONTROL_POST_RAW_SENSITIVITY_BOOST_RANGE) != null
        canAeLock = chars.get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE) == true
        canAwbLock = chars.get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE) == true
        // The harness's forced hold needs the exposure lock too, as kindFor does.
        lockKind = if (forceCameraHold && canAeLock) LockKind.CAMERA_HOLD
            else CameraHold.kindFor(canLockBlackLevel, canAeLock, canAwbLock)
        Log.i("komadori.hold", "lock: $lockKind (manual=$canLockBlackLevel aeLock=$canAeLock " +
            "awbLock=$canAwbLock" + (if (forceCameraHold) ", camera hold forced for a test" else "") + ")")
        hasTorch = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true

        Log.i("komadori.hold", "holds: " + pinnedStageNames().joinToString(" "))
    }

    private var canDisableOis = false
    private var canDisableEis = false
    private var canDisableScene = false
    private var canDisableEffect = false
    private var canTonemapFast = false
    private var canLockBlackLevel = false
    private var canPinRawBoost = false
    private var canAeLock = false
    private var canAwbLock = false

    /** How the exposure lock is held on the open lens; see [CameraHold]. */
    @Volatile var lockKind = LockKind.PINNED
        private set

    /**
     * Debug builds' UI harness only: treat the next lens opened as one without manual
     * sensor control, so the camera's own hold can be checked on a phone whose lenses
     * all have it (the Kompakt's and the Pixel 4a's do). Read when a lens is opened.
     */
    @Volatile var forceCameraHold = false

    /**
     * The session on which the camera's own hold has been taken, or null.
     *
     * The camera keeps its AE and AWB lock only within one session and only while
     * every request asks for it. A new session -- a reopen, or the stills session
     * coming back after an auto-shoot run -- starts with exposure unsettled, and a
     * lock asked for at once would freeze that first guess. So a hold is put on a
     * session other than this one only after its exposure has settled; see [pin].
     */
    private var holdOn: CameraCaptureSession? = null

    /**
     * The session a camera's hold was last actually asked for on: set only once the
     * held repeating request has been accepted, so it says the hold is on rather than
     * that one was meant. [holdTaken] reads it, for the UI harness; holdOn alone is set
     * a moment before the request goes and is no proof it went.
     */
    @Volatile private var holdTakenOn: CameraCaptureSession? = null

    /**
     * Whether a camera's hold is on the session open now. Read off the camera thread
     * by the harness only, so the session it compares against may be a frame stale;
     * a check made after a wait is what it is for.
     */
    val holdTaken: Boolean get() = holdTakenOn.let { it != null && it === session }

    /** Ends a settle-then-hold in flight: a newer pin, an unlock or a close. */
    private var holdSettleSeq = 0

    /** Whether this lens has a light beside it for the bash light (a front lens has none). */
    @Volatile var hasTorch = false
        private set

    /**
     * Whether the bash light is lit in the preview now: what was asked for, except
     * while a shot is being taken in the dark. Read by every request through
     * [applySteady], so a sweep or a lock that replaces the preview keeps it.
     */
    @Volatile var torchLit = false
        private set

    /** What the bash light was last asked to be; a shot puts this back when it lands. */
    @Volatile private var torchWanted = false

    /**
     * How the last shot under the bash light knew the light was out: "frames" when the
     * camera's own frames showed it, "ceiling" when it waited out [DARK_CEILING_MS].
     * For the harness and the log; a phone that always says "ceiling" reports too little.
     */
    @Volatile var lastDark = ""
        private set

    /** Between a press and the shot itself, while the light goes dark. */
    @Volatile private var darkening = false
    private var darkSeq = 0

    /**
     * Stop the picture itself from moving or being re-processed between frames.
     *
     * Applied to every request, locked or not, because none of it is ever wanted on a
     * tripod -- stabilisation exists to hide a moving camera, and this camera is
     * clamped down on purpose.
     */
    /**
     * Debug only: put optical stabilisation back ON, so the claim that turning it off
     * steadies a locked-off shot can be measured rather than asserted. Never set by
     * the app itself.
     */
    @Volatile var debugOisOn = false

    private fun applySteady(r: CaptureRequest.Builder) {
        // Every request on the fused zoom route has to carry the ratio, or the
        // logical camera falls back to its own default lens. Fused: the phone may
        // still switch the sensor underneath, and a lock may drift when it does.
        openRoute?.zoom?.let { r.set(CaptureRequest.CONTROL_ZOOM_RATIO, it) }
        if (canDisableOis) r.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
            if (debugOisOn) CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON
            else CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF)
        if (canDisableEis) r.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
            CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF)
        if (canDisableScene) r.set(CaptureRequest.CONTROL_SCENE_MODE,
            CameraMetadata.CONTROL_SCENE_MODE_DISABLED)
        if (canDisableEffect) r.set(CaptureRequest.CONTROL_EFFECT_MODE,
            CameraMetadata.CONTROL_EFFECT_MODE_OFF)
        // Set on every request, the still's included, so that nothing a vendor
        // template carries can light it for a shot or leave it burning after one.
        if (hasTorch) r.set(CaptureRequest.FLASH_MODE,
            if (torchLit) CameraMetadata.FLASH_MODE_TORCH else CameraMetadata.FLASH_MODE_OFF)
    }

    /** Light or put out the bash light. A press in flight puts it back itself when its frame lands. */
    fun setTorch(on: Boolean) {
        handler.post {
            torchWanted = on
            if (!darkening && !capturing) relight(on)
        }
    }

    private fun relight(on: Boolean, cb: CameraCaptureSession.CaptureCallback? = null) {
        if (torchLit == on && cb == null) return
        torchLit = on
        // A focus sweep, a lock being read and an auto-shoot run each own the
        // repeating request for a moment, and each puts the preview back through
        // restorePreview when it is done, which reads torchLit then.
        if (focusTimeout != null || abortLock != null || auto != null) return
        restorePreview(cb)
    }

    /**
     * Put the light out and wait until the camera's own frames say it is out, then
     * [go]. The torch is a request like any other: it goes dark only when a request
     * without it reaches the sensor, several frames after it is sent, so a still sent
     * at once would catch the light. Counted on frames, with a ceiling for a camera
     * that reports too little: with exposure on auto it also waits for exposure to
     * settle on the darker set, since the frame is taken in the dark.
     */
    private fun darkThen(go: () -> Unit) {
        val dseq = ++darkSeq
        darkening = true
        var dark = 0
        var done = false
        val finish = Runnable {
            if (done || dseq != darkSeq) return@Runnable
            done = true
            darkening = false
            lastDark = if (dark >= DARK_FRAMES) "frames" else "ceiling"
            Log.i("komadori", "bash light: dark for the shot after $dark frame(s), by $lastDark")
            go()
        }
        val cb = object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(cs: CameraCaptureSession, rq: CaptureRequest, t: TotalCaptureResult) {
                if (done || dseq != darkSeq) return
                if (rq.get(CaptureRequest.FLASH_MODE) == CameraMetadata.FLASH_MODE_TORCH) return
                dark++
                val settled = locked != null || t.get(CaptureResult.CONTROL_AE_STATE).let {
                    it == null || it == CaptureResult.CONTROL_AE_STATE_CONVERGED ||
                        it == CaptureResult.CONTROL_AE_STATE_LOCKED
                }
                if (dark >= DARK_FRAMES && settled) {
                    handler.removeCallbacks(finish)
                    finish.run()
                }
            }
        }
        handler.postDelayed(finish, DARK_CEILING_MS)
        relight(false, cb)
    }

    /** A human-readable list of what is actually being held fixed. */
    fun pinnedStageNames(): List<String> =
        // Key.name is "android.edge.mode", so the last segment is "mode" for nearly
        // all of them and the list read "mode mode mode aberrationMode mode mode".
        pinnableModes.map {
            when (it) {
                CaptureRequest.EDGE_MODE -> "EDGE"
                CaptureRequest.NOISE_REDUCTION_MODE -> "NOISE_REDUCTION"
                CaptureRequest.SHADING_MODE -> "SHADING"
                CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE -> "ABERRATION"
                CaptureRequest.DISTORTION_CORRECTION_MODE -> "DISTORTION"
                CaptureRequest.HOT_PIXEL_MODE -> "HOT_PIXEL"
                else -> it.name
            }
        } +
            listOfNotNull(
                if (canTonemapFast) "TONEMAP_MODE" else null,
                if (canDisableOis) "OPTICAL_STABILISATION_OFF" else null,
                if (canDisableEis) "VIDEO_STABILISATION_OFF" else null,
                if (canDisableScene) "SCENE_MODE_DISABLED" else null,
                if (canDisableEffect) "EFFECT_MODE_OFF" else null,
                if (canLockBlackLevel) "BLACK_LEVEL_LOCK" else null,
                if (canPinRawBoost) "POST_RAW_SENSITIVITY_BOOST" else null,
                locked?.colorTransform?.let { "COLOR_CORRECTION_TRANSFORM" },
                locked?.antibanding?.let { "AE_ANTIBANDING_MODE" },
            )

    // Written on the camera thread, read from the UI thread by the status line and
    // by every guard that asks whether the exposure is locked.
    @Volatile
    var locked: Locked? = null
        private set

    /**
     * The last values that were locked, kept after unlocking.
     *
     * Re-locking re-harvests, and the scene will have settled slightly differently:
     * measured on a real shoot, letting go of the lock and taking it again moved ISO
     * from 383 to 389 and mean brightness by about 1%. That is a visible step in the
     * middle of a film. This is what makes it possible to come back to exactly the
     * exposure the shoot started with instead.
     */
    @Volatile
    var lastLocked: Locked? = null
        private set

    /** Pin known values outright, without asking the scene again. */
    /**
     * @param onDone run on the camera thread once the change is really in force.
     *
     * These post now, so a caller that changed the lock and then repainted from
     * `locked` on the next line painted the state it had just left.
     */
    fun relock(l: Locked, onDone: ((Boolean) -> Unit)? = null) { handler.post {
        // pin() returns silently when the session is not up, so setting `locked`
        // first meant relock always reported success and always left the app
        // believing the exposure was pinned -- including when nothing was.
        if (session == null || device == null) {
            onDone?.invoke(false)
        } else when (CameraHold.restoreAs(lockKind, l.heldByCamera)) {
            LockKind.PINNED -> {
                locked = l
                lastLocked = l
                pin(l)
                onDone?.invoke(true)
            }
            // Put back as a new hold on the scene: pin() lets the exposure settle on
            // this session first. Not kept as lastLocked, since restoring "the exact
            // values the shoot began with" means nothing for a hold that measures
            // again. Pinned numbers kept for this lens id from another phone come
            // back as a hold too, never as numbers this lens may not honour.
            LockKind.CAMERA_HOLD -> {
                val h = if (l.heldByCamera) l else l.copy(awbGains = null, colorTransform = null,
                    postRawBoost = null, antibanding = null, heldByCamera = true)
                locked = h
                pin(h)
                onDone?.invoke(true)
            }
            LockKind.NONE -> onDone?.invoke(false)
        }
    } }

    var jpegSize: Size? = null
        private set

    /** Rotation stamped into saved frames so they open upright, set by the screen. */
    @Volatile
    var jpegOrientation: Int = 0

    private var activeArray: Rect? = null
    private var maxAfRegions = 0
    private var maxAeRegions = 0

    /** Closest focus this lens admits, in dioptres. 0 means fixed focus. */
    var minFocusDioptres: Float = 0f
        private set

    /**
     * Manual overrides layered on top of whatever the lock harvested. Null means
     * "keep what was harvested".
     */
    @Volatile
    private var focusOverride: Float? = null
    @Volatile
    private var exposureOverride: Long? = null
    @Volatile
    private var isoOverride: Int? = null

    /**
     * Warmth trim around the harvested white balance, -1..1.
     *
     * Absolute colour temperature is not what is wanted here. The lock has already
     * measured what the scene is; what drifts over an afternoon is the balance
     * moving warm or cool, and the useful control is a nudge relative to that rather
     * than a number to dial in from scratch.
     */
    @Volatile
    private var warmth: Float = 0f

    /**
     * Focus distance for a 0..1 slider position.
     *
     * Deliberately not linear. Focus is expressed in dioptres — reciprocal metres —
     * so a linear slider spends almost all its travel between 30cm and infinity and
     * gives a couple of pixels to the entire close range, which is the only part a
     * puppet animator uses.
     */
    fun focusForSlider(t: Float): Float {
        val max = minFocusDioptres
        if (max <= 0f) return 0f
        val curved = ((Math.pow(100.0, t.toDouble()) - 1.0) / 99.0).toFloat()
        return (curved * max).coerceIn(0f, max)
    }

    fun regionSupport() = "AF x$maxAfRegions AE x$maxAeRegions"

    /**
     * Focus once on a point, then hold whatever distance that found.
     *
     * A stop-motion rig does not want continuous autofocus — it wants to be told
     * where the subject is once, and then never to move again. So this runs a single
     * auto sweep, reads the distance the sensor settled on, and pins it like any
     * other manual value.
     *
     * @param nx,ny position in sensor-space normalised coordinates, 0..1
     */
    private var focusSeq = 0
    private var focusTimeout: Runnable? = null
    private var abortFocus: (() -> Unit)? = null

    /**
     * Put the repeating request back the way it was.
     *
     * focusAt drives the preview with CONTROL_MODE_AUTO to run one sweep, which
     * releases a locked exposure at the sensor. On success the lock was re-pinned; on
     * a failure or a timeout it was not, so the shoot carried on with the status line
     * claiming an exposure lock the camera was no longer holding.
     */
    private fun restorePreview(cb: CameraCaptureSession.CaptureCallback? = null) {
        val l = locked
        if (l != null) pin(l, cb) else resumeAuto(cb)
    }

    /**
     * Everything that touches the device or the session runs on the camera thread.
     *
     * capture(), open() and close() were moved there; these were not, so they went on
     * reading `device` and `session` from the UI thread while the camera thread was
     * closing them -- an IllegalStateException on the main looper, which is a dead app
     * rather than a failed frame.
     */
    fun focusAt(nx: Float, ny: Float, onDone: (Float?, String) -> Unit) {
        handler.post { focusAtNow(nx, ny, onDone) }
    }

    private fun focusAtNow(nx: Float, ny: Float, onDone: (Float?, String) -> Unit) {
        // A sweep replaces the repeating request, and an auto-shoot run is one.
        if (auto != null) return onDone(null, "busy with an auto-shoot run")
        val fseq = ++focusSeq
        val d = device ?: return onDone(null, "camera not open")
        val sess = session ?: return onDone(null, "no session")
        val preview = previewSurface ?: return onDone(null, "no preview")
        val arr = activeArray ?: return onDone(null, "no active array")

        val half = (minOf(arr.width(), arr.height()) * 0.075f).toInt().coerceAtLeast(50)
        val cx = (arr.left + nx * arr.width()).toInt()
        val cy = (arr.top + ny * arr.height()).toInt()
        val box = MeteringRectangle(
            Rect(
                (cx - half).coerceIn(arr.left, arr.right - 1),
                (cy - half).coerceIn(arr.top, arr.bottom - 1),
                (cx + half).coerceIn(arr.left + 1, arr.right),
                (cy + half).coerceIn(arr.top + 1, arr.bottom),
            ),
            MeteringRectangle.METERING_WEIGHT_MAX,
        )

        // createCaptureRequest is the call that throws once the device has died --
        // the null check above passes right up until onDisconnected is delivered, so
        // another app taking the camera leaves a live-looking handle that throws on
        // use. This runs on the camera HandlerThread, where an escape is uncaught and
        // kills the process mid-shoot. pin() and captureNow() were wrapped for exactly
        // this; these three were missed.
        val r = runCatching {
            val b = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            targetPreview(b, preview)
            b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
            b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
            // A camera's hold lasts only while every request asks for it. A sweep that
            // did not would let the exposure roam, and the hold put back after it would
            // be taken on whatever the sweep had metered.
            if (locked?.heldByCamera == true) {
                if (canAeLock) b.set(CaptureRequest.CONTROL_AE_LOCK, true)
                if (canAwbLock) b.set(CaptureRequest.CONTROL_AWB_LOCK, true)
            }
            if (maxAfRegions > 0) b.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(box))
            if (maxAeRegions > 0) b.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(box))
            applySteady(b)
            b
        }.getOrElse { return onDone(null, it.javaClass.simpleName) }

        var settled = false
        abortFocus = {
            if (!settled) { settled = true; onDone(null, "focus interrupted") }
        }
        val cb = object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(cs: CameraCaptureSession, rq: CaptureRequest, t: TotalCaptureResult) {
                if (settled) return
                val st = t.get(CaptureResult.CONTROL_AF_STATE)
                // A null AF state means the device does not report one; treat the
                // first result as good rather than waiting for something that will
                // never arrive.
                val done = st == null ||
                    st == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED ||
                    st == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED
                if (!done) return
                if (fseq != focusSeq) return
                settled = true
                focusTimeout?.let { handler.removeCallbacks(it) }
                focusTimeout = null
                val dist = t.get(CaptureResult.LENS_FOCUS_DISTANCE)
                val ok = st != CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED
                if (ok && dist != null) focusOverride = dist
                restorePreview()
                // A sweep the HAL says did NOT focus reports no distance at all. It
                // was returning the distance the lens happened to stop at, which the
                // caller then recorded as a successful lock.
                onDone(if (ok) dist else null, if (ok) "focused" else "could not focus there")
            }
        }

        runCatching {
            sess.setRepeatingRequest(r.build(), cb, handler)
            r.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
            sess.capture(r.build(), cb, handler)
        }.onFailure {
            // setRepeatingRequest can succeed and the trigger still throw, leaving the
            // callback live -- so without this the sweep answered twice.
            // The preview is put back and no timeout is armed: one armed here returned
            // at `settled` later and left focusTimeout set, and relight() treats a set
            // focusTimeout as a sweep still running, so the bash light stopped
            // switching and every lit shot waited out the dark ceiling.
            if (!settled) {
                settled = true
                focusTimeout?.let { handler.removeCallbacks(it) }
                focusTimeout = null
                restorePreview()
                onDone(null, "${it.javaClass.simpleName}")
            }
            return
        }

        // Do not wait for ever: some HALs simply never report a locked state. But do
        // not claim success either -- reporting the previously pinned distance made a
        // timed-out focus look like a focus that had happened.
        val t = Runnable {
            if (fseq != focusSeq || settled) return@Runnable
            settled = true
            // Cleared before the preview goes back, as the success path does: left
            // set, relight() went on believing a sweep owned the request.
            focusTimeout = null
            restorePreview()
            onDone(null, "focus did not settle")
        }
        focusTimeout = t
        handler.postDelayed(t, 3000)
    }

    /** The focus distance in force, in dioptres, or null if nothing has been set. */
    val focusDistance: Float? get() = focusOverride ?: locked?.focusDistance

    /**
     * Let focus go back to auto.
     *
     * The menu's "release it" cleared only the activity's flag, so the pin stayed on
     * every request -- and now that a pin survives a reopen, releasing it in the UI
     * left it applied for the rest of the session with nothing on screen saying so.
     */
    fun releaseFocus() { handler.post {
        focusOverride = null
        pendingFocus = null
        reapply()
    } }

    fun setFocus(distance: Float) { handler.post {
        // Supersedes anything staged for a reopen still in progress, which would
        // otherwise be re-applied over the top and leave the lens at the old distance
        // while the slider showed the new one.
        pendingFocus = null
        focusOverride = distance
        reapply()
    } }

    fun setWarmth(v: Float) { handler.post {
        warmth = v.coerceIn(-1f, 1f)
        reapply()
    } }

    fun warmthValue() = warmth

    fun setExposure(ns: Long?, iso: Int?) { handler.post {
        ns?.let { exposureOverride = clampExposure(it) }
        iso?.let { isoOverride = clampIso(it) }
        reapply()
    } }

    /**
     * The open lens's exposure-time and sensitivity ranges, null where not reported.
     *
     * The sliders cover fixed ranges, and the camera clamps a value outside its own
     * silently, so a 1 s shutter on a lens that stops at 1/4 s was recorded as 1 s and
     * the passes were worked out from it: the dark pass came out no darker than the
     * frame and the bright one four stops over it instead of two.
     */
    @Volatile private var exposureRange: LongRange? = null
    @Volatile private var isoRange: IntRange? = null

    /** [ns] as the open lens can actually take it. */
    fun clampExposure(ns: Long): Long = exposureRange?.let { ns.coerceIn(it) } ?: ns

    /** [iso] as the open lens can actually take it. */
    fun clampIso(iso: Int): Int = isoRange?.let { iso.coerceIn(it) } ?: iso

    /** Push the current pinned settings back into the repeating request. */
    private fun reapply() {
        // Falling back to auto matters rather than just returning: with exposure
        // unlocked, setFocus() had nothing to write to, so the manual focus slider
        // and every step of a focus pull silently did nothing.
        val l = locked
        if (l == null) resumeAuto() else pin(l)
    }

    /**
     * Let exposure go back to deciding for itself.
     *
     * A focus lock is a separate thing and survives: unlocking exposure to relight a
     * set should not also throw away a focus that was placed deliberately.
     */
    fun unlock(onDone: (() -> Unit)? = null) { handler.post {
        locked = null
        // resumeAuto below asks for no AE or AWB lock, which is what lets a camera's
        // hold go; a settle still running must not take it again afterwards.
        holdOn = null
        holdTakenOn = null
        holdSettleSeq++
        exposureOverride = null
        isoOverride = null
        // Warmth too. It was the one gated trim that survived an unlock while its
        // slider snapped back to centre reading "as measured", so the next lock
        // re-applied a colour shift the animator believed they had removed -- and
        // warmth is the one whose effect the status line does not show.
        warmth = 0f
        resumeAuto()
        onDone?.invoke()
    } }

    private fun resumeAuto(cb: CameraCaptureSession.CaptureCallback? = null) { runCatching {
        // An auto-shoot run owns the repeating request; what changed is applied when it ends.
        if (auto != null) return@runCatching
        val d = device ?: return@runCatching
        val s = session ?: return@runCatching
        val preview = previewSurface ?: return@runCatching
        val r = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
        targetPreview(r, preview)
        r.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        r.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
        r.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
        val f = focusOverride
        if (f != null) {
            // Focus was placed on purpose. Hold it even while exposure roams.
            r.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            r.set(CaptureRequest.LENS_FOCUS_DISTANCE, f)
        } else {
            r.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
        }
        applySteady(r)
        runCatching { s.setRepeatingRequest(r.build(), cb, handler) }
    } }

    /** Largest preview size that fits under [cap], matching the still aspect ratio. */
    private fun pickPreviewSize(chars: CameraCharacteristics, still: Size, cap: Int = 1920): Size {
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val target = still.width.toDouble() / still.height
        val sizes = map?.getOutputSizes(SurfaceTexture::class.java) ?: return Size(1280, 960)
        return sizes
            .filter { it.width <= cap }
            .filter { kotlin.math.abs(it.width.toDouble() / it.height - target) < 0.05 }
            .maxByOrNull { it.width.toLong() * it.height }
            ?: sizes.filter { it.width <= cap }.maxByOrNull { it.width.toLong() * it.height }
            ?: Size(1280, 960)
    }

    fun previewSizeFor(lens: Lens): Size {
        // Called from the UI thread while laying the preview out. It throws if the
        // camera service is unavailable or the id has gone, which on the main looper
        // is a dead app rather than a bad guess at a size.
        val chars = runCatching { cm.getCameraCharacteristics(lens.id) }.getOrNull()
            ?: return Size(1280, 960)
        val still = chosenJpeg(chars)
        return pickPreviewSize(chars, still)
    }

    private fun largestJpeg(chars: CameraCharacteristics): Size {
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        return map?.getOutputSizes(ImageFormat.JPEG)
            ?.maxByOrNull { it.width.toLong() * it.height } ?: Size(4096, 3072)
    }

    /** Every JPEG size a lens will shoot, largest first. */
    fun jpegSizesFor(lens: Lens): List<Size> {
        val chars = runCatching { cm.getCameraCharacteristics(lens.id) }.getOrNull()
            ?: return emptyList()
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        return map?.getOutputSizes(ImageFormat.JPEG)
            ?.sortedByDescending { it.width.toLong() * it.height } ?: emptyList()
    }

    /**
     * The size to shoot this lens at: what was asked for if it is on offer, and the
     * largest otherwise -- with the refusal recorded rather than swallowed.
     */
    private fun chosenJpeg(chars: CameraCharacteristics): Size {
        val want = captureSize ?: return largestJpeg(chars)
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val offered = map?.getOutputSizes(ImageFormat.JPEG) ?: emptyArray()
        val hit = offered.firstOrNull { it.width == want.width && it.height == want.height }
        if (hit != null) { captureSizeRefused = null; return hit }
        captureSizeRefused = want
        return largestJpeg(chars)
    }

    /** Set by release(); a device handed over after it is closed immediately. */
    @Volatile
    private var released = false

    /**
     * How the open lens was reached; read by capture for the DNG's metadata and by
     * every request for the zoom ratio. The order routes are tried in, and when the
     * next one is: LensRoutes.
     */
    private var openRoute: LensRoute? = null

    /**
     * Set while the open lens is reached by the fused zoom route, saying so; null on
     * every other route. For the screen: the phone may switch sensors under a fused
     * lens, so a lock on it is not the guarantee it is elsewhere.
     */
    @Volatile
    var fusedNote: String? = null
        private set

    /** Why this open lens writes no DNG though DNG is on, or null when it writes one. */
    @Volatile
    var dngRefused: String? = null
        private set

    /** Which open attempt is current, so a stale callback cannot answer for a new one. */
    private var openSeq = 0
    private var openTimeout: Runnable? = null

    /**
     * Bumped on the camera thread by every open() and close() the caller asks for.
     *
     * A failed route posts the next one, and anything the caller queued in the
     * meantime lands in front of it. Without this, an open(other lens) queued while
     * a route was failing was torn down by the retry, which then opened the old lens
     * under the new one's label; and a close() from onPause in that window was
     * followed by the retry opening the camera again behind a paused screen.
     */
    private var openRequest = 0

    @SuppressLint("MissingPermission")
    fun open(lens: Lens, preview: Surface, onReadyRaw: (Boolean, String) -> Unit) {
        handler.post { openRequest++; openNow(lens, preview, onReadyRaw) }
    }

    @SuppressLint("MissingPermission")
    private fun openNow(lens: Lens, preview: Surface, onReadyRaw: (Boolean, String) -> Unit, attempt: Int = 0) {
        // closeNow, not close(): already on the camera thread, and posting from here
        // would run the teardown AFTER the open it is meant to precede.
        closeNow()
        val seq = ++openSeq
        var answered = false
        val routes = LensRoutes.routesFor(lens)
        val route = routes[attempt]
        Log.i(Lenses.TAG, "lens ${lens.label}: route ${attempt + 1}/${routes.size}, $route")
        // A timeout is not retried by another route: it says another app holds the
        // camera, and its own close() is posted behind it, so a retry started now
        // would be torn down by it.
        var timedOut = false

        // openCamera can simply never call back -- another app holding the camera, or
        // a wedged HAL -- and there was nothing to say so: the screen sat on
        // "23mm - opening" over a black preview indefinitely, at the rig, with no
        // indication that anything was wrong. It could also answer more than once,
        // by way of onError arriving after a failed session configuration.
        val onReady: (Boolean, String) -> Unit = { ok, msg ->
            if (seq == openSeq && !answered) {
                answered = true
                openTimeout?.let { handler.removeCallbacks(it) }
                openTimeout = null
                val next = LensRoutes.nextAttempt(routes.size, attempt, ok, timedOut)
                if (next != null) {
                    // This way in failed before the camera ever worked: try the next.
                    // Posted, so whatever teardown the failing path does first has run.
                    Log.w(Lenses.TAG, "lens ${lens.label}: $route failed ($msg), trying ${routes[next]}")
                    val request = openRequest
                    handler.post {
                        if (released) return@post
                        if (request != openRequest) {
                            Log.i(Lenses.TAG, "lens ${lens.label}: retry dropped, a newer open or close came first")
                            return@post
                        }
                        openNow(lens, preview, onReadyRaw, next)
                    }
                } else {
                    if (ok && route.fused) {
                        Log.w(Lenses.TAG, "lens ${lens.label} opened FUSED: $route")
                    } else if (ok) {
                        Log.i(Lenses.TAG, "lens ${lens.label} opened: $route")
                    } else {
                        Log.w(Lenses.TAG, "lens ${lens.label}: $route failed ($msg)" +
                            if (timedOut) ", a timeout, not retried" else ", no route left")
                    }
                    onReadyRaw(ok, msg)
                }
            }
        }

        val timeout = Runnable {
            if (seq != openSeq || answered) return@Runnable
            Log.w("komadori", "camera open timed out")
            timedOut = true
            onReady(false, "camera did not open — is another app using it?")
            close()
        }
        openTimeout = timeout
        handler.postDelayed(timeout, 10_000)

        previewSurface = preview
        monitorRefused = false
        sessionMonitor = null
        val chars = runCatching { cm.getCameraCharacteristics(route.charsId) }.getOrElse {
            onReady(false, "cannot read ${lens.label}: ${it.javaClass.simpleName}")
            return
        }
        openRoute = route
        openCharsId = route.charsId
        fusedNote = if (route.fused) "${lens.label} fused (zoom ${"%.2f".format(java.util.Locale.US, route.zoom)}x)" else null
        discoverPinnableModes(chars)
        minFocusDioptres = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        exposureRange = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)?.let { it.lower..it.upper }
        isoRange = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)?.let { it.lower..it.upper }
        activeArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        // AF and AE region counts are advertised separately, and a lens can offer
        // one and not the other. Physical sub-cameras frequently report zero AF
        // regions, in which case the trigger still works, just centre-weighted.
        maxAfRegions = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0
        maxAeRegions = chars.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0
        // A focus placed on purpose survives a reopen of the same lens: it is the
        // same sensor looking at the same set, and the animator was told it would
        // stay. Without this, resuming from a pause handed the lens quietly back to
        // autofocus while the screen still said "focus locked" and refused taps --
        // so every frame of the rest of the shot was autofocused.
        val sameLens = openLens?.id == lens.id
        // Staged for startAutoPreview to apply -- but NOT cleared from focusOverride
        // here. Clearing it meant that an open which never reached startAutoPreview
        // (the device errored, the session failed to configure, the ten-second
        // timeout fired) lost the distance for good, while the screen went on saying
        // focus was locked and went on refusing taps.
        pendingFocus = if (sameLens) focusOverride else null
        if (!sameLens) focusOverride = null
        exposureOverride = null; isoOverride = null; warmth = 0f
        // Another sensor's exposure is not this one's; offering to restore it would
        // be offering nonsense.
        if (!sameLens) lastLocked = null
        val still = chosenJpeg(chars)
        jpegSize = still
        val reader = ImageReader.newInstance(still.width, still.height, ImageFormat.JPEG, 2)
        stillReader = reader
        openLens = lens

        // Through the zoom route the raw stream is the logical camera's, so that is
        // what has to offer RAW.
        val refusal = LensRoutes.rawRefusal(route, lens.hasRaw, lens.zoom?.hasRaw == true)
        dngRefused = if (dngEnabled) refusal else null
        if (dngEnabled && refusal != null && route.fused) Log.w(Lenses.TAG, "lens ${lens.label}: $refusal")
        rawReader = if (dngEnabled && refusal == null) {
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val rawSize = map?.getOutputSizes(ImageFormat.RAW_SENSOR)
                ?.maxByOrNull { it.width.toLong() * it.height }
            rawSize?.let { ImageReader.newInstance(it.width, it.height, ImageFormat.RAW_SENSOR, 2) }
        } else null

        try {
            cm.openCamera(route.openId, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) {
                    if (released) { runCatching { d.close() }; return }
                    if (seq != openSeq) {
                        // A newer open replaced this one while it was in flight.
                        // Installing this device now would leak it and consume the
                        // focus staged for the open that actually matters.
                        runCatching { d.close() }
                        return
                    }
                    device = d
                    configure(seq, d, preview, reader, onReady)
                }
                override fun onDisconnected(d: CameraDevice) { failOpen(seq, d, "camera disconnected", onReady) }
                override fun onError(d: CameraDevice, e: Int) { failOpen(seq, d, "camera error $e", onReady) }
            }, handler)
        } catch (e: Exception) {
            // openCamera documents SecurityException and IllegalArgumentException, and
            // throws UnsupportedOperationException on some devices for a physical id.
            onReady(false, "${e.javaClass.simpleName}: ${e.message}")
            // Both readers were made for this open and nothing else closes them. On
            // the last route they stayed open until the next open or close.
            if (seq == openSeq) closeNow()
        }
    }

    /**
     * A dead camera must leave no usable handle behind.
     *
     * Closing the device but leaving the field set meant every later guard passed and
     * the next shutter press threw on a closed device rather than reporting it.
     */
    /**
     * Set by the activity, to say a camera was lost after it had been working.
     *
     * onReady only answers once, so a disconnect arriving after a successful open
     * called it and it did nothing: the preview froze, every shutter press reported
     * "capture failed", and nothing said the camera had been taken away.
     */
    @Volatile
    var onCameraLost: ((String) -> Unit)? = null

    private fun failOpen(seq: Int, d: CameraDevice, msg: String, onReady: (Boolean, String) -> Unit) {
        runCatching { d.close() }
        // A disconnect belonging to a superseded attempt must not tear down the
        // camera that replaced it. And closeNow rather than close(): this is already
        // on the camera thread, so posting would run the teardown after whatever is
        // queued in front of it -- including a newer open's onOpened.
        if (seq != openSeq) return
        val wasWorking = session != null
        // Answer FIRST. closeNow bumps openSeq, and the onReady wrapper only fires
        // while seq still matches -- so tearing down first swallowed the very message
        // this exists to send, and cancelled the open timeout that would otherwise
        // have caught it. The screen sat on "75mm - opening" over a black preview for
        // ever, with every shutter press answering "capture failed".
        onReady(false, msg)
        closeNow()
        if (wasWorking) onCameraLost?.invoke(msg)
    }

    private fun configure(
        seq: Int, d: CameraDevice, preview: Surface, reader: ImageReader,
        onReady: (Boolean, String) -> Unit,
        withMonitor: Boolean = wantMonitor(),
    ) {
        // Without the monitor, exactly as before it existed.
        fun withoutMonitor(why: String) {
            Log.i("komadori", "the monitor is left out: $why")
            monitorRefused = true
            configure(seq, d, preview, reader, onReady, withMonitor = false)
        }
        try {
            // Through a logical camera, every stream is pinned to the one sensor,
            // so the lens never hands off to another mid-film.
            val physical = openRoute?.physical
            fun out(s: Surface) = OutputConfiguration(s).apply { physical?.let { setPhysicalCameraId(it) } }
            val outputs = buildList {
                add(previewOut(preview, withMonitor))
                add(out(reader.surface))
                rawReader?.let { add(out(it.surface)) }
            }
            val config = SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR, outputs, executor,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        if (seq != openSeq) {
                            // Configured for an open that has already been replaced.
                            // Installing it would leave a session belonging to a
                            // closed device where the next capture will find it.
                            runCatching { s.close() }
                            return
                        }
                        session = s
                        sessionMonitor = if (withMonitor) monitorSurface else null
                        startAutoPreview(d, s, preview)
                        onReady(true, "ready")
                    }
                    override fun onConfigureFailed(s: CameraCaptureSession) {
                        runCatching { s.close() }
                        if (withMonitor && seq == openSeq) { withoutMonitor("the session failed"); return }
                        onReady(false, "session config failed")
                        // The device and both readers are still open and nothing else
                        // will close them: the failure path answered the caller and
                        // then leaked the camera, so a later open found it in use.
                        if (seq == openSeq) closeNow()
                    }
                })
            if (withMonitor && runCatching { d.isSessionConfigurationSupported(config) }.getOrNull() == false) {
                withoutMonitor("the camera says it cannot share its preview")
                return
            }
            d.createCaptureSession(config)
        } catch (e: Exception) {
            if (withMonitor && seq == openSeq) { withoutMonitor(e.javaClass.simpleName); return }
            onReady(false, "${e.javaClass.simpleName}: ${e.message}")
            // The device is open and installed, and the readers with it. A session
            // refused outright (setPhysicalCameraId naming a sensor the logical camera
            // will not stream is the likely one) left the camera held on the last
            // route, so the next open of any lens found it in use.
            if (seq == openSeq) closeNow()
        }
    }

    /** Carried across a reopen of the same lens; see open(). */
    private var pendingFocus: Float? = null

    /** Auto exposure, so the scene can settle -- but not auto focus, if one was set. */
    private fun startAutoPreview(d: CameraDevice, s: CameraCaptureSession, preview: Surface) {
        // createCaptureRequest is the call that throws once the device has died --
        // the null check above passes right up until onDisconnected is delivered, so
        // another app taking the camera leaves a live-looking handle that throws on
        // use. This runs on the camera HandlerThread, where an escape is uncaught and
        // kills the process mid-shoot. pin() and captureNow() were wrapped for exactly
        // this; these three were missed.
        // Nothing to report here: this runs on the way back from a session being
        // configured, and a device that died in that window is already on its way to
        // onDisconnected, which says so properly.
        runCatching {
        val r = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
        targetPreview(r, preview)
        r.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        r.set(CaptureRequest.CONTROL_AE_LOCK, false)
        r.set(CaptureRequest.CONTROL_AWB_LOCK, false)
        // pendingFocus is what was staged for this reopen; focusOverride is a newer
        // distance set while it was in flight. Reading only the staged one meant
        // setFocus clearing it removed the pin altogether rather than replacing it,
        // and the reopened preview came back on autofocus while the chip said locked.
        (pendingFocus ?: focusOverride)?.let {
            focusOverride = it
            r.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            r.set(CaptureRequest.LENS_FOCUS_DISTANCE, it)
        }
        pendingFocus = null
        applySteady(r)
        s.setRepeatingRequest(r.build(), null, handler)
        }
    }

    /**
     * Harvest-then-pin. Let auto settle, lock it, read back what the sensor actually
     * applied, then drive every subsequent frame from those literal numbers with the
     * auto algorithms switched off entirely. Asking for CONTROL_MODE_OFF cold gives
     * you a guess; this gives you the exposure the scene really wanted.
     */
    fun lockExposure(onLocked: (Locked?) -> Unit) {
        handler.post { lockExposureNow(onLocked) }
    }

    private var lockSeq = 0
    private var lockTimeout: Runnable? = null
    private var abortLock: (() -> Unit)? = null

    private fun lockExposureNow(onLocked: (Locked?) -> Unit) {
        if (auto != null) return onLocked(null)
        val d = device ?: return onLocked(null)
        val s = session ?: return onLocked(null)
        val preview = previewSurface ?: return onLocked(null)
        // A lens with neither manual control nor a lock of the camera's own has
        // nothing that would hold, and says it could not lock, as it always has.
        val kind = lockKind
        if (kind == LockKind.NONE) return onLocked(null)
        val hold = kind == LockKind.CAMERA_HOLD

        // The only in-flight operation here that had neither a timeout nor an abort.
        // Anything that replaces the repeating request -- a tap to focus arriving
        // before three settled frames do -- silently killed the harvest callback, and
        // the screen was left reading "locking..." with no lock and no message.
        val lseq = ++lockSeq
        var answered = false
        val answer: (Locked?) -> Unit = { v ->
            if (lseq == lockSeq && !answered) {
                answered = true
                lockTimeout?.let { handler.removeCallbacks(it) }
                lockTimeout = null
                abortLock = null
                // The harvest drives the preview with AE and AWB LOCKED to let it
                // settle. On success pin() replaces that request; on a failure or a
                // timeout nothing did, so the preview stayed locked to whatever the
                // scene happened to be at that moment, for the rest of the session,
                // with the app reporting itself unlocked.
                if (v == null) restorePreview()
                onLocked(v)
            }
        }
        abortLock = { answer(null) }
        val t = Runnable { answer(null) }
        lockTimeout = t
        handler.postDelayed(t, 4000)

        // createCaptureRequest is the call that throws once the device has died --
        // the null check above passes right up until onDisconnected is delivered, so
        // another app taking the camera leaves a live-looking handle that throws on
        // use. This runs on the camera HandlerThread, where an escape is uncaught and
        // kills the process mid-shoot. pin() and captureNow() were wrapped for exactly
        // this; these three were missed.
        val r = runCatching {
            val b = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            targetPreview(b, preview)
            b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
            // A camera's hold is taken only once exposure has settled, and asking for
            // the lock now would freeze it where it stands; pin() asks for it after.
            b.set(CaptureRequest.CONTROL_AE_LOCK, !hold)
            b.set(CaptureRequest.CONTROL_AWB_LOCK, !hold)
            b
        // answer(), not a bare return: the timeout is already posted and the abort is
        // already installed, so leaving without answering strands the screen on
        // "locking..." with nothing to retry.
        }.getOrElse { answer(null); return }
        // Let exposure settle, but not focus. Leaving AF free during the harvest let
        // it hunt, and the distance it happened to land on was then recorded as the
        // locked focus -- quietly replacing one the animator had placed deliberately.
        focusOverride?.let {
            r.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            r.set(CaptureRequest.LENS_FOCUS_DISTANCE, it)
        }
        applySteady(r)

        var settled = 0
        var harvested = false
        runCatching {
            s.setRepeatingRequest(r.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(cs: CameraCaptureSession, req: CaptureRequest, res: TotalCaptureResult) {
                    val aeState = res.get(CaptureResult.CONTROL_AE_STATE)
                    val ready = if (hold) CameraHold.settled(aeState)
                        else aeState == null || aeState == CaptureResult.CONTROL_AE_STATE_LOCKED ||
                        aeState == CaptureResult.CONTROL_AE_STATE_CONVERGED
                    if (harvested) return
                    // A harvest already answered -- timed out, aborted by an auto-shoot
                    // run or a close -- must not go on to set the lock: the caller was
                    // told there is none, and a result still in flight would pin one
                    // with no record of it written.
                    if (lseq != lockSeq || answered) return
                    if (!ready) return
                    // A couple of settled frames before believing the numbers.
                    if (++settled < 3) return

                    if (hold) {
                        // No numbers are needed, and a camera without manual control
                        // may not report them: kept only to be shown and written down.
                        harvested = true
                        val out = Locked(
                            res.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L,
                            res.get(CaptureResult.SENSOR_SENSITIVITY) ?: 0,
                            focusOverride ?: (res.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: 0f),
                            null, heldByCamera = true)
                        locked = out
                        // Settled on this session just now, so pin() locks it at once.
                        holdOn = cs
                        pin(out)
                        answer(out)
                        return
                    }

                    // Read BEFORE claiming the harvest. Setting the flag first meant a
                    // result missing either value returned without answering and
                    // without leaving anything to try again, so the screen read
                    // "locking..." for ever.
                    val exp = res.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: return
                    val iso = res.get(CaptureResult.SENSOR_SENSITIVITY) ?: return
                    harvested = true
                    val focus = res.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: 0f
                    val gains = res.get(CaptureResult.COLOR_CORRECTION_GAINS)
                    // Harvested rather than chosen, exactly like exposure: what the
                    // scene actually settled on is the thing worth holding.
                    val xform = res.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)
                    val boost = res.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST)
                    val band = res.get(CaptureResult.CONTROL_AE_ANTIBANDING_MODE)

                    // A deliberate focus outranks whatever the sensor reports.
                    val out = Locked(exp, iso, focusOverride ?: focus, gains, xform, boost, band)
                    locked = out
                    lastLocked = out
                    pin(out)
                    answer(out)
                }
            }, handler)
        }.onFailure { answer(null) }
    }

    /** Every frame from here is driven by literal values, with auto switched off. */
    private fun pin(l: Locked, cb: CameraCaptureSession.CaptureCallback? = null) { runCatching {
        // Wrapped whole. Only setRepeatingRequest was guarded, and it is
        // createCaptureRequest that throws on a device closed since the null check
        // two lines above it.
        // An auto-shoot run owns the repeating request; what changed is applied when it ends.
        if (auto != null) return@runCatching
        val d = device ?: return@runCatching
        val s = session ?: return@runCatching
        val preview = previewSurface ?: return@runCatching
        if (l.heldByCamera && holdOn !== s) { settleThenHold(d, s, preview, l, cb); return@runCatching }
        holdSettleSeq++
        val r = d.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
        targetPreview(r, preview)
        applyLock(r, l)
        val sent = runCatching { s.setRepeatingRequest(r.build(), cb, handler) }.isSuccess
        holdTakenOn = if (sent && l.heldByCamera) s else null
    } }

    /**
     * A camera's hold put on a session it has not been taken on: the camera's own
     * exposure runs until it has settled on the scene, then the hold is asked for.
     *
     * Not for ever: a camera that never reports a settled exposure is held where it
     * has got to after a moment and a half, which is still better than letting it
     * roam. Given up without holding if anything else has changed the camera since.
     */
    private fun settleThenHold(
        d: CameraDevice, s: CameraCaptureSession, preview: Surface, l: Locked,
        cb: CameraCaptureSession.CaptureCallback?,
    ) {
        val hseq = ++holdSettleSeq
        holdTakenOn = null
        val r = runCatching {
            d.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).also {
                targetPreview(it, preview)
                applyHold(it, l, holding = false)
            }.build()
        }.getOrElse { return }
        var done = false
        var seen = 0
        var steady = 0
        lateinit var deadline: Runnable
        fun finish() {
            if (done) return
            done = true
            handler.removeCallbacks(deadline)
            // A newer pin, an unlock, a close, a new session, a focus sweep, a lock
            // being taken or an auto-shoot run each own the camera now.
            if (hseq != holdSettleSeq || session !== s || locked !== l || auto != null ||
                focusTimeout != null || abortLock != null) return
            holdOn = s
            pin(l, cb)
        }
        deadline = Runnable { finish() }
        handler.postDelayed(deadline, 1500)
        runCatching {
            s.setRepeatingRequest(r, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(cs: CameraCaptureSession, rq: CaptureRequest, res: TotalCaptureResult) {
                    // The caller's callback hears these frames too. The bash light
                    // counts dark frames on it, and before the hold is taken these are
                    // the only frames there are; left out, a lit shot just after a
                    // reopen waited out the whole ceiling, or for ever if the hold
                    // was then given up.
                    cb?.onCaptureCompleted(cs, rq, res)
                    if (done || hseq != holdSettleSeq) return
                    seen++
                    steady = if (CameraHold.settled(res.get(CaptureResult.CONTROL_AE_STATE))) steady + 1 else 0
                    // The first frames of a new session are not yet the scene's.
                    if (seen >= 4 && steady >= 3) finish()
                }
            }, handler)
        }.onFailure { done = true; handler.removeCallbacks(deadline) }
    }

    private fun warmed(g: RggbChannelVector, w: Float): RggbChannelVector {
        val k = 1f + w * 0.35f
        return RggbChannelVector(g.red * k, g.greenEven, g.greenOdd, g.blue / k)
    }

    private fun applyLock(r: CaptureRequest.Builder, l: Locked) {
        if (l.heldByCamera) { applyHold(r, l, holding = true); return }
        r.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_OFF)
        r.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
        r.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_OFF)
        r.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
        r.set(CaptureRequest.SENSOR_EXPOSURE_TIME, exposureOverride ?: l.exposureNs)
        r.set(CaptureRequest.SENSOR_SENSITIVITY, isoOverride ?: l.iso)
        r.set(CaptureRequest.LENS_FOCUS_DISTANCE, focusOverride ?: l.focusDistance)
        l.awbGains?.let { g ->
            r.set(CaptureRequest.COLOR_CORRECTION_MODE, CameraMetadata.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX)
            // Warm by lifting red and dropping blue, and the reverse to cool. Applied
            // symmetrically so overall exposure does not shift with colour.
            r.set(CaptureRequest.COLOR_CORRECTION_GAINS, warmed(g, warmth))
            // TRANSFORM_MATRIX mode uses the gains AND the matrix. Supplying only the
            // gains left the matrix to the device to keep re-deciding.
            l.colorTransform?.let { r.set(CaptureRequest.COLOR_CORRECTION_TRANSFORM, it) }
        }
        if (canLockBlackLevel) r.set(CaptureRequest.BLACK_LEVEL_LOCK, true)
        if (canPinRawBoost) l.postRawBoost?.let {
            r.set(CaptureRequest.CONTROL_POST_RAW_SENSITIVITY_BOOST, it)
        }
        l.antibanding?.let { r.set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, it) }
        applyStages(r)
        applySteady(r)
    }

    /**
     * A camera's own hold: its exposure and colour on auto, locked where they are when
     * [holding], with focus where it was put. Every request has to ask for the lock,
     * stills included, or the camera lets it go. The Shutter, ISO and Warmth trims do
     * not apply: there are no numbers here for them to move.
     */
    private fun applyHold(r: CaptureRequest.Builder, l: Locked, holding: Boolean) {
        r.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        r.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
        r.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
        if (canAeLock) r.set(CaptureRequest.CONTROL_AE_LOCK, holding)
        if (canAwbLock) r.set(CaptureRequest.CONTROL_AWB_LOCK, holding)
        // Focus as the unlocked preview has it. A lens here has no manual sensor
        // control, so a distance is not promised to be honoured, and some lenses go to
        // a default spot under AF_MODE_OFF: setting the distance the hold happened to
        // read would move the lens on Lock or after a reopen. Auto focus with no
        // trigger leaves the lens where it is. A distance placed on purpose is set as
        // the unlocked preview sets it, so the hold changes nothing about focus.
        val f = focusOverride
        if (f != null) {
            r.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            r.set(CaptureRequest.LENS_FOCUS_DISTANCE, f)
        } else {
            r.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
        }
        applyStages(r)
        applySteady(r)
    }

    /**
     * The adaptive stages, fixed.
     *
     * These belong to every frame, not only a locked one. They lived inside
     * applyLock, so an unlocked still was taken with whatever the vendor's
     * STILL_CAPTURE template asks for -- a different sharpening and noise-reduction
     * pass from the one the preview was showing.
     */
    private fun applyStages(r: CaptureRequest.Builder) {
        // Frame-to-frame consistency beats per-frame prettiness: adaptive stages
        // are the ones that make two identical scenes render differently. FAST is
        // chosen not because it is fastest but because it is a fixed algorithm —
        // what matters is that the same input yields the same output every time.
        r.set(CaptureRequest.CONTROL_ENABLE_ZSL, false)
        for (key in pinnableModes) {
            val mode = when (key) {
                CaptureRequest.EDGE_MODE -> CameraMetadata.EDGE_MODE_FAST
                CaptureRequest.NOISE_REDUCTION_MODE -> CameraMetadata.NOISE_REDUCTION_MODE_FAST
                CaptureRequest.SHADING_MODE -> CameraMetadata.SHADING_MODE_FAST
                CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE -> CameraMetadata.COLOR_CORRECTION_ABERRATION_MODE_FAST
                CaptureRequest.DISTORTION_CORRECTION_MODE -> CameraMetadata.DISTORTION_CORRECTION_MODE_FAST
                CaptureRequest.HOT_PIXEL_MODE -> CameraMetadata.HOT_PIXEL_MODE_FAST
                else -> continue
            }
            r.set(key, mode)
        }
        // Tonemap is the other per-frame variable, and it only becomes settable when
        // the device admits MANUAL_POST_PROCESSING — which every rear lens here does,
        // but not every lens on every phone, so it too waits for FAST to be offered.
        if (canTonemapFast) r.set(CaptureRequest.TONEMAP_MODE, CameraMetadata.TONEMAP_MODE_FAST)
    }

    /**
     * One frame, at full sensor resolution, using whatever is currently pinned.
     *
     * When DNG is on, the JPEG and the raw come from the same shutter, and the DNG
     * needs the capture result as well as the image — DngCreator will not write
     * without the metadata that describes how that exact frame was exposed.
     */
    /** True while a capture is outstanding; a second press is ignored, not queued. */
    @Volatile
    private var capturing = false

    /**
     * True while a shot is in flight. An unattended interval run asks before firing:
     * capture() answers a second request by dropping it, which is right for a
     * double-press and wrong for a timer, where it would silently cost a frame.
     */
    val isCapturing: Boolean get() = capturing || captureRequested

    /**
     * A capture asked for but not yet begun.
     *
     * capture() posts now, so it no longer sets the in-flight guard before returning.
     * The interval timer asks isCapturing to decide whether to wait, saw false for a
     * request already on its way, fired a second one, and had it hard-dropped by the
     * guard without counting it as a slot it failed to fill.
     */
    @Volatile
    private var captureRequested = false

    /**
     * Which capture the callbacks in flight belong to.
     *
     * Every capture registers fresh listeners on readers that outlive it, so a shot
     * that was given up on can still deliver a buffer -- straight into the *next*
     * capture's listener, which had no way to tell that the photograph it just
     * received is of the previous moment. Each capture takes a number and every
     * callback checks it, so a late arrival is discarded instead of being filed as
     * the wrong frame.
     */
    private var captureSeq = 0

    /**
     * Newest buffer timestamp seen, so an older one can be recognised as leftover.
     *
     * Reset whenever the camera closes, and therefore on every open. Sensor timestamps
     * are only comparable within one open session -- this device reports
     * SENSOR_INFO_TIMESTAMP_SOURCE UNKNOWN, an arbitrary monotonic clock, and nothing
     * promises the same timebase across a different physical camera. Carried across, a
     * legitimate first frame on a lens whose clock reads lower would look stale and be
     * discarded, and so would every frame after it. Leftover buffers only exist within
     * a session anyway, which is exactly the scope this now has.
     */
    @Volatile
    private var lastBufferStamp = 0L

    /**
     * Give up on a capture, and remember how far the clock had got.
     *
     * The staleness rule compares against the newest buffer SEEN, and a capture that
     * was abandoned is by definition one whose buffer never arrived -- so it left the
     * bar where the last successful frame put it, and its own straggler, arriving
     * later with a newer timestamp, did not look stale at all. It was then accepted as
     * the next frame's photograph: the puppet in its previous pose, saved as the move.
     * Recording the shutter timestamp of a capture being given up on closes that, and
     * it is the case the rule was written for in the first place.
     */
    private fun giveUpOn(startedAt: Long) {
        if (startedAt > 0L) lastBufferStamp = maxOf(lastBufferStamp, startedAt)
    }

    /**
     * How to tell an outstanding capture it will never finish.
     *
     * close() orphaned in-flight callbacks by bumping the token, which stopped them
     * doing harm but also meant nothing ever answered: the shutter had been pressed,
     * the frame never appeared, and no message said why.
     */
    private var abortCapture: (() -> Unit)? = null

    /**
     * Take and release everything a reader is holding.
     *
     * A reader with all its buffers held stops delivering entirely, and after a
     * timeout the abandoned shot's buffer is still sitting in there. Clearing it
     * before a new capture is what stops the next frame being the last one's
     * picture.
     */
    private fun drain(r: ImageReader) {
        while (true) {
            val i = runCatching { r.acquireNextImage() }.getOrNull() ?: break
            // Note what was thrown away, or a later straggler from the same abandoned
            // capture would not look old enough to reject.
            val t = runCatching { i.timestamp }.getOrDefault(0L)
            if (t > 0L) lastBufferStamp = maxOf(lastBufferStamp, t)
            runCatching { i.close() }
        }
    }

    fun capture(onFrame: (jpeg: ByteArray?, dng: ByteArray?) -> Unit) {
        captureRequested = true
        handler.post {
            // A second press while the light goes dark is a double press, dropped as
            // captureNow drops one during a capture.
            if (darkening) return@post onFrame(null, null)
            // The plain path puts the light right as well once its frame is in: a
            // switch made while it was in flight was only recorded (setTorch waits
            // for a capture), and nothing else ever lit it.
            if (!torchLit || capturing || auto != null) return@post captureNow { jpeg, dng ->
                if (torchLit != torchWanted && !darkening && !capturing) relight(torchWanted)
                onFrame(jpeg, dng)
            }
            darkThen {
                captureNow { jpeg, dng ->
                    // Lit again once the frame is in hand, whatever became of it.
                    relight(torchWanted)
                    onFrame(jpeg, dng)
                }
            }
        }
    }

    private fun captureNow(onFrame: (jpeg: ByteArray?, dng: ByteArray?) -> Unit) {
        captureRequested = false
        // The still stream is not part of the session while an auto-shoot run records.
        if (auto != null) return onFrame(null, null)
        // Overlapping captures replaced each other's ImageReader listeners, so one
        // frame's picture was delivered as the other's and the frame in between got
        // nothing. A stop-motion shutter is a deliberate act; dropping a double-press
        // is right, and queueing would only hide the rig being knocked.
        if (capturing) return onFrame(null, null)
        capturing = true
        val d = device ?: run { capturing = false; return onFrame(null, null) }
        val s = session ?: run { capturing = false; return onFrame(null, null) }
        val reader = stillReader ?: run { capturing = false; return onFrame(null, null) }
        val raw = rawReader
        val route = openRoute
        val chars = (route?.charsId ?: openLens?.id)?.let { runCatching { cm.getCameraCharacteristics(it) }.getOrNull() }

        val seq = ++captureSeq
        abortCapture = null

        // Start from a clean slate: no buffer left by an abandoned shot, and no raw
        // Image held over from the last one.
        handler.removeCallbacks(captureWatchdog)
        drain(reader)
        raw?.let { drain(it) }
        runCatching { rawImage?.close() }
        rawImage = null

        var jpeg: ByteArray? = null
        var result: TotalCaptureResult? = null
        var delivered = false
        var rawLost = false
        // Anything at or before this belongs to a capture that is already over.
        val staleAtOrBefore = lastBufferStamp
        /*
         * The sensor timestamp the HAL says this capture began at.
         *
         * Measured before being trusted, because rejecting on a timestamp that did not
         * agree would discard every frame and the app would silently stop capturing.
         * On this device they agree exactly: across four real captures the image
         * timestamp, the onCaptureStarted timestamp and SENSOR_TIMESTAMP in the result
         * were the same value every time.
         */
        var startedAt = -1L

        // The three pieces land independently; emit once all the expected ones have.
        fun tryEmit() {
            if (seq != captureSeq || delivered) return
            if (jpeg == null) return
            if (raw != null && !rawLost && (rawImage == null || result == null)) return
            delivered = true
            handler.removeCallbacks(captureWatchdog)
            // Take the buffer before anything else can reach it. Releasing the
            // in-flight guard here, with DngCreator about to read ~25MB out of this
            // Image over several hundred milliseconds, let the NEXT capture -- or
            // close() -- free it mid-write: the DNG came back null and the frame was
            // saved as a lone JPEG with no message at all.
            var dngBytes: ByteArray? = null
            val img = rawImage
            rawImage = null
            // Through a logical camera the sensor's own result describes the raw
            // frame; the logical one may not match the characteristics given.
            // On the fused zoom route there is no pinned sensor and so no physical
            // result: the logical camera's characteristics and result describe the
            // raw, which is only written when that camera offers RAW (openNow).
            val res = result?.let { r -> route?.physical?.let { r.physicalCameraTotalResults[it] } ?: r }
            if (raw != null && img != null && res != null && chars != null) {
                dngBytes = runCatching {
                    val out = ByteArrayOutputStream()
                    DngCreator(chars, res).use {
                        it.setOrientation(exifOrientationFor(jpegOrientation))
                        it.writeImage(out, img)
                    }
                    out.toByteArray()
                }.onFailure { Log.e("komadori", "dng failed", it) }.getOrNull()
            }
            img?.close()
            val shot = jpeg
            val l = locked
            val stops = passStops
            // Not under a camera's hold: a pass is the lock's own numbers, moved.
            if (stops > 0 && l != null && !l.heldByCamera && auto == null) {
                // The passes, in the same press: the frame is handed over only once
                // they are in, so nothing can be shot or moved between them.
                val baseNs = exposureOverride ?: l.exposureNs
                val baseIso = isoOverride ?: l.iso
                val time = chars?.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)?.let { it.lower..it.upper }
                val gain = chars?.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)?.let { it.lower..it.upper }
                val (dNs, dIso) = Passes.settings(baseNs, baseIso, -stops, time, gain)
                val (bNs, bIso) = Passes.settings(baseNs, baseIso, stops, time, gain)
                var handed = false
                fun handOver(dark: ByteArray?, bright: ByteArray?) {
                    if (handed) return
                    handed = true
                    if (seq == captureSeq) abortCapture = null
                    lastPasses = PassShots(dark, bright)
                    // Only now is it safe to say another capture may start.
                    capturing = false
                    onFrame(shot, dngBytes)
                }
                // The frame is already taken, so a camera closing during its passes
                // hands it over at once, without them. closeNow's abort did nothing
                // once the frame was delivered here, so the frame sat for up to the
                // pass watchdog and was filed into whatever film was open by then.
                abortCapture = { handOver(null, null) }
                capturePass(seq, d, s, reader, l, dNs, dIso) { dark ->
                    capturePass(seq, d, s, reader, l, bNs, bIso) { bright ->
                        handOver(dark, bright)
                    }
                }
            } else {
                lastPasses = null
                // Only now is it safe to say another capture may start.
                capturing = false
                onFrame(shot, dngBytes)
            }
        }

        reader.setOnImageAvailableListener({ rd ->
            // Always take and release the buffer, even when it belongs to a capture
            // already given up on, or the reader fills and delivers nothing again.
            var stamp = -1L
            val bytes = rd.acquireNextImage()?.use { i ->
                stamp = i.timestamp
                val buf = i.planes[0].buffer
                ByteArray(buf.remaining()).also { buf.get(it) }
            }
            // A buffer that arrives after the NEXT capture has begun is handed to
            // that capture's listener, whose seq matches, and was accepted as its
            // photograph -- the same class as the bug that once delivered one frame's
            // picture as another's. The sensor timestamp settles which capture a
            // buffer belongs to. Only a definite mismatch is rejected: if the start
            // timestamp is not known yet there is nothing to compare against, and
            // discarding on a guess would lose real frames.
            // Two rules, because one is not enough.
            //
            // Strictly positive on both sides: a HAL that leaves the buffer timestamp
            // at zero would otherwise look like a definite mismatch on every frame and
            // the shutter would die silently -- the exact outcome this guard exists to
            // avoid, undone by writing >= where > was meant.
            //
            // And a buffer older than the newest one already seen belongs to an
            // earlier capture whatever else is true. That is what covers the window
            // before onCaptureStarted has run, which is precisely when a leftover
            // buffer from an abandoned capture actually arrives.
            if (stamp > 0L && stamp <= staleAtOrBefore) {
                Log.w("komadori", "discarded a JPEG left over from an earlier capture")
                return@setOnImageAvailableListener
            }
            if (stamp > 0L) lastBufferStamp = maxOf(lastBufferStamp, stamp)
            if (startedAt > 0L && stamp > 0L && stamp != startedAt) {
                Log.w("komadori", "discarded a JPEG from another capture")
                return@setOnImageAvailableListener
            }
            if (seq != captureSeq || bytes == null) return@setOnImageAvailableListener
            jpeg = bytes
            tryEmit()
        }, handler)

        raw?.setOnImageAvailableListener({ rd ->
            val i = rd.acquireNextImage()
            if (seq != captureSeq) { runCatching { i?.close() }; return@setOnImageAvailableListener }
            if (i != null && i.timestamp > 0L && i.timestamp <= staleAtOrBefore) {
                Log.w("komadori", "discarded a raw left over from an earlier capture")
                runCatching { i.close() }
                return@setOnImageAvailableListener
            }
            if (i != null && i.timestamp > 0L) lastBufferStamp = maxOf(lastBufferStamp, i.timestamp)
            if (i != null && startedAt > 0L && i.timestamp > 0L && i.timestamp != startedAt) {
                Log.w("komadori", "discarded a raw from another capture")
                runCatching { i.close() }
                return@setOnImageAvailableListener
            }
            // Close anything already held before taking the next, or the reader's two
            // buffers are exhausted and every later capture silently yields nothing.
            runCatching { rawImage?.close() }
            rawImage = i
            tryEmit()
        }, handler)

        // A capture can fail, be aborted, or simply never produce a buffer. Without a
        // failure path and a watchdog the callback is never called at all, and the
        // shutter appears dead with no message.
        captureWatchdog = Runnable {
            if (seq != captureSeq || delivered) return@Runnable
            delivered = true
            giveUpOn(startedAt)
            val img = rawImage
            rawImage = null
            runCatching { img?.close() }
            capturing = false
            // A frame without its raw beats no frame. The photograph is already in
            // hand here, and discarding it because a RAW buffer the HAL dropped never
            // turned up threw away an irreplaceable frame that had been taken.
            val shot = jpeg
            if (shot != null) {
                Log.w("komadori", "raw never arrived; keeping the JPEG")
                onFrame(shot, null)
            } else {
                Log.w("komadori", "capture timed out")
                onFrame(null, null)
            }
        }
        // Scaled by the exposure: at a locked 1 s shutter the still waits behind
        // several 1 s preview frames before its own second starts.
        val inForceNs = locked?.let { exposureOverride ?: it.exposureNs } ?: 0L
        handler.postDelayed(captureWatchdog, CaptureWait.ms(6000, inForceNs, inForceNs))
        abortCapture = {
            if (!delivered) {
                delivered = true
                giveUpOn(startedAt)
                val img = rawImage; rawImage = null
                runCatching { img?.close() }
                capturing = false
                // Same rule as the watchdog and the failure path: a frame already
                // taken is not thrown away because the camera is going down.
                onFrame(jpeg, null)
            }
        }

        // All of this inside the runCatching: createCaptureRequest throws
        // IllegalStateException on a device closed since the null check above, which
        // happens when another app takes the camera between frames -- and shoot()
        // does not wrap the call, so it reached the main looper and killed the app
        // mid-shoot.
        runCatching {
            val r = d.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
            r.addTarget(reader.surface)
            raw?.let { r.addTarget(it.surface) }
            val l = locked
            if (l != null) {
                applyLock(r, l)
            } else {
                // Unlocked is not a licence to hand back a different photograph from
                // the one on screen. The still template is the vendor's and asks for
                // its own auto modes and its own processing; match the preview
                // instead, on every axis the preview actually sets.
                r.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                r.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
                r.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
                val f = focusOverride
                if (f != null) {
                    r.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
                    r.set(CaptureRequest.LENS_FOCUS_DISTANCE, f)
                } else {
                    r.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
                }
                applyStages(r)
                applySteady(r)
            }
            r.set(CaptureRequest.JPEG_QUALITY, 98.toByte())
            r.set(CaptureRequest.JPEG_ORIENTATION, jpegOrientation)
            s.capture(r.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureStarted(
                    cs: CameraCaptureSession, rq: CaptureRequest,
                    timestamp: Long, frameNumber: Long,
                ) {
                    if (seq != captureSeq) return
                    startedAt = timestamp
                }
                override fun onCaptureCompleted(cs: CameraCaptureSession, rq: CaptureRequest, t: TotalCaptureResult) {
                    if (seq != captureSeq) return
                    result = t; tryEmit()
                }
                override fun onCaptureBufferLost(
                    cs: CameraCaptureSession, rq: CaptureRequest,
                    target: Surface, frameNumber: Long,
                ) {
                    if (seq != captureSeq || delivered) return
                    // Losing the raw is survivable; losing the JPEG is not. Either way
                    // saying so now beats waiting out the watchdog, which on an
                    // interval run costs the next slots as well.
                    if (raw != null && target == raw.surface) {
                        Log.w("komadori", "raw buffer lost; keeping the JPEG")
                        rawLost = true
                        tryEmit()
                    } else {
                        delivered = true
                        giveUpOn(startedAt)
                        handler.removeCallbacks(captureWatchdog)
                        val img = rawImage; rawImage = null
                        runCatching { img?.close() }
                        capturing = false
                        onFrame(null, null)
                    }
                }
                override fun onCaptureFailed(cs: CameraCaptureSession, rq: CaptureRequest, f: CaptureFailure) {
                    if (seq != captureSeq || delivered) return
                    delivered = true
                    giveUpOn(startedAt)
                    handler.removeCallbacks(captureWatchdog)
                    val img = rawImage; rawImage = null
                    runCatching { img?.close() }
                    capturing = false
                    // The watchdog was taught to keep a photograph already in hand and
                    // this path was not, so a failure reported after the JPEG had
                    // landed still threw the frame away.
                    val shot = jpeg
                    if (shot != null) {
                        Log.w("komadori", "capture failed after the JPEG arrived; keeping it")
                        onFrame(shot, null)
                    } else onFrame(null, null)
                }
            }, handler)
        }.onFailure {
            Log.e("komadori", "capture failed", it)
            delivered = true
            capturing = false
            handler.removeCallbacks(captureWatchdog)
            runCatching { rawImage?.close() }
            rawImage = null
            onFrame(null, null)
        }
    }


    // ------------------------------------------------------------- auto shoot

    /**
     * The characteristics the open lens is described by, for [autoCamera], which is
     * asked from the screen's thread.
     */
    @Volatile
    private var openCharsId: String? = null

    /** What the open lens can stream to an encoder, for [AutoShoot] to choose from. */
    class AutoCamera(
        val streams: List<AutoShoot.Stream>,
        /** The camera's frame-rate ranges in frames a second, whatever unit it lists them in. */
        val ranges: List<Pair<Int, Int>>,
        /** What a listed range is multiplied by to give it back: 1, or 1000 on an old camera. */
        val rangeScale: Int,
        val manual: Boolean,
        val maxFrameNs: Long,
        /** The still size, in the sensor's orientation: the film's shape. */
        val still: Size,
    )

    fun autoCamera(): AutoCamera? {
        val id = openCharsId ?: return null
        val still = jpegSize ?: return null
        val chars = runCatching { cm.getCameraCharacteristics(id) }.getOrNull() ?: return null
        val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return null
        val codec = android.media.MediaCodec::class.java
        val sizes = runCatching { map.getOutputSizes(codec) }.getOrNull() ?: return null
        val streams = sizes.map { sz ->
            val ns = runCatching { map.getOutputMinFrameDuration(codec, sz) }.getOrDefault(0L)
            AutoShoot.Stream(sz.width, sz.height, if (ns > 0L) (1_000_000_000.0 / ns + 0.05).toInt() else 30)
        }
        val listed = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: emptyArray()
        val scale = if (listed.any { it.upper >= 1000 }) 1000 else 1
        return AutoCamera(
            streams, listed.map { it.lower / scale to it.upper / scale }, scale,
            chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                ?.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR) == true,
            chars.get(CameraCharacteristics.SENSOR_INFO_MAX_FRAME_DURATION) ?: 0L, still)
    }

    /** One auto-shoot run, as the camera is asked for it. */
    class AutoRequest(
        /** The encoder's input. */
        val surface: Surface,
        val source: AutoShoot.Source,
        val rangeScale: Int,
        /**
         * Once, on the camera thread: whether pictures are now going to the encoder. When
         * they are not, the camera is back as it was before this was called and [why] is
         * one of [AUTO_BUSY], [AUTO_CONFIG] (this phone will not run that stream beside
         * its preview: try a smaller one) or [AUTO_CAMERA].
         */
        val onReady: (ok: Boolean, why: String, info: AutoInfo?) -> Unit,
        /** On the camera thread: the camera was closed or lost under the run. */
        val onLost: (why: String) -> Unit,
    )

    /** How a run was exposed, for the log and for what is said after it. */
    class AutoInfo(
        /** Driven by literal values; otherwise held by the camera's own exposure and color locks. */
        val manual: Boolean,
        /** The values are the animator's own Lock, not ones settled for this run. */
        val heldLock: Boolean,
        val exposureNs: Long,
        val iso: Int,
        /** The locked shutter was longer than a frame, and was shortened to it. */
        val shortened: Boolean,
        /** ... and the gain could not make up all of the difference. */
        val darker: Boolean,
        /** Auto exposure had settled before it was held. */
        val settled: Boolean,
    )

    private class AutoState(val req: AutoRequest) {
        var ending = false
        var answered = false
        var results = 0
        var lost = 0
        var failed = 0
        var firstStamp = 0L
        var lastStamp = 0L
        var timeout: Runnable? = null
    }

    /** The run in progress, from the moment its session is asked for. Camera thread only. */
    private var auto: AutoState? = null

    /** True from the moment a run is asked for until the camera is back to taking stills. */
    @Volatile
    var autoActive = false
        private set

    /**
     * Start streaming to an encoder, at a fixed rate, with exposure, color and focus held.
     *
     * The session is rebuilt for the run with two outputs, the preview and the
     * encoder, and rebuilt again as it was when the run ends. The still and raw
     * streams are left out on purpose: preview plus one recording stream is the
     * combination every camera is required to run, where preview, a full still and a
     * 4K recording together is one many refuse -- and nothing takes a still mid-run.
     *
     * A Lock already held is used as it is. Without one, auto exposure is given a
     * moment under the run's frame rate, and what it settles on is held for the run:
     * as literal values on a camera with manual control, or by the camera's own
     * exposure and white-balance locks on one without. Either way the run starts on
     * the preview alone, and the encoder is added only once frames are arriving with
     * those settings, so its first picture is exposed like its last.
     */
    fun beginAuto(req: AutoRequest) {
        autoActive = true
        handler.post { beginAutoNow(req) }
    }

    private fun beginAutoNow(req: AutoRequest) {
        val d = device
        val preview = previewSurface
        if (auto != null) { req.onReady(false, AUTO_BUSY, null); return }
        if (d == null || session == null || preview == null || stillReader == null) {
            autoActive = false
            req.onReady(false, AUTO_CAMERA, null)
            return
        }
        if (capturing || captureRequested) {
            autoActive = false
            req.onReady(false, AUTO_BUSY, null)
            return
        }
        // A focus sweep or a lock still settling would be cut off by the new session
        // without a word; answer them first, as closing the camera does.
        focusTimeout?.let { handler.removeCallbacks(it) }
        focusTimeout = null
        focusSeq++
        abortFocus?.invoke()
        abortFocus = null
        abortLock?.invoke()
        abortLock = null
        lockSeq++

        val st = AutoState(req)
        val seq = openSeq
        val physical = openRoute?.physical
        fun out(s: Surface) = OutputConfiguration(s).apply { physical?.let { setPhysicalCameraId(it) } }
        // The monitor rides along when the phone will have it; a run is never refused
        // for its sake, it just shows nothing new on the monitor while the run is made.
        fun build(withMonitor: Boolean) = runCatching {
            SessionConfiguration(SessionConfiguration.SESSION_REGULAR,
                listOf(previewOut(preview, withMonitor), out(req.surface)), executor,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        if (seq != openSeq || auto !== st || st.ending) { runCatching { s.close() }; return }
                        session = s
                        sessionMonitor = if (withMonitor) monitorSurface else null
                        settleAuto(st, d, s, preview)
                    }
                    override fun onConfigureFailed(s: CameraCaptureSession) {
                        runCatching { s.close() }
                        if (seq != openSeq || auto !== st) return
                        failAuto(st, d, preview, AUTO_CONFIG)
                    }
                }).apply {
                    // The frame rate is a thing some cameras set up with the streams.
                    runCatching {
                        sessionParameters = d.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).also {
                            setAutoRange(it, req)
                            applySteady(it)
                        }.build()
                    }
                }
        }.getOrNull()
        val withMonitor = sessionMonitor != null
        var config = (if (withMonitor) build(true) else null)
        if (config != null && runCatching { d.isSessionConfigurationSupported(config) }.getOrNull() == false) config = null
        if (config == null) config = build(false)
        if (config == null) {
            autoActive = false
            req.onReady(false, AUTO_CAMERA, null)
            return
        }
        // Asked first where the phone will answer, so a stream it will not run costs
        // nothing: the session in use is only given up for one it says it can make.
        val supported = runCatching { d.isSessionConfigurationSupported(config) }.getOrNull()
        if (supported == false) {
            Log.i(AUTO_TAG, "this camera says it cannot run that stream beside its preview")
            autoActive = false
            req.onReady(false, AUTO_CONFIG, null)
            return
        }
        auto = st
        session = null
        val t = Runnable {
            if (auto === st && !st.answered) {
                Log.w(AUTO_TAG, "the run did not start in time")
                failAuto(st, d, preview, AUTO_CAMERA)
            }
        }
        st.timeout = t
        handler.postDelayed(t, 8000)
        try {
            d.createCaptureSession(config)
        } catch (e: Exception) {
            Log.w(AUTO_TAG, "the run's session was refused: ${e.javaClass.simpleName}")
            failAuto(st, d, preview, AUTO_CONFIG)
        }
    }

    /** A run that could not start: the camera goes back to stills, and only then is it said. */
    private fun failAuto(st: AutoState, d: CameraDevice, preview: Surface, why: String) {
        if (auto !== st) return
        auto = null
        st.timeout?.let { handler.removeCallbacks(it) }
        st.timeout = null
        session = null
        restoreSession(d, preview) {
            autoActive = false
            if (!st.answered) { st.answered = true; st.req.onReady(false, why, null) }
        }
    }

    private fun setAutoRange(r: CaptureRequest.Builder, req: AutoRequest) {
        r.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
            android.util.Range(req.source.lo * req.rangeScale, req.source.hi * req.rangeScale))
    }

    /** Auto exposure and color, with focus where it was put: what the unlocked preview runs on. */
    private fun applyAutoModes(r: CaptureRequest.Builder) {
        r.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        r.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
        r.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)
        val f = focusOverride
        if (f != null) {
            r.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            r.set(CaptureRequest.LENS_FOCUS_DISTANCE, f)
        } else {
            r.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
        }
    }

    /** With no Lock held: let auto exposure settle under the run's frame rate, then hold what it found. */
    private fun settleAuto(st: AutoState, d: CameraDevice, s: CameraCaptureSession, preview: Surface) {
        val held = locked
        // A camera's hold has no numbers to run on, and the run's session is a new one:
        // its exposure settles for the run as it would with no Lock at all.
        if (held != null && !held.heldByCamera) {
            streamAuto(st, d, s, preview, held, heldLock = true, settled = true); return
        }
        val request = runCatching {
            d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).also {
                targetPreview(it, preview)
                applyAutoModes(it)
                setAutoRange(it, st.req)
                applySteady(it)
            }.build()
        }.getOrElse { failAuto(st, d, preview, AUTO_CAMERA); return }

        var seen = 0
        var steady = 0
        var done = false
        var last: TotalCaptureResult? = null
        fun finish(settled: Boolean) {
            if (done || auto !== st || st.ending) return
            done = true
            val res = last
            val exp = res?.get(CaptureResult.SENSOR_EXPOSURE_TIME)
            val iso = res?.get(CaptureResult.SENSOR_SENSITIVITY)
            // canLockBlackLevel is "this sensor takes manual values" (see discoverPinnableModes).
            val l = if (res != null && canLockBlackLevel && exp != null && iso != null) Locked(
                exp, iso, focusOverride ?: (res.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: 0f),
                res.get(CaptureResult.COLOR_CORRECTION_GAINS),
                res.get(CaptureResult.COLOR_CORRECTION_TRANSFORM),
                res.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST),
                res.get(CaptureResult.CONTROL_AE_ANTIBANDING_MODE)) else null
            streamAuto(st, d, s, preview, l, heldLock = false, settled = settled)
        }
        // Not for ever: some cameras never report a settled exposure.
        val deadline = Runnable { finish(false) }
        handler.postDelayed(deadline, 2500)
        runCatching {
            s.setRepeatingRequest(request, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(cs: CameraCaptureSession, rq: CaptureRequest, res: TotalCaptureResult) {
                    if (done) return
                    last = res
                    seen++
                    val ae = res.get(CaptureResult.CONTROL_AE_STATE)
                    val ok = ae == null || ae == CaptureResult.CONTROL_AE_STATE_CONVERGED ||
                        ae == CaptureResult.CONTROL_AE_STATE_LOCKED ||
                        ae == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED
                    steady = if (ok) steady + 1 else 0
                    // The first frames of a new session are not yet the scene's.
                    if (seen >= 4 && steady >= 3) {
                        handler.removeCallbacks(deadline)
                        finish(true)
                    }
                }
            }, handler)
        }.onFailure {
            handler.removeCallbacks(deadline)
            failAuto(st, d, preview, AUTO_CAMERA)
        }
    }

    /** The run itself: a few frames on the preview alone with the settings held, then the encoder as well. */
    private fun streamAuto(
        st: AutoState, d: CameraDevice, s: CameraCaptureSession, preview: Surface,
        l: Locked?, heldLock: Boolean, settled: Boolean,
    ) {
        if (auto !== st || st.ending) return
        val src = st.req.source
        val frameNs = src.frameNs ?: (1_000_000_000L / src.fps.coerceAtLeast(1))
        var info = AutoInfo(false, false, 0L, 0, false, false, settled)
        val builder = runCatching {
            val r = d.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
            targetPreview(r, preview)
            if (l != null) {
                applyLock(r, l)
                // The animator's own Lock carries the trims made since; values settled
                // for this run are taken as they were read.
                val baseNs = if (heldLock) exposureOverride ?: l.exposureNs else l.exposureNs
                val baseIso = if (heldLock) isoOverride ?: l.iso else l.iso
                val maxIso = openCharsId?.let { runCatching { cm.getCameraCharacteristics(it) }.getOrNull() }
                    ?.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)?.upper ?: 0
                val fit = AutoShoot.fitExposure(baseNs, baseIso, frameNs, maxIso)
                r.set(CaptureRequest.SENSOR_EXPOSURE_TIME, fit.ns)
                r.set(CaptureRequest.SENSOR_SENSITIVITY, fit.iso)
                r.set(CaptureRequest.SENSOR_FRAME_DURATION, frameNs)
                info = AutoInfo(true, heldLock, fit.ns, fit.iso, fit.shortened, fit.darker, settled)
            } else {
                applyAutoModes(r)
                r.set(CaptureRequest.CONTROL_AE_LOCK, true)
                r.set(CaptureRequest.CONTROL_AWB_LOCK, true)
                applyStages(r)
                applySteady(r)
            }
            setAutoRange(r, st.req)
            r
        }.getOrElse { failAuto(st, d, preview, AUTO_CAMERA); return }
        Log.i(AUTO_TAG, "camera: asking ${src.fps} a second, range ${src.lo}-${src.hi}, " +
            "frame ${frameNs / 1000}us" + (if (src.frameNs != null) " set by hand" else " left to the range") +
            ", " + (if (info.manual) "shutter ${info.exposureNs / 1000}us iso ${info.iso}" +
                (if (info.heldLock) " (the Lock)" else " (settled for the run)") +
                (if (info.shortened) " SHORTENED to fit the frame" else "") +
                (if (info.darker) " and DARKER, the gain ran out" else "")
            else "held by the camera's own exposure and color locks") +
            (if (settled) "" else ", exposure had NOT settled"))

        val run = object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(cs: CameraCaptureSession, rq: CaptureRequest, res: TotalCaptureResult) {
                if (auto !== st) return
                val stamp = res.get(CaptureResult.SENSOR_TIMESTAMP) ?: 0L
                if (st.results == 0) {
                    st.firstStamp = stamp
                    Log.i(AUTO_TAG, "camera: first frame shutter " +
                        "${(res.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L) / 1000}us " +
                        "iso ${res.get(CaptureResult.SENSOR_SENSITIVITY)} " +
                        "frame ${(res.get(CaptureResult.SENSOR_FRAME_DURATION) ?: 0L) / 1000}us")
                    if (!st.answered) {
                        st.answered = true
                        st.timeout?.let { handler.removeCallbacks(it) }
                        st.timeout = null
                        st.req.onReady(true, "", info)
                    }
                }
                st.results++
                st.lastStamp = stamp
            }
            override fun onCaptureBufferLost(cs: CameraCaptureSession, rq: CaptureRequest, target: Surface, frameNumber: Long) {
                if (auto === st && target == st.req.surface) st.lost++
            }
            override fun onCaptureFailed(cs: CameraCaptureSession, rq: CaptureRequest, f: CaptureFailure) {
                if (auto === st) st.failed++
            }
        }
        var warm = 0
        var streaming = false
        runCatching {
            s.setRepeatingRequest(builder.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(cs: CameraCaptureSession, rq: CaptureRequest, res: TotalCaptureResult) {
                    if (streaming || auto !== st || st.ending) return
                    if (++warm < 4) return
                    streaming = true
                    runCatching {
                        builder.addTarget(st.req.surface)
                        s.setRepeatingRequest(builder.build(), run, handler)
                    }.onFailure {
                        Log.w(AUTO_TAG, "the encoder could not be added: ${it.javaClass.simpleName}")
                        failAuto(st, d, preview, AUTO_CAMERA)
                    }
                }
            }, handler)
        }.onFailure { failAuto(st, d, preview, AUTO_CAMERA) }
    }

    private fun logAuto(st: AutoState, why: String) {
        val span = st.lastStamp - st.firstStamp
        val rate = if (st.results > 1 && span > 0L) (st.results - 1) * 1_000_000_000.0 / span else 0.0
        Log.i(AUTO_TAG, "camera: run ended ($why): ${st.results} frames at " +
            String.format(java.util.Locale.US, "%.2f", rate) + " a second by the sensor's clock, " +
            "${st.lost} lost on the way to the encoder, ${st.failed} failed")
    }

    /**
     * End the run and put the camera back to stills: the session as it was, with the
     * Lock as it is now, or auto exposure if there is none. [onRestored] is called on
     * the camera thread once the camera has let go of the encoder -- only then may the
     * encoder be finished and released -- with whether the camera came back.
     */
    fun endAuto(onRestored: (Boolean) -> Unit) { handler.post { endAutoNow(onRestored) } }

    private fun endAutoNow(onRestored: (Boolean) -> Unit) {
        val st = auto
        if (st == null || st.ending) { onRestored(false); return }
        st.ending = true
        st.timeout?.let { handler.removeCallbacks(it) }
        st.timeout = null
        logAuto(st, "stopped")
        val d = device
        val preview = previewSurface
        runCatching { session?.stopRepeating() }
        auto = null
        session = null
        if (d == null || preview == null) {
            autoActive = false
            onRestored(false)
            return
        }
        restoreSession(d, preview) { ok ->
            autoActive = false
            onRestored(ok)
        }
    }

    /**
     * The session for stills again, on the camera already open: the preview, the still
     * reader and the raw reader, exactly as [configure] makes it. Making it closes
     * the one before it, once that one's frames in flight have been delivered.
     */
    private fun restoreSession(
        d: CameraDevice, preview: Surface,
        withMonitor: Boolean = wantMonitor(),
        then: (Boolean) -> Unit,
    ) {
        val seq = openSeq
        val reader = stillReader
        if (reader == null) { then(false); return }
        fun lostIt(why: String) {
            Log.w(AUTO_TAG, "the camera did not come back after the run: $why")
            then(false)
            if (seq == openSeq) {
                closeNow()
                onCameraLost?.invoke("camera did not come back after auto shoot")
            }
        }
        try {
            val physical = openRoute?.physical
            fun out(s: Surface) = OutputConfiguration(s).apply { physical?.let { setPhysicalCameraId(it) } }
            val outputs = buildList {
                add(previewOut(preview, withMonitor))
                add(out(reader.surface))
                rawReader?.let { add(out(it.surface)) }
            }
            d.createCaptureSession(SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR, outputs, executor,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        if (seq != openSeq) { runCatching { s.close() }; then(false); return }
                        session = s
                        sessionMonitor = if (withMonitor) monitorSurface else null
                        restorePreview()
                        then(true)
                    }
                    override fun onConfigureFailed(s: CameraCaptureSession) {
                        runCatching { s.close() }
                        if (withMonitor && seq == openSeq) {
                            monitorRefused = true
                            restoreSession(d, preview, withMonitor = false, then = then)
                            return
                        }
                        lostIt("session config failed")
                    }
                }))
        } catch (e: Exception) {
            if (withMonitor && seq == openSeq) {
                monitorRefused = true
                restoreSession(d, preview, withMonitor = false, then = then)
                return
            }
            lostIt(e.javaClass.simpleName)
        }
    }

    companion object {
        const val AUTO_TAG = "komadori.auto"
        const val AUTO_BUSY = "busy"
        const val AUTO_CONFIG = "config"
        const val AUTO_CAMERA = "camera"

        /** Frames seen without the light before a shot is taken in the dark. */
        const val DARK_FRAMES = 2

        /** The longest a press waits for the light to go out; then it shoots anyway. */
        const val DARK_CEILING_MS = 1500L
    }

    /** JPEG_ORIENTATION degrees to the EXIF constant DngCreator expects. */
    private fun exifOrientationFor(degrees: Int) = when ((degrees % 360 + 360) % 360) {
        90 -> android.media.ExifInterface.ORIENTATION_ROTATE_90
        180 -> android.media.ExifInterface.ORIENTATION_ROTATE_180
        270 -> android.media.ExifInterface.ORIENTATION_ROTATE_270
        else -> android.media.ExifInterface.ORIENTATION_NORMAL
    }

    /** Stop the camera thread. Without this every activity recreation leaks one. */
    fun release() {
        // Posted, not immediate: tearing down must still happen after anything already
        // queued, and removing callbacks first would delete the teardown itself.
        handler.post { closeNow() }
        // Delayed, because a CameraDevice that is still opening is only ever handed
        // over in onOpened, and that callback needs a live looper to arrive on. Quit
        // immediately and the device is never closed at all.
        // NOT removeCallbacksAndMessages(null): openCamera delivers onOpened as an
        // ordinary message on this same handler, so wiping the queue deletes the very
        // callback the delay exists to wait for, and the device is never closed at
        // all. The open budget in this class is ten seconds, so the wait matches it.
        released = true
        handler.postDelayed({ thread.quitSafely() }, 10_000)
    }

    /**
     * Tear down, on the camera thread.
     *
     * Everything that touches capture state has to run on one thread. Called from the
     * UI thread -- which is where onPause calls it from -- this used to race tryEmit:
     * it could close the raw ImageReader while DngCreator was midway through reading
     * an acquired Image out of it, and free the buffer under a native read.
     */
    fun close() {
        handler.post { openRequest++; closeNow() }
    }

    private fun closeNow() {
        // The handles go FIRST, before any abort runs.
        //
        // failOpen closes the device and then calls in here, and the abort callbacks
        // answer their callers -- one of which now restores the preview, which builds
        // a capture request from `device`. While that field still held the just-closed
        // device the null guard passed and createCaptureRequest threw on the camera
        // thread, killing the process: two separate fixes, each correct alone,
        // combining into a crash neither of them had.
        val oldSession = session
        val oldDevice = device
        session = null
        device = null
        runCatching { oldSession?.close() }
        runCatching { oldDevice?.close() }
        // An auto-shoot run ends with the camera: its recorder is told only now that the
        // camera has let go of the encoder, so what it took is still saved.
        auto?.let { st ->
            auto = null
            st.timeout?.let { handler.removeCallbacks(it) }
            logAuto(st, "the camera closed")
            st.req.onLost("camera closed")
        }
        autoActive = false
        // Anything outstanding is not going to finish; say so now that nothing they do
        // can reach a live handle.
        abortCapture?.invoke()
        abortCapture = null
        focusTimeout?.let { handler.removeCallbacks(it) }
        focusTimeout = null
        focusSeq++
        // A sweep in flight will never finish; say so rather than leaving the screen
        // reading "focusing..." for ever.
        abortFocus?.invoke()
        abortFocus = null
        // Abort BEFORE bumping the token. answer() only fires while its own sequence
        // is current, so incrementing first meant the abort could never do anything --
        // the same "tear down before answering" mistake as failOpen, in a second
        // place. A lock in flight when the camera closes now answers.
        abortLock?.invoke()
        abortLock = null
        lockTimeout?.let { handler.removeCallbacks(it) }
        lockTimeout = null
        lockSeq++
        // An open that is being abandoned must not answer later, and its timeout must
        // not fire against whatever opens next.
        openSeq++
        openTimeout?.let { handler.removeCallbacks(it) }
        openTimeout = null
        // Orphan every callback still in flight. Without this a watchdog posted by a
        // capture that was interrupted here fires later, sees its own `delivered`
        // still false, and releases the *next* capture's in-flight guard while
        // closing that capture's live raw Image.
        captureSeq++
        handler.removeCallbacks(captureWatchdog)
        runCatching { stillReader?.close() }
        runCatching { rawReader?.close() }
        runCatching { rawImage?.close() }
        rawImage = null
        // Last, not first. Zeroing it at the top of this function was undone four
        // lines later by abortCapture -> giveUpOn, which writes the abandoned
        // capture's shutter timestamp straight back over the reset. A lens switch
        // during a capture then carried one sensor's arbitrary clock into the next
        // session, and if the new lens's clock read lower every buffer looked stale,
        // every frame was discarded, and giveUpOn's maxOf meant it could never
        // recover -- the shutter dying silently for the rest of the session. The
        // staleness bar belongs to a session, and this is where a session ends.
        lastBufferStamp = 0L
        capturing = false
        stillReader = null; rawReader = null
        locked = null
        holdOn = null
        holdTakenOn = null
        holdSettleSeq++
        openRoute = null
        openCharsId = null
        fusedNote = null
        dngRefused = null
    }
}
