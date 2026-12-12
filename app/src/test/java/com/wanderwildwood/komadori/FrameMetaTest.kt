package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameMetaTest {

    private fun card(t: String, dark: Boolean = true) = FrameMeta(card = Card(t, dark))

    @Test
    fun `nothing to say writes nothing`() {
        assertNull(FrameData.encode(3, FrameMeta.NONE))
        assertEquals(emptyList<String>(), FrameData.encodeLines(List(5) { FrameMeta.NONE }))
    }

    @Test
    fun `a card survives the trip through a line, awkward characters and all`() {
        val text = "THE END\nfin = 100% \"done\" & more+more · 駒撮り"
        for (dark in listOf(true, false)) {
            val line = FrameData.encode(7, card(text, dark))!!
            assertTrue(line.startsWith(FrameData.KEY))
            assertTrue("a field split on a space: $line", line.split(' ').size == 2)
            assertTrue("a newline got into the line", !line.contains('\n'))
            assertEquals(7 to card(text, dark), FrameData.decode(line))
        }
    }

    @Test
    fun `a line that is not ours, or is damaged, is refused`() {
        assertNull(FrameData.decode("fps=24"))
        assertNull(FrameData.decode("3"))
        assertNull(FrameData.decode("fx="))
        assertNull(FrameData.decode("fx=-1 card=d:x"))
        assertNull(FrameData.decode("fx=two card=d:x"))
        assertNull(FrameData.decode("fx=1 card=q:x"))
    }

    @Test
    fun `an unknown field is skipped, the rest kept`() {
        assertEquals(2 to card("hi"), FrameData.decode("fx=2 sparkle=9 card=d:hi"))
    }

    @Test
    fun `lines go back to their own positions`() {
        val list = listOf(FrameMeta.NONE, card("a"), FrameMeta.NONE, card("b", false))
        val back = FrameData.decodeLines(listOf("fps=12") + FrameData.encodeLines(list) + "1", 4)
        assertEquals(list, back)
    }

    @Test
    fun `a line past the end of the film is dropped, not wrapped`() {
        val back = FrameData.decodeLines(listOf("fx=9 card=d:x"), 3)
        assertEquals(List(3) { FrameMeta.NONE }, back)
    }

    @Test
    fun `fit pads and cuts from the end, as the holds are`() {
        val l = mutableListOf(card("a"))
        FrameData.fit(l, 3)
        assertEquals(listOf(card("a"), FrameMeta.NONE, FrameMeta.NONE), l)
        FrameData.fit(l, 1)
        assertEquals(listOf(card("a")), l)
    }

    // ------------------------------------------------ through every renumber order

    private val film = listOf(card("0"), card("1"), FrameMeta.NONE, card("3"), card("4"))

    /** The data must land exactly where the holds land, for every order Clip makes. */
    private fun inStep(order: List<Int>, clipMeta: List<FrameMeta> = emptyList()) {
        val holds = listOf(10, 11, 12, 13, 14)
        val clipHolds = clipMeta.indices.map { 100 + it }
        val newHolds = Clip.holdsAfter(order, holds, clipHolds)
        val newMeta = FrameData.after(order, film, clipMeta)
        assertEquals(newHolds.size, newMeta.size)
        for (i in order.indices) {
            val h = newHolds[i]
            val expected = if (h >= 100) clipMeta[h - 100] else film[h - 10]
            assertEquals("position $i of $order", expected, newMeta[i])
        }
    }

    @Test
    fun `a delete keeps the data in step with the holds`() {
        inStep(Clip.orderAfterDelete(5, 1, 2))
        assertEquals(listOf(card("0"), card("3"), card("4")),
            FrameData.after(Clip.orderAfterDelete(5, 1, 2), film, emptyList()))
    }

    @Test
    fun `a paste brings the clipboard's own data`() {
        val clip = listOf(card("c0"), FrameMeta.NONE)
        inStep(Clip.orderAfterPaste(5, 2, 2), clip)
        assertEquals(card("c0"), FrameData.after(Clip.orderAfterPaste(5, 2, 2), film, clip)[2])
    }

    @Test
    fun `a move and every destination keep it in step`() {
        for (dest in 0..3) inStep(Clip.orderAfterMove(5, 1, 2, dest))
    }

    @Test
    fun `a clipboard with no data is nothing-to-say, not a neighbour's`() {
        val got = FrameData.after(Clip.orderAfterPaste(5, 0, 2), film, emptyList())
        assertEquals(FrameMeta.NONE, got[0])
        assertEquals(FrameMeta.NONE, got[1])
        assertEquals(card("0"), got[2])
    }

    // ------------------------------------- the capture and recovery paths on main

    /**
     * The activity's own steps, as list operations: the data moves only once the
     * picture is placed, at exactly the position the hold goes to.
     */
    private fun insertAfterPlacement(meta: List<FrameMeta>, at: Int, placed: Boolean, m: FrameMeta) =
        meta.toMutableList().also { if (placed) it.add(at.coerceIn(0, it.size), m) }

    @Test
    fun `a failed insert leaves the data, and the names, exactly as they were`() {
        assertEquals(film, insertAfterPlacement(film, 2, placed = false, m = card("new")))
        // The slot shiftUp opened at frame 3 is closed again, frame for frame, so
        // position i is the picture it was and still lines up with film[i].
        val afterShift = listOf(1, 2, 4, 5, 6).map { "frame_%04d.jpg".format(it) }
        val plan = Projects.closeGapPlan(afterShift, 3)
        assertEquals(listOf("frame_0004" to "frame_0003", "frame_0005" to "frame_0004",
            "frame_0006" to "frame_0005"), plan)
        assertEquals(film.size, afterShift.size)
    }

    @Test
    fun `a placed insert puts the data where the hold goes`() {
        val got = insertAfterPlacement(film, 2, placed = true, m = card("new"))
        assertEquals(listOf(card("0"), card("1"), card("new"), FrameMeta.NONE, card("3"), card("4")), got)
    }

    @Test
    fun `an undo after a range cut lands at the end, with its own data`() {
        // Delete the last frame (it goes to the trash with its data), then cut 0-1.
        val deleted = film.last()
        val afterDelete = film.dropLast(1)
        val afterCut = FrameData.after(Clip.orderAfterDelete(afterDelete.size, 0, 1), afterDelete, emptyList())
        val slot = Projects.undoSlot(film.lastIndex, afterCut.size)
        assertEquals(afterCut.size, slot)
        val restored = afterCut.toMutableList().also { it.add(slot, deleted) }
        assertEquals(listOf(FrameMeta.NONE, card("3"), card("4")), restored)
    }

    @Test
    fun `an append is numbered past any gap but its data goes on the end`() {
        val names = listOf(1, 2, 4).map { "frame_%04d.jpg".format(it) }
        assertEquals(5, Projects.appendNumber(names, 3))
        // Frames are listed by number, so the appended one is last in the film, and
        // the data is positional: the end of the list is its place.
        val got = insertAfterPlacement(film.take(3), 3, placed = true, m = card("appended"))
        assertEquals(card("appended"), got.last())
    }

    @Test
    fun `a swap killed after its first rename goes home, so the data never moved`() {
        val present = setOf("frame_0001.jpg", "frame_0003.jpg", Projects.swapName(2, 3, "jpg"))
        // Both frames out to the src_ names of the places they were shot at; the
        // recovery that follows puts them back there, under the data that is theirs.
        assertEquals(listOf("frame_0003.jpg" to "src_0003.jpg", "swap_0002_0003.jpg" to "src_0002.jpg"),
            Projects.unswap(present).last)
    }

    // ------------------------------------------------ the plan and the clipboard

    @Test
    fun `a range plan carries the data, and an old plan reads as none`() {
        val order = Clip.orderAfterMove(5, 0, 1, 3)
        val holds = Clip.holdsAfter(order, listOf(1, 2, 3, 4, 5), emptyList())
        val meta = FrameData.after(order, film, emptyList())
        val plan = Clip.decodePlan(Clip.encodePlan(order, holds, meta))!!
        assertEquals(order, plan.order)
        assertEquals(holds, plan.holds)
        assertEquals(meta, plan.meta)

        val old = Clip.decodePlan(Clip.encodePlan(order, holds))!!
        assertEquals(List(5) { FrameMeta.NONE }, old.meta)
    }

    @Test
    fun `deleting every frame is still a plan`() {
        val plan = Clip.decodePlan(Clip.encodePlan(emptyList(), emptyList(), emptyList()))
        assertEquals(emptyList<FrameMeta>(), plan?.meta)
    }

    @Test
    fun `the clipboard carries the data after its holds`() {
        val m = Clip.Manifest("seq", 4096, 3072, listOf(3, 5), listOf(card("T i t l e"), FrameMeta.NONE))
        val text = Clip.encodeManifest(m)
        assertEquals(m, Clip.decodeManifest(text))
        // A build that knows nothing of it still reads the holds: they come first.
        val holdLines = text.lines().dropWhile { !it.startsWith("n=") }.drop(1).take(2)
        assertEquals(listOf("3", "5"), holdLines)
    }

    @Test
    fun `a clipboard from before reads as no data`() {
        val old = "clip1\nfrom=seq\nw=10\nh=10\nn=2\n3\n5"
        assertEquals(emptyList<FrameMeta>(), Clip.decodeManifest(old)?.meta)
    }
}
