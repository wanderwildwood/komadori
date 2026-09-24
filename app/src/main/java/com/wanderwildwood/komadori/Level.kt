package com.wanderwildwood.komadori

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * How the phone is sitting, from the gravity vector.
 *
 * Two numbers, because a rig asks two different questions. Shooting across a set,
 * what matters is whether the horizon is straight -- the roll. Shooting down onto a
 * rostrum, roll is meaningless (the camera is pointing along the axis it would roll
 * about) and the only question is whether it is truly straight down.
 *
 * Android's convention: at rest the vector points *away* from the earth, so a phone
 * flat on its back reads (0, 0, +g). A rostrum shot puts the camera -- which looks
 * out of the back, along -z -- pointing at the floor, which is exactly that position.
 *
 * Everything here is arithmetic on three floats, so it can be tested off the device.
 */
object Level {

    data class Attitude(
        /** Horizon tilt in the frame, degrees, 0 when level. */
        val rollDeg: Float,
        /** How far the camera is off pointing straight down, degrees. 0 is a rostrum. */
        val tiltFromDownDeg: Float,
    )

    /**
     * Smooth a noisy gravity reading.
     *
     * A raw accelerometer trace jitters by a degree or so constantly, and a readout
     * that flickers is one nobody trusts. [alpha] is how much of the new sample to
     * take: smaller is smoother and slower.
     */
    fun lowPass(prev: FloatArray?, sample: FloatArray, alpha: Float): FloatArray {
        if (prev == null || prev.size != sample.size) return sample.copyOf()
        val a = alpha.coerceIn(0f, 1f)
        return FloatArray(sample.size) { prev[it] + a * (sample[it] - prev[it]) }
    }

    /** Fold an angle into (-180, 180], so 359 reads as -1 rather than nearly a turn. */
    fun normalise(deg: Float): Float {
        var d = deg % 360f
        if (d > 180f) d -= 360f
        if (d <= -180f) d += 360f
        return d
    }

    /**
     * Subtract a calibration.
     *
     * The point of calibrating is that the rig itself is usually not level, and the
     * animator does not care -- what they want is "the same as when I set it up".
     * It also makes any constant error in the convention above harmless, because it
     * cancels.
     */
    fun applyOffset(value: Float, offset: Float): Float = normalise(value - offset)

    /**
     * @param displayRotationDeg how far the screen is turned from its natural
     *        orientation, so roll reads 0 when level for the way the phone is held
     */
    fun from(gx: Float, gy: Float, gz: Float, displayRotationDeg: Int): Attitude? {
        val mag = sqrt(gx * gx + gy * gy + gz * gz)
        // In free fall, or being shaken hard, there is no down to report.
        if (mag < 1f) return null

        val nz = gz / mag

        // The angle between the camera axis and straight down. acos of the vertical
        // component alone, which is why this stays honest at any roll.
        val tilt = Math.toDegrees(acos(nz.coerceIn(-1f, 1f).toDouble())).toFloat()

        // Roll is the direction gravity leans in the plane of the screen. Near a
        // rostrum that projection vanishes and the answer is meaningless -- report 0
        // rather than a number that will spin with the noise.
        val planar = sqrt(gx * gx + gy * gy) / mag
        val roll = if (planar < 0.10f) 0f
        else normalise(Math.toDegrees(atan2(gx.toDouble(), gy.toDouble())).toFloat() - displayRotationDeg)

        return Attitude(roll, tilt)
    }

    /** Within this many degrees counts as level, and is worth saying so. */
    const val TOLERANCE_DEG = 0.5f

    fun isLevel(v: Float) = abs(v) <= TOLERANCE_DEG
}
