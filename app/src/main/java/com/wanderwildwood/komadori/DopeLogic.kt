package com.wanderwildwood.komadori

import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import kotlin.math.ceil
import kotlin.math.max

/**
 * The film laid out against its sound, as arithmetic that can be tested off the
 * phone: the shot frames (holds counted, on the same beat times the MP4 export
 * uses) followed by empty "not shot yet" frames up to the end of the sound, which is
 * where an animator plans.
 */
class DopeGrid(
    holds: List<Int>,
    val fps: Int,
    soundUs: Long,
    /** One past the last planned note's beat, so a note is never off the end of the sheet. */
    planEnd: Long = 0,
    /** Empty beats after all of that: the room to plan in when no sound gives the sheet a length. */
    ahead: Long = 0,
) {

    val timeline = Timeline(holds, fps)

    /** Frames that exist. */
    val shot get() = timeline.frames

    /** The length of the sheet in beats: the film, the sound or the last note, whichever ends last. */
    val totalBeats: Long = max(
        max(timeline.beats, planEnd),
        if (soundUs <= 0) 0L else ceil(soundUs.toDouble() * fps / 1_000_000.0).toLong(),
    ) + ahead.coerceAtLeast(0)

    /** Shot frames plus one planned frame per beat after them. */
    val frames: Int get() = shot + (totalBeats - timeline.beats).toInt()

    val totalUs get() = Mp4Plan.ptsUs(totalBeats, fps)

    fun isShot(i: Int) = i in 0 until shot

    fun startUs(i: Int): Long =
        if (i < shot) timeline.startUs(i) else Mp4Plan.ptsUs(timeline.beats + (i - shot), fps)

    fun endUs(i: Int): Long =
        if (i < shot) timeline.endUs(i) else Mp4Plan.ptsUs(timeline.beats + (i - shot) + 1, fps)

    /** The frame showing at [us], or -1 before the start and from the end of the sheet. */
    fun frameAtUs(us: Long): Int {
        if (us < 0) return -1
        val b = DopeLogic.beatAt(us, fps)
        if (b >= totalBeats) return -1
        return if (b < timeline.beats) timeline.frameAtBeat(b) else shot + (b - timeline.beats).toInt()
    }
}

/** One frame as the sheet draws it. */
data class DopeCell(val index: Int, val startUs: Long, val endUs: Long, val shot: Boolean)

/** One tick of the ruler. [label] is set where a number is drawn. */
data class DopeTick(val beat: Long, val us: Long, val major: Boolean, val label: String?)

object DopeLogic {

    const val MIN_FRAMES = 12f
    const val MAX_FRAMES = 240f
    /** A note is a sentence ("hand reaches the cup"), not only a mouth shape. Twelve until 12-18. */
    const val NOTE_MAX = 80
    /** Seconds of empty sheet kept after the end of a film with no sound, to plan in. */
    const val AHEAD_S = 10
    /** How many shots before a note the camera starts counting down to it. */
    const val CUE_AHEAD = 12
    /** As much of a note as the camera's status line carries. */
    const val CUE_CHARS = 40

    /** The sheet's room past the end: none when a sound gives it its length. */
    fun aheadBeats(fps: Int, hasSound: Boolean): Long = if (hasSound) 0L else AHEAD_S.toLong() * fps.coerceAtLeast(1)

    /**
     * Where a note starting at [x0] on a frame ending at [x1] stops being drawn: just
     * short of the next frame with a note ([noted], their left edges), else the edge of
     * the view; never narrower than its own frame or [least].
     */
    fun noteRight(x0: Float, x1: Float, noted: List<Float>, viewW: Float, least: Float, gap: Float): Float {
        val next = noted.filter { it > x0 }.minOrNull()
        val room = if (next == null) viewW else next - gap
        return max(room, max(x1, x0 + least))
    }

