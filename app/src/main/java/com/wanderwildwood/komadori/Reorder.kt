package com.wanderwildwood.komadori

/**
 * Every change to the ORDER of a film's frames: a range cut, paste or move, a single
 * frame nudged one place, and a frame inserted mid-film. One mechanism, over an
 * abstract filesystem, so that a process killed at any step can be replayed in a test.
 *
 * ⚠ The invariant, after a kill at ANY point and the recovery that follows it:
 * the frames on disk are either all in the old order or all in the new one, and
 * timing.txt's holds and per-frame data are in that SAME order. A frame's JPEG, its
 * raw, its thumbnail and its exposure backup always sit under the same number. A frame
 * taken out is in .removed/, never gone.
 *
 * How the steps are ordered to make that true:
 *
 *  1. Every frame whose position changes goes out to a src_ name carrying the
 *     position it came FROM. A frame that stays where it is, under the name it
 *     should have, is not touched -- so a nudge renames two frames, not the film.
 *     Killed here: no plan, so recovery puts the src_ names back. Old order, old
 *     timing.
 *  2. The plan -- the new order, and the holds and per-frame data in that order -- is
 *     written whole or not at all.
 *  3. Each final position is filled from the src_ (or new_) name the plan gives it.
 *  4. What the plan did not name goes to .removed/.
 *  5. timing.txt is written in the new order.
 *  6. Only then is the plan deleted.
 *     Killed anywhere from 2 to 6: the plan is there, so recovery finishes 3 and 4
 *     (both safe to repeat) and the timing is written from the plan, not from the
 *     file. New order, new timing. The plan used to be deleted BEFORE the timing was
 *     written, and a kill in between left the pictures moved and their holds not.
 *
 * Paths are relative to the sequence directory: "frame_0001.jpg",
 * ".thumbs/frame_0001.jpg", ".originals/frame_0001.jpg", ".removed/frame_0004.jpg".
 */
object Reorder {

    /** The few filesystem operations the mechanism uses, so a test can kill any one. */
    interface Fs {
        /** Names directly inside [sub] ("" for the sequence itself); empty if none. */
        fun list(sub: String): List<String>
        fun exists(path: String): Boolean
        /** Replaces an existing target, as rename(2) does. Creates the parent. */
        fun rename(from: String, to: String): Boolean
        fun delete(path: String)
        /** The old contents or the new, never part of either. */
        fun writeAtomic(path: String, text: String): Boolean
        fun read(path: String): String?
    }

    const val PLAN = ".range-plan"
    const val REMOVED = ".removed"
    private val DERIVED = listOf(".thumbs", ".originals")
    private val KINDS = listOf("jpg", "dng")

    fun frameName(n: Int) = "frame_%04d.jpg".format(n)

    fun frames(fs: Fs): List<String> =
        fs.list("").filter { it.startsWith("frame_") && it.endsWith(".jpg") }
            .sortedBy { Projects.frameIndex(it) }

    /** Anything still under a working name, in the sequence or beside it. */
    fun staged(fs: Fs): Boolean =
        (listOf("") + DERIVED).any { d ->
            fs.list(d).any { it.startsWith("src_") || it.startsWith("new_") }
        }

    private fun at(sub: String, name: String) = if (sub.isEmpty()) name else "$sub/$name"

    /** A frame's raw and picture first, then what is derived from it. */
    private fun move(fs: Fs, fromStem: String, toStem: String) {
        for (ext in KINDS) {
            val f = "$fromStem.$ext"
            if (fs.exists(f)) fs.rename(f, "$toStem.$ext")
        }
        for (d in DERIVED) {
            val f = at(d, "$fromStem.jpg")
            if (fs.exists(f)) fs.rename(f, at(d, "$toStem.jpg"))
        }
    }

    sealed class Outcome {
        object Done : Outcome()
        /** The files are in the new order but timing.txt could not be written; the plan stays. */
        object TimingPending : Outcome()
        /** Something refused part way; recovery ran and says where the film is. */
        data class Failed(val reason: String, val recovered: Recovery) : Outcome()
    }

    sealed class Recovery {
        object NothingToDo : Recovery()
        /** No plan had been written, so nothing had moved: put back as it was. */
        object RolledBack : Recovery()
        /** A plan that will not decode. Rolled back as far as the src_ names allow. */
        object Unreadable : Recovery()
        /** Could not be finished; everything left as it lies, plan included. */
        object Held : Recovery()
        /** Files finished; the caller writes [plan]'s timing, then calls [settle]. */
        data class Finished(val plan: Clip.Plan) : Recovery()
    }

