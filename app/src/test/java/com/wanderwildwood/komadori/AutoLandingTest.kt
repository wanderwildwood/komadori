package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * How an auto-shoot run joins the film: its frames after the film's last, as one step
 * of the history, and a whole film whatever step a kill lands before.
 */
class AutoLandingTest {

    private class Killed : RuntimeException()

    /** A film folder in memory. Every change is one step a kill can land before. */
    private class MemFs(val files: MutableMap<String, String>) : Reorder.Fs {
        var killAt = Int.MAX_VALUE
        var steps = 0
        var failRename: String? = null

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
            if (from == failRename) return false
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

    // A picture is a name: "P2" the film's second still, "A3" the run's third frame.

    private fun film(n: Int): MutableMap<String, String> {
        val m = mutableMapOf<String, String>()
        for (k in 1..n) {
            m[Reorder.frameName(k)] = "jpg:P$k"
            m[".thumbs/${Reorder.frameName(k)}"] = "thumb:P$k"
            if (k % 2 == 1) m[Reorder.frameName(k).removeSuffix(".jpg") + ".dng"] = "dng:P$k"
        }
        m["timing"] = (1..n).joinToString(",") { "P$it:${10 + it}" }
        m["soundtrack.m4a"] = "song"
        return m
    }

    /** A run that has finished saving [n] frames, with its recording still beside them. */
    private fun withRun(files: MutableMap<String, String>, n: Int, part: Boolean = false): MutableMap<String, String> {
        for (k in 1..n) files[AutoLanding.waiting(k)] = "jpg:A$k"
        files[AutoLanding.STREAM] = "recording"
        if (part) files[AutoLanding.PART] = "half a frame"
        return files
    }

    private fun stated(files: Map<String, String>): List<String> =
        files["timing"]?.takeIf { it.isNotEmpty() }?.split(',') ?: emptyList()
    private fun holdsOf(fs: MemFs) = stated(fs.files).map { it.substringAfter(':').toInt() }
    private fun metaOf(fs: MemFs) = stated(fs.files).map { FrameMeta(label = it.substringBefore(':')) }
    private fun commitTo(fs: MemFs) = { holds: List<Int>, meta: List<FrameMeta> ->
        fs.writeAtomic("timing", meta.zip(holds).joinToString(",") { (m, h) -> "${m.label}:$h" })
    }

    private fun pics(files: Map<String, String>): List<String> =
        files.keys.filter { it.startsWith("frame_") && it.endsWith(".jpg") }
            .sortedBy { Projects.frameIndex(it) }.map { files.getValue(it).removePrefix("jpg:") }

    /** The timing brought to the frames there are, as the app's load does: a hold of one, no data. */
    private fun fitTiming(fs: MemFs) {
        val n = pics(fs.files).size
        val h = holdsOf(fs)
        val m = metaOf(fs)
        if (h.size == n) return
        commitTo(fs)((h + List((n - h.size).coerceAtLeast(0)) { 1 }).take(n),
            (m + List((n - m.size).coerceAtLeast(0)) { FrameMeta.NONE }).take(n))
    }

    /** The end of a run as the app does it: the frames land, the timing grows, the step is written down. */
    private fun join(fs: MemFs): Int {
        val added = AutoLanding.land(fs)
        if (added <= 0) return 0
        commitTo(fs)(holdsOf(fs) + List(added) { 1 }, metaOf(fs) + List(added) { FrameMeta.NONE })
        History.recordGrowth(fs, History.Kind.AUTO, holdsOf(fs), metaOf(fs), added = added)
        return added
    }

    /** A film that has a history: its third frame was shot and written down. */
    private fun shotFilm(): MutableMap<String, String> {
        val fs = MemFs(film(3))
        assertTrue(History.recordGrowth(fs, History.Kind.SHOT, holdsOf(fs), metaOf(fs), added = 1))
        return fs.files
    }

    /**
     * What opening the film does: the run's finished frames land, the timing is fitted
     * and the frames written down as the run they were, then the history catches up.
     */
    private fun reopen(fs: MemFs) {
        when (val r = Reorder.recover(fs)) {
            is Reorder.Recovery.Finished -> {
                commitTo(fs)(r.plan.holds, r.plan.meta)
                Reorder.settle(fs)
            }
            Reorder.Recovery.Held -> fail("recovery held a film it should have finished")
            else -> {}
        }
        val landed = AutoLanding.land(fs)
        fitTiming(fs)
        if (landed > 0) History.recordGrowth(fs, History.Kind.AUTO, holdsOf(fs), metaOf(fs), added = landed)
        History.sync(fs, holdsOf(fs), metaOf(fs))
    }

