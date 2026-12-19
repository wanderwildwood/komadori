package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The arithmetic behind moving a run of frames.
 *
 * Written against worked examples rather than against the implementation, because
 * the whole point of pulling this out of the activity is that "shift everything
 * after the gap up by the number of frames pasted" reads as obviously correct and
 * is off by one in two of the four directions.
 */
class ClipTest {

    // ------------------------------------------------------------------ delete

    @Test
    fun `deleting a run in the middle keeps both ends in order`() {
        // 0 1 2 3 4 5 6, take out 2..4
        assertEquals(listOf(0, 1, 5, 6), Clip.orderAfterDelete(7, 2, 4))
    }

    @Test
    fun `a marked range is inclusive at both ends`() {
        // Mark in at 3 and out at 3 removes exactly one frame, not none.
        assertEquals(listOf(0, 1, 2, 4), Clip.orderAfterDelete(5, 3, 3))
    }

    @Test
    fun `marks given backwards mean the same run`() {
        assertEquals(Clip.orderAfterDelete(7, 2, 4), Clip.orderAfterDelete(7, 4, 2))
    }

    @Test
    fun `deleting the head and the tail`() {
        assertEquals(listOf(3, 4), Clip.orderAfterDelete(5, 0, 2))
        assertEquals(listOf(0, 1), Clip.orderAfterDelete(5, 2, 4))
    }

    @Test
    fun `deleting everything leaves nothing`() {
        assertEquals(emptyList<Int>(), Clip.orderAfterDelete(4, 0, 3))
    }

    // ------------------------------------------------------------------- paste

    @Test
    fun `pasting in the middle pushes the tail along`() {
        // Two clipboard frames land at position 2 of 0 1 2 3.
        assertEquals(listOf(0, 1, -1, -2, 2, 3), Clip.orderAfterPaste(4, 2, 2))
    }

    @Test
    fun `pasting at the end appends`() {
        assertEquals(listOf(0, 1, 2, -1), Clip.orderAfterPaste(3, 3, 1))
    }

    @Test
    fun `pasting at the start puts the run in front`() {
        assertEquals(listOf(-1, -2, 0, 1), Clip.orderAfterPaste(2, 0, 2))
    }

    @Test
    fun `pasting into an empty sequence is just the clipboard`() {
        assertEquals(listOf(-1, -2, -3), Clip.orderAfterPaste(0, 0, 3))
    }

    @Test
    fun `a paste past the end still lands at the end rather than leaving a hole`() {
        assertEquals(listOf(0, 1, -1), Clip.orderAfterPaste(2, 99, 1))
    }

    @Test
    fun `every clipboard frame appears exactly once and in order`() {
        val order = Clip.orderAfterPaste(6, 3, 4)
        val pasted = order.filter { it < 0 }
        assertEquals(listOf(-1, -2, -3, -4), pasted)
        assertEquals(10, order.size)
    }

    // -------------------------------------------------------------------- move

    @Test
    fun `moving a run later`() {
        // 0 1 2 3 4 5, lift 1..2 -> rest is 0 3 4 5; put it back at index 2.
        assertEquals(listOf(0, 3, 1, 2, 4, 5), Clip.orderAfterMove(6, 1, 2, 2))
    }

    @Test
    fun `moving a run earlier`() {
        // lift 3..4 -> rest is 0 1 2 5; put it back at index 1.
        assertEquals(listOf(0, 3, 4, 1, 2, 5), Clip.orderAfterMove(6, 3, 4, 1))
    }

    @Test
    fun `moving a run to the front and to the back`() {
        assertEquals(listOf(2, 3, 0, 1, 4), Clip.orderAfterMove(5, 2, 3, 0))
        assertEquals(listOf(0, 1, 4, 2, 3), Clip.orderAfterMove(5, 2, 3, 3))
    }

    @Test
    fun `a move keeps every frame exactly once`() {
        for (lo in 0 until 6) for (hi in lo until 6) for (dest in 0..(6 - (hi - lo + 1))) {
            val order = Clip.orderAfterMove(6, lo, hi, dest)
            assertEquals("size for $lo..$hi -> $dest", 6, order.size)
            assertEquals("permutation for $lo..$hi -> $dest",
                (0 until 6).toList(), order.sorted())
        }
    }

