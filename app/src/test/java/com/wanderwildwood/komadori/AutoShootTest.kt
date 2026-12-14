package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Auto shoot's arithmetic: which recorded picture is which frame of film, which
 * stream is recorded, how the camera is asked for the rate, and whether there is room.
 */
class AutoShootTest {

    /** Pictures at [fps] for [seconds], each off its moment by up to [jitterUs] either way. */
    private fun source(fps: Double, seconds: Double, jitterUs: Int = 0, seed: Int = 7, startUs: Long = 91_000_000L): LongArray {
        val r = java.util.Random(seed.toLong())
        val n = (seconds * fps).toInt() + 1
        return LongArray(n) { i ->
            startUs + (i * 1_000_000.0 / fps).toLong() + (if (jitterUs > 0) r.nextInt(2 * jitterUs + 1) - jitterUs else 0)
        }
    }

    private fun increasing(a: IntArray) = (1 until a.size).all { a[it] > a[it - 1] }

    // ------------------------------------------------------------------ rates and lengths

    @Test fun `the rates offered stop at what the camera delivers, and the film's own is among them`() {
        assertEquals(listOf(8, 10, 12, 15, 24, 30), AutoShoot.rateChoices(24, 30))
        assertEquals(listOf(8, 10, 12, 15, 24, 30), AutoShoot.rateChoices(24, 60))
        assertEquals(listOf(8, 10, 12, 15, 18, 24, 30), AutoShoot.rateChoices(18, 30))
        assertEquals(listOf(8, 10, 12, 15), AutoShoot.rateChoices(24, 20))
        // A film faster than the ceiling does not raise it.
        assertEquals(listOf(8, 10, 12, 15, 24, 30), AutoShoot.rateChoices(60, 60))
        assertEquals(emptyList<Int>(), AutoShoot.rateChoices(24, 0))
    }

    @Test fun `the rate to begin with is the film's own, or the nearest the camera delivers below it`() {
        assertEquals(24, AutoShoot.defaultRate(24, AutoShoot.rateChoices(24, 30)))
        assertEquals(12, AutoShoot.defaultRate(12, AutoShoot.rateChoices(12, 30)))
        assertEquals(15, AutoShoot.defaultRate(24, AutoShoot.rateChoices(24, 20)))
        assertEquals(30, AutoShoot.defaultRate(60, AutoShoot.rateChoices(60, 30)))
        // A film slower than the slowest rate takes the slowest.
        assertEquals(6, AutoShoot.defaultRate(6, AutoShoot.rateChoices(6, 30)))
        assertEquals(8, AutoShoot.defaultRate(5, listOf(8, 10)))
        assertEquals(0, AutoShoot.defaultRate(24, emptyList()))
    }

    @Test fun `a length is that many seconds of film, and until Stop is the ceiling`() {
        assertEquals(48, AutoShoot.slots(2, 24))
        assertEquals(12, AutoShoot.slots(1, 12))
        assertEquals(300, AutoShoot.slots(10, 30))
        assertEquals(AutoShoot.CEILING_S * 24, AutoShoot.slots(0, 24))
        assertEquals(listOf(0, 1, 2, 3, 5, 10), AutoShoot.LENGTHS)
    }

    // ------------------------------------------------------------------ which picture is which frame

    @Test fun `every rate from 8 to 30 takes its frames from a 30 a second stream in real time`() {
        // Two seconds and a little over, as a run that is stopped by its length is.
        val pts = source(30.0, 2.2)
        for (rate in AutoShoot.RATES) {
            val p = AutoShoot.pick(pts, rate, AutoShoot.slots(2, rate))
            assertEquals("frames at $rate", 2 * rate, p.frames)
            assertEquals("filled at $rate", 0, p.filled)
            assertTrue("pictures in order at $rate", increasing(p.slots))
            // Each frame is the picture nearest its own moment: within half a stream period.
            for ((k, src) in p.slots.withIndex()) {
                val want = pts[0] + k * 1_000_000.0 / rate
                assertTrue("frame $k at $rate is ${abs(pts[src] - want)} us off", abs(pts[src] - want) <= 16_667.0)
            }
            assertEquals(30.0, p.sourceFps, 0.01)
        }
    }

