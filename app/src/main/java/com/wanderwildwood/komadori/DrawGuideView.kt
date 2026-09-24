package com.wanderwildwood.komadori

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.View
import java.io.File

/**
 * Marks drawn over the preview: where a foot lands, the arc a head should follow,
 * the spot a prop must return to.
 *
 * Dragonframe's animation guides, and the tool that most separates stop-motion from
 * photography. An animator moving a puppet two millimetres at a time is working to a
 * path they can otherwise only hold in their head, and a drawn arc turns "does this
 * look even?" into something checkable against the frame in front of them.
 *
 * Stored in the project's own coordinates (0..1 of the frame) rather than screen
 * pixels, so a mark stays on the puppet when the phone is turned or the preview is
 * resized.
 */
class DrawGuideView(context: Context) : View(context) {

    private val strokes = mutableListOf<MutableList<Pair<Float, Float>>>()
    private var current: MutableList<Pair<Float, Float>>? = null

    /** The rectangle the picture occupies, so marks track the frame and not the screen. */
    private var frame = android.graphics.RectF()

    var drawing: Boolean = false
        set(v) { field = v; invalidate() }

    /**
     * Called when a stroke finishes.
     *
     * Marks are saved per stroke, not when drawing mode is switched off: an animator
     * marks a position and immediately goes back to the puppet, and a mode they
     * forget to exit would otherwise lose the work.
     */
    var onStrokeFinished: (() -> Unit)? = null

    fun setFrame(r: android.graphics.RectF) {
        frame.set(r); invalidate()
    }

    private val ink = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.argb(220, 120, 220, 255)
        isAntiAlias = true
    }

    /**
     * Laid under the marks, wider and dark. A pink line vanishes on a green screen
     * and a dark one vanishes on a dark set; a halo survives both, which matters more
     * for these than for the framing guides because these are the animator's own
     * notes about where a puppet has to be.
     */
    private val halo = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 7f
        color = Color.argb(110, 0, 0, 0)
        isAntiAlias = true
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val haloDot = Paint().apply {
        style = Paint.Style.FILL
        color = Color.argb(110, 0, 0, 0)
        isAntiAlias = true
    }

    /**
     * Increments along a drawn arc: one tick per frame of the move.
     *
     * A path says where a puppet travels; it does not say how far it goes each frame,
     * which is the part actually being executed at the rig. [incrementCurrent] is
     * lit as the shoot advances, so the animator is aiming at one mark rather than
     * counting along a line.
     */
    var incrementCount = 0
        set(v) { field = v; invalidate() }
    var incrementEase = Pull.Ease.LINEAR
        set(v) { field = v; invalidate() }
    /** Is there anything for increments to sit on? A tap is a mark, not a path. */
    fun hasArc(): Boolean = strokes.any { it.size > 1 }

    var incrementCurrent = -1
        set(v) { if (field != v) { field = v; invalidate() } }

    private val tick = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = Color.argb(200, 255, 255, 255)
        isAntiAlias = true
    }
    private val tickNow = Paint().apply {
        style = Paint.Style.FILL
        color = Color.argb(255, 120, 230, 140)
        isAntiAlias = true
    }

    private val dot = Paint().apply {
        style = Paint.Style.FILL
        color = Color.argb(220, 255, 120, 160)
        isAntiAlias = true
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!drawing) return false
        // Marks are kept as a fraction of the frame so they survive rotation and a
        // change of aspect. Before the preview has been laid out there is no frame to
        // take a fraction of, and coercing the divisor to 1 quietly recorded the
        // stroke in raw screen pixels instead -- drawn far outside the picture the
        // moment a real frame appeared.
        if (frame.width() <= 0f || frame.height() <= 0f) return false
        val x = (e.x - frame.left) / frame.width()
        val y = (e.y - frame.top) / frame.height()
        when (e.action) {
            MotionEvent.ACTION_DOWN -> {
                current = mutableListOf(x to y)
                strokes.add(current!!)
            }
            MotionEvent.ACTION_MOVE -> current?.add(x to y)
            // A cancelled stream ends the stroke just as surely as lifting a finger:
            // its points are already in the list. Treating only ACTION_UP as the end
            // left the stroke drawn on screen but never written out, so it was there
            // all session and gone at the next launch.
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (current != null) { current = null; onStrokeFinished?.invoke() }
            }
        }
        invalidate()
        return true
    }

    override fun onDraw(canvas: Canvas) {
        if (strokes.isEmpty()) return
        for (stroke in strokes) {
            if (stroke.size == 1) {
                // A single tap is a position mark, not a line — the commonest use.
                val (x, y) = stroke[0]
                val px = frame.left + x * frame.width()
                val py = frame.top + y * frame.height()
                canvas.drawCircle(px, py, 10f, haloDot)
                canvas.drawCircle(px, py, 7f, dot)
                continue
            }
            val path = Path()
            stroke.forEachIndexed { i, (x, y) ->
                val px = frame.left + x * frame.width()
                val py = frame.top + y * frame.height()
                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            canvas.drawPath(path, halo)
            canvas.drawPath(path, ink)

            if (incrementCount > 1) {
                // Placed by arc length, so they stay even however unevenly the line
                // was drawn -- a finger slows down in corners and the ticks must not.
                val pts = stroke.map { (x, y) ->
                    (frame.left + x * frame.width()) to (frame.top + y * frame.height())
                }
                val marks = Increments.ticks(pts, incrementCount, incrementEase)
                marks.forEachIndexed { i, (mx, my) ->
                    if (i == incrementCurrent) {
                        canvas.drawCircle(mx, my, 9f, haloDot)
                        canvas.drawCircle(mx, my, 6f, tickNow)
                    } else {
                        canvas.drawCircle(mx, my, 5.5f, haloDot)
                        canvas.drawCircle(mx, my, 4f, tick)
                    }
                }
            }
        }
    }

    fun clear() { strokes.clear(); current = null; invalidate() }

    fun undoStroke() {
        if (strokes.isNotEmpty()) strokes.removeAt(strokes.lastIndex)
        invalidate()
    }

    fun isEmpty() = strokes.isEmpty()

    /** One stroke per line, points as normalised x,y pairs. */
    fun save(f: File) = runCatching {
        f.writeText(strokes.joinToString("\n") { st ->
            st.joinToString(" ") { (x, y) -> "%.4f,%.4f".format(java.util.Locale.US, x, y) }
        })
    }

    fun load(f: File) {
        strokes.clear()
        if (!f.exists()) { invalidate(); return }
        runCatching {
            for (line in f.readLines()) {
                val pts = line.trim().split(" ").mapNotNull { p ->
                    val (a, b) = p.split(",").let { it.getOrNull(0) to it.getOrNull(1) }
                    val x = a?.toFloatOrNull(); val y = b?.toFloatOrNull()
                    if (x != null && y != null) x to y else null
                }
                if (pts.isNotEmpty()) strokes.add(pts.toMutableList())
            }
        }
        invalidate()
    }
}
