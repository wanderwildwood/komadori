package com.wanderwildwood.komadori

import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Pictures a released hold set aside ([Reorder.releaseHold]), offered in Review's Kept
 * cuts beside the kept cuts and lost takes (picked 12-19), so a picture the lost edit
 * had not put back can still be put back in the film or dropped to Recently deleted.
 *
 * A release moves them under .released/<stamp>/ with the path they had: the picture
 * itself (src_0003.jpg, new_0001.jpg, with its raw beside it), its thumbnail, exposure
 * backup and passes in folders of the same names, and the history's steps under
 * .history. Only the picture is listed; what is derived from it goes where it goes.
 * The history's steps are never listed and never touched here.
 */
object Released {

    /** Inside the film's folder: one folder per release, named for its moment. */
    const val DIR = ".released"

    /** How a release names its folder, which is also when it happened. */
    const val STAMP = "yyyyMMdd-HHmmss"

    /** A picture a release set aside: [stem] ("src_0003") in the folder of release [stamp]. */
    data class Picture(val stamp: String, val stem: String) {
        val folder get() = "$DIR/$stamp"
        val path get() = "$folder/$stem.jpg"
    }

    /** Only the frame's own picture under the working names a release moves; never a step's files. */
    private val PICTURE = Regex("""(src|new)_\d{4}\.jpg""")

    /** Where a picture's copies live, beside the film's frames and so beside it. */
    private val derived get() = Reorder.derivedDirs

    /**
     * The pictures set aside, newest release first and in name order within one. A
     * film no release has touched has none.
     */
    fun pictures(fs: Reorder.Fs): List<Picture> =
        fs.list(DIR).sortedDescending().flatMap { stamp ->
            fs.list("$DIR/$stamp").filter { PICTURE.matches(it) }.sorted()
                .map { Picture(stamp, it.removeSuffix(".jpg")) }
        }

    /** When the release that set [p] aside happened, or 0 when its folder's name does not say. */
    fun madeAt(p: Picture): Long =
        runCatching { SimpleDateFormat(STAMP, Locale.US).apply { isLenient = false }.parse(p.stamp)?.time ?: 0L }
            .getOrDefault(0L)

    /**
     * Where [p] goes back in a film of [n] frames, as a count of the frames before it:
     * a src_ picture where its number says it came from, a new_ one (which came from
     * outside the film) at the end.
     */
    fun place(p: Picture, n: Int): Int {
        val number = p.stem.substringAfter('_').toIntOrNull()
        return if (p.stem.startsWith("src_") && number != null) (number - 1).coerceIn(0, n) else n
    }

    /** Every file of [p] still under .released: the picture, its raw, and its copies. */
    fun files(fs: Reorder.Fs, p: Picture): List<String> =
        (listOf("${p.folder}/${p.stem}.jpg", "${p.folder}/${p.stem}.dng") +
            derived.map { "${p.folder}/$it/${p.stem}.jpg" }).filter { fs.exists(it) }

    /**
     * Copies of [p] under the film's new_0001 names, for an edit that puts it back to
     * place: the picture, its raw, its exposure backup and passes. Copied rather than
     * moved, because a put back that fails is rolled back by deleting every new_ name,
     * and the copy under .released is then still the picture. The thumbnail is not
     * copied; it is made again from the frame. Throws if a copy could not be made.
     * Each copy is synced: once the edit lands the originals are cleared away, and a
     * released picture comes from a power cut in the first place, so the copy must not
     * be one a second cut could leave empty.
     */
    fun stage(fs: Reorder.Fs, p: Picture) {
        for (ext in listOf("jpg", "dng")) {
            val from = "${p.folder}/${p.stem}.$ext"
            if (fs.exists(from)) {
                if (!fs.copy(from, "new_0001.$ext")) error("$from could not be copied")
                fs.sync("new_0001.$ext")
            }
        }
        for ((d, _, _) in Reorder.keptCompanions) {
            val from = "${p.folder}/$d/${p.stem}.jpg"
            if (fs.exists(from)) {
                if (!fs.copy(from, "$d/new_0001.jpg")) error("$from could not be copied")
                fs.sync("$d/new_0001.jpg")
            }
        }
    }