    @Test fun `two seconds at 24 is 48 frames, give or take the one at the fence post`() {
        // Stopped by hand at two seconds: every picture there is, no length to cut it to.
        val p = AutoShoot.pick(source(30.0, 2.0), 24)
        assertTrue("${p.frames}", p.frames in 47..49)
        assertEquals(0, p.filled)
        assertEquals(48, AutoShoot.pick(source(24.0, 2.2), 24, 48).frames)
        assertEquals(24, AutoShoot.pick(source(24.0, 1.2), 24, 24).frames)
        assertEquals(12, AutoShoot.pick(source(30.0, 1.2), 12, 12).frames)
    }

    @Test fun `a jittery stream still gives every frame its own picture`() {
        for (rate in AutoShoot.RATES) for (seed in 1..5) {
            val pts = source(30.0, 3.3, jitterUs = 3_000, seed = seed)
            val p = AutoShoot.pick(pts, rate, AutoShoot.slots(3, rate))
            assertEquals("frames at $rate seed $seed", 3 * rate, p.frames)
            assertEquals("filled at $rate seed $seed", 0, p.filled)
            assertTrue(increasing(p.slots))
        }
        // A stream at the rate itself, jittering: one picture each, none passed over.
        for (seed in 1..5) {
            val pts = source(24.0, 2.2, jitterUs = 3_000, seed = seed)
            val p = AutoShoot.pick(pts, 24, 48)
            assertEquals(48, p.frames)
            assertEquals((0 until 48).toList(), p.slots.toList())
        }
    }

    @Test fun `film time is real time whatever the stream's own clock says`() {
        // A stream that runs a little fast or slow of its nominal rate, for ten seconds.
        for (fps in listOf(29.97, 30.3, 24.4, 59.94)) {
            val pts = source(fps, 10.5)
            val p = AutoShoot.pick(pts, 24, 240)
            assertEquals(240, p.frames)
            val lastWant = pts[0] + 239 * 1_000_000.0 / 24
            assertTrue("$fps", abs(pts[p.slots.last()] - lastWant) <= 500_000.0 / fps + 1)
        }
    }

    @Test fun `a stream slower than the rate fills the frames between and says how many`() {
        // Asked for 24, the phone delivered 15.
        val pts = source(15.0, 2.2)
        val p = AutoShoot.pick(pts, 24, 48)
        assertEquals("the film is still two seconds", 48, p.frames)
        assertEquals(18, p.filled)
        assertEquals(30, p.used)
        assertEquals(15.0, p.sourceFps, 0.01)
        // A filled frame repeats the one before it, never a later one.
        for (k in 1 until p.frames) assertTrue(p.slots[k] >= p.slots[k - 1])
        val r = AutoShoot.report(p, 24, AutoShoot.rateChoices(24, 30))
        assertTrue(r.short)
        assertEquals(AutoShoot.Report(48, 18, 15, 15), r)
    }

    @Test fun `one picture lost is one frame filled, said, and no reason to shoot slower`() {
        val whole = source(24.0, 2.2)
        val pts = whole.filterIndexed { i, _ -> i != 10 }.toLongArray()
        val p = AutoShoot.pick(pts, 24, 48)
        assertEquals(48, p.frames)
        assertEquals(1, p.filled)
        // The frame at the lost moment shows a neighbor's picture, and no other frame does.
        val repeats = (1 until p.frames).filter { p.slots[it] == p.slots[it - 1] }
        assertEquals(1, repeats.size)
        assertTrue("$repeats", repeats.single() in 10..11)
        val r = AutoShoot.report(p, 24, AutoShoot.rateChoices(24, 30))
        assertTrue(r.short)
        assertEquals(24, r.managed)
        assertNull(r.suggest)
    }

    @Test fun `a stream that stalls is filled across the stall and picks up where real time is`() {
        // A third of a second with nothing, a second in.
        val pts = source(30.0, 2.2).filter { it < 92_000_000L || it >= 92_333_000L }.toLongArray()
        val p = AutoShoot.pick(pts, 24, 48)
        assertEquals(48, p.frames)
        assertTrue("${p.filled}", p.filled in 6..8)
        // The last frame is still the picture nearest two seconds in.
        assertTrue(abs(pts[p.slots.last()] - (pts[0] + 47 * 1_000_000.0 / 24)) <= 16_667.0)
    }

