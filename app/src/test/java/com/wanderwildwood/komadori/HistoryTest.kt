package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The film's history: undo and redo over every kind of edit, a new edit clearing the
 * redo side, the depth and the disk budget, what is parked where -- and every edit,
 * undo and redo killed at every step, reopened (that reopen killed at every step
 * too), and then walked all the way back and all the way forward again, to show the
 * history still describes the film and nothing it can reach was lost.
 */
class HistoryTest {

    private class Killed : RuntimeException()

    /**
     * A directory in memory that lists folders as well as files, as a real one does.
     * Every change is one step a kill can land before.
     */
    private class MemFs(val files: MutableMap<String, String>) : Reorder.Fs {
        var killAt = Int.MAX_VALUE
        var steps = 0
        /** Bytes per file, for the budget; zero unless a test says otherwise. */
        var bytesPerFile = 0L

        private fun step() {
            if (steps >= killAt) throw Killed()
            steps++
        }

        /** A real folder lists in no promised order; this one can be told to list backwards. */
        var reverseLists = false

        override fun list(sub: String): List<String> {
            val prefix = if (sub.isEmpty()) "" else "$sub/"
            val names = files.keys.filter { it.startsWith(prefix) }
                .map { it.removePrefix(prefix).substringBefore('/') }.distinct()
            return if (reverseLists) names.reversed() else names
        }
        override fun exists(path: String) = path in files
        override fun rename(from: String, to: String): Boolean {
            step()
            val v = files.remove(from) ?: return false
            files[to] = v
            return true
        }
        override fun delete(path: String) { step(); files.remove(path) }
        /** A path whose writes fail, as on a full card: the old contents stay. */
        var failWrites: String? = null
        override fun writeAtomic(path: String, text: String): Boolean {
            step()
            if (path == failWrites) return false
            files[path] = text
            return true
        }
        override fun read(path: String) = files[path]
        /** Copies fail, as on a full card, leaving nothing under the target. */
        var failCopies = false
        override fun copy(from: String, to: String): Boolean {
            step()
            if (failCopies) return false
            files[to] = files[from] ?: return false
            return true
        }
        override fun size(path: String) = if (path in files) bytesPerFile else 0L
    }

    // A picture is a name: "P3" the film's third frame as shot, "N1" one brought in.
    // Its raw and its backup say whose they are; its hold is in timing, labelled with
    // the picture's name as its per-frame data, so data that strays is seen.
    private fun holdOf(p: String) = 10 + p.drop(1).toInt() + (if (p.startsWith("N")) 80 else 0)

    private fun hasRaw(p: String) = p.drop(1).toInt() % 2 == 1
    private fun hasOrig(p: String) = p.drop(1).toInt() % 3 == 0
    /** Exposure passes, on frames of their own pattern so they are seen to travel alone (off P1-P3, which the budget test counts file by file). */
    private fun hasPass(p: String) = p.drop(1).toInt() % 4 == 0

    private fun addFrame(m: MutableMap<String, String>, stem: String, p: String) {
        m["$stem.jpg"] = "jpg:$p"
        if (hasRaw(p)) m["$stem.dng"] = "dng:$p"
        m[".thumbs/$stem.jpg"] = "thumb:$p"
        if (hasOrig(p)) m[".originals/$stem.jpg"] = "orig:$p"
        if (hasPass(p)) { m["${Passes.DARK}/$stem.jpg"] = "dark:$p"; m["${Passes.BRIGHT}/$stem.jpg"] = "bright:$p" }
    }

    private fun film(n: Int): MutableMap<String, String> {
        val m = mutableMapOf<String, String>()
        for (k in 1..n) addFrame(m, "frame_%04d".format(k), "P$k")
        m["timing"] = (1..n).joinToString(",") { "P$it:${holdOf("P$it")}" }
        m.putAll(BYSTANDERS)
        return m
    }

    private val BYSTANDERS = mapOf(
        DopePlan.FILE to "beats", "soundtrack.m4a" to "song", ".trash/soundtrack.wav" to "old song",
        ".pending.jpg" to "landing",
    )

    private fun commitTo(fs: MemFs) = { holds: List<Int>, meta: List<FrameMeta> ->
        fs.writeAtomic("timing", meta.zip(holds).joinToString(",") { (m, h) -> "${m.label}:$h" })
    }

    /** The film as timing.txt states it: "P3:13" for each frame. */
    private fun stated(files: Map<String, String>): List<String> =
        files["timing"]?.takeIf { it.isNotEmpty() }?.split(',') ?: emptyList()

    private fun holdsOf(fs: MemFs) = stated(fs.files).map { it.substringAfter(':').toInt() }
    private fun metaOf(fs: MemFs) = stated(fs.files).map { FrameMeta(label = it.substringBefore(':')) }

    private fun picturesAt(files: Map<String, String>): List<String> =
        files.keys.filter { it.startsWith("frame_") && it.endsWith(".jpg") }
            .sortedBy { Projects.frameIndex(it) }
            .map { files.getValue(it).removePrefix("jpg:") }

    /** What a reopen does: Reorder's recovery, its timing, then the history's sync. */
    private fun reopen(fs: MemFs) {
        when (val r = Reorder.recover(fs)) {
            is Reorder.Recovery.Finished -> {
                commitTo(fs)(r.plan.holds, r.plan.meta)
                Reorder.settle(fs)
            }
            Reorder.Recovery.Held -> fail("recovery held a film it should have finished")
            else -> {}
        }
        History.sync(fs, holdsOf(fs), metaOf(fs))
    }

    /**
     * The film is whole and agrees with itself: each picture with its own raw and
     * backup, contiguous, the timing in the same order with the same names, nothing
     * staged, no plan, the bystanders untouched.
     */
    private fun checkWhole(what: String, files: Map<String, String>) {
        val pics = picturesAt(files)
        pics.indices.forEach { assertTrue("$what: no frame_${it + 1}", Reorder.frameName(it + 1) in files) }
        assertEquals("$what: timing names other pictures", pics, stated(files).map { it.substringBefore(':') })
        pics.forEachIndexed { i, p ->
            val stem = "frame_%04d".format(i + 1)
            assertEquals("$what: raw of $stem", if (hasRaw(p)) "dng:$p" else null, files["$stem.dng"])
            files[".thumbs/$stem.jpg"]?.let { assertEquals("$what: thumbnail of $stem", "thumb:$p", it) }
            assertEquals("$what: backup of $stem", if (hasOrig(p)) "orig:$p" else null, files[".originals/$stem.jpg"])
            assertEquals("$what: dark pass of $stem", if (hasPass(p)) "dark:$p" else null, files["${Passes.DARK}/$stem.jpg"])
            assertEquals("$what: bright pass of $stem", if (hasPass(p)) "bright:$p" else null, files["${Passes.BRIGHT}/$stem.jpg"])
        }
        val staging = files.keys.filter {
            it.substringAfterLast('/').let { n -> n.startsWith("src_") || n.startsWith("new_") }
        }
        assertTrue("$what: staging left behind: $staging", staging.isEmpty())
        assertTrue("$what: plan left behind", Reorder.PLAN !in files)
        for ((k, v) in BYSTANDERS) assertEquals("$what: $k was touched", v, files[k])
        val head = History.readHead(MemFs(files.toMutableMap()))
        if (head != null) assertEquals("$what: the head describes a film of another length", pics.size, head.n)
    }

    // ------------------------------------------------------------- the edits, as the app makes them

    private fun pics(fs: MemFs) = picturesAt(fs.files)

    /** Bring [incoming] in under new_ names, as a paste, an insert or a shot does. */
    private fun stage(fs: MemFs, incoming: List<String>) {
        incoming.forEachIndexed { i, p ->
            fs.files["new_%04d.jpg".format(i + 1)] = "jpg:$p"
            if (hasRaw(p)) fs.files["new_%04d.dng".format(i + 1)] = "dng:$p"
            if (hasOrig(p)) fs.files[".originals/new_%04d.jpg".format(i + 1)] = "orig:$p"
            if (hasPass(p)) {
                fs.files["${Passes.DARK}/new_%04d.jpg".format(i + 1)] = "dark:$p"
                fs.files["${Passes.BRIGHT}/new_%04d.jpg".format(i + 1)] = "bright:$p"
            }
        }
    }