    @Test
    fun `a move keeps the run itself in order`() {
        val order = Clip.orderAfterMove(8, 2, 5, 1)
        val run = order.filter { it in 2..5 }
        assertEquals(listOf(2, 3, 4, 5), run)
    }

    // --------------------------------------------------- picking a destination

    /**
     * The conversion the animator's tap has to go through. They point at a frame in
     * the sequence they can see, which still contains the run being moved.
     */
    @Test
    fun `landing after a frame before the run`() {
        // 0 1 2 3 4 5, moving 3..4, dropped after frame 1 -> before old frame 2.
        val dest = Clip.destAfterFrame(6, 3, 4, 1)
        assertEquals(listOf(0, 1, 3, 4, 2, 5), Clip.orderAfterMove(6, 3, 4, dest))
    }

    @Test
    fun `landing after a frame beyond the run`() {
        // moving 1..2, dropped after frame 4 -> the run follows old frame 4.
        val dest = Clip.destAfterFrame(6, 1, 2, 4)
        assertEquals(listOf(0, 3, 4, 1, 2, 5), Clip.orderAfterMove(6, 1, 2, dest))
    }

    /**
     * Dropping a run onto itself has to be a no-op. An index computed without this
     * case lands the run inside the gap it just left, which reorders it.
     */
    @Test
    fun `landing inside the run leaves it exactly where it was`() {
        for (target in 2..4) {
            val dest = Clip.destAfterFrame(7, 2, 4, target)
            assertEquals("dropped on frame $target",
                Clip.identity(7), Clip.orderAfterMove(7, 2, 4, dest))
        }
    }

    // ------------------------------------------------------------------- holds

    @Test
    fun `holds travel with their frames`() {
        val current = listOf(1, 4, 1, 2)
        val clip = listOf(6, 6)
        // 0 1 2 3 with two clipboard frames pasted at 2
        val order = Clip.orderAfterPaste(4, 2, 2)
        assertEquals(listOf(1, 4, 6, 6, 1, 2), Clip.holdsAfter(order, current, clip))
    }

    @Test
    fun `a moved run carries its own beat`() {
        val current = listOf(1, 8, 8, 1, 1)
        val order = Clip.orderAfterMove(5, 1, 2, 3)
        assertEquals(listOf(1, 1, 1, 8, 8), Clip.holdsAfter(order, current, emptyList()))
    }

    /**
     * A hold list shorter than the sequence must not shift every later hold up by
     * one, which is what falling off the end of the list would do.
     */
    @Test
    fun `a missing hold falls back to one rather than shifting the rest`() {
        val current = listOf(1, 3)          // shorter than the sequence
        val order = listOf(0, 1, 2, 3)
        assertEquals(listOf(1, 3, 1, 1), Clip.holdsAfter(order, current, emptyList()))
    }

    @Test
    fun `a hold below one is never written back`() {
        assertEquals(listOf(1, 1), Clip.holdsAfter(listOf(0, 1), listOf(0, -4), emptyList()))
    }

    // ---------------------------------------------------------------- manifest

    @Test
    fun `a manifest survives a round trip`() {
        val m = Clip.Manifest("20260830-2020", 4096, 3072, listOf(1, 2, 1))
        val back = Clip.decodeManifest(Clip.encodeManifest(m))
        assertEquals(m, back)
    }

    @Test
    fun `a truncated manifest is refused rather than half read`() {
        val text = Clip.encodeManifest(Clip.Manifest("x", 4096, 3072, listOf(1, 2, 3)))
        // Killed part way through writing the holds.
        val cut = text.substring(0, text.length - 3)
        assertNull(Clip.decodeManifest(cut))
    }

    @Test
    fun `a manifest from a future version is refused`() {
        val text = Clip.encodeManifest(Clip.Manifest("x", 100, 100, listOf(1)))
        assertNull(Clip.decodeManifest(text.replace("clip1", "clip2")))
    }

    @Test
    fun `a manifest with no frames is refused`() {
        assertNull(Clip.decodeManifest("clip1\nfrom=x\nw=10\nh=10\nn=0\n"))
    }

    @Test
    fun `a manifest with an unreadable size is refused`() {
        assertNull(Clip.decodeManifest("clip1\nfrom=x\nw=wide\nh=10\nn=1\n1"))
    }

