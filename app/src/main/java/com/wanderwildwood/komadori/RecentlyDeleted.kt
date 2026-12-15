package com.wanderwildwood.komadori

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * Recently deleted: where a deleted film waits thirty days before it is removed for good.
 *
 * A deleted film has always been moved, whole, into `deleted-sequences/` beside
 * `projects/` -- a rename, atomic, so it is never in two places or in none. It then stayed
 * there for ever with nothing on screen to bring it back or to empty it. This keeps the
 * move and adds the two things that were missing: when it was deleted, so it can be
 * removed after [DAYS]; and a way back, which is the same rename the other way, so a
 * film comes back with everything it took with it, its history included.
 *
 * Pure java.io and java.nio, tested off the phone against real directories.
 *
 * ⚠ What may be removed is decided narrowly, because removing is for good:
 *  - only a directory directly inside the bin, never a link, and never the bin itself;
 *  - only one whose name starts with a film's stamp (yyyyMMdd-HHmm), so nothing else
 *    anyone puts there is ever touched;
 *  - only once its own [MARK] says it was deleted [DAYS] or more ago. A film deleted by
 *    an older build carries no mark; it is given one dated the day it is first seen, so
 *    it gets its thirty days from then and is never removed early;
 *  - and the removal itself is first a rename to an [ERASING] name, atomic, so a film
 *    half removed when the phone died is never offered back as a whole one. The next
 *    sweep finishes what the rename committed to.
 */
object RecentlyDeleted {

    const val DAYS = 30
    const val DAY_MS = 24L * 60 * 60 * 1000

    /** Inside a deleted film: when it was deleted, and the name it had. */
    const val MARK = ".deleted"

    /** A film being removed for good; never listed, finished by the next [sweep]. */
    const val ERASING = ".erasing-"

    private val STAMP = Regex("""^\d{8}-\d{4}""")

    /** One deleted film. [name] is the name it had among the films, which it goes back to. */
    data class Entry(val dir: File, val name: String, val deletedAt: Long)

    /** Whether [name] is a film's directory name: it starts with the film's stamp. */
    fun isFilmName(name: String) = STAMP.containsMatchIn(name)

    /** The mark's text. */
    fun markText(deletedAt: Long, name: String) = "deletedAt=$deletedAt\nname=$name\n"

    /** The mark read back, or null when it is missing or unreadable. */
    fun readMark(dir: File): Pair<Long, String?>? {
        val f = File(dir, MARK)
        if (!f.isFile) return null
        val lines = runCatching { f.readLines() }.getOrNull() ?: return null
        val at = lines.firstOrNull { it.startsWith("deletedAt=") }?.substringAfter('=')?.trim()?.toLongOrNull()
            ?: return null
        val name = lines.firstOrNull { it.startsWith("name=") }?.substringAfter('=')?.trim()?.ifEmpty { null }
        return at to name
    }

    /**
     * Move [film] into [bin] and mark it deleted at [now]. Null if the move did not happen
     * (the film is then exactly where it was). A mark that cannot be written leaves the
     * film deleted and unmarked, which the next listing dates from then: later, never sooner.
     */
    fun put(film: File, bin: File, now: Long): File? {
        bin.mkdirs()
        val target = Projects.freeDir(bin, film.name)
        if (!film.renameTo(target)) return null
        Atomic.write(File(target, MARK), markText(now, film.name))
        return target
    }

    /** Whether [dir] is a deleted film this may list, restore or remove: see the class notes. */
    fun isEntryDir(dir: File, bin: File): Boolean {
        if (!isFilmName(dir.name)) return false
        val p = dir.toPath()
        if (Files.isSymbolicLink(p) || !Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) return false
        val parent = runCatching { dir.canonicalFile.parentFile }.getOrNull() ?: return false
        val home = runCatching { bin.canonicalFile }.getOrNull() ?: return false
        return parent == home
    }

    /**
     * The deleted films, newest first. One with no readable mark is marked now (see the
     * class notes) and listed as deleted [now].
     */
    fun list(bin: File, now: Long): List<Entry> {
        val dirs = bin.listFiles() ?: return emptyList()
        return dirs.filter { isEntryDir(it, bin) }.map { d ->
            val mark = readMark(d)
            if (mark == null) {
                Atomic.write(File(d, MARK), markText(now, d.name))
                Entry(d, d.name, now)
            } else {
                // A mark from a clock that was set wrong, in the future, would keep the
                // film for ever; it is taken as now instead, and so written.
                val at = if (mark.first > now + DAY_MS) {
                    Atomic.write(File(d, MARK), markText(now, mark.second ?: d.name)); now
                } else mark.first
                Entry(d, mark.second ?: d.name, at)
            }
        }.sortedByDescending { it.deletedAt }
    }

    /** Whether [e] has waited its thirty days by [now]. */
    fun expired(e: Entry, now: Long): Boolean = now - e.deletedAt >= DAYS * DAY_MS

    /** Whole days left before [e] is removed; at least 0. */
    fun daysLeft(e: Entry, now: Long): Int {
        val left = DAYS * DAY_MS - (now - e.deletedAt)
        return if (left <= 0) 0 else ((left + DAY_MS - 1) / DAY_MS).toInt()
    }

    /**
     * Bring [e] back among the films in [projects], under the name it had (or that name
     * with "-2" if a film has taken it since). Null if it could not be moved, and then
     * nothing has changed. The mark is taken out after the move; were that interrupted,
     * a stray mark in a film is read by nothing but this, which never looks there.
     */
    fun restore(e: Entry, projects: File): File? {
        projects.mkdirs()
        val target = Projects.freeDir(projects, e.name)
        if (!e.dir.renameTo(target)) return null
        File(target, MARK).delete()
        return target
    }

    /**
     * Remove [e] for good: renamed out of the list first (atomic), then deleted. False if
     * it is not a deleted film's folder here or could not be moved; nothing is deleted then.
     */
    fun erase(e: Entry, bin: File): Boolean {
        if (!isEntryDir(e.dir, bin)) return false
        val doomed = File(bin, ERASING + e.dir.name)
        if (doomed.exists() || !e.dir.renameTo(doomed)) return false
        deleteTree(doomed)
        return true
    }

    /**
     * Remove what has waited its thirty days, and finish any removal a dead process left
     * part done. Returns the entries still waiting, newest first.
     */
    fun sweep(bin: File, now: Long): List<Entry> {
        // A kept cut dropped part way joins the list first, as the film it was becoming.
        CutDrop.finishAll(bin, now)
        for (d in bin.listFiles() ?: emptyArray()) {
            if (d.name.startsWith(ERASING) && isFilmName(d.name.removePrefix(ERASING)) &&
                Files.isDirectory(d.toPath(), LinkOption.NOFOLLOW_LINKS)) deleteTree(d)
        }
        val all = list(bin, now)
        for (e in all) if (expired(e, now)) erase(e, bin)
        return all.filter { !expired(it, now) }
    }

    /**
     * Delete a directory and what is in it without following any link out of it: a link
     * is removed as a link and what it points at is left alone. File.deleteRecursively
     * would walk through a link to a directory and empty the directory it points to.
     */
    fun deleteTree(root: File): Boolean = runCatching {
        Files.walkFileTree(root.toPath(), object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.deleteIfExists(file); return FileVisitResult.CONTINUE
            }
            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                runCatching { Files.deleteIfExists(file) }; return FileVisitResult.CONTINUE
            }
            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                runCatching { Files.deleteIfExists(dir) }; return FileVisitResult.CONTINUE
            }
        })
        !root.exists()
    }.getOrDefault(false)
}