    private fun edit(
        fs: MemFs, order: List<Int>, incoming: List<String> = emptyList(),
        kind: History.Kind = History.Kind.MOVE_FRAME, holds: List<Int>? = null,
    ): Reorder.Outcome {
        stage(fs, incoming)
        val h = holdsOf(fs)
        val m = metaOf(fs)
        val newHolds = holds ?: Clip.holdsAfter(order, h, incoming.map { holdOf(it) })
        val newMeta = FrameData.after(order, m, incoming.map { FrameMeta(label = it) })
        return History.edit(fs, History.What(kind), order, h, m, newHolds, newMeta, commitTo(fs))
    }

    private fun delete(fs: MemFs, idx: Int) =
        edit(fs, Clip.orderAfterDelete(pics(fs).size, idx, idx), kind = History.Kind.DELETE)

    private fun cut(fs: MemFs, lo: Int, hi: Int) =
        edit(fs, Clip.orderAfterDelete(pics(fs).size, lo, hi), kind = History.Kind.CUT)

    private fun paste(fs: MemFs, at: Int, incoming: List<String>) =
        edit(fs, Clip.orderAfterPaste(pics(fs).size, at, incoming.size), incoming, History.Kind.PASTE)

    private fun moveRange(fs: MemFs, lo: Int, hi: Int, dest: Int) =
        edit(fs, Clip.orderAfterMove(pics(fs).size, lo, hi, dest), kind = History.Kind.MOVE_RANGE)

    /** A reshoot: the frame at [idx] replaced by [p], keeping its hold. */
    private fun reshoot(fs: MemFs, idx: Int, p: String): Reorder.Outcome {
        val n = pics(fs).size
        val order = Clip.identity(n).toMutableList().also { it[idx] = -1 }
        return edit(fs, order, listOf(p), History.Kind.RESHOOT, holds = holdsOf(fs))
    }

    /** A hold change: no frame moves. */
    private fun hold(fs: MemFs, idx: Int, value: Int) =
        edit(fs, Clip.identity(pics(fs).size), kind = History.Kind.HOLD,
            holds = holdsOf(fs).toMutableList().also { it[idx] = value })

    /** A shot: filed at the end where it lands, then written down. */
    private fun shoot(fs: MemFs, p: String): Boolean {
        addFrame(fs.files, "frame_%04d".format(pics(fs).size + 1), p)
        commitTo(fs)(holdsOf(fs) + holdOf(p), metaOf(fs) + FrameMeta(label = p))
        return History.recordGrowth(fs, History.Kind.SHOT, holdsOf(fs), metaOf(fs), added = 1)
    }

    private fun undo(fs: MemFs) = History.undo(fs, commitTo(fs))
    private fun redo(fs: MemFs) = History.redo(fs, commitTo(fs))

    private fun moved(w: History.Walk) {
        assertTrue("expected a step to be walked: $w",
            w is History.Walk.Moved && w.outcome == Reorder.Outcome.Done)
    }

    private fun state(fs: MemFs) = stated(fs.files)

    // ------------------------------------------------------------- the pure parts

    @Test fun `an order and its inverse take a film there and back`() {
        val orders = listOf(
            6 to Clip.orderAfterDelete(6, 2, 2), 6 to Clip.orderAfterDelete(6, 1, 3),
            5 to Clip.orderAfterPaste(5, 2, 3), 7 to Clip.orderAfterMove(7, 1, 3, 3),
            5 to Reorder.swap(5, 1, 2), 4 to Clip.identity(4),
            4 to Clip.identity(4).toMutableList().also { it[2] = -1 }, 3 to Clip.orderAfterDelete(3, 0, 2),
            0 to Clip.orderAfterPaste(0, 0, 2), 4 to listOf(-3, 3, -1, 0, -2),
        )
        for ((n, o) in orders) {
            val old = (0 until n).map { "P$it" }
            val c = History.canonical(o)
            assertEquals("$o: canonical numbers along the film",
                (1..o.count { it < 0 }).map { -it }, c.filter { it < 0 })
            val after = c.map { if (it >= 0) old[it] else "N${-it}" }
            val back = History.inverse(c, n)
            // What the order dropped, in the order it stood: how Reorder parks it.
            val gone = old.filterIndexed { i, _ -> i !in o }
            val again = back.map { if (it >= 0) after[it] else gone[-it - 1] }
            assertEquals("$o there and back", old, again)
            // And forward again from the parked frames, as a redo does.
            val brought = after.filterIndexed { i, _ -> i !in back }
            assertEquals("$o back and there", after, c.map { if (it >= 0) again[it] else brought[-it - 1] })
        }
    }

    @Test fun `a step's take reads the same from its one line as from the whole step`() {
        val plain = History.Step(History.What(History.Kind.SHOT, listOf(3, 3)), 2,
            listOf(0, 1, -1), listOf(1, 1), List(2) { FrameMeta.NONE }, listOf(1, 1, 1), List(3) { FrameMeta.NONE })
        val taking = plain.copy(take = 7)
        for (s in listOf(plain, taking)) {
            val text = History.encodeStep(s)
            assertEquals(History.decodeStep(text)?.take, History.takeOf(text))
        }
        assertEquals(7, History.takeOf(History.encodeStep(taking)))
        assertNull(History.takeOf(History.encodeStep(plain)))
        // A label that happens to read "take=" is a frame's data, not the step's.
        val labelled = plain.copy(beforeMeta = listOf(FrameMeta(label = "take=9"), FrameMeta.NONE))
        assertNull(History.takeOf(History.encodeStep(labelled)))
    }

    @Test fun `a step and the head read back exactly, and a damaged one is refused`() {
        val s = History.Step(History.What(History.Kind.MOVE_RANGE, listOf(8, 10, 14)), 6,
            listOf(0, 1, 4, 2, 3, 5, -1), listOf(1, 1, 2, 2, 2, 3), List(6) { FrameMeta(label = "f$it") },
            listOf(1, 1, 2, 2, 2, 3, 9), List(7) { if (it == 6) FrameMeta(card = Card("A title\n= two")) else FrameMeta.NONE })
        val text = History.encodeStep(s)
        assertEquals(s, History.decodeStep(text))
        // Long runs stay short on disk.
        val long = History.Step(History.What(History.Kind.SHOT, listOf(1000, 1000)), 999,
            (0 until 999).toList() + -1, List(999) { 2 }, List(999) { FrameMeta.NONE },
            List(1000) { 2 }, List(1000) { FrameMeta.NONE })
        assertTrue(History.encodeStep(long).length < 200)
        assertEquals(long, History.decodeStep(History.encodeStep(long)))

        // The damage below is done to this line, so it has to be there to damage.
        assertTrue(text, "\norder=0..1,4,2..3,5,-1\n" in text)
        assertNull("truncated", History.decodeStep(text.substringBefore("end")))
        assertNull("a kept frame twice", History.decodeStep(text.replace("order=0..1,4,2..3,5,-1", "order=0..1,4,2,2,5,-1")))
        assertNull("a frame past the film", History.decodeStep(text.replace("order=0..1,4,2..3,5,-1", "order=0..1,4,2..3,6,-1")))
        assertNull("brought-in frames out of turn", History.decodeStep(text.replace("5,-1", "5,-2")))
        assertNull("holds that do not fit", History.decodeStep(text.replace("bh=", "bh=4,")))
        assertNull("an unknown kind", History.decodeStep(text.replace("MOVE_RANGE", "TELEPORT")))
        assertNotNull("the control: the untouched text still reads", History.decodeStep(text))

        val h = History.Head(listOf(3, 4, 9), 2, 17)
        assertEquals(h, History.decodeHead(History.encodeHead(h)))
        assertEquals(History.Head(emptyList(), 0, 0), History.decodeHead(History.encodeHead(History.Head(emptyList(), 0, 0))))
        assertNull(History.decodeHead("3,4|3|5"))
        assertNull(History.decodeHead("3,3|1|5"))
        assertNull(History.decodeHead("3,4|1"))
        assertNull(History.decodeHead("3,x|1|5"))
    }

    // ------------------------------------------------------------- undo and redo