    private fun undo(fs: MemFs) = History.undo(fs, commitTo(fs))
    private fun redo(fs: MemFs) = History.redo(fs, commitTo(fs))
    private fun moved(w: History.Walk) =
        assertTrue("expected a step to be walked: $w", w is History.Walk.Moved && w.outcome == Reorder.Outcome.Done)

    private val stills = listOf("P1", "P2", "P3")
    private fun run(n: Int) = (1..n).map { "A$it" }

    private fun checkWhole(what: String, files: Map<String, String>) {
        val p = pics(files)
        p.indices.forEach { assertTrue("$what: no ${Reorder.frameName(it + 1)}", Reorder.frameName(it + 1) in files) }
        assertEquals("$what: the timing is for another film", p.size, stated(files).size)
        // The stills keep their own raws and thumbnails; no run frame has taken one.
        p.forEachIndexed { i, name ->
            val stem = Reorder.frameName(i + 1).removeSuffix(".jpg")
            if (name.startsWith("A")) {
                assertNull("$what: $name has a raw that is not its own", files["$stem.dng"])
                assertNull("$what: $name has a thumbnail that is not its own", files[".thumbs/$stem.jpg"])
            } else {
                val k = name.drop(1).toInt()
                assertEquals("$what: raw of $name", if (k % 2 == 1) "dng:$name" else null, files["$stem.dng"])
                files[".thumbs/$stem.jpg"]?.let { assertEquals("$what: thumbnail of $name", "thumb:$name", it) }
            }
        }
        assertEquals("$what: a bystander was touched", "song", files["soundtrack.m4a"])
        assertTrue("$what: a plan left behind", Reorder.PLAN !in files)
    }

    private fun nothingWaits(files: Map<String, String>) =
        assertTrue("something of the run is left: ${files.keys.filter { it.startsWith(AutoLanding.DIR) }}",
            files.keys.none { it.startsWith(AutoLanding.DIR + "/") })

    // ------------------------------------------------------------------ landing

    @Test fun `a run's frames join the film after its last frame, in order, and the run is cleared`() {
        val fs = MemFs(withRun(film(3), 5, part = true))
        assertEquals(5, AutoLanding.waitingCount(fs))
        assertEquals(5, AutoLanding.land(fs))
        assertEquals(stills + run(5), pics(fs.files))
        assertEquals((1..8).map { Reorder.frameName(it) }, Reorder.frames(fs))
        nothingWaits(fs.files)
        // Landing twice lands nothing more.
        assertEquals(0, AutoLanding.land(fs))
        assertEquals(8, pics(fs.files).size)
    }

    @Test fun `an empty film takes a run as its first frames`() {
        val fs = MemFs(withRun(mutableMapOf(), 4))
        assertEquals(4, AutoLanding.land(fs))
        assertEquals(run(4), pics(fs.files))
        assertEquals("frame_0001.jpg", Reorder.frames(fs).first())
    }

    @Test fun `no run is nothing to land`() {
        val fs = MemFs(film(3))
        val before = fs.files.toMap()
        assertEquals(0, AutoLanding.land(fs))
        assertEquals(0, AutoLanding.waitingCount(fs))
        assertEquals(before, fs.files.toMap())
        assertEquals("nothing was even tried", 0, fs.steps)
    }

    @Test fun `a recording with no finished frame is cleared and the film is as it was`() {
        val fs = MemFs(film(3).also { it[AutoLanding.STREAM] = "recording"; it[AutoLanding.PART] = "half a frame" })
        assertEquals(0, AutoLanding.land(fs))
        assertEquals(stills, pics(fs.files))
        nothingWaits(fs.files)
    }

    @Test fun `only the frames with none missing before them join, and what is past the gap goes`() {
        val files = withRun(film(2), 6)
        files.remove(AutoLanding.waiting(4))
        val fs = MemFs(files)
        assertEquals(3, AutoLanding.waitingCount(fs))
        assertEquals(3, AutoLanding.land(fs))
        assertEquals(listOf("P1", "P2", "A1", "A2", "A3"), pics(fs.files))
        nothingWaits(fs.files)
    }

