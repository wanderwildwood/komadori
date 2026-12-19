package com.wanderwildwood.komadori

/**
 * One history per film: every edit that changes it, so Undo and Redo can walk it.
 *
 * A step is an edit written down whole before it is made: the order it puts the film
 * in (Clip's order encoding), and the holds and per-frame data on both sides of it.
 * That is enough to go either way, because an order has an inverse -- and a frame
 * one side has and the other does not is never thrown away while the step can still
 * be reached: it waits in the step's park, under a number of its own.
 *
 *  - a/ holds what the edit took out (a delete, a cut, the old picture of a reshoot).
 *    It is full while the step is done, and Undo puts those frames back.
 *  - b/ holds what the edit brought in (a shot, a paste, a title card). It is full
 *    while the step is undone, and Redo puts those frames back.
 *
 * Doing, undoing and redoing a step are each one [Reorder] edit, with the park in
 * place of .removed/ and the history's new head written from the plan with the
 * bookmark. So every one of them has Reorder's guarantee -- a kill at any point
 * leaves the film whole, in the old order or the new, with timing.txt and the head
 * in that same order -- and the next open finishes or rolls back exactly as it does
 * for any edit. A shot is the one edit that does not go through a plan: it is filed
 * where it lands and written down afterwards ([recordGrowth]), and a kill in between
 * leaves a film longer than its head says, which [sync] writes down on the next open.
 *
 * On disk, beside the frames:
 *
 *     .history/head        the steps, how many of them are done, and the film's length
 *     .history/s12/step    step 12, written once and never changed
 *     .history/s12/a/      0001.jpg 0001.dng 0001.orig.jpg ... what it took out
 *     .history/s12/b/      ... what it brought in
 *
 * It survives a restart: it is nothing but files, and the head is only ever replaced
 * whole. A step falls off the end after [DEPTH] edits, or sooner when an edit that
 * takes frames out would bring what the steps have parked past [BUDGET_BYTES]: the
 * oldest go first to make room, and the edit's own step is always kept, so the last
 * delete can always be taken back, however large. An edit that parks nothing (a shot,
 * a hold) never pushes anything out but by depth. A new edit clears what could be
 * redone. A step's folder is deleted only once the head no longer names it and no
 * edit is part way ([collect]) -- never while anything could still reach it.
 */
object History {
    const val DIR = ".history"
    const val HEAD = "$DIR/head"

    /** How many edits back Undo can go. */
    const val DEPTH = 50

    /** What the steps may keep parked, in all, before the oldest are let go. */
    const val BUDGET_BYTES = 1L shl 30

    /** What an edit was, for the line that says what Undo or Redo just did. */
    enum class Kind(val shot: Boolean = false) {
        SHOT(true), RESHOOT(true), INSERT(true), ADDED, IMPORT,
        /** An auto-shoot run: many frames, one step. The camera's Undo shot takes the run back. */
        AUTO(true),
        DELETE, CUT, PASTE, MOVE_RANGE, MOVE_FRAME,
        HOLD, ADJUST, CARD_ADD, CARD_EDIT, LABEL, FLICKER, FLICKER_UNDO,
        // Edits to a pick that is not one run (the Frames view): counted, not spanned.
        // Added at the end; a build that predates them refuses the step rather than
        // misread it, as it does any kind it does not know.
        CUT_SET, DELETE_SET, MOVE_SET, HOLD_SET,
        /**
         * Cut back (12-14): the frames after frame N set aside as a kept cut. args: N,
         * the film's length before. Its park is the cut ([cuts]).
         */
        CUT_BACK,
        /**
         * A kept cut brought back: the frames after frame N go aside as a new kept cut,
         * and the cut's frames come in after N, out of its own step's park ([Step.take]).
         * args: N, how many came back, how many went aside.
         */
        CUT_SWAP,
        /** Reverse (12-15): a run turned round in place (args: first, last), or a scattered pick (first, count). */
        REVERSE, REVERSE_SET,
        /** A backwards copy set down after a run (first, last), or after a scattered pick (first, count). */
        REVERSE_COPY, REVERSE_COPY_SET,
        /**
         * Retake (12-15): a marked stretch set aside as a kept take, to be shot again
         * in its place. args: the stretch's first position, its length, the film's length.
         */
        TAKE_OUT,
        /**
         * A kept take swapped in: the stretch now in the film goes aside as a kept
         * take, and the take's frames come in where it was, out of its own step's park
         * ([Step.take]). args: the first position, how many came in, how many went aside.
         */
        TAKE_SWAP,
        /** Scenes (12-18): a scene named, renamed or joined to the one before, at frame N. args: N. */
        SCENE,
        /** Narration (12-18): a line recorded, recorded again or deleted at frame N. args: N. */
        VOICE,
        /**
         * A picture a released hold set aside, put back from Kept cuts (12-19) at frame N.
         * args: N, N. Its own kind only so the line says what was done; it undoes as an
         * added frame does.
         */
        PUT_BACK;

