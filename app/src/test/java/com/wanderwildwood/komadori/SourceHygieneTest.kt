package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Checks the source can make about itself, for mistakes that read as correct.
 *
 * These exist because of one specific failure. A `playJustStarted` flag was declared,
 * a branch was written that depended on it, and the commit message said the bug was
 * fixed -- but nothing anywhere ever set the flag, so the branch was unreachable and
 * the behaviour never changed. Two rounds of human-style reading did not see it. The
 * check below, run against that exact revision, does.
 *
 * A test that reads source is a poor substitute for one that runs it, and is not
 * offered as anything else. It is here because this class of mistake has happened
 * repeatedly and costs milliseconds to make impossible.
 */
class SourceHygieneTest {

    /** A boolean flag nothing can ever turn on is a branch that cannot run. */
    private fun deadFlags(text: String): List<String> {
        val decl = Regex("""private\s+var\s+(\w+)\s*(?::\s*Boolean\s*)?=\s*false""")
        return decl.findAll(text).mapNotNull { m ->
            val name = m.groupValues[1]
            // Any assignment of something other than false.
            val setsTrue = Regex("""(?<![.\w])$name\s*=\s*(?!false\b)\S""").containsMatchIn(text)
            // Any mention that is not itself an assignment.
            val isRead = Regex("""(?<![.\w])$name\b(?!\s*=[^=])""").containsMatchIn(text)
            if (isRead && !setsTrue) name else null
        }.toList()
    }

    private fun sources(): List<File> {
        for (base in listOf("src/main/java/com/wanderwildwood/komadori",
                            "app/src/main/java/com/wanderwildwood/komadori")) {
            val d = File(base)
            if (d.isDirectory) return d.listFiles { f: File -> f.name.endsWith(".kt") }?.toList() ?: emptyList()
        }
        return emptyList()
    }

    /**
     * The positive control. A detector that has stopped detecting passes silently and
     * is worse than no detector, so it is made to catch the real historical case --
     * reduced to its essentials -- every time it runs.
     */
    @Test
    fun `the detector still detects the bug it was written for`() {
        val buggy = """
            private var playJustStarted = false
            private fun playLoop() {
                if (playJustStarted) {
                    playJustStarted = false
                    return
                }
            }
        """.trimIndent()
        assertEquals(listOf("playJustStarted"), deadFlags(buggy))

        val fixed = buggy.replace("private fun playLoop() {",
            "private fun togglePlay() { playJustStarted = true }\n            private fun playLoop() {")
        assertEquals(emptyList<String>(), deadFlags(fixed))
    }

    /**
     * A debug seam read outside a BuildConfig.DEBUG guard would fire in a release
     * build, and these seams exist to make writes FAIL -- one loose in the field
     * destroys real footage while reporting success.
     *
     * Not theoretical about this app: the release APK is not minified
     * (isMinifyEnabled = false), and the harness strings are readable in its dex. The
     * debug code ships; only a runtime boolean stops it.
     */
    private fun ungatedSeams(text: String): List<String> {
        val names = Regex("""private\s+var\s+(\w*FailFor)\b""")
            .findAll(text).map { it.groupValues[1] }.toSet()
        val out = mutableListOf<String>()
        for (name in names) {
            val mention = Regex("""(?<![.\w])$name\b""")
            val assign = Regex("""(?<![.\w])$name\s*=""")
            text.lines().forEachIndexed { i, line ->
                if (!mention.containsMatchIn(line)) return@forEachIndexed
                // Declarations and assignments are not reads. Every assignment lives
                // inside maybeSelfTest, which is gated whole.
                if (line.contains("private var $name") || assign.containsMatchIn(line)) return@forEachIndexed
                if (!line.contains("BuildConfig.DEBUG")) out += "$name (line ${i + 1})"
            }
        }
        return out
    }

    @Test
    fun `the seam detector still detects an ungated seam`() {
        val buggy = """
            private var rawFailFor: String? = null
            fun write() {
                rawFailFor?.let { error("forced") }
            }
        """.trimIndent()
        assertEquals(listOf("rawFailFor (line 3)"), ungatedSeams(buggy))

        // ⚠ Four spaces, not sixteen: trimIndent() has already stripped the margin.
        // Aiming at the pre-trim indentation made this replace a no-op, so "fixed" was
        // the buggy text and the control failed -- which is the control working.
        val fixed = buggy.replace("    rawFailFor?.let",
            "    if (BuildConfig.DEBUG) rawFailFor?.let")
        assertTrue("the replace did nothing; the control would prove nothing", fixed != buggy)
        assertEquals(emptyList<String>(), ungatedSeams(fixed))
    }

    @Test
    fun `no debug seam is read outside a DEBUG guard`() {
        val files = sources()
        assertTrue("no sources found; this test would pass vacuously", files.isNotEmpty())
        val loose = files.flatMap { f -> ungatedSeams(f.readText()).map { "${f.name}: $it" } }
        assertTrue("a write-failure seam is reachable in a release build:\n" +
            loose.joinToString("\n"), loose.isEmpty())
    }

    /**
     * Both harnesses pin their own check total, and the guard reads
     * `if (EXPECTED_CHECKS > 0 && made != EXPECTED_CHECKS)`. Pinning it to zero turns
     * the guard off in a way that still looks like a number -- and that total has
     * caught five separate miscounts, every one of them a step that silently stopped
     * running.
     */
    @Test
    fun `the pinned check totals are not switched off`() {
        val f = sources().firstOrNull { it.name == "CaptureActivity.kt" }
        assertTrue("CaptureActivity.kt not found", f != null)
        val totals = Regex("""val EXPECTED_CHECKS = (\d+)""")
            .findAll(f!!.readText()).map { it.groupValues[1].toInt() }.toList()
        assertEquals("both harnesses should pin a total", 2, totals.size)
        assertTrue("a pinned total of 0 disables the guard entirely: $totals",
            totals.all { it > 0 })
    }

    @Test
    fun `no flag in the app is read but never set`() {
        val files = sources()
        assertTrue("no sources found; this test would pass vacuously", files.isNotEmpty())
        val dead = files.flatMap { f -> deadFlags(f.readText()).map { "${f.name}: $it" } }
        assertTrue("declared, read, and never set -- the branch cannot run:\n" +
            dead.joinToString("\n"), dead.isEmpty())
    }

    /**
     * The stale-buffer guard has failed CLOSED three separate times, each time
     * discarding every frame for the rest of a session because a comparison treated an
     * unknown value as a definite mismatch. Pin the shape.
     */
    @Test
    fun `the stale-buffer guard rejects only on strictly positive timestamps`() {
        val f = sources().firstOrNull { it.name == "CameraController.kt" }
        assertTrue("CameraController.kt not found", f != null)
        val text = f!!.readText()
        assertTrue("the staleness comparisons have gone",
            Regex("""<=\s*staleAtOrBefore""").findAll(text).count() >= 2)
        assertTrue("a timestamp guard uses >= 0 where > 0 is meant: an unset (zero) " +
            "timestamp would read as a definite mismatch and discard every frame",
            !text.contains("stamp >= 0L") && !text.contains("timestamp >= 0L"))
    }
}