    @Test fun `a frame takes nothing left behind by one that once had its number`() {
        val files = withRun(film(3), 2)
        // A fourth frame was shot with a raw and deleted outside the app's knowledge.
        files[".thumbs/frame_0004.jpg"] = "thumb:gone"
        files[".originals/frame_0004.jpg"] = "orig:gone"
        files["frame_0004.dng"] = "dng:gone"
        val fs = MemFs(files)
        assertEquals(2, AutoLanding.land(fs))
        assertEquals("jpg:A1", fs.files["frame_0004.jpg"])
        assertNull(fs.files[".thumbs/frame_0004.jpg"])
        assertNull(fs.files[".originals/frame_0004.jpg"])
        assertNull(fs.files["frame_0004.dng"])
        assertEquals("thumb:P3", fs.files[".thumbs/frame_0003.jpg"])
        assertEquals("dng:P3", fs.files["frame_0003.dng"])
    }

    @Test fun `the run goes after the highest frame there is, past a gap in the film's numbers`() {
        val files = withRun(film(3), 2)
        files["frame_0007.jpg"] = "jpg:P7"
        val fs = MemFs(files)
        assertEquals(2, AutoLanding.land(fs))
        assertEquals("jpg:A1", fs.files["frame_0008.jpg"])
        assertEquals("jpg:A2", fs.files["frame_0009.jpg"])
        assertEquals("jpg:P7", fs.files["frame_0007.jpg"])
    }

    @Test fun `a run waits while an edit is part way, and lands when it is not`() {
        val fs = MemFs(withRun(film(3), 3))
        fs.files[Reorder.PLAN] = "a plan"
        assertEquals(0, AutoLanding.land(fs))
        assertEquals(3, AutoLanding.waitingCount(fs))
        assertEquals(stills, pics(fs.files))
        fs.files.remove(Reorder.PLAN)
        assertEquals(3, AutoLanding.land(fs))
    }

    @Test fun `a frame that will not move leaves the rest waiting for the next try`() {
        val fs = MemFs(withRun(film(3), 4))
        fs.failRename = AutoLanding.waiting(3)
        assertEquals(2, AutoLanding.land(fs))
        assertEquals(stills + run(2), pics(fs.files))
        assertEquals(2, AutoLanding.waitingCount(fs))
        fs.failRename = null
        assertEquals(2, AutoLanding.land(fs))
        assertEquals(stills + run(4), pics(fs.files))
        nothingWaits(fs.files)
    }

    // ------------------------------------------------------------------ one step of the history

    @Test fun `the whole run is one step, undone and redone as one`() {
        val fs = MemFs(withRun(shotFilm(), 48))
        assertEquals(48, join(fs))
        val step = History.state(fs).undo!!
        assertEquals(History.Kind.AUTO, step.kind)
        assertEquals(listOf(4, 51), step.args)
        assertTrue("Undo shot takes a run back too", step.kind.shot)
        moved(undo(fs))
        assertEquals(stills, pics(fs.files))
        assertEquals(listOf(11, 12, 13), holdsOf(fs))
        checkWhole("run undone", fs.files)
        assertEquals(History.Kind.AUTO, History.state(fs).redo?.kind)
        moved(redo(fs))
        assertEquals(stills + run(48), pics(fs.files))
        assertEquals(listOf(11, 12, 13) + List(48) { 1 }, holdsOf(fs))
        checkWhole("run redone", fs.files)
        // And back again: the same frames each time, not copies of one.
        moved(undo(fs))
        moved(redo(fs))
        assertEquals(stills + run(48), pics(fs.files))
    }

    @Test fun `a still shot after a run is its own step, and the run is still one`() {
        val fs = MemFs(withRun(shotFilm(), 5))
        join(fs)
        fs.files[Reorder.frameName(9)] = "jpg:P9"
        commitTo(fs)(holdsOf(fs) + 1, metaOf(fs) + FrameMeta(label = "P9"))
        assertTrue(History.recordGrowth(fs, History.Kind.SHOT, holdsOf(fs), metaOf(fs), added = 1))
        moved(undo(fs))
        assertEquals(stills + run(5), pics(fs.files))
        moved(undo(fs))
        assertEquals(stills, pics(fs.files))
        assertEquals(History.Kind.AUTO, History.state(fs).redo?.kind)
    }

    @Test fun `a second run is a second step`() {
        val fs = MemFs(withRun(shotFilm(), 3))
        join(fs)
        for (k in 1..2) fs.files[AutoLanding.waiting(k)] = "jpg:B$k"
        assertEquals(2, join(fs))
        assertEquals(listOf(7, 8), History.state(fs).undo?.args)
        moved(undo(fs))
        assertEquals(stills + run(3), pics(fs.files))
        moved(undo(fs))
        assertEquals(stills, pics(fs.files))
    }

    // ------------------------------------------------------------------ a kill at every step

