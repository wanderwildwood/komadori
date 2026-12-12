package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ProjectsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `the first take of a minute gets the plain stamp`() {
        val root = tmp.newFolder("projects")
        assertEquals("20260831-1023", Projects.freeDir(root, "20260831-1023").name)
    }

    /**
     * The bug: a second take started in the same clock minute resolved to the first
     * take's directory and overwrote its frames.
     */
    @Test
    fun `a second take in the same minute gets its own directory`() {
        val root = tmp.newFolder("projects")
        val first = Projects.freeDir(root, "20260831-1023").apply { mkdirs() }
        File(first, "frame_0001.jpg").writeText("take one, frame one")
        File(first, "timing.txt").writeText("fps=12")

        val second = Projects.freeDir(root, "20260831-1023").apply { mkdirs() }

        assertNotEquals(first, second)
        assertEquals("20260831-1023-2", second.name)
        // The whole point: take one is still exactly as it was.
        assertEquals("take one, frame one", File(first, "frame_0001.jpg").readText())
        assertEquals("fps=12", File(first, "timing.txt").readText())
    }

    @Test
    fun `many takes in one minute all stay separate`() {
        val root = tmp.newFolder("projects")
        val made = (1..6).map { i ->
            Projects.freeDir(root, "20260831-1023").apply {
                mkdirs()
                File(this, "frame_0001.jpg").writeText("take $i")
            }
        }
        assertEquals("six distinct directories", 6, made.map { it.name }.toSet().size)
        made.forEachIndexed { i, d ->
            assertEquals("take ${i + 1}", File(d, "frame_0001.jpg").readText())
        }
    }

    /** A renamed sequence must not be collided with, or reopened by accident. */
    @Test
    fun `a renamed sequence does not collide with a fresh stamp`() {
        val root = tmp.newFolder("projects")
        File(root, "20260831-1023 lighting test").mkdirs()
        assertEquals("20260831-1023", Projects.freeDir(root, "20260831-1023").name)
    }

    @Test
    fun `the returned directory never already exists`() {
        val root = tmp.newFolder("projects")
        repeat(20) {
            val d = Projects.freeDir(root, "20260831-1023")
            assertTrue("freeDir returned an existing path: ${d.name}", !d.exists())
            d.mkdirs()
        }
    }

    @Test
    fun `a missing root is still answered`() {
        val root = File(tmp.root, "not-created-yet")
        val d = Projects.freeDir(root, "20260831-1023")
        assertEquals("20260831-1023", d.name)
        assertTrue(d.mkdirs())
    }
}

/** Ordering, which only matters once a film is long enough to break it. */
class FrameOrderTest {

    @Test
    fun `frames order by number, not by name`() {
        val names = listOf("frame_0002.jpg", "frame_10000.jpg", "frame_0001.jpg", "frame_9999.jpg")
        // Lexicographic order is wrong here and is what the app used to do.
        assertEquals(
            listOf("frame_0001.jpg", "frame_0002.jpg", "frame_10000.jpg", "frame_9999.jpg"),
            names.sorted())
        assertEquals(
            listOf("frame_0001.jpg", "frame_0002.jpg", "frame_9999.jpg", "frame_10000.jpg"),
            names.sortedBy { Projects.frameIndex(it) })
    }

    @Test
    fun `the index survives both stem widths and the raw extension`() {
        assertEquals(1, Projects.frameIndex("frame_0001.jpg"))
        assertEquals(9999, Projects.frameIndex("frame_9999.jpg"))
        assertEquals(10000, Projects.frameIndex("frame_10000.jpg"))
        assertEquals(42, Projects.frameIndex("frame_0042.dng"))
    }

    @Test
    fun `anything unparseable sorts first rather than throwing`() {
        assertEquals(0, Projects.frameIndex("frame_.jpg"))
        assertEquals(0, Projects.frameIndex("notaframe.jpg"))
    }

    // ---- stale thumbnails ---------------------------------------------------
    //
    // The boundary matters in both directions: keep one too many and a thumbnail
    // shows the wrong photograph under the right number, for ever, because nothing
    // rewrites a cache entry that already exists. Drop one too many and the strip
    // rebuilds a full-resolution decode on the UI thread for nothing.

