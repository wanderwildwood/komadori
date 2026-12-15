package com.wanderwildwood.komadori

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Auto shoot: the camera takes frames by itself, in real time, at the film's own rate.
 *
 * The puppet holds a pose somewhere that is alive -- by a creek, under leaves -- and for
 * a few seconds the film stops being built a frame at a time and simply runs: the water
 * moves at its own speed, and the frames cut into the stop motion around them.
 *
 * The frames come from the camera's video stream, recorded by the phone's own encoder
 * and turned into ordinary frames once the run is over (see [AutoRecorder] for why).
 * Everything here is the arithmetic of that, with no Android in it, so it is tested
 * off the phone: which rates to offer, which stream size keeps the film's shape, which
 * recorded picture stands for which frame of the film, how much room a run needs, and
 * what to say when the phone could not keep up.
 */
object AutoShoot {

    /**
     * The beats each of [count] run frames is held for, so the run plays at its true
     * speed in a film of [filmFps] (12-14: real time was the pick). A 12/s run in a
     * 24 fps film is held on twos; a rate that does not divide the film's alternates,
     * 10/s in 24 as 2, 3, 2, 3, 2, each frame ending on the beat nearest its moment.
     * A rate at or above the film's is one beat each, as before.
     */
    fun beats(count: Int, rate: Int, filmFps: Int): List<Int> {
        if (count <= 0) return emptyList()
        if (rate <= 0 || filmFps <= rate) return List(count) { 1 }
        fun end(i: Int) = Math.round(i.toDouble() * filmFps / rate).toInt()
        return (1..count).map { i -> (end(i) - end(i - 1)).coerceAtLeast(1) }
    }

    /** Frames a second on offer; the film's own rate is added when it is not among them. */
    val RATES = listOf(8, 10, 12, 15, 24, 30)

    /** Nothing here plays back faster, so nothing is shot faster. */
    const val MAX_RATE = 30

    /** Run lengths on offer, in seconds of film; 0 is "until Stop". */
    val LENGTHS = listOf(0, 1, 2, 3, 5, 10)

    /**
     * The longest one run goes, in seconds, when it is left to run until Stop: a phone
     * forgotten by the creek stops by itself, and says so.
     */
    const val CEILING_S = 60

    /** The rates this camera can be asked for, lowest first. */
    fun rateChoices(filmFps: Int, cameraMaxFps: Int): List<Int> {
        val top = minOf(MAX_RATE, cameraMaxFps)
        return (RATES + filmFps).filter { it in 1..top }.distinct().sorted()
    }

    /** The film's own rate, or the nearest the camera delivers below it; 0 when it offers none. */
    fun defaultRate(filmFps: Int, choices: List<Int>): Int =
        choices.lastOrNull { it <= filmFps } ?: choices.firstOrNull() ?: 0

    /** How many frames of film a run is for: its length, or the ceiling when it runs until Stop. */
    fun slots(lengthS: Int, rate: Int): Int = (if (lengthS > 0) lengthS else CEILING_S) * rate

    // ------------------------------------------------------------- which picture is which frame

    /**
     * The film frames of a run, each named by the recorded picture that stands for it.
     *
     * @param slots one entry per frame of film, in order: an index into the recorded pictures
     * @param filled frames that repeat the picture before them, because the camera
     *   delivered nothing nearer to their moment
     * @param sourceFps what the camera delivered, measured from its own timestamps
     */
    class Pick(val slots: IntArray, val filled: Int, val sourceFps: Double) {
        val frames get() = slots.size
        /** Different pictures in the run. */
        val used get() = slots.size - filled
    }

