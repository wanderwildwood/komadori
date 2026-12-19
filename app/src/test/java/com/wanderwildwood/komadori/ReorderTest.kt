package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Every reorder killed at every step, then recovered the way the next open does it,
 * and checked against the invariant stated on [Reorder]: frames and timing in the
 * same order -- all old or all new -- with each frame's raw, thumbnail and exposure
 * backup under its number, and nothing lost.
 */
class ReorderTest {

    private class Killed : RuntimeException()

    /** A directory in memory. Every change is one step a kill can land before. */
    private class MemFs(val files: MutableMap<String, String>) : Reorder.Fs {
        var killAt = Int.MAX_VALUE
        var steps = 0

        private fun step() {
            if (steps >= killAt) throw Killed()
            steps++
        }

        override fun list(sub: String): List<String> {
            val prefix = if (sub.isEmpty()) "" else "$sub/"
            return files.keys.filter { it.startsWith(prefix) && !it.removePrefix(prefix).contains('/') }
                .map { it.removePrefix(prefix) }
        }
        override fun exists(path: String) = path in files
        override fun rename(from: String, to: String): Boolean {
            step()
            val v = files.remove(from) ?: return false
            files[to] = v
            return true
        }
        override fun delete(path: String) { step(); files.remove(path) }
        override fun writeAtomic(path: String, text: String): Boolean { step(); files[path] = text; return true }
        override fun read(path: String) = files[path]
        override fun copy(from: String, to: String): Boolean {
            step()
            files[to] = files[from] ?: return false
            return true
        }
    }

    // A picture is a name: "P3" is the film's third frame as it was shot, "N1" a
    // frame coming in from outside. Every file it owns says whose it is.
    private fun holdOf(p: String) = 10 + p.drop(1).toInt() + (if (p.startsWith("N")) 80 else 0)

    private fun timing(pics: List<String>) =
        pics.joinToString(",") { "$it:${holdOf(it)}" }

    private fun film(n: Int, incoming: Int = 0): MutableMap<String, String> {
        val m = mutableMapOf<String, String>()
        fun add(stem: String, p: String, k: Int) {
            m["$stem.jpg"] = "jpg:$p"
            if (k % 2 == 1) m["$stem.dng"] = "dng:$p"
            m[".thumbs/${stem.removePrefix("")}.jpg"] = "thumb:$p"
            if (k % 3 == 0) m[".originals/$stem.jpg"] = "orig:$p"
        }
        for (k in 1..n) add("frame_%04d".format(k), "P$k", k)
        for (k in 1..incoming) {
            m["new_%04d.jpg".format(k)] = "jpg:N$k"
            m["new_%04d.dng".format(k)] = "dng:N$k"
        }
        m["timing"] = timing((1..n).map { "P$it" })
        m[".removed/frame_0099.jpg"] = "jpg:OLDCUT"
        m.putAll(BYSTANDERS)
        return m
    }

    /**
     * What else lives in a film's folder, none of it a reorder's business -- the
     * removed soundtrack is set aside in .trash itself, beside a deleted frame.
     */
    private val BYSTANDERS = mapOf(
        DopePlan.FILE to "beats 1,2", ReferenceStill.FILE to "ref", ReferenceStill.STRENGTH_FILE to "0.4",
        "soundtrack.m4a" to "song", Soundtrack.PEAKS to "peaks", ".trash/soundtrack.wav" to "old song",
        ".pending.jpg" to "landing",
    )

    private fun commitTo(fs: MemFs) = { holds: List<Int>, meta: List<FrameMeta> ->
        fs.writeAtomic("timing", meta.zip(holds).joinToString(",") { (m, h) -> "${m.label}:$h" })
    }

    /** What a reopen does: recover, write the plan's timing if it finished, settle. */
    private fun reopen(fs: MemFs) {
        when (val r = Reorder.recover(fs)) {
            is Reorder.Recovery.Finished -> {
                commitTo(fs)(r.plan.holds, r.plan.meta)
                Reorder.settle(fs)
            }
            Reorder.Recovery.Held -> fail("recovery held a film it should have finished")
            else -> {}
        }
    }

    private fun picturesAt(files: Map<String, String>): List<String> =
        files.keys.filter { it.startsWith("frame_") && it.endsWith(".jpg") }
            .sortedBy { Projects.frameIndex(it) }
            .map { files.getValue(it).removePrefix("jpg:") }

