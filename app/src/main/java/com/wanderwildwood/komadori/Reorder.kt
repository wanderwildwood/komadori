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
 * A single-frame delete and its undo are reorders too. A delete takes its frame to
 * .trash/ instead of .removed/ (with its raw and exposure backup, and its hold and
 * per-frame data written there before the plan), so "Undo delete" can bring it back.
 * An undo COPIES the trashed frame in under new_ names and empties the trash only
 * once its plan has placed the copy: killed before the plan, the copies are thrown
 * away and the trash still holds the frame; killed after, the plan finishes and the
 * trash is emptied, so the same frame can never be restored twice.
 *
 * The last-good bookmark ([Bookmark]) is carried through every reorder as an absolute
 * value in the plan, worked out by [Bookmark.after], and written when the files are
 * finished -- so a recovery never leaves a mark that describes the other order.
 *
 * Only these names are ever touched: frame_, src_ and new_ files in the sequence,
 * .thumbs/ and .originals/, .removed/, .trash/, the plan and the bookmark. Anything
 * else in a film's folder (.dope-plan, reference.*, soundtrack.*, exposure files)
 * is never read, moved or deleted.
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
        /** A whole copy, checked, or false and no partial file under [to]. Creates the parent. */
        fun copy(from: String, to: String): Boolean
    }

    const val PLAN = ".range-plan"
    const val REMOVED = ".removed"
    const val TRASH = ".trash"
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
        /** Where taken-out frames go: [REMOVED], or [TRASH] for a single delete. */
        removedTo: String = REMOVED,
        /** An undo: the trash is emptied once the restored copy is placed. */
        undo: Boolean = false,
        commit: (List<Int>, List<FrameMeta>) -> Boolean,
    ): Outcome {
        val existing = frames(fs)
        val mark = Bookmark.after(fs.read(Bookmark.FILE)?.let { Bookmark.decode(it) }, existing.size, order)
        val extras = Extras(removedTo, undo, mark)
        for (i in existing.indices.reversed()) {
            if (order.getOrNull(i) == i && existing[i] == frameName(i + 1)) continue
            move(fs, existing[i].removeSuffix(".jpg"), "src_%04d".format(i + 1))
        }
        if (!fs.writeAtomic(PLAN, Clip.encodePlan(order, holds, meta) + extras.encode())) {
            return Outcome.Failed("could not write the range plan", recover(fs))
        }
        // What the last edit took out is kept one edit deep -- but only an edit that
        // takes something out replaces it, and only once it is certain to happen. A
        // nudge or a paste leaves it alone, and so does an edit killed before its plan.
        // A single delete's trash was emptied before its plan, by prepareDelete.
        if (removedTo == REMOVED && existing.indices.any { it !in order }) {
            for (n in fs.list(REMOVED)) fs.delete(at(REMOVED, n))
        }
        place(fs, order)
        val landed = frames(fs).size
        if (landed != order.size) return Outcome.Failed("placed $landed of ${order.size} frames", Recovery.Held)
        sweep(fs, removedTo)
        finish(fs, extras)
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

    /**
     * What the order did not name. Removed frames are kept; staging is not. Safe to
     * repeat. Into the trash a frame goes under the names Undo looks for, with its
     * exposure backup; into .removed/ under its old number, as the clipboard already
     * holds the backups of a cut.
     */
    private fun sweep(fs: Fs, removedTo: String) {
        val trash = removedTo == TRASH
        for (n in fs.list("")) {
            if (n.startsWith("src_")) {
                val to = if (trash) at(TRASH, "frame." + n.substringAfterLast('.'))
                    else at(REMOVED, n.replaceFirst("src_", "frame_"))
                if (!fs.rename(n, to)) fs.delete(n)
            } else if (n.startsWith("new_")) fs.delete(n)
        }
        for (d in DERIVED) for (n in fs.list(d)) {
            if (trash && d == ".originals" && n.startsWith("src_")) {
                if (!fs.rename(at(d, n), at(TRASH, "original.jpg"))) fs.delete(at(d, n))
            } else if (n.startsWith("src_") || n.startsWith("new_")) fs.delete(at(d, n))
        }
    }

    /** After the files: the bookmark, and an undo's trash. Absolute, so safe to repeat. */
    private fun finish(fs: Fs, extras: Extras) {
        when (val m = extras.mark) {
            Bookmark.After.Keep -> {}
            Bookmark.After.Drop -> fs.delete(Bookmark.FILE)
            is Bookmark.After.Set -> fs.writeAtomic(Bookmark.FILE, Bookmark.encode(m.mark))
        }
        if (extras.undo) clearTrash(fs)
    }

    /**
     * Only a delete's own files. A removed soundtrack is set aside in the same folder,
     * and emptying the whole of it on every delete threw that away as well.
     */
    private val TRASHED = listOf("index", "hold", "meta", "frame.jpg", "frame.dng", "original.jpg")

    private fun clearTrash(fs: Fs) {
        for (n in TRASHED) if (fs.exists(at(TRASH, n))) fs.delete(at(TRASH, n))
    }

    /** What a plan carries beyond the order, the holds and the per-frame data. */
    private data class Extras(val removedTo: String, val undo: Boolean, val mark: Bookmark.After) {
        // Lines Clip.decodePlan does not read, so a plan without them is still a plan.
        fun encode(): String = buildString {
            if (removedTo != REMOVED) append("\nremoved=").append(removedTo)
            if (undo) append("\nundo=1")
            when (mark) {
                Bookmark.After.Keep -> {}
                Bookmark.After.Drop -> append("\nmark=none")
                is Bookmark.After.Set -> append("\nmark=")
                    .append("${mark.mark.index},${mark.mark.count},${if (mark.mark.dng) 1 else 0}")
            }
        }

        companion object {
            fun decode(text: String): Extras {
                var removedTo = REMOVED
                var undo = false
                var mark: Bookmark.After = Bookmark.After.Keep
                for (l in text.split('\n')) {
                    val t = l.trim()
                    when {
                        t == "removed=$TRASH" -> removedTo = TRASH
                        t == "undo=1" -> undo = true
                        t == "mark=none" -> mark = Bookmark.After.Drop
                        t.startsWith("mark=") -> {
                            val p = t.removePrefix("mark=").split(',').map { it.toIntOrNull() }
                            if (p.size == 3 && p.all { it != null } && p[0]!! >= 1 && p[1]!! >= p[0]!!)
                                mark = Bookmark.After.Set(Bookmark.Mark(p[0]!!, p[1]!!, p[2] == 1))
                        }
                    }
                }
                return Extras(removedTo, undo, mark)
            }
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
        val extras = Extras.decode(text)
        sweep(fs, extras.removedTo)
        finish(fs, extras)
        return Recovery.Finished(plan)
    }

    /** Called once timing.txt describes the finished order: the plan has done its job. */
    fun settle(fs: Fs) {
        if (fs.exists(PLAN) && !staged(fs)) fs.delete(PLAN)
    }

    /** What a delete or an undo will hand to [apply]. */
    data class Prepared(val order: List<Int>, val holds: List<Int>, val meta: List<FrameMeta>, val at: Int)

    /**
     * Get the trash ready for deleting position [idx]: emptied (only the last delete
     * is undoable), then the frame's position, hold and per-frame data written there.
     * All before the plan: killed here, the film is untouched and the trash holds no
     * frame, so Undo has nothing to offer rather than the wrong thing.
     */
    fun prepareDelete(fs: Fs, idx: Int, holds: List<Int>, meta: List<FrameMeta>): Prepared? {
        val n = frames(fs).size
        if (idx !in 0 until n) return null
        clearTrash(fs)
        fs.writeAtomic(at(TRASH, "index"), "$idx")
        fs.writeAtomic(at(TRASH, "hold"), "${holds.getOrElse(idx) { 1 }.coerceAtLeast(1)}")
        FrameData.encode(0, meta.getOrElse(idx) { FrameMeta.NONE })
            ?.let { fs.writeAtomic(at(TRASH, "meta"), it) }
        val order = Clip.orderAfterDelete(n, idx, idx)
        return Prepared(order, Clip.holdsAfter(order, holds, emptyList()),
            FrameData.after(order, meta, emptyList()), idx)
    }

    /** What [prepareUndo] found. */
    sealed class Undo {
        object NothingToUndo : Undo()
        object CopyFailed : Undo()
        data class Ready(val prepared: Prepared) : Undo()
    }

    /**
     * Copy the trashed frame in under new_ names -- the trash keeps it until the plan
     * has placed the copy -- and work out where it goes: where it was, or the end of a
     * film that has since become shorter ([Projects.undoSlot]).
     */
    fun prepareUndo(fs: Fs, holds: List<Int>, meta: List<FrameMeta>): Undo {
        val recorded = fs.read(at(TRASH, "index"))?.trim()?.toIntOrNull()
        if (recorded == null || !fs.exists(at(TRASH, "frame.jpg"))) return Undo.NothingToUndo
        val n = frames(fs).size
        val slot = Projects.undoSlot(recorded, n)
        val hold = fs.read(at(TRASH, "hold"))?.trim()?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val m = fs.read(at(TRASH, "meta"))?.let { FrameData.decode(it)?.second } ?: FrameMeta.NONE
        val copies = listOf(
            at(TRASH, "frame.jpg") to "new_0001.jpg",
            at(TRASH, "frame.dng") to "new_0001.dng",
            at(TRASH, "original.jpg") to at(".originals", "new_0001.jpg"),
        )
        for ((from, to) in copies) {
            if (fs.exists(to)) fs.delete(to)
            if (fs.exists(from) && !fs.copy(from, to)) {
                for ((_, t) in copies) if (fs.exists(t)) fs.delete(t)
                return Undo.CopyFailed
            }
        }
        val order = Clip.orderAfterPaste(n, slot, 1)
        return Undo.Ready(Prepared(order, Clip.holdsAfter(order, holds, listOf(hold)),
            FrameData.after(order, meta, listOf(m)), slot))
    }

    /** The order that swaps positions [a] and [b] of an [n]-frame film. */
    fun swap(n: Int, a: Int, b: Int): List<Int> =
        Clip.identity(n).toMutableList().also { if (a in it.indices && b in it.indices) { it[a] = b; it[b] = a } }
}