    @Test fun `a run that held its rate has nothing to report`() {
        val p = AutoShoot.pick(source(30.0, 2.2), 24, 48)
        val r = AutoShoot.report(p, 24, AutoShoot.rateChoices(24, 30))
        assertFalse(r.short)
        assertNull(r.suggest)
        assertEquals(48, r.frames)
    }

    @Test fun `the rate offered for next time is the highest on the list the phone held`() {
        fun managed(fps: Double, rate: Int) =
            AutoShoot.report(AutoShoot.pick(source(fps, 3.3), rate, rate * 3), rate, AutoShoot.rateChoices(rate, 30))
        assertEquals(15, managed(19.0, 24).suggest)
        assertEquals(12, managed(13.0, 24).suggest)
        assertEquals(24, managed(25.0, 30).suggest)
        assertEquals(8, managed(9.0, 12).suggest)
        // Slower than anything on the list: said, with nothing lower to offer.
        val slow = managed(5.0, 8)
        assertTrue(slow.short)
        assertNull(slow.suggest)
    }

    @Test fun `no pictures is no frames, and one picture is one frame`() {
        assertEquals(0, AutoShoot.pick(LongArray(0), 24).frames)
        assertEquals(0, AutoShoot.pick(longArrayOf(5L), 0).frames)
        val one = AutoShoot.pick(longArrayOf(5_000_000L), 24)
        assertEquals(1, one.frames)
        assertEquals(0, one.filled)
        assertEquals(0, AutoShoot.report(one, 24, AutoShoot.RATES).filled)
    }

    @Test fun `a run knows it has its length half a stream period before the last moment`() {
        val t0 = 91_000_000L
        val last = t0 + (47 * 1_000_000.0 / 24).toLong()
        assertTrue(AutoShoot.reached(last, t0, 48, 24, 30))
        assertTrue(AutoShoot.reached(last - 10_000, t0, 48, 24, 30))
        assertFalse(AutoShoot.reached(last - 20_000, t0, 48, 24, 30))
        assertFalse(AutoShoot.reached(t0, t0, 48, 24, 30))
        assertTrue(AutoShoot.reached(t0, t0, 1, 24, 30))
        assertFalse(AutoShoot.reached(last, t0, 0, 24, 30))
        // And the count shown as it goes is the frames of film so far.
        assertEquals(1, AutoShoot.slotsSoFar(t0, t0, 24))
        assertEquals(25, AutoShoot.slotsSoFar(t0 + 1_000_000L, t0, 24))
        assertEquals(48, AutoShoot.slotsSoFar(last, t0, 24))
        assertEquals(1, AutoShoot.slotsSoFar(t0 - 5, t0, 24))
    }

    @Test fun `a run stopped by its length through a whole recording has exactly its frames`() {
        // As the run does it: pictures arrive, the length is reached, a few more arrive
        // while the camera is told to stop, and the pick is cut to the length.
        for (rate in AutoShoot.RATES) for (len in listOf(1, 2, 3, 5, 10)) {
            val all = source(30.0, len + 0.5, jitterUs = 2_000, seed = rate + len)
            val slots = AutoShoot.slots(len, rate)
            val reachedAt = all.indexOfFirst { AutoShoot.reached(it, all[0], slots, rate, 30) }
            assertTrue("the length is reached at $rate for $len s", reachedAt > 0)
            val recorded = all.copyOf(minOf(all.size, reachedAt + 4))
            val p = AutoShoot.pick(recorded, rate, slots)
            assertEquals("$rate a second for $len s", len * rate, p.frames)
            assertEquals("filled at $rate for $len s", 0, p.filled)
        }
    }

    // ------------------------------------------------------------------ the stream

    private fun s(w: Int, h: Int, fps: Int = 30) = AutoShoot.Stream(w, h, fps)