    private val cache = listOf(
        "frame_0001.jpg", "frame_0002.jpg", "frame_0003.jpg",
        "frame_0004.jpg", "frame_0005.jpg")

    @Test fun `deleting frame 3 keeps 1 and 2 and drops 3 onward`() {
        assertEquals(listOf("frame_0003.jpg", "frame_0004.jpg", "frame_0005.jpg"),
            Projects.staleThumbs(cache, 3))
    }

    @Test fun `the named frame itself is stale, not just the ones after it`() {
        // Its own name is about to hold the picture that followed it.
        assertTrue(Projects.staleThumbs(cache, 3).contains("frame_0003.jpg"))
    }

    @Test fun `deleting the first frame drops everything`() {
        assertEquals(cache, Projects.staleThumbs(cache, 1))
    }

    @Test fun `an edit past the end drops nothing`() {
        assertEquals(emptyList<String>(), Projects.staleThumbs(cache, 99))
    }

    @Test fun `a leftover staging file is always stale`() {
        // It carries no frame number, so nothing should ever serve it.
        val withJunk = cache + ".t7_frame_0002.jpg"
        assertTrue(Projects.staleThumbs(withJunk, 99).contains(".t7_frame_0002.jpg"))
        assertTrue(Projects.staleThumbs(withJunk, 1).contains(".t7_frame_0002.jpg"))
    }

    @Test fun `five digit frame numbers are compared as numbers`() {
        // Past 9999 the format widens, and a string compare would sort frame_10000
        // before frame_9999 -- keeping a stale thumbnail on the longest sequences,
        // which are exactly the ones where a wrong frame is hardest to spot.
        val long = listOf("frame_09999.jpg", "frame_10000.jpg", "frame_10001.jpg")
        assertEquals(listOf("frame_10000.jpg", "frame_10001.jpg"),
            Projects.staleThumbs(long, 10000))
    }
}

