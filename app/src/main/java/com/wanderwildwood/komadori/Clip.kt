package com.wanderwildwood.komadori

/**
 * Moving a run of frames around, as arithmetic that can be tested off-device.
 *
 * Every serious bug this app has had has been a file mutation that reads as correct
 * on the page, and a range operation is the single-frame one multiplied: an
 * off-by-one in a paste does not lose one photograph, it loses a beat. So the order
 * a sequence should end up in is worked out here, as a list, where it can be checked
 * against examples -- and the code that renames files does nothing but realise a
 * list it was handed.
 *
 * An order is a list of source positions. A value >= 0 is the 0-based position a
 * frame holds *now*; a negative value -k names clipboard frame k-1. One
 * representation covers a move, a delete, a paste and a cut, so there is one renamer
 * rather than four, and one set of tests over all of them.
 */
object Clip {

    // ------------------------------------------------------------- the clipboard

    /**
     * Whether copied frames of [w] x [h] may be pasted into a film whose frames are [film].
     *
     * By shape, not by pixel size. A film holds full stills and the smaller frames of
     * an auto-shoot run side by side, the same picture at two scales, and the exports
     * bring them to one size; asking for the same pixels refused an auto-shoot run a
     * paste into its own film. Another shape is still refused: it would be cropped.
     */
    fun fitsFilm(film: Export.Size, w: Int, h: Int): Boolean =
        w > 0 && h > 0 && Export.sameShape(film, Export.Size(w, h))

    /**
     * What a copied run carries with it.
     *
     * The frame size travels with the frames because it is the thing that makes a
     * paste illegal. ffmpeg takes a sequence's geometry from its first frame and
     * rescales every later one to match, silently, at any log level -- so a run of
     * 1920x1080 frames pasted into a 4096x3072 film exports distorted with nothing
     * said. That is not hypothetical here: Stop Motion Studio recorded at 1080p and
     * komadori shoots at 4096x3072, so every imported film is the wrong size to
     * paste into a new one.
     */
    data class Manifest(
        val from: String,
        val width: Int,
        val height: Int,
        val holds: List<Int>,
        /**
         * Per-frame data, parallel to [holds]. Written after the holds, so a build
         * that predates it reads the manifest exactly as before and ignores these.
         */
        val meta: List<FrameMeta> = emptyList(),
    )

    /**
     * The copied frames' data as it goes into the film being pasted into.
     *
     * A narration line is a number that names a file in its own film's folder, and
     * every film counts its lines from 1. Pasted into another film the number named
     * that film's own line, which was then heard twice, or a line deleted there came
     * back on the pasted frame. So a line travels only within its film ([sameFilm]),
     * and only while its sound is still there ([live]): a paste is not a way to bring
     * back a line that was deleted. Scene names and the rest go where the frame goes.
     */
    fun metaForPaste(meta: List<FrameMeta>, sameFilm: Boolean, live: (Int) -> Boolean): List<FrameMeta> =
        meta.map { m -> if (m.voice > 0 && !(sameFilm && live(m.voice))) m.copy(voice = 0) else m }

    /**
     * The lines a clipboard copied from [film] still names. The film's open sweeps a
     * line no frame or step names aside, and a paste then dropped it as deleted though
     * it never was; these count as named, so a copy keeps its lines until it is pasted.
     */
    fun voicesNamed(clip: Manifest?, film: String): Set<Int> =
        if (clip == null || clip.from != film) emptySet()
        else clip.meta.map { it.voice }.filter { it > 0 }.toSet()

    private const val MANIFEST_VERSION = "clip1"

    fun encodeManifest(m: Manifest): String = buildString {
        append(MANIFEST_VERSION).append('\n')
        append("from=").append(m.from.replace('\n', ' ')).append('\n')
        append("w=").append(m.width).append('\n')
        append("h=").append(m.height).append('\n')
        append("n=").append(m.holds.size).append('\n')
        append(m.holds.joinToString("\n"))
        for (l in FrameData.encodeLines(m.meta.take(m.holds.size))) append('\n').append(l)
    }

