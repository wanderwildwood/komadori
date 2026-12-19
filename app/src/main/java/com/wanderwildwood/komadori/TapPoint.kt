package com.wanderwildwood.komadori

/**
 * Moving a point on the picture between the screen, the preview's buffer and the
 * sensor, all as fractions 0..1.
 *
 * Three frames are involved and each is a quarter-turn apart from the next. The screen
 * shows the buffer turned by the display rotation; the buffer itself arrives in the
 * phone's natural orientation, which is the sensor's picture turned by
 * SENSOR_ORIENTATION. A focus region is asked for in the sensor's own coordinates, so
 * it needs both turns undone. Undoing the display rotation alone left it a quarter-turn
 * out on a sensor mounted at 90: only taps near the middle focused where they were put.
 *
 * The drift watch reads TextureView.getBitmap, which is the buffer without the view's
 * transform, so its patch is placed by undoing the display rotation only.
 *
 * Degrees are the clockwise turn that takes the inner frame to the outer one.
 */
object TapPoint {
    /** From the outer frame back to the inner one, across a clockwise turn of [deg]. */
    fun undo(u: Float, v: Float, deg: Int): Pair<Float, Float> = when (((deg % 360) + 360) % 360) {
        90 -> v to (1f - u)
        180 -> (1f - u) to (1f - v)
        270 -> (1f - v) to u
        else -> u to v
    }

    /** From the inner frame out to the outer one: the reverse of [undo]. */
    fun redo(x: Float, y: Float, deg: Int): Pair<Float, Float> = when (((deg % 360) + 360) % 360) {
        90 -> (1f - y) to x
        180 -> (1f - x) to (1f - y)
        270 -> y to (1f - x)
        else -> x to y
    }

    /** The sensor point for a point on the screen's picture. */
    fun toSensor(u: Float, v: Float, displayDeg: Int, sensorDeg: Int): Pair<Float, Float> =
        undo(u, v, displayDeg + sensorDeg)
}