    @Test fun `every kind of edit undoes and redoes to exactly the film it was`() {
        val fs = MemFs(film(6))
        val states = mutableListOf(state(fs))
        fun did(o: Any) {
            assertTrue("$o", o == Reorder.Outcome.Done || o == true)
            checkWhole("after edit ${states.size}", fs.files)
            states += state(fs)
        }
        did(delete(fs, 2))
        did(moveRange(fs, 0, 1, 2))
        did(paste(fs, 1, listOf("N1", "N2", "N3")))
        did(cut(fs, 3, 5))
        did(reshoot(fs, 1, "N6"))
        did(hold(fs, 0, 7))
        did(shoot(fs, "P9"))
        did(edit(fs, Reorder.swap(pics(fs).size, 0, 1)))
        did(delete(fs, pics(fs).lastIndex))
        did(cut(fs, 0, pics(fs).lastIndex))       // the whole film
        did(paste(fs, 0, listOf("N4")))            // into an empty one

        for (i in states.indices.reversed().drop(1)) {
            moved(undo(fs))
            checkWhole("undone to $i", fs.files)
            assertEquals("undone to $i", states[i], state(fs))
        }
        assertEquals(History.Walk.Nothing, undo(fs))
        for (i in 1 until states.size) {
            moved(redo(fs))
            checkWhole("redone to $i", fs.files)
            assertEquals("redone to $i", states[i], state(fs))
        }
        assertEquals(History.Walk.Nothing, redo(fs))
    }

    @Test fun `what an edit takes out waits in its step, and comes back with its raw and backup`() {
        val fs = MemFs(film(6))
        delete(fs, 2)                                   // P3: a backup, a raw
        val id = History.readHead(fs)!!.steps.last()
        val a = History.outSide(id)
        assertEquals("jpg:P3", fs.files["$a/0001.jpg"])
        assertEquals("dng:P3", fs.files["$a/0001.dng"])
        assertEquals("orig:P3", fs.files["$a/0001.orig.jpg"])
        assertTrue("nothing goes to .removed or .trash any more",
            fs.files.keys.none { it.startsWith(".removed/") || it.startsWith(".trash/frame") })
        moved(undo(fs))
        assertTrue("the park is empty once it is back", fs.files.keys.none { it.startsWith("$a/") })
        assertEquals((1..6).map { "P$it" }, pics(fs))
        moved(redo(fs))
        assertEquals("jpg:P3", fs.files["$a/0001.jpg"])

        // A paste undone parks what it brought in, on the other side.
        paste(fs, 2, listOf("N1", "N2"))
        val p = History.readHead(fs)!!.steps.last()
        moved(undo(fs))
        assertEquals("jpg:N1", fs.files["${History.inSide(p)}/0001.jpg"])
        assertEquals("jpg:N2", fs.files["${History.inSide(p)}/0002.jpg"])
        assertEquals("dng:N1", fs.files["${History.inSide(p)}/0001.dng"])
        moved(redo(fs))
        assertEquals(listOf("P1", "P2", "N1", "N2", "P4", "P5", "P6"), pics(fs))

        // A reshoot keeps the picture it replaced, so Undo gives back the old take.
        reshoot(fs, 0, "N3")
        assertEquals("N3", pics(fs)[0])
        moved(undo(fs))
        assertEquals("P1", pics(fs)[0])
        checkWhole("reshoot undone", fs.files)
        moved(redo(fs))
        assertEquals("N3", pics(fs)[0])
        checkWhole("reshoot redone", fs.files)
    }

    @Test fun `a new edit clears what could be redone, and only that`() {
        val fs = MemFs(film(5))
        paste(fs, 1, listOf("N1"))
        delete(fs, 4)                                   // P4
        val pasted = History.readHead(fs)!!.steps[0]
        val deleted = History.readHead(fs)!!.steps[1]
        moved(undo(fs))
        moved(undo(fs))                                 // N1 now parked in the paste's b/
        assertTrue("${History.inSide(pasted)}/0001.jpg" in fs.files)
        hold(fs, 0, 4)
        val head = History.readHead(fs)!!
        assertEquals(1, head.steps.size)
        assertEquals(1, head.pos)
        assertEquals(History.Walk.Nothing, redo(fs))
        for (gone in listOf(pasted, deleted))
            assertTrue("step $gone's folder is still there",
                fs.files.keys.none { it.startsWith(History.stepDir(gone) + "/") })
        // The film itself lost nothing: N1 was never in it at this point.
        assertEquals((1..5).map { "P$it" }, pics(fs))
        moved(undo(fs))
        assertEquals(History.Walk.Nothing, undo(fs))
    }

    @Test fun `the history is fifty edits deep, and what falls off the end is cleared`() {
        val fs = MemFs(film(4))
        delete(fs, 0)                                   // the oldest: P1 parked
        val first = History.readHead(fs)!!.steps[0]
        repeat(History.DEPTH + 5) { hold(fs, 0, 2 + it % 7) }
        val head = History.readHead(fs)!!
        assertEquals(History.DEPTH, head.steps.size)
        assertEquals(History.DEPTH, head.pos)
        val folders = fs.list(History.DIR).filter { it.startsWith("s") }
        assertEquals("a folder for every step and no more", History.DEPTH, folders.size)
        assertTrue("the delete fell off the end, and P1 with it",
            fs.files.keys.none { it.startsWith(History.stepDir(first) + "/") })
        var undone = 0
        while (undo(fs) is History.Walk.Moved) undone++
        assertEquals(History.DEPTH, undone)
        assertEquals(listOf("P2", "P3", "P4"), pics(fs))
        checkWhole("all the way back", fs.files)
    }

    @Test fun `past the disk budget the oldest steps go first, and the newest always stays`() {
        val fs = MemFs(film(8))
        // Each frame weighs a fifth of the budget: two deletes of one frame (three
        // files at most) fit; a third pushes the first out.
        fs.bytesPerFile = History.BUDGET_BYTES / 5
        delete(fs, 0)   // P1: jpg, dng
        delete(fs, 0)   // P2: jpg
        val two = History.readHead(fs)!!.steps
        assertEquals(2, two.size)
        delete(fs, 0)   // P3: jpg, dng, backup -- 3/5, with 3/5 already parked
        val head = History.readHead(fs)!!
        assertEquals("the oldest went to make room", listOf(two[1], head.steps.last()), head.steps)
        assertTrue(fs.files.keys.none { it.startsWith(History.stepDir(two[0]) + "/") })
        // A step bigger than the whole budget is still kept: the last edit can always be undone.
        cut(fs, 0, 3)
        assertEquals(1, History.readHead(fs)!!.steps.size)
        // And an edit that parks nothing does not push it out after all.
        hold(fs, 0, 3)
        assertEquals(2, History.readHead(fs)!!.steps.size)
        assertTrue(shoot(fs, "P9"))
        assertEquals(3, History.readHead(fs)!!.steps.size)
        repeat(3) { moved(undo(fs)) }
        assertEquals((4..8).map { "P$it" }, pics(fs))
    }

    @Test fun `a shot written down after it lands is undone and redone like any edit`() {
        val fs = MemFs(film(3))
        assertTrue(shoot(fs, "P4"))
        assertTrue(shoot(fs, "P5"))
        assertEquals(History.Kind.SHOT, History.state(fs).undo?.kind)
        assertEquals(listOf(5, 5), History.state(fs).undo?.args)
        moved(undo(fs))
        assertEquals((1..4).map { "P$it" }, pics(fs))
        assertEquals(History.Kind.SHOT, History.state(fs).redo?.kind)
        moved(undo(fs))
        moved(redo(fs))
        moved(redo(fs))
        assertEquals((1..5).map { "P$it" }, pics(fs))
        checkWhole("shots redone", fs.files)
        // Recording twice writes nothing the second time and lets nothing go.
        assertTrue(!History.recordGrowth(fs, History.Kind.SHOT, holdsOf(fs), metaOf(fs), added = 1))
        assertEquals(2, History.readHead(fs)!!.steps.size)
    }

    @Test fun `a shot that landed but was never written down is written down on the next open`() {
        val fs = MemFs(film(3))
        delete(fs, 0)
        addFrame(fs.files, "frame_0003.jpg".removeSuffix(".jpg"), "P7")
        commitTo(fs)(holdsOf(fs) + holdOf("P7"), metaOf(fs) + FrameMeta(label = "P7"))
        // Killed here: the frame and its timing are in, the history does not know.
        assertEquals(History.State(null, null), History.state(fs))
        reopen(fs)
        assertEquals(History.Kind.ADDED, History.state(fs).undo?.kind)
        moved(undo(fs))
        assertEquals(listOf("P2", "P3"), pics(fs))
        moved(undo(fs))
        assertEquals(listOf("P1", "P2", "P3"), pics(fs))
    }

