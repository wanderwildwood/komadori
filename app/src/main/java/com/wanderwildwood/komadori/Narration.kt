package com.wanderwildwood.komadori

/**
 * Narration (12-18): lines spoken over the film, recorded in the app.
 *
 * A line is a sound file of its own in the film's folder (`voice_0003.m4a`) and a
 * number on the frame it starts at ([FrameMeta.voice]). The number is part of the
 * frame's record, so the line starts where its frame is, wherever edits have moved
 * it, and each line is recorded again or deleted without touching another. The
 * film's imported sound stays its own track; Export mixes the two, each at its own
 * loudness ([ExportOptions]).
 *
 * A deleted line's file is set aside under a `.gone` name, not unlinked, so Undo can
 * bring the line back; such files are cleared after [KEEP_GONE_DAYS].
 */
object Narration {

    const val PREFIX = "voice_"
    const val EXT = ".m4a"
    const val GONE = ".gone"
    const val KEEP_GONE_DAYS = 30

    /** The loudness steps a tap goes through, in percent. */
    val LEVELS = listOf(25, 50, 75, 100, 150, 200)
    const val DEFAULT_LEVEL = 100

    fun fileName(id: Int): String = "%s%04d%s".format(PREFIX, id, EXT)

    /** The line a file name is, kept or set aside; null for any other file. */
    fun idOf(name: String): Int? {
        val stem = name.removeSuffix(GONE)
        if (!stem.startsWith(PREFIX) || !stem.endsWith(EXT)) return null
        return stem.removePrefix(PREFIX).removeSuffix(EXT).toIntOrNull()?.takeIf { it > 0 }
    }

    /** A number for a new line: past every file in the folder and every number a frame carries. */
    fun nextId(fileNames: Collection<String>, meta: List<FrameMeta>): Int =
        (fileNames.mapNotNull { idOf(it) } + meta.map { it.voice }).maxOrNull()?.coerceAtLeast(0)?.plus(1) ?: 1

    /**
     * The kept line files in [fileNames] whose number nothing names ([named]: every
     * frame, every history step, every kept cut and take). A line goes with its frame
     * when the frame is deleted or retaken, and a recording undone leaves its file;
     * once no step can bring it back it is set aside, and cleared in its time.
     */
    fun unnamed(fileNames: Collection<String>, named: Set<Int>): List<String> =
        fileNames.filter { !it.endsWith(GONE) && idOf(it)?.let { id -> id !in named } == true }

    /** A stored loudness to one of the steps; anything else is the default. */
    fun level(stored: Int?): Int = stored?.takeIf { it in LEVELS } ?: DEFAULT_LEVEL

    /** The step after [level], round to the first after the last. */
    fun nextLevel(level: Int): Int = LEVELS[(LEVELS.indexOf(level(level)) + 1) % LEVELS.size]

    /** One line: the frame it starts at (0-based) and its number. */
    data class Line(val frame: Int, val id: Int)

    /** The film's lines, in the order they start. */
    fun lines(meta: List<FrameMeta>, n: Int = meta.size): List<Line> =
        (0 until minOf(n, meta.size)).filter { meta[it].voice > 0 }.map { Line(it, meta[it].voice) }

    /** A line as Export places it: its number and when it starts, counted from the first frame made. */
    data class Placed(val id: Int, val startUs: Long)

    /**
     * Where each line that starts inside [part] begins in a movie of those frames.
     * A line that starts before [part] is not in it, even if it would still be
     * speaking: one scene of a film carries the lines that start in it.
     */
    fun placed(lines: List<Line>, holdAt: (Int) -> Int, fps: Int, part: IntRange): List<Placed> =
        lines.filter { it.frame in part }.map { l ->
            Placed(l.id, Mp4Plan.durationUs((part.first until l.frame).map(holdAt), fps))
        }

    /** Whether Export has to make a mixed track, or can carry the film's sound across as it is. */
    fun needsMix(hasSound: Boolean, soundLevel: Int, placed: List<Placed>): Boolean =
        placed.isNotEmpty() || (hasSound && level(soundLevel) != DEFAULT_LEVEL)
}
