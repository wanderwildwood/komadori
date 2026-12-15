package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The icon set ([Icons]) against its files: every icon named is a vector drawable that
 * parses, on the 24 grid, in the one fine line, with no fill; and the check can fail.
 */
class IconsTest {

    private val android = "http://schemas.android.com/apk/res/android"

    private val dir: File = listOf("src/main/res/drawable", "app/src/main/res/drawable")
        .map { File(it) }.first { it.isDirectory }

    /** What is wrong with one icon's XML; empty when it is as the set is drawn. */
    private fun problems(xml: String): List<String> {
        val out = mutableListOf<String>()
        val doc = runCatching {
            DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
                .newDocumentBuilder().parse(xml.byteInputStream())
        }.getOrElse { return listOf("does not parse: ${it.message}") }
        val root = doc.documentElement
        if (root.tagName != "vector") out += "root is <${root.tagName}>, not <vector>"
        fun want(e: Element, name: String, value: String) {
            val v = e.getAttributeNS(android, name)
            if (v != value) out += "$name is '$v', not '$value'"
        }
        want(root, "viewportWidth", "24"); want(root, "viewportHeight", "24")
        want(root, "width", "24dp"); want(root, "height", "24dp")
        val paths = root.getElementsByTagName("path")
        if (paths.length == 0) out += "no path"
        for (i in 0 until paths.length) {
            val p = paths.item(i) as Element
            want(p, "strokeWidth", "1.5")
            want(p, "strokeLineCap", "round"); want(p, "strokeLineJoin", "round")
            if (p.getAttributeNS(android, "strokeColor").isEmpty()) out += "no stroke colour"
            val fill = p.getAttributeNS(android, "fillColor")
            if (fill.isNotEmpty() && fill != "#00000000") out += "filled with $fill"
            val d = p.getAttributeNS(android, "pathData")
            if (d.isBlank()) out += "empty path"
            // Absolute commands only, so every number is a place on the grid.
            val letters = d.filter { it.isLetter() }.toSet()
            if (!"MLCZ".toSet().containsAll(letters)) out += "commands $letters"
            val off = Regex("-?\\d+(\\.\\d+)?").findAll(d).map { it.value.toDouble() }
                .filter { it < 0.0 || it > 24.0 }.toList()
            if (off.isNotEmpty()) out += "off the 24 grid: $off"
        }
        return out
    }

    @Test fun `every icon is a file on the 24 grid in the one line`() {
        val bad = Icons.values().mapNotNull { icon ->
            val f = File(dir, "${icon.file}.xml")
            val why = if (!f.isFile) listOf("no file") else problems(f.readText())
            if (why.isEmpty()) null else "${icon.file}: $why"
        }
        assertTrue(bad.joinToString("; "), bad.isEmpty())
    }

    @Test fun `every icon's name is its file and its resource`() {
        for (icon in Icons.values()) {
            assertTrue(icon.file, Regex("ic_[a-z_]+").matches(icon.file))
            assertEquals(icon.name, icon.file.removePrefix("ic_").uppercase())
            assertEquals(icon.file, R.drawable::class.java.getField(icon.file).getInt(null), icon.res)
        }
        assertEquals(Icons.values().size, Icons.values().map { it.file }.toSet().size)
    }

    @Test fun `the set asked for is all there`() {
        val asked = listOf("controls", "hide", "play", "stop", "compare", "undo_shot", "tools", "review",
            "undo", "redo", "delete", "move", "cut_back", "reshoot", "insert", "more", "export", "timing", "lock",
            "onion", "film", "settings", "frames", "select", "copy", "cut", "paste", "hold", "reverse", "cuts",
            "prev", "next", "close", "check", "back", "plus", "minus")
        assertEquals(asked.map { "ic_$it" }.sorted(), Icons.values().map { it.file }.sorted())
    }

    // No icon file is left out of the list (the launcher's own drawings aside).
    @Test fun `no icon file is outside the list`() {
        val own = setOf("ic_robin", "ic_robin_mono", "ic_launcher_background")
        val files = dir.listFiles { f: File -> f.name.startsWith("ic_") && f.name.endsWith(".xml") }!!
            .map { it.name.removeSuffix(".xml") }.filter { it !in own }
        assertEquals(Icons.values().map { it.file }.sorted(), files.sorted())
    }

    // The old Controls mark (three lines on a 16 grid, butt ends) is what the check is for.
    @Test fun `the old 16 grid icon would fail, so the check can fail`() {
        val old = """<?xml version="1.0" encoding="utf-8"?>
            <vector xmlns:android="http://schemas.android.com/apk/res/android"
                android:width="16dp" android:height="16dp" android:viewportWidth="16" android:viewportHeight="16">
                <path android:pathData="M2,4h12M2,8h12M2,12h12"
                    android:strokeColor="#FFECE6DA" android:strokeWidth="1.5" android:fillColor="#00000000" />
            </vector>"""
        val why = problems(old)
        assertTrue("$why", why.any { "viewportWidth" in it } && why.any { "strokeLineCap" in it } &&
            why.any { "commands" in it })
        assertFalse(problems("<vector").isEmpty())
        val filled = File(dir, "ic_play.xml").readText().replace("#00000000", "#FFECE6DA")
        assertTrue(problems(filled).any { "filled" in it })
    }
}