    @Test fun `a history that no longer describes the film touches nothing`() {
        val fs = MemFs(film(4))
        delete(fs, 1)
        // Something that keeps no history takes a frame out.
        fs.files.remove("frame_0003.jpg"); fs.files.remove("frame_0003.dng")
        fs.files.remove(".thumbs/frame_0003.jpg"); fs.files.remove(".originals/frame_0003.jpg")
        val before = fs.files.toMap()
        assertEquals(History.Walk.Stale, undo(fs))
        assertEquals("a stale undo moved something", before, fs.files.toMap())
        assertEquals(History.State(null, null), History.state(fs))
        // On the next open it starts again from the film as it is.
        History.sync(fs, holdsOf(fs), metaOf(fs))
        assertEquals(History.Head(emptyList(), 0, 2), History.readHead(fs))
        assertTrue(fs.files.keys.none { it.startsWith(History.DIR + "/s") })
    }

    @Test fun `a parked frame gone missing is refused before anything moves`() {
        val fs = MemFs(film(4))
        delete(fs, 1)
        val id = History.readHead(fs)!!.steps.last()
        fs.files.remove("${History.outSide(id)}/0001.jpg")
        val before = fs.files.toMap()
        assertEquals(History.Walk.Stale, undo(fs))
        assertEquals(before, fs.files.toMap())
    }

    // ------------------------------------------------------------- kills

    /**
     * Kill [op] before each of its steps, reopen (itself killed at each of its steps
     * in turn), and check: the film is whole, it is the state before or after [op]
     * and the head says which, and walking the whole history back and forward again
     * gives exactly the films it should -- so nothing the history can reach was lost.
     *
     * [timeline] is the films of the history before [op], oldest first, and where in
     * it the film stands; [after] the same once [op] has happened.
     */
    private fun killEverywhere(
        name: String,
        start: () -> MemFs,
        op: (MemFs) -> Unit,
        before: Pair<List<List<String>>, Int>,
        after: Pair<List<List<String>>, Int>,
    ) {
        fun verify(what: String, fs: MemFs) {
            checkWhole(what, fs.files)
            val now = state(fs)
            val (line, pos) = when (now) {
                after.first[after.second] -> after
                before.first[before.second] -> before
                else -> { fail("$what: the film $now is neither before nor after"); return }
            }
            val head = History.readHead(fs)
            assertNotNull("$what: no head", head)
            assertEquals("$what: the head is at the wrong step", pos, head!!.pos)
            assertEquals("$what: the head names the wrong number of steps", line.size - 1, head.steps.size)
            // Walk it: all the way back, all the way forward.
            for (i in pos - 1 downTo 0) {
                moved(undo(fs))
                checkWhole("$what, undone to $i", fs.files)
                assertEquals("$what, undone to $i", line[i], state(fs))
            }
            assertEquals("$what: more to undo than there should be", History.Walk.Nothing, undo(fs))
            for (i in 1 until line.size) {
                moved(redo(fs))
                checkWhole("$what, redone to $i", fs.files)
                assertEquals("$what, redone to $i", line[i], state(fs))
            }
            assertEquals("$what: more to redo than there should be", History.Walk.Nothing, redo(fs))
        }

        val clean = start()
        val baseline = clean.steps
        op(clean)
        val opSteps = clean.steps - baseline
        verify("$name, uninterrupted", clean)
        for (k in 0..opSteps) {
            val fs = start()
            fs.killAt = fs.steps + k
            try { op(fs) } catch (_: Killed) {}
            val afterFirst = fs.files.toMap()
            fs.killAt = Int.MAX_VALUE
            reopen(fs)
            verify("$name, killed before step $k", fs)
            var m = 0
            while (true) {
                val again = MemFs(afterFirst.toMutableMap()).apply { killAt = m }
                val finished = try { reopen(again); true } catch (_: Killed) { false }
                again.killAt = Int.MAX_VALUE
                if (!finished) reopen(again)
                verify("$name, killed before step $k, reopen killed before step $m", again)
                if (finished) break
                m++
            }
        }
    }

    /** A film with a short history behind it: a delete, then a paste. */
    private fun withHistory(): MemFs = MemFs(film(6)).also { fs ->
        delete(fs, 1)
        paste(fs, 2, listOf("N1", "N2"))
    }

    private fun timeline(): List<List<String>> {
        val fs = MemFs(film(6))
        val out = mutableListOf(state(fs))
        delete(fs, 1); out += state(fs)
        paste(fs, 2, listOf("N1", "N2")); out += state(fs)
        return out
    }

    /** [op]'s new film, worked out on a clean copy. */
    private fun afterOp(start: () -> MemFs, op: (MemFs) -> Unit): List<String> = start().also(op).let { state(it) }

    private fun killNewEdit(name: String, op: (MemFs) -> Unit) {
        val line = timeline()
        killEverywhere(name, ::withHistory, op, line to 2, (line + listOf(afterOp(::withHistory, op))) to 3)
    }

    @Test fun `a delete survives a kill at every step, and so does its history`() =
        killNewEdit("delete") { delete(it, 3) }

    @Test fun `a cut survives a kill at every step, and so does its history`() =
        killNewEdit("cut") { cut(it, 1, 3) }

    @Test fun `a paste survives a kill at every step, and so does its history`() =
        killNewEdit("paste") { paste(it, 0, listOf("N3", "N4")) }

    @Test fun `a range move survives a kill at every step, and so does its history`() =
        killNewEdit("range move") { moveRange(it, 0, 1, 3) }

    @Test fun `a reshoot survives a kill at every step, and so does its history`() =
        killNewEdit("reshoot") { reshoot(it, 2, "N6") }

    @Test fun `a hold change survives a kill at every step, and so does its history`() =
        killNewEdit("hold") { hold(it, 2, 6) }

    @Test fun `an undo survives a kill at every step`() {
        val line = timeline()
        killEverywhere("undo of a paste", ::withHistory, { undo(it) }, line to 2, line to 1)
    }

    @Test fun `an undo of a delete survives a kill at every step`() {
        val line = timeline()
        val start = { withHistory().also { undo(it) } }
        killEverywhere("undo of a delete", start, { undo(it) }, line to 1, line to 0)
    }

    @Test fun `a redo survives a kill at every step`() {
        val line = timeline()
        val start = { withHistory().also { undo(it); undo(it) } }
        killEverywhere("redo of a delete", start, { redo(it) }, line to 0, line to 1)
        val start2 = { withHistory().also { undo(it) } }
        killEverywhere("redo of a paste", start2, { redo(it) }, line to 1, line to 2)
    }

    @Test fun `a new edit after an undo survives a kill at every step, and clears the redo side`() {
        val line = timeline()
        val start = { withHistory().also { undo(it) } }
        val op = { fs: MemFs -> moveRange(fs, 0, 0, 2); Unit }
        val next = line.take(2) + listOf(afterOp(start, op))
        killEverywhere("edit after undo", start, op, line to 1, next to 2)
    }

    @Test fun `a shot survives a kill at every step, and so does its history`() {
        val line = timeline()
        val op = { fs: MemFs -> shoot(fs, "P9"); Unit }
        // The frame lands first, without a plan: a kill after that and before it is
        // written down still leaves it in the film, and the next open writes it down.
        val start = { withHistory() }
        val landed = afterOp(start, op)
        killEverywhere("shot", { start().also { fs ->
            // The landing itself is not this test's business; only what follows it.
            addFrame(fs.files, "frame_%04d".format(pics(fs).size + 1), "P9")
            commitTo(fs)(holdsOf(fs) + holdOf("P9"), metaOf(fs) + FrameMeta(label = "P9"))
        } }, { fs -> History.recordGrowth(fs, History.Kind.SHOT, holdsOf(fs), metaOf(fs), added = 1) },
            (line + listOf(landed)) to 3, (line + listOf(landed)) to 3)
    }