    /** A note cut to what the status line carries. */
    fun cueText(note: String): String =
        if (note.length <= CUE_CHARS) note else note.take(CUE_CHARS - 1).trimEnd() + "…"

    fun clampFrames(f: Float) = f.coerceIn(MIN_FRAMES, MAX_FRAMES)

    /** Pixels per second of sound when [frames] frames fill [widthPx]. */
    fun pxPerSec(frames: Float, widthPx: Float, fps: Int): Double =
        widthPx.toDouble() * fps.coerceAtLeast(1) / clampFrames(frames)

    fun xOf(us: Long, scrollUs: Long, pxPerSec: Double): Float =
        ((us - scrollUs) * pxPerSec / 1_000_000.0).toFloat()

    fun usAt(x: Float, scrollUs: Long, pxPerSec: Double): Long =
        scrollUs + (x * 1_000_000.0 / pxPerSec).toLong()

    /** Scroll kept so that the sheet is never dragged right off the screen. */
    fun clampScroll(scrollUs: Long, totalUs: Long, viewUs: Long): Long =
        scrollUs.coerceIn(0L, max(0L, totalUs - viewUs))

    /** The scroll that keeps the moment under [focusX] there when the zoom changes. */
    fun scrollAfterZoom(focusX: Float, scrollUs: Long, oldPxPerSec: Double, newPxPerSec: Double): Long {
        val t = usAt(focusX, scrollUs, oldPxPerSec)
        return t - (focusX * 1_000_000.0 / newPxPerSec).toLong()
    }

    /** The beat showing at [us]: the inverse of Mp4Plan.ptsUs, which floors. */
    fun beatAt(us: Long, fps: Int): Long {
        if (us <= 0) return 0
        var b = us * fps / 1_000_000L
        while (Mp4Plan.ptsUs(b + 1, fps) <= us) b++
        while (b > 0 && Mp4Plan.ptsUs(b, fps) > us) b--
        return b
    }

    /**
     * Which ticks get a frame number besides the seconds: every 6 frames when they
     * are wide enough to read, every 12 when only that fits, otherwise none.
     */
    fun numberStep(pxPerBeat: Double): Int = when {
        pxPerBeat * 6 >= 36 -> 6
        pxPerBeat * 12 >= 36 -> 12
        else -> 0
    }

    /**
     * The ruler between [fromUs] and [toUs]: a tick for every frame while they are
     * wide enough, otherwise one every 6 and at least one a second. Seconds are the
     * long ticks and read "1s", "2s"; the frame numbers are 1-based, as the review
     * strip's are.
     */
    fun ticks(fromUs: Long, toUs: Long, fps: Int, pxPerSec: Double): List<DopeTick> {
        val pxPerBeat = pxPerSec / fps.coerceAtLeast(1)
        val stride = when {
            pxPerBeat >= 4 -> 1
            pxPerBeat * 6 >= 4 -> 6
            else -> fps
        }
        val step = numberStep(pxPerBeat)
        val first = beatAt(max(0L, fromUs), fps)
        val last = beatAt(max(0L, toUs), fps) + 1
        val out = mutableListOf<DopeTick>()
        for (b in first..last) {
            val sec = b % fps == 0L
            if (!sec && b % stride != 0L) continue
            val label = when {
                sec -> "${b / fps}s"
                step > 0 && b % step == 0L -> (b + 1).toString()
                else -> null
            }
            out += DopeTick(b, Mp4Plan.ptsUs(b, fps), sec, label)
        }
        return out
    }

    /** The cells that touch [fromUs, toUs). */
    fun cells(grid: DopeGrid, fromUs: Long, toUs: Long): List<DopeCell> {
        if (grid.frames == 0 || toUs <= fromUs) return emptyList()
        val a = grid.frameAtUs(max(0L, fromUs)).let { if (it < 0) return emptyList() else it }
        val out = mutableListOf<DopeCell>()
        var i = a
        while (i < grid.frames) {
            val s = grid.startUs(i)
            if (s >= toUs) break
            out += DopeCell(i, s, grid.endUs(i), grid.isShot(i))
            i++
        }
        return out
    }

