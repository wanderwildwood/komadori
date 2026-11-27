package com.wanderwildwood.komadori

import android.content.Context
import android.view.View
import android.view.ViewGroup

/**
 * A row of buttons that carries on onto a second line instead of running off the edge.
 *
 * Review's bar was a single row in a horizontal scroller. On a phone held upright it
 * is wider than the screen, and with the scrollbar hidden the last button, Timing,
 * was simply cut off -- a scroller nobody can see is not a way to reach anything.
 * Every button keeps its natural size here; the ones that do not fit start a new line.
 */
class FlowRow(context: Context) : ViewGroup(context) {

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxW = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        val bounded = MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED
        var x = 0; var y = 0; var lineH = 0; var widest = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE) continue
            measureChildWithMargins(c, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), 0,
                heightMeasureSpec, 0)
            val lp = c.layoutParams as MarginLayoutParams
            val w = c.measuredWidth + lp.leftMargin + lp.rightMargin
            val h = c.measuredHeight + lp.topMargin + lp.bottomMargin
            if (bounded && x > 0 && x + w > maxW) { y += lineH; x = 0; lineH = 0 }
            x += w; lineH = maxOf(lineH, h); widest = maxOf(widest, x)
        }
        setMeasuredDimension(
            resolveSize(widest + paddingLeft + paddingRight, widthMeasureSpec),
            resolveSize(y + lineH + paddingTop + paddingBottom, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val maxW = r - l - paddingLeft - paddingRight
        var x = 0; var y = 0; var lineH = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE) continue
            val lp = c.layoutParams as MarginLayoutParams
            val w = c.measuredWidth + lp.leftMargin + lp.rightMargin
            val h = c.measuredHeight + lp.topMargin + lp.bottomMargin
            if (x > 0 && x + w > maxW) { y += lineH; x = 0; lineH = 0 }
            val cl = paddingLeft + x + lp.leftMargin
            val ct = paddingTop + y + lp.topMargin
            c.layout(cl, ct, cl + c.measuredWidth, ct + c.measuredHeight)
            x += w; lineH = maxOf(lineH, h)
        }
    }

    override fun checkLayoutParams(p: LayoutParams?) = p is MarginLayoutParams
    override fun generateDefaultLayoutParams() =
        MarginLayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
    override fun generateLayoutParams(attrs: android.util.AttributeSet?) =
        MarginLayoutParams(context, attrs)
    override fun generateLayoutParams(p: LayoutParams?) = MarginLayoutParams(p)
}