    /**
     * Choose the pictures by the time the sensor took them.
     *
     * Frame k of the run belongs at k / rate seconds after the first picture, and takes
     * whichever recorded picture is nearest that moment. So the run is as long in the
     * film as it was by the creek, whatever the camera did: a stream faster than the
     * rate has pictures left over, a stream that stalled has one picture standing for
     * two moments ([Pick.filled]) -- and neither bends the timing.
     *
     * @param ptsUs when each recorded picture was taken, in microseconds, rising
     * @param maxSlots the run's length in frames; 0 or less for all there is
     */
    fun pick(ptsUs: LongArray, rate: Int, maxSlots: Int = 0): Pick {
        val n = ptsUs.size
        if (n == 0 || rate <= 0) return Pick(IntArray(0), 0, 0.0)
        val period = 1_000_000.0 / rate
        val t0 = ptsUs[0]
        val span = (ptsUs[n - 1] - t0).coerceAtLeast(0L)
        var count = floor(span / period + 0.5).toInt() + 1
        if (maxSlots > 0) count = minOf(count, maxSlots)
        val slots = IntArray(count)
        var j = 0
        var filled = 0
        for (k in 0 until count) {
            val at = t0 + k * period
            // The earlier of two equally near, so a tie never skips a picture it could have used.
            while (j + 1 < n && abs(ptsUs[j + 1] - at) < abs(ptsUs[j] - at)) j++
            slots[k] = j
            if (k > 0 && slots[k - 1] == j) filled++
        }
        val sourceFps = if (n > 1 && span > 0) (n - 1) * 1_000_000.0 / span else 0.0
        return Pick(slots, filled, sourceFps)
    }

    /** How many frames of film the run has reached when a picture taken at [ptsUs] arrives. */
    fun slotsSoFar(ptsUs: Long, firstUs: Long, rate: Int): Int =
        floor((ptsUs - firstUs).coerceAtLeast(0L) * rate / 1_000_000.0 + 0.5).toInt() + 1

    /**
     * Whether a run of [slots] frames has all it needs once a picture taken at [ptsUs]
     * is in. Half a stream period early counts: the next picture would be no nearer.
     */
    fun reached(ptsUs: Long, firstUs: Long, slots: Int, rate: Int, sourceFps: Int): Boolean {
        if (slots <= 0 || rate <= 0) return false
        val last = firstUs + (slots - 1) * 1_000_000.0 / rate
        return ptsUs >= last - 500_000.0 / sourceFps.coerceAtLeast(1)
    }

    /**
     * What to say after a run, when there is something to say.
     *
     * @param managed the different pictures a second the phone delivered, when that fell short
     * @param suggest a lower rate to offer for next time, when one on the list would have held
     */
    data class Report(val frames: Int, val filled: Int, val managed: Int, val suggest: Int?) {
        /** Whether the phone could not hold the rate, and it must be said. */
        val short get() = filled > 0
    }

    fun report(pick: Pick, rate: Int, choices: List<Int>): Report {
        if (pick.frames == 0 || pick.filled == 0) return Report(pick.frames, 0, rate, null)
        val managed = (rate.toDouble() * pick.used / pick.frames).roundToInt().coerceIn(1, rate)
        // One repeated picture in a long run is said, but is no reason to shoot slower.
        val suggest = if (managed < rate) choices.lastOrNull { it <= managed && it < rate } else null
        return Report(pick.frames, pick.filled, managed, suggest)
    }

    // ------------------------------------------------------------- the stream

    /** A size the camera can stream to the encoder, and how fast it delivers it. */
    data class Stream(val w: Int, val h: Int, val maxFps: Int)

    /** "About 4K": no side past 4096, and no more pixels than 4096 x 2304. */
    const val MAX_SIDE = 4096
    const val MAX_PIXELS = 4096L * 2304L

    /**
     * A stream to record and the part of it that is the film's picture.
     *
     * @param crop the film's shape cut from the middle of the stream; the whole of it when [exact]
     * @param exact the stream has the film's own shape, so it shows what a still shows
     */
    data class Framing(val stream: Stream, val crop: Mp4Plan.Crop, val exact: Boolean) {
        val w get() = crop.width
        val h get() = crop.height
    }