    /**
     * One peak per pixel column for the visible span, each the loudest bucket the
     * column covers (so a sharp sound survives zooming out). Columns outside the
     * sound are 0.
     */
    fun columns(peaks: Peaks, fromUs: Long, widthPx: Int, pxPerSec: Double): IntArray {
        val usPerPx = 1_000_000.0 / pxPerSec
        return IntArray(widthPx.coerceAtLeast(0)) { c ->
            val a = fromUs + (c * usPerPx).toLong()
            val b = fromUs + ((c + 1) * usPerPx).toLong()
            if (b <= 0 || a >= peaks.durationUs) 0
            else peaks.peakBetween(max(0L, a), max(a + 1, b))
        }
    }

    /** What a typed or tapped label becomes: trimmed and held to [NOTE_MAX]. */
    fun cleanLabel(s: String): String = s.filter { !it.isISOControl() }.trim().take(NOTE_MAX).trim()
}

/**
 * Labels laid against the sound before the frames exist: a per-film plan in a file of
 * this feature's own (`.dope-plan`, dotted so it is never a frame or a sequence).
 *
 * A plan entry belongs to a moment in the sound, so it is keyed by BEAT (Timeline's
 * beat number on the film's base-rate grid), not by the index of a frame that does
 * not exist yet. Holds, inserts and deletes before it then never slide it against
 * the sound. When a frame is shot over it, the label becomes the frame's own.
 *
 * File format. New: a first line `beats`, then one `<beat> <url-encoded label>` line
 * per entry. Old (no header line): `<frame index> <url-encoded label>`, the index
 * being the frame's position on the sheet when it was written; it is read once,
 * turned into beats through the film's timeline, and the file rewritten as new.
 */
object DopePlan {

    const val FILE = ".dope-plan"
    const val HEADER = "beats"

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun dec(s: String) = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrNull()

    fun encode(plan: Map<Long, String>): String =
        HEADER + "\n" + plan.toSortedMap().filter { it.value.isNotEmpty() }
            .entries.joinToString("") { "${it.key} ${enc(it.value)}\n" }

    private fun lines(text: String): Map<Long, String> {
        val out = sortedMapOf<Long, String>()
        for (line in text.lines()) {
            val i = line.substringBefore(' ').toLongOrNull() ?: continue
            if (i < 0) continue
            val label = dec(line.substringAfter(' ', "")) ?: continue
            if (label.isNotEmpty()) out[i] = label
        }
        return out
    }

    /** Lines that are not ours or cannot be trusted are skipped, as FrameData's are. */
    fun decode(text: String): Map<Long, String> =
        if (text.lineSequence().firstOrNull()?.trim() == HEADER) lines(text) else emptyMap()

    /**
     * The old file's entries (frame indices on the sheet) as beats on [tl]: a shot
     * frame's start beat, and for a frame not shot yet, the film's end plus its
     * distance past the last shot frame.
     */
    fun migrate(text: String, tl: Timeline): Map<Long, String> {
        val out = sortedMapOf<Long, String>()
        for ((i, label) in lines(text)) {
            val n = i.toInt()
            val beat = if (n < tl.frames) tl.startBeat(n) else tl.beats + (n - tl.frames)
            if (beat !in out) out[beat] = label
        }
        return out
    }

    /** The plan, migrated (and rewritten) when the file is the old kind. */
    fun read(dir: File, tl: Timeline): Map<Long, String> {
        val f = File(dir, FILE)
        if (!f.isFile) return emptyMap()
        val text = runCatching { f.readText() }.getOrNull() ?: return emptyMap()
        if (text.lineSequence().firstOrNull()?.trim() == HEADER) return decode(text)
        return migrate(text, tl).also { write(dir, it) }
    }

