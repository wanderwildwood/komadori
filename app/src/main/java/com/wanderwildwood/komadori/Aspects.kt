package com.wanderwildwood.komadori

/**
 * Delivery aspects: the shape the finished film is cropped to, shown on the camera
 * screen as a mask. Widest first, then the upright shapes for phone screens. The
 * sensor is 4:3 on its side, so an upright shape is a tall slice of the frame.
 *
 * Kept with a film by name (timing.txt "aspect=16:9"), and the last one chosen is
 * remembered by name too. It used to be remembered by its place in a shorter list,
 * which [indexFor] still reads, so a choice made before the list grew is kept.
 */
object Aspects {
    val ALL: List<Pair<String, Float>> = listOf(
        "off" to 0f,
        "16:9" to 16f / 9f,
        "1.85:1" to 1.85f,
        "2.39:1" to 2.39f,
        "4:3" to 4f / 3f,
        "1:1" to 1f,
        "4:5" to 4f / 5f,
        "9:16" to 9f / 16f,
    )

    /** The list as it was before 12-15, whose places the old preference holds. */
    private val LEGACY = listOf("off", "16:9", "2.39:1", "4:3", "1:1")

    /** Where a remembered choice sits now: by name, or else by its old place. */
    fun indexFor(name: String?, legacyIndex: Int): Int {
        val want = name ?: LEGACY.getOrNull(legacyIndex) ?: return 0
        return ALL.indexOfFirst { it.first == want }.coerceAtLeast(0)
    }
}
