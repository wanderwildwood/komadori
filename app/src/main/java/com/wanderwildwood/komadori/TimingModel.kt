package com.wanderwildwood.komadori

/**
 * The arithmetic behind the Timing panel, apart from its views so it can be tested off
 * the phone (TimingModelTest).
 *
 * Timing was rows of chips: sixteen rates, eleven holds written "3x · 4", a scope, the
 * marks. It said everything and showed nothing. The panel now shows the film's timing
 * the way it is counted at the table: a few rates to choose from, the frame's hold as
 * beats you can touch, the film's length in frames, beats and seconds, and a ruler of
 * the whole film with a block to a frame, as wide as the frame is held.
 *
 * A beat is one tick of the film's rate: a frame held for three plays for three beats,
 * and a film's length is its beats over its rate.
 */
object TimingModel {

    /** The rates offered at a tap. Any other rate the app allows is behind "other…". */
    val RATES = listOf(8, 10, 12, 15, 24)

    /** The chips to show for a film at [fps]: the usual ones, and the film's own in its place if it is another. */
    fun rates(fps: Int): List<Int> = (RATES + fps).filter { it > 0 }.distinct().sorted()

    /** The squares a hold is shown on to begin with, and the most the row ever grows to. */
    const val SQUARES = 5
    const val MAX_SQUARES = 24

    /** As long as the + will make a hold: a frame on screen for 99 beats is over four seconds at 24. */
    const val MAX_HOLD = 99

    /**
     * How many squares to draw for a frame held [hold] beats (null when the frames in
     * question differ): five, or as many as the hold has, so a hold of eight shows
     * eight filled squares rather than five and a number.
     */
    fun squares(hold: Int?): Int = (hold ?: 0).coerceIn(SQUARES, MAX_SQUARES)

    /** What the + at the end of the row sets: one beat longer than the hold, and never shorter than one past the squares that are always there. */
    fun longer(hold: Int?): Int = (maxOf(hold ?: 1, SQUARES) + 1).coerceAtMost(MAX_HOLD)

    /** The hold every frame of [range] shares, or null when they differ or there are none. */
    fun shared(holds: List<Int>, range: IntRange?): Int? {
        if (range == null || range.isEmpty() || range.first !in holds.indices) return null
        val first = holds[range.first].coerceAtLeast(1)
        for (i in range) if (holds.getOrElse(i) { 1 }.coerceAtLeast(1) != first) return null
        return first
    }

    /** A film's beats: every frame's hold, a frame with none on record counting one. */
    fun beats(holds: List<Int>, frames: Int = holds.size): Long {
        var total = 0L
        for (i in 0 until frames) total += holds.getOrElse(i) { 1 }.coerceAtLeast(1)
        return total
    }

    /** The film's length as [Length] writes it: its beats at [fps]. */
    fun length(holds: List<Int>, frames: Int, fps: Int): String = Length.of(beats(holds, frames), fps)

    // ------------------------------------------------------------- the ruler

    /** Between two blocks. */
    const val RULER_GAP_DP = 2f

    /** The least one beat is drawn: under this a block cannot be tapped or told from its gap, so the ruler scrolls instead. */
    const val BEAT_MIN_DP = 6f

    /** The most one beat is drawn: a film of three frames does not need blocks a thumb wide. */
    const val BEAT_MAX_DP = 28f

    /** One frame on the ruler: where its block starts and how wide it is. */
    data class Block(val index: Int, val leftDp: Float, val widthDp: Float) {
        val rightDp: Float get() = leftDp + widthDp
    }

    /**
     * The whole film as blocks: [widthDp] from the first block's left edge to the last
     * one's right, and [beatDp] the width of one beat. Wider than the room it was made
     * for means it scrolls.
     */
    data class Ruler(val blocks: List<Block>, val widthDp: Float, val beatDp: Float)

    /**
     * One block a frame, as wide as its hold, in [roomDp] if they fit: a beat is the
     * room shared out over the film's beats, held between [BEAT_MIN_DP] and
     * [BEAT_MAX_DP]. A block's width is its beats and nothing else, so a frame held
     * for three is exactly as wide as three frames held for one, less their gaps.
     */
    fun ruler(holds: List<Int>, frames: Int, roomDp: Float): Ruler {
        val n = frames.coerceAtLeast(0)
        if (n == 0) return Ruler(emptyList(), 0f, 0f)
        val total = beats(holds, n)
        val gaps = (n - 1) * RULER_GAP_DP
        val beat = ((roomDp - gaps) / total).coerceIn(BEAT_MIN_DP, BEAT_MAX_DP)
        val blocks = ArrayList<Block>(n)
        var x = 0f
        for (i in 0 until n) {
            val w = holds.getOrElse(i) { 1 }.coerceAtLeast(1) * beat
            blocks.add(Block(i, x, w))
            x += w + RULER_GAP_DP
        }
        return Ruler(blocks, x - RULER_GAP_DP, beat)
    }

    /**
     * The frame whose block is at [xDp], or the nearest one when the touch falls in a
     * gap or past either end. Null only for a film with no frames. A search, not a
     * walk: the ruler of a long film is thousands of blocks.
     */
    fun blockAt(ruler: Ruler, xDp: Float): Int? {
        val b = ruler.blocks
        if (b.isEmpty()) return null
        var lo = 0
        var hi = b.lastIndex
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (b[mid].rightDp < xDp) lo = mid + 1 else hi = mid
        }
        // lo is the first block that ends at or after the touch. A touch in the gap
        // before it belongs to whichever side is nearer.
        if (lo > 0 && xDp < b[lo].leftDp && xDp - b[lo - 1].rightDp < b[lo].leftDp - xDp) return lo - 1
        return lo
    }

    /** The first and last blocks that show in a window from [fromDp] to [toDp], for drawing only those. */
    fun visible(ruler: Ruler, fromDp: Float, toDp: Float): IntRange {
        val first = blockAt(ruler, fromDp) ?: return IntRange.EMPTY
        val last = blockAt(ruler, toDp) ?: return IntRange.EMPTY
        return first..last
    }

    /** How far to scroll so [index]'s block is in the middle of a window [roomDp] wide. */
    fun scrollTo(ruler: Ruler, index: Int, roomDp: Float): Float {
        val b = ruler.blocks.getOrNull(index) ?: return 0f
        return (b.leftDp + b.widthDp / 2f - roomDp / 2f).coerceIn(0f, (ruler.widthDp - roomDp).coerceAtLeast(0f))
    }
}
