package com.wanderwildwood.komadori

/**
 * Test shots kept in a film's .tests/ folder, and which of them go.
 *
 * A lighting check is taken again and again over a day's shoot and nothing ever
 * removed one, so the folder only grew, at full resolution, inside the film. Only the
 * newest few are worth anything: the check is about the light now. Only names this
 * code writes are ever chosen, so a file anybody else put in the folder is left alone.
 */
object TestShots {

    /** How many test shots a film keeps. */
    const val KEEP = 20

    /** What a test shot is called: the moment it was taken, in milliseconds. */
    private val NAME = Regex("""test_(\d{1,18})\.jpg""")

    /** The name for a test shot taken at [ms]. A string template, so always ASCII digits. */
    fun name(ms: Long) = "test_$ms.jpg"

    /** The time a test shot's name carries, or null when it is not a test shot's name. */
    fun takenAt(name: String): Long? = NAME.matchEntire(name)?.groupValues?.get(1)?.toLongOrNull()

    /**
     * The names to remove so that only the newest [keep] test shots stay. Newest by the
     * time in the name rather than the file's date, which a copy or a restore can change.
     *
     * [justTaken] is the shot that was just written, and it always stays, counted as one
     * of the [keep]. If the phone's clock has been set back, by hand or by a network time
     * fix, its name carries an older time than the ones already kept, and ranking by the
     * name alone would remove it the moment it was taken.
     */
    fun toRemove(names: List<String>, keep: Int = KEEP, justTaken: String? = null): List<String> {
        val ours = names.mapNotNull { n -> takenAt(n)?.let { n to it } }
        val held = justTaken != null && ours.any { it.first == justTaken }
        val room = (keep - if (held) 1 else 0).coerceAtLeast(0)
        return ours.filter { it.first != justTaken || !held }
            .sortedByDescending { it.second }
            .drop(room)
            .map { it.first }
    }
}
