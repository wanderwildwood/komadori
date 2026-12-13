package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class RecentlyDeletedTest {

    @get:Rule val tmp = TemporaryFolder()

    private val day = RecentlyDeleted.DAY_MS
    private val t0 = 1_765_000_000_000L

    private fun film(root: File, name: String, frames: Int = 3): File {
        val d = File(root, name).apply { mkdirs() }
        repeat(frames) { File(d, "frame_%04d.jpg".format(it + 1)).writeText("picture $it of $name") }
        File(d, "timing.txt").writeText("fps=12\n")
        File(d, ".history").mkdirs()
        File(d, ".history/head").writeText("n=$frames\n")
        return d
    }

    private fun tree(d: File): Map<String, String> =
        d.walkTopDown().filter { it.isFile && it.name != RecentlyDeleted.MARK }
            .associate { it.relativeTo(d).path to it.readText() }

    @Test fun `a deleted film is moved whole, marked, and listed`() {
        val projects = tmp.newFolder("projects"); val bin = tmp.newFolder("deleted-sequences")
        val f = film(projects, "20261213-0605 Pixel test")
        val before = tree(f)
        val moved = RecentlyDeleted.put(f, bin, t0)
        assertNotNull(moved)
        assertFalse(f.exists())
        assertEquals(before, tree(moved!!))
        val list = RecentlyDeleted.list(bin, t0 + day)
        assertEquals(1, list.size)
        assertEquals("20261213-0605 Pixel test", list[0].name)
        assertEquals(t0, list[0].deletedAt)
        assertEquals(29, RecentlyDeleted.daysLeft(list[0], t0 + day))
    }

    @Test fun `restore brings it back whole, history and all, and takes the mark away`() {
        val projects = tmp.newFolder("projects"); val bin = tmp.newFolder("deleted-sequences")
        val f = film(projects, "20261213-0605 walk cycle", 5)
        val before = tree(f)
        RecentlyDeleted.put(f, bin, t0)
        val e = RecentlyDeleted.list(bin, t0).single()
        val back = RecentlyDeleted.restore(e, projects)
        assertEquals(File(projects, "20261213-0605 walk cycle"), back)
        assertEquals(before, tree(back!!))
        assertTrue(File(back, ".history/head").isFile)
        assertFalse(File(back, RecentlyDeleted.MARK).exists())
        assertTrue(RecentlyDeleted.list(bin, t0).isEmpty())
    }

    @Test fun `a film deleted twice under one name comes back under its own name, not the -2 the bin gave it`() {
        val projects = tmp.newFolder("projects"); val bin = tmp.newFolder("deleted-sequences")
        RecentlyDeleted.put(film(projects, "20261213-0605 take"), bin, t0)
        val second = RecentlyDeleted.put(film(projects, "20261213-0605 take"), bin, t0 + 1000)
        assertEquals("20261213-0605 take-2", second!!.name)
        val newest = RecentlyDeleted.list(bin, t0 + 2000).first()
        assertEquals("20261213-0605 take", newest.name)
        assertEquals(File(projects, "20261213-0605 take"), RecentlyDeleted.restore(newest, projects))
        // The other, restored while the name is taken, does not land on top of it.
        val older = RecentlyDeleted.list(bin, t0 + 2000).single()
        assertEquals(File(projects, "20261213-0605 take-2"), RecentlyDeleted.restore(older, projects))
    }

    @Test fun `thirty days, not a day sooner`() {
        val projects = tmp.newFolder("projects"); val bin = tmp.newFolder("deleted-sequences")
        RecentlyDeleted.put(film(projects, "20261101-1000 old"), bin, t0)
        RecentlyDeleted.put(film(projects, "20261120-1000 newer"), bin, t0 + 10 * day)
        val at29 = RecentlyDeleted.sweep(bin, t0 + 30 * day - 1)
        assertEquals(2, at29.size)
        val at30 = RecentlyDeleted.sweep(bin, t0 + 30 * day)
        assertEquals(listOf("20261120-1000 newer"), at30.map { it.name })
        assertFalse(File(bin, "20261101-1000 old").exists())
        assertTrue(File(bin, "20261120-1000 newer").isDirectory)
        assertEquals(0, bin.listFiles()!!.count { it.name.startsWith(RecentlyDeleted.ERASING) })
    }

    @Test fun `a film an older build deleted gets its thirty days from when it is first seen`() {
        val bin = tmp.newFolder("deleted-sequences")
        film(bin, "20250101-0900 from last year")   // no mark: deleted before marks existed
        val seen = RecentlyDeleted.sweep(bin, t0)
        assertEquals(1, seen.size)
        assertEquals(t0, seen[0].deletedAt)
        assertEquals(1, RecentlyDeleted.sweep(bin, t0 + 29 * day).size)
        assertEquals(0, RecentlyDeleted.sweep(bin, t0 + 30 * day).size)
    }

    @Test fun `nothing that is not a deleted film's folder is touched`() {
        val bin = tmp.newFolder("deleted-sequences")
        val stranger = File(bin, "notes from the shoot").apply { mkdirs(); File(this, "a.txt").writeText("keep") }
        val loose = File(bin, "20261101-1000.txt").apply { writeText("a file, not a folder") }
        val dotted = File(bin, ".thumbs").apply { mkdirs(); File(this, "x").writeText("keep") }
        // A deleted film that holds a link to a folder outside: the folder must survive.
        val outside = tmp.newFolder("outside").apply { File(this, "precious.jpg").writeText("keep") }
        val f = film(bin, "20261101-1000 linked")
        Files.createSymbolicLink(File(f, "elsewhere").toPath(), outside.toPath())
        // A link in the bin itself, named like a film, pointing at a real film.
        val realFilm = film(tmp.newFolder("projects"), "20261101-1100 real")
        Files.createSymbolicLink(File(bin, "20261101-1100 real").toPath(), realFilm.toPath())

        RecentlyDeleted.list(bin, t0)
        val left = RecentlyDeleted.sweep(bin, t0 + 365 * day)
        assertTrue(left.isEmpty())
        assertFalse(File(bin, "20261101-1000 linked").exists())
        assertTrue(File(outside, "precious.jpg").isFile)
        assertTrue(File(stranger, "a.txt").isFile)
        assertTrue(loose.isFile)
        assertTrue(File(dotted, "x").isFile)
        assertTrue(File(realFilm, "frame_0001.jpg").isFile)
        assertTrue(Files.isSymbolicLink(File(bin, "20261101-1100 real").toPath()))
    }

    @Test fun `a removal a dead process left part done is finished, and never listed meanwhile`() {
        val bin = tmp.newFolder("deleted-sequences")
        val half = film(bin, RecentlyDeleted.ERASING + "20261101-1000 going")
        File(half, "frame_0001.jpg").delete()
        assertTrue(RecentlyDeleted.list(bin, t0).isEmpty())
        RecentlyDeleted.sweep(bin, t0)
        assertFalse(half.exists())
    }

    @Test fun `a mark from a clock in the future is taken as now`() {
        val projects = tmp.newFolder("projects"); val bin = tmp.newFolder("deleted-sequences")
        RecentlyDeleted.put(film(projects, "20261101-1000 future"), bin, t0 + 1000 * day)
        val e = RecentlyDeleted.list(bin, t0).single()
        assertEquals(t0, e.deletedAt)
        assertEquals(0, RecentlyDeleted.sweep(bin, t0 + 30 * day).size)
    }

    @Test fun `delete now removes that one film and nothing else`() {
        val projects = tmp.newFolder("projects"); val bin = tmp.newFolder("deleted-sequences")
        RecentlyDeleted.put(film(projects, "20261101-1000 a"), bin, t0)
        RecentlyDeleted.put(film(projects, "20261101-1001 b"), bin, t0)
        val a = RecentlyDeleted.list(bin, t0).first { it.name.endsWith(" a") }
        assertTrue(RecentlyDeleted.erase(a, bin))
        assertEquals(listOf("20261101-1001 b"), RecentlyDeleted.list(bin, t0).map { it.name })
        // An entry that is not in this bin is refused.
        val elsewhere = RecentlyDeleted.Entry(film(projects, "20261101-1002 c"), "20261101-1002 c", t0)
        assertFalse(RecentlyDeleted.erase(elsewhere, bin))
        assertTrue(File(projects, "20261101-1002 c/frame_0001.jpg").isFile)
    }

    @Test fun `a restore that cannot move changes nothing`() {
        val bin = tmp.newFolder("deleted-sequences")
        val e = RecentlyDeleted.Entry(File(bin, "20261101-1000 gone"), "20261101-1000 gone", t0)
        assertNull(RecentlyDeleted.restore(e, tmp.newFolder("projects")))
    }

    @Test fun `the clipboard clears at a fresh start only, whole, and leaves the harness's kept copies`() {
        assertTrue(ClipboardLife.clearAtStart(restoringState = false))
        assertFalse(ClipboardLife.clearAtStart(restoringState = true))
        val base = tmp.newFolder("files")
        val clip = File(base, ClipboardLife.DIR).apply { mkdirs() }
        repeat(3) { File(clip, "clip_%04d.jpg".format(it + 1)).writeText("frame") }
        File(clip, "manifest.txt").writeText("3")
        val kept = File(base, "clipboard-kept-20261213-0900").apply { mkdirs(); File(this, "manifest.txt").writeText("1") }
        val half = File(base, ClipboardLife.CLEARING + "-2").apply { mkdirs(); File(this, "x").writeText("x") }
        assertTrue(ClipboardLife.clear(base))
        assertFalse(clip.exists())
        assertFalse(half.exists())
        assertTrue(File(kept, "manifest.txt").isFile)
        assertTrue(ClipboardLife.clear(base))   // nothing there is fine
    }
}
