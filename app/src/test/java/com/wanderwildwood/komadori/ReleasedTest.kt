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
 * Pictures a released hold set aside, as Kept cuts lists them: only the pictures,
 * never their copies or the history's steps; staged back under new_ names with their
 * kept copies; cleared away from .released and nowhere else; and dropped to Recently
 * deleted as a film of their own.
 */
class ReleasedTest {

    @get:Rule val tmp = TemporaryFolder()

    /** A folder in memory that lists folders as well as files, as a real one does. */
    private class MemFs(val files: MutableMap<String, String>) : Reorder.Fs {
        override fun list(sub: String): List<String> {
            val prefix = if (sub.isEmpty()) "" else "$sub/"
            return files.keys.filter { it.startsWith(prefix) }
                .map { it.removePrefix(prefix).substringBefore('/') }.distinct()
        }
        override fun exists(path: String) = path in files || files.keys.any { it.startsWith("$path/") }
        override fun rename(from: String, to: String): Boolean {
            val v = files.remove(from) ?: return false
            files[to] = v
            return true
        }
        override fun delete(path: String) { files.remove(path) }
        override fun writeAtomic(path: String, text: String): Boolean { files[path] = text; return true }
        override fun read(path: String) = files[path]
        override fun copy(from: String, to: String): Boolean {
            files[to] = files[from] ?: return false
            return true
        }
        val synced = mutableListOf<String>()
        override fun sync(path: String) { synced += path }
    }

    /** A film with frames, after two releases: pictures, their copies and history steps. */
    private fun film() = MemFs(mutableMapOf(
        "frame_0001.jpg" to "f1", "frame_0002.jpg" to "f2", ".thumbs/frame_0001.jpg" to "t1",
        ".released/20261219-101500/src_0002.jpg" to "s2",
        ".released/20261219-101500/src_0002.dng" to "s2raw",
        ".released/20261219-101500/.thumbs/src_0002.jpg" to "s2thumb",
        ".released/20261219-101500/.originals/src_0002.jpg" to "s2orig",
        ".released/20261219-101500/${Passes.DARK}/src_0002.jpg" to "s2dark",
        ".released/20261219-101500/.thumbs/new_0001.jpg" to "lone thumb",
        ".released/20261219-101500/.history/step_3/step" to "step",
        ".released/20261219-101500/.history/step_3/a/0001.jpg" to "parked",
        ".released/20261219-093000/new_0001.jpg" to "n1",
        ".released/20261219-093000/src_0001.jpg" to "s1",
    ))

    @Test fun `a film no release has touched lists nothing`() {
        assertEquals(emptyList<Released.Picture>(),
            Released.pictures(MemFs(mutableMapOf("frame_0001.jpg" to "f1", ".thumbs/frame_0001.jpg" to "t"))))
    }

    @Test fun `only the pictures are listed, newest release first`() {
        assertEquals(listOf(Released.Picture("20261219-101500", "src_0002"),
            Released.Picture("20261219-093000", "new_0001"), Released.Picture("20261219-093000", "src_0001")),
            Released.pictures(film()))
    }

    @Test fun `a release holding only history steps lists nothing`() {
        val fs = MemFs(mutableMapOf("frame_0001.jpg" to "f1",
            ".released/20261219-101500/.history/step_3/step" to "step",
            ".released/20261219-101500/.history/step_3/a/0001.jpg" to "parked"))
        assertEquals(emptyList<Released.Picture>(), Released.pictures(fs))
    }

    @Test fun `a src picture goes back where it came from, a new one at the end`() {
        assertEquals(1, Released.place(Released.Picture("x", "src_0002"), 5))
        assertEquals(0, Released.place(Released.Picture("x", "src_0001"), 5))
        assertEquals(3, Released.place(Released.Picture("x", "src_0009"), 3))
        assertEquals(5, Released.place(Released.Picture("x", "new_0001"), 5))
    }

    @Test fun `the moment of a release is read from its folder`() {
        val at = Released.madeAt(Released.Picture("20261219-101500", "src_0002"))
        assertEquals("20261219-101500",
            java.text.SimpleDateFormat(Released.STAMP, java.util.Locale.US).format(java.util.Date(at)))
        assertEquals(0L, Released.madeAt(Released.Picture("not a stamp", "src_0002")))
    }

    @Test fun `staging copies the picture, its raw and kept copies to new names, and leaves them where they were`() {
        val fs = film()
        val p = Released.Picture("20261219-101500", "src_0002")
        Released.stage(fs, p)
        assertEquals("s2", fs.files["new_0001.jpg"])
        assertEquals("s2raw", fs.files["new_0001.dng"])
        assertEquals("s2orig", fs.files[".originals/new_0001.jpg"])
        assertEquals("s2dark", fs.files["${Passes.DARK}/new_0001.jpg"])
        assertFalse(".thumbs/new_0001.jpg" in fs.files)
        assertEquals("s2", fs.files[p.path])
    }

    @Test fun `every staged copy is synced, so a power cut after the edit cannot leave it empty`() {
        val fs = film()
        Released.stage(fs, Released.Picture("20261219-101500", "src_0002"))
        assertEquals(setOf("new_0001.jpg", "new_0001.dng", ".originals/new_0001.jpg", "${Passes.DARK}/new_0001.jpg"),
            fs.synced.toSet())
    }

