package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReferenceVideoTest {

    @Test fun `a frame shows the moment its own time in the film falls at`() {
        val ones = { _: Int -> 1 }
        assertEquals(0L, ReferenceVideo.filmMs(0, ones, 24))
        assertEquals(500L, ReferenceVideo.filmMs(12, ones, 24))
        assertEquals(1000L, ReferenceVideo.filmMs(12, ones, 12))
    }

    @Test fun `shooting on twos keeps the real timing`() {
        // Frames held two beats each: frame 6 starts 12 beats in, half a second at 24.
        assertEquals(500L, ReferenceVideo.filmMs(6, { 2 }, 24))
        // A mix: 1, 3, 2 beats before frame 3 is 6 beats.
        val holds = listOf(1, 3, 2, 1)
        assertEquals(250L, ReferenceVideo.filmMs(3, { holds[it] }, 24))
        // A hold below one is one beat, as everywhere else.
        assertEquals(125L, ReferenceVideo.filmMs(3, { 0 }, 24))
    }

    @Test fun `past the end of the video nothing is shown`() {
        assertEquals(0L, ReferenceVideo.videoMs(0, 2000))
        assertEquals(1999L, ReferenceVideo.videoMs(1999, 2000))
        assertNull(ReferenceVideo.videoMs(2000, 2000))
        assertNull(ReferenceVideo.videoMs(10, 0))
    }

    @Test fun `settings are kept as text and anything odd is the default`() {
        val s = ReferenceVideo.Settings(35, ReferenceVideo.Place.OVER)
        assertEquals(s, ReferenceVideo.parse(ReferenceVideo.format(s)))
        assertEquals(ReferenceVideo.Settings(), ReferenceVideo.parse(null))
        assertEquals(ReferenceVideo.Settings(), ReferenceVideo.parse("nonsense\nplace=sideways\nstrength=lots"))
        assertEquals(100, ReferenceVideo.parse("strength=250").strength)
        assertEquals(ReferenceVideo.Place.CORNER, ReferenceVideo.Settings().place)
    }

    @Test fun `the files are never taken for frames`() {
        // Frame listing, export and the harness look only for names starting frame_.
        for (name in listOf(ReferenceVideo.FILE, ReferenceVideo.SETTINGS_FILE, ReferenceVideo.FILE + ".tmp")) {
            assert(!name.startsWith("frame_")) { name }
        }
    }

    @Test fun `every picker has a request code of its own`() {
        val all = Pickers.ALL
        assertEquals("$all", all.size, all.toSet().size)
    }
}
