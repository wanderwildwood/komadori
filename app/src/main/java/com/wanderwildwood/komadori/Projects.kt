package com.wanderwildwood.komadori

import java.io.File

/**
 * Where a sequence's files live.
 *
 * Pure java.io so it can be tested against a real filesystem off-device. The naming
 * is not cosmetic: two takes begun inside the same clock minute used to resolve to
 * one directory, because the name was stamped to the minute and `mkdirs()` returns
 * false for a path that already exists without anyone reading the result. The second
 * take then wrote its frames, its holds and its marks over the first, and the
 * Sequences list still showed a single entry.
 */
object Projects {

    /**
     * A directory under [root] named for [stamp] that does not already exist.
     *
     * Only disambiguates when it has to, so the ordinary case keeps the plain
     * timestamp the animator recognises.
     */
    /**
     * The frame number in a filename, for ordering.
     *
     * Sorting by name is only correct while every stem is the same width. Past 9999
     * the %04d format runs to five digits and frame_10000 sorts before frame_9999,
     * which would put the film out of order in every list, in playback, and in
     * export.txt -- silently, and only on the longest sequences.
     */
    fun frameIndex(name: String): Int =
        name.removePrefix("frame_").substringBefore('.').toIntOrNull() ?: 0

    /**
     * Which cached thumbnail names are stale once the frames renumber from [oneBased].
     *
     * A delete or an insert moves only the frames at and after the edit, so only their
     * names now hold a different photograph. Dropping the whole cache instead made the
     * strip rebuild up to forty-nine full-resolution decodes on the UI thread inside
     * the delete handler; keeping too much is worse still, because a stale thumbnail
     * shows one frame's picture under another frame's number and nothing ever rewrites
     * an entry that already exists.
     *
     * Names that carry no frame number -- a leftover staging file -- are stale by
     * definition: nothing should serve them.
     */
    fun staleThumbs(names: List<String>, oneBased: Int): List<String> =
        names.filter { val n = frameIndex(it); n == 0 || n >= oneBased }

    /**
     * Which sequence to reopen after the process has been killed.
     *
     * The one that was open, when it is still there and still has something in it;
     * only otherwise the newest. Always taking the newest meant an animator who had
     * gone back to an older film, and whose phone then killed the app in the
     * background, came back on a different film -- and the next frames were appended
     * to it, with nothing on screen but a name to say so.
     *
     * @param candidates newest first, as the catalogue lists them
     * @param remembered the name of the directory that was open, if any
     * @param usable whether a directory holds a sequence worth reopening
     */
    fun resumeTarget(candidates: List<File>, remembered: String?, usable: (File) -> Boolean): File? =
        candidates.firstOrNull { remembered != null && it.name == remembered && usable(it) }
            ?: candidates.firstOrNull(usable)

    /**
     * The number an appended frame takes.
     *
     * Past the highest number on disk as well as past the count. They are the same
     * for a contiguous film; for one carrying a gap -- an insert interrupted between
     * opening its slot and filling it -- the count is one short of the last name, and
     * appending at count + 1 renamed the new picture over the film's last frame.
     */
    fun appendNumber(names: List<String>, count: Int): Int =
        maxOf(count, names.maxOfOrNull { frameIndex(it) } ?: 0) + 1

    /**
     * Where an undone delete goes back: where it was, or the end if the film has
     * since become shorter than that. Past the end it left a gap in the numbering,
     * and the append that later reached that number overwrote the restored frame.
     */
    fun undoSlot(at: Int, count: Int): Int = at.coerceIn(0, maxOf(0, count))

    /**
     * The name a frame waited under while it swapped places with a neighbour, in the
     * builds that swapped by three bare renames (A out to this name, B into A, this
     * into B) -- jpg, then dng, then thumbnail, then exposure backup -- and saved the
     * timing after. Moves no longer do; see Reorder. This is here to undo what such a
     * build left behind when it was killed mid-swap.
     */
    fun swapName(from: Int, to: Int, ext: String) = "swap_%04d_%04d.%s".format(from, to, ext)

    private val SWAP_RE = Regex("""^swap_(\d+)_(\d+)\.(\w+)$""")

    /** What to do with the remains of interrupted swaps; see [unswap]. */
    data class Unswap(
        val renames: List<Pair<String, String>>,
        val deletes: List<String>,
        /**
         * Done after [renames] and [deletes], and in this order: the swap file's own
         * kind, whose swap file is the only sign left that the rest needs doing.
         */
        val last: List<Pair<String, String>>,
        /** A state no interrupted swap could have left: touch nothing. */
        val unresolved: Boolean,
    )