    /** Staged and renamed, so a full card leaves the old plan rather than half of one. */
    fun write(dir: File, plan: Map<Long, String>): Boolean {
        val f = File(dir, FILE)
        if (plan.isEmpty()) return !f.exists() || f.delete()
        val staged = File(dir, "$FILE.tmp")
        return runCatching {
            staged.writeText(encode(plan))
            staged.renameTo(f) || (f.delete() && staged.renameTo(f))
        }.getOrDefault(false).also { if (!it) runCatching { staged.delete() } }
    }

    /** Sets (or with an empty [label] clears) the plan label at [beat]. */
    fun set(plan: Map<Long, String>, beat: Long, label: String): Map<Long, String> =
        plan.toMutableMap().also { if (label.isEmpty()) it.remove(beat) else it[beat] = label }

    /**
     * The plan entry a frame spanning beats [startBeat, endBeat) takes: the one at
     * its first beat, otherwise the first one inside the span.
     */
    fun entryIn(plan: Map<Long, String>, startBeat: Long, endBeat: Long): Pair<Long, String>? =
        plan[startBeat]?.let { startBeat to it }
            ?: plan.entries.filter { it.key > startBeat && it.key < endBeat }
                .minByOrNull { it.key }?.let { it.key to it.value }

    /** The beat a frame not yet shot at sheet position [i] stands on. */
    fun beatOfPlanned(tl: Timeline, i: Int): Long = tl.beats + (i - tl.frames)

    /**
     * The rule when a frame is shot over [startBeat, endBeat): it keeps a label it
     * already has, otherwise takes the plan's. Either way the entry it takes is used
     * up. Entries it does not take (a hold that spans two) stay in the plan.
     */
    fun onShot(plan: Map<Long, String>, startBeat: Long, endBeat: Long, meta: FrameMeta): Pair<FrameMeta, Map<Long, String>> {
        val (beat, label) = entryIn(plan, startBeat, endBeat) ?: return meta to plan
        val next = plan - beat
        return if (meta.label.isEmpty()) meta.copy(label = label) to next else meta to next
    }

    /** What to store for a frame just appended after [holdsBefore], held for [hold] beats. */
    fun takeFor(dir: File, holdsBefore: List<Int>, fps: Int, meta: FrameMeta = FrameMeta.NONE, hold: Int = 1): FrameMeta {
        if (!File(dir, FILE).isFile) return meta
        val tl = Timeline(holdsBefore, fps)
        val plan = read(dir, tl)
        val (m, rest) = onShot(plan, tl.beats, tl.beats + hold.coerceAtLeast(1), meta)
        if (rest != plan) write(dir, rest)
        return m
    }

    /**
     * Undo of a shot: the notes the frames from [kept] on had taken, given back to the
     * plan at the beats those frames started on, where a reshoot takes them again.
     * Without it the note went into the history step with the frame, the countdown
     * moved past it and the frame shot in its place had none. [holds] and [meta] are
     * the film before the undo; a beat the plan already has a note for keeps it.
     */
    fun givenBack(plan: Map<Long, String>, holds: List<Int>, meta: List<FrameMeta>, kept: Int): Map<Long, String> {
        val tl = Timeline(holds, 1)
        val next = plan.toMutableMap()
        for (i in kept.coerceAtLeast(0) until minOf(holds.size, meta.size)) {
            val label = meta[i].label
            if (label.isNotEmpty()) next.putIfAbsent(tl.startBeat(i), label)
        }
        return next
    }

    /** Redo of a shot: the notes the frames from [from] on carry are taken from the plan again. [holds] and [meta] are the film after the redo. */
    fun takenAgain(plan: Map<Long, String>, holds: List<Int>, meta: List<FrameMeta>, from: Int): Map<Long, String> {
        val tl = Timeline(holds, 1)
        val next = plan.toMutableMap()
        for (i in from.coerceAtLeast(0) until minOf(holds.size, meta.size)) {
            val b = tl.startBeat(i)
            if (meta[i].label.isNotEmpty() && next[b] == meta[i].label) next.remove(b)
        }
        return next
    }