    private fun checkInvariant(
        what: String, files: Map<String, String>, n: Int, incoming: Int, old: List<String>, new: List<String>,
    ) {
        val pics = picturesAt(files)
        assertTrue("$what: pictures $pics are neither the old $old nor the new $new",
            pics == old || pics == new)
        // Contiguous, so nothing is hiding behind a gap.
        pics.indices.forEach { i ->
            assertTrue("$what: no frame_${i + 1}", Reorder.frameName(i + 1) in files)
        }
        assertEquals("$what: timing is in a different order from the pictures",
            timing(pics), files["timing"])
        pics.forEachIndexed { i, p ->
            val stem = "frame_%04d".format(i + 1)
            val k = p.drop(1).toInt()
            files["$stem.dng"]?.let { assertEquals("$what: raw of $stem", "dng:$p", it) }
            if (p.startsWith("P") && k % 2 == 1 || p.startsWith("N"))
                assertEquals("$what: $stem lost its raw", "dng:$p", files["$stem.dng"])
            files[".thumbs/$stem.jpg"]?.let { assertEquals("$what: thumbnail of $stem", "thumb:$p", it) }
            files[".originals/$stem.jpg"]?.let { assertEquals("$what: backup of $stem", "orig:$p", it) }
            if (p.startsWith("P") && k % 3 == 0)
                assertEquals("$what: $stem lost its backup", "orig:$p", files[".originals/$stem.jpg"])
        }
        // Nothing lost: every shot picture is in the film or kept aside.
        val kept = files.values.filter { it.startsWith("jpg:") }.map { it.removePrefix("jpg:") }.toSet()
        for (k in 1..n) assertTrue("$what: P$k is gone", "P$k" in kept)
        val staging = files.keys.filter {
            it.substringAfterLast('/').let { n -> n.startsWith("src_") || n.startsWith("new_") }
        }
        assertTrue("$what: staging left behind: $staging", staging.isEmpty())
        assertTrue("$what: plan left behind", Reorder.PLAN !in files)
        if (pics == old) assertTrue("$what: the last cut's frames were thrown away by an edit that did not happen",
            ".removed/frame_0099.jpg" in files)
        for ((k, v) in BYSTANDERS) assertEquals("$what: $k was touched", v, files[k])
    }

    /**
     * Kill [op] before each of its steps, reopen, and [check]; then the same with
     * the reopen itself killed at each of its steps. Returns the uninterrupted run.
     */
    private fun killEverywhere(
        name: String,
        start: () -> MutableMap<String, String>,
        op: (MemFs) -> Unit,
        check: (String, Map<String, String>) -> Unit,
    ): MemFs {
        val clean = MemFs(start())
        op(clean)
        check("$name, uninterrupted", clean.files)
        for (k in 0..clean.steps) {
            val fs = MemFs(start()).apply { killAt = k }
            try { op(fs) } catch (_: Killed) {}
            val afterFirst = fs.files.toMap()
            fs.killAt = Int.MAX_VALUE
            reopen(fs)
            check("$name, killed before step $k", fs.files)
            var m = 0
            while (true) {
                val again = MemFs(afterFirst.toMutableMap()).apply { killAt = m }
                val finished = try { reopen(again); true } catch (_: Killed) { false }
                again.killAt = Int.MAX_VALUE
                if (!finished) reopen(again)
                check("$name, killed before step $k, reopen killed before step $m", again.files)
                if (finished) break
                m++
            }
        }
        return clean
    }

    /**
     * Kill at every step of [order], reopen, check. Then the same with a second kill
     * at every step of the first reopen. With a [mark], the bookmark is checked too.
     */
    private fun everyKill(name: String, n: Int, order: List<Int>, incoming: Int = 0, mark: Bookmark.Mark? = null) {
        val old = (1..n).map { "P$it" }
        val new = order.map { if (it >= 0) "P${it + 1}" else "N${-it}" }
        val holds = new.map { holdOf(it) }
        val meta = new.map { FrameMeta(label = it) }
        val after = expected(mark, n, order)
        val clean = killEverywhere(name,
            { film(n, incoming).also { f -> mark?.let { f[Bookmark.FILE] = Bookmark.encode(it) } } },
            { fs -> assertEquals(Reorder.Outcome.Done, Reorder.apply(fs, order, holds, meta, commit = commitTo(fs))) },
            { what, files ->
                checkInvariant(what, files, n, incoming, old, new)
                checkMark(what, files, old, new, mark, after, mark?.count ?: n)
            })
        assertEquals("$name, uninterrupted", new, picturesAt(clean.files))
    }

