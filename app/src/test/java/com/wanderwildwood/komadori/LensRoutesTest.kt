package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Lens discovery and the order a lens is opened in, on made-up phones.
 *
 * None of the three phones this was tested on needed anything past opening a lens
 * alone, so the routes through a logical camera have only ever run here.
 */
class LensRoutesTest {

    private fun back(id: String, mm: Int?, physicals: List<String> = emptyList(),
                     zoom: ClosedFloatingPointRange<Float>? = null, raw: Boolean = false) =
        CameraFacts(id, back = true, equivMm = mm, physicalIds = physicals, zoomRange = zoom, hasRaw = raw)

    private fun front(id: String, mm: Int?, physicals: List<String> = emptyList()) =
        CameraFacts(id, back = false, equivMm = mm, physicalIds = physicals)

    // ---- discovery ----

    @Test
    fun `a phone with one lens has one route and nothing else`() {
        val lenses = LensRoutes.choose(listOf("0", "1"), listOf(back("0", 26), front("1", 24)))
        assertEquals(1, lenses.size)
        val l = lenses[0]
        assertEquals("0", l.id)
        assertNull(l.via)
        assertEquals(emptyList<String>(), l.alternates)
        assertNull(l.zoom)
        assertEquals(listOf(LensRoute("0")), LensRoutes.routesFor(l.id, l.via, l.alternates, l.zoom))
    }

    /** A Pixel-style rear: one advertised logical camera, three sensors behind it, none listed. */
    private val pixel = listOf(
        back("0", 25, physicals = listOf("2", "3", "4"), zoom = 0.6f..20f, raw = true),
        front("1", 24),
        back("2", 25),
        back("3", 16),
        back("4", 113),
    )

    @Test
    fun `unlisted physical sensors are reached through their logical camera`() {
        val lenses = LensRoutes.choose(listOf("0", "1"), pixel)
        assertEquals(listOf(16, 25, 113), lenses.map { it.equivMm })
        assertEquals(listOf("3", "2", "4"), lenses.map { it.id })
        assertTrue(lenses.all { it.via == "0" })
        // The main sensor and the logical camera are the same lens: the sensor is
        // shot, the logical camera is an alternate.
        assertEquals(listOf("0"), lenses[1].alternates)
        assertEquals(emptyList<String>(), lenses[0].alternates)
    }

    @Test
    fun `the zoom route frames each lens by its focal length against the logical camera`() {
        val lenses = LensRoutes.choose(listOf("0", "1"), pixel).associateBy { it.equivMm }
        assertEquals(16f / 25f, lenses.getValue(16).zoom!!.ratio, 1e-4f)
        assertEquals(1f, lenses.getValue(25).zoom!!.ratio, 1e-4f)
        assertEquals(113f / 25f, lenses.getValue(113).zoom!!.ratio, 1e-4f)
        assertTrue(lenses.values.all { it.zoom!!.logicalId == "0" && it.zoom!!.hasRaw })
    }

    @Test
    fun `a ratio just past the range is clamped, one far past it is no route`() {
        val logical = back("0", 25, zoom = 1f..5f)
        // 23/25 = 0.92, within 10% of 1.0: clamped to the end of the range.
        assertEquals(1f, LensRoutes.zoomFor(back("2", 23), logical)!!.ratio, 0f)
        // 230/25 = 9.2, nowhere near 5: the logical camera cannot frame it.
        assertNull(LensRoutes.zoomFor(back("3", 230), logical))
        assertNull(LensRoutes.zoomFor(back("4", 13), logical))
        // No advertised range, or no focal length, means no zoom route.
        assertNull(LensRoutes.zoomFor(back("2", 50), back("0", 25)))
        assertNull(LensRoutes.zoomFor(back("2", 50), back("0", null, zoom = 1f..5f)))
        // A logical camera is never a zoom route to itself.
        assertNull(LensRoutes.zoomFor(logical, logical))
    }

