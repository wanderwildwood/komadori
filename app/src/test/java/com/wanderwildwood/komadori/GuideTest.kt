package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The guide is in two places, docs/GUIDE.md and the app's About, and says the same in both. The
 * labels it names are the ones on the buttons.
 */
class GuideTest {
    private fun file(path: String) = listOf(File(path), File("../$path")).first { it.exists() }

    private val strings: Map<String, String> by lazy {
        Regex("<string name=\"([^\"]+)\"[^>]*>(.*?)</string>", RegexOption.DOT_MATCHES_ALL)
            .findAll(file("app/src/main/res/values/strings.xml").readText())
            .associate {
                it.groupValues[1] to it.groupValues[2]
                    .replace("\\'", "'").replace("\\n", "\n").replace("&amp;", "&")
            }
    }

    private val sections: List<Pair<String, String>> by lazy {
        file("docs/GUIDE.md").readText().split(Regex("(?m)^## ")).drop(1).map {
            it.substringBefore('\n') to it.substringAfter('\n').trim().replace("**", "")
        }
    }

    @Test fun theAppAndTheRepoSayTheSame() {
        assertEquals(2, sections.size)
        listOf("guide_first", "guide_deep").zip(sections).forEach { (key, section) ->
            assertEquals(section.second, strings[key])
            assertEquals("guide: " + section.first.lowercase(), strings["${key}_title"]!!.lowercase())
        }
    }

    @Test fun theLabelsItNamesAreOnTheButtons() {
        val words = sections.joinToString("\n") { it.second }
        listOf(
            "bar_controls", "bar_hide", "bar_lock", "bar_play", "bar_compare", "bar_undo", "bar_tools", "bar_review",
            "review_reshoot", "review_insert", "review_move", "review_delete", "review_undo", "review_timing",
            "review_export", "export_save_movie", "review_more", "set_new_hold", "set_manual_controls",
            "set_restore_lock", "set_focus_pull", "set_draw_marks", "set_path_increments", "set_interval",
            "set_auto_shoot", "review_cut_back", "review_cuts", "review_frames", "flicker_match", "export_recipe_write",
        ).forEach { key ->
            val label = strings[key] ?: error("no string $key")
            assertTrue("the guide does not say \"$label\" ($key)", label in words)
        }
    }
}