    private fun expected(mark: Bookmark.Mark?, oldCount: Int, order: List<Int>): Bookmark.Mark? =
        when (val a = Bookmark.after(mark, oldCount, order)) {
            Bookmark.After.Keep -> mark
            Bookmark.After.Drop -> null
            is Bookmark.After.Set -> a.mark
        }

    /**
     * The bookmark agrees with the pictures: the mark from before while they are as
     * they were, the reorder's mark once they are in the new order, never past the
     * end of the film, and never flagging a frame that was saved whole. In these
     * films the frames shot after the last good save are those past [shotGood], and
     * of those the even ones never got their raw: only they may be reported.
     */
    private fun checkMark(
        what: String, files: Map<String, String>, old: List<String>, new: List<String>,
        before: Bookmark.Mark?, after: Bookmark.Mark?, shotGood: Int,
    ) {
        val pics = picturesAt(files)
        val text = files[Bookmark.FILE]
        val m = text?.let { Bookmark.decode(it) }
        if (text != null) assertTrue("$what: unreadable bookmark: $text", m != null)
        if (pics == new) assertEquals("$what: bookmark after the edit", after, m)
        else if (pics == old) assertEquals("$what: the bookmark moved for an edit that did not happen", before, m)
        if (m == null) return
        if (before == null || before.count <= old.size)
            assertTrue("$what: mark $m is past the end of a ${pics.size}-frame film", m.count <= pics.size)
        val res = Bookmark.resume(m, (1..pics.size).toList()) { "frame_%04d.dng".format(it) in files }
        for (f in res.unfinished) {
            val p = pics[f - 1]
            val k = p.drop(1).toInt()
            assertTrue("$what: $p (frame $f) reported as saved without its raw",
                p.startsWith("P") && k > shotGood && k % 2 == 0)
        }
    }

    @Test fun `a frame nudged later survives a kill at every step`() =
        everyKill("nudge later", 6, Reorder.swap(6, 2, 3))

    @Test fun `a frame nudged earlier survives a kill at every step`() =
        everyKill("nudge earlier", 6, Reorder.swap(6, 3, 2))

    @Test fun `the first and last frames nudged survive a kill at every step`() {
        everyKill("first", 5, Reorder.swap(5, 0, 1))
        everyKill("last", 5, Reorder.swap(5, 4, 3))
    }

    @Test fun `a range move survives a kill at every step`() =
        everyKill("range move", 7, Clip.orderAfterMove(7, 1, 3, 3))

    /** What a drag along the Review strip hands over: StripDrag.order, a run of one. */
    @Test fun `a frame dragged along the strip survives a kill at every step`() {
        everyKill("drag first to last", 6, StripDrag.order(6, 0, 5)!!)
        everyKill("drag last to first", 6, StripDrag.order(6, 5, 0)!!)
        everyKill("drag 2 to 5", 7, StripDrag.order(7, 1, 4)!!)
        everyKill("drag 5 to 2", 7, StripDrag.order(7, 4, 1)!!)
    }

    @Test fun `a cut survives a kill at every step`() =
        everyKill("cut", 7, Clip.orderAfterDelete(7, 2, 4))

    @Test fun `a cut of the whole film survives a kill at every step`() =
        everyKill("cut all", 3, Clip.orderAfterDelete(3, 0, 2))

    @Test fun `a paste survives a kill at every step`() =
        everyKill("paste", 5, Clip.orderAfterPaste(5, 2, 3), incoming = 3)

    @Test fun `an insert survives a kill at every step`() =
        everyKill("insert", 6, Clip.orderAfterPaste(6, 3, 1), incoming = 1)

    @Test fun `an insert at the end survives a kill at every step`() =
        everyKill("insert at end", 4, Clip.orderAfterPaste(4, 4, 1), incoming = 1)

    // ------------------------------------------------------------ the mechanism