    @Test
    fun `a source name containing a newline cannot forge extra fields`() {
        val m = Clip.Manifest("a\nw=1", 4096, 3072, listOf(1))
        val back = Clip.decodeManifest(Clip.encodeManifest(m))
        assertNotNull(back)
        assertEquals(4096, back!!.width)
    }

    // -------------------------------------------------------------------- plan

    @Test
    fun `a plan survives a round trip, negatives included`() {
        val order = listOf(0, 1, -1, -2, 2, 3)
        val holds = listOf(1, 2, 6, 6, 1, 1)
        assertEquals(Clip.Plan(order, holds),
            Clip.decodePlan(Clip.encodePlan(order, holds)))
    }

    @Test
    fun `an empty plan is a real answer, not a failure`() {
        assertEquals(Clip.Plan(emptyList(), emptyList()),
            Clip.decodePlan(Clip.encodePlan(emptyList(), emptyList())))
    }

    @Test
    fun `a corrupt plan is refused`() {
        assertNull(Clip.decodePlan("plan1\n0,1,banana\n1,1,1"))
        assertNull(Clip.decodePlan("plan2\n0,1\n1,1"))
        assertNull(Clip.decodePlan(""))
    }

    /**
     * A plan cut off part way through being written describes a sequence whose
     * frames and holds disagree. Acting on it would put each frame on the previous
     * frame's beat, which plays as a subtly wrong film rather than a broken one.
     */
    @Test
    fun `a plan whose halves disagree is refused`() {
        assertNull(Clip.decodePlan("plan1\n0,1,2\n1,1"))
        assertNull(Clip.decodePlan(Clip.encodePlan(listOf(0, 1), listOf(1, 1)).dropLast(2)))
    }

    @Test
    fun `a plan missing its holds line is refused`() {
        assertNull(Clip.decodePlan("plan1\n0,1"))
    }

    /**
     * The property every operation has to hold: whatever the order says, each
     * surviving source frame appears at most once. A repeated source would mean two
     * frames of the finished film are the same photograph.
     */
    @Test
    fun `no operation ever names a source twice`() {
        val orders = mutableListOf<List<Int>>()
        for (lo in 0 until 5) for (hi in lo until 5) {
            orders.add(Clip.orderAfterDelete(5, lo, hi))
            for (d in 0..(5 - (hi - lo + 1))) orders.add(Clip.orderAfterMove(5, lo, hi, d))
        }
        for (at in 0..5) orders.add(Clip.orderAfterPaste(5, at, 3))
        for (order in orders) {
            val kept = order.filter { it >= 0 }
            assertEquals("duplicate source in $order", kept.size, kept.toSet().size)
            val pasted = order.filter { it < 0 }
            assertEquals("duplicate clipboard entry in $order", pasted.size, pasted.toSet().size)
            assertTrue("out of range in $order", kept.all { it in 0 until 5 })
        }
    }

    // ------------------------------------------------------------------ paste data

    @Test fun `a narration line travels only within its own film and only while its sound is there`() {
        val meta = listOf(FrameMeta(voice = 1, scene = "Kitchen"), FrameMeta(voice = 2), FrameMeta.NONE)
        val live = setOf(1)
        // Into another film: its numbers name that film's own lines, so none goes.
        assertEquals(listOf(FrameMeta(scene = "Kitchen"), FrameMeta.NONE, FrameMeta.NONE),
            Clip.metaForPaste(meta, sameFilm = false) { it in live })
        // Within the film: a line whose sound is still there goes; a deleted one does not come back.
        assertEquals(listOf(FrameMeta(voice = 1, scene = "Kitchen"), FrameMeta.NONE, FrameMeta.NONE),
            Clip.metaForPaste(meta, sameFilm = true) { it in live })
    }

    @Test
    fun aClipboardNamesItsLinesOnlyInItsOwnFilm() {
        val clip = Clip.Manifest("film-a", 4, 3, listOf(1, 1, 1),
            listOf(FrameMeta(voice = 2), FrameMeta.NONE, FrameMeta(voice = 5)))
        assertEquals(setOf(2, 5), Clip.voicesNamed(clip, "film-a"))
        assertEquals(emptySet<Int>(), Clip.voicesNamed(clip, "film-b"))
        assertEquals(emptySet<Int>(), Clip.voicesNamed(null, "film-a"))
    }
}