    @Test fun `a head that could not be written keeps the plan, and the next open writes it`() {
        val fs = MemFs(film(5))
        delete(fs, 1)
        val before = state(fs)
        fs.failWrites = History.HEAD
        assertEquals(Reorder.Outcome.TimingPending, delete(fs, 0))
        assertTrue("the plan stays as the record of the head", fs.exists(Reorder.PLAN))
        assertEquals("the old head stays", 1, History.readHead(fs)!!.steps.size)
        // Nothing is decided over a plan: no collecting of the step it parked.
        History.collect(fs)
        fs.failWrites = null
        reopen(fs)
        checkWhole("after the reopen", fs.files)
        assertEquals(2, History.readHead(fs)!!.steps.size)
        moved(undo(fs))
        assertEquals(before, state(fs))
        moved(undo(fs))
        assertEquals(film(5).let { stated(it) }, state(fs))
    }

    /**
     * The app's timing write settles the plan as soon as timing.txt lands. With the
     * head not written, that must not take the plan with it: it is the only record
     * of the step just made.
     */
    @Test fun `a timing write that settles does not drop a plan whose head was not written`() {
        val fs = MemFs(film(5))
        val order = Clip.identity(5).toMutableList().also { it[1] = 2; it[2] = 1 }
        val h = holdsOf(fs)
        val m = metaOf(fs)
        val settling = { holds: List<Int>, meta: List<FrameMeta> ->
            commitTo(fs)(holds, meta).also { if (it) Reorder.settle(fs) }
        }
        fs.failWrites = History.HEAD
        val out = History.edit(fs, History.What(History.Kind.MOVE_FRAME), order, h, m,
            Clip.holdsAfter(order, h, emptyList()), FrameData.after(order, m, emptyList()), settling)
        assertEquals(Reorder.Outcome.TimingPending, out)
        assertTrue("the plan stays as the record of the head", fs.exists(Reorder.PLAN))
        // A later save of the timing alone does not let it go either.
        Reorder.settle(fs)
        assertTrue(fs.exists(Reorder.PLAN))
        fs.failWrites = null
        assertTrue(History.settlePending(fs, commitTo(fs)))
        assertEquals(1, History.readHead(fs)!!.steps.size)
        moved(undo(fs))
        assertEquals(stated(film(5)), state(fs))
    }

    /**
     * The head refused once, the timing written: the plan stays. A shot appended next
     * saves the timing, and that save writes the head and lets the plan go, so the
     * longer film is not held against a plan one frame short and the shot is recorded.
     */
    @Test fun `a head written late by the next timing save lets a shot appended after it be recorded`() {
        val fs = MemFs(film(5))
        val order = Clip.identity(5).toMutableList().also { it[1] = 2; it[2] = 1 }
        val h = holdsOf(fs)
        val m = metaOf(fs)
        val settling = { holds: List<Int>, meta: List<FrameMeta> ->
            commitTo(fs)(holds, meta).also { if (it) Reorder.settle(fs) }
        }
        fs.failWrites = History.HEAD
        val out = History.edit(fs, History.What(History.Kind.MOVE_FRAME), order, h, m,
            Clip.holdsAfter(order, h, emptyList()), FrameData.after(order, m, emptyList()), settling)
        assertEquals(Reorder.Outcome.TimingPending, out)
        assertTrue(fs.exists(Reorder.PLAN))
        fs.failWrites = null
        // The animator shoots: the picture lands, then the timing is saved.
        addFrame(fs.files, "frame_0006", "P6")
        settling(holdsOf(fs) + holdOf("P6"), metaOf(fs) + FrameMeta(label = "P6"))
        assertTrue("the plan went once its head was written", !fs.exists(Reorder.PLAN))
        assertEquals(1, History.readHead(fs)!!.steps.size)
        assertTrue(History.recordGrowth(fs, History.Kind.SHOT, holdsOf(fs), metaOf(fs), added = 1))
        assertEquals(Reorder.Recovery.NothingToDo, Reorder.recover(fs))
        assertEquals(2, History.readHead(fs)!!.steps.size)
    }

    @Test fun `an edit left pending is finished before the next, which then goes ahead`() {
        val fs = MemFs(film(5))
        fs.failWrites = History.HEAD
        assertEquals(Reorder.Outcome.TimingPending, delete(fs, 4))
        fs.failWrites = null
        // An edit handed straight over a pending plan refuses, and touches nothing.
        val files = fs.files.toMap()
        assertTrue(hold(fs, 0, 99) is Reorder.Outcome.Failed)
        assertEquals(files, fs.files.toMap())
        // Settled first, as the app does before it stages anything, it goes ahead.
        assertTrue(History.settlePending(fs, commitTo(fs)))
        assertEquals(Reorder.Outcome.Done, hold(fs, 0, 99))
        checkWhole("after both", fs.files)
        assertEquals(2, History.readHead(fs)!!.steps.size)
        moved(undo(fs))
        moved(undo(fs))
        assertEquals(stated(film(5)), state(fs))
        // And an undo settles it by itself.
        fs.failWrites = History.HEAD
        redo(fs)
        fs.failWrites = null
        assertTrue(fs.exists(Reorder.PLAN))
        moved(undo(fs))
        assertEquals(stated(film(5)), state(fs))
        checkWhole("after the undo", fs.files)
    }

    // ------------------------------------------------- an older build's trash

    /** A delete as 0.27.0 made it: the frame to .trash/, with its place, hold and data. */
    private fun oldDelete(fs: MemFs, idx: Int) {
        val p = Reorder.prepareDelete(fs, idx, holdsOf(fs), metaOf(fs))!!
        assertEquals(Reorder.Outcome.Done,
            Reorder.apply(fs, p.order, p.holds, p.meta, removedTo = Reorder.TRASH, commit = commitTo(fs)))
    }

    private val TRASHED = listOf("index", "hold", "meta", "frame.jpg", "frame.dng", "original.jpg")
        .map { "${Reorder.TRASH}/$it" }

    private fun trashEmpty(fs: MemFs) = TRASHED.none { it in fs.files }

    @Test fun `a frame an older build deleted is taken into the history, and Undo brings it back`() {
        val fs = MemFs(film(6))
        oldDelete(fs, 2)                                // P3: a raw and a backup
        val after = state(fs)
        assertTrue(Reorder.TRASH + "/frame.jpg" in fs.files)
        reopen(fs)
        checkWhole("after the reopen", fs.files)
        assertEquals("the film itself does not change", after, state(fs))
        assertTrue("the trash is emptied: ${fs.files.keys.filter { it in TRASHED }}", trashEmpty(fs))
        assertEquals(History.What(History.Kind.DELETE, listOf(3)), History.state(fs).undo)
        moved(undo(fs))
        checkWhole("after Undo", fs.files)
        assertEquals(stated(film(6)), state(fs))
        moved(redo(fs))
        checkWhole("after Redo", fs.files)
        assertEquals(after, state(fs))
        // Taken in once: opening again finds nothing more to take in.
        reopen(fs)
        assertEquals(1, History.readHead(fs)!!.steps.size)
        moved(undo(fs))
        assertEquals(stated(film(6)), state(fs))
        assertEquals(History.Walk.Nothing, undo(fs))
    }

    @Test fun `a frame from an older trash goes back at the end when its place is past the film, or not recorded`() {
        for (index in listOf("9", null)) {
            val fs = MemFs(film(6))
            oldDelete(fs, 4)                            // P5
            if (index == null) fs.files.remove("${Reorder.TRASH}/index") else fs.files["${Reorder.TRASH}/index"] = index
            reopen(fs)
            assertEquals(History.What(History.Kind.DELETE, listOf(6)), History.state(fs).undo)
            moved(undo(fs))
            checkWhole("index $index", fs.files)
            assertEquals(listOf("P1", "P2", "P3", "P4", "P6", "P5"), pics(fs))
            assertEquals("P5:${holdOf("P5")}", state(fs).last())
        }
    }

