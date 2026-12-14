package com.wanderwildwood.komadori

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.io.File

/**
 * One auto-shoot run, from the press that starts it to its frames waiting to join
 * the film: the recorder made, the camera asked, the run stopped, the frames saved.
 *
 * Made and called on the main thread, and it calls its [Listener] there. The camera
 * and the encoder answer on threads of their own and are brought back here, so the
 * order of a run is in one place:
 *
 *  1. an encoder is made for the best stream, and the camera asked to feed it; a
 *     phone that will not run that stream beside its preview is asked for the next
 *     size down, until one starts or there are none;
 *  2. pictures arrive; each is counted against the run's length and the room left;
 *  3. on Stop, the length, the ceiling, the card filling or the camera closing, the
 *     camera is put back to stills FIRST -- only when it has let go of the encoder
 *     is the encoder told there is no more, and released when it has finished;
 *  4. the pictures for the film's frames are chosen by the time each was taken
 *     ([AutoShoot.pick]) and saved ([AutoExtractor]).
 *
 * It does not touch the film. What it leaves is frames waiting in the film's folder
 * ([AutoLanding]); joining them to the film and its history is the screen's part.
 */
class AutoRun(
    private val controller: CameraController,
    val film: File,
    val plan: Plan,
    private val listener: Listener,
) {
    /** A stream to try and the encoder that takes it. */
    class Try(val framing: AutoShoot.Framing, val encoder: AutoRecorder.Encoder, val bitrate: Int)

    /**
     * @param slots the run's length in frames of film
     * @param untilStop no length was set: [slots] is the ceiling
     * @param turn degrees clockwise that put a recorded picture upright, as a still's would be
     */
    class Plan(
        val rate: Int, val slots: Int, val untilStop: Boolean,
        val source: AutoShoot.Source, val rangeScale: Int,
        val tries: List<Try>, val turn: Int,
    )

    /** What ended the run. The last three are a run that never began. */
    enum class End { STOP, LENGTH, CEILING, ROOM, CAMERA, FAILED, NO_STREAM, BUSY, NO_CAMERA }

    /**
     * @param waiting frames saved and waiting to join the film
     * @param pick which pictures were chosen, null when none was recorded
     * @param trouble why not every chosen frame was saved, or null
     */
    class Ended(
        val end: End, val waiting: Int, val pick: AutoShoot.Pick?, val trouble: String?,
        val outOfRoom: Boolean, val info: CameraController.AutoInfo?,
        val framing: AutoShoot.Framing?, val w: Int, val h: Int,
    ) {
        val began get() = end != End.NO_STREAM && end != End.BUSY && end != End.NO_CAMERA
    }

    interface Listener {
        fun autoStarted(run: AutoRun, tried: Try)
        /** The run has reached [frames] frames of film. */
        fun autoProgress(run: AutoRun, frames: Int)
        fun autoSaving(run: AutoRun, done: Int, total: Int)
        fun autoEnded(run: AutoRun, ended: Ended)
    }

    private enum class State { IDLE, STARTING, RUNNING, STOPPING, SAVING, DONE }

    private val ui = Handler(Looper.getMainLooper())
    private var state = State.IDLE
    private var next = 0
    private var recorder: AutoRecorder? = null
    private var current: Try? = null
    private var info: CameraController.AutoInfo? = null
    private var end = End.STOP
    private var stopAsked: End? = null
    private var finishing = false
    @Volatile private var stopPosted = false
    @Volatile private var progressAt = 0L

    /** Pictures are being recorded now. */
    val recording get() = state == State.RUNNING
    /** The run is over and its frames are being saved. */
    val saving get() = state == State.STOPPING || state == State.SAVING

    fun start() {
        if (state != State.IDLE) return
        state = State.STARTING
        synchronized(flying) { flying.add(film.absolutePath) }
        File(film, AutoLanding.DIR).mkdirs()
        runCatching { File(film, AutoLanding.RATE).writeText(plan.rate.toString()) }
        tryNext()
    }

    private fun tryNext() {
        val t = plan.tries.getOrNull(next++) ?: return refuse(End.NO_STREAM)
        current = t
        val s = t.framing.stream
        val rec = AutoRecorder(t.encoder, s.w, s.h, plan.source.fps, File(film, AutoLanding.STREAM), events(t))
        val surface = if (rec.start()) rec.surface else null
        if (surface == null) { rec.release(); tryNext(); return }
        recorder = rec
        Log.i(TAG, "trying ${s.w}x${s.h}" + (if (t.framing.exact) "" else " cut to ${t.framing.w}x${t.framing.h}") +
            " for ${plan.rate} a second (stream ${plan.source.fps}), " +
            (if (plan.untilStop) "until Stop" else "${plan.slots} frames"))
        controller.beginAuto(CameraController.AutoRequest(surface, plan.source, plan.rangeScale,
            onReady = { ok, why, i -> ui.post { ready(rec, t, ok, why, i) } },
            onLost = { ui.post { lost(rec) } }))
    }

    private fun ready(rec: AutoRecorder, t: Try, ok: Boolean, why: String, i: CameraController.AutoInfo?) {
        if (recorder !== rec || state != State.STARTING) return
        if (!ok) {
            rec.release()
            recorder = null
            runCatching { File(film, AutoLanding.STREAM).delete() }
            when (why) {
                CameraController.AUTO_CONFIG -> tryNext()
                CameraController.AUTO_BUSY -> refuse(End.BUSY)
                else -> refuse(End.NO_CAMERA)
            }
            return
        }
        info = i
        state = State.RUNNING
        listener.autoStarted(this, t)
        stopAsked?.let { stop(it) }
    }

    private fun events(t: Try) = object : AutoRecorder.Events {
        override fun frame(count: Int, ptsUs: Long, firstUs: Long) {
            val so = AutoShoot.slotsSoFar(ptsUs, firstUs, plan.rate)
            if (!stopPosted) {
                if (AutoShoot.reached(ptsUs, firstUs, plan.slots, plan.rate, plan.source.fps)) {
                    stopPosted = true
                    ui.post { stop(if (plan.untilStop) End.CEILING else End.LENGTH) }
                } else if (count % 12 == 0 && AutoShoot.runningLow(
                        film.usableSpace, t.framing.w, t.framing.h, t.bitrate, plan.rate, so)) {
                    stopPosted = true
                    ui.post { stop(End.ROOM) }
                }
            }
            val now = SystemClock.uptimeMillis()
            if (now - progressAt >= 200L) {
                progressAt = now
                ui.post { if (state == State.RUNNING) listener.autoProgress(this@AutoRun, minOf(so, plan.slots)) }
            }
        }
        override fun failed(why: String) { ui.post { stop(End.FAILED) } }
    }

    /** End the run. Before it has begun, it ends as soon as it has. */
    fun stop(why: End = End.STOP) {
        when (state) {
            State.STARTING -> if (stopAsked == null) stopAsked = why
            State.RUNNING -> {
                state = State.STOPPING
                end = why
                val rec = recorder ?: return
                controller.endAuto { ui.post { finishRecording(rec) } }
                // A camera that closes while it is being put back answers nobody. What
                // was recorded is not left waiting on it.
                ui.postDelayed({ if (state == State.STOPPING) finishRecording(rec) }, RESTORE_WAIT_MS)
            }
            else -> {}
        }
    }

    /** The camera closed under the run: there is nothing to put back, and what was recorded is kept. */
    private fun lost(rec: AutoRecorder) {
        if (recorder !== rec) return
        when (state) {
            State.STARTING -> {
                rec.release()
                recorder = null
                refuse(End.NO_CAMERA)
            }
            State.RUNNING -> {
                state = State.STOPPING
                end = End.CAMERA
                finishRecording(rec)
            }
            // Already stopping: the answer to that stop finishes the recording.
            else -> {}
        }
    }

    private fun finishRecording(rec: AutoRecorder) {
        if (finishing || recorder !== rec) return
        finishing = true
        rec.finish { ui.post { captured(rec) } }
    }

    private fun captured(rec: AutoRecorder) {
        val stamps = rec.stamps()
        rec.release()
        recorder = null
        val t = current
        if (stamps.isEmpty() || t == null) {
            runCatching { File(film, AutoLanding.DIR).deleteRecursively() }
            done()
            listener.autoEnded(this, Ended(end, 0, null, rec.failure, false, info, t?.framing, 0, 0))
            return
        }
        val pick = AutoShoot.pick(stamps, plan.rate, plan.slots)
        Log.i(TAG, "chose ${pick.frames} frames from ${stamps.size} pictures: " +
            String.format(java.util.Locale.US, "%.2f", pick.sourceFps) + " a second delivered, " +
            "${pick.filled} filled by repeating a neighbor, ended by $end")
        state = State.SAVING
        listener.autoSaving(this, 0, pick.frames)
        Thread({
            var saidAt = 0L
            val r = AutoExtractor(AutoExtractor.Job(File(film, AutoLanding.STREAM), film, pick, stamps,
                t.framing.crop, plan.turn) { done, total ->
                    val now = SystemClock.uptimeMillis()
                    if (now - saidAt >= 200L || done == total) {
                        saidAt = now
                        ui.post { if (state == State.SAVING) listener.autoSaving(this, done, total) }
                    }
                }).run()
            // The recording has given all it had; the frames are what is kept.
            runCatching { File(film, AutoLanding.STREAM).delete() }
            ui.post {
                done()
                listener.autoEnded(this, Ended(end, r.written, pick, r.why, r.outOfRoom, info, t.framing, r.w, r.h))
            }
        }, "auto-save").start()
    }

    private fun refuse(why: End) {
        runCatching { File(film, AutoLanding.DIR).deleteRecursively() }
        done()
        listener.autoEnded(this, Ended(why, 0, null, null, false, null, null, 0, 0))
    }

    private fun done() {
        state = State.DONE
        synchronized(flying) { flying.remove(film.absolutePath) }
    }

    /** What a camera can do for auto shoot: its facts, and the streams an encoder here takes. */
    class Options(val camera: CameraController.AutoCamera, val streams: List<AutoShoot.Stream>) {
        val filmW get() = camera.still.width
        val filmH get() = camera.still.height
        val maxFps get() = AutoShoot.cameraMaxFps(filmW, filmH, streams)
        fun choices(filmFps: Int) = AutoShoot.rateChoices(filmFps, maxFps)
    }

    companion object {
        const val TAG = CameraController.AUTO_TAG

        /** How long the camera is given to come back to stills before the recording is finished without it. */
        private const val RESTORE_WAIT_MS = 6000L

        private val flying = HashSet<String>()

        /** A run into [film] is recording or being saved: its waiting frames are not yet anyone else's. */
        fun inFlight(film: File): Boolean = synchronized(flying) { film.absolutePath in flying }

        /**
         * Told when a run finishes saving after the screen that started it has gone,
         * so the screen that is up now can take its frames. Set and cleared by that screen.
         */
        @Volatile var orphan: ((File) -> Unit)? = null

        /** The camera's streams that an encoder on this phone takes at the rate the camera gives them. */
        fun options(camera: CameraController.AutoCamera): Options = Options(camera, camera.streams.filter {
            it.w <= AutoShoot.MAX_SIDE && it.h <= AutoShoot.MAX_SIDE &&
                it.w.toLong() * it.h <= AutoShoot.MAX_PIXELS &&
                AutoRecorder.encoderFor(it.w, it.h, minOf(it.maxFps, AutoShoot.MAX_RATE)) != null
        })

        /** How to run [rate] for [lengthS] seconds (0: until Stop) on this camera, or null when it cannot. */
        fun plan(o: Options, rate: Int, lengthS: Int, turn: Int): Plan? {
            val cam = o.camera
            val source = AutoShoot.source(rate, cam.ranges, cam.manual, o.maxFps, cam.maxFrameNs) ?: return null
            val tries = AutoShoot.framings(o.filmW, o.filmH, o.streams, source.fps).mapNotNull { f ->
                AutoRecorder.encoderFor(f.stream.w, f.stream.h, source.fps)?.let { e ->
                    Try(f, e, minOf(AutoShoot.bitrate(f.stream.w, f.stream.h, source.fps), e.maxBitrate.coerceAtLeast(1_000_000)))
                }
            }.take(4)
            if (tries.isEmpty()) return null
            return Plan(rate, AutoShoot.slots(lengthS, rate), lengthS <= 0, source, cam.rangeScale, tries, turn)
        }
    }
}
