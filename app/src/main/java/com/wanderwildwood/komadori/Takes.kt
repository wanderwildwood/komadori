package com.wanderwildwood.komadori

/**
 * Takes (12-15): a stretch of the film shot again, with every version kept.
 *
 * Retake sets a marked stretch aside as a kept take (History.Kind.TAKE_OUT) and the
 * new take is shot in its place; Takes swaps a kept take back in (TAKE_SWAP), and the
 * one it replaces is kept in turn. Which stretch a frame belongs to, and which take,
 * is in its record ([TakeTag]), so the stretch is found wherever edits have moved it.
 * A kept take is a kept cut of a take kind: History parks its frames and never
 * collects them, as it does a cut back's.
 */
object Takes {

    /**
     * The data the [offset]th frame of a new take starts with: its take tag, and the
     * scene start and narration line the old take had at the same place. Scene names
     * and lines live on frames, so without this a retake of a scene's first frame (or
     * of a frame with a line) silently merged the scene into the one before and lost
     * the line, while a plain reshoot kept both.
     */
    fun newTakeMeta(out: List<FrameMeta>, offset: Int, tag: TakeTag): FrameMeta {
        val was = out.getOrNull(offset)
        return FrameMeta(take = tag, scene = was?.scene ?: "", voice = was?.voice ?: 0)
    }

    /** Whether the old take had a scene start or a line past the [shot] frames the new take has. */
    fun leftBehind(out: List<FrameMeta>, shot: Int): Boolean =
        out.drop(shot).any { it.scene.isNotEmpty() || it.voice > 0 }


    /** The run of frames around [i] that belong to the same stretch, or null if [i] belongs to none. */
    fun runAt(meta: List<FrameMeta>, i: Int): IntRange? {
        val g = meta.getOrNull(i)?.take?.group ?: return null
        var a = i
        while (a > 0 && meta[a - 1].take?.group == g) a--
        var b = i
        while (b < meta.lastIndex && meta[b + 1].take?.group == g) b++
        return a..b
    }

    /** The stretch the frames of [range] already are, when they all are one; else null. */
    fun groupOf(meta: List<FrameMeta>, range: IntRange): TakeTag? {
        val first = meta.getOrNull(range.first)?.take ?: return null
        return first.takeIf { range.all { meta.getOrNull(it)?.take == first } }
    }

    /** A number for a new stretch: past every one in the film and among the kept takes. */
    fun nextGroup(meta: List<FrameMeta>, kept: List<History.Cut>): Int =
        (meta.mapNotNull { it.take?.group } + kept.mapNotNull { groupOfKept(it) }).maxOrNull()?.plus(1) ?: 1

    /** A number for a new take of [group]: past the one in the film and every kept one. */
    fun nextNumber(group: Int, meta: List<FrameMeta>, kept: List<History.Cut>): Int =
        (meta.mapNotNull { it.take?.takeIf { t -> t.group == group }?.number } +
            kept.filter { groupOfKept(it) == group }.mapNotNull { numberOfKept(it) }).maxOrNull()?.plus(1) ?: 1

    /**
     * Kept takes of a stretch no frame of the film belongs to any more: a retake left
     * before its first frame by a call, a switch or a kill, or a stretch since deleted.
     * Takes cannot reach them (it starts from a frame of the stretch), so Kept cuts
     * offers them instead.
     */
    fun orphaned(kept: List<History.Cut>, meta: List<FrameMeta>): List<History.Cut> {
        val inFilm = meta.mapNotNull { it.take?.group }.toHashSet()
        return kept.filter { it.isTake && groupOfKept(it).let { g -> g == null || g !in inFilm } }
    }

    fun groupOfKept(c: History.Cut): Int? = c.meta.firstOrNull()?.take?.group
    fun numberOfKept(c: History.Cut): Int? = c.meta.firstOrNull()?.take?.number

    /** One line of the Takes list: a take's number, its length, and its kept cut (null: in the film). */
    data class Entry(val number: Int, val count: Int, val kept: History.Cut?)

    /** The takes of [group], in number order: the one in the film ([run]) and the kept ones. */
    fun entries(group: Int, run: IntRange, meta: List<FrameMeta>, kept: List<History.Cut>): List<Entry> {
        val inFilm = meta.getOrNull(run.first)?.take?.number ?: 0
        val others = kept.filter { groupOfKept(it) == group }
            .map { Entry(numberOfKept(it) ?: 0, it.count, it) }
        return (others + Entry(inFilm, run.last - run.first + 1, null)).sortedBy { it.number }
    }

    /**
     * The film's new order for [kept] swapped in at [at] in place of [outCount] frames:
     * Clip's encoding, a negative value naming the k-th frame brought in.
     */
    fun swapOrder(n: Int, at: Int, outCount: Int, keptCount: Int): List<Int> =
        (0 until at).toList() + (1..keptCount).map { -it } + (at + outCount until n).toList()

    /** The film's order with [range] taken out. */
    fun outOrder(n: Int, range: IntRange): List<Int> = (0 until n).filter { it !in range }
}