    /** A nudge touches the two frames it moves, not the whole film. */
    @Test fun `a nudge renames only the two frames it moves`() {
        val fs = MemFs(film(200))
        val order = Reorder.swap(200, 100, 101)
        val pics = order.map { "P${it + 1}" }
        Reorder.apply(fs, order, pics.map { holdOf(it) }, pics.map { FrameMeta(label = it) }, commit = commitTo(fs))
        assertTrue("took ${fs.steps} steps", fs.steps < 30)
        checkInvariant("nudge in a long film", fs.files, 200, 0, pics, pics)
    }

    /**
     * A plan whose contents never reached the card (a power cut after the renames were
     * journalled): at whatever step it happened, no picture is renamed over another.
     */
    @Test fun `a plan lost after frames were placed holds the film rather than overwriting a frame`() {
        val order = Clip.orderAfterDelete(5, 2, 2)
        val pics = order.map { "P${it + 1}" }
        val clean = MemFs(film(5))
        Reorder.apply(clean, order, pics.map { holdOf(it) }, pics.map { FrameMeta(label = it) }, commit = commitTo(clean))
        for (k in 0..clean.steps) {
            val fs = MemFs(film(5)).apply { killAt = k }
            try {
                Reorder.apply(fs, order, pics.map { holdOf(it) }, pics.map { FrameMeta(label = it) }, commit = commitTo(fs))
            } catch (_: Killed) {}
            fs.killAt = Int.MAX_VALUE
            if (Reorder.PLAN in fs.files) fs.files[Reorder.PLAN] = ""
            val r = Reorder.recover(fs)
            val kept = fs.files.values.filter { it.startsWith("jpg:") }.map { it.removePrefix("jpg:") }
            for (p in 1..5) assertTrue("killed before step $k ($r): P$p is gone", "P$p" in kept)
            if (r == Reorder.Recovery.Held) assertTrue("killed before step $k: the plan went", Reorder.PLAN in fs.files)
        }
    }

    @Test fun `a lost plan before anything was placed still rolls back`() {
        val order = Clip.orderAfterDelete(5, 2, 2)
        val pics = order.map { "P${it + 1}" }
        val fs = MemFs(film(5))
        val old = picturesAt(fs.files)
        // Killed after the plan was written and before the first placement.
        var k = 0
        while (true) {
            val probe = MemFs(film(5)).apply { killAt = k }
            try {
                Reorder.apply(probe, order, pics.map { holdOf(it) }, pics.map { FrameMeta(label = it) }, commit = commitTo(probe))
            } catch (_: Killed) {}
            if (Reorder.PLAN in probe.files) { fs.files.clear(); fs.files.putAll(probe.files); break }
            k++
        }
        fs.files[Reorder.PLAN] = ""
        assertEquals(Reorder.Recovery.Unreadable, Reorder.recover(fs))
        assertEquals(old, picturesAt(fs.files))
        assertTrue(Reorder.PLAN !in fs.files)
    }

    /**
     * A thumbnail made again under its old number while the edit ran, and then no plan
     * (the card filled, or a kill before it): the film rolls back all the same, and the
     * thumbnail of the frame coming back replaces the one made in between.
     */
    @Test fun `a thumbnail remade during an edit does not hold the rollback`() {
        val fs = MemFs(film(4))
        for (k in 1..2) {
            val from = "frame_%04d".format(k)
            val to = "src_%04d".format(k)
            for (p in listOf("$from.jpg", "$from.dng", ".thumbs/$from.jpg", ".originals/$from.jpg"))
                if (p in fs.files) fs.rename(p, p.replace(from, to))
        }
        fs.files[".thumbs/frame_0001.jpg"] = "thumb:remade"
        assertEquals(Reorder.Recovery.RolledBack, Reorder.recover(fs))
        assertEquals(listOf("P1", "P2", "P3", "P4"), picturesAt(fs.files))
        assertEquals("thumb:P1", fs.files[".thumbs/frame_0001.jpg"])
        assertEquals("thumb:P2", fs.files[".thumbs/frame_0002.jpg"])
        assertTrue("nothing is left staged", !Reorder.staged(fs))
    }

    @Test fun `an unreadable plan is told apart from one waiting for space`() {
        val fs = MemFs(film(3))
        assertTrue(!Reorder.planUnreadable(fs))
        fs.files[Reorder.PLAN] = Clip.encodePlan(Clip.identity(3), listOf(1, 1, 1), List(3) { FrameMeta.NONE })
        assertTrue(!Reorder.planUnreadable(fs))
        fs.files[Reorder.PLAN] = ""
        assertTrue(Reorder.planUnreadable(fs))
    }