/** Which film reopens, and which numbers new frames take. */
class SequenceStateTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // ------------------------------------------------------------ resume target

    private fun seq(root: File, name: String, frames: Int) = File(root, name).apply {
        mkdirs()
        for (i in 1..frames) File(this, "frame_%04d.jpg".format(i)).writeText("$name $i")
    }

    private fun hasFrames(d: File) =
        d.listFiles { f: File -> f.name.startsWith("frame_") }?.isNotEmpty() == true

    /**
     * The bug: an older film reopened from Sequences, the process killed in the
     * background, and the app came back on the newest film instead -- so the next
     * frames went into the wrong one.
     */
    @Test
    fun `a killed process comes back on the film that was open, not the newest`() {
        val root = tmp.newFolder("projects")
        val older = seq(root, "20260801-1000 tove", 12)
        val newer = seq(root, "20260830-2020", 40)
        val list = listOf(newer, older)
        assertEquals(older, Projects.resumeTarget(list, older.name, ::hasFrames))
    }

    @Test
    fun `with nothing remembered the newest film with frames is resumed`() {
        val root = tmp.newFolder("projects")
        val empty = File(root, "20260901-0900").apply { mkdirs() }
        val newer = seq(root, "20260830-2020", 3)
        val older = seq(root, "20260801-1000", 3)
        assertEquals(newer, Projects.resumeTarget(listOf(empty, newer, older), null, ::hasFrames))
    }

    @Test
    fun `a remembered film that is gone or empty falls back to the newest`() {
        val root = tmp.newFolder("projects")
        val emptied = File(root, "20260901-0900").apply { mkdirs() }
        val newer = seq(root, "20260830-2020", 3)
        val list = listOf(emptied, newer)
        assertEquals(newer, Projects.resumeTarget(list, "20260715-1200 deleted", ::hasFrames))
        assertEquals(newer, Projects.resumeTarget(list, emptied.name, ::hasFrames))
    }

    @Test
    fun `nothing to resume is null`() {
        assertEquals(null, Projects.resumeTarget(emptyList(), "x", ::hasFrames))
    }

    // ---------------------------------------------------------------- undo slot

    @Test
    fun `an undone delete goes back where it was`() {
        assertEquals(3, Projects.undoSlot(3, 9))
        assertEquals(9, Projects.undoSlot(9, 9))   // the last frame, back at the end
    }

    /**
     * The bug: delete frame 10 of 10, cut frames 1-5, undo the delete. The frame came
     * back as frame_0010 beside frames 1-4, and the fifth append after that was named
     * frame_0010 too and replaced it.
     */
    @Test
    fun `an undone delete never lands past the end of a film that has shrunk`() {
        assertEquals(4, Projects.undoSlot(9, 4))
        assertEquals(0, Projects.undoSlot(5, 0))
        assertEquals(0, Projects.undoSlot(-1, 4))
    }

    // ------------------------------------------------------------ append number

    @Test
    fun `an append to a contiguous film takes the next number`() {
        val names = (1..5).map { "frame_%04d.jpg".format(it) }
        assertEquals(6, Projects.appendNumber(names, 5))
        assertEquals(1, Projects.appendNumber(emptyList(), 0))
    }

    /**
     * The bug: an insert killed after opening its slot and before filling it leaves
     * frames 1-3 and 5-11. Reopened, that counts as 10 frames, and an append at
     * count + 1 was named frame_0011 -- renamed over the film's last frame.
     */
    @Test
    fun `an append never takes the name of a frame already on disk`() {
        val names = ((1..3) + (5..11)).map { "frame_%04d.jpg".format(it) }
        val n = Projects.appendNumber(names, names.size)
        assertEquals(12, n)
        assertTrue("frame_%04d.jpg".format(n) !in names)
    }

    @Test
    fun `a count ahead of the names on disk still wins`() {
        // A frame counted in this session whose file has not been listed yet.
        assertEquals(7, Projects.appendNumber(listOf("frame_0001.jpg"), 6))
    }

    // ------------------------------------------------------------ swap recovery

    private fun frames(vararg n: Int, ext: String = "jpg") =
        n.map { "frame_%04d.$ext".format(it) }.toSet()

    @Test
    fun `a swap name carries both slots`() {
        assertEquals("swap_0004_0005.jpg", Projects.swapName(4, 5, "jpg"))
        assertEquals("frame_0004.dng",
            Projects.swapHome("swap_0004_0005.dng", frames(1, 2, 3, 5, ext = "dng")))
    }

    /** Killed after A went out: A's slot is empty, so it goes back and nothing changed. */
    @Test
    fun `killed after the first rename the frame goes back to its own slot`() {
        val present = frames(1, 2, 3, 5, 6) + "swap_0004_0005.jpg"
        assertEquals("frame_0004.jpg", Projects.swapHome("swap_0004_0005.jpg", present))
    }

    /** Killed after B moved into A: B's slot is empty, so the swap is finished. */
    @Test
    fun `killed after the second rename the swap is finished`() {
        val present = frames(1, 2, 3, 4, 6) + "swap_0004_0005.jpg"
        assertEquals("frame_0005.jpg", Projects.swapHome("swap_0004_0005.jpg", present))
    }

    /** Moving earlier: A is the later frame. */
    @Test
    fun `a move earlier recovers the same way`() {
        assertEquals("frame_0005.jpg",
            Projects.swapHome("swap_0005_0004.jpg", frames(1, 2, 3, 4, 6)))
        assertEquals("frame_0004.jpg",
            Projects.swapHome("swap_0005_0004.jpg", frames(1, 2, 3, 5, 6)))
    }

    /** Both slots full: renaming anywhere would replace a frame, so it stays put. */
    @Test
    fun `a stranded frame with no empty slot is never renamed over anything`() {
        assertEquals(null, Projects.swapHome("swap_0004_0005.jpg", frames(1, 2, 3, 4, 5, 6)))
    }

    @Test
    fun `the old fixed swap name is placed by the one gap`() {
        // Moving the last frame earlier, killed after the first rename.
        assertEquals("frame_0006.jpg", Projects.swapHome("swap_.jpg", frames(1, 2, 3, 4, 5)))
        // Killed after the second: the gap is the neighbour's slot.
        assertEquals("frame_0003.jpg", Projects.swapHome("swap_.jpg", frames(1, 2, 4, 5, 6)))
        // Two gaps: no telling which is the swap's.
        assertEquals(null, Projects.swapHome("swap_.jpg", frames(1, 3, 5, 6)))
    }

    @Test
    fun `names that are not swaps have no home`() {
        assertEquals(null, Projects.swapHome("frame_0004.jpg", frames(1, 2)))
        assertEquals(null, Projects.swapHome("swap_.dng", frames(1, 2)))
    }

    // ---------------------------------------------------- an insert that failed

    /**
     * An insert opens slot 4 by moving 4-6 up to 5-7. When its picture cannot be
     * placed, the slot is closed again and the film is as it was.
     */
    @Test
    fun `an unfilled insert slot is closed lowest first`() {
        val names = listOf(1, 2, 3, 5, 6, 7).map { "frame_%04d.jpg".format(it) }
        assertEquals(
            listOf("frame_0005" to "frame_0004", "frame_0006" to "frame_0005",
                "frame_0007" to "frame_0006"),
            Projects.closeGapPlan(names, 4))
    }

    @Test
    fun `closing a slot that is not empty does nothing`() {
        val names = (1..5).map { "frame_%04d.jpg".format(it) }
        assertEquals(emptyList<Pair<String, String>>(), Projects.closeGapPlan(names, 3))
    }

    @Test
    fun `an insert at the end leaves nothing to close`() {
        val names = (1..5).map { "frame_%04d.jpg".format(it) }
        assertEquals(emptyList<Pair<String, String>>(), Projects.closeGapPlan(names, 6))
    }

    @Test
    fun `frames past a second gap are not moved`() {
        val names = listOf(1, 2, 4, 5, 8, 9).map { "frame_%04d.jpg".format(it) }
        assertEquals(listOf("frame_0004" to "frame_0003", "frame_0005" to "frame_0004"),
            Projects.closeGapPlan(names, 3))
    }

    // ------------------------------------------------- the size of a filled film

    private val hd = Export.Size(1920, 1080)
    private val full = Export.Size(4096, 3072)

    /**
     * The bug: 1920x1080 frames imported into an empty film, whose recorded size was
     * the app default, and the next shutter press shot 4096x3072 into it.
     */
    @Test
    fun `an empty film takes the size of the frames put into it`() {
        assertEquals(hd, Projects.sizeToAdopt(wasEmpty = true, current = full, first = hd))
        assertEquals(hd, Projects.sizeToAdopt(wasEmpty = true, current = null, first = hd))
    }

    @Test
    fun `a film that already had frames keeps its size`() {
        assertEquals(null, Projects.sizeToAdopt(wasEmpty = false, current = full, first = hd))
    }

    @Test
    fun `nothing changes when the size already matches or cannot be read`() {
        assertEquals(null, Projects.sizeToAdopt(wasEmpty = true, current = hd, first = hd))
        assertEquals(null, Projects.sizeToAdopt(wasEmpty = true, current = full, first = null))
    }

    // ---------------------------------------------------------- the given name

    @Test
    fun `a named film opens the rename box with its name`() {
        assertEquals("tove", Projects.givenName("20260830-2020 tove"))
        assertEquals("tove at Rare Bird", Projects.givenName("20260830-2020 tove at Rare Bird"))
        assertEquals("tove-3 copy", Projects.givenName("20260830-2020 tove-3 copy"))
        assertEquals("tove copy-2", Projects.givenName("20260830-2020 tove copy-2"))
    }

    @Test
    fun `an unnamed film opens the rename box empty`() {
        assertEquals("", Projects.givenName("20260830-2020"))
        assertEquals("", Projects.givenName("20260830-2020-2"))
        assertEquals("copy", Projects.givenName("20260830-2020 copy"))
    }

    @Test
    fun `a name without a stamp is offered whole`() {
        assertEquals("imported film", Projects.givenName("imported film"))
    }
}
