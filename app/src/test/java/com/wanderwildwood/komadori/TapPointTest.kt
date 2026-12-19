package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Test

class TapPointTest {
    private fun near(want: Pair<Float, Float>, got: Pair<Float, Float>) {
        assertEquals(want.first, got.first, 1e-6f)
        assertEquals(want.second, got.second, 1e-6f)
    }

    @Test fun uprightOnASensorAtNinetyTheTopOfThePictureIsTheSensorsLeftEdge() {
        // A puppet near the top middle of the upright picture. The sensor's picture is
        // turned a quarter clockwise to stand up, so its left edge is the picture's top.
        near(0.1f to 0.5f, TapPoint.toSensor(0.5f, 0.1f, displayDeg = 0, sensorDeg = 90))
        // And the picture's right edge is the sensor's top.
        near(0.5f to 0.1f, TapPoint.toSensor(0.9f, 0.5f, displayDeg = 0, sensorDeg = 90))
    }

    @Test fun onItsSideTheTwoTurnsCancel() {
        // In landscape the preview is turned back by 270 and the sensor by 90: the
        // screen's picture is the sensor's own way round.
        near(0.3f to 0.7f, TapPoint.toSensor(0.3f, 0.7f, displayDeg = 270, sensorDeg = 90))
    }

    @Test fun theMiddleStaysTheMiddle() {
        for (d in listOf(0, 90, 180, 270)) near(0.5f to 0.5f, TapPoint.toSensor(0.5f, 0.5f, d, 90))
    }

    @Test fun redoTakesUndoBack() {
        for (d in listOf(0, 90, 180, 270, 360, -90)) {
            val (x, y) = TapPoint.undo(0.2f, 0.7f, d)
            near(0.2f to 0.7f, TapPoint.redo(x, y, d))
        }
    }
}