    /** A note coming up: [shots] more frames to shoot before the one it lands on (0: the next one). */
    data class Cue(val shots: Int, val note: String)

    /**
     * The next note at or after [at], the beat the next appended frame starts on, when
     * frames are being held for [hold] beats each; null when there is none within
     * [ahead] shots. A note anywhere inside a frame's hold lands on that frame, as
     * [onShot] gives it.
     */
    fun cue(plan: Map<Long, String>, at: Long, hold: Int, ahead: Int = DopeLogic.CUE_AHEAD): Cue? {
        val e = plan.entries.filter { it.key >= at }.minByOrNull { it.key } ?: return null
        val shots = ((e.key - at) / hold.coerceAtLeast(1)).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        return if (shots > ahead) null else Cue(shots, e.value)
    }

    /** [cue] for the film in [dir], for the status line. */
    fun nextCue(dir: File, holds: List<Int>, fps: Int, hold: Int): Cue? {
        if (!File(dir, FILE).isFile) return null
        val tl = Timeline(holds, fps)
        return cue(read(dir, tl), tl.beats, hold)
    }

    /** The plan label the next appended frame would take, for the status line. */
    fun nextLabel(dir: File, holds: List<Int>, fps: Int): String? {
        if (!File(dir, FILE).isFile) return null
        val tl = Timeline(holds, fps)
        return entryIn(read(dir, tl), tl.beats, tl.beats + 1)?.second
    }
}

/**
 * How the page arranges itself for a window of [widthDp] x [heightDp], as a rule that
 * can be tested at the sizes that matter.
 *
 * Wider than tall: the picture shrinks and shares one strip with the info and the
 * controls, and the label buttons make a single row, so the timeline keeps the room.
 * Otherwise they stack. Rows too wide for the window scroll sideways.
 */
data class DopeArrange(
    val landscape: Boolean,
    val pictureWDp: Int,
    val pictureHDp: Int,
    /** True when the controls ride in the header beside the title rather than in a row of their own. */
    val controlsInHeader: Boolean,
    val labelRows: Int,
) {
    /** The height everything but the timeline asks for, and the least the timeline gets. */
    fun neededHeightDp(): Int {
        val header = HEADER_DP
        val top = pictureHDp + 8
        val controls = if (controlsInHeader) 0 else CONTROLS_DP
        val labels = labelRows * LABEL_ROW_DP
        return header + top + controls + labels + TIMELINE_MIN_DP
    }

    companion object {
        const val HEADER_DP = 52
        const val CONTROLS_DP = 46
        const val LABEL_ROW_DP = 46
        const val TIMELINE_MIN_DP = 134
        const val BUTTON_PAD_DP = 10
        const val BUTTON_MIN_DP = 36
        const val BUTTON_MARGIN_DP = 6
        /** Room the header's back arrow and title take before the controls start. */
        const val HEADER_FIXED_DP = 52 + 110 + 16

        /** What the controls row asks for, estimating text at 8dp a character (a little generous). */
        fun controlsWidthDp(labels: List<String>): Int =
            labels.sumOf { maxOf(BUTTON_MIN_DP, it.length * 8 + 2 * BUTTON_PAD_DP) + BUTTON_MARGIN_DP }

        /** The width the controls get: the header's remainder in landscape, the whole row otherwise. */
        fun controlsAvailableDp(a: DopeArrange, widthDp: Int): Int =
            if (a.controlsInHeader) widthDp - HEADER_FIXED_DP else widthDp - 16

        fun of(widthDp: Int, heightDp: Int): DopeArrange =
            if (widthDp > heightDp) DopeArrange(true, 64, 48, true, 1)
            else DopeArrange(false, 96, 72, false, 2)
    }
}
