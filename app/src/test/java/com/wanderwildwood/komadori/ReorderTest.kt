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
        return m
    }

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
    }

    /**
     * Kill at every step of [order], reopen, check. Then the same with a second kill
     * at every step of the first reopen.
     */
    private fun everyKill(name: String, n: Int, order: List<Int>, incoming: Int = 0) {
        val old = (1..n).map { "P$it" }
        val new = order.map { if (it >= 0) "P${it + 1}" else "N${-it}" }
        val holds = new.map { holdOf(it) }
        val meta = new.map { FrameMeta(label = it) }

        val clean = MemFs(film(n, incoming))
        assertEquals(Reorder.Outcome.Done, Reorder.apply(clean, order, holds, meta, commitTo(clean)))
        checkInvariant("$name, uninterrupted", clean.files, n, incoming, old, new)
        assertEquals("$name, uninterrupted", new, picturesAt(clean.files))
        val total = clean.steps

        for (k in 0..total) {
            val fs = MemFs(film(n, incoming)).apply { killAt = k }
            try {
                Reorder.apply(fs, order, holds, meta, commitTo(fs))
            } catch (_: Killed) {}
            val afterFirst = fs.files.toMap()
            fs.killAt = Int.MAX_VALUE
            reopen(fs)
            checkInvariant("$name, killed before step $k", fs.files, n, incoming, old, new)

            // And the reopen itself killed at each of its own steps.
            var m = 0
            while (true) {
                val again = MemFs(afterFirst.toMutableMap()).apply { killAt = m }
                val finished = try { reopen(again); true } catch (_: Killed) { false }
                again.killAt = Int.MAX_VALUE
                if (!finished) reopen(again)
                checkInvariant("$name, killed before step $k, reopen killed before step $m",
                    again.files, n, incoming, old, new)
                if (finished) break
                m++
            }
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
        Reorder.apply(fs, order, pics.map { holdOf(it) }, pics.map { FrameMeta(label = it) }, commitTo(fs))
        assertTrue("took ${fs.steps} steps", fs.steps < 30)
        checkInvariant("nudge in a long film", fs.files, 200, 0, pics, pics)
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
}