    @Test fun `a kill at any step of a run joining the film leaves a whole film with every frame the run saved`() {
        val steps = MemFs(withRun(shotFilm(), 5, part = true)).also { it.steps = 0; join(it) }.steps
        assertTrue("the join is more than a step or two: $steps", steps > 8)
        for (k in 0..steps) {
            val fs = MemFs(withRun(shotFilm(), 5, part = true))
            fs.steps = 0
            fs.killAt = k
            val killed = try { join(fs); false } catch (e: Killed) { true }
            assertEquals("a kill at $k", k < steps, killed)
            // Whatever the kill left, the film on disk is whole frames: stills, then some of the run in order.
            val left = pics(fs.files)
            assertEquals("kill at $k: the stills", stills, left.take(3))
            assertEquals("kill at $k: the run so far, in order", run(left.size - 3), left.drop(3))
            // The next open.
            val again = MemFs(fs.files)
            reopen(again)
            assertEquals("kill at $k: every frame the run saved is in the film", stills + run(5), pics(again.files))
            checkWhole("kill at $k", again.files)
            nothingWaits(again.files)
            assertEquals("kill at $k: the history describes the film", 8, History.readHead(again)!!.n)
            // One step back is the film before the run, whether the run was written
            // down as a run or found by the next open as frames that were added.
            val step = History.state(again).undo
            assertTrue("kill at $k: the run is a step: $step",
                step?.kind == History.Kind.AUTO || step?.kind == History.Kind.ADDED)
            moved(undo(again))
            assertEquals("kill at $k: undo", stills, pics(again.files))
            checkWhole("kill at $k, undone", again.files)
            moved(redo(again))
            assertEquals("kill at $k: redo", stills + run(5), pics(again.files))
            // Opening again changes nothing.
            val before = again.files.toMap()
            reopen(MemFs(again.files))
            assertEquals("kill at $k: a second open moved something", before, again.files.toMap())
        }
    }

    @Test fun `a kill while the frames were still being saved keeps the finished ones and drops the part`() {
        // Three of five were out when the process died: they are whole files under their numbers.
        val fs = MemFs(withRun(shotFilm(), 3, part = true))
        reopen(fs)
        assertEquals(stills + run(3), pics(fs.files))
        nothingWaits(fs.files)
        checkWhole("killed while saving", fs.files)
        // Written down as the run it was: one step, the same as a run that finished.
        assertEquals(History.Kind.AUTO, History.state(fs).undo?.kind)
        assertEquals(listOf(4, 6), History.state(fs).undo?.args)
        moved(undo(fs))
        assertEquals(stills, pics(fs.files))
    }

    @Test fun `a film with no history yet still gets its interrupted run as one step`() {
        // Imported, or shot before the history was kept: nothing has been written down.
        val fs = MemFs(withRun(film(3), 3, part = true))
        assertNull(History.readHead(fs))
        reopen(fs)
        assertEquals(stills + run(3), pics(fs.files))
        assertEquals(History.Kind.AUTO, History.state(fs).undo?.kind)
        assertEquals(listOf(4, 6), History.state(fs).undo?.args)
        moved(undo(fs))
        assertEquals(stills, pics(fs.files))
        checkWhole("no history, run undone", fs.files)
    }

    @Test fun `a kill while recording leaves the film untouched and nothing new to undo`() {
        val fs = MemFs(shotFilm().also { it[AutoLanding.STREAM] = "half a recording" })
        val head = History.readHead(fs)
        val state = History.state(fs)
        reopen(fs)
        assertEquals(stills, pics(fs.files))
        nothingWaits(fs.files)
        assertEquals(head, History.readHead(fs))
        assertEquals(state, History.state(fs))
        assertFalse(fs.files.keys.any { it.startsWith(AutoLanding.DIR) })
    }

    @Test fun `a kill at any step of undoing a run leaves the film before it or after it`() {
        fun start() = MemFs(withRun(shotFilm(), 4)).also { join(it); it.steps = 0 }
        val steps = start().also { undo(it) }.steps
        for (k in 0 until steps) {
            val fs = start()
            fs.killAt = k
            try { undo(fs) } catch (e: Killed) {}
            val again = MemFs(fs.files)
            reopen(again)
            val p = pics(again.files)
            assertTrue("kill at $k of the undo left $p", p == stills || p == stills + run(4))
            checkWhole("undo killed at $k", again.files)
            // Whichever it is, the other is one step away.
            if (p == stills) moved(redo(again)) else moved(undo(again))
            val q = pics(again.files)
            assertTrue("kill at $k: the other side is $q", q != p && (q == stills || q == stills + run(4)))
        }
    }
}
