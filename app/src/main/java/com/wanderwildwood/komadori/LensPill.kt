package com.wanderwildwood.komadori

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Every lens the phone has, side by side, the current one amber. Tapping one selects
 * it. With fewer than two lenses it is hidden entirely. Scrolls sideways when it is
 * given less room than it wants.
 */
class LensPill(ctx: Context) : HorizontalScrollView(ctx) {

    private val row = LinearLayout(ctx)
    private val segments = ArrayList<Pair<Lens, TextView>>()
    private val unit = TextView(ctx)
    private var onPick: (Lens) -> Unit = {}
    private var currentId: String? = null
    private var scale = 1f
    var maxWidthPx = Int.MAX_VALUE

    init {
        isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        row.gravity = Gravity.CENTER_VERTICAL
        addView(row)
        background = GradientDrawable().apply {
            setColor(Color.argb(150, 20, 20, 20))
            setStroke(ctx.dpPx(1f), Color.argb(170, 255, 255, 255))
            cornerRadius = ctx.dpPx(16f).toFloat()
        }
        visibility = View.GONE
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val size = MeasureSpec.getSize(widthSpec)
        val cap = if (MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED) maxWidthPx
                  else min(size, maxWidthPx)
        super.onMeasure(MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST), heightSpec)
    }

    private fun min(a: Int, b: Int) = if (a < b) a else b

    fun setLenses(lenses: List<Lens>, pick: (Lens) -> Unit) {
        onPick = pick
        row.removeAllViews()
        segments.clear()
        for (l in lenses) {
            val t = TextView(context).apply {
                text = "${l.equivMm}"
                gravity = Gravity.CENTER
                setOnClickListener { onPick(l) }
            }
            segments.add(l to t)
            row.addView(t)
        }
        unit.text = context.getString(R.string.bar_mm)
        unit.setTextColor(Color.argb(200, 255, 255, 255))
        row.addView(unit)
        visibility = if (lenses.size >= 2) View.VISIBLE else View.GONE
        applyScale(scale)
        paint()
    }

    fun setCurrent(id: String) {
        if (currentId == id) return
        currentId = id
        paint()
        // Bring a lens that is off the edge into view.
        segments.firstOrNull { it.first.id == id }?.second?.let { t -> post { requestChildRectangleOnScreen(t) } }
    }

    private fun requestChildRectangleOnScreen(t: View) {
        val r = android.graphics.Rect(0, 0, t.width, t.height)
        offsetDescendantRectToMyCoords(t, r)
        smoothScrollTo(maxOf(0, r.centerX() - width / 2), 0)
    }

    private fun paint() {
        for ((l, t) in segments) {
            val on = l.id == currentId
            t.setTextColor(if (on) Color.BLACK else Color.WHITE)
            t.background = if (on) GradientDrawable().apply {
                setColor(AMBER); cornerRadius = context.dpPx(14f * scale).toFloat()
            } else null
        }
    }

    fun applyScale(f: Float) {
        scale = f
        val c = context
        for ((_, t) in segments) {
            t.textSize = 14f * f
            t.setPadding(c.dpPx(11f * f), 0, c.dpPx(11f * f), 0)
            t.layoutParams = LinearLayout.LayoutParams(-2, c.dpPx(28f * f)).apply {
                leftMargin = c.dpPx(2f); rightMargin = c.dpPx(2f)
            }
        }
        unit.textSize = 12f * f
        unit.setPadding(c.dpPx(4f * f), 0, c.dpPx(10f * f), 0)
        unit.layoutParams = LinearLayout.LayoutParams(-2, c.dpPx(28f * f))
        unit.gravity = Gravity.CENTER
        setPadding(c.dpPx(2f), c.dpPx(2f), c.dpPx(2f), c.dpPx(2f))
        paint()
    }
}

/** The lens pill with the Lock chip beside it. */
class LensRow(ctx: Context, val lock: TextView) : LinearLayout(ctx) {
    val pill = LensPill(ctx)

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(pill, LayoutParams(-2, -2))
        lock.isAllCaps = false
        lock.minHeight = 0; lock.minimumHeight = 0; lock.minWidth = 0; lock.minimumWidth = 0
        lock.maxLines = 1
        addView(lock)
    }

    /** Size for scale [f]; the pill gets whatever width is left of [rowWidthPx]. */
    fun fit(f: Float, rowWidthPx: Int) {
        val c = context
        pill.applyScale(f)
        lock.textSize = 13f * f
        lock.setPadding(c.dpPx(12f * f), 0, c.dpPx(12f * f), 0)
        lock.layoutParams = LayoutParams(-2, c.dpPx(32f * f)).apply { leftMargin = c.dpPx(8f) }
        // Room for the chip at its widest ("Lock · on"), the rest is the pill's.
        pill.maxWidthPx = maxOf(c.dpPx(90f), rowWidthPx - c.dpPx(100f * f))
        pill.requestLayout()
    }
}