    /**
     * Put the film into [order] (see [Clip] for what an order is). Clipboard or
     * captured frames for the negative entries must already be under new_ names.
     *
     * @param commit writes the holds and per-frame data, in the new order, to
     *   timing.txt; false if it could not.
     */
    fun apply(
        fs: Fs,
        order: List<Int>,
        holds: List<Int>,
        meta: List<FrameMeta>,
        commit: (List<Int>, List<FrameMeta>) -> Boolean,
    ): Outcome {
        val existing = frames(fs)
        for (i in existing.indices.reversed()) {
            if (order.getOrNull(i) == i && existing[i] == frameName(i + 1)) continue
            move(fs, existing[i].removeSuffix(".jpg"), "src_%04d".format(i + 1))
        }
        if (!fs.writeAtomic(PLAN, Clip.encodePlan(order, holds, meta))) {
            return Outcome.Failed("could not write the range plan", recover(fs))
        }
        // What the last edit took out is kept one edit deep -- but only an edit that
        // takes something out replaces it, and only once it is certain to happen. A
        // nudge or a paste leaves it alone, and so does an edit killed before its plan.
        if (existing.indices.any { it !in order }) {
            for (n in fs.list(REMOVED)) fs.delete(at(REMOVED, n))
        }
        place(fs, order)
        val landed = frames(fs).size
        if (landed != order.size) return Outcome.Failed("placed $landed of ${order.size} frames", Recovery.Held)
        sweep(fs)
        if (!commit(holds, meta)) return Outcome.TimingPending
        settle(fs)
        return Outcome.Done
    }

    /** Every final position filled from the name that holds it. Safe to repeat. */
    private fun place(fs: Fs, order: List<Int>) {
        order.forEachIndexed { idx, s ->
            val from = if (s >= 0) "src_%04d".format(s + 1) else "new_%04d".format(-s)
            move(fs, from, "frame_%04d".format(idx + 1))
        }
    }

    /** What the order did not name. Removed frames are kept; staging is not. Safe to repeat. */
    private fun sweep(fs: Fs) {
        for (n in fs.list("")) {
            if (n.startsWith("src_")) {
                if (!fs.rename(n, at(REMOVED, n.replaceFirst("src_", "frame_")))) fs.delete(n)
            } else if (n.startsWith("new_")) fs.delete(n)
        }
        for (d in DERIVED) for (n in fs.list(d)) {
            if (n.startsWith("src_") || n.startsWith("new_")) fs.delete(at(d, n))
        }
    }

    /**
     * Put every src_ name back under the number it came from. Derived files first,
     * so a kill part way leaves src_ frames behind and the next open does this again.
     */
    private fun rollBack(fs: Fs) {
        for (d in DERIVED + "") for (n in fs.list(d)) {
            when {
                n.startsWith("src_") -> fs.rename(at(d, n), at(d, n.replaceFirst("src_", "frame_")))
                n.startsWith("new_") -> fs.delete(at(d, n))
            }
        }
    }

    /** Bring an interrupted reorder to one side or the other. Safe to repeat. */
    fun recover(fs: Fs): Recovery {
        val text = fs.read(PLAN)
        if (text == null) {
            if (!staged(fs)) return Recovery.NothingToDo
            rollBack(fs)
            return Recovery.RolledBack
        }
        val plan = Clip.decodePlan(text)
        if (plan == null) {
            rollBack(fs)
            fs.delete(PLAN)
            return Recovery.Unreadable
        }
        place(fs, plan.order)
        if (frames(fs).size != plan.order.size) return Recovery.Held
        sweep(fs)
        return Recovery.Finished(plan)
    }

    /** Called once timing.txt describes the finished order: the plan has done its job. */
    fun settle(fs: Fs) {
        if (fs.exists(PLAN) && !staged(fs)) fs.delete(PLAN)
    }

    /** The order that swaps positions [a] and [b] of an [n]-frame film. */
    fun swap(n: Int, a: Int, b: Int): List<Int> =
        Clip.identity(n).toMutableList().also { if (a in it.indices && b in it.indices) { it[a] = b; it[b] = a } }
}