    /**
     * Take [p] away from .released once it has been put back or dropped: its copies
     * first and the picture last, so a kill part way leaves it still listed, and then
     * any folder of its release left empty. A release's history steps stay as they lie,
     * and nothing outside .released is touched.
     */
    fun clearUp(fs: Reorder.Fs, p: Picture) {
        val all = files(fs, p)
        val picture = "${p.folder}/${p.stem}.jpg"
        for (f in all - picture) fs.delete(f)
        if (picture in all) fs.delete(picture)
        for (d in derived) {
            val sub = "${p.folder}/$d"
            if (fs.exists(sub) && fs.list(sub).isEmpty()) fs.delete(sub)
        }
        if (fs.exists(p.folder) && fs.list(p.folder).isEmpty()) fs.delete(p.folder)
        if (fs.exists(DIR) && fs.list(DIR).isEmpty()) fs.delete(DIR)
    }

    /**
     * Drop [p] from the film [film] into Recently deleted [bin], as a kept cut is
     * dropped: a deleted film of its own named [name], with the picture as its one
     * frame, its raw and kept copies beside it, and the film's settings. Built by copy
     * in a staging folder the bin never lists, finished the way a dropped cut is
     * ([CutDrop.finish]), and only then taken out of .released, so a phone dying part
     * way leaves the picture listed where it was. Null if it could not be dropped.
     * Killed between the finish and the clear up, the picture is in the bin and still
     * listed; dropping it again makes a second deleted film of it, and putting it back
     * puts it back. Accepted (12-19): nothing is lost, and the bin empties itself.
     * Killed before timing.txt, the staging folder is cleared by [CutDrop.finishAll].
     */
    fun drop(film: File, p: Picture, bin: File, name: String, now: Long): File? {
        val src = File(film, p.path)
        if (!src.isFile) return null
        bin.mkdirs()
        val staging = Projects.freeDir(bin, CutDrop.STAGING + name)
        val copies = listOf(src to File(staging, Reorder.frameName(1)),
            File(film, "${p.folder}/${p.stem}.dng") to File(staging, "frame_0001.dng")) +
            Reorder.keptCompanions.map { (d, _, _) ->
                File(film, "${p.folder}/$d/${p.stem}.jpg") to File(staging, "$d/${Reorder.frameName(1)}")
            }
        val copied = runCatching {
            for ((from, to) in copies) {
                if (!from.isFile) continue
                to.parentFile?.mkdirs()
                from.copyTo(to, overwrite = true)
                if (to.length() != from.length()) error("${from.name} copied short")
                // On the disk before the originals under .released can be cleared.
                java.io.FileOutputStream(to, true).use { it.fd.sync() }
            }
        }.isSuccess
        val timing = File(film, "timing.txt").takeIf { it.isFile }?.readText()
        // Every copy checked again once timing.txt is there: a bin sweep running
        // meanwhile ([CutDrop.finishAll]) takes a staging folder with no timing.txt for
        // a dead drop and clears it, and a copy made after that would leave a deleted
        // film with its picture missing while the original was cleared away.
        if (!copied || !Atomic.write(File(staging, "timing.txt"), CutDrop.settings(timing) + "1") ||
            copies.any { (from, to) -> from.isFile && to.length() != from.length() }) {
            RecentlyDeleted.deleteTree(staging)
            return null
        }
        val done = CutDrop.finish(staging, bin, now) ?: return null
        clearUp(fileFs(film), p)
        return done
    }

    /** Just enough of the film as a [Reorder.Fs] to clear a dropped picture away. */
    private fun fileFs(dir: File) = object : Reorder.Fs {
        override fun list(sub: String) = File(dir, sub).list()?.toList() ?: emptyList()
        override fun exists(path: String) = File(dir, path).exists()
        override fun rename(from: String, to: String) = false
        override fun delete(path: String) { File(dir, path).delete() }
        override fun writeAtomic(path: String, text: String) = false
        override fun read(path: String): String? = null
        override fun copy(from: String, to: String) = false
    }
}
