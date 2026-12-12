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
class DopeGrid(holds: List<Int>, val fps: Int, soundUs: Long) {

    val timeline = Timeline(holds, fps)

    /** Frames that exist. */
    val shot get() = timeline.frames

    /** The length of the sheet in beats: the film, or the sound when that is longer. */
    val totalBeats: Long = max(
        timeline.beats,
        if (soundUs <= 0) 0L else ceil(soundUs.toDouble() * fps / 1_000_000.0).toLong(),
    )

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
    const val LABEL_MAX = 12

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

    /** What a typed or tapped label becomes: trimmed and held to [LABEL_MAX]. */
    fun cleanLabel(s: String): String = s.filter { !it.isISOControl() }.trim().take(LABEL_MAX).trim()
}

/**
 * Labels for frames that have not been shot yet: a per-film plan, in a file of this
 * feature's own (`.dope-plan`, dotted so it is never a frame or a sequence). When a
 * frame is shot its plan label becomes the frame's own FrameMeta label and leaves the
 * plan.
 */
object DopePlan {

    const val FILE = ".dope-plan"

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun dec(s: String) = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrNull()

    /** One line per labelled frame: `<0-based index> <url-encoded label>`. */
    fun encode(plan: Map<Int, String>): String =
        plan.toSortedMap().filter { it.value.isNotEmpty() }
            .entries.joinToString("") { "${it.key} ${enc(it.value)}\n" }

    /** Lines that are not ours or cannot be trusted are skipped, as FrameData's are. */
    fun decode(text: String): Map<Int, String> {
        val out = sortedMapOf<Int, String>()
        for (line in text.lines()) {
            val i = line.substringBefore(' ').toIntOrNull() ?: continue
            if (i < 0) continue
            val label = dec(line.substringAfter(' ', "")) ?: continue
            if (label.isNotEmpty()) out[i] = label
        }
        return out
    }

    fun read(dir: File): Map<Int, String> {
        val f = File(dir, FILE)
        if (!f.isFile) return emptyMap()
        return runCatching { decode(f.readText()) }.getOrDefault(emptyMap())
    }

    /** Staged and renamed, so a full card leaves the old plan rather than half of one. */
    fun write(dir: File, plan: Map<Int, String>): Boolean {
        val f = File(dir, FILE)
        if (plan.isEmpty()) return !f.exists() || f.delete()
        val staged = File(dir, "$FILE.tmp")
        return runCatching {
            staged.writeText(encode(plan))
            staged.renameTo(f) || (f.delete() && staged.renameTo(f))
        }.getOrDefault(false).also { if (!it) runCatching { staged.delete() } }
    }

    /** Sets (or with an empty [label] clears) the plan label of frame [index]. */
    fun set(plan: Map<Int, String>, index: Int, label: String): Map<Int, String> =
        plan.toMutableMap().also { if (label.isEmpty()) it.remove(index) else it[index] = label }

    /** The plan label of [index], for the viewfinder's "next:" hint. */
    fun labelAt(dir: File, index: Int): String? {
        if (!File(dir, FILE).isFile) return null
        return read(dir)[index]
    }

    /**
     * The rule when a frame is shot at [index]: it keeps a label it already has,
     * otherwise takes the plan's. Returns the frame's meta and the plan with that
     * entry used up.
     */
    fun onShot(plan: Map<Int, String>, index: Int, meta: FrameMeta): Pair<FrameMeta, Map<Int, String>> {
        val planned = plan[index] ?: return meta to plan
        val next = plan - index
        return if (meta.label.isEmpty()) meta.copy(label = planned) to next else meta to next
    }

    /** [onShot] against the file: what to store for a frame just shot at [index]. */
    fun takeFor(dir: File, index: Int, meta: FrameMeta = FrameMeta.NONE): FrameMeta {
        if (!File(dir, FILE).isFile) return meta
        val plan = read(dir)
        val (m, rest) = onShot(plan, index, meta)
        if (rest != plan) write(dir, rest)
        return m
    }
}