    @Test
    fun `a listed physical sensor opens alone and has no via`() {
        val facts = listOf(
            back("0", 25, physicals = listOf("2", "3"), zoom = 0.5f..10f),
            back("2", 25),
            back("3", 70),
        )
        val lenses = LensRoutes.choose(listOf("0", "2", "3"), facts).associateBy { it.id }
        assertNull(lenses.getValue("2").via)
        assertNull(lenses.getValue("3").via)
        // Its zoom route remains, as the last thing to try.
        assertEquals("0", lenses.getValue("3").zoom!!.logicalId)
    }

    @Test
    fun `a sensor claimed by two logical cameras goes through the first advertised`() {
        val facts = listOf(
            back("0", 25, physicals = listOf("5", "6")),
            back("1", 70, physicals = listOf("6", "7")),
            back("5", 25), back("6", 16), back("7", 70),
        )
        val lenses = LensRoutes.choose(listOf("0", "1"), facts).associateBy { it.id }
        assertEquals("0", lenses.getValue("6").via)
        assertEquals("1", lenses.getValue("7").via)
        assertEquals(listOf("1"), lenses.getValue("7").alternates)
    }

    @Test
    fun `a front logical camera is never a way to a rear lens`() {
        val facts = listOf(front("1", 24, physicals = listOf("3")), back("0", 26), back("3", 16))
        val lenses = LensRoutes.choose(listOf("0", "1"), facts).associateBy { it.id }
        assertNull(lenses.getValue("3").via)
        assertNull(lenses.getValue("3").zoom)
    }

    @Test
    fun `an id with no focal length is no lens, but its sensors still route through it`() {
        val facts = listOf(back("0", null, physicals = listOf("2")), back("2", 25))
        val lenses = LensRoutes.choose(listOf("0"), facts)
        assertEquals(listOf("2"), lenses.map { it.id })
        assertEquals("0", lenses[0].via)
    }

    @Test
    fun `of two ids at one focal length the single sensor wins, then the lower id`() {
        val facts = listOf(
            back("9", 25, physicals = listOf("4")),
            back("4", 25),
            back("2", 25),
        )
        val l = LensRoutes.choose(listOf("9", "4"), facts).single()
        assertEquals("2", l.id)
        // Only advertised ids are alternates; "4" is listed, "9" is the logical one.
        assertEquals(listOf("4", "9"), l.alternates)
    }

    @Test
    fun `the Leitzphone shape - unlisted ids belonging to no logical camera - is unchanged`() {
        val facts = listOf(back("0", 26), front("1", 24), back("2", 23), back("3", 13), back("4", 70))
        val lenses = LensRoutes.choose(listOf("0", "1"), facts)
        assertEquals(listOf("3", "2", "0", "4"), lenses.map { it.id })
        assertTrue(lenses.all { it.via == null && it.zoom == null && it.alternates.isEmpty() })
    }

    // ---- routes ----

    @Test
    fun `routes run alone, pinned through the logical camera, alternates, then fused`() {
        val z = ZoomRoute("0", 4.52f, hasRaw = true)
        assertEquals(
            listOf(LensRoute("4"), LensRoute("0", physical = "4"), LensRoute("8"), LensRoute("0", zoom = 4.52f)),
            LensRoutes.routesFor("4", "0", listOf("8"), z),
        )
    }

    @Test
    fun `no route is tried twice`() {
        assertEquals(
            listOf(LensRoute("4"), LensRoute("0", physical = "4"), LensRoute("0")),
            LensRoutes.routesFor("4", "0", listOf("0", "4", "0"), null),
        )
        // A via naming the lens itself is not a second way in.
        assertEquals(listOf(LensRoute("4")), LensRoutes.routesFor("4", "4", emptyList(), null))
    }