        /** Whether what a done step of this kind took out is a kept cut, not only Undo's. */
        val keepsCut get() = this == CUT_BACK || this == CUT_SWAP || isTake

        /** A kept take, as against a cut back: offered by Takes, not Cuts. */
        val isTake get() = this == TAKE_OUT || this == TAKE_SWAP
    }

    /**
     * An edit and the frame numbers it is described by, 1-based, as the animator saw
     * them when it was made. Which numbers depend on the kind; see [whatArgs].
     */
    data class What(val kind: Kind, val args: List<Int> = emptyList())

    /**
     * The frame, 1-based, an Undo or Redo of [what] shows, so what changed is on
     * screen; null when it names none and Review stays where it is. A flicker match
     * stores how many frames it matched, not where, and read as a frame it sent Review
     * to frame 7 of 200. A retake's two kinds store a 0-based first position.
     */
    fun landing(what: What): Int? {
        val first = what.args.firstOrNull() ?: return null
        return when (what.kind) {
            Kind.FLICKER, Kind.FLICKER_UNDO -> null
            Kind.TAKE_OUT, Kind.TAKE_SWAP -> first + 1
            else -> first
        }
    }

    /**
     * One edit. [order] is the film after it, as positions of the film before it; a
     * negative entry -k is the k-th frame the edit brought in, counting along the film.
     */
    data class Step(
        val what: What,
        val before: Int,
        val order: List<Int>,
        val beforeHolds: List<Int>,
        val beforeMeta: List<FrameMeta>,
        val afterHolds: List<Int>,
        val afterMeta: List<FrameMeta>,
        /**
         * The step whose park this one's brought-in frames come out of while it is done,
         * and go back to when it is undone, instead of its own b/: a kept cut brought
         * back ([Kind.CUT_SWAP]). Null for every other edit.
         */
        val take: Int? = null,
        /** When the edit was made (ms since 1970), for the kept cuts' list; 0 when not said. */
        val at: Long = 0L,
    ) {
        val after get() = order.size
    }

    /**
     * The history as it stands: the steps oldest first, how many of them are done
     * (Undo takes back step [pos] - 1, Redo makes step [pos] again), and how long the
     * film is in that state -- the check that it is still the film the steps describe.
     */
    data class Head(val steps: List<Int>, val pos: Int, val n: Int)

    // ------------------------------------------------------------- orders

    /** The brought-in frames numbered 1, 2, 3 along the film, as Undo will park them. */
    fun canonical(order: List<Int>): List<Int> {
        var k = 0
        return order.map { if (it >= 0) it else -(++k) }
    }

    /**
     * The order that takes the film after [order] back to the film before it, a film
     * of [before] frames. The frames [order] dropped come back as -1, -2, ... in the
     * order they stood, which is the order [Reorder] parked them in.
     */
    fun inverse(order: List<Int>, before: Int): List<Int> {
        val at = IntArray(before) { -1 }
        order.forEachIndexed { p, s -> if (s in 0 until before) at[s] = p }
        var k = 0
        return (0 until before).map { j -> if (at[j] >= 0) at[j] else -(++k) }
    }

    // ------------------------------------------------------------- the files

    fun stepDir(id: Int) = "$DIR/s$id"
    fun stepFile(id: Int) = "${stepDir(id)}/step"
    /** What step [id] took out, parked while it is done. */
    fun outSide(id: Int) = "${stepDir(id)}/a"
    /** What step [id] brought in, parked while it is undone. */
    fun inSide(id: Int) = "${stepDir(id)}/b"

    fun encodeHead(h: Head): String = "${h.steps.joinToString(",")}|${h.pos}|${h.n}"

    /** Refused rather than half-read, as every record here is. */
    fun decodeHead(text: String): Head? {
        val p = text.trim().split('|')
        if (p.size != 3) return null
        val steps = if (p[0].isEmpty()) emptyList()
            else p[0].split(',').map { it.toIntOrNull()?.takeIf { v -> v > 0 } ?: return null }
        val pos = p[1].toIntOrNull() ?: return null
        val n = p[2].toIntOrNull() ?: return null
        if (pos !in 0..steps.size || n < 0 || steps.toSet().size != steps.size) return null
        return Head(steps, pos, n)
    }

    private const val STEP_VERSION = "step1"

    /** Runs of ascending positions as a..b, so a long film's order stays short. */
    private fun encodeOrder(order: List<Int>): String {
        val out = mutableListOf<String>()
        var i = 0
        while (i < order.size) {
            val s = order[i]
            var j = i
            if (s >= 0) while (j + 1 < order.size && order[j + 1] == order[j] + 1) j++
            out += if (j > i) "$s..${order[j]}" else "$s"
            i = j + 1
        }
        return out.joinToString(",")
    }

    private fun decodeOrder(text: String): List<Int>? {
        if (text.isEmpty()) return emptyList()
        val out = mutableListOf<Int>()
        for (part in text.split(',')) {
            if (part.contains("..")) {
                val a = part.substringBefore("..").toIntOrNull() ?: return null
                val b = part.substringAfter("..").toIntOrNull() ?: return null
                if (a < 0 || b < a) return null
                for (v in a..b) out += v
            } else out += part.toIntOrNull() ?: return null
        }
        return out
    }

