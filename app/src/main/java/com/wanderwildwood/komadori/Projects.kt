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
