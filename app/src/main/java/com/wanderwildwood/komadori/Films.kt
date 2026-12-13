package com.wanderwildwood.komadori

import java.util.Locale

/**
 * The words and numbers on the Films page, kept free of Android so they can be tested
 * off-device. Labels that are plain words live in strings.xml; what is here is the
 * arithmetic and the unit formatting that a string resource cannot express.
 */
object Films {

    private fun plural(n: Int, one: String, many: String) = if (n == 1) one else many

    /** "48 frames · 2.0s · 24fps" */
    fun subtitle(frames: Int, seconds: Double, fps: Int): String =
        "$frames ${plural(frames, "frame", "frames")} · " +
            Length.text(seconds) + " · ${fps}fps"

    /** "5 films · 1.2 GB", or just "5 films" while the sizes are still being added up. */
    fun total(count: Int, bytes: Long?): String {
        val head = "$count ${plural(count, "film", "films")}"
        return if (bytes == null) head else "$head · ${size(bytes)}"
    }

    fun size(bytes: Long): String = when {
        bytes >= 1L shl 30 -> String.format(Locale.US, "%.1f GB", bytes.toDouble() / (1L shl 30))
        bytes >= 1L shl 20 -> String.format(Locale.US, "%.0f MB", bytes.toDouble() / (1L shl 20))
        else -> String.format(Locale.US, "%d kB", bytes / 1024)
    }

    /**
     * Cards across for a page [widthDp] wide: two in portrait, three or four in landscape.
     * Never fewer than two, so a card stays a poster and not a banner.
     */
    fun columns(widthDp: Int): Int = when {
        widthDp < 500 -> 2
        widthDp < 800 -> 3
        else -> 4
    }

    /** The touch target of the page's back control; never below [MIN_TOUCH_DP]. */
    const val MIN_TOUCH_DP = 48
    const val BACK_DP = 52

    /**
     * A film directory name is "yyyyMMdd-HHmm" plus an optional name. Returns the
     * name ("" when the film was never named) and the stamp.
     */
    fun title(dirName: String): Pair<String, String> =
        dirName.drop(13).trim() to dirName.take(13)

    /** What a film is called on screen: its own name, or [untitled] when it was never named. */
    fun displayName(dirName: String, untitled: String): String =
        title(dirName).first.ifEmpty { untitled }

    /** "Dec 12, 11:41" from a "yyyyMMdd-HHmm" stamp; the raw stamp if it does not parse. */
    fun dateLine(stamp: String, locale: Locale = Locale.getDefault()): String = try {
        java.time.LocalDateTime.parse(stamp, java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"))
            .format(java.time.format.DateTimeFormatter.ofPattern("MMM d, HH:mm", locale))
    } catch (e: java.time.format.DateTimeParseException) { stamp }

    /** [name] cut to [max] letters with an ellipsis, for a corner that has no room for more. */
    fun short(name: String, max: Int): String =
        if (name.length <= max || max < 2) name else name.take(max - 1).trimEnd() + "…"

    /** "Dec 12" for a moment in milliseconds, in this phone's zone: when a film was deleted. */
    fun dayLine(ms: Long, locale: Locale = Locale.getDefault(),
                zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String =
        java.time.Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
            .format(java.time.format.DateTimeFormatter.ofPattern("MMM d", locale))

    /** Films split into rows of [across]; the last row is shorter, never padded here. */
    fun <T> rows(items: List<T>, across: Int): List<List<T>> = items.chunked(across.coerceAtLeast(1))
}