    /** Repeated holds as value*count. */
    private fun encodeHolds(h: List<Int>): String {
        val out = mutableListOf<String>()
        var i = 0
        while (i < h.size) {
            var j = i
            while (j + 1 < h.size && h[j + 1] == h[i]) j++
            out += if (j > i) "${h[i]}*${j - i + 1}" else "${h[i]}"
            i = j + 1
        }
        return out.joinToString(",")
    }

    private fun decodeHolds(text: String): List<Int>? {
        if (text.isEmpty()) return emptyList()
        val out = mutableListOf<Int>()
        for (part in text.split(',')) {
            val v = part.substringBefore('*').toIntOrNull() ?: return null
            val k = if (part.contains('*')) part.substringAfter('*').toIntOrNull() ?: return null else 1
            if (v < 1 || k < 1) return null
            repeat(k) { out += v }
        }
        return out
    }

    fun encodeStep(s: Step): String = buildString {
        append(STEP_VERSION).append('\n')
        append("what=").append(s.what.kind.name)
        for (a in s.what.args) append(' ').append(a)
        append('\n')
        append("before=").append(s.before).append('\n')
        append("order=").append(encodeOrder(s.order)).append('\n')
        append("bh=").append(encodeHolds(s.beforeHolds)).append('\n')
        append("ah=").append(encodeHolds(s.afterHolds)).append('\n')
        s.take?.let { append("take=").append(it).append('\n') }
        if (s.at > 0L) append("at=").append(s.at).append('\n')
        for (l in FrameData.encodeLines(s.beforeMeta)) append("b ").append(l).append('\n')
        for (l in FrameData.encodeLines(s.afterMeta)) append("a ").append(l).append('\n')
        append("end\n")
    }

    /**
     * A step back, or null when it cannot be trusted in every part: a step acted on is
     * an order handed to Reorder, and a wrong one moves photographs. The order must be
     * one a real edit makes -- every kept position once, the brought-in frames counted
     * along the film -- and the holds must be as long as the films they describe.
     */
    fun decodeStep(text: String): Step? {
        val lines = text.split('\n')
        if (lines.firstOrNull()?.trim() != STEP_VERSION) return null
        if (lines.none { it.trim() == "end" }) return null
        var what: What? = null
        var before: Int? = null
        var order: List<Int>? = null
        var bh: List<Int>? = null
        var ah: List<Int>? = null
        var take: Int? = null
        var at = 0L
        val bm = mutableListOf<String>()
        val am = mutableListOf<String>()
        for (l in lines.drop(1)) {
            val t = l.trim()
            when {
                t.startsWith("what=") -> {
                    val p = t.removePrefix("what=").split(' ')
                    val kind = Kind.entries.firstOrNull { it.name == p[0] } ?: return null
                    what = What(kind, p.drop(1).map { it.toIntOrNull() ?: return null })
                }
                t.startsWith("before=") -> before = t.removePrefix("before=").toIntOrNull()
                t.startsWith("order=") -> order = decodeOrder(t.removePrefix("order=")) ?: return null
                t.startsWith("bh=") -> bh = decodeHolds(t.removePrefix("bh=")) ?: return null
                t.startsWith("ah=") -> ah = decodeHolds(t.removePrefix("ah=")) ?: return null
                t.startsWith("take=") -> take = t.removePrefix("take=").toIntOrNull()?.takeIf { it > 0 } ?: return null
                t.startsWith("at=") -> at = t.removePrefix("at=").toLongOrNull()?.coerceAtLeast(0L) ?: return null
                t.startsWith("b ") -> bm += t.removePrefix("b ")
                t.startsWith("a ") -> am += t.removePrefix("a ")
            }
        }
        if (what == null || before == null || order == null || bh == null || ah == null) return null
        if (before < 0 || bh.size != before || ah.size != order.size) return null
        val kept = order.filter { it >= 0 }
        if (kept.any { it >= before } || kept.toSet().size != kept.size) return null
        if (canonical(order) != order) return null
        return Step(what, before, order, bh, FrameData.decodeLines(bm, before),
            ah, FrameData.decodeLines(am, order.size), take, at)
    }

    fun readHead(fs: Reorder.Fs): Head? = fs.read(HEAD)?.let { decodeHead(it) }

    fun readStep(fs: Reorder.Fs, id: Int): Step? = fs.read(stepFile(id))?.let { decodeStep(it) }

    /**
     * Step [id]'s take= alone, read without decoding the rest. [collect] runs after
     * every shot and asks this of every step the head names, up to [DEPTH]; decoding
     * each whole step expanded its order and holds to the film's length, fifty times
     * a shot. Unlike [readStep] it trusts a step it could not decode in full: here
     * that only keeps a cut that might otherwise be cleared, and keeping too much
     * costs space where clearing too much costs frames.
     */
    fun stepTake(fs: Reorder.Fs, id: Int): Int? = fs.read(stepFile(id))?.let { takeOf(it) }

