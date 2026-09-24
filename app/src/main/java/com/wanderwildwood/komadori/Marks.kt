package com.wanderwildwood.komadori

/** Which frames an edit covers. */
enum class Scope { ALL, RANGE, FRAME }

/**
 * Which frames the current scope names.
 *
 * Pulled out of CaptureActivity so it can be tested on a workstation instead of a
 * phone. Getting this wrong is quiet: nothing fails and nothing warns, the edit simply
 * lands on a stretch of film the animator did not choose, and they find out at
 * playback. That is worth more than an in-app check that only runs when a phone is
 * awake, unlocked and plugged in.
 */
object Marks {

    /**
     * @param n how many frames the film has.
     * @return the frames covered, or null if there is no film yet.
     *
     * ⚠ Both marks are INCLUSIVE, and either may be missing: a single mark means "from
     * here to the end" or "from the start to here", which is how a run gets marked in
     * one gesture. Marks made by scrubbing backwards arrive the wrong way round and
     * must still name the same run rather than an empty one.
     */
    fun range(scope: Scope, reviewIndex: Int, markIn: Int?, markOut: Int?, n: Int): IntRange? {
        if (n <= 0) return null
        return when (scope) {
            Scope.FRAME -> reviewIndex..reviewIndex
            Scope.RANGE -> {
                val a = markIn ?: 0
                val b = markOut ?: n - 1
                minOf(a, b)..maxOf(a, b)
            }
            Scope.ALL -> 0 until n
        }
    }
}
