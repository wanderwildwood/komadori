package com.wanderwildwood.komadori

/**
 * The frames picked in the Frames view: any of them, in any order of picking, next to
 * each other or not.
 *
 * A long press on a frame starts it with that frame ([start]). A tap adds or removes
 * one ([toggle]). A finger dragged on from the long press picks the run from the frame
 * it began on to the one under it ([dragTo]), on top of whatever was picked before the
 * drag, and gives back what it had taken if the finger comes back -- so a run is
 * measured out, not painted on.
 *
 * Positions are 0-based, as everywhere in the code; a frame's number on screen is one
 * more. Pure, so it is tested off the phone (FramePickTest).
 */
class FramePick(count: Int) {

    /** How many frames the film has. A pick only ever names frames of that film. */
    var count: Int = count.coerceAtLeast(0)
        private set

    private val picked = java.util.TreeSet<Int>()

    /** What was picked when a drag began, and the frame it began on. */
    private var before: Set<Int>? = null
    private var anchor = -1

    val size: Int get() = picked.size
    val isEmpty: Boolean get() = picked.isEmpty()

    fun has(i: Int): Boolean = i in picked

    /** The picked frames, earliest first: the order they stand in the film. */
    fun sorted(): List<Int> = picked.toList()

    /** Add [i], or take it out if it is in. False when [i] is no frame of the film. */
    fun toggle(i: Int): Boolean {
        if (i !in 0 until count) return false
        endDrag()
        if (!picked.remove(i)) picked.add(i)
        return true
    }

    /** A long press: [i] is picked, and a drag from here measures from it. */
    fun start(i: Int): Boolean {
        if (i !in 0 until count) return false
        before = picked.toSet()
        anchor = i
        picked.add(i)
        return true
    }

    /** Whether a drag is under way. */
    val dragging: Boolean get() = anchor >= 0

    /** The finger is over [i]: the run from where the drag began to here, and what was picked before it. */
    fun dragTo(i: Int): Boolean {
        val was = before ?: return false
        if (anchor < 0 || i !in 0 until count) return false
        val now = was + (minOf(anchor, i)..maxOf(anchor, i))
        if (now == picked) return false
        picked.clear()
        picked.addAll(now)
        return true
    }

    fun endDrag() {
        before = null
        anchor = -1
    }

    /** Every frame, or none if every frame is picked already. */
    fun all() {
        endDrag()
        if (picked.size == count) picked.clear()
        else { picked.clear(); picked.addAll(0 until count) }
    }

    fun clear() {
        endDrag()
        picked.clear()
    }

    /**
     * The film is [n] frames long now. A pick made against another length names frames
     * by numbers that mean other pictures, so it is dropped whole rather than trimmed.
     */
    fun resize(n: Int) {
        val to = n.coerceAtLeast(0)
        if (to == count) return
        count = to
        clear()
    }
}

/**
 * What is done to a pick, as orders ([Clip]'s encoding) and as steps of the film's
 * history. A pick that is not one run is a new thing to the app, but not to the
 * mechanism under it: Reorder and History take any order, so a cut of frames 4, 5, 9
 * and 10 is one plan, one step and one Undo, exactly as a cut of 4 to 7 is. Nothing
 * here touches a file.
 *
 * A place to put frames is a gap: gap g is before the frame at position g, so 0 is the
 * start of the film and n is its end, counted in the film as it stands before the edit.
 */
object PickOrders {

    /** [picked] as the mechanism wants it: in the film's order, each frame once, none outside the film. */
    fun clean(n: Int, picked: Collection<Int>): List<Int> =
        picked.filter { it in 0 until n }.distinct().sorted()

    /** Whether [picked] (cleaned) is one unbroken run. */
    fun contiguous(picked: List<Int>): Boolean =
        picked.isNotEmpty() && picked.last() - picked.first() == picked.size - 1

    /** The film with [picked] taken out: a cut, or a delete. */
    fun without(n: Int, picked: Collection<Int>): List<Int> {
        val gone = clean(n, picked).toHashSet()
        return (0 until n).filter { it !in gone }
    }

    /**
     * [picked] lifted out and set down together at [gap], in the order they stood.
     * The frames between them close up; nothing else changes place.
     */
    fun move(n: Int, picked: Collection<Int>, gap: Int): List<Int> {
        val run = clean(n, picked)
        val lifted = run.toHashSet()
        val g = gap.coerceIn(0, n)
        val out = ArrayList<Int>(n)
        for (i in 0 until g) if (i !in lifted) out.add(i)
        out.addAll(run)
        for (i in g until n) if (i !in lifted) out.add(i)
        return out
    }

    /** Where the first of the moved frames stands afterwards: the frames before the gap that stayed. */
    fun landing(n: Int, picked: Collection<Int>, gap: Int): Int {
        val lifted = clean(n, picked).toHashSet()
        return (0 until gap.coerceIn(0, n)).count { it !in lifted }
    }