    /** The take= line of a step's text, or null when it has none. */
    fun takeOf(text: String): Int? = text.lineSequence().map { it.trim() }
        .firstOrNull { it.startsWith("take=") }?.removePrefix("take=")?.toIntOrNull()?.takeIf { it > 0 }

    /**
     * Every narration line number a step on disk names, done or undone, kept cuts and
     * takes included; null when any step cannot be read, so nothing is judged unnamed
     * on a history only partly seen.
     */
    fun voicesNamed(fs: Reorder.Fs): Set<Int>? {
        val out = HashSet<Int>()
        for (id in fs.list(DIR).mapNotNull { stepId(it) }) {
            val s = readStep(fs, id) ?: return null
            for (m in s.beforeMeta) if (m.voice > 0) out += m.voice
            for (m in s.afterMeta) if (m.voice > 0) out += m.voice
        }
        return out
    }

    /** Higher than any step there is or has been named, so a folder is never reused. */
    private fun nextId(fs: Reorder.Fs, head: Head?): Int {
        val onDisk = fs.list(DIR).mapNotNull { stepId(it) }
        return ((head?.steps ?: emptyList()) + onDisk).maxOrNull()?.plus(1) ?: 1
    }

    private fun stepId(name: String): Int? =
        if (name.startsWith("s")) name.drop(1).toIntOrNull()?.takeIf { it > 0 } else null

    /** Every file under [path], and the folders themselves; nothing outside it. */
    private fun deleteTree(fs: Reorder.Fs, path: String) {
        for (n in fs.list(path)) deleteTree(fs, "$path/$n")
        fs.delete(path)
    }

    private fun bytesUnder(fs: Reorder.Fs, path: String): Long {
        val children = fs.list(path)
        if (children.isEmpty()) return fs.size(path)
        return children.sumOf { bytesUnder(fs, "$path/$it") }
    }

    /** What step [id] keeps parked. */
    private fun parkedBytes(fs: Reorder.Fs, id: Int): Long =
        // A kept cut is kept whether Undo can reach it or not: letting its step go frees nothing.
        (if (readStep(fs, id)?.what?.kind?.keepsCut == true) 0L else bytesUnder(fs, outSide(id))) +
            bytesUnder(fs, inSide(id))

    /**
     * The done steps to keep under a new one: at most [DEPTH] - 1 of them, and when the
     * new step is about to park [extra] bytes, only as many as fit the budget beside
     * them. Oldest first to go. Only done steps are ever let go, and only from the
     * start, so every step left can still be undone back to the first of them.
     */
    private fun trim(fs: Reorder.Fs, done: List<Int>, extra: Long): List<Int> {
        var keep = done.takeLast(DEPTH - 1)
        if (extra <= 0L) return keep
        var bytes = extra + keep.sumOf { parkedBytes(fs, it) }
        while (keep.isNotEmpty() && bytes > BUDGET_BYTES) {
            bytes -= parkedBytes(fs, keep[0])
            keep = keep.drop(1)
        }
        return keep
    }

    private fun fitHolds(h: List<Int>, n: Int) = List(n) { h.getOrElse(it) { 1 }.coerceAtLeast(1) }
    private fun fitMeta(m: List<FrameMeta>, n: Int) = List(n) { m.getOrElse(it) { FrameMeta.NONE } }

    /** Whether an edit is part way, so nothing about the history may be decided now. */
    private fun busy(fs: Reorder.Fs) = fs.exists(Reorder.PLAN) || Reorder.staged(fs)

    /**
     * Finish an edit still part way -- one whose timing or history could not be
     * written when it was made -- the way the next open would, before anything new
     * is built on top of it. A new plan written over a pending one would lose the
     * head that one carries, and with it the step whose frames it parked.
     *
     * ⚠ Only before the next edit has staged anything. Finishing a plan places its
     * new_ names, and a picture staged for the next edit under one of those names
     * would be put over a frame of the film. So the app calls this first, and
     * [edit], which is handed staging already in place, only refuses.
     *
     * @return true when nothing is pending any more
     */
    fun settlePending(fs: Reorder.Fs, commit: (List<Int>, List<FrameMeta>) -> Boolean): Boolean {
        if (!fs.exists(Reorder.PLAN)) return true
        val r = Reorder.recover(fs)
        if (r is Reorder.Recovery.Finished && commit(r.plan.holds, r.plan.meta)) Reorder.settle(fs)
        return !fs.exists(Reorder.PLAN)
    }

    // ------------------------------------------------------------- the edits

