package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Edits to frames that are not next to each other, and a paste into another film.
 *
 * The Frames view lets any frames be picked, and what is done to them goes through
 * the mechanism every other edit uses: one order (PickOrders), one journaled plan
 * (Reorder), one step of the film's history (History). So each is tried the way a
 * range edit is in HistoryTest: made, undone and redone to exactly the film it was;
 * and killed before every step it takes, reopened (that reopen killed at every step
 * too), and then walked all the way back and forward through the history, to show the
 * film is whole and nothing the history can reach was lost. A frame here carries its
 * raw, its exposure backup, its hold and its label, and all four must arrive with it.
 */
class PickedEditsTest {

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
            return files.keys.filter { it.startsWith(prefix) }
                .map { it.removePrefix(prefix).substringBefore('/') }.distinct()
        }
        override fun exists(path: String) = path in files
        override fun rename(from: String, to: String): Boolean {
            step()
            val v = files.remove(from) ?: return false
            files[to] = v
            return true
        }
        override fun delete(path: String) { step(); files.remove(path) }
        override fun writeAtomic(path: String, text: String): Boolean {
            step()
            files[path] = text
            return true
        }
        override fun read(path: String) = files[path]
        override fun copy(from: String, to: String): Boolean {
            step()
            files[to] = files[from] ?: return false
            return true
        }
    }

    // A picture is a name: "P3" is the home film's third frame as shot, "Q2" the other
    // film's second. Its raw and its backup say whose they are, and its hold is in the
    // timing, labelled with the picture's name, so anything that strays is seen.
    private fun holdOf(p: String) = 10 + p.drop(1).toInt() + (if (p.startsWith("Q")) 50 else 0)
    private fun hasRaw(p: String) = p.drop(1).toInt() % 2 == 1
    private fun hasOrig(p: String) = p.drop(1).toInt() % 3 == 0

    private fun addFrame(m: MutableMap<String, String>, stem: String, p: String) {
        m["$stem.jpg"] = "jpg:$p"
        if (hasRaw(p)) m["$stem.dng"] = "dng:$p"
        m[".thumbs/$stem.jpg"] = "thumb:$p"
        if (hasOrig(p)) m[".originals/$stem.jpg"] = "orig:$p"
    }

    private fun film(n: Int, letter: String = "P"): MutableMap<String, String> {
        val m = mutableMapOf<String, String>()
        for (k in 1..n) addFrame(m, "frame_%04d".format(k), "$letter$k")
        m["timing"] = (1..n).joinToString(",") { "$letter$it:${holdOf("$letter$it")}" }
        m["soundtrack.m4a"] = "song"
        return m
    }

    private fun commitTo(fs: MemFs) = { holds: List<Int>, meta: List<FrameMeta> ->
        fs.writeAtomic("timing", meta.zip(holds).joinToString(",") { (m, h) -> "${m.label}:$h" })
    }

    /** The film as its timing states it: "P3:13" for each frame. */
    private fun state(fs: MemFs): List<String> =
        fs.files["timing"]?.takeIf { it.isNotEmpty() }?.split(',') ?: emptyList()

    private fun holdsOf(fs: MemFs) = state(fs).map { it.substringAfter(':').toInt() }
    private fun metaOf(fs: MemFs) = state(fs).map { FrameMeta(label = it.substringBefore(':')) }

    private fun pics(fs: MemFs): List<String> =
        fs.files.keys.filter { it.startsWith("frame_") && it.endsWith(".jpg") }
            .sortedBy { Projects.frameIndex(it) }
            .map { fs.files.getValue(it).removePrefix("jpg:") }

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
     * staged, no plan.
     */
    private fun checkWhole(what: String, fs: MemFs) {
        val files = fs.files
        val p = pics(fs)
        p.indices.forEach { assertTrue("$what: no frame_${it + 1}", Reorder.frameName(it + 1) in files) }
        assertEquals("$what: timing names other pictures", p, state(fs).map { it.substringBefore(':') })
        p.forEachIndexed { i, pic ->
            val stem = "frame_%04d".format(i + 1)
            assertEquals("$what: raw of $stem", if (hasRaw(pic)) "dng:$pic" else null, files["$stem.dng"])
            files[".thumbs/$stem.jpg"]?.let { assertEquals("$what: thumbnail of $stem", "thumb:$pic", it) }
            assertEquals("$what: backup of $stem", if (hasOrig(pic)) "orig:$pic" else null, files[".originals/$stem.jpg"])
        }
        val staging = files.keys.filter {
            it.substringAfterLast('/').let { n -> n.startsWith("src_") || n.startsWith("new_") }
        }
        assertTrue("$what: staging left behind: $staging", staging.isEmpty())
        assertTrue("$what: plan left behind", Reorder.PLAN !in files)
        assertEquals("$what: the soundtrack was touched", "song", files["soundtrack.m4a"])
        val head = History.readHead(fs)
        if (head != null) assertEquals("$what: the head describes a film of another length", p.size, head.n)
    }

    // ------------------------------------------------------------- the edits, as the app makes them

    /** A clipboard: the pictures copied, in the film's order, each with its hold. */
    private class Clipboard(val pics: List<String>, val holds: List<Int>)

    /** Copy: the film is read and nothing in it changes. */
    private fun copy(fs: MemFs, picked: List<Int>): Clipboard {
        val p = pics(fs)
        val h = holdsOf(fs)
        val clean = PickOrders.clean(p.size, picked)
        return Clipboard(clean.map { p[it] }, clean.map { h[it] })
    }

    private fun edit(fs: MemFs, what: History.What, order: List<Int>, holds: List<Int>? = null,
                     incoming: Clipboard? = null): Reorder.Outcome {
        // Brought in under new_ names first, as applyOrder stages the clipboard.
        incoming?.pics?.forEachIndexed { i, p ->
            fs.files["new_%04d.jpg".format(i + 1)] = "jpg:$p"
            if (hasRaw(p)) fs.files["new_%04d.dng".format(i + 1)] = "dng:$p"
            if (hasOrig(p)) fs.files[".originals/new_%04d.jpg".format(i + 1)] = "orig:$p"
        }
        val h = holdsOf(fs)
        val m = metaOf(fs)
        val newHolds = holds ?: Clip.holdsAfter(order, h, incoming?.holds ?: emptyList())
        val newMeta = FrameData.after(order, m, incoming?.pics?.map { FrameMeta(label = it) } ?: emptyList())
        return History.edit(fs, what, order, h, m, newHolds, newMeta, commitTo(fs))
    }

    private fun cut(fs: MemFs, picked: List<Int>): Clipboard {
        val clip = copy(fs, picked)
        val clean = PickOrders.clean(pics(fs).size, picked)
        edit(fs, PickOrders.whatCut(clean), PickOrders.without(pics(fs).size, clean))
        return clip
    }

    private fun delete(fs: MemFs, picked: List<Int>) =
        edit(fs, PickOrders.whatDelete(PickOrders.clean(pics(fs).size, picked)), PickOrders.without(pics(fs).size, picked))

    private fun move(fs: MemFs, picked: List<Int>, gap: Int) =
        edit(fs, PickOrders.whatMove(PickOrders.clean(pics(fs).size, picked), gap), PickOrders.move(pics(fs).size, picked, gap))

    private fun hold(fs: MemFs, picked: List<Int>, value: Int) =
        edit(fs, PickOrders.whatHold(PickOrders.clean(pics(fs).size, picked), value), Clip.identity(pics(fs).size),
            holds = PickOrders.holds(holdsOf(fs), picked, value))

    /** Paste at [gap]: the film's ordinary paste, whichever film the clipboard came from. */
    private fun paste(fs: MemFs, clip: Clipboard, gap: Int): Reorder.Outcome {
        val n = pics(fs).size
        return edit(fs, History.What(History.Kind.PASTE, listOf(gap + 1, gap + clip.pics.size)),
            Clip.orderAfterPaste(n, gap, clip.pics.size), incoming = clip)
    }

    private fun undo(fs: MemFs) = History.undo(fs, commitTo(fs))
    private fun redo(fs: MemFs) = History.redo(fs, commitTo(fs))

    private fun moved(w: History.Walk) {
        assertTrue("expected a step to be walked: $w",
            w is History.Walk.Moved && w.outcome == Reorder.Outcome.Done)
    }

    private fun names(fs: MemFs) = state(fs).map { it.substringBefore(':') }

    /** A film of ten, opened as the app opens one. It has no history yet. */
    private fun ten(): MemFs = MemFs(film(10)).also { reopen(it) }

    // ------------------------------------------------------------- one step each, there and back

    @Test fun `a cut of frames that are not next to each other is one step, and Undo puts every one back`() {
        val fs = ten()
        val before = state(fs)
        val clip = cut(fs, listOf(3, 4, 8, 9))
        checkWhole("after the cut", fs)
        assertEquals(listOf("P1", "P2", "P3", "P6", "P7", "P8"), names(fs))
        assertEquals(listOf("P4", "P5", "P9", "P10"), clip.pics)
        assertEquals(listOf(14, 15, 19, 20), clip.holds)
        assertEquals(History.State(History.What(History.Kind.CUT_SET, listOf(4, 4)), null), History.state(fs))
        // One Undo, not four: the frames, their raws and backups, their holds and labels.
        moved(undo(fs))
        checkWhole("the cut undone", fs)
        assertEquals(before, state(fs))
        assertEquals(History.Walk.Nothing, undo(fs))
        moved(redo(fs))
        checkWhole("the cut redone", fs)
        assertEquals(listOf("P1", "P2", "P3", "P6", "P7", "P8"), names(fs))
    }

    @Test fun `what a scattered cut takes out waits in its step, each with its raw and its backup`() {
        val fs = ten()
        cut(fs, listOf(2, 8))                      // P3: a raw and a backup. P9: a raw and a backup.
        val id = History.readHead(fs)!!.steps.last()
        val park = History.outSide(id)
        assertEquals("jpg:P3", fs.files["$park/0001.jpg"])
        assertEquals("dng:P3", fs.files["$park/0001.dng"])
        assertEquals("orig:P3", fs.files["$park/0001.orig.jpg"])
        assertEquals("jpg:P9", fs.files["$park/0002.jpg"])
        assertEquals("dng:P9", fs.files["$park/0002.dng"])
        assertEquals("orig:P9", fs.files["$park/0002.orig.jpg"])
        moved(undo(fs))
        assertTrue("the park is empty once they are back", fs.files.keys.none { it.startsWith("$park/") })
        assertEquals((1..10).map { "P$it" }, names(fs))
    }

    @Test fun `a delete, a move and a hold of scattered frames each undo and redo to exactly the film it was`() {
        val fs = ten()
        val states = mutableListOf(state(fs))
        fun did(o: Reorder.Outcome) {
            assertEquals(Reorder.Outcome.Done, o)
            checkWhole("after edit ${states.size}", fs)
            states += state(fs)
        }
        did(hold(fs, listOf(0, 5, 9), 4))
        did(move(fs, listOf(3, 4, 8, 9), 7))
        did(delete(fs, listOf(1, 6)))
        did(move(fs, listOf(0, 7), 0))                 // to the start
        did(move(fs, listOf(1, 3), pics(fs).size))     // to the end
        did(hold(fs, listOf(2, 4), 1))
        did(delete(fs, pics(fs).indices.toList()))     // every frame
        assertEquals(7, History.readHead(fs)!!.steps.size)

        for (i in states.indices.reversed().drop(1)) {
            moved(undo(fs))
            checkWhole("undone to $i", fs)
            assertEquals("undone to $i", states[i], state(fs))
        }
        assertEquals(History.Walk.Nothing, undo(fs))
        for (i in 1 until states.size) {
            moved(redo(fs))
            checkWhole("redone to $i", fs)
            assertEquals("redone to $i", states[i], state(fs))
        }
        assertEquals(History.Walk.Nothing, redo(fs))
    }

    @Test fun `a move carries each frame's hold and label with its picture`() {
        val fs = ten()
        move(fs, listOf(3, 4, 8, 9), 7)
        assertEquals(listOf("P1:11", "P2:12", "P3:13", "P6:16", "P7:17", "P4:14", "P5:15", "P9:19", "P10:20", "P8:18"),
            state(fs))
        assertEquals(History.What(History.Kind.MOVE_SET, listOf(4, 4, 7)), History.state(fs).undo)
        checkWhole("after the move", fs)
    }

    @Test fun `a hold on scattered frames changes those holds and moves nothing`() {
        val fs = ten()
        val files = fs.files.filterKeys { it.startsWith("frame_") }
        hold(fs, listOf(1, 4, 7), 3)
        assertEquals(listOf("P1:11", "P2:3", "P3:13", "P4:14", "P5:3", "P6:16", "P7:17", "P8:3", "P9:19", "P10:20"),
            state(fs))
        assertEquals("no picture moved", files, fs.files.filterKeys { it.startsWith("frame_") })
        assertEquals(History.What(History.Kind.HOLD_SET, listOf(2, 3, 3)), History.state(fs).undo)
        moved(undo(fs))
        assertEquals((1..10).map { "P$it:${holdOf("P$it")}" }, state(fs))
    }

    // ------------------------------------------------------------- killed at every step

    /**
     * Kill [op] before each of its steps, reopen (itself killed at each of its steps
     * in turn), and check: the film is whole, it is the film before or after [op] and
     * the head says which, and walking the whole history back and forward gives
     * exactly the films it should.
     */
    private fun killEverywhere(
        name: String,
        start: () -> MemFs,
        op: (MemFs) -> Unit,
        before: Pair<List<List<String>>, Int>,
        after: Pair<List<List<String>>, Int>,
    ) {
        fun verify(what: String, fs: MemFs) {
            checkWhole(what, fs)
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
            for (i in pos - 1 downTo 0) {
                moved(undo(fs))
                checkWhole("$what, undone to $i", fs)
                assertEquals("$what, undone to $i", line[i], state(fs))
            }
            assertEquals("$what: more to undo than there should be", History.Walk.Nothing, undo(fs))
            for (i in 1 until line.size) {
                moved(redo(fs))
                checkWhole("$what, redone to $i", fs)
                assertEquals("$what, redone to $i", line[i], state(fs))
            }
            assertEquals("$what: more to redo than there should be", History.Walk.Nothing, redo(fs))
        }

        val clean = start()
        val baseline = clean.steps
        op(clean)
        val opSteps = clean.steps - baseline
        assertTrue("$name: the edit took no steps, so nothing was tried", opSteps > 0)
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

    /** A film with a short history behind it: a scattered delete, then a scattered hold. */
    private fun withHistory(): MemFs = ten().also { fs ->
        delete(fs, listOf(1, 5))
        hold(fs, listOf(0, 3), 6)
    }

    private fun timeline(): List<List<String>> {
        val fs = ten()
        val out = mutableListOf(state(fs))
        delete(fs, listOf(1, 5)); out += state(fs)
        hold(fs, listOf(0, 3), 6); out += state(fs)
        return out
    }

    private fun killNewEdit(name: String, op: (MemFs) -> Unit) {
        val line = timeline()
        val after = withHistory().also(op).let { state(it) }
        assertTrue("$name: the edit changed nothing, so nothing was tried", after != line[2])
        killEverywhere(name, ::withHistory, op, line to 2, (line + listOf(after)) to 3)
    }

    @Test fun `a cut of scattered frames survives a kill at every step, and so does its history`() =
        killNewEdit("cut") { cut(it, listOf(0, 2, 3, 7)) }

    @Test fun `a delete of scattered frames survives a kill at every step, and so does its history`() =
        killNewEdit("delete") { delete(it, listOf(1, 4, 6)) }

    @Test fun `a move of scattered frames survives a kill at every step, and so does its history`() {
        killNewEdit("move to the middle") { move(it, listOf(0, 2, 7), 5) }
        killNewEdit("move to the start") { move(it, listOf(3, 6), 0) }
        killNewEdit("move to the end") { move(it, listOf(1, 2, 5), 8) }
    }

    @Test fun `a hold on scattered frames survives a kill at every step, and so does its history`() =
        killNewEdit("hold") { hold(it, listOf(1, 4, 7), 9) }

    @Test fun `an undo and a redo of a scattered cut survive a kill at every step`() {
        val base = timeline()
        val start = { withHistory().also { cut(it, listOf(0, 2, 3, 7)) } }
        val line = base + listOf(state(start()))
        killEverywhere("undo of a scattered cut", start, { undo(it) }, line to 3, line to 2)
        val undone = { start().also { undo(it) } }
        killEverywhere("redo of a scattered cut", undone, { redo(it) }, line to 2, line to 3)
    }

    @Test fun `the kill check can fail`() {
        // A film left with a frame staged and no plan is not whole, and checkWhole says so.
        val fs = ten()
        fs.files["new_0001.jpg"] = "jpg:P4"
        val caught = try { checkWhole("staged", fs); false } catch (e: AssertionError) { true }
        assertTrue(caught)
        // And a hold that strayed to its neighbour is seen.
        val strayed = ten()
        strayed.files["frame_0002.dng"] = "dng:P1"
        assertTrue(try { checkWhole("strayed", strayed); false } catch (e: AssertionError) { true })
    }

    // ------------------------------------------------------------- into another film

    /** The other film: six frames of its own, opened once. */
    private fun other(): MemFs = MemFs(film(6, "Q")).also { reopen(it) }

    @Test fun `a paste into another film is a step of that film, and the first film is not touched`() {
        val home = ten()
        val there = other()
        val homeFiles = home.files.toMap()
        val clip = copy(home, listOf(3, 4, 8, 9))
        assertEquals("a copy changes nothing", homeFiles, home.files)

        assertEquals(Reorder.Outcome.Done, paste(there, clip, pics(there).size))
        checkWhole("the other film after the paste", there)
        assertEquals(listOf("Q1", "Q2", "Q3", "Q4", "Q5", "Q6", "P4", "P5", "P9", "P10"), names(there))
        // Each with the hold it had where it came from.
        assertEquals(listOf(61, 62, 63, 64, 65, 66, 14, 15, 19, 20), holdsOf(there))
        assertEquals(History.What(History.Kind.PASTE, listOf(7, 10)), History.state(there).undo)
        // The film they were copied from: every file as it was, and nothing new to undo.
        assertEquals(homeFiles, home.files)
        assertEquals(History.State(null, null), History.state(home))

        moved(undo(there))
        checkWhole("the paste undone", there)
        assertEquals((1..6).map { "Q$it" }, names(there))
        assertEquals(homeFiles, home.files)
        moved(redo(there))
        assertEquals(10, pics(there).size)
    }

    @Test fun `pasted between two frames of another film, the frames land there with their raws and backups`() {
        val home = ten()
        val there = other()
        val clip = copy(home, listOf(2, 8))         // P3 and P9: each a raw and a backup
        paste(there, clip, 2)
        checkWhole("the other film", there)
        assertEquals(listOf("Q1", "Q2", "P3", "P9", "Q3", "Q4", "Q5", "Q6"), names(there))
        assertEquals("dng:P3", there.files["frame_0003.dng"])
        assertEquals("orig:P9", there.files[".originals/frame_0004.jpg"])
    }

    @Test fun `a cut here and a paste there are a step in each film, and each undoes its own`() {
        val home = ten()
        val there = other()
        val clip = cut(home, listOf(0, 5, 6))
        paste(there, clip, 3)
        checkWhole("home", home)
        checkWhole("there", there)
        assertEquals(listOf("P2", "P3", "P4", "P5", "P8", "P9", "P10"), names(home))
        assertEquals(listOf("Q1", "Q2", "Q3", "P1", "P6", "P7", "Q4", "Q5", "Q6"), names(there))
        assertEquals(History.Kind.CUT_SET, History.state(home).undo?.kind)
        assertEquals(History.Kind.PASTE, History.state(there).undo?.kind)
        // Undo there takes the paste out; the frames are still in the first film's step.
        moved(undo(there))
        assertEquals((1..6).map { "Q$it" }, names(there))
        assertEquals(7, pics(home).size)
        // Undo here brings them back, whatever became of the other film.
        moved(undo(home))
        checkWhole("home, the cut undone", home)
        assertEquals((1..10).map { "P$it:${holdOf("P$it")}" }, state(home))
    }

    /** The other film with an edit of its own behind it, so there is a history for the paste to join. */
    private fun otherWithHistory(): MemFs = other().also { hold(it, listOf(0, 2), 3) }

    @Test fun `a paste into another film survives a kill at every step, and the first film never changes`() {
        val home = ten()
        val clip = cut(home, listOf(0, 5, 6))
        val homeFiles = home.files.toMap()
        val line = listOf(state(other()), state(otherWithHistory()))
        val after = line + listOf(otherWithHistory().also { paste(it, clip, 3) }.let { state(it) })
        killEverywhere("paste into another film", ::otherWithHistory, { paste(it, clip, 3) }, line to 1, after to 2)
        // The film the frames were cut from was no part of any of it: whole, and its cut still there to undo.
        assertEquals(homeFiles, home.files)
        moved(undo(home))
        assertEquals((1..10).map { "P$it:${holdOf("P$it")}" }, state(home))
    }

    @Test fun `a paste killed before its plan leaves the other film exactly as it was`() {
        // The clipboard is staged under new_ names before the plan is written. Killed
        // there, the next open clears the staging: the film is as it was, and the
        // clipboard, which is real files of its own, is still there to paste again.
        val there = other()
        val files = there.files.toMap()
        val clip = copy(ten(), listOf(3, 4))
        there.killAt = there.steps
        try { paste(there, clip, 6) } catch (_: Killed) {}
        there.killAt = Int.MAX_VALUE
        assertTrue("the staging is what the kill left", there.files.keys.any { it.startsWith("new_") })
        reopen(there)
        checkWhole("after the reopen", there)
        assertEquals(files.filterKeys { !it.startsWith(History.DIR) }, there.files.filterKeys { !it.startsWith(History.DIR) })
        assertEquals(Reorder.Outcome.Done, paste(there, clip, 6))
        assertEquals(listOf("Q1", "Q2", "Q3", "Q4", "Q5", "Q6", "P4", "P5"), names(there))
    }
}