    /** The plan goes only once the timing is written: the kill this used to lose. */
    @Test fun `a timing that cannot be written keeps the plan`() {
        val fs = MemFs(film(4))
        val order = Reorder.swap(4, 0, 1)
        val pics = order.map { "P${it + 1}" }
        val out = Reorder.apply(fs, order, pics.map { holdOf(it) },
            pics.map { FrameMeta(label = it) }) { _, _ -> false }
        assertEquals(Reorder.Outcome.TimingPending, out)
        assertTrue(Reorder.PLAN in fs.files)
        reopen(fs)
        checkInvariant("timing written on the next open", fs.files, 4, 0, pics, pics)
    }

    @Test fun `a gap in the numbering is closed rather than skipped over`() {
        val files = film(4)
        // frame 3 went missing at some point: 1, 2, 4, 5 on disk.
        files.remove("frame_0003.jpg"); files.remove("frame_0003.dng")
        files.remove(".thumbs/frame_0003.jpg"); files.remove(".originals/frame_0003.jpg")
        files["frame_0005.jpg"] = "jpg:P5"; files[".thumbs/frame_0005.jpg"] = "thumb:P5"
        files["frame_0005.dng"] = "dng:P5"
        val fs = MemFs(files)
        // Identity over four positions: nothing reorders, but the gap must close
        // rather than leaving frame_0005 where an append would collide with it.
        Reorder.apply(fs, Clip.identity(4), listOf(1, 1, 1, 1), List(4) { FrameMeta.NONE }) { _, _ -> true }
        assertEquals(listOf("P1", "P2", "P4", "P5"), picturesAt(fs.files))
        assertEquals("dng:P5", fs.files["frame_0004.dng"])
        assertEquals("thumb:P5", fs.files[".thumbs/frame_0004.jpg"])
    }

    // ------------------------------------------ swaps left by an older build

    /** The swap as builds before Reorder did it: three renames per kind, timing after. */
    private fun oldSwap(fs: MemFs, a: Int, b: Int) {
        for ((d, ext) in listOf("" to "jpg", "" to "dng", ".thumbs" to "jpg", ".originals" to "jpg")) {
            fun p(n: String) = if (d.isEmpty()) n else "$d/$n"
            val fa = p("frame_%04d.$ext".format(a))
            val fb = p("frame_%04d.$ext".format(b))
            if (!fs.exists(fa) && !fs.exists(fb)) continue
            val tmp = p(Projects.swapName(a, b, ext))
            if (fs.exists(fa)) fs.rename(fa, tmp)
            if (fs.exists(fb)) fs.rename(fb, fa)
            if (fs.exists(tmp)) fs.rename(tmp, fb)
        }
        // ...and then saveTimings, which a kill anywhere above never reached.
    }

    /** What recoverSwaps does: the remains to src_ names, then Reorder puts them back. */
    private fun unswap(fs: MemFs) {
        val all = listOf("", ".thumbs", ".originals").flatMap { d ->
            fs.list(d).map { if (d.isEmpty()) it else "$d/$it" }
        }.toSet()
        val u = Projects.unswap(all)
        assertTrue("an old swap's remains read as unresolved: $all", !u.unresolved)
        for ((from, to) in u.renames) fs.rename(from, to)
        for (p in u.deletes) fs.delete(p)
        for ((from, to) in u.last) fs.rename(from, to)
        Reorder.recover(fs)
    }

    /**
     * Every kill point of an old swap, then the recovery killed at each of its own
     * steps: the film always comes back in the order its untouched timing describes.
     */
    private fun everyOldSwapKill(n: Int, a: Int, b: Int) {
        val old = (1..n).map { "P$it" }
        val clean = MemFs(film(n))
        oldSwap(clean, a, b)
        for (k in 0 until clean.steps) {
            val fs = MemFs(film(n)).apply { killAt = k }
            try { oldSwap(fs, a, b) } catch (_: Killed) {}
            val left = fs.files.toMap()
            // ⚠ Killed BETWEEN two kinds, an old build left every file under a frame
            // name and nothing to say a swap had begun: the pictures swapped, the
            // raws (say) not, the timing not. Nothing on disk distinguishes that from
            // a film that was always so, so no recovery can be tested for it -- it is
            // the hole Reorder exists to close, and it only concerns a film killed
            // mid-move by one of those builds.
            if (left.keys.none { it.substringAfterLast('/').startsWith("swap_") } && k > 0) continue
            var m = 0
            while (true) {
                val again = MemFs(left.toMutableMap()).apply { killAt = m }
                val finished = try { unswap(again); true } catch (_: Killed) { false }
                again.killAt = Int.MAX_VALUE
                if (!finished) unswap(again)
                assertTrue("swap $a<->$b killed before step $k, recovery before $m: swap remains left",
                    again.files.keys.none { it.substringAfterLast('/').startsWith("swap_") })
                checkInvariant("swap $a<->$b killed before step $k, recovery before $m",
                    again.files, n, 0, old, old)
                if (finished) break
                m++
            }
        }
    }

