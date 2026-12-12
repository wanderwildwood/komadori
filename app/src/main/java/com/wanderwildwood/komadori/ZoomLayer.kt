package com.wanderwildwood.komadori

import android.content.Context
import android.graphics.Matrix
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.widget.FrameLayout

/**
 * One container for every layer that is anchored to the picture (preview, onion
 * skin, reference still, guides, marks, quick play, Compare). It is scaled and
 * translated as a whole by [Zoom], so nothing drawn over the picture can disagree
 * with it. Controls live outside it and never zoom.
 *
 * Touches reaching a child arrive in the container's own, unzoomed coordinates,
 * which are picture coordinates: the same ones tap-to-focus and the marks already
 * use. Gestures are read in view coordinates instead (see [ZoomGestures]) because
 * the picture moves under the finger while it pans.
 */
class ZoomLayer(context: Context) : FrameLayout(context) {

    var state: ZoomState = Zoom.IDENTITY
        private set

    /** Called whenever the zoom changes, for the chip. */
    var onChanged: ((ZoomState) -> Unit)? = null

    init {
        // Scale and translate about the top-left, the origin Zoom's arithmetic uses.
        pivotX = 0f; pivotY = 0f
        clipChildren = false
    }

    fun set(next: ZoomState) {
        val s = Zoom.clamp(next, width.toFloat(), height.toFloat())
        if (s == state) return
        state = s
        scaleX = s.scale; scaleY = s.scale
        translationX = s.tx; translationY = s.ty
        onChanged?.invoke(s)
    }

    fun reset() = set(Zoom.IDENTITY)

    /** A rotation or a resize changes what "the same place" means: back to rest. */
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (oldw != 0 || oldh != 0) reset()
    }

    /** A touch in this container's coordinates, as it falls on the screen. */
    fun toView(m: Matrix) {
        m.setScale(state.scale, state.scale)
        m.postTranslate(state.tx, state.ty)
    }
}

/**
 * Pinch, drag-to-pan and the existing tap / long press, for one [ZoomLayer].
 *
 * Every event is first copied into view coordinates, so the detectors never see the
 * picture sliding under the finger (which would feed back into the pan).
 */
class ZoomGestures(
    context: Context,
    private val layer: ZoomLayer,
    /** A tap, in picture coordinates. */
    private val onTap: (Float, Float) -> Unit,
    /** A long press, in picture coordinates. */
    private val onLongPress: (Float, Float) -> Unit,
) {
    private val m = Matrix()
    private var lastFocusX = 0f
    private var lastFocusY = 0f

    private val scaler = ScaleGestureDetector(context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(d: ScaleGestureDetector): Boolean {
                lastFocusX = d.focusX; lastFocusY = d.focusY
                return true
            }
            override fun onScale(d: ScaleGestureDetector): Boolean {
                val w = layer.width.toFloat(); val h = layer.height.toFloat()
                var s = Zoom.pinch(layer.state, d.scaleFactor, d.focusX, d.focusY, w, h)
                // Two fingers moving together drag the picture as well.
                s = Zoom.pan(s, d.focusX - lastFocusX, d.focusY - lastFocusY, w, h)
                lastFocusX = d.focusX; lastFocusY = d.focusY
                layer.set(s)
                return true
            }
        }).apply { isQuickScaleEnabled = false }

    private val taps = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            val (px, py) = Zoom.viewToPicture(layer.state, e.x, e.y)
            onTap(px, py); return true
        }
        override fun onLongPress(e: MotionEvent) {
            val (px, py) = Zoom.viewToPicture(layer.state, e.x, e.y)
            onLongPress(px, py)
        }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (scaler.isInProgress || !layer.state.zoomed) return false
            layer.set(Zoom.pan(layer.state, -dx, -dy, layer.width.toFloat(), layer.height.toFloat()))
            return true
        }
    })

    /** Feed a touch received by a child of the layer. Always consumes it. */
    fun onTouch(e: MotionEvent): Boolean {
        layer.toView(m)
        val ev = MotionEvent.obtain(e)
        ev.transform(m)
        scaler.onTouchEvent(ev)
        // The tap detector also sees the second finger going down, which is what
        // cancels a pending long press: a pinch must not lock focus.
        taps.onTouchEvent(ev)
        ev.recycle()
        return true
    }
}