    /** What a mid-range phone lists for a video encoder. */
    private val phone = listOf(
        s(4032, 3024, 30), s(3840, 2160), s(2560, 1920, 24), s(1920, 1440), s(1920, 1080, 60),
        s(1440, 1080), s(1280, 960), s(1280, 720, 60), s(640, 480))

    @Test fun `the largest stream of the film's own shape, up to about 4K`() {
        val f = AutoShoot.framings(4032, 3024, phone, 24)
        // The full sensor is past 4K and is not a stream to record 24 a second from.
        assertEquals(s(2560, 1920, 24), f.first().stream)
        assertTrue(f.first().exact)
        assertEquals(Mp4Plan.Crop(0, 0, 2560, 1920), f.first().crop)
        // And on down the sizes, every one the film's shape, for a phone that refuses the first.
        assertEquals(listOf(2560 to 1920, 1920 to 1440, 1440 to 1080, 1280 to 960, 640 to 480),
            f.map { it.stream.w to it.stream.h })
        assertTrue(f.all { it.exact && Export.sameShape(Export.Size(it.w, it.h), Export.Size(4032, 3024)) })
    }

    @Test fun `a stream too slow for the rate is passed over`() {
        val f = AutoShoot.framings(4032, 3024, phone, 30)
        assertEquals(s(1920, 1440), f.first().stream)
        assertTrue(f.none { it.stream.maxFps < 30 })
    }

    @Test fun `a wide film takes the wide stream`() {
        val f = AutoShoot.framings(4032, 2268, phone, 24)
        assertEquals(s(3840, 2160), f.first().stream)
        assertTrue(f.all { it.exact })
        assertEquals(listOf(3840 to 2160, 1920 to 1080, 1280 to 720), f.map { it.w to it.h })
    }

    @Test fun `with no stream of the film's shape one is cut to it from the middle, losing the least view`() {
        // The tele sensor: sixteen pixels narrower than 4:3 at the same height.
        val f = AutoShoot.framings(4080, 3072, phone, 30)
        assertTrue(f.none { it.exact })
        val first = f.first()
        // The 4:3 stream loses a sliver; the wide 4K stream would lose a quarter of its view.
        assertEquals(s(1920, 1440), first.stream)
        assertEquals(Mp4Plan.Crop(4, 0, 1916, 1440), first.crop)
        assertTrue(Export.sameShape(Export.Size(first.w, first.h), Export.Size(4080, 3072)))
        for (x in f) {
            assertTrue("even and inside: $x", x.w % 2 == 0 && x.h % 2 == 0 && x.crop.left % 2 == 0 && x.crop.top % 2 == 0 &&
                x.crop.left >= 0 && x.crop.top >= 0 && x.crop.right <= x.stream.w && x.crop.bottom <= x.stream.h)
            // From the middle: what is cut is cut evenly from both sides, to within the even pixel.
            assertTrue(abs(x.crop.left - (x.stream.w - x.crop.right)) <= 2)
            assertTrue(abs(x.crop.top - (x.stream.h - x.crop.bottom)) <= 2)
            // Never squeezed: the cut has the film's proportions to within a pixel pair.
            assertTrue("$x", abs(x.w.toDouble() / x.h - 4080.0 / 3072) < 2.0 / x.h + 0.002)
        }
        // The streams that lose most come last.
        assertTrue(f.last().stream.w * 9 == f.last().stream.h * 16)
    }

    @Test fun `only wide streams and a 4 by 3 film is cut from the middle of the largest`() {
        val wide = listOf(s(3840, 2160), s(1920, 1080), s(1280, 720))
        val f = AutoShoot.framings(4032, 3024, wide, 24)
        assertEquals(s(3840, 2160), f.first().stream)
        assertEquals(Mp4Plan.Crop(480, 0, 3360, 2160), f.first().crop)
        assertFalse(f.first().exact)
    }

    @Test fun `no stream at all, or a film of no size, is no framing`() {
        assertTrue(AutoShoot.framings(4032, 3024, emptyList(), 24).isEmpty())
        assertTrue(AutoShoot.framings(0, 0, phone, 24).isEmpty())
        assertTrue(AutoShoot.framings(4032, 3024, listOf(s(8000, 6000)), 24).isEmpty())
        assertTrue(AutoShoot.framings(4032, 3024, listOf(s(1920, 1440, 15)), 24).isEmpty())
    }

