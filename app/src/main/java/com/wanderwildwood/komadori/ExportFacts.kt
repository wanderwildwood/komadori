package com.wanderwildwood.komadori

import java.util.Locale

/**
 * The numbers and the wording decisions on the Export page, kept free of Android so
 * they can be tested off the phone. The sentences themselves are in strings.xml; what
 * is here is the arithmetic, the units, and working out where a saved film went.
 */
object ExportFacts {

    /**
     * A file size for reading: whole kilobytes under a megabyte, then megabytes to
     * one place. A short film at a small frame size is a few hundred kilobytes, and
     * that used to be reported as "0.0 MB", which reads as a film that did not save.
     */
    fun bytes(b: Long): String = when {
        b <= 0L -> "0 kB"
        // Never "0 kB" for a file that has something in it.
        b < 1L shl 20 -> "${maxOf(1L, (b + 512) / 1024).coerceAtMost(1023)} kB"
        b < 1L shl 30 -> String.format(Locale.US, "%.1f MB", b.toDouble() / (1L shl 20))
        else -> String.format(Locale.US, "%.2f GB", b.toDouble() / (1L shl 30))
    }

    /** How long the film is: the frames shot, and the frames it runs for. */
    data class Count(val frames: Int, val total: Int, val fps: Int) {
        /** Whether any frame is held, so the two numbers differ and both are worth saying. */
        val held get() = total != frames
        /** "4.0s", written the way every length in the app is ([Length]). */
        val seconds: String
            get() = Length.of(total, fps)
    }

    /** @param holds one per frame; a hold below one counts as one, as the exports count it */
    fun count(holds: List<Int>, fps: Int): Count =
        Count(holds.size, holds.sumOf { it.coerceAtLeast(1) }, fps)

    /** What the frames' headers say, taken together. */
    data class Sizes(
        /** The size the film is exported at ([Export.fit]); null when no frame could be read. */
        val common: Export.Size?,
        /** More than one shape of frame: more than one lens. */
        val mixed: Boolean,
        /** "98 x 4096x3072, 6 x 4080x3072", for saying what is mixed. */
        val summary: String,
        val unreadable: Int,
        /** Smaller frames that are scaled up to [common]: an auto-shoot run among full stills. */
        val scaled: Int = 0,
    )

    /** @param sized one per frame, null for a frame whose header could not be read */
    fun sizes(sized: List<Export.Size?>): Sizes {
        val read = sized.filterNotNull()
        val fit = Export.fit(read)
        return Sizes(fit?.size, fit?.mixedShapes == true, Export.sizeSummary(read),
            sized.size - read.size, fit?.scaled ?: 0)
    }

    /** Which kind of place a saved film went to, so the page can say it in words. */
    enum class Kind { PHONE, CARD, DOWNLOADS, ELSEWHERE }

    data class Place(val kind: Kind, val path: String)

    private const val STORAGE = "com.android.externalstorage.documents"
    private const val DOWNLOADS = "com.android.providers.downloads.documents"

    /**
     * Where the document the animator picked is, from what the picker's address says.
     *
     * The phone's own storage and a memory card hand back the folder path, so the page
     * can say "Movies/film.mp4"; Downloads hands back a number, so the name is all
     * there is; and any other provider (a cloud folder, a file manager) is named by
     * the file alone, because its address means nothing to read.
     *
     * @param authority the address's authority
     * @param documentId what DocumentsContract.getDocumentId gives, or null
     * @param name the document's display name, or null if it could not be asked
     */
    fun savedWhere(authority: String?, documentId: String?, name: String?): Place {
        val shown = name?.takeIf { it.isNotBlank() }
        if (authority == STORAGE && documentId != null && ':' in documentId) {
            val volume = documentId.substringBefore(':')
            val path = documentId.substringAfter(':').trim('/')
            if (path.isNotEmpty())
                return Place(if (volume == "primary") Kind.PHONE else Kind.CARD, path)
        }
        if (authority == DOWNLOADS) {
            // "raw:/storage/emulated/0/Download/film.mp4" on some builds: the name is in it.
            val raw = documentId?.takeIf { it.startsWith("raw:") }?.substringAfterLast('/')
            return Place(Kind.DOWNLOADS, shown ?: raw?.takeIf { it.isNotEmpty() } ?: "")
        }
        return Place(Kind.ELSEWHERE, shown ?: "")
    }

    /**
     * A folder path for reading: from the top of the phone's storage, not from the
     * root of the filesystem. "/storage/emulated/0/Android/data/x/files/projects/film"
     * is "Android/data/x/files/projects/film" to anyone looking for it over USB.
     */
    fun shortPath(path: String, storageRoot: String?): String {
        val root = storageRoot?.trimEnd('/')
        if (!root.isNullOrEmpty() && path.startsWith("$root/")) return path.removePrefix("$root/")
        return path
    }

    /**
     * Whether the chosen document is deleted after an export that did not finish. Only
     * one known to have been empty when it was picked, or one the copy had already
     * started to write into (it no longer holds the old film whole). A document of
     * unknown size is left alone: losing an earlier film is worse than an empty file.
     */
    fun dropOnFailure(done: Boolean, copyStarted: Boolean, sizeAtPick: Long?): Boolean =
        !done && (copyStarted || sizeAtPick == 0L)

    /**
     * Whether a file in the export scratch folder is an export's or a sound mix's scratch.
     * Today each run takes a name of its own under [prefixes]; 0.33.0 and earlier used the
     * four fixed names, which nothing writes any more, so a set left by a killed export
     * (a raw mix can be large) is only ever cleared here.
     */
    fun isScratch(name: String, prefixes: List<String>): Boolean =
        name in OLD_SCRATCH || prefixes.any { name.startsWith(it) }

    private val OLD_SCRATCH = setOf("export.mp4", "export.gif", "mix.pcm", "mix.m4a")
}
