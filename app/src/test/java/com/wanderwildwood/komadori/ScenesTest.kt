package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScenesTest {

    private fun film(n: Int, vararg names: Pair<Int, String>): List<FrameMeta> =
        MutableList(n) { FrameMeta.NONE }.also { for ((i, name) in names) it[i] = FrameMeta(scene = name) }

    @Test fun `a film with no named frame has no scenes`() {
        assertEquals(emptyList<Scenes.Scene>(), Scenes.list(film(5), 5))
        assertEquals(emptyList<Scenes.Scene>(), Scenes.list(emptyList(), 0))
    }

    @Test fun `scenes cover every frame once, the unnamed opening first`() {
        val meta = film(10, 3 to "Kitchen", 7 to "Garden")
        val list = Scenes.list(meta, 10)
        assertEquals(listOf(Scenes.Scene("", 0, 2), Scenes.Scene("Kitchen", 3, 6), Scenes.Scene("Garden", 7, 9)), list)
        assertTrue(list[0].opening)
        assertFalse(list[1].opening)
        assertEquals((0 until 10).toList(), list.flatMap { it.range })
        assertEquals(4, list[1].count)
        assertEquals(1, Scenes.indexAt(list, 5))
        assertEquals(-1, Scenes.indexAt(list, 10))
    }

    @Test fun `a name on the first frame leaves no opening, and a record list shorter than the film is enough`() {
        assertEquals(listOf(Scenes.Scene("One", 0, 3), Scenes.Scene("Two", 4, 5)),
            Scenes.list(film(6, 0 to "One", 4 to "Two"), 6))
        // Records can be shorter than the film (they are padded on use): the last scene still runs to the end.
        assertEquals(listOf(Scenes.Scene("", 0, 0), Scenes.Scene("Two", 1, 7)), Scenes.list(film(2, 1 to "Two"), 8))
    }

    @Test fun `a new scene is offered the number of its place`() {
        assertEquals(1, Scenes.numberFor(film(5), 5, 0))
        // The frames before it become the first scene, so it is the second.
        assertEquals(2, Scenes.numberFor(film(5), 5, 3))
        assertEquals(3, Scenes.numberFor(film(9, 2 to "a"), 9, 6))
        assertEquals(2, Scenes.numberFor(film(9, 0 to "a"), 9, 6))
        assertEquals(2, Scenes.numberFor(film(9, 6 to "a"), 9, 3))
    }

    @Test fun `a typed name is one clean line of at most forty letters`() {
        assertEquals("Kitchen, night", Scenes.clean("  Kitchen,\n night\t "))
        assertEquals("", Scenes.clean(" \n "))
        assertEquals(Scenes.NAME_MAX, Scenes.clean("x".repeat(90)).length)
    }

    @Test fun `moving a scene trades places with its neighbour and carries its name`() {
        val meta = film(10, 3 to "Kitchen", 7 to "Garden")
        val list = Scenes.list(meta, 10)
        assertNull(Scenes.move(list, 0, earlier = true))
        assertNull(Scenes.move(list, 2, earlier = false))
        assertNull(Scenes.move(list, 5, earlier = true))

        val later = Scenes.move(list, 1, earlier = false)!!
        assertEquals(Scenes.Move(listOf(3, 4, 5, 6), 10), later)
        val order = PickOrders.move(10, later.picked, later.gap)
        assertEquals(listOf(0, 1, 2, 7, 8, 9, 3, 4, 5, 6), order)
        assertEquals(listOf(Scenes.Scene("", 0, 2), Scenes.Scene("Garden", 3, 5), Scenes.Scene("Kitchen", 6, 9)),
            Scenes.list(FrameData.after(order, meta, emptyList()), 10))

        val earlier = Scenes.move(list, 2, earlier = true)!!
        assertEquals(order, PickOrders.move(10, earlier.picked, earlier.gap))
    }

    @Test fun `the opening is named only when a move takes it out of first place`() {
        val withOpening = Scenes.list(film(10, 3 to "Kitchen", 7 to "Garden"), 10)
        assertTrue(Scenes.moveNamesOpening(withOpening, 0, earlier = false))
        assertTrue(Scenes.moveNamesOpening(withOpening, 1, earlier = true))
        assertFalse(Scenes.moveNamesOpening(withOpening, 1, earlier = false))
        assertFalse(Scenes.moveNamesOpening(withOpening, 2, earlier = true))
        val named = Scenes.list(film(10, 0 to "One", 7 to "Garden"), 10)
        assertFalse(Scenes.moveNamesOpening(named, 0, earlier = false))
        assertFalse(Scenes.moveNamesOpening(named, 1, earlier = true))
    }

    @Test fun `a scene's length and where its sound starts follow the holds`() {
        val holds = listOf(1, 2, 2, 1, 4, 1)
        val s = Scenes.Scene("x", 2, 4)
        assertEquals(7L, Scenes.beats(s, holds::get))
        assertEquals(3L, Scenes.beatsBefore(s, holds::get))
        assertEquals(0L, Scenes.beatsBefore(Scenes.Scene("", 0, 1), holds::get))
    }

    @Test fun `a scene's name is safe in a file name`() {
        assertEquals("Kitchen - night_2", Scenes.fileWord("Kitchen - night/2"))
        assertEquals("scene", Scenes.fileWord("   "))
        assertEquals("___", Scenes.fileWord("?:*"))
    }

    @Test fun `a remembered export is taken only for the film it was asked of`() {
        val s = Scenes.Scene("x", 3, 6)
        val text = Scenes.remembered(s, 10)
        assertEquals(3..6, Scenes.recall(text, 10))
        // A frame was added or taken while the file was being chosen.
        assertNull(Scenes.recall(text, 11))
        assertNull(Scenes.recall("", 10))
        assertNull(Scenes.recall(null, 10))
        assertNull(Scenes.recall("3 x 10", 10))
        assertNull(Scenes.recall("6 3 10", 10))
        assertNull(Scenes.recall("3 10 10", 10))
    }

    @Test fun `a scene's name is kept in the frame's record and read back`() {
        val m = FrameMeta(scene = "Kitchen = night & day", label = "ah")
        val line = FrameData.encode(4, m)!!
        assertEquals(4 to m, FrameData.decode(line))
        assertFalse(line.removePrefix("fx=").contains(" night"))
        // A record without one reads as no scene, as every film made before scenes does.
        assertEquals("", FrameData.decode("fx=2 label=ah")!!.second.scene)
        assertNull(FrameData.encode(0, FrameMeta(scene = "")))
    }
}