    @Test fun `what the camera can deliver is the fastest stream that fits the film`() {
        assertEquals(30, AutoShoot.cameraMaxFps(4032, 3024, phone))
        assertEquals(60, AutoShoot.cameraMaxFps(4032, 2268, phone))
        assertEquals(15, AutoShoot.cameraMaxFps(4032, 3024, listOf(s(1920, 1440, 15))))
        assertEquals(0, AutoShoot.cameraMaxFps(4032, 3024, emptyList()))
    }

    // ------------------------------------------------------------------ asking the camera for the rate

    private val ranges = listOf(15 to 15, 7 to 30, 15 to 30, 24 to 24, 30 to 30)

    @Test fun `a camera driven by hand runs at the rate itself, each frame its own exposure`() {
        for (rate in AutoShoot.RATES) {
            val src = AutoShoot.source(rate, ranges, manual = true, maxFps = 30)!!
            assertEquals(rate, src.fps)
            assertEquals(1_000_000_000L / rate, src.frameNs)
            assertTrue("a listed range that holds $rate", (src.lo to src.hi) in ranges && rate in src.lo..src.hi)
        }
        // The narrowest listed range that holds it.
        assertEquals(24 to 24, AutoShoot.source(24, ranges, true, 30)!!.let { it.lo to it.hi })
        assertEquals(15 to 30, AutoShoot.source(20, ranges, true, 30)!!.let { it.lo to it.hi })
        assertEquals(7 to 30, AutoShoot.source(8, ranges, true, 30)!!.let { it.lo to it.hi })
    }

    @Test fun `a camera that is not driven by hand runs at a fixed rate the frames divide`() {
        // 24 is listed: the stream is the rate.
        assertEquals(AutoShoot.Source(24, 24, 24, null), AutoShoot.source(24, ranges, false, 30))
        // 12 is not, and divides 24: every second picture, evenly.
        assertEquals(AutoShoot.Source(24, 24, 24, null), AutoShoot.source(12, ranges, false, 30))
        assertEquals(AutoShoot.Source(15, 15, 15, null), AutoShoot.source(15, ranges, false, 30))
        assertEquals(AutoShoot.Source(30, 30, 30, null), AutoShoot.source(10, ranges, false, 30))
        assertEquals(AutoShoot.Source(24, 24, 24, null), AutoShoot.source(8, ranges, false, 30))
        // With only 30 listed, 24 comes from 30 by the nearest picture.
        val only30 = listOf(15 to 30, 30 to 30)
        assertEquals(AutoShoot.Source(30, 30, 30, null), AutoShoot.source(24, only30, false, 30))
        // No fixed range: the range that reaches the rate with the least room above it.
        assertEquals(AutoShoot.Source(30, 15, 30, null), AutoShoot.source(24, listOf(7 to 30, 15 to 30), false, 30))
    }

    @Test fun `a rate the camera cannot deliver is refused`() {
        assertNull(AutoShoot.source(30, ranges, true, 24))
        assertNull(AutoShoot.source(0, ranges, true, 30))
        assertNotNull(AutoShoot.source(24, ranges, true, 24))
        // A sensor that cannot hold a frame as long as the rate needs is not driven by hand.
        val src = AutoShoot.source(8, ranges, manual = true, maxFps = 30, maxFrameNs = 100_000_000L)!!
        assertEquals(24, src.fps)
    }

    @Test fun `a locked shutter longer than a frame is shortened, and the ISO makes up the light`() {
        val frame = 1_000_000_000L / 24
        // Shorter than a frame: untouched.
        assertEquals(AutoShoot.Exposure(10_000_000L, 100, false, false), AutoShoot.fitExposure(10_000_000L, 100, frame, 3200))
        assertEquals(AutoShoot.Exposure(frame, 100, false, false), AutoShoot.fitExposure(frame, 100, frame, 3200))
        // A tenth of a second at ISO 100 is 1/24 at ISO 240: the same light.
        val e = AutoShoot.fitExposure(100_000_000L, 100, frame, 3200)
        assertEquals(frame, e.ns)
        assertEquals(240, e.iso)
        assertTrue(e.shortened)
        assertFalse(e.darker)
        // When the ISO cannot go that far it goes as far as it can, and that is said.
        val dark = AutoShoot.fitExposure(1_000_000_000L, 400, frame, 3200)
        assertEquals(3200, dark.iso)
        assertTrue(dark.shortened && dark.darker)
    }

