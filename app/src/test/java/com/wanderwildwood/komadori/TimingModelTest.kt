package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Timing's arithmetic: which rates are offered, how a hold is shown as beats, a film's
 * length in beats and seconds, and the ruler of the whole film, a block to a frame.
 */
class TimingModelTest {

    // ------------------------------------------------------------- rates

    @Test fun `five rates are offered, and the film's own in its place when it is another`() {
        assertEquals(listOf(8, 10, 12, 15, 24), TimingModel.rates(12))
        assertEquals(listOf(8, 10, 12, 15, 24), TimingModel.rates(24))
        assertEquals(listOf(8, 10, 12, 15, 18, 24), TimingModel.rates(18))
        assertEquals(listOf(1, 8, 10, 12, 15, 24), TimingModel.rates(1))
        assertEquals(listOf(8, 10, 12, 15, 24, 30), TimingModel.rates(30))
        // A rate that is not one is not offered as one.
        assertEquals(listOf(8, 10, 12, 15, 24), TimingModel.rates(0))
    }

    // ------------------------------------------------------------- beats

    @Test fun `a hold is shown on five squares, or as many as it has`() {
        assertEquals(5, TimingModel.squares(1))
        assertEquals(5, TimingModel.squares(5))
        assertEquals(8, TimingModel.squares(8))
        // Frames that differ have no one hold: the five, all empty.
        assertEquals(5, TimingModel.squares(null))
        assertEquals(TimingModel.MAX_SQUARES, TimingModel.squares(60))
    }

    @Test fun `the plus is one beat longer, and never shorter than one past the squares`() {
        assertEquals(6, TimingModel.longer(1))
        assertEquals(6, TimingModel.longer(3))
        assertEquals(6, TimingModel.longer(5))
        assertEquals(7, TimingModel.longer(6))
        assertEquals(25, TimingModel.longer(24))
        assertEquals(6, TimingModel.longer(null))
        assertEquals(TimingModel.MAX_HOLD, TimingModel.longer(99))
        assertEquals(TimingModel.MAX_HOLD, TimingModel.longer(500))
    }

    @Test fun `the frames in scope share a hold, or have none to show`() {
        val holds = listOf(1, 3, 3, 3, 2)
        assertEquals(3, TimingModel.shared(holds, 1..3))
        assertEquals(1, TimingModel.shared(holds, 0..0))
        assertNull(TimingModel.shared(holds, 0..1))
        assertNull(TimingModel.shared(holds, null))
        assertNull(TimingModel.shared(emptyList(), 0..0))
        // A frame with no hold on record plays for one beat.
        assertEquals(1, TimingModel.shared(listOf(1), 0..2))
        assertEquals(1, TimingModel.shared(listOf(0, 1), 0..1))
    }

    @Test fun `a film's beats are its holds added up, and its length is its beats over its rate`() {
        // 24 frames, seven of them held for two: 31 beats, 2.6 seconds at twelve a second.
        val holds = List(24) { if (it < 7) 2 else 1 }
        assertEquals(31L, TimingModel.beats(holds, 24))
        assertEquals(Length.of(31, 12), TimingModel.length(holds, 24, 12))
        assertEquals("2.6s", TimingModel.length(holds, 24, 12))
        // The same film at 24 a second is half as long: the rate changes the length, not the beats.
        assertEquals("1.3s", TimingModel.length(holds, 24, 24))
        // Frames with no hold on record count one; holds past the film's end are not counted.
        assertEquals(5L, TimingModel.beats(listOf(2), 4))
        assertEquals(3L, TimingModel.beats(listOf(1, 2, 9, 9), 2))
        assertEquals(0L, TimingModel.beats(emptyList(), 0))
    }

    // ------------------------------------------------------------- the ruler

    private fun gaps(n: Int) = (n - 1) * TimingModel.RULER_GAP_DP

    @Test fun `a block is as wide as its frame is held, and the film fills the room`() {
        val holds = listOf(1, 3, 1, 2, 1)
        val r = TimingModel.ruler(holds, 5, 300f)
        assertEquals(5, r.blocks.size)
        // Eight beats in 300dp less four gaps would be 36.5dp a beat: held to the most a beat is drawn.
        assertEquals(TimingModel.BEAT_MAX_DP, r.beatDp, 0f)
        for (b in r.blocks) assertEquals("frame ${b.index + 1}", holds[b.index] * r.beatDp, b.widthDp, 0.001f)
        // A frame held for three is three times one held for one.
        assertEquals(3f, r.blocks[1].widthDp / r.blocks[0].widthDp, 0.001f)

        // Enough beats to share the room out: the ruler is exactly the room.
        val film = List(24) { if (it < 7) 2 else 1 }
        val fitted = TimingModel.ruler(film, 24, 300f)
        assertEquals((300f - gaps(24)) / 31f, fitted.beatDp, 0.001f)
        assertEquals(300f, fitted.widthDp, 0.01f)
        assertEquals(0f, fitted.blocks.first().leftDp, 0f)
        assertEquals(300f, fitted.blocks.last().rightDp, 0.01f)
    }

