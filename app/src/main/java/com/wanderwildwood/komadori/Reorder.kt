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
 * Every edit the app makes now is a step of the film's [History] ([Hist]): what it
 * takes out is parked in that step, numbered by place, rather than sent to .removed/,
 * and an undo or a redo is a reorder that brings parked frames back. The plan names
 * the park and carries the history's new head, which is written with the bookmark.
 *
 * Before that, a single-frame delete took its frame to .trash/ instead (with its raw
 * and exposure backup, and its hold and per-frame data written there before the
 * plan), and "Undo delete" COPIED it back in under new_ names, emptying the trash
 * only once its plan had placed the copy. That path stays, so a plan an older build
 * left behind is still finished the way it was written.
 *
 * The last-good bookmark ([Bookmark]) is carried through every reorder as an absolute
 * value in the plan, worked out by [Bookmark.after], and written when the files are
 * finished -- so a recovery never leaves a mark that describes the other order.
 *
 * Only these names are ever touched: frame_, src_ and new_ files in the sequence,
 * .thumbs/ and .originals/, .removed/, .trash/, a history step's park and head, the
 * plan and the bookmark. Anything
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
        /** A file's length in bytes, 0 when there is none. Only [History]'s disk budget asks. */
        fun size(path: String): Long = 0L
        /**
         * Puts a file's contents on the disk before what relies on them goes on, so a
         * power cut cannot leave it empty or short. Nothing to do where there is no disk.
         */
        fun sync(path: String) {}
    }

    /**
     * An edit that is a step of the film's [History]. What it takes out is parked in
     * [park], numbered by position, instead of going to .removed/ or .trash/; what it
     * brings in comes out of [take] (a step being undone or redone) instead of from
     * new_ names; and [head], the history as it stands once the edit is done, is
     * written with the bookmark -- after the files, before the timing, from the plan,
     * so a kill anywhere leaves the history describing the order on disk.
     *
     * @param old how many frames the film had before: the frames taken out are
     *   numbered by their place among those
     */
    data class Hist(val park: String, val take: String?, val old: Int, val head: String)

    const val PLAN = ".range-plan"
    const val REMOVED = ".removed"
    const val TRASH = ".trash"
    /** Thumbnails: a cache, made again from the frame whenever one is missing. */
    private const val THUMBS = ".thumbs"
    private val DERIVED = listOf(THUMBS, ".originals") + Passes.DIRS

    /** The folders beside the film that hold copies of its frames under the frames' names. */
    val derivedDirs: List<String> get() = DERIVED

    /**
     * What beside a frame is kept with it, not made again: the exposure backup and the
     * exposure passes. Each with the tag its parked name carries ("0001.orig.jpg") and
     * its name in an older build's trash.
     */
    private data class Kept(val dir: String, val tag: String, val trash: String)
    private val KEPT = listOf(
        Kept(".originals", "orig", "original.jpg"),
        Kept(Passes.DARK, "dark", "pass-dark.jpg"),
        Kept(Passes.BRIGHT, "bright", "pass-bright.jpg"),
    )
    private fun kept(d: String) = KEPT.firstOrNull { it.dir == d }

    /** Every kept companion's folder, its parked tag and its trash name. */
    val keptCompanions: List<Triple<String, String, String>> get() = KEPT.map { Triple(it.dir, it.tag, it.trash) }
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

    /**
     * [fs] with exists() answered from one listing of each folder, kept up to date by
     * the renames made through it. A reorder asks whether each of a frame's six files
     * is there before moving it, twice per frame moved: on a long film that was tens
     * of thousands of filesystem calls on the UI thread for one delete near the start.
     * Anything this cannot follow (a refused rename, a delete, a write) forgets the
     * folders it touched, which are listed again when next asked about.
     */
    internal class Listed(private val fs: Fs) : Fs by fs {
        private val seen = HashMap<String, MutableSet<String>>()

        private fun dirOf(path: String) = path.substringBeforeLast('/', "")
        private fun nameOf(path: String) = path.substringAfterLast('/')
        private fun names(sub: String) = seen.getOrPut(sub) { fs.list(sub).toHashSet() }

        /** Forget [path]'s folder, and everything inside [path] if it is a folder itself. */
        private fun forget(path: String) {
            seen.remove(dirOf(path))
            seen.keys.removeAll { it == path || it.startsWith("$path/") }
        }

        override fun list(sub: String): List<String> = fs.list(sub).also { seen[sub] = it.toHashSet() }
        override fun exists(path: String) = nameOf(path) in names(dirOf(path))
        override fun rename(from: String, to: String): Boolean {
            val ok = fs.rename(from, to)
            val fromDir = seen[dirOf(from)]
            val toDir = seen[dirOf(to)]
            if (ok && fromDir != null && toDir != null && from !in seen && to !in seen &&
                seen.keys.none { it.startsWith("$from/") || it.startsWith("$to/") }) {
                fromDir.remove(nameOf(from))
                // Into a folder that was empty, which the rename may have just made: its
                // own folder's listing would no longer be true.
                if (toDir.isEmpty()) forget(dirOf(to))
                toDir.add(nameOf(to))
            } else { forget(from); forget(to) }
            return ok
        }
        override fun delete(path: String) { fs.delete(path); forget(path) }
        override fun writeAtomic(path: String, text: String) = fs.writeAtomic(path, text).also { forget(path) }
        override fun copy(from: String, to: String) = fs.copy(from, to).also { forget(to) }
    }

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
        /** A step of the film's history; see [Hist]. Takes the place of [removedTo]. */
        hist: Hist? = null,
        commit: (List<Int>, List<FrameMeta>) -> Boolean,
    ): Outcome {
        val existing = frames(fs)
        val mark = Bookmark.after(fs.read(Bookmark.FILE)?.let { Bookmark.decode(it) }, existing.size, order)
        val extras = Extras(removedTo, undo, mark, hist)
        val out = Listed(fs)
        for (i in existing.indices.reversed()) {
            if (order.getOrNull(i) == i && existing[i] == frameName(i + 1)) continue
            move(out, existing[i].removeSuffix(".jpg"), "src_%04d".format(i + 1))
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
        // Listed afresh: the plan and the emptied .removed/ went in since the last listing.
        place(Listed(fs), order, hist?.take)
        val landed = frames(fs).size
        if (landed != order.size) return Outcome.Failed("placed $landed of ${order.size} frames", Recovery.Held)
        sweep(fs, removedTo, order, hist)
        val noted = finish(fs, extras)
        if (!commit(holds, meta)) return Outcome.TimingPending
        // A history that could not be written keeps the plan, so the next open writes it.
        if (!noted) return Outcome.TimingPending
        settle(fs)
        return Outcome.Done
    }

    /**
     * Every final position filled from the name that holds it. Safe to repeat. A
     * negative entry comes from [take] when the edit is a step being undone or redone,
     * otherwise from its new_ name.
     */
    private fun place(fs: Fs, order: List<Int>, take: String? = null) {
        order.forEachIndexed { idx, s ->
            val to = "frame_%04d".format(idx + 1)
            when {
                s >= 0 -> move(fs, "src_%04d".format(s + 1), to)
                take == null -> move(fs, "new_%04d".format(-s), to)
                else -> unpark(fs, take, -s, to)
            }
        }
    }

    /** A parked frame's name in [dir]: its place among the frames parked there. */
    fun parked(dir: String, k: Int, ext: String) = at(dir, "%04d.%s".format(k, ext))

    /** The exposure backup's name beside a parked frame. */
    fun parkedOriginal(dir: String, k: Int) = at(dir, "%04d.orig.jpg".format(k))

    /** A kept companion's name beside a parked frame ("0001.dark.jpg"). */
    fun parkedCompanion(dir: String, k: Int, tag: String) = at(dir, "%04d.%s.jpg".format(k, tag))

    /** Parked frame [k] of [dir] back into the film under [toStem]: picture, raw, then backup. */
    private fun unpark(fs: Fs, dir: String, k: Int, toStem: String) {
        for (ext in KINDS) {
            val f = parked(dir, k, ext)
            if (fs.exists(f)) fs.rename(f, "$toStem.$ext")
        }
        for (c in KEPT) {
            val o = parkedCompanion(dir, k, c.tag)
            if (fs.exists(o)) fs.rename(o, at(c.dir, "$toStem.jpg"))
        }
    }

    /**
     * Each frame [hist] takes out, by its old 0-based position, to its place among
     * them counting from 1. Worked out from the plan rather than from what is left on
     * disk, so a sweep killed part way numbers the rest exactly as it numbered the first.
     */
    private fun parkNumbers(order: List<Int>, hist: Hist): Map<Int, Int> {
        val kept = order.toHashSet()
        var k = 0
        return (0 until hist.old).filter { it !in kept }.associateWith { ++k }
    }

    /** The old position a src_ name carries, 0-based. */
    private fun srcPosition(name: String): Int? =
        name.removePrefix("src_").substringBefore('.').toIntOrNull()?.minus(1)

    /**
     * What the order did not name. Removed frames are kept; staging is not. Safe to
     * repeat. Into the trash a frame goes under the names Undo looks for, with its
     * exposure backup; into .removed/ under its old number, as the clipboard already
     * holds the backups of a cut.
     */
    private fun sweep(fs: Fs, removedTo: String, order: List<Int> = emptyList(), hist: Hist? = null) {
        if (hist != null) { park(fs, order, hist); return }
        val trash = removedTo == TRASH
        for (n in fs.list("")) {
            if (n.startsWith("src_")) {
                val to = if (trash) at(TRASH, "frame." + n.substringAfterLast('.'))
                    else at(REMOVED, n.replaceFirst("src_", "frame_"))
                if (!fs.rename(n, to)) fs.delete(n)
            } else if (n.startsWith("new_")) fs.delete(n)
        }
        for (d in DERIVED) for (n in fs.list(d)) {
            val c = kept(d)
            if (trash && c != null && n.startsWith("src_")) {
                if (!fs.rename(at(d, n), at(TRASH, c.trash))) fs.delete(at(d, n))
            } else if (n.startsWith("src_") || n.startsWith("new_")) fs.delete(at(d, n))
        }
    }

    /**
     * What a history step's order did not name goes to its park, numbered by place;
     * staging that is not a frame's goes. Safe to repeat. Nothing here deletes a frame:
     * a src_ name that cannot be parked -- a rename refused, or a name already taken
     * in the park -- stays where it is, which keeps the plan on disk ([settle] waits
     * for the staging to clear) and the next open tries again.
     */
    private fun park(fs: Fs, order: List<Int>, hist: Hist) {
        val number = parkNumbers(order, hist)
        for (n in fs.list("")) {
            if (n.startsWith("src_")) {
                val k = srcPosition(n)?.let { number[it] } ?: continue
                val to = parked(hist.park, k, n.substringAfterLast('.'))
                if (!fs.exists(to)) fs.rename(n, to)
            } else if (n.startsWith("new_")) fs.delete(n)
        }
        for (d in DERIVED) for (n in fs.list(d)) {
            val c = kept(d)
            if (c != null && n.startsWith("src_")) {
                val k = srcPosition(n)?.let { number[it] } ?: continue
                val to = parkedCompanion(hist.park, k, c.tag)
                if (!fs.exists(to)) fs.rename(at(d, n), to)
            } else if (n.startsWith("src_") || n.startsWith("new_")) fs.delete(at(d, n))
        }
    }

    /**
     * After the files: the history, the bookmark, and an undo's trash. Absolute, so
     * safe to repeat. False when the history's head could not be written: the plan
     * then has to stay, as the only record of where the history stands.
     */
    private fun finish(fs: Fs, extras: Extras): Boolean {
        val noted = extras.hist?.let { fs.writeAtomic(History.HEAD, it.head) } ?: true
        when (val m = extras.mark) {
            Bookmark.After.Keep -> {}
            Bookmark.After.Drop -> fs.delete(Bookmark.FILE)
            is Bookmark.After.Set -> fs.writeAtomic(Bookmark.FILE, Bookmark.encode(m.mark))
        }
        if (extras.undo) clearTrash(fs)
        return noted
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
    private data class Extras(
        val removedTo: String, val undo: Boolean, val mark: Bookmark.After, val hist: Hist? = null,
    ) {
        // Lines Clip.decodePlan does not read, so a plan without them is still a plan.
        fun encode(): String = buildString {
            if (removedTo != REMOVED) append("\nremoved=").append(removedTo)
            if (undo) append("\nundo=1")
            hist?.let {
                append("\npark=").append(it.park)
                it.take?.let { t -> append("\ntake=").append(t) }
                append("\nold=").append(it.old)
                append("\nhead=").append(it.head)
            }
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
                var park: String? = null
                var take: String? = null
                var old: Int? = null
                var head: String? = null
                for (l in text.split('\n')) {
                    val t = l.trim()
                    when {
                        t == "removed=$TRASH" -> removedTo = TRASH
                        t == "undo=1" -> undo = true
                        t.startsWith("park=") -> park = t.removePrefix("park=")
                        t.startsWith("take=") -> take = t.removePrefix("take=")
                        t.startsWith("old=") -> old = t.removePrefix("old=").toIntOrNull()
                        t.startsWith("head=") -> head = t.removePrefix("head=")
                        t == "mark=none" -> mark = Bookmark.After.Drop
                        t.startsWith("mark=") -> {
                            val p = t.removePrefix("mark=").split(',').map { it.toIntOrNull() }
                            if (p.size == 3 && p.all { it != null } && p[0]!! >= 1 && p[1]!! >= p[0]!!)
                                mark = Bookmark.After.Set(Bookmark.Mark(p[0]!!, p[1]!!, p[2] == 1))
                        }
                    }
                }
                val hist = if (park != null && old != null && head != null) Hist(park, take, old, head) else null
                return Extras(removedTo, undo, mark, hist)
            }
        }
    }

    /**
     * Put every src_ name back under the number it came from. Derived files first,
     * so a kill part way leaves src_ frames behind and the next open does this again.
     * Never over a name that is already taken: the rename replaces, and what holds
     * that number is a frame too. Except a thumbnail: one made again under the frame_
     * name while the edit ran may show either picture, so it goes and the src_ one,
     * which is of the frame coming back, takes its place.
     */
    private fun rollBack(fs: Fs) {
        for (d in DERIVED + "") for (n in fs.list(d)) {
            when {
                n.startsWith("src_") -> {
                    val to = at(d, n.replaceFirst("src_", "frame_"))
                    if (d == THUMBS && fs.exists(to)) fs.delete(to)
                    if (!fs.exists(to)) fs.rename(at(d, n), to)
                    // Still taken: a thumbnail is not worth holding the film for.
                    else if (d == THUMBS) fs.delete(at(d, n))
                }
                n.startsWith("new_") -> fs.delete(at(d, n))
            }
        }
    }

    /**
     * Whether some src_ name's old number is already filled: frames have been placed
     * in an order nothing on disk can describe, so a rollback would put one picture
     * over another. Before a plan is written that cannot happen; it means the plan
     * was written and then lost (a power cut before its contents reached the card).
     * Thumbnails do not count: one can be made again under its old number while an
     * edit runs, and [rollBack] replaces it rather than keeping it.
     */
    private fun placedPastRecall(fs: Fs): Boolean =
        (DERIVED - THUMBS + "").any { d ->
            fs.list(d).any { n -> n.startsWith("src_") && fs.exists(at(d, n.replaceFirst("src_", "frame_"))) }
        }

    /** Bring an interrupted reorder to one side or the other. Safe to repeat. */
    fun recover(fs: Fs): Recovery {
        val text = fs.read(PLAN)
        if (text == null) {
            if (!staged(fs)) return Recovery.NothingToDo
            if (placedPastRecall(fs)) return Recovery.Held
            rollBack(fs)
            return Recovery.RolledBack
        }
        val plan = Clip.decodePlan(text)
        if (plan == null) {
            // Rolled back only while that is exact. Once frames have been placed, every
            // picture is left where it lies, plan included, and the film is held:
            // a gap and the wrong timing are better than a frame renamed over another.
            if (placedPastRecall(fs)) return Recovery.Held
            rollBack(fs)
            fs.delete(PLAN)
            return Recovery.Unreadable
        }
        val extras = Extras.decode(text)
        place(fs, plan.order, extras.hist?.take)
        if (frames(fs).size != plan.order.size) return Recovery.Held
        sweep(fs, extras.removedTo, plan.order, extras.hist)
        if (!finish(fs, extras)) return Recovery.Held
        return Recovery.Finished(plan)
    }

    /**
     * Called once timing.txt describes the finished order: the plan has done its job.
     * Unless the history's head it carries is not the one on disk: it is written here,
     * again, and only once it has landed does the plan go. Until then the plan is the
     * only record of the step just made. Retried on every timing write rather than
     * left for the next open, because a shot appended in the meantime would make the
     * film longer than the plan and hold it for good.
     */
    fun settle(fs: Fs) {
        if (!fs.exists(PLAN) || staged(fs)) return
        val head = fs.read(PLAN)?.let { Extras.decode(it).hist?.head }
        if (head != null && fs.read(History.HEAD)?.trim() != head.trim() &&
            !fs.writeAtomic(History.HEAD, head)) return
        fs.delete(PLAN)
    }

    /** Whether a plan is on disk that will not decode: a hold that freeing space cannot clear. */
    fun planUnreadable(fs: Fs): Boolean =
        fs.read(PLAN)?.let { Clip.decodePlan(it) == null } ?: false

    /**
     * Whether the film is held in a way only [releaseHold] can end: its plan will not
     * decode, or it is gone altogether while frames have already been placed past
     * recall ([recover] holds both). Freeing space changes neither. Lists the film's
     * folders when there is no plan, so it is not asked on every shot.
     */
    fun releasable(fs: Fs): Boolean =
        if (fs.exists(PLAN)) planUnreadable(fs) else staged(fs) && placedPastRecall(fs)

    /**
     * Let go of a film held by a plan that will not decode, or by one that was lost
     * ([releasable]), at the animator's word: the film becomes the frames as they lie,
     * under the names they have, with the timing timing.txt has. Nothing is deleted and
     * no frame_ name is touched. What the lost edit had not put back -- pictures under
     * src_ and new_ names, in the film and in its companion folders -- is moved under
     * [aside] with the path it had, and so is every history step but a kept cut
     * ([History.setAsideSteps]): none of those steps can be trusted on an order nothing
     * describes, and the step of the lost edit may already hold frames it swept out of
     * the film.
     *
     * In this order because of what a kill leaves at each point. The history goes
     * first, while the staged names still hold the film, so no open can collect a step
     * before it has been moved; then the staged names, after which an open's recovery
     * would roll back nothing and drop the plan itself; then the plan. The staged names
     * go in an order of their own, not the folder's: what keeps the film held is a src_
     * name whose frame_ number is filled ([placedPastRecall]), so those go last. Moved
     * before the new_ names, they would leave an open free to roll back, and a rollback
     * deletes every new_ name -- for an insert, the only copy of its shot -- and files
     * the src_ names left over as frames. Killed before the last of them has gone, the
     * film is still held, and releasing it again carries on.
     *
     * @return true once the plan is gone and nothing is staged
     */
    fun releaseHold(fs: Fs, aside: String): Boolean {
        if (!releasable(fs)) return false
        if (!History.setAsideSteps(fs, aside, frames(fs).size)) return false
        val staged = (DERIVED + "").flatMap { d ->
            fs.list(d).filter { it.startsWith("src_") || it.startsWith("new_") }.map { d to it }
        }
        // Frame_ names do not change while this runs, so each rank is known at the start.
        fun rank(d: String, n: String): Int = when {
            n.startsWith("new_") -> 0
            d != THUMBS && fs.exists(at(d, n.replaceFirst("src_", "frame_"))) -> 2
            else -> 1
        }
        for ((d, n) in staged.sortedBy { (d, n) -> rank(d, n) }) {
            if (!fs.rename(at(d, n), at(aside, at(d, n)))) return false
        }
        if (fs.exists(PLAN)) fs.delete(PLAN)
        return !fs.exists(PLAN) && !staged(fs)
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
            at(TRASH, "pass-dark.jpg") to at(Passes.DARK, "new_0001.jpg"),
            at(TRASH, "pass-bright.jpg") to at(Passes.BRIGHT, "new_0001.jpg"),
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