    @Test fun `the recording is given bits enough for a still's worth of detail, within the encoder's reach`() {
        assertEquals(8_000_000, AutoShoot.bitrate(640, 480, 24))
        assertEquals((1920L * 1440 * 24 * 0.30).toInt(), AutoShoot.bitrate(1920, 1440, 24))
        assertEquals(74_649_600, AutoShoot.bitrate(3840, 2160, 30))
        assertEquals(100_000_000, AutoShoot.bitrate(4096, 2304, 60))
        assertTrue(AutoShoot.bitrate(1920, 1440, 30) > AutoShoot.bitrate(1920, 1440, 24))
    }

    // ------------------------------------------------------------------ room and battery

    @Test fun `a run is refused when its recording and its frames would not fit`() {
        val w = 1920; val h = 1440
        val rate = 24
        val bitrate = AutoShoot.bitrate(w, h, rate)
        val perSecond = AutoShoot.needBytes(w, h, bitrate, rate, 1)
        // The recording and a frame for every moment of it.
        assertEquals(bitrate.toLong() / 8 * 115 / 100 + AutoShoot.frameBytes(w, h) * rate, perSecond)
        assertEquals(perSecond * 10, AutoShoot.needBytes(w, h, bitrate, rate, 10))
        // Nothing fits inside the reserve the phone itself needs.
        assertEquals(0, AutoShoot.secondsThatFit(0L, w, h, bitrate, rate))
        assertEquals(0, AutoShoot.secondsThatFit(AutoShoot.RESERVE_BYTES, w, h, bitrate, rate))
        assertEquals(0, AutoShoot.secondsThatFit(AutoShoot.RESERVE_BYTES + perSecond - 1, w, h, bitrate, rate))
        assertEquals(1, AutoShoot.secondsThatFit(AutoShoot.RESERVE_BYTES + perSecond, w, h, bitrate, rate))
        assertEquals(10, AutoShoot.secondsThatFit(AutoShoot.RESERVE_BYTES + perSecond * 10 + 5, w, h, bitrate, rate))
        // A ten second run on a card with room for three is refused: 3 < 10.
        assertTrue(AutoShoot.secondsThatFit(AutoShoot.RESERVE_BYTES + perSecond * 3, w, h, bitrate, rate) < 10)
        // An open run needs room for at least this much before it starts.
        assertEquals(2, AutoShoot.MIN_OPEN_S)
    }

    @Test fun `a run going stops while there is still room to save what it has taken`() {
        val w = 1920; val h = 1440
        val rate = 24
        val bitrate = AutoShoot.bitrate(w, h, rate)
        val frame = AutoShoot.frameBytes(w, h)
        val second = AutoShoot.needBytes(w, h, bitrate, rate, 1)
        val taken = 240
        val enough = AutoShoot.RESERVE_BYTES + frame * taken + second
        assertFalse(AutoShoot.runningLow(enough, w, h, bitrate, rate, taken))
        assertTrue(AutoShoot.runningLow(enough - 1, w, h, bitrate, rate, taken))
        // The longer it has run, the more room its frames will need.
        assertTrue(AutoShoot.runningLow(enough, w, h, bitrate, rate, taken + 1))
        // And the saving itself stops before the card is full.
        assertTrue(AutoShoot.roomToSave(AutoShoot.RESERVE_BYTES / 2 + frame * 2, w, h))
        assertFalse(AutoShoot.roomToSave(AutoShoot.RESERVE_BYTES / 2 + frame * 2 - 1, w, h))
    }

