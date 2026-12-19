package com.wanderwildwood.komadori

import java.io.File

/**
 * A kept cut dropped: its frames go to Recently deleted as a film of their own, where
 * they wait thirty days and can be restored like any deleted film (picked
 * 12-14). A kept cut is the park of a history step ([History.Cut]); dropping it moves
 * that step's folder out of the film and turns it into a film.
 *
 * In this order, so that a phone dying at any point loses nothing:
 *
 *  1. The history stops reaching the cut ([History.forgetUpTo]); the caller does this.
 *     Killed after it, the cut is still listed (it is still a cut's folder with its
 *     frames), and dropping it again goes on from here.
 *  2. The film's settings are written into the step's folder, then the folder is
 *     renamed, whole, into the bin under a [STAGING] name -- one rename, so the cut is
 *     either still the film's or already the bin's. The bin never lists a staging
 *     name, and the film no longer sees the folder.
 *  3. [finish]: each parked frame to its frame_ name, timing.txt written from the
 *     step, the step's own files removed, then the folder renamed to a deleted film's
 *     name and marked. Every part is safe to repeat, and [finishAll] repeats it for
 *     whatever a dead process left, before the bin is listed ([RecentlyDeleted.sweep]).
 */
object CutDrop {

    /** A dropped cut on its way into the bin. Never listed: it does not start with a stamp. */
    const val STAGING = ".cut-"

    /** The film's settings, beside the step, until timing.txt is written from them. */
    private const val SETTINGS = "film-settings"

    /** "20261214-2130 tove cut": the bin's name for a cut from the film [filmDir]. */
    fun name(stamp: String, filmDir: String): String =
        listOf(stamp, Projects.givenName(filmDir), "cut").filter { it.isNotBlank() }.joinToString(" ")

    /** timing.txt's settings without its holds and per-frame data: what the cut's film shares. */
    fun settings(timing: String?): String =
        (timing ?: "").lines().map { it.trim() }
            .filter { it.isNotEmpty() && it.toIntOrNull() == null && !it.startsWith(FrameData.KEY) }
            .joinToString("") { "$it\n" }

    /**
     * Step 2: move cut [id]'s folder out of [film] into [bin] as [name]'s staging.
     * Null when it did not move, and then nothing has changed but a settings file in
     * the step's folder, which nothing else reads.
     */
    fun start(film: File, id: Int, bin: File, name: String): File? {
        val step = File(film, History.stepDir(id))
        if (!File(step, "step").isFile) return null
        if (!Atomic.write(File(step, SETTINGS), settings(File(film, "timing.txt").takeIf { it.isFile }?.readText())))
            return null
        bin.mkdirs()
        val staging = Projects.freeDir(bin, STAGING + name)
        return if (step.renameTo(staging)) staging else null
    }

    /**
     * Step 3: turn [staging] into a deleted film, marked deleted at [now]. Null if it
     * could not be finished; it is then left as it lies, for the next try.
     */
    fun finish(staging: File, bin: File, now: Long): File? {
        val stepFile = File(staging, "step")
        if (stepFile.isFile) {
            val step = History.decodeStep(stepFile.readText()) ?: return null
            val named = step.order.toHashSet()
            val out = (0 until step.before).filter { it !in named }
            val park = File(staging, "a")
            for (k in 1..out.size) {
                val stem = "frame_%04d".format(k)
                for (ext in listOf("jpg", "dng")) {
                    val f = File(park, "%04d.%s".format(k, ext))
                    if (f.isFile && !f.renameTo(File(staging, "$stem.$ext"))) return null
                }
                for ((d, tag, _) in Reorder.keptCompanions) {
                    val o = File(park, "%04d.%s.jpg".format(k, tag))
                    if (o.isFile) {
                        File(staging, d).mkdirs()
                        if (!o.renameTo(File(staging, "$d/$stem.jpg"))) return null
                    }
                }
            }
            if ((1..out.size).any { !File(staging, "frame_%04d.jpg".format(it)).isFile }) return null
            val settings = File(staging, SETTINGS).takeIf { it.isFile }?.readText() ?: ""
            val meta = FrameData.encodeLines(out.map { step.beforeMeta[it] }).joinToString("") { "$it\n" }
            val holds = out.joinToString("\n") { step.beforeHolds[it].toString() }
            if (!Atomic.write(File(staging, "timing.txt"), settings + meta + holds)) return null
            // The step last: while it is there, the timing can be written again.
            File(staging, SETTINGS).delete()
            park.delete()
            RecentlyDeleted.deleteTree(File(staging, "b"))
            stepFile.delete()
        }
        if (!File(staging, "timing.txt").isFile) return null
        val name = staging.name.removePrefix(STAGING).replace(Regex("""-\d+$"""), "")
        val target = Projects.freeDir(bin, name)
        if (!staging.renameTo(target)) return null
        Atomic.write(File(target, RecentlyDeleted.MARK), RecentlyDeleted.markText(now, name))
        return target
    }

    /**
     * Finish every drop a dead process left part way in [bin]. A staging folder with
     * neither a step nor timing.txt can only be a released picture's drop
     * ([Released.drop]) that died while copying: a cut's folder keeps its step until
     * timing.txt is written. Its picture is still under .released, so the folder is
     * only a partial copy, and it goes rather than sit unseen in the bin for good.
     */
    fun finishAll(bin: File, now: Long) {
        for (d in bin.listFiles() ?: emptyArray()) {
            if (!d.isDirectory || !d.name.startsWith(STAGING)) continue
            if (!File(d, "step").isFile && !File(d, "timing.txt").isFile) {
                runCatching { RecentlyDeleted.deleteTree(d) }
                continue
            }
            runCatching { finish(d, bin, now) }
        }
    }
}