    @Test fun `an old swap killed at any step comes back in the order of its timing`() {
        for ((a, b) in listOf(3 to 4, 4 to 3, 1 to 2, 6 to 5, 2 to 3)) everyOldSwapKill(6, a, b)
    }

    // ------------------------------------------------------ the bookmark itself

    /** Six frames, the last good save after the fourth: P5 and P6 came after, P6 has no raw. */
    private val MARK = Bookmark.Mark(4, 4, true)

    @Test fun `range edits keep the bookmark truthful at every kill point`() {
        everyKill("nudge across the mark", 6, Reorder.swap(6, 3, 4), mark = MARK)
        everyKill("nudge before the mark", 6, Reorder.swap(6, 0, 1), mark = MARK)
        everyKill("cut before the mark", 6, Clip.orderAfterDelete(6, 1, 2), mark = MARK)
        everyKill("cut past the mark", 6, Clip.orderAfterDelete(6, 3, 5), mark = MARK)
        everyKill("cut all", 6, Clip.orderAfterDelete(6, 0, 5), mark = MARK)
        everyKill("paste before the mark", 6, Clip.orderAfterPaste(6, 1, 2), incoming = 2, mark = MARK)
        everyKill("insert at the end", 6, Clip.orderAfterPaste(6, 6, 1), incoming = 1, mark = MARK)
        everyKill("move the unfinished run up front", 6, Clip.orderAfterMove(6, 4, 5, 0), mark = MARK)
        everyKill("clean film, insert at the end", 6, Clip.orderAfterPaste(6, 6, 1), incoming = 1,
            mark = Bookmark.Mark(6, 6, true))
    }

    @Test fun `the bookmark follows the frames shot after it`() {
        fun set(i: Int, c: Int) = Bookmark.After.Set(Bookmark.Mark(i, c, true))
        // Two before-the-mark frames cut: the two after it still end the film.
        assertEquals(set(2, 2), Bookmark.after(MARK, 6, Clip.orderAfterDelete(6, 0, 1)))
        // A frame put in before the mark: the line moves up one with it.
        assertEquals(set(5, 5), Bookmark.after(MARK, 6, Clip.orderAfterPaste(6, 2, 1)))
        // The unfinished frames cut: the rest is whole.
        assertEquals(set(4, 4), Bookmark.after(MARK, 6, Clip.orderAfterDelete(6, 4, 5)))
        // A card after them: they no longer end the film, so the mark covers it all
        // rather than reporting the card, which has no raw by nature.
        assertEquals(set(7, 7), Bookmark.after(MARK, 6, Clip.orderAfterPaste(6, 6, 1)))
        // Everything cut: no mark at all, never one past an empty film.
        assertEquals(Bookmark.After.Drop, Bookmark.after(MARK, 6, emptyList()))
        // Already fewer frames than the mark knew: "cannot say" stays as it is.
        assertEquals(Bookmark.After.Keep, Bookmark.after(MARK, 3, Clip.identity(3)))
        assertEquals(Bookmark.After.Keep, Bookmark.after(null, 6, Clip.identity(6)))
        // The raw setting rides along.
        assertEquals(Bookmark.After.Set(Bookmark.Mark(3, 3, false)),
            Bookmark.after(Bookmark.Mark(4, 4, false), 4, Clip.orderAfterDelete(4, 0, 0)))
    }