    @Test
    fun `a zoom of one on a logical camera already tried plainly is dropped`() {
        val z = ZoomRoute("0", 1f, hasRaw = false)
        assertEquals(
            listOf(LensRoute("2"), LensRoute("0", physical = "2"), LensRoute("0")),
            LensRoutes.routesFor("2", "0", listOf("0"), z),
        )
        // Not tried plainly: the zoom route stays, at 1.0.
        assertEquals(
            listOf(LensRoute("2"), LensRoute("0", physical = "2"), LensRoute("0", zoom = 1f)),
            LensRoutes.routesFor("2", "0", emptyList(), z),
        )
    }

    @Test
    fun `only the zoom route is fused, and its log line says so`() {
        val routes = LensRoutes.routesFor("4", "0", listOf("8"), ZoomRoute("0", 4.52f, true))
        assertEquals(listOf(false, false, false, true), routes.map { it.fused })
        assertEquals("0", routes[3].charsId)
        assertEquals("4", routes[1].charsId)
        assertTrue(routes[3].toString().contains("FUSED"))
        assertTrue(routes[3].toString().contains("4.52x"))
        assertTrue(routes.take(3).none { it.toString().contains("FUSED") })
    }

    // ---- retry and fallback ----

    private enum class Outcome { OK, FAIL, TIMEOUT }

    /** The open loop as CameraController runs it: which routes were tried, and the answer. */
    private fun walk(routes: List<LensRoute>, outcome: (LensRoute) -> Outcome): Pair<List<LensRoute>, Outcome> {
        val tried = mutableListOf<LensRoute>()
        var attempt = 0
        while (true) {
            val r = routes[attempt]
            tried += r
            val o = outcome(r)
            attempt = LensRoutes.nextAttempt(routes.size, attempt, o == Outcome.OK, o == Outcome.TIMEOUT)
                ?: return tried to o
        }
    }

    private val all = LensRoutes.routesFor("4", "0", listOf("8"), ZoomRoute("0", 4.52f, true))

    @Test
    fun `a lens that opens alone tries nothing else`() {
        val (tried, o) = walk(all) { Outcome.OK }
        assertEquals(listOf(all[0]), tried)
        assertEquals(Outcome.OK, o)
    }

    @Test
    fun `the fused route is reached only after every other route fails`() {
        val (tried, o) = walk(all) { if (it.fused) Outcome.OK else Outcome.FAIL }
        assertEquals(all, tried)
        assertEquals(Outcome.OK, o)
    }

    @Test
    fun `the pinned route stops the walk when it works`() {
        val (tried, _) = walk(all) { if (it.physical != null) Outcome.OK else Outcome.FAIL }
        assertEquals(all.take(2), tried)
    }

    @Test
    fun `a timeout is final, wherever it happens`() {
        val (tried, o) = walk(all) { if (it.physical != null) Outcome.TIMEOUT else Outcome.FAIL }
        assertEquals(all.take(2), tried)
        assertEquals(Outcome.TIMEOUT, o)
        assertNull(LensRoutes.nextAttempt(4, 0, ok = false, timedOut = true))
    }

    @Test
    fun `when every route fails the last failure is the answer`() {
        val (tried, o) = walk(all) { Outcome.FAIL }
        assertEquals(all, tried)
        assertEquals(Outcome.FAIL, o)
        assertNull(LensRoutes.nextAttempt(1, 0, ok = false, timedOut = false))
    }

    // ---- DNG ----

    @Test
    fun `DNG on the fused route needs the logical camera's RAW, not the lens's`() {
        val fused = LensRoute("0", zoom = 2f)
        assertTrue(LensRoutes.rawRefusal(fused, lensHasRaw = true, zoomHasRaw = false)!!.contains("fused"))
        assertNull(LensRoutes.rawRefusal(fused, lensHasRaw = false, zoomHasRaw = true))
        assertNull(LensRoutes.rawRefusal(LensRoute("4"), lensHasRaw = true, zoomHasRaw = false))
        assertNull(LensRoutes.rawRefusal(LensRoute("0", physical = "4"), lensHasRaw = true, zoomHasRaw = false))
        assertTrue(LensRoutes.rawRefusal(LensRoute("4"), lensHasRaw = false, zoomHasRaw = true) != null)
    }
}