    /**
     * Make an edit, as a new step: [order] over the film as it is ([Clip]'s encoding;
     * frames it brings in are already under new_ names), with the holds and per-frame
     * data on both sides. What could be redone is let go; so are the oldest steps past
     * the depth or the budget, once the edit has landed.
     *
     * The step is written before the plan. Killed before the plan, it is a folder no
     * head names, and [collect] clears it; after, Reorder finishes the edit and writes
     * the head that names it.
     */
    fun edit(
        fs: Reorder.Fs,
        what: What,
        order: List<Int>,
        beforeHolds: List<Int>,
        beforeMeta: List<FrameMeta>,
        afterHolds: List<Int>,
        afterMeta: List<FrameMeta>,
        commit: (List<Int>, List<FrameMeta>) -> Boolean,
        /** A kept cut's step: the brought-in frames come out of its park, not from new_ names. */
        take: Int? = null,
        at: Long = 0L,
    ): Reorder.Outcome {
        // Touches nothing: what is staged for this edit stays for the caller.
        if (fs.exists(Reorder.PLAN))
            return Reorder.Outcome.Failed("an earlier edit is still on hold", Reorder.Recovery.Held)
        val existing = Reorder.frames(fs)
        val n = existing.size
        // A history that does not describe this film is not built on: the steps in it
        // would act on frames they never saw. It is let go with this edit.
        val head = readHead(fs)?.takeIf { it.n == n }
        // A cut brought back must be one, whole, before anything is written.
        if (take != null && cuts(fs).firstOrNull { it.id == take }?.count != order.count { it < 0 })
            return Reorder.Outcome.Failed("the kept cut is not all there", Reorder.Recovery.NothingToDo)
        val id = nextId(fs, head)
        val ah = fitHolds(afterHolds, order.size)
        val am = fitMeta(afterMeta, order.size)
        val step = Step(what, n, canonical(order), fitHolds(beforeHolds, n), fitMeta(beforeMeta, n), ah, am, take, at)
        if (!fs.writeAtomic(stepFile(id), encodeStep(step))) {
            collect(fs)
            return Reorder.Outcome.Failed("could not write the film's history", Reorder.Recovery.NothingToDo)
        }
        val named = order.toHashSet()
        val gone = existing.indices.filter { it !in named }
        val extra = gone.sumOf { p ->
            val stem = existing[p].removeSuffix(".jpg")
            fs.size("$stem.jpg") + fs.size("$stem.dng") +
                Reorder.keptCompanions.sumOf { (d, _, _) -> fs.size("$d/$stem.jpg") }
        }
        val kept = trim(fs, head?.let { it.steps.take(it.pos) } ?: emptyList(), extra)
        val next = Head(kept + id, kept.size + 1, order.size)
        val out = Reorder.apply(fs, order, ah, am,
            hist = Reorder.Hist(outSide(id), take?.let { outSide(it) }, n, encodeHead(next)), commit = commit)
        if (out == Reorder.Outcome.Done || out is Reorder.Outcome.Failed) collect(fs)
        return out
    }

    /** Where step [id]'s brought-in frames wait while it is undone: its own b/, or a kept cut's park. */
    private fun bringSide(step: Step, id: Int) = step.take?.let { outSide(it) } ?: inSide(id)

    /** What [undo] or [redo] came to. */
    sealed class Walk {
        /** Nothing on that side of the history. */
        object Nothing : Walk()
        /** The history no longer describes the film, or a parked frame is missing: nothing was touched. */
        object Stale : Walk()
        /** The step was walked through Reorder; [outcome] says how it went. */
        data class Moved(val what: What, val outcome: Reorder.Outcome) : Walk()
    }

    /** Take back the last done step. */
    fun undo(fs: Reorder.Fs, commit: (List<Int>, List<FrameMeta>) -> Boolean): Walk {
        if (!settlePending(fs, commit)) return Walk.Stale
        val head = readHead(fs) ?: return Walk.Nothing
        if (head.pos == 0) return Walk.Nothing
        val id = head.steps[head.pos - 1]
        val step = readStep(fs, id) ?: return Walk.Stale
        val n = Reorder.frames(fs).size
        if (busy(fs) || n != head.n || n != step.after) return Walk.Stale
        val back = inverse(step.order, step.before)
        if (!parkHolds(fs, outSide(id), back.count { it < 0 })) return Walk.Stale
        // A cut brought back goes back to its own park, which must be empty to take it.
        if (step.take != null && fs.exists(Reorder.parked(outSide(step.take), 1, "jpg"))) return Walk.Stale
        val next = Head(head.steps, head.pos - 1, step.before)
        val out = Reorder.apply(fs, back, step.beforeHolds, step.beforeMeta,
            hist = Reorder.Hist(bringSide(step, id), outSide(id), n, encodeHead(next)), commit = commit)
        return Walk.Moved(step.what, out)
    }

