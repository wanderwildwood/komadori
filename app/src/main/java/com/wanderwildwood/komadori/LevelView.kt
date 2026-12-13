package com.wanderwildwood.komadori

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * A spirit level over the picture.
 *
 * Two states, because a rig asks two different questions. Across a set, the line
 * shows the horizon and the job is to get it flat. Down onto a rostrum, the line
 * means nothing -- the camera is pointing along the axis it would roll about -- and
 * the only question is how far off straight down it is, so it becomes a bullseye.
 *
 * Drawn thin and dim until it is right, then green, so it can be left switched on
 * without competing with what is being composed.
 */
class LevelView(context: Context) : View(context) {

    private var roll = 0f
    private var tilt = 90f
    private var rostrum = false
    private var haveReading = false

    private val line = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        isAntiAlias = true
    }
    private val reference = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = Color.argb(90, 255, 255, 255)
        isAntiAlias = true
    }
    private val text = Paint().apply {
        textSize = 30f
        isAntiAlias = true
        textAlign = Paint.Align.CENTER
        earthFace(context)
        setShadowLayer(4f, 0f, 1f, Color.BLACK)
    }

    /** True once the camera is within a whisker of pointing straight down. */
    private val level: Boolean
        // abs, because the calibrated tilt is signed: it goes negative whenever the rig
        // is nearer straight down than the position it was calibrated at, and every
        // such error read as a perfect "straight down". Roll already uses abs; tilt was
        // the oversight.
        get() = if (rostrum) abs(tilt) <= Level.TOLERANCE_DEG else Level.isLevel(roll)

    fun update(attitude: Level.Attitude?, rostrumMode: Boolean) {
        haveReading = attitude != null
        if (attitude != null) {
            roll = attitude.rollDeg
            tilt = attitude.tiltFromDownDeg
        }
        rostrum = rostrumMode
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (!haveReading) return
        val cx = width / 2f
        val cy = height / 2f
        val tint = if (level) Color.rgb(120, 230, 140) else Color.argb(210, 255, 255, 255)
        line.color = tint
        text.color = tint

        if (rostrum) {
            // A bullseye: how far off straight down, as a ring that closes on centre.
            val unit = minOf(width, height) / 6f
            canvas.drawCircle(cx, cy, unit * 0.35f, reference)
            canvas.drawCircle(cx, cy, unit, reference)
            // One degree of tilt reads as a tenth of the outer ring, so the useful
            // range is the last ten degrees -- which is the range that matters.
            val r = (abs(tilt) / 10f).coerceIn(0f, 1.4f) * unit
            canvas.drawCircle(cx, cy, r.coerceAtLeast(unit * 0.06f), line)
            canvas.drawText(
                if (abs(tilt) <= Level.TOLERANCE_DEG) "straight down"
                else "%.1f° off straight down".format(abs(tilt)),
                cx, cy + unit * 1.9f, text)
            return
        }

        // A horizon: a fixed reference either side, and a line that leans with the phone.
        val half = minOf(width, height) * 0.30f
        canvas.drawLine(cx - half, cy, cx - half * 0.55f, cy, reference)
        canvas.drawLine(cx + half * 0.55f, cy, cx + half, cy, reference)

        val rad = Math.toRadians(roll.toDouble())
        val dx = (cos(rad) * half * 0.5).toFloat()
        val dy = (sin(rad) * half * 0.5).toFloat()
        canvas.drawLine(cx - dx, cy - dy, cx + dx, cy + dy, line)

        canvas.drawText(
            if (Level.isLevel(roll)) "level" else "%.1f°".format(abs(roll)),
            cx, cy - half * 0.22f, text)
    }
}
