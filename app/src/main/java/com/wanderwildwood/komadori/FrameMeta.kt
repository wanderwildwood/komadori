package com.wanderwildwood.komadori

import java.net.URLDecoder
import java.net.URLEncoder

/**
 * What the app knows about one frame beyond its picture and its hold.
 *
 * A frame is the JPEG, its raw, a thumbnail, an exposure backup and a hold -- and
 * now this. It moves wherever the hold moves: every path that renumbers carries both
 * (FrameData.after does for the range edits what Clip.holdsAfter does for holds),
 * and it is written into timing.txt in the same staged write as the holds, so the
 * two can never disagree on disk.
 *
 * Why timing.txt and not a file of its own: a separate file is a second write that
 * can fail or be interrupted while the first one landed, leaving data that describes
 * a different order of frames than the holds beside it -- a title card's text on a
 * photograph, an adjustment on the wrong beat. Inside timing.txt it is one write.
 * And an older build that does not know these lines simply ignores them (every key
 * it does not recognise falls through), and on its next save drops them: the extra
 * data is lost, but nothing is ever applied to the wrong frame, which is what an
 * orphaned side file would do after that older build renumbered without it.
 */
data class FrameMeta(
    /** Set when this frame is a title card the app drew, so it can be edited again. */
    val card: Card? = null,
    /** Brightness, contrast and saturation, applied at export only. */
    val adjust: Adjust = Adjust.NONE,
    /**
     * A mark laid against the sound track -- a mouth shape, a beat -- on the frame it
     * was animated on. Empty for none. A frame index, not a time, so it moves with
     * the drawing; Soundtrack.marks gives it a time through the holds.
     */
    val label: String = "",
    /**
     * Which retaken stretch this frame belongs to, and which take of it (Takes,
     * 12-15). Carried with the frame through every move, undo and renumber, so the
     * stretch can be found again wherever it has gone.
     */
    val take: TakeTag? = null,
    /**
     * The name of the scene that starts on this frame, or empty when none does
     * ([Scenes], 12-18). On the frame, so the scene's start goes where the frame goes.
     */
    val scene: String = "",
    /**
     * The number of the narration line that starts on this frame, or 0 for none
     * ([Narration], 12-18). On the frame, so the line starts where the frame is.
     */
    val voice: Int = 0,
) {
    val isDefault get() = this == NONE

    companion object {
        val NONE = FrameMeta()
    }
}

/** A frame's place among takes: stretch [group], take [number] (both from 1). */
data class TakeTag(val group: Int, val number: Int)

/** A title or credit card: text on plain black or white. */
data class Card(val text: String, val dark: Boolean = true)

/** Reading and writing [FrameMeta], and moving it with its frames. */
object FrameData {

    /** The line prefix in timing.txt, the range plan and the clipboard manifest. */
    const val KEY = "fx="

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun dec(s: String) = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrNull()

    /**
     * One frame as one line, `fx=<0-based index> field=value ...`, or null when there
     * is nothing to say about it. Values are URL-encoded, so a card's spaces, line
     * breaks and equals signs cannot split a field.
     */
    fun encode(index: Int, m: FrameMeta): String? {
        if (m.isDefault) return null
        val parts = mutableListOf("$KEY$index")
        m.card?.let { parts += "card=" + (if (it.dark) "d:" else "l:") + enc(it.text) }
        if (m.label.isNotEmpty()) parts += "label=" + enc(m.label)
        m.take?.let { parts += "take=${it.group}.${it.number}" }
        if (m.scene.isNotEmpty()) parts += "scene=" + enc(m.scene)
        if (m.voice > 0) parts += "voice=${m.voice}"
        if (!m.adjust.isIdentity) parts += "adj=" + listOf(
            m.adjust.brightness, m.adjust.contrast, m.adjust.saturation,
        ).joinToString(",") { java.lang.String.format(java.util.Locale.US, "%.3f", it) }
        return parts.joinToString(" ")
    }

    fun encodeLines(list: List<FrameMeta>): List<String> =
        list.mapIndexedNotNull { i, m -> encode(i, m) }

    /**
     * One line back, or null when it is not one of ours or cannot be trusted.
     *
     * An unknown field is skipped rather than refused: a later build may add one,
     * and an earlier build reading it should keep what it does understand.
     */
    fun decode(line: String): Pair<Int, FrameMeta>? {
        val t = line.trim()
        if (!t.startsWith(KEY)) return null
        val fields = t.removePrefix(KEY).split(' ').filter { it.isNotEmpty() }
        val index = fields.firstOrNull()?.toIntOrNull() ?: return null
        if (index < 0) return null
        var m = FrameMeta.NONE
        for (f in fields.drop(1)) {
            val k = f.substringBefore('=')
            val v = f.substringAfter('=', "")
            when (k) {
                "card" -> {
                    val dark = when {
                        v.startsWith("d:") -> true
                        v.startsWith("l:") -> false
                        else -> return null
                    }
                    val text = dec(v.substring(2)) ?: return null
                    m = m.copy(card = Card(text, dark))
                }
                "label" -> m = m.copy(label = dec(v) ?: return null)
                "scene" -> m = m.copy(scene = dec(v) ?: return null)
                "voice" -> m = m.copy(voice = v.toIntOrNull()?.takeIf { it > 0 } ?: return null)
                "adj" -> {
                    // Parsed with toFloatOrNull, which reads only a point, and written
                    // in Locale.US for the same reason the export durations are.
                    val v = v.split(',').map { it.toFloatOrNull() ?: return null }
                    if (v.size != 3) return null
                    m = m.copy(adjust = Adjust(v[0], v[1], v[2]).clamped())
                }
                "take" -> {
                    val g = v.substringBefore('.').toIntOrNull()
                    val n = v.substringAfter('.', "").toIntOrNull()
                    if (g == null || n == null || g < 1 || n < 1) return null
                    m = m.copy(take = TakeTag(g, n))
                }
            }
        }
        return index to m
    }

    /** Every line of ours among [lines], placed by index into a list of [n]. */
    fun decodeLines(lines: List<String>, n: Int): MutableList<FrameMeta> {
        val out = MutableList(n.coerceAtLeast(0)) { FrameMeta.NONE }
        for (l in lines) {
            val (i, m) = decode(l) ?: continue
            if (i < out.size) out[i] = m
        }
        return out
    }

    /** Padded with nothing-to-say, or cut from the end, to exactly [n] -- as holds are. */
    fun fit(list: MutableList<FrameMeta>, n: Int) {
        while (list.size < n) list.add(FrameMeta.NONE)
        while (list.size > n) list.removeAt(list.lastIndex)
    }

    /**
     * What each position carries once the sequence is in [order] -- Clip's order
     * encoding, where a negative value names a clipboard frame. The same rule as
     * Clip.holdsAfter: a position with nothing on record has nothing, rather than
     * borrowing its neighbour's.
     */
    fun after(order: List<Int>, current: List<FrameMeta>, clip: List<FrameMeta>): List<FrameMeta> =
        order.map { s ->
            if (s >= 0) current.getOrElse(s) { FrameMeta.NONE }
            else clip.getOrElse(-s - 1) { FrameMeta.NONE }
        }
}