    /**
     * Reverse (12-15): the picked frames in backwards order, in the places they hold.
     * A run is turned round where it stands; a scattered pick keeps its places and
     * swaps what is in them, the last into the first.
     */
    fun reverse(n: Int, picked: Collection<Int>): List<Int> {
        val run = clean(n, picked)
        val out = (0 until n).toMutableList()
        run.forEachIndexed { i, p -> out[p] = run[run.size - 1 - i] }
        return out
    }

    /**
     * Add reversed copy (12-15): a backwards copy of the picked frames, set down right
     * after the last of them, so the action goes back to where it began. The last
     * picked frame is where it turns and is not repeated (as picked): 1 2 3 4 then
     * 3 2 1. [first] is the order ([Clip]'s encoding: -k the k-th copy), [second] the
     * film position each copy is made from, in the order they go in. Empty when fewer
     * than two frames are picked: one frame has nothing to come back through.
     */
    fun reversedCopy(n: Int, picked: Collection<Int>): Pair<List<Int>, List<Int>> {
        val run = clean(n, picked)
        if (run.size < 2) return emptyList<Int>() to emptyList()
        val sources = run.dropLast(1).reversed()
        val at = run.last() + 1
        val order = (0 until at).toList() + (1..sources.size).map { -it } + (at until n).toList()
        return order to sources
    }

    /** The holds with every picked frame set to [value]; the rest as they were. */
    fun holds(holds: List<Int>, picked: Collection<Int>, value: Int): List<Int> {
        val set = clean(holds.size, picked).toHashSet()
        val v = value.coerceAtLeast(1)
        return holds.mapIndexed { i, h -> if (i in set) v else h }
    }

    // What each edit is called in the film's history. One run keeps the words it
    // always had ("cut frames 4–7"); a scattered pick is counted ("cut 4 frames").
    // The first number is always the earliest frame touched, which is where Undo
    // takes the animator back to.

    fun whatCut(picked: List<Int>): History.What =
        if (contiguous(picked)) History.What(History.Kind.CUT, listOf(picked.first() + 1, picked.last() + 1))
        else History.What(History.Kind.CUT_SET, listOf(picked.first() + 1, picked.size))

    fun whatDelete(picked: List<Int>): History.What =
        if (picked.size == 1) History.What(History.Kind.DELETE, listOf(picked[0] + 1))
        else History.What(History.Kind.DELETE_SET, listOf(picked.first() + 1, picked.size))

    /** [gap] as a frame number to land after: gap g is after frame g, counted from 1, and 0 is the start. */
    fun whatMove(picked: List<Int>, gap: Int): History.What =
        if (contiguous(picked) && gap > 0)
            History.What(History.Kind.MOVE_RANGE, listOf(picked.first() + 1, picked.last() + 1, gap))
        else History.What(History.Kind.MOVE_SET, listOf(picked.first() + 1, picked.size, gap))

    fun whatReverse(picked: List<Int>): History.What =
        if (contiguous(picked)) History.What(History.Kind.REVERSE, listOf(picked.first() + 1, picked.last() + 1))
        else History.What(History.Kind.REVERSE_SET, listOf(picked.first() + 1, picked.size))

    fun whatReversedCopy(picked: List<Int>): History.What =
        if (contiguous(picked)) History.What(History.Kind.REVERSE_COPY, listOf(picked.first() + 1, picked.last() + 1))
        else History.What(History.Kind.REVERSE_COPY_SET, listOf(picked.first() + 1, picked.size))

    fun whatHold(picked: List<Int>, value: Int): History.What =
        if (contiguous(picked)) History.What(History.Kind.HOLD, listOf(picked.first() + 1, picked.last() + 1, value))
        else History.What(History.Kind.HOLD_SET, listOf(picked.first() + 1, picked.size, value))

    /**
     * Frame numbers as they are read out: "4, 5, 9 and 10". A run of three or more is
     * written as one ("4–7"), and a list longer than [most] ends "and 12 more".
     *
     * @param numbers 1-based, as on screen
     * @param and joins the last two: "%1$s and %2$s"
     * @param more ends a list cut short: "%1$s and %2$d more"
     */
    fun listing(
        numbers: List<Int>, most: Int = 6,
        and: (String, String) -> String, more: (String, Int) -> String,
    ): String {
        val sorted = numbers.distinct().sorted()
        if (sorted.isEmpty()) return ""
        // Runs first, each with how many frames it stands for.
        val parts = mutableListOf<Pair<String, Int>>()
        var i = 0
        while (i < sorted.size) {
            var j = i
            while (j + 1 < sorted.size && sorted[j + 1] == sorted[j] + 1) j++
            if (j - i >= 2) parts += "${sorted[i]}–${sorted[j]}" to (j - i + 1)
            else for (k in i..j) parts += "${sorted[k]}" to 1
            i = j + 1
        }
        if (parts.size == 1) return parts[0].first
        if (parts.size <= most) return and(parts.dropLast(1).joinToString(", ") { it.first }, parts.last().first)
        val shown = parts.take(most - 1)
        return more(shown.joinToString(", ") { it.first }, parts.drop(most - 1).sumOf { it.second })
    }
}