    /** Make the next undone step again. */
    fun redo(fs: Reorder.Fs, commit: (List<Int>, List<FrameMeta>) -> Boolean): Walk {
        if (!settlePending(fs, commit)) return Walk.Stale
        val head = readHead(fs) ?: return Walk.Nothing
        if (head.pos >= head.steps.size) return Walk.Nothing
        val id = head.steps[head.pos]
        val step = readStep(fs, id) ?: return Walk.Stale
        val n = Reorder.frames(fs).size
        if (busy(fs) || n != head.n || n != step.before) return Walk.Stale
        if (!parkHolds(fs, bringSide(step, id), step.order.count { it < 0 })) return Walk.Stale
        val next = Head(head.steps, head.pos + 1, step.after)
        val out = Reorder.apply(fs, step.order, step.afterHolds, step.afterMeta,
            hist = Reorder.Hist(outSide(id), bringSide(step, id), n, encodeHead(next)), commit = commit)
        return Walk.Moved(step.what, out)
    }

    /** Every one of [count] parked frames has its picture: checked before anything moves. */
    private fun parkHolds(fs: Reorder.Fs, dir: String, count: Int): Boolean =
        (1..count).all { fs.exists(Reorder.parked(dir, it, "jpg")) }

    /**
     * Write down frames that were added at the end without a plan -- a shot, an
     * import -- once they are on disk. [holds] and [meta] are the film's now; the
     * frames before the new ones are taken to be as they were, which is all an append
     * changes.
     *
     * How many were added is the head's to say when it can: a film one shot longer
     * than its head after a kill between an earlier shot and its record is two shots
     * longer now, and both are written down. [added] is used when there is no head yet
     * (the film's first edit since this was built) or the head is not about this film.
     *
     * @return false when nothing was written down
     */
    fun recordGrowth(fs: Reorder.Fs, kind: Kind, holds: List<Int>, meta: List<FrameMeta>, added: Int? = null): Boolean {
        if (busy(fs)) return false
        val n = Reorder.frames(fs).size
        val head = readHead(fs)
        val from = when {
            // Nothing grew: there is nothing to write down, and nothing to let go.
            head != null && head.n == n -> return false
            head != null && head.n < n -> head.n
            added != null && added in 1..n -> n - added
            else -> return false
        }
        val base = if (head != null && head.n == from) head.steps.take(head.pos) else emptyList()
        val id = nextId(fs, head)
        val order = (0 until from).toList() + (1..n - from).map { -it }
        val h = fitHolds(holds, n)
        val m = fitMeta(meta, n)
        val step = Step(What(kind, listOf(from + 1, n)), from, order, h.take(from), m.take(from), h, m)
        if (!fs.writeAtomic(stepFile(id), encodeStep(step))) return false
        val kept = trim(fs, base, 0L)
        val ok = fs.writeAtomic(HEAD, encodeHead(Head(kept + id, kept.size + 1, n)))
        // Not busy: that was asked above, and writing a step and a head stages nothing.
        // Asked again, it listed the film and its four companion folders a second time
        // on every shot.
        collectIdle(fs)
        return ok
    }

    /** What [sync] found when a film was opened. */
    enum class Sync { NOTHING, RECORDED, RESET, HELD, ADOPTED }

    /**
     * Bring the history into line with the film as it was opened, after Reorder's
     * recovery and the timing load. A film longer than its head is one whose last
     * shots landed and were not written down (a kill between the two): they are, now.
     * A film shorter than its head was changed by something that kept no history --
     * an older build, a hand in the folder -- and no step can be trusted on it, so the
     * history starts again from here. Then what no head names is cleared.
     */
    fun sync(fs: Reorder.Fs, holds: List<Int>, meta: List<FrameMeta>): Sync {
        if (busy(fs)) return Sync.HELD
        val head = readHead(fs)
        val n = Reorder.frames(fs).size
        val result = when {
            head == null || head.n == n -> Sync.NOTHING
            head.n < n -> if (recordGrowth(fs, Kind.ADDED, holds, meta)) Sync.RECORDED else Sync.NOTHING
            else -> { fs.writeAtomic(HEAD, encodeHead(Head(emptyList(), 0, n))); Sync.RESET }
        }
        collect(fs)
        if (adoptTrash(fs, holds, meta)) return Sync.ADOPTED
        return result
    }

    // ------------------------------------------------- an older build's trash

    /** The names an older build's single delete left in .trash/; see [Reorder.prepareDelete]. */
    private const val TRASH_FRAME = "${Reorder.TRASH}/frame.jpg"
    private val TRASH_FILES = (listOf("hold", "meta", "index", "frame.dng") +
        Reorder.keptCompanions.map { it.third })
        .map { "${Reorder.TRASH}/$it" } + TRASH_FRAME

    /** Marks a step made from an older build's trash, so the trash is never taken in twice. */
    private fun fromTrash(id: Int) = "${stepDir(id)}/from-trash"

