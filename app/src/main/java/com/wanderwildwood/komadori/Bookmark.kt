package com.wanderwildwood.komadori

import java.io.File

/**
 * The last frame that was saved completely, written after the save and not before.
 *
 * Resume used to be: open the newest-named sequence that has frames, count its JPEGs,
 * shoot the next number. That is right when the process died between shots and wrong
 * when it died after the JPEG was placed and before its raw was written, leaving a
 * frame that counts but is not whole; nothing said so.
 *
 * Which sequence to reopen is [Projects.resumeTarget]'s job (the one that was open).
 *
 * The file lives in the sequence and is replaced by rename ([Atomic]), so after any
 * kill it holds the previous mark or this one.
 */
object Bookmark {
    const val FILE = "last-good.txt"

    /**
     * @param index frame that was just saved (1-based)
     * @param count how many frames the sequence held once it was saved
     * @param dng whether a raw was expected beside each frame
     */
    data class Mark(val index: Int, val count: Int, val dng: Boolean)

    fun encode(m: Mark) = "komadori-bookmark 1\n${m.index} ${m.count} ${if (m.dng) 1 else 0}\n"

    fun decode(text: String): Mark? {
        val lines = text.lines()
        if (lines.size < 2 || lines[0] != "komadori-bookmark 1") return null
        val p = lines[1].split(' ')
        if (p.size != 3) return null
        val i = p[0].toIntOrNull() ?: return null
        val c = p[1].toIntOrNull() ?: return null
        if (i < 1 || c < i || p[2] != "0" && p[2] != "1") return null
        return Mark(i, c, p[2] == "1")
    }

    fun write(dir: File, m: Mark): Boolean = Atomic.write(File(dir, FILE), encode(m))

    fun read(dir: File): Mark? = runCatching { decode(File(dir, FILE).readText()) }.getOrNull()

    enum class Kind {
        /** Nothing recorded, or edits since have made the record meaningless. */
        UNKNOWN,
        /** The sequence is exactly as the last save left it. */
        CLEAN,
        /** Frames landed after the last save and at least one is missing its raw. */
        UNFINISHED,
    }

    /** @param next the number the next shutter press will take */
    data class Resume(val kind: Kind, val next: Int, val unfinished: List<Int>)

    /**
     * @param frames the numbers of the frames on disk, ascending
     * @param hasRaw whether frame n has its raw
     */
    fun resume(mark: Mark?, frames: List<Int>, hasRaw: (Int) -> Boolean): Resume {
        // The same rule an append takes: past the highest name as well as the count, so a
        // gap left by an interrupted insert does not make "next" land on a frame.
        val next = Projects.appendNumber(frames.map { "frame_%04d.jpg".format(it) }, frames.size)
        if (mark == null || frames.size < mark.count) return Resume(Kind.UNKNOWN, next, emptyList())
        if (frames.size == mark.count) return Resume(Kind.CLEAN, next, emptyList())
        // More frames than the mark knew of: appended after it, and the bookmark was not
        // written, so the save did not finish. They are whole unless a raw is missing.
        val extra = frames.drop(mark.count)
        val bad = if (mark.dng) extra.filter { !hasRaw(it) } else emptyList()
        return Resume(if (bad.isEmpty()) Kind.CLEAN else Kind.UNFINISHED, next, bad)
    }

    /** What a reorder does to the mark: leave it, remove it, or set it to this. */
    sealed class After {
        object Keep : After()
        object Drop : After()
        data class Set(val mark: Mark) : After()
    }

    /**
     * The mark once a film of [oldCount] frames is put into [order] (see Clip).
     *
     * The mark is positional: the first `count` frames are known whole, and only the
     * ones after them are checked for a missing raw on the next open. A reorder moves
     * frames across that line, so the line has to move with them, or a delete leaves
     * it pointing past the film and an insert, paste or undo pushes a healthy frame --
     * a title card, an imported picture, which have no raw by nature -- over it to be
     * reported as "saved without its raw".
     *
     * Frames from after the mark that still end the film keep their place after it.
     * If there are none, the whole film is whole. If they no longer end it, they can
     * no longer be told apart by position, and the mark covers the whole film: the
     * missing raw was reported where it happened, and the next good frame would have
     * moved the mark past it in any case. A film that already had fewer frames than
     * the mark expects stays as it is -- that is the "cannot say" state.
     */
    fun after(mark: Mark?, oldCount: Int, order: List<Int>): After {
        if (mark == null || oldCount < mark.count) return After.Keep
        val n = order.size
        val late = order.indices.filter { order[it] >= mark.count }
        val tail = late.isEmpty() || late == ((n - late.size) until n).toList()
        val count = if (tail) n - late.size else n
        return if (count >= 1) After.Set(Mark(count, count, mark.dng)) else After.Drop
    }
}