    @Test fun `blocks follow one another with a gap, in the film's order`() {
        val r = TimingModel.ruler(listOf(2, 1, 4, 1), 4, 200f)
        for (i in 1 until r.blocks.size) {
            assertEquals(i, r.blocks[i].index)
            assertEquals(r.blocks[i - 1].rightDp + TimingModel.RULER_GAP_DP, r.blocks[i].leftDp, 0.001f)
        }
        assertEquals(r.blocks.last().rightDp, r.widthDp, 0.001f)
    }

    @Test fun `a long film keeps a beat wide enough to tap, and scrolls`() {
        val r = TimingModel.ruler(List(400) { 1 }, 400, 300f)
        assertEquals(TimingModel.BEAT_MIN_DP, r.beatDp, 0f)
        assertEquals(400 * TimingModel.BEAT_MIN_DP + gaps(400), r.widthDp, 0.01f)
        assertTrue(r.widthDp > 300f)
        // The current frame is brought to the middle, and the ends stop at the ends.
        assertEquals(0f, TimingModel.scrollTo(r, 0, 300f), 0f)
        assertEquals(r.widthDp - 300f, TimingModel.scrollTo(r, 399, 300f), 0.01f)
        val mid = TimingModel.scrollTo(r, 200, 300f)
        assertEquals(r.blocks[200].leftDp + r.blocks[200].widthDp / 2f, mid + 150f, 0.01f)
        // A ruler that fits does not scroll at all.
        assertEquals(0f, TimingModel.scrollTo(TimingModel.ruler(listOf(1, 1), 2, 300f), 1, 300f), 0f)
    }

    @Test fun `a tap finds the block it is on, and the nearer one from a gap`() {
        val r = TimingModel.ruler(listOf(1, 3, 1, 2, 1), 5, 300f)
        for (b in r.blocks) {
            assertEquals(b.index, TimingModel.blockAt(r, b.leftDp + 0.1f))
            assertEquals(b.index, TimingModel.blockAt(r, b.leftDp + b.widthDp / 2f))
            assertEquals(b.index, TimingModel.blockAt(r, b.rightDp - 0.1f))
        }
        // In the gap between the first two: whichever edge is nearer.
        val gapStart = r.blocks[0].rightDp
        assertEquals(0, TimingModel.blockAt(r, gapStart + 0.4f))
        assertEquals(1, TimingModel.blockAt(r, gapStart + 1.6f))
        // Past either end is the end.
        assertEquals(0, TimingModel.blockAt(r, -50f))
        assertEquals(4, TimingModel.blockAt(r, r.widthDp + 50f))
        assertNull(TimingModel.blockAt(TimingModel.ruler(emptyList(), 0, 300f), 10f))
    }

    @Test fun `a tap finds its block in a film of thousands, the same as a walk along it would`() {
        val holds = List(3000) { 1 + (it * 7) % 5 }
        val r = TimingModel.ruler(holds, 3000, 300f)
        for (i in listOf(0, 1, 17, 1499, 2998, 2999)) {
            val b = r.blocks[i]
            assertEquals(i, TimingModel.blockAt(r, b.leftDp + b.widthDp / 2f))
        }
        // Only what shows is drawn.
        val shown = TimingModel.visible(r, 1000f, 1300f)
        assertTrue(shown.first > 0 && shown.last < 2999)
        assertTrue(r.blocks[shown.first].rightDp >= 1000f - TimingModel.RULER_GAP_DP)
        assertTrue(r.blocks[shown.last].leftDp <= 1300f + TimingModel.RULER_GAP_DP)
        assertTrue("${shown.count()} blocks for 300dp", shown.count() <= 300f / TimingModel.BEAT_MIN_DP + 2)
    }

    @Test fun `no frames is no ruler rather than a crash`() {
        val r = TimingModel.ruler(emptyList(), 0, 300f)
        assertTrue(r.blocks.isEmpty())
        assertEquals(0f, r.widthDp, 0f)
        assertTrue(TimingModel.visible(r, 0f, 300f).isEmpty())
        assertEquals(0f, TimingModel.scrollTo(r, 0, 300f), 0f)
        // A room of no width still gives blocks a finger can find.
        assertEquals(TimingModel.BEAT_MIN_DP, TimingModel.ruler(listOf(1, 1), 2, 0f).beatDp, 0f)
    }
}
