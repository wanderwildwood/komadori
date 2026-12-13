package com.wanderwildwood.komadori

import java.io.File

/**
 * How long the copy clipboard keeps its frames: for the session, and no longer.
 *
 * It used to keep them for ever -- full-size frames, 25 MB for three in the walkthrough --
 * through deleting the film they came from and through every restart, with nothing on
 * screen that could empty it. It is cleared when the app is closed for good: when the
 * screen is finished (not merely turned or put behind another app), or, because a phone
 * often ends an app without saying so, at the next fresh start. Never while the screen
 * that could still paste it is alive: an activity rebuilt from saved state is the same
 * session, and keeps it.
 */
object ClipboardLife {

    const val DIR = "clipboard"
    const val CLEARING = ".clipboard-clearing"

    /** Whether a start should clear what an earlier session left: only a fresh one. */
    fun clearAtStart(restoringState: Boolean): Boolean = !restoringState

    /**
     * Empty the clipboard under [base]: renamed aside first (atomic, so a paste never
     * meets half a clipboard), then removed without following links. Also finishes a
     * clearing a dead process left part done. True when nothing is left.
     */
    fun clear(base: File): Boolean {
        for (d in base.listFiles() ?: emptyArray()) {
            if (d.name.startsWith(CLEARING)) RecentlyDeleted.deleteTree(d)
        }
        val clip = File(base, DIR)
        if (!clip.exists()) return true
        var doomed = File(base, CLEARING)
        var n = 2
        while (doomed.exists()) { doomed = File(base, "$CLEARING-$n"); n++ }
        if (!clip.renameTo(doomed)) return false
        RecentlyDeleted.deleteTree(doomed)
        return !clip.exists()
    }
}