    /**
     * The streams worth trying for a film whose stills are [filmW] x [filmH], best first.
     *
     * The largest stream of the film's own shape, up to about 4K, that the camera
     * delivers at [fps]. Only when none has that shape is one cut down to it from the
     * middle -- never squeezed, never letterboxed -- and then the one that loses
     * least of its view to the cut, so the run is framed as the stills are; of two
     * that lose the same, the larger. The list goes on down the sizes, because whether a phone will
     * really run a stream beside its preview is only known by asking it.
     */
    fun framings(filmW: Int, filmH: Int, streams: List<Stream>, fps: Int): List<Framing> {
        if (filmW <= 0 || filmH <= 0) return emptyList()
        val film = Export.Size(filmW, filmH)
        val ok = streams.filter {
            it.maxFps >= fps && it.w <= MAX_SIDE && it.h <= MAX_SIDE &&
                it.w.toLong() * it.h <= MAX_PIXELS && it.w >= 16 && it.h >= 16
        }.distinct()
        val exact = ok.filter { Export.sameShape(Export.Size(it.w, it.h), film) }
            .sortedByDescending { it.w.toLong() * it.h }
            .map { Framing(it, Mp4Plan.Crop(0, 0, it.w, it.h), true) }
        if (exact.isNotEmpty()) return exact
        return ok.map { s ->
            val c = Mp4Plan.cropFor(Mp4Plan.Dims(s.w, s.h), Mp4Plan.Dims(filmW, filmH))
            // Whole pairs of pixels, and still in the middle.
            val w = Mp4Plan.even(c.width).coerceAtMost(s.w)
            val h = Mp4Plan.even(c.height).coerceAtMost(s.h)
            val l = ((s.w - w) / 2) and 1.inv()
            val t = ((s.h - h) / 2) and 1.inv()
            Framing(s, Mp4Plan.Crop(l, t, l + w, t + h), false)
        }.sortedWith(compareByDescending<Framing> { kept(it) }
            .thenByDescending { it.w.toLong() * it.h })
    }

    /** The fastest any stream of the film's shape goes, or of any shape when none has it. */
    /** How much of its stream a framing keeps, in hundredths: what is cut away is view the stills have. */
    private fun kept(f: Framing): Int =
        ((f.w.toLong() * f.h * 100) / (f.stream.w.toLong() * f.stream.h)).toInt()

    fun cameraMaxFps(filmW: Int, filmH: Int, streams: List<Stream>): Int =
        framings(filmW, filmH, streams, 1).maxOfOrNull { it.stream.maxFps } ?: 0

    /**
     * How the camera is asked for a rate.
     *
     * @param fps what the stream should deliver; the rate itself, or a multiple of it
     * @param lo,hi the camera's own listed frame-rate range to ask for
     * @param frameNs the frame duration to set by hand, when the camera takes one
     */
    data class Source(val fps: Int, val lo: Int, val hi: Int, val frameNs: Long?)

    /**
     * The stream rate for a film [rate], from what the camera lists.
     *
     * A camera with manual control is given the frame duration outright, so every
     * picture it takes is one the film uses, and a locked shutter longer than a faster
     * stream's frame is left alone. One without is asked for a fixed range it lists:
     * the rate itself, or else the lowest multiple of it (24 for 12 or 8, 30 for 15 or
     * 10), where every second or third picture lands exactly on the film's beat. Only
     * when it lists neither is it run at whatever it has, and the pictures nearest the
     * film's beats are taken.
     *
     * @param ranges the camera's frame-rate ranges, as (low, high)
     * @param manual whether the sensor takes a frame duration by hand
     * @param maxFps the fastest the chosen stream goes
     * @param maxFrameNs the longest frame duration the sensor takes, 0 when unknown
     */
    fun source(rate: Int, ranges: List<Pair<Int, Int>>, manual: Boolean, maxFps: Int, maxFrameNs: Long = 0L): Source? {
        if (rate <= 0 || rate > maxFps) return null
        val fixed = ranges.filter { it.first == it.second && it.first <= maxFps }.map { it.first }.sorted()
        val multiple = fixed.firstOrNull { it % rate == 0 }
        val frameNs = 1_000_000_000L / rate
        if (manual && (maxFrameNs <= 0L || frameNs <= maxFrameNs)) {
            // The range still has to be one the camera lists: the narrowest that holds the rate.
            val holds = ranges.filter { rate in it.first..it.second }
                .minWithOrNull(compareBy<Pair<Int, Int>> { it.second - it.first }.thenBy { it.second })
            val r = holds ?: ranges.filter { it.second >= rate }.minByOrNull { it.second }
                ?: ranges.maxByOrNull { it.second } ?: (rate to rate)
            return Source(rate, r.first, r.second, frameNs)
        }
        if (multiple != null)
            return Source(multiple, multiple, multiple, if (manual) 1_000_000_000L / multiple else null)
        val above = fixed.firstOrNull { it >= rate }
        if (above != null) return Source(above, above, above, null)
        val r = ranges.filter { it.second >= rate }.minWithOrNull(compareBy<Pair<Int, Int>> { it.second }.thenByDescending { it.first })
            ?: ranges.maxByOrNull { it.second } ?: return Source(minOf(maxFps, MAX_RATE), rate, rate, null)
        return Source(minOf(r.second, maxFps), r.first, r.second, null)
    }