    /**
     * Take a frame an older build deleted into the history, so Undo still brings it
     * back. Before the history, a delete went to .trash/ (the frame, its raw and
     * exposure backup, its position, hold and per-frame data), and "Undo delete" put
     * it back where it had been, or at the end of a film grown shorter since
     * ([Projects.undoSlot]). It becomes a done step, a delete of that frame at that
     * place: its picture, raw and backup are COPIED into the step's park, the head
     * that names it is written, and only then is the trash emptied, the picture last.
     *
     * The OLDEST step, not the newest: that delete was made before anything this
     * history holds, and the steps after it describe films without that frame. Put on
     * top, undoing it would leave every older step describing the wrong film. At the
     * bottom it describes the film the oldest step started from, which is the current
     * film when there is no history yet -- the usual case, the first open after the
     * update. What could be redone stays as it was.
     *
     * Killed before the head, the step is a folder no head names ([collect] clears
     * it) and the trash still holds the frame, so the next open does it again. Killed
     * after, the head names a step marked [fromTrash] and the next open only empties
     * the trash. A copy that fails (a full card) leaves the trash as it was.
     *
     * A history already [DEPTH] steps deep, or whose oldest step cannot be read, is
     * left alone, and so is the trash: the frame stays on disk rather than going into
     * a step that would fall straight off the end.
     *
     * @return true when a frame was taken in
     */
    fun adoptTrash(fs: Reorder.Fs, holds: List<Int>, meta: List<FrameMeta>): Boolean {
        if (busy(fs) || !fs.exists(TRASH_FRAME)) return false
        val text = fs.read(HEAD)
        if (text != null && decodeHead(text) == null) return false
        val head = text?.let { decodeHead(it) }
        if (head != null && head.steps.any { fs.exists(fromTrash(it)) }) {
            clearTrash(fs)
            return false
        }
        val n = Reorder.frames(fs).size
        // The film the step leaves: the one the oldest step starts from, or this one.
        val under = head?.takeIf { it.n == n && it.steps.isNotEmpty() }
        if (under != null && under.steps.size >= DEPTH) return false
        val oldest = under?.let { readStep(fs, it.steps[0]) ?: return false }
        val n0 = oldest?.before ?: n
        val ah = oldest?.beforeHolds ?: fitHolds(holds, n)
        val am = oldest?.beforeMeta ?: fitMeta(meta, n)
        val slot = fs.read("${Reorder.TRASH}/index")?.trim()?.toIntOrNull()
            ?.let { Projects.undoSlot(it, n0) } ?: n0
        val hold = fs.read("${Reorder.TRASH}/hold")?.trim()?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val m = fs.read("${Reorder.TRASH}/meta")?.let { FrameData.decode(it)?.second } ?: FrameMeta.NONE
        val bh = ah.toMutableList().also { it.add(slot, hold) }
        val bm = am.toMutableList().also { it.add(slot, m) }
        val step = Step(What(Kind.DELETE, listOf(slot + 1)), n0 + 1,
            Clip.orderAfterDelete(n0 + 1, slot, slot), bh, bm, ah, am)
        val id = nextId(fs, head)
        val park = outSide(id)
        val copies = listOf(
            TRASH_FRAME to Reorder.parked(park, 1, "jpg"),
            "${Reorder.TRASH}/frame.dng" to Reorder.parked(park, 1, "dng"),
        ) + Reorder.keptCompanions.map { (_, tag, trash) ->
            "${Reorder.TRASH}/$trash" to Reorder.parkedCompanion(park, 1, tag)
        }
        val written = fs.writeAtomic(stepFile(id), encodeStep(step)) &&
            fs.writeAtomic(fromTrash(id), "") &&
            copies.all { (from, to) -> !fs.exists(from) || fs.copy(from, to) }
        if (!written) {
            deleteTree(fs, stepDir(id))
            return false
        }
        val next = if (under == null) Head(listOf(id), 1, n)
            else Head(listOf(id) + under.steps, under.pos + 1, n)
        if (!fs.writeAtomic(HEAD, encodeHead(next))) {
            deleteTree(fs, stepDir(id))
            return false
        }
        clearTrash(fs)
        collect(fs)
        return true
    }

    /** The picture last: while it is there, the trash is still a frame to be taken in. */
    private fun clearTrash(fs: Reorder.Fs) {
        for (f in TRASH_FILES) if (fs.exists(f)) fs.delete(f)
    }

    /**
     * For a hold being released ([Reorder.releaseHold]): the history starts again from
     * the film as it lies, [n] frames, and every step folder but a kept cut's is moved
     * under [aside] with the path it had, rather than left for [collect] to delete once
     * the head no longer names it. The head is written first: while the film is held,
     * nothing collects, so a kill part way leaves every step either in place or aside.
     *
     * @return false if the head or a move could not be written
     */
    fun setAsideSteps(fs: Reorder.Fs, aside: String, n: Int): Boolean {
        if (!fs.writeAtomic(HEAD, encodeHead(Head(emptyList(), 0, n)))) return false
        val cuts = cutIds(fs)
        for (name in fs.list(DIR)) {
            val id = stepId(name) ?: continue
            if (id in cuts) continue
            if (!moveTree(fs, "$DIR/$name", "$aside/$DIR/$name")) return false
        }
        return true
    }

    /**
     * Every file under [from] to the same place under [to]. The folders it leaves are
     * empty; an empty one moves whole, which a later [collect] would have cleared anyway.
     */
    private fun moveTree(fs: Reorder.Fs, from: String, to: String): Boolean {
        val kids = fs.list(from)
        if (kids.isEmpty()) return fs.rename(from, to)
        return kids.all { moveTree(fs, "$from/$it", "$to/$it") }
    }