    @Test fun `a plan carries its bookmark and still reads as a plan`() {
        val fs = MemFs(film(6).also { it[Bookmark.FILE] = Bookmark.encode(MARK) })
        val order = Clip.orderAfterDelete(6, 0, 0)
        val pics = order.map { "P${it + 1}" }
        Reorder.apply(fs, order, pics.map { holdOf(it) }, pics.map { FrameMeta(label = it) }) { _, _ -> false }
        val plan = Clip.decodePlan(fs.files.getValue(Reorder.PLAN))
        assertEquals(order, plan?.order)
        assertEquals(pics, plan?.meta?.map { it.label })
        assertEquals(Bookmark.Mark(3, 3, true), Bookmark.decode(fs.files.getValue(Bookmark.FILE)))
    }

    // ------------------------------------------------------ delete and its undo

    /** A delete from before, already in the trash: the one Undo would offer now. */
    private fun withEarlierDelete(f: MutableMap<String, String>) = f.apply {
        this[".trash/index"] = "0"; this[".trash/frame.jpg"] = "jpg:GONE"; this[".trash/hold"] = "7"
        this[Bookmark.FILE] = Bookmark.encode(MARK)
    }

    private fun deleteOp(idx: Int) = { fs: MemFs ->
        val pics = picturesAt(fs.files)
        val p = Reorder.prepareDelete(fs, idx, pics.map { holdOf(it) }, pics.map { FrameMeta(label = it) })!!
        assertEquals(Reorder.Outcome.Done,
            Reorder.apply(fs, p.order, p.holds, p.meta, removedTo = Reorder.TRASH, commit = commitTo(fs)))
    }

    private fun undoOp(fs: MemFs) {
        val pics = picturesAt(fs.files)
        val u = Reorder.prepareUndo(fs, pics.map { holdOf(it) }, pics.map { FrameMeta(label = it) })
        val p = (u as? Reorder.Undo.Ready ?: error("nothing to undo: $u")).prepared
        assertEquals(Reorder.Outcome.Done,
            Reorder.apply(fs, p.order, p.holds, p.meta, undo = true, commit = commitTo(fs)))
    }

    /** What Undo would offer: the trashed picture, or null when it offers nothing. */
    private fun offered(files: Map<String, String>): String? =
        if (".trash/index" in files && ".trash/frame.jpg" in files)
            files.getValue(".trash/frame.jpg").removePrefix("jpg:") else null

    private fun checkTrashHolds(what: String, files: Map<String, String>, victim: String, at: Int) {
        val k = victim.drop(1).toInt()
        assertEquals("$what: trashed picture", "jpg:$victim", files[".trash/frame.jpg"])
        assertEquals("$what: trashed raw", if (k % 2 == 1) "dng:$victim" else null, files[".trash/frame.dng"])
        assertEquals("$what: trashed backup", if (k % 3 == 0) "orig:$victim" else null, files[".trash/original.jpg"])
        assertEquals("$what: trashed position", "$at", files[".trash/index"])
        assertEquals("$what: trashed hold", "${holdOf(victim)}", files[".trash/hold"])
        assertEquals("$what: trashed data", victim,
            files[".trash/meta"]?.let { FrameData.decode(it)?.second?.label })
    }

    private fun everyDeleteKill(n: Int, idx: Int) {
        val old = (1..n).map { "P$it" }
        val victim = old[idx]
        val new = old - victim
        val after = expected(MARK, n, Clip.orderAfterDelete(n, idx, idx))
        killEverywhere("delete $victim", { withEarlierDelete(film(n)) }, deleteOp(idx)) { what, files ->
            checkInvariant(what, files, n, 0, old, new)
            checkMark(what, files, old, new, MARK, after, MARK.count)
            val pics = picturesAt(files)
            if (pics == new) {
                checkTrashHolds(what, files, victim, idx)
                assertTrue("$what: a delete threw away the last cut", ".removed/frame_0099.jpg" in files)
            } else {
                // Not deleted: Undo offers the earlier delete or nothing -- never
                // this frame, and never one picture under another's position.
                val o = offered(files)
                assertTrue("$what: Undo would offer $o", o == null || o == "GONE" && files[".trash/index"] == "0")
            }
        }
    }

    @Test fun `a delete survives a kill at every step`() {
        for (idx in 0 until 6) everyDeleteKill(6, idx)
    }