    /**
     * Refused rather than half-read.
     *
     * A truncated manifest -- the process killed while it was being written -- would
     * otherwise decode to a clipboard claiming more frames than it has, and a paste
     * would then write frames that are not there. The same reasoning as LockRecord:
     * a record that cannot be fully trusted is not partially used.
     */
    fun decodeManifest(text: String): Manifest? {
        val lines = text.split('\n')
        if (lines.firstOrNull()?.trim() != MANIFEST_VERSION) return null
        var from: String? = null
        var w: Int? = null
        var h: Int? = null
        var n: Int? = null
        var i = 1
        while (i < lines.size) {
            val t = lines[i].trim()
            when {
                t.startsWith("from=") -> from = t.removePrefix("from=")
                t.startsWith("w=") -> w = t.removePrefix("w=").toIntOrNull()
                t.startsWith("h=") -> h = t.removePrefix("h=").toIntOrNull()
                t.startsWith("n=") -> { n = t.removePrefix("n=").toIntOrNull(); i++; break }
                else -> return null
            }
            i++
        }
        if (from == null || w == null || h == null || n == null) return null
        if (w <= 0 || h <= 0 || n <= 0) return null
        val holds = mutableListOf<Int>()
        while (i < lines.size && holds.size < n) {
            val t = lines[i].trim()
            if (t.isNotEmpty()) {
                val v = t.toIntOrNull() ?: return null
                holds.add(if (v < 1) 1 else v)
            }
            i++
        }
        if (holds.size != n) return null
        // Nothing to say about any frame reads back as no list at all, the same as a
        // manifest written before there was any.
        val meta = FrameData.decodeLines(lines.drop(i), n)
        return Manifest(from, w, h, holds, if (meta.all { it.isDefault }) emptyList() else meta)
    }

    // ------------------------------------------------------------- the orders

    /** Every position, unchanged. The identity a no-op operation must produce. */
    fun identity(n: Int): List<Int> = (0 until n).toList()

    /**
     * [n] frames with [lo]..[hi] taken out.
     *
     * Both ends inclusive, because that is how a marked range reads on screen: mark
     * in at 4 and out at 6 means frames 4, 5 and 6 go.
     */
    fun orderAfterDelete(n: Int, lo: Int, hi: Int): List<Int> {
        require(n >= 0) { "frame count cannot be negative" }
        val a = lo.coerceIn(0, maxOf(0, n - 1))
        val b = hi.coerceIn(0, maxOf(0, n - 1))
        val from = minOf(a, b)
        val to = maxOf(a, b)
        return (0 until n).filter { it < from || it > to }
    }

    /**
     * [count] clipboard frames inserted so the first lands at position [at].
     *
     * [at] is where the run begins, 0-based, and may be [n] to append at the end.
     * Pasting "after frame 3" is a paste at 3 in these terms, which is the one
     * conversion the caller has to get right and the reason it is stated here.
     */
    fun orderAfterPaste(n: Int, at: Int, count: Int): List<Int> {
        require(count > 0) { "nothing to paste" }
        val where = at.coerceIn(0, n)
        val out = mutableListOf<Int>()
        for (i in 0 until where) out.add(i)
        for (k in 1..count) out.add(-k)
        for (i in where until n) out.add(i)
        return out
    }

    /**
     * The run [lo]..[hi] lifted out and put back so it begins at [dest].
     *
     * [dest] counts in the sequence *with the run removed*, which is the only
     * reading that stays meaningful: a destination expressed against the original
     * numbering is ambiguous the moment it points inside the run being moved, and
     * "move frames 4-6 to position 5" then has no answer. Callers convert once, at
     * the point where the animator picks a target, and the conversion is tested.
     */
    fun orderAfterMove(n: Int, lo: Int, hi: Int, dest: Int): List<Int> {
        val a = lo.coerceIn(0, maxOf(0, n - 1))
        val b = hi.coerceIn(0, maxOf(0, n - 1))
        val from = minOf(a, b)
        val to = maxOf(a, b)
        val run = (from..to).toList()
        val rest = (0 until n).filter { it < from || it > to }
        val where = dest.coerceIn(0, rest.size)
        val out = mutableListOf<Int>()
        out.addAll(rest.subList(0, where))
        out.addAll(run)
        out.addAll(rest.subList(where, rest.size))
        return out
    }

