package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomTest {
    private val w = 1000f
    private val h = 600f

    @Test fun `identity maps a point to itself`() {
        val (x, y) = Zoom.viewToPicture(Zoom.IDENTITY, 300f, 200f)
        assertEquals(300f, x, 0.001f); assertEquals(200f, y, 0.001f)
    }

    @Test fun `view to picture undoes picture to view under scale and pan`() {
        val s = ZoomState(2.5f, -400f, -250f)
        for ((px, py) in listOf(0f to 0f, 123f to 456f, 999f to 599f)) {
            val (vx, vy) = Zoom.pictureToView(s, px, py)
            val (bx, by) = Zoom.viewToPicture(s, vx, vy)
            assertEquals(px, bx, 0.001f); assertEquals(py, by, 0.001f)
        }
    }

    @Test fun `at 2x the view centre is a quarter in from the picture centre pan`() {
        // 2x with the top-left of the picture at the view's top-left: the view centre
        // (500, 300) is the picture point (250, 150).
        val (x, y) = Zoom.viewToPicture(ZoomState(2f, 0f, 0f), 500f, 300f)
        assertEquals(250f, x, 0.001f); assertEquals(150f, y, 0.001f)
    }

    @Test fun `scale is held between 1x and 4x`() {
        assertEquals(4f, Zoom.clamp(ZoomState(9f), w, h).scale, 0f)
        assertEquals(1f, Zoom.clamp(ZoomState(0.3f), w, h).scale, 0f)
    }

    @Test fun `the picture always covers the view`() {
        val s = Zoom.clamp(ZoomState(2f, 300f, 300f), w, h)
        assertEquals(0f, s.tx, 0f); assertEquals(0f, s.ty, 0f)
        val t = Zoom.clamp(ZoomState(2f, -5000f, -5000f), w, h)
        assertEquals(-1000f, t.tx, 0f); assertEquals(-600f, t.ty, 0f)
        // At 1x there is nothing to pan.
        val one = Zoom.clamp(ZoomState(1f, -50f, 80f), w, h)
        assertEquals(0f, one.tx, 0f); assertEquals(0f, one.ty, 0f)
    }

    @Test fun `a pinch keeps the point under the fingers still`() {
        val start = ZoomState()
        val s = Zoom.pinch(start, 2f, 700f, 400f, w, h)
        assertEquals(2f, s.scale, 0.001f)
        val (px, py) = Zoom.viewToPicture(s, 700f, 400f)
        assertEquals(700f, px, 0.01f); assertEquals(400f, py, 0.01f)
    }

    @Test fun `a pinch near an edge is clamped rather than showing black`() {
        val s = Zoom.pinch(ZoomState(), 2f, 0f, 0f, w, h)
        assertEquals(0f, s.tx, 0f); assertEquals(0f, s.ty, 0f)
        val c = Zoom.pinch(ZoomState(), 3f, 1000f, 600f, w, h)
        assertEquals(-2000f, c.tx, 0.01f); assertEquals(-1200f, c.ty, 0.01f)
    }

    @Test fun `pinching past 4x stops at 4x and out past 1x returns to rest`() {
        val a = Zoom.pinch(ZoomState(3f, -100f, -100f), 5f, 500f, 300f, w, h)
        assertEquals(4f, a.scale, 0f)
        val b = Zoom.pinch(ZoomState(2f, -300f, -200f), 0.1f, 500f, 300f, w, h)
        assertEquals(Zoom.IDENTITY, b)
    }

    @Test fun `pan is clamped to the picture`() {
        val s = Zoom.pan(ZoomState(2f, -10f, -10f), -5000f, 5000f, w, h)
        assertEquals(-1000f, s.tx, 0f); assertEquals(0f, s.ty, 0f)
    }

    @Test fun `a tap while zoomed maps back to the sensor point it was over`() {
        // Zoomed 2x on the top-right quarter; a tap at the view's centre is the
        // centre of that quarter in the picture, and the focus point (a fraction of
        // the picture) follows from it.
        val s = Zoom.clamp(ZoomState(2f, -1000f, 0f), w, h)
        val (px, py) = Zoom.viewToPicture(s, 500f, 300f)
        assertEquals(750f / w, px / w, 0.001f)
        assertEquals(150f / h, py / h, 0.001f)
    }

    @Test fun `zoomed flag and factor text`() {
        assertFalse(ZoomState().zoomed)
        assertTrue(ZoomState(1.5f).zoomed)
        assertEquals("2.0x", Zoom.factor(ZoomState(2f)))
        assertEquals("1.5x", Zoom.factor(ZoomState(1.5f)))
    }
}