    @Test fun `under a history already there, an older trash becomes the oldest step`() {
        for (undone in 0..2) {
            val fs = withHistory()                      // a delete, then a paste
            repeat(undone) { moved(undo(fs)) }
            val now = state(fs)
            // What 0.27.0 left: a frame deleted before any of it.
            fs.files["${Reorder.TRASH}/frame.jpg"] = "jpg:P9"
            fs.files["${Reorder.TRASH}/frame.dng"] = "dng:P9"
            fs.files["${Reorder.TRASH}/original.jpg"] = "orig:P9"
            fs.files["${Reorder.TRASH}/index"] = "0"
            fs.files["${Reorder.TRASH}/hold"] = "${holdOf("P9")}"
            fs.files["${Reorder.TRASH}/meta"] = FrameData.encode(0, FrameMeta(label = "P9"))!!
            reopen(fs)
            checkWhole("$undone undone", fs.files)
            assertEquals(now, state(fs))
            assertTrue(trashEmpty(fs))
            val head = History.readHead(fs)!!
            assertEquals(3, head.steps.size)
            assertEquals(3 - undone, head.pos)
            // All the way back: the paste, the delete, and then the older trash.
            repeat(3 - undone) { moved(undo(fs)); checkWhole("$undone undone, walking back", fs.files) }
            assertEquals(listOf("P9") + (1..6).map { "P$it" }, pics(fs))
            assertEquals(History.Walk.Nothing, undo(fs))
            // And forward again, past where it stood, to the end.
            repeat(3) { moved(redo(fs)); checkWhole("$undone undone, walking forward", fs.files) }
            assertEquals(History.Walk.Nothing, redo(fs))
            assertEquals(pics(withHistory()), pics(fs))
        }
    }

    @Test fun `an older trash that cannot be taken in stays as it was`() {
        val fs = MemFs(film(6))
        oldDelete(fs, 2)
        val trash = fs.files.filterKeys { it in TRASHED }
        fs.failCopies = true
        reopen(fs)
        assertEquals("a copy refused: the trash stays", trash, fs.files.filterKeys { it in TRASHED })
        assertTrue("and no step is left", fs.list(History.DIR).none { it.startsWith("s") })
        fs.failCopies = false
        fs.failWrites = History.HEAD
        reopen(fs)
        assertEquals("the head refused: the trash stays", trash, fs.files.filterKeys { it in TRASHED })
        assertTrue("and no step is left", fs.list(History.DIR).none { it.startsWith("s") })
        fs.failWrites = null
        reopen(fs)
        assertTrue(trashEmpty(fs))
        moved(undo(fs))
        assertEquals(stated(film(6)), state(fs))
    }

    @Test fun `taking in an older trash survives a kill at every step`() {
        val start = { MemFs(film(6)).also { oldDelete(it, 2) } }
        val line = listOf(stated(film(6)), start().let { state(it) })
        killEverywhere("taking in the trash", start, { reopen(it) }, line to 1, line to 1)
        // And whatever the kill, the trash ends up empty and the frame in one step only.
        val clean = start()
        val baseline = clean.steps
        reopen(clean)
        for (k in 0..(clean.steps - baseline)) {
            val fs = start()
            fs.killAt = fs.steps + k
            try { reopen(fs) } catch (_: Killed) {}
            fs.killAt = Int.MAX_VALUE
            reopen(fs)
            assertTrue("killed before step $k: trash left ${fs.files.keys.filter { it in TRASHED }}", trashEmpty(fs))
            assertEquals("killed before step $k", 1, History.readHead(fs)!!.steps.size)
            assertEquals("killed before step $k: step folders ${fs.list(History.DIR)}",
                1, fs.list(History.DIR).count { it.startsWith("s") })
            moved(undo(fs))
            checkWhole("killed before step $k, undone", fs.files)
            assertEquals(stated(film(6)), state(fs))
        }
    }

    // ------------------------------------------------------------- kept cuts (Cut back, 12-14)

    private fun cutBack(fs: MemFs, keep: Int): Reorder.Outcome {
        val h = holdsOf(fs)
        val m = metaOf(fs)
        return History.edit(fs, History.What(History.Kind.CUT_BACK, listOf(keep, h.size)), (0 until keep).toList(),
            h, m, h.take(keep), m.take(keep), commitTo(fs), at = 5L)
    }

    private fun bringBack(fs: MemFs, cut: History.Cut): Reorder.Outcome {
        val h = holdsOf(fs)
        val m = metaOf(fs)
        val at = minOf(cut.after, h.size)
        val order = (0 until at).toList() + (1..cut.count).map { -it }
        return History.edit(fs, History.What(History.Kind.CUT_SWAP, listOf(at, cut.count, h.size - at)), order,
            h, m, h.take(at) + cut.holds, m.take(at) + cut.meta, commitTo(fs), take = cut.id)
    }

    /** The kept cuts, newest first, each as the pictures it holds. */
    private fun cutsOf(fs: MemFs) = History.cuts(fs).map { c -> c.meta.map { it.label } }

    private fun labels(vararg k: Int) = k.map { "P$it" }

    @Test fun `cut back sets the later frames aside as a kept cut, and undo and redo move it`() {
        val fs = MemFs(film(6))
        assertEquals(Reorder.Outcome.Done, cutBack(fs, 3))
        checkWhole("cut back", fs.files)
        assertEquals(labels(1, 2, 3), pics(fs))
        assertEquals(listOf(labels(4, 5, 6)), cutsOf(fs))
        val cut = History.cuts(fs).single()
        assertEquals(3, cut.after)
        assertEquals(5L, cut.at)
        assertEquals(labels(4, 5, 6).map { holdOf(it) }, cut.holds)
        assertEquals(History.Kind.CUT_BACK, History.state(fs).undo?.kind)
        moved(undo(fs))
        checkWhole("cut back undone", fs.files)
        assertEquals(labels(1, 2, 3, 4, 5, 6), pics(fs))
        assertEquals(emptyList<List<String>>(), cutsOf(fs))
        moved(redo(fs))
        assertEquals(listOf(labels(4, 5, 6)), cutsOf(fs))
        // Nothing after the last frame: a cut back there takes nothing aside, and keeps no cut.
        val whole = MemFs(film(3))
        cutBack(whole, 3)
        assertEquals(emptyList<List<String>>(), cutsOf(whole))
    }

    @Test fun `bringing a cut back swaps it with the frames shot since, with their raws, backups and holds`() {
        val fs = MemFs(film(6))
        cutBack(fs, 3)
        assertTrue(shoot(fs, "P7"))
        assertTrue(shoot(fs, "P8"))
        assertEquals(labels(1, 2, 3, 7, 8), pics(fs))
        assertEquals(Reorder.Outcome.Done, bringBack(fs, History.cuts(fs).single()))
        checkWhole("brought back", fs.files)
        assertEquals(labels(1, 2, 3, 4, 5, 6), pics(fs))
        assertEquals(labels(1, 2, 3, 4, 5, 6).map { holdOf(it) }, holdsOf(fs))
        assertEquals(listOf(labels(7, 8)), cutsOf(fs))
        assertEquals(3, History.cuts(fs).single().after)
        // And back again, any number of times: two versions of the same moment.
        bringBack(fs, History.cuts(fs).single())
        assertEquals(labels(1, 2, 3, 7, 8), pics(fs))
        assertEquals(listOf(labels(4, 5, 6)), cutsOf(fs))
        // Undo walks every swap back, the cut each time back in its own place.
        moved(undo(fs))
        assertEquals(labels(1, 2, 3, 4, 5, 6), pics(fs))
        assertEquals(listOf(labels(7, 8)), cutsOf(fs))
        moved(undo(fs))
        checkWhole("swap undone", fs.files)
        assertEquals(labels(1, 2, 3, 7, 8), pics(fs))
        assertEquals(listOf(labels(4, 5, 6)), cutsOf(fs))
        repeat(3) { moved(undo(fs)) }
        assertEquals(labels(1, 2, 3, 4, 5, 6), pics(fs))
        assertEquals(emptyList<List<String>>(), cutsOf(fs))
        assertEquals(History.Walk.Nothing, undo(fs))
        repeat(5) { moved(redo(fs)) }
        checkWhole("all redone", fs.files)
        assertEquals(labels(1, 2, 3, 7, 8), pics(fs))
        assertEquals(listOf(labels(4, 5, 6)), cutsOf(fs))
    }

    @Test fun `with nothing shot since, bringing a cut back only brings it back`() {
        val fs = MemFs(film(5))
        cutBack(fs, 2)
        bringBack(fs, History.cuts(fs).single())
        checkWhole("brought back", fs.files)
        assertEquals(labels(1, 2, 3, 4, 5), pics(fs))
        assertEquals(emptyList<List<String>>(), cutsOf(fs))
    }