    /**
     * Where a destination frame sits once the moved run is taken out.
     *
     * The animator points at a frame in the sequence they can see, which still has
     * the run in it. Landing "after frame k" has to become an index into the
     * shortened list, and a k that falls inside the run means "leave it where it
     * is" rather than an index that would place the run inside itself.
     */
    fun destAfterFrame(n: Int, lo: Int, hi: Int, afterIndex: Int): Int {
        val from = minOf(lo, hi)
        val to = maxOf(lo, hi)
        if (afterIndex in from..to) return from
        val rest = (0 until n).filter { it < from || it > to }
        // The run goes immediately after the chosen frame, so count how many of the
        // surviving frames sit at or before it.
        return rest.count { it <= afterIndex }
    }

    // ---------------------------------------------------------------- the plan

    private const val PLAN_VERSION = "plan1"

    /** An interrupted range operation, and everything needed to finish it. */
    data class Plan(
        val order: List<Int>,
        val holds: List<Int>,
        /** Per-frame data for the finished order; all nothing-to-say in an older plan. */
        val meta: List<FrameMeta> = List(order.size) { FrameMeta.NONE },
    )

    /**
     * The intended result, written down before a single file is renamed.
     *
     * A range operation renames every frame twice -- out to a stable name, then in
     * to its final one -- and the process can die between them. Without this the
     * only evidence of what was intended would be the half-finished directory
     * itself.
     *
     * The holds ride along rather than being recomputed on recovery. Working them
     * out again would need the clipboard exactly as it was, and the clipboard is
     * the one input that can have been replaced in between: an animator whose phone
     * died mid-paste can copy something else before the app next opens, and the
     * film would come back with the right frames on someone else's beats.
     */
    fun encodePlan(order: List<Int>, holds: List<Int>, meta: List<FrameMeta> = emptyList()): String =
        PLAN_VERSION + "\n" + order.joinToString(",") + "\n" + holds.joinToString(",") +
            // Per-frame data rides along for the same reason the holds do: on recovery
            // the clipboard it came from may already have been replaced.
            FrameData.encodeLines(meta.take(order.size)).joinToString("") { "\n" + it }

    fun decodePlan(text: String): Plan? {
        // Not trimmed before splitting: deleting every frame in a sequence is a
        // legitimate order, and it encodes to a version line with an empty body.
        // Trimming first collapsed that to one line, which read as corrupt -- so
        // the one operation that empties a film was the one that could not be
        // finished after an interruption.
        val lines = text.split('\n')
        if (lines.isEmpty() || lines[0].trim() != PLAN_VERSION) return null
        if (lines.size < 3) return null

        fun ints(raw: String): List<Int>? {
            val body = raw.trim()
            if (body.isEmpty()) return emptyList()
            val out = mutableListOf<Int>()
            for (part in body.split(',')) out.add(part.trim().toIntOrNull() ?: return null)
            return out
        }
        val order = ints(lines[1]) ?: return null
        val holds = ints(lines[2]) ?: return null
        // A plan whose two halves disagree describes no sequence at all. Refusing it
        // leaves the rollback to run instead, which is recoverable; acting on it
        // would put frames on holds belonging to other frames.
        if (order.size != holds.size) return null
        return Plan(order, holds, FrameData.decodeLines(lines.drop(3), order.size))
    }

    /**
     * The holds a sequence should carry once it is in [order].
     *
     * Holds move with their frames or the timing is silently wrong: a run copied
     * from a film shot at one beat and pasted into another keeps the beat it was
     * animated on. A source position with no hold on record falls back to 1 rather
     * than shifting every later hold up by one, which is what indexing past the end
     * of the list would do.
     */
    fun holdsAfter(order: List<Int>, current: List<Int>, clip: List<Int>): List<Int> =
        order.map { s ->
            val h = if (s >= 0) current.getOrElse(s) { 1 } else clip.getOrElse(-s - 1) { 1 }
            if (h < 1) 1 else h
        }
}