    /**
     * Turn an interrupted swap into a reorder that never got as far as its plan.
     *
     * A swap file is proof the swap's renames did not finish, so its timing.txt was
     * never rewritten: the timing is the OLD order. Finishing the swap on disk -- as
     * this did -- put the pictures in the new order under the old holds and per-frame
     * data. The only side that agrees with the timing is the old one, so every file
     * of both frames goes to the src_ name of the position it was SHOT at, and
     * [Reorder.recover], finding src_ names and no plan, puts them all back.
     *
     * Which physical file holds which frame follows from where the swap stopped. The
     * kinds were swapped one after another, so the kind holding the swap file was in
     * progress, those before it were swapped (A's slot holds B's file) and those after
     * it were not. The swap file stays until last -- after the other kinds and after
     * the thumbnails are dropped -- so a kill part way through this leaves it to say
     * the same again; a kind already sent to src_ names says itself which file is
     * which. Thumbnails are a cache and are dropped.
     *
     * Paths are relative to the sequence: "frame_0004.jpg", ".originals/frame_0004.jpg".
     */
    fun unswap(files: Set<String>): Unswap {
        val kinds = listOf("" to "jpg", "" to "dng", ".thumbs" to "jpg", ".originals" to "jpg")
        fun path(d: String, n: String) = if (d.isEmpty()) n else "$d/$n"
        val pairs = files.mapNotNull { p ->
            SWAP_RE.matchEntire(p.substringAfterLast('/'))?.destructured?.let { (a, b, _) -> a.toInt() to b.toInt() }
        }.toSet()
        val renames = mutableListOf<Pair<String, String>>()
        val deletes = mutableListOf<String>()
        val last = mutableListOf<Pair<String, String>>()
        for ((a, b) in pairs) {
            val swapAt = kinds.indices.filter { k ->
                val (d, ext) = kinds[k]; path(d, swapName(a, b, ext)) in files
            }
            if (swapAt.size != 1) return Unswap(emptyList(), emptyList(), emptyList(), unresolved = true)
            val beacon = swapAt[0]
            for ((k, kind) in kinds.withIndex()) {
                val (d, ext) = kind
                val fa = path(d, "frame_%04d.$ext".format(a))
                val fb = path(d, "frame_%04d.$ext".format(b))
                val sa = path(d, "src_%04d.$ext".format(a))
                val sb = path(d, "src_%04d.$ext".format(b))
                val sw = path(d, swapName(a, b, ext))
                if (d == ".thumbs") {
                    deletes += listOf(fa, fb, sw).filter { it in files }
                    continue
                }
                val out = when {
                    k == beacon -> {
                        // The swap file is A's; whichever slot is filled holds B's.
                        val bs = listOf(fa, fb).filter { it in files }
                        if (bs.size > 1) return Unswap(emptyList(), emptyList(), emptyList(), unresolved = true)
                        bs.map { it to sb } + (sw to sa)
                    }
                    sa in files || sb in files -> {
                        // Part way through being sent to src_: what is left is the other.
                        val missing = if (sa in files) sb else sa
                        listOf(fa, fb).filter { it in files }.take(1).map { it to missing }
                    }
                    k < beacon -> listOf(fb to sa, fa to sb).filter { it.first in files }
                    else -> listOf(fa to sa, fb to sb).filter { it.first in files }
                }
                if (k == beacon) last += out else renames += out
            }
        }
        return Unswap(renames, deletes, last, unresolved = false)
    }

    /**
     * Where a stranded file under the OLDEST swap name goes, or null to leave it.
     * Only that name: the numbered ones go through [unswap].
     */
    fun swapHome(stranded: String, present: Set<String>): String? =
        if (stranded == "swap_.jpg") legacySwapHome(present) else null

    /**
     * The same answer for the old fixed name, which carries no numbers, so the
     * numbering has to supply them: the one JPEG missing from an otherwise
     * contiguous run, or the slot after the last when there is no gap. More than one
     * gap and there is no telling which was the swap's, so it is left alone. Raws are
     * not guessed at this way at all: a frame may simply have none.
     */
    private fun legacySwapHome(present: Set<String>): String? {
        val numbers = present.filter { it.startsWith("frame_") && it.endsWith(".jpg") }
            .map { frameIndex(it) }.filter { it > 0 }.toSet()
        val max = numbers.maxOrNull() ?: 0
        val gaps = (1..max).filter { it !in numbers }
        return when (gaps.size) {
            0 -> "frame_%04d.jpg".format(max + 1)
            1 -> "frame_%04d.jpg".format(gaps[0])
            else -> null
        }
    }

    fun isSwapName(name: String) = name.startsWith("swap_")

    /**
     * The renames that close an empty slot: every frame above [slot] (1-based) down
     * one, lowest first so each lands on a name the one before it has just left.
     * Stems, without extension. Stops at the first number missing above the slot, so
     * frames past some other gap are left where they are rather than shifted.
     */
    fun closeGapPlan(names: List<String>, slot: Int): List<Pair<String, String>> {
        val numbers = names.map { frameIndex(it) }.toSet()
        if (slot in numbers) return emptyList()
        val out = mutableListOf<Pair<String, String>>()
        var n = slot + 1
        while (n in numbers) {
            out.add("frame_%04d".format(n) to "frame_%04d".format(n - 1))
            n++
        }
        return out
    }

    /**
     * The shooting size a film should take on after frames were put into it other
     * than by the camera, or null to leave it as it is.
     *
     * Only a film that was EMPTY takes one on: its first frames are what every later
     * frame has to match. A film that already had frames keeps the size it was shot
     * at -- a paste refuses a different size and an import is fitted to it.
     *
     * @param current the recorded size; null is "the largest each lens offers"
     * @param first the size of the film's first frame now, null if unreadable
     */
    fun sizeToAdopt(wasEmpty: Boolean, current: Export.Size?, first: Export.Size?): Export.Size? =
        if (!wasEmpty || first == null || first == current) null else first

    private val STAMP_RE = Regex("""^\d{8}-\d{4}(-\d+)?""")

    /**
     * The part of a sequence's directory name the animator gave it, for the rename
     * box: everything after the yyyyMMdd-HHmm stamp and any same-minute "-2" that
     * freeDir added. The box used to take what followed the SECOND dash, and a
     * renamed film has only one -- "20260830-2020 tove" -- so it opened empty for
     * every film that already had a name.
     */
    fun givenName(dirName: String): String =
        STAMP_RE.find(dirName)?.let { dirName.substring(it.range.last + 1) }?.trim() ?: dirName.trim()

    fun freeDir(root: File, stamp: String): File {
        var d = File(root, stamp)
        var n = 2
        while (d.exists()) {
            d = File(root, "$stamp-$n")
            n++
        }
        return d
    }
}