    /**
     * A locked exposure made to fit inside one frame of the stream.
     *
     * A shutter open longer than the frame cannot run at that rate at all. It is
     * shortened to the frame and the gain raised by as much, so the run is as bright as
     * the stills beside it; [shortened] says that happened, and [darker] that the gain
     * ran out first.
     */
    data class Exposure(val ns: Long, val iso: Int, val shortened: Boolean, val darker: Boolean)

    fun fitExposure(ns: Long, iso: Int, frameNs: Long, maxIso: Int): Exposure {
        if (frameNs <= 0L || ns <= frameNs) return Exposure(ns, iso, false, false)
        val want = (iso.toDouble() * ns / frameNs).roundToInt()
        val top = if (maxIso > 0) maxIso else want
        return Exposure(frameNs, minOf(want, top), true, want > top)
    }

    /**
     * Bits a second for the recording: about 0.3 a pixel a frame, twice what a phone's
     * own camera spends, held between 8 and 100 Mbit/s. The recording is thrown away
     * once its frames are out, so the only cost of being generous is room for a minute.
     */
    fun bitrate(w: Int, h: Int, fps: Int): Int =
        (w.toLong() * h * fps.coerceAtLeast(1) * 0.30).toLong().coerceIn(8_000_000L, 100_000_000L).toInt()

    // ------------------------------------------------------------- room

    /** Kept free whatever happens: the film's own timing and history still have to be written. */
    const val RESERVE_BYTES = 200L shl 20

    /** A run that goes until Stop is not started without room for this much of it. */
    const val MIN_OPEN_S = 2

    /** About what one saved frame takes: measured, a detailed outdoor picture is near 0.45 bytes a pixel. */
    fun frameBytes(w: Int, h: Int): Long = (w.toLong() * h * 0.45).roundToLong().coerceAtLeast(1L)

    /** What a run of [seconds] needs while it is being saved: the recording and its frames together. */
    fun needBytes(w: Int, h: Int, bitrate: Int, rate: Int, seconds: Int): Long =
        bitrate.toLong() / 8 * seconds * 115 / 100 + frameBytes(w, h) * rate * seconds