    /**
     * Delete every step folder the head does not name -- what fell off the end, what
     * a new edit cleared from the redo side, a step killed before its plan. Never while
     * an edit is part way: its plan may be about to write the head that names one.
     */
    fun collect(fs: Reorder.Fs) {
        if (busy(fs)) return
        collectIdle(fs)
    }

    /** [collect], for a caller that has just found the film not [busy]. */
    private fun collectIdle(fs: Reorder.Fs) {
        // A head that is there and cannot be read names nothing anyone can trust --
        // and clearing on it would clear everything. Touch nothing.
        val text = fs.read(HEAD)
        if (text != null && decodeHead(text) == null) return
        val named = text?.let { decodeHead(it) }?.steps ?: emptyList()
        // A cut's step is kept while it holds the cut, and while a step the history can
        // reach would put a cut back into it (an undo of bringing it back): its own
        // record is what makes the frames that land there a cut again.
        val keep = named.toSet() + cutIds(fs) + named.mapNotNull { stepTake(fs, it) }
        for (name in fs.list(DIR)) {
            val id = stepId(name) ?: continue
            if (id !in keep) deleteTree(fs, "$DIR/$name")
        }
    }

    // ------------------------------------------------------------- kept cuts

    /**
     * A kept cut: frames set aside by Cut back, or by bringing an earlier cut back, and
     * kept beside the film until it is brought back or dropped. It is the park of the
     * step that set it aside, so Undo and Redo move it with everything else: undo the
     * cut back and its frames are back in the film and the cut is gone from the list;
     * redo it and the cut is back. It outlives the step's place in the history -- a cut
     * whose step has fallen off the end is still kept ([collect] spares it) -- and only
     * a drop lets it go.
     *
     * @param after the frame it was cut after (1-based count of frames kept before it)
     * @param holds the cut frames' holds, and [meta] their data, in film order
     */
    data class Cut(
        val id: Int, val after: Int, val holds: List<Int>, val meta: List<FrameMeta>, val at: Long,
        val kind: Kind = Kind.CUT_BACK,
    ) {
        val count get() = holds.size
        /** A kept take (Takes), not a cut back (Cuts). */
        val isTake get() = kind.isTake
    }

    /** The ids of the steps whose park is a kept cut with its frames in it. */
    fun cutIds(fs: Reorder.Fs): Set<Int> = fs.list(DIR).mapNotNull { stepId(it) }.filter { id ->
        fs.exists(Reorder.parked(outSide(id), 1, "jpg")) && readStep(fs, id)?.what?.kind?.keepsCut == true
    }.toSet()

    /** The kept cuts, newest first. A cut missing a frame is not offered: it could not come back whole. */
    fun cuts(fs: Reorder.Fs): List<Cut> = cutIds(fs).sortedDescending().mapNotNull { id ->
        val s = readStep(fs, id) ?: return@mapNotNull null
        val named = s.order.toHashSet()
        val out = (0 until s.before).filter { it !in named }
        if (out.isEmpty() || !parkHolds(fs, outSide(id), out.size)) return@mapNotNull null
        Cut(id, s.what.args.firstOrNull() ?: (s.order.size), out.map { s.beforeHolds[it] },
            out.map { s.beforeMeta[it] }, s.at, s.what.kind)
    }

    /**
     * Before a kept cut is dropped: the history no longer reaches back to it or past
     * it, since Undo past the cut would need the frames the drop takes away. Nothing
     * else changes. True when the history no longer reaches it (it may never have).
     */
    fun forgetUpTo(fs: Reorder.Fs, id: Int): Boolean {
        if (busy(fs)) return false
        val text = fs.read(HEAD) ?: return true
        val head = decodeHead(text) ?: return false
        // A step on the redo side that would bring this cut back could not, once it is gone.
        var h = if (head.steps.drop(head.pos).any { readStep(fs, it)?.take == id })
            Head(head.steps.take(head.pos), head.pos, head.n) else head
        val i = h.steps.indexOf(id)
        // A cut is only listed while its step is done; an undone one has nothing parked.
        if (i >= h.pos) return false
        if (i >= 0) h = Head(h.steps.drop(i + 1), h.pos - i - 1, h.n)
        return h == head || fs.writeAtomic(HEAD, encodeHead(h))
    }

    /** What Undo and Redo would do now, for the buttons and the camera's Undo shot. */
    data class State(val undo: What?, val redo: What?)

    fun state(fs: Reorder.Fs): State {
        val head = readHead(fs) ?: return State(null, null)
        val n = Reorder.frames(fs).size
        if (n != head.n) return State(null, null)
        val u = if (head.pos > 0) readStep(fs, head.steps[head.pos - 1])?.what else null
        val r = if (head.pos < head.steps.size) readStep(fs, head.steps[head.pos])?.what else null
        return State(u, r)
    }
}