    @Test fun `clearing up takes the picture and its copies, and leaves the history steps and the film`() {
        val fs = film()
        val before = fs.files.toMap()
        val p = Released.Picture("20261219-101500", "src_0002")
        Released.clearUp(fs, p)
        val gone = before.keys - fs.files.keys
        assertEquals(setOf(p.path, "${p.folder}/src_0002.dng", "${p.folder}/.thumbs/src_0002.jpg",
            "${p.folder}/.originals/src_0002.jpg", "${p.folder}/${Passes.DARK}/src_0002.jpg"), gone)
        assertTrue(fs.files.keys.none { it !in before })
        assertEquals(listOf(Released.Picture("20261219-093000", "new_0001"),
            Released.Picture("20261219-093000", "src_0001")), Released.pictures(fs))
        assertTrue(".released/20261219-101500/.history/step_3/step" in fs.files)
    }

    @Test fun `a picture with no copies is cleared alone`() {
        val fs = film()
        val p = Released.Picture("20261219-093000", "new_0001")
        Released.clearUp(fs, p)
        assertFalse(p.path in fs.files)
        assertEquals("s1", fs.files[".released/20261219-093000/src_0001.jpg"])
        assertEquals("lone thumb", fs.files[".released/20261219-101500/.thumbs/new_0001.jpg"])
    }

    @Test fun `dropping sends the picture to Recently deleted as a film and empties its release`() {
        val root = tmp.newFolder("films")
        val film = File(root, "20261219-0900 tove").apply { mkdirs() }
        File(film, "frame_0001.jpg").writeText("f1")
        File(film, "timing.txt").writeText("fps=12\n1\n")
        val rel = File(film, ".released/20261219-101500").apply { mkdirs() }
        File(rel, "src_0002.jpg").writeText("s2")
        File(rel, "src_0002.dng").writeText("s2raw")
        File(rel, ".originals").mkdirs(); File(rel, ".originals/src_0002.jpg").writeText("s2orig")
        File(rel, ".thumbs").mkdirs(); File(rel, ".thumbs/src_0002.jpg").writeText("s2thumb")
        val bin = File(root, "deleted")
        val p = Released.Picture("20261219-101500", "src_0002")

        val done = Released.drop(film, p, bin, CutDrop.name("20261219-1100", film.name), 1000L)

        assertNotNull(done)
        assertEquals("s2", File(done, "frame_0001.jpg").readText())
        assertEquals("s2raw", File(done, "frame_0001.dng").readText())
        assertEquals("s2orig", File(done, ".originals/frame_0001.jpg").readText())
        assertTrue(File(done, RecentlyDeleted.MARK).isFile)
        assertEquals(listOf("fps=12", "1"), File(done, "timing.txt").readText().lines())
        assertFalse(File(film, ".released").exists())
        assertEquals("f1", File(film, "frame_0001.jpg").readText())
        assertTrue((bin.list() ?: emptyArray()).none { it.startsWith(CutDrop.STAGING) })
    }

    @Test fun `dropping keeps a release's history steps where they lie`() {
        val root = tmp.newFolder("films")
        val film = File(root, "tove").apply { mkdirs() }
        File(film, "frame_0001.jpg").writeText("f1")
        val rel = File(film, ".released/20261219-101500").apply { mkdirs() }
        File(rel, "new_0001.jpg").writeText("n1")
        File(rel, ".history/step_3").mkdirs(); File(rel, ".history/step_3/step").writeText("step")
        val p = Released.Picture("20261219-101500", "new_0001")
        assertNotNull(Released.drop(film, p, File(root, "deleted"), "tove cut", 1000L))
        assertFalse(File(rel, "new_0001.jpg").exists())
        assertEquals("step", File(rel, ".history/step_3/step").readText())
    }

    @Test fun `a drop killed while copying leaves nothing in the bin once it is next listed`() {
        val root = tmp.newFolder("films")
        val film = File(root, "tove").apply { mkdirs() }
        val rel = File(film, ".released/20261219-101500").apply { mkdirs() }
        File(rel, "src_0002.jpg").writeText("s2")
        val bin = File(root, "deleted").apply { mkdirs() }
        // As Released.drop leaves it killed part way: a copy, and no timing.txt yet.
        val staging = File(bin, CutDrop.STAGING + "tove cut").apply { mkdirs() }
        File(staging, "frame_0001.jpg").writeText("s")
        assertTrue(RecentlyDeleted.sweep(bin, 1000L).isEmpty())
        assertFalse(staging.exists())
        assertEquals(listOf(Released.Picture("20261219-101500", "src_0002")),
            Released.pictures(object : Reorder.Fs {
                override fun list(sub: String) = File(film, sub).list()?.toList() ?: emptyList()
                override fun exists(path: String) = File(film, path).exists()
                override fun rename(from: String, to: String) = false
                override fun delete(path: String) {}
                override fun writeAtomic(path: String, text: String) = false
                override fun read(path: String): String? = null
                override fun copy(from: String, to: String) = false
            }))
    }

    @Test fun `a picture no longer there is not dropped`() {
        val root = tmp.newFolder("films")
        val film = File(root, "tove").apply { mkdirs() }
        assertEquals(null, Released.drop(film, Released.Picture("20261219-101500", "src_0002"),
            File(root, "deleted"), "tove cut", 1000L))
    }
}