    private fun everyUndoKill(name: String, n: Int, idx: Int, between: ((MemFs) -> Unit)? = null) {
        val victim = "P${idx + 1}"
        val start = MemFs(withEarlierDelete(film(n))).also { fs ->
            deleteOp(idx)(fs)
            between?.invoke(fs)
        }.files.toMap()
        val old = picturesAt(start)
        val slot = Projects.undoSlot(idx, old.size)
        val new = old.toMutableList().apply { add(slot, victim) }
        val before = start[Bookmark.FILE]?.let { Bookmark.decode(it) }
        val after = expected(before, old.size, Clip.orderAfterPaste(old.size, slot, 1))
        killEverywhere(name, { start.toMutableMap() }, ::undoOp) { what, files ->
            checkInvariant(what, files, n, 0, old, new)
            checkMark(what, files, old, new, before, after, MARK.count)
            val pics = picturesAt(files)
            if (pics == old) {
                // Not restored: the trash still holds it, whole, to undo again.
                checkTrashHolds(what, files, victim, idx)
            } else {
                // Restored, so the trash no longer offers it: a second undo would
                // have put the same frame in twice.
                for (t in listOf("index", "hold", "meta", "frame.jpg", "frame.dng", "original.jpg"))
                    assertTrue("$what: .trash/$t left after the restore", ".trash/$t" !in files)
            }
        }
    }

    @Test fun `an undo delete survives a kill at every step`() {
        for (idx in 0 until 6) everyUndoKill("undo P${idx + 1}", 6, idx)
    }

    @Test fun `an undo after a cut has shortened the film goes at the end at every kill point`() {
        everyUndoKill("undo after a cut", 6, 4) { fs ->
            val pics = picturesAt(fs.files)
            val order = Clip.orderAfterDelete(pics.size, 0, 1)
            val after = order.map { pics[it] }
            Reorder.apply(fs, order, after.map { holdOf(it) }, after.map { FrameMeta(label = it) }, commit = commitTo(fs))
            // The cut emptied .removed; the marker the invariant looks for goes back.
            fs.files[".removed/frame_0099.jpg"] = "jpg:OLDCUT"
        }
    }

    @Test fun `delete then undo gives back the film exactly`() {
        val fs = MemFs(withEarlierDelete(film(6)))
        // All of it but the earlier delete it replaced, and the thumbnail, which is a
        // cache and is made again on demand.
        val before = fs.files.filterKeys {
            (!it.startsWith(".trash/") || it == ".trash/soundtrack.wav") && it != ".thumbs/frame_0003.jpg"
        }
        deleteOp(2)(fs)
        undoOp(fs)
        assertEquals(before, fs.files.toMap())
    }

    @Test fun `with nothing in the trash there is nothing to undo`() {
        val fs = MemFs(film(3))
        assertEquals(Reorder.Undo.NothingToUndo, Reorder.prepareUndo(fs, listOf(1, 1, 1), List(3) { FrameMeta.NONE }))
        // A delete killed before its frame reached the trash leaves only its notes.
        fs.files[".trash/index"] = "1"; fs.files[".trash/hold"] = "3"
        assertEquals(Reorder.Undo.NothingToUndo, Reorder.prepareUndo(fs, listOf(1, 1, 1), List(3) { FrameMeta.NONE }))
        assertEquals(0, fs.steps)
    }

    /** The listed view answers exists() as the folder itself would, through renames into and out of folders. */
    @Test fun `the listed filesystem keeps up with the renames made through it`() {
        val files = film(4)
        val mem = MemFs(files)
        val listed = Reorder.Listed(mem)
        val probes = listOf("frame_0001.jpg", "frame_0003.dng", "src_0001.jpg", ".thumbs/frame_0001.jpg",
            ".thumbs/src_0001.jpg", "park/0001.jpg", "park", "nothing/here.jpg")
        fun same(why: String) = probes.forEach { assertEquals("$why: $it", mem.exists(it), listed.exists(it)) }
        same("at the start")
        listed.rename("frame_0001.jpg", "src_0001.jpg"); same("after a rename in place")
        listed.rename(".thumbs/frame_0001.jpg", ".thumbs/src_0001.jpg"); same("after a rename beside it")
        listed.rename("frame_0003.dng", "park/0001.jpg"); same("after a rename into a new folder")
        assertTrue(!listed.rename("frame_0099.jpg", "frame_0098.jpg")); same("after a refused rename")
        listed.delete("src_0001.jpg"); same("after a delete")
        listed.writeAtomic("frame_0001.jpg", "jpg:X"); same("after a write")
        mem.files["frame_0003.dng"] = "dng:back"
        listed.list(""); same("after listing again")
    }
}