    @Test fun `several cuts are kept side by side, newest first`() {
        val fs = MemFs(film(6))
        cutBack(fs, 4)
        cutBack(fs, 2)
        assertEquals(listOf(labels(3, 4), labels(5, 6)), cutsOf(fs))
        // The older one comes back after its own frame, as far as the film now reaches.
        bringBack(fs, History.cuts(fs).last())
        assertEquals(labels(1, 2, 5, 6), pics(fs))
        assertEquals(listOf(labels(3, 4)), cutsOf(fs))
    }

    @Test fun `a cut that is not all there is not offered, and is not brought back`() {
        val fs = MemFs(film(5))
        cutBack(fs, 2)
        val cut = History.cuts(fs).single()
        fs.files.remove("${History.outSide(cut.id)}/0002.jpg")
        assertEquals(emptyList<History.Cut>(), History.cuts(fs))
        val before = fs.files.toMap()
        assertTrue(bringBack(fs, cut) is Reorder.Outcome.Failed)
        assertEquals(before, fs.files.toMap())
    }

    @Test fun `a kept cut outlives its step falling off the end, and still comes back and goes again`() {
        val fs = MemFs(film(5))
        cutBack(fs, 2)
        val id = History.cuts(fs).single().id
        repeat(History.DEPTH + 2) { hold(fs, 0, 2 + it % 3) }
        assertTrue(id !in History.readHead(fs)!!.steps)
        assertEquals(listOf(labels(3, 4, 5)), cutsOf(fs))
        shoot(fs, "P9")
        bringBack(fs, History.cuts(fs).single())
        checkWhole("brought back", fs.files)
        assertEquals(labels(1, 2, 3, 4, 5), pics(fs))
        assertEquals(listOf(labels(9)), cutsOf(fs))
        // Its own step is out of the history, but bringing it back is not: undo puts it
        // back in its place, which was kept for that.
        moved(undo(fs))
        checkWhole("swap undone", fs.files)
        assertEquals(labels(1, 2, 9), pics(fs))
        assertEquals(listOf(labels(3, 4, 5)), cutsOf(fs))
    }

    @Test fun `a kept cut does not count against the history's disk budget`() {
        val fs = MemFs(film(6)).apply { bytesPerFile = History.BUDGET_BYTES / 8 }
        cutBack(fs, 1)
        val id = History.cuts(fs).single().id
        // A delete parks about a quarter of the budget: the cut's five frames would
        // have pushed the steps under it out, had they been counted.
        delete(fs, 0)
        assertEquals(listOf(id, History.readHead(fs)!!.steps.last()), History.readHead(fs)!!.steps)
    }

    @Test fun `forgetting a cut ends the history at it, and clears a redo that would bring it back`() {
        val fs = MemFs(film(5))
        cutBack(fs, 2)
        shoot(fs, "P7")
        val cut = History.cuts(fs).single()
        assertTrue(History.forgetUpTo(fs, cut.id))
        assertEquals(1, History.readHead(fs)!!.steps.size)
        moved(undo(fs))
        assertEquals(History.Walk.Nothing, undo(fs))

        val fs2 = MemFs(film(5))
        cutBack(fs2, 2)
        shoot(fs2, "P7")
        bringBack(fs2, History.cuts(fs2).single())
        moved(undo(fs2))
        val again = History.cuts(fs2).single()
        assertEquals(labels(3, 4, 5), again.meta.map { it.label })
        assertTrue(History.forgetUpTo(fs2, again.id))
        assertEquals(History.Walk.Nothing, redo(fs2))
        assertEquals(History.Kind.SHOT, History.state(fs2).undo?.kind)
    }

    @Test fun `a cut back survives a kill at every step, and so does its history`() =
        killNewEdit("cut back") { cutBack(it, 2) }

    private fun cutThenShot(): MemFs = withHistory().also { cutBack(it, 3); shoot(it, "P9") }

    private fun cutLine(): List<List<String>> {
        val fs = withHistory()
        val out = timeline().toMutableList()
        cutBack(fs, 3); out += state(fs)
        shoot(fs, "P9"); out += state(fs)
        return out
    }

    @Test fun `bringing a cut back survives a kill at every step, and so does its history`() {
        val line = cutLine()
        val op = { fs: MemFs -> bringBack(fs, History.cuts(fs).single()); Unit }
        killEverywhere("bring back", ::cutThenShot, op, line to 4, (line + listOf(afterOp(::cutThenShot, op))) to 5)
    }

    @Test fun `undoing a cut brought back survives a kill at every step`() {
        val op = { fs: MemFs -> bringBack(fs, History.cuts(fs).single()); Unit }
        val line = cutLine() + listOf(afterOp(::cutThenShot, op))
        killEverywhere("undo of bring back", { cutThenShot().also(op) }, { undo(it) }, line to 5, line to 4)
    }

    // ------------------------------------------------------------- reverse (12-15)

    @Test fun `a run reversed in place survives a kill at every step, and so does its history`() =
        killNewEdit("reverse") { edit(it, PickOrders.reverse(pics(it).size, listOf(1, 2, 3)), kind = History.Kind.REVERSE) }

    @Test fun `a reversed copy survives a kill at every step, and so does its history`() =
        killNewEdit("reversed copy") { fs ->
            val (order, sources) = PickOrders.reversedCopy(pics(fs).size, listOf(1, 2, 3))
            edit(fs, order, sources.map { pics(fs)[it] }, History.Kind.REVERSE_COPY)
        }

    @Test fun `every narration line a step names is found, and a step that cannot be read finds none`() {
        val fs = MemFs(film(3))
        assertEquals(emptySet<Int>(), History.voicesNamed(fs))
        val h = holdsOf(fs)
        val m = metaOf(fs).toMutableList().also { it[1] = it[1].copy(voice = 4) }
        val order = Clip.orderAfterDelete(3, 1, 1)
        val out = History.edit(fs, History.What(History.Kind.DELETE), order, h, m,
            Clip.holdsAfter(order, h, emptyList()), FrameData.after(order, m, emptyList()), commitTo(fs))
        assertEquals(Reorder.Outcome.Done, out)
        // The deleted frame's line is named by the step that can bring it back.
        assertEquals(setOf(4), History.voicesNamed(fs))
        val step = fs.files.keys.first { it.endsWith("/step") }
        fs.files[step] = "damaged"
        assertNull(History.voicesNamed(fs))
    }

    @Test fun `Undo lands on the frame an edit names, and a flicker match names none`() {
        assertEquals(12, History.landing(History.What(History.Kind.DELETE, listOf(12))))
        assertEquals(4, History.landing(History.What(History.Kind.PASTE, listOf(4, 6))))
        assertNull(History.landing(History.What(History.Kind.FLICKER, listOf(7))))
        assertNull(History.landing(History.What(History.Kind.FLICKER_UNDO, listOf(7))))
        // A retake's kinds keep a 0-based first position.
        assertEquals(5, History.landing(History.What(History.Kind.TAKE_OUT, listOf(4, 3, 20))))
        assertEquals(5, History.landing(History.What(History.Kind.TAKE_SWAP, listOf(4, 3, 3))))
        assertNull(History.landing(History.What(History.Kind.HOLD)))
    }

    // ------------------------------------------------------------- a hold released (12-19)

    /** A film with a history and a kept cut, before the edit whose plan is lost. */
    private fun beforeLostPlan(): MemFs = withHistory().also { assertEquals(Reorder.Outcome.Done, cutBack(it, 6)) }

    /** Every picture kept anywhere -- frames, raws, backups, passes, parks -- counted. Thumbnails are a cache. */
    private fun everyPicture(files: Map<String, String>): Map<String, Int> =
        files.values.filter { v -> listOf("jpg:", "dng:", "orig:", "dark:", "bright:").any { v.startsWith(it) } }
            .groupingBy { it }.eachCount()

    /** A frame's own files, under its frame_ name, wherever they sit beside the film. */
    private fun frameFiles(files: Map<String, String>): Map<String, String> =
        files.filterKeys { k ->
            k.substringAfterLast('/').startsWith("frame_") && !k.startsWith(History.DIR) && !k.startsWith(".released")
        }