    @Test fun `a nearly flat battery refuses a run unless the phone is charging`() {
        assertTrue(AutoShoot.batteryTooLow(5, charging = false))
        assertTrue(AutoShoot.batteryTooLow(0, charging = false))
        assertFalse(AutoShoot.batteryTooLow(6, charging = false))
        assertFalse(AutoShoot.batteryTooLow(3, charging = true))
        // A battery that cannot be read refuses nothing.
        assertFalse(AutoShoot.batteryTooLow(-1, charging = false))
    }

    // ------------------------------------------------------------------ the turn upright

    @Test fun `a frame's corners come from the stream as the turn upright says`() {
        val whole = Mp4Plan.Crop(0, 0, 1920, 1440)
        // No turn: top-left of the frame is the top-left of the picture, and v counts up.
        assertEquals(listOf(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f), AutoTurn.corners(1920, 1440, whole, 0).toList())
        // A quarter turn clockwise: the picture's bottom-left becomes the frame's top-left.
        assertEquals(listOf(0f, 0f, 0f, 1f, 1f, 0f, 1f, 1f), AutoTurn.corners(1920, 1440, whole, 1).toList())
        // Half a turn: bottom-right.
        assertEquals(listOf(1f, 0f, 0f, 0f, 1f, 1f, 0f, 1f), AutoTurn.corners(1920, 1440, whole, 2).toList())
        // Three quarters: top-right.
        assertEquals(listOf(1f, 1f, 1f, 0f, 0f, 1f, 0f, 0f), AutoTurn.corners(1920, 1440, whole, 3).toList())
        assertEquals(AutoTurn.corners(1920, 1440, whole, 1).toList(), AutoTurn.corners(1920, 1440, whole, 5).toList())
    }

    @Test fun `a cut from the middle keeps to its part of the stream when turned`() {
        val crop = Mp4Plan.Crop(480, 0, 3360, 2160)
        val c = AutoTurn.corners(3840, 2160, crop, 0)
        assertEquals(listOf(0.125f, 1f, 0.875f, 1f, 0.125f, 0f, 0.875f, 0f), c.toList())
        for (q in 0..3) {
            val t = AutoTurn.corners(3840, 2160, crop, q)
            for (i in 0 until 4) {
                assertTrue(t[2 * i] == 0.125f || t[2 * i] == 0.875f)
                assertTrue(t[2 * i + 1] == 0f || t[2 * i + 1] == 1f)
            }
            // Four different corners, each used once.
            assertEquals(4, (0 until 4).map { t[2 * it] to t[2 * it + 1] }.toSet().size)
        }
    }

    @Test fun `turning a picture a quarter at a time comes back round`() {
        // A point followed through four quarter turns is where it began.
        var p = 0.25f to 0.75f
        repeat(4) { p = AutoTurn.source(p.first, p.second, 1) }
        assertEquals(0.25f, p.first, 1e-6f)
        assertEquals(0.75f, p.second, 1e-6f)
        // A quarter and three quarters undo each other.
        val (a, b) = AutoTurn.source(0.2f, 0.9f, 1)
        val (c, d) = AutoTurn.source(a, b, 3)
        assertEquals(0.2f, c, 1e-6f)
        assertEquals(0.9f, d, 1e-6f)
    }

    @Test fun `a run slower than the film is held for its real time`() {
        assertEquals(List(6) { 2 }, AutoShoot.beats(6, 12, 24))
        assertEquals(List(4) { 3 }, AutoShoot.beats(4, 8, 24))
        assertEquals(listOf(2, 3, 2, 3, 2), AutoShoot.beats(5, 10, 24))
        // 15 in 24: 1.6 beats each, and every second of run is 24 beats of film.
        assertEquals(24, AutoShoot.beats(15, 15, 24).sum())
        assertEquals(48, AutoShoot.beats(24, 12, 24).sum())
    }

    @Test fun `a run at or above the film's rate is one beat each`() {
        assertEquals(List(5) { 1 }, AutoShoot.beats(5, 24, 24))
        assertEquals(List(5) { 1 }, AutoShoot.beats(5, 30, 24))
        assertEquals(List(3) { 1 }, AutoShoot.beats(3, 0, 24))
        assertEquals(emptyList<Int>(), AutoShoot.beats(0, 12, 24))
    }
}
