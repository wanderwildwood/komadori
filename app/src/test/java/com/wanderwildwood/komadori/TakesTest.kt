package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TakesTest {
    private fun t(g: Int, n: Int) = FrameMeta(take = TakeTag(g, n))
    private val none = FrameMeta.NONE
    private fun kept(id: Int, g: Int, n: Int, count: Int) =
        History.Cut(id, 0, List(count) { 1 }, List(count) { t(g, n) }, 0L, History.Kind.TAKE_OUT)

    @Test fun aKeptTakeWhoseStretchIsGoneFromTheFilmIsOrphaned() {
        val m = listOf(none, t(1, 2), t(1, 2), none)
        val inFilm = kept(10, 1, 1, 2)
        val gone = kept(11, 2, 1, 3)
        val alsoGone = kept(12, 2, 2, 1)
        val cut = History.Cut(13, 1, listOf(1), listOf(none), 0L, History.Kind.CUT_BACK)
        assertEquals(listOf(gone, alsoGone), Takes.orphaned(listOf(inFilm, gone, alsoGone, cut), m))
        // A retake left before its first frame: the whole film was the stretch.
        assertEquals(listOf(inFilm), Takes.orphaned(listOf(inFilm), emptyList()))
    }

    @Test fun theRunAroundAFrameIsItsStretch() {
        val m = listOf(none, t(1, 2), t(1, 2), t(1, 2), none, t(2, 1))
        assertEquals(1..3, Takes.runAt(m, 2))
        assertEquals(1..3, Takes.runAt(m, 1))
        assertEquals(5..5, Takes.runAt(m, 5))
        assertNull(Takes.runAt(m, 0))
        assertNull(Takes.runAt(m, 9))
    }

    @Test fun aStretchIsOneOnlyWhenEveryFrameSaysSo() {
        val m = listOf(t(1, 1), t(1, 1), none, t(2, 1))
        assertEquals(TakeTag(1, 1), Takes.groupOf(m, 0..1))
        assertNull(Takes.groupOf(m, 0..2))
        assertNull(Takes.groupOf(m, 2..2))
    }

    @Test fun newNumbersGoPastTheFilmAndTheKeptTakes() {
        val m = listOf(t(1, 2), none, t(3, 1))
        val k = listOf(kept(10, 1, 1, 2), kept(11, 4, 1, 1), kept(12, 1, 5, 1))
        assertEquals(5, Takes.nextGroup(m, k))
        assertEquals(1, Takes.nextGroup(emptyList(), emptyList()))
        assertEquals(6, Takes.nextNumber(1, m, k))
        assertEquals(2, Takes.nextNumber(3, m, k))
        assertEquals(1, Takes.nextNumber(7, m, k))
    }

    @Test fun theListHasTheTakeInTheFilmAmongTheKeptOnesInNumberOrder() {
        val m = listOf(none, t(1, 2), t(1, 2), t(1, 2))
        val k = listOf(kept(10, 1, 1, 5), kept(11, 2, 1, 1), kept(12, 1, 3, 2))
        val e = Takes.entries(1, 1..3, m, k)
        assertEquals(listOf(1, 2, 3), e.map { it.number })
        assertEquals(listOf(5, 3, 2), e.map { it.count })
        assertEquals(listOf(10, null, 12), e.map { it.kept?.id })
    }

    @Test fun swapAndOutOrdersKeepEverythingElseInPlace() {
        assertEquals(listOf(0, 1, -1, -2, 5, 6), Takes.swapOrder(7, 2, 3, 2))
        assertEquals(listOf(-1, 0, 1), Takes.swapOrder(2, 0, 0, 1))
        assertEquals(listOf(0, 1, 2, -1), Takes.swapOrder(4, 3, 1, 1))
        assertEquals(listOf(0, 4, 5), Takes.outOrder(6, 1..3))
        assertEquals(emptyList<Int>(), Takes.outOrder(2, 0..1))
    }

    @Test fun theTagIsWrittenAndReadBackAndABadOneRefused() {
        val m = FrameMeta(label = "ah", take = TakeTag(3, 12))
        val line = FrameData.encode(4, m)!!
        assertEquals(4 to m, FrameData.decode(line))
        assertNull(FrameData.decode("fx=1 take=0.2"))
        assertNull(FrameData.decode("fx=1 take=x"))
        assertEquals(FrameMeta.NONE, FrameData.decode("fx=1 unknown=5")?.second)
    }

    @Test fun takeKindsAreKeptAndAreNotCuts() {
        assert(History.Kind.TAKE_OUT.keepsCut && History.Kind.TAKE_SWAP.keepsCut)
        assert(History.Kind.TAKE_OUT.isTake && !History.Kind.CUT_BACK.isTake)
    }

    @Test fun `a new take takes over the old take's scene starts and lines at the same places`() {
        val out = listOf(FrameMeta(scene = "Kitchen", label = "cup"), FrameMeta.NONE, FrameMeta(voice = 3))
        val tag = TakeTag(1, 2)
        assertEquals(FrameMeta(take = tag, scene = "Kitchen"), Takes.newTakeMeta(out, 0, tag))
        assertEquals(FrameMeta(take = tag), Takes.newTakeMeta(out, 1, tag))
        assertEquals(FrameMeta(take = tag, voice = 3), Takes.newTakeMeta(out, 2, tag))
        // Past the old take's end there is nothing to take over.
        assertEquals(FrameMeta(take = tag), Takes.newTakeMeta(out, 3, tag))
        // A new take of two frames leaves the line on the old take's third behind; one of three does not.
        assertEquals(true, Takes.leftBehind(out, 2))
        assertEquals(false, Takes.leftBehind(out, 3))
    }
}