    /**
     * Every film a lost plan holds: an edit (a delete unless told otherwise) killed at
     * each step once it has placed a frame, and its plan then found unreadable, or
     * gone altogether when [gone], as a power cut can leave it.
     */
    private fun heldFilms(gone: Boolean = false, edit: (MemFs) -> Unit = { delete(it, 0) }): List<MemFs> {
        val out = mutableListOf<MemFs>()
        var k = 0
        while (true) {
            val fs = beforeLostPlan()
            fs.killAt = fs.steps + k
            val finished = try { edit(fs); true } catch (_: Killed) { false }
            if (finished) break
            fs.killAt = Int.MAX_VALUE
            if (Reorder.PLAN in fs.files) {
                if (gone) fs.files.remove(Reorder.PLAN) else fs.files[Reorder.PLAN] = ""
                if (Reorder.recover(MemFs(fs.files.toMutableMap())) == Reorder.Recovery.Held) out += fs
            }
            k++
        }
        return out
    }

    /** Films held by a paste killed part way: pictures still under new_ names, the only copies of the shots. */
    private fun heldPastes(gone: Boolean = false): List<MemFs> =
        heldFilms(gone) { paste(it, 1, listOf("N3", "N4")) }.also { held ->
            assertTrue("no paste left a film held with new_ names",
                held.any { fs -> fs.files.keys.any { it.substringAfterLast('/').startsWith("new_") } })
        }

    @Test fun `a film held by a plan that cannot be read is released as it lies, and nothing is deleted`() {
        val cuts = cutsOf(beforeLostPlan())
        assertTrue("the film has a kept cut to keep", cuts.isNotEmpty())
        val held = heldFilms()
        assertTrue("no kill left a film held", held.isNotEmpty())
        for ((i, fs) in held.withIndex()) {
            val what = "held film $i"
            val before = fs.files.toMap()
            assertTrue("$what: unreadable", Reorder.planUnreadable(fs))
            assertTrue("$what: not released", Reorder.releaseHold(fs, ".released/1"))
            assertTrue("$what: the plan is still there", Reorder.PLAN !in fs.files)
            assertEquals("$what: a frame's file was touched", frameFiles(before), frameFiles(fs.files))
            assertEquals("$what: the timing changed", before["timing"], fs.files["timing"])
            assertEquals("$what: a picture was lost", everyPicture(before), everyPicture(fs.files))
            assertTrue("$what: something is still staged", !Reorder.staged(fs))
            assertTrue("$what: a staged picture was not set aside",
                before.keys.filter { it.substringAfterLast('/').let { n -> n.startsWith("src_") || n.startsWith("new_") } }
                    .all { fs.files[".released/1/$it"] == before[it] })
            for ((k, v) in BYSTANDERS) assertEquals("$what: $k was touched", v, fs.files[k])
            val n = picturesAt(fs.files).size
            assertEquals("$what: the history did not start again", History.Head(emptyList(), 0, n), History.readHead(fs))
            assertEquals("$what: the kept cut", cuts, cutsOf(fs))
            assertEquals("$what: nothing to undo", History.Walk.Nothing, History.undo(fs, commitTo(fs)))

            // And it works as any film does: opened, then a shot that is written down and taken back.
            assertEquals("$what: the open", Reorder.Recovery.NothingToDo, Reorder.recover(fs))
            assertEquals("$what: the sync", History.Sync.NOTHING, History.sync(fs, holdsOf(fs), metaOf(fs)))
            assertEquals("$what: a picture was lost on the open", everyPicture(before), everyPicture(fs.files))
            // Past the last name on disk, as the app numbers a shot: the film may have a gap.
            val at = Projects.appendNumber(fs.files.keys.filter { !it.contains('/') && it.startsWith("frame_") && it.endsWith(".jpg") }, n)
            addFrame(fs.files, "frame_%04d".format(at), "N9")
            assertTrue("$what: the shot was not written down",
                History.recordGrowth(fs, History.Kind.SHOT, List(n + 1) { 1 }, List(n + 1) { FrameMeta.NONE }))
            assertTrue("$what: the shot could not be undone", History.undo(fs, commitTo(fs)) is History.Walk.Moved)
            assertEquals("$what: the undo", n, picturesAt(fs.files).size)
            assertTrue("$what: the shot is not in the film", "N9" !in picturesAt(fs.files))
        }
    }

    @Test fun `a film whose plan can be read, or that has none, is not released`() {
        val fs = MemFs(film(4))
        val before = fs.files.toMap()
        assertTrue(!Reorder.releaseHold(fs, ".released/1"))
        fs.files[Reorder.PLAN] = Clip.encodePlan(Clip.identity(4), listOf(1, 1, 1, 1), List(4) { FrameMeta.NONE })
        assertTrue(!Reorder.releaseHold(fs, ".released/1"))
        assertEquals(before + (Reorder.PLAN to fs.files.getValue(Reorder.PLAN)), fs.files.toMap())
    }

    @Test fun `a release killed at any step loses nothing, and the next open or another release ends the hold`() {
        killReleases("held film", heldFilms())
    }

    @Test fun `a held paste's release killed at any step loses no shot, whatever order the folders list in`() {
        killReleases("held paste", heldPastes())
        killReleases("held paste, listed backwards", heldPastes(), reverse = true)
    }

    @Test fun `a film held with its plan gone altogether is refused shots and released as it lies`() {
        val held = heldFilms(gone = true) + heldPastes(gone = true)
        assertTrue("no kill left a film held without a plan", held.isNotEmpty())
        // Each is released in place below; the kill test starts from them as they were.
        val asHeld = held.map { MemFs(it.files.toMutableMap()) }
        for ((i, fs) in held.withIndex()) {
            val what = "held film without a plan $i"
            val before = fs.files.toMap()
            assertTrue("$what: no plan", Reorder.PLAN !in fs.files)
            assertTrue("$what: not releasable", Reorder.releasable(fs))
            assertTrue("$what: not released", Reorder.releaseHold(fs, ".released/1"))
            assertEquals("$what: a frame's file was touched", frameFiles(before), frameFiles(fs.files))
            assertEquals("$what: a picture was lost", everyPicture(before), everyPicture(fs.files))
            assertTrue("$what: something is still staged", !Reorder.staged(fs))
            assertTrue("$what: still releasable", !Reorder.releasable(fs))
            assertEquals("$what: the open", Reorder.Recovery.NothingToDo, Reorder.recover(fs))
        }
        killReleases("held film without a plan", asHeld, reverse = true)
    }

    /**
     * Each of [films] released with a kill before every step it takes, then opened: the
     * open holds it still or lets it go, and either way every frame_ file is as it lay
     * and no picture is gone. With [reverse], every folder lists backwards.
     */
    private fun killReleases(label: String, films: List<MemFs>, reverse: Boolean = false) {
        assertTrue("$label: no film to release", films.isNotEmpty())
        for ((i, held) in films.withIndex()) {
            val start = held.files.toMap()
            val clean = MemFs(start.toMutableMap()).apply { reverseLists = reverse }
            assertTrue("$label $i: not released", Reorder.releaseHold(clean, ".released/1"))
            for (k in 0 until clean.steps) {
                val what = "$label $i, release killed before step $k"
                val fs = MemFs(start.toMutableMap()).apply { killAt = k; reverseLists = reverse }
                try { Reorder.releaseHold(fs, ".released/1") } catch (_: Killed) {}
                fs.killAt = Int.MAX_VALUE
                assertEquals("$what: a picture was lost", everyPicture(start), everyPicture(fs.files))
                // The next open: still held, and released again; or the plan is let go by the recovery.
                when (val r = Reorder.recover(fs)) {
                    Reorder.Recovery.Held -> assertTrue("$what: the second release", Reorder.releaseHold(fs, ".released/2"))
                    else -> assertTrue("$what: the open said $r", r == Reorder.Recovery.Unreadable || r == Reorder.Recovery.NothingToDo)
                }
                assertEquals("$what: the open filed a frame", frameFiles(start), frameFiles(fs.files))
                History.sync(fs, holdsOf(fs), metaOf(fs))
                assertTrue("$what: the plan is still there", Reorder.PLAN !in fs.files)
                assertTrue("$what: something is still staged", !Reorder.staged(fs))
                assertEquals("$what: a picture was lost by the open", everyPicture(start), everyPicture(fs.files))
            }
        }
    }
}
