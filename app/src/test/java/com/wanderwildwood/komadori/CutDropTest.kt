package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * A kept cut dropped into Recently deleted, on real folders: it arrives as a deleted
 * film of its own with its frames, raws, backups, holds and the film's settings; a drop
 * a dead process left part way is finished before the bin is listed; and the film it
 * came from is left whole, with no cut and no history reaching it.
 */
class CutDropTest {

    @get:Rule val tmp = TemporaryFolder()

    /** The film as the app sees it, as in CaptureActivity.sequenceFs. */
    private fun fs(dir: File) = object : Reorder.Fs {
        override fun list(sub: String) = (if (sub.isEmpty()) dir else File(dir, sub)).list()?.toList() ?: emptyList()
        override fun exists(path: String) = File(dir, path).exists()
        override fun rename(from: String, to: String): Boolean {
            val t = File(dir, to)
            t.parentFile?.mkdirs()
            return File(dir, from).renameTo(t)
        }
        override fun delete(path: String) { File(dir, path).delete() }
        override fun writeAtomic(path: String, text: String): Boolean {
            val t = File(dir, path)
            t.parentFile?.mkdirs()
            return Atomic.write(t, text)
        }
        override fun read(path: String) = File(dir, path).takeIf { it.isFile }?.readText()
        override fun copy(from: String, to: String): Boolean {
            val t = File(dir, to)
            t.parentFile?.mkdirs()
            File(dir, from).copyTo(t, overwrite = true)
            return true
        }
        override fun size(path: String) = File(dir, path).length()
    }

    private val holds = listOf(1, 2, 3, 4, 5)

    /** "20261214-2100 tove": five frames, the third with a raw, the fourth with a backup. */
    private fun film(root: File): File {
        val d = File(root, "20261214-2100 tove").apply { mkdirs() }
        for (k in 1..5) File(d, "frame_%04d.jpg".format(k)).writeText("P$k")
        File(d, "frame_0003.dng").writeText("raw P3")
        File(d, ".originals").mkdirs()
        File(d, ".originals/frame_0004.jpg").writeText("orig P4")
        File(d, Passes.DARK).mkdirs(); File(d, Passes.BRIGHT).mkdirs()
        File(d, "${Passes.DARK}/frame_0005.jpg").writeText("dark P5")
        File(d, "${Passes.BRIGHT}/frame_0005.jpg").writeText("bright P5")
        val meta = FrameData.encodeLines(List(5) { FrameMeta(label = "P${it + 1}") }).joinToString("") { "$it\n" }
        File(d, "timing.txt").writeText("fps=12\nsize=4096x3072\n" + meta + holds.joinToString("\n"))
        return d
    }

    private fun cutBack(d: File, keep: Int): History.Cut {
        val f = fs(d)
        val m = List(5) { FrameMeta(label = "P${it + 1}") }
        val out = History.edit(f, History.What(History.Kind.CUT_BACK, listOf(keep, 5)), (0 until keep).toList(),
            holds, m, holds.take(keep), m.take(keep), { h, mm ->
                Atomic.write(File(d, "timing.txt"), "fps=12\nsize=4096x3072\n" +
                    FrameData.encodeLines(mm).joinToString("") { "$it\n" } + h.joinToString("\n"))
            })
        assertEquals(Reorder.Outcome.Done, out)
        return History.cuts(f).single()
    }

    private fun checkEntry(bin: File) {
        val e = RecentlyDeleted.sweep(bin, 1000L).single()
        assertEquals("20261214-2130 tove cut", e.name)
        assertEquals(1000L, e.deletedAt)
        val d = e.dir
        assertEquals(listOf("P3", "P4", "P5"), (1..3).map { File(d, "frame_%04d.jpg".format(it)).readText() })
        assertEquals("raw P3", File(d, "frame_0001.dng").readText())
        assertEquals("orig P4", File(d, ".originals/frame_0002.jpg").readText())
        assertEquals("dark P5", File(d, "${Passes.DARK}/frame_0003.jpg").readText())
        assertEquals("bright P5", File(d, "${Passes.BRIGHT}/frame_0003.jpg").readText())
        val timing = File(d, "timing.txt").readText()
        assertTrue(timing, timing.startsWith("fps=12\nsize=4096x3072\n"))
        assertEquals(listOf(3, 4, 5), timing.lines().mapNotNull { it.trim().toIntOrNull() })
        assertEquals(listOf("P3", "P4", "P5"),
            FrameData.decodeLines(timing.lines().filter { it.startsWith(FrameData.KEY) }, 3).map { it.label })
        assertFalse(File(d, "step").exists())
        assertFalse(File(d, "a").exists())
        assertTrue(bin.listFiles()!!.none { it.name.startsWith(CutDrop.STAGING) })
    }

    @Test fun `a dropped cut becomes a deleted film of its own, and the film keeps no trace of it`() {
        val projects = tmp.newFolder("projects")
        val bin = tmp.newFolder("deleted-sequences")
        val d = film(projects)
        val cut = cutBack(d, 2)
        assertTrue(History.forgetUpTo(fs(d), cut.id))
        val staged = CutDrop.start(d, cut.id, bin, CutDrop.name("20261214-2130", d.name))
        assertNotNull(staged)
        assertNotNull(CutDrop.finish(staged!!, bin, 1000L))
        checkEntry(bin)
        assertEquals(emptyList<History.Cut>(), History.cuts(fs(d)))
        assertEquals(listOf("P1", "P2"), Reorder.frames(fs(d)).map { File(d, it).readText() })
        assertEquals(History.Walk.Nothing, History.undo(fs(d)) { _, _ -> true })
        // And it comes back among the films like any deleted film.
        val back = RecentlyDeleted.restore(RecentlyDeleted.sweep(bin, 1000L).single(), projects)
        assertEquals("20261214-2130 tove cut", back!!.name)
    }

    @Test fun `a drop left part way is finished when the bin is next listed`() {
        val projects = tmp.newFolder("projects")
        val bin = tmp.newFolder("deleted-sequences")
        val d = film(projects)
        val cut = cutBack(d, 2)
        History.forgetUpTo(fs(d), cut.id)
        val staged = CutDrop.start(d, cut.id, bin, CutDrop.name("20261214-2130", d.name))!!
        // Nothing listed while it is staged.
        assertTrue(bin.listFiles()!!.none { RecentlyDeleted.isEntryDir(it, bin) })
        // Killed after the first frame was renamed.
        assertTrue(File(staged, "a/0001.jpg").renameTo(File(staged, "frame_0001.jpg")))
        assertTrue(File(staged, "a/0001.dng").renameTo(File(staged, "frame_0001.dng")))
        checkEntry(bin)
    }

    @Test fun `a cut's drop killed before its timing keeps its step and is still finished`() {
        val projects = tmp.newFolder("projects")
        val bin = tmp.newFolder("deleted-sequences")
        val d = film(projects)
        val cut = cutBack(d, 2)
        History.forgetUpTo(fs(d), cut.id)
        CutDrop.start(d, cut.id, bin, CutDrop.name("20261214-2130", d.name))!!
        // Its step is what tells it from a released picture's drop, which is cleared.
        checkEntry(bin)
    }

    @Test fun `a name the films page reads back`() {
        assertEquals("20261214-2130 tove cut", CutDrop.name("20261214-2130", "20261201-0900 tove"))
        assertEquals("20261214-2130 cut", CutDrop.name("20261214-2130", "20261201-0900"))
        assertEquals("tove cut", Projects.givenName(CutDrop.name("20261214-2130", "20261201-0900 tove")))
    }
}