    /** Whole seconds of run that [freeBytes] has room for. */
    fun secondsThatFit(freeBytes: Long, w: Int, h: Int, bitrate: Int, rate: Int): Int {
        val perSecond = needBytes(w, h, bitrate, rate, 1).coerceAtLeast(1L)
        return Headroom.storageFrames((freeBytes - RESERVE_BYTES).coerceAtLeast(0L), perSecond)
            .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    /**
     * Whether a run going now should stop for want of room: what is free no longer
     * covers saving the frames taken so far and one more second. The recording already
     * written is not counted, because it is no longer free.
     */
    fun runningLow(freeBytes: Long, w: Int, h: Int, bitrate: Int, rate: Int, framesSoFar: Int): Boolean =
        freeBytes - RESERVE_BYTES < frameBytes(w, h) * framesSoFar + needBytes(w, h, bitrate, rate, 1)

    /** Whether a frame can still be saved with [freeBytes] left. */
    fun roomToSave(freeBytes: Long, w: Int, h: Int): Boolean =
        freeBytes - RESERVE_BYTES / 2 >= frameBytes(w, h) * 2

    /** Below this, and not charging, a run is not started: recording is the hardest work the phone does. */
    const val MIN_BATTERY = 5

    fun batteryTooLow(percent: Int, charging: Boolean): Boolean = !charging && percent in 0..MIN_BATTERY
}

/**
 * Where a run's frames wait until they join the film, and how they join it.
 *
 * A run is saved beside the film, in [DIR]: the recording while it is being made, then
 * each frame under its number in the run. Nothing of the film is touched until every
 * frame is out. Then [land] moves them to the film's end in order, one rename each,
 * and the film's history writes the whole run down as one step.
 *
 * So a kill leaves a whole film at every point. During the run: a recording nobody
 * can use, cleared on the next open. While frames are being saved: the ones finished
 * are complete files under their numbers -- a frame is written under another name and
 * renamed -- and the next open lands those and clears the rest. Part way through the
 * landing: the frames already moved are in the film, the rest still wait under their
 * numbers, and the next open moves them after. In each case the history finds a film
 * longer than it wrote down and records the frames as added ([History.sync]).
 */
object AutoLanding {
    const val DIR = ".auto"
    const val STREAM = "$DIR/run.stream"
    /** The run's rate, written at its start, so frames that join after a kill keep its speed. */
    const val RATE = "$DIR/rate"
    /** A frame being written; never a frame. */
    const val PART = "$DIR/part.jpg"

    /** Frame [k] of the run, 1-based, while it waits. */
    fun waiting(k: Int) = "$DIR/%05d.jpg".format(k)

    private val WAITING_RE = Regex("""^(\d{5,})\.jpg$""")

    /** How many finished frames wait, counted from the lowest number with none missing. */
    fun waitingCount(fs: Reorder.Fs): Int = run(fs).size

    private fun run(fs: Reorder.Fs): List<String> {
        val numbered = fs.list(DIR).mapNotNull { n -> WAITING_RE.matchEntire(n)?.let { it.groupValues[1].toInt() to n } }
            .sortedBy { it.first }
        val out = mutableListOf<String>()
        var expect = numbered.firstOrNull()?.first ?: return out
        for ((k, n) in numbered) {
            // Past a gap the frames are no longer the moments after one another.
            if (k != expect) break
            out += n
            expect++
        }
        return out
    }

    /**
     * Move the finished frames to the film's end and clear what is left of the run.
     *
     * Never while an edit is part way: its plan names frames by position, and a frame
     * landing under it would be one it had not counted. The run waits for the next open.
     *
     * @return how many frames joined the film
     */
    fun land(fs: Reorder.Fs): Int {
        val names = fs.list(DIR)
        if (names.isEmpty()) return 0
        if (fs.exists(Reorder.PLAN) || Reorder.staged(fs)) return 0
        val frames = Reorder.frames(fs)
        var next = Projects.appendNumber(frames, frames.size)
        var added = 0
        for (n in run(fs)) {
            val to = Reorder.frameName(next)
            // What a frame that once had this number left behind is not this frame's.
            for (stale in listOf(".thumbs/$to", ".originals/$to", to.removeSuffix(".jpg") + ".dng") +
                Passes.DIRS.map { "$it/$to" })
                if (fs.exists(stale)) fs.delete(stale)
            // A rename that fails leaves the run where it is, to be tried on the next open.
            if (!fs.rename("$DIR/$n", to)) return added
            next++
            added++
        }
        clear(fs)
        return added
    }

    /** Throw the run away: the recording, a frame part written, anything else in the folder. */
    fun clear(fs: Reorder.Fs) {
        for (n in fs.list(DIR)) fs.delete("$DIR/$n")
        fs.delete(DIR)
    }
}
