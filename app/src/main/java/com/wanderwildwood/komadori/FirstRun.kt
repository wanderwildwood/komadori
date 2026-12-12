package com.wanderwildwood.komadori

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Two pieces of help on the viewfinder, neither of which may get in the way of the
 * shutter or tap-to-focus (nothing here except Got it takes touches):
 *
 *  - D2, a card over an empty film that says what to do, gone for good once frame 1
 *    lands. It waits while D1 is showing.
 *  - D1, three amber callouts on the very first launch, dismissed with Got it.
 *
 * [firstLaunch] is decided by the caller from one stored flag; [markSeen] stores it.
 */
class FirstRun(
    private val ctx: Context,
    private val host: FrameLayout,
    firstLaunch: Boolean,
    private val markSeen: () -> Unit,
) {
    private var d1Showing = firstLaunch
    private var frames = 0

    private val card = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(ctx.dpPx(14f), ctx.dpPx(10f), ctx.dpPx(14f), ctx.dpPx(10f))
        background = GradientDrawable().apply {
            setColor(Color.argb(190, 0, 0, 0)); cornerRadius = ctx.dpPx(10f).toFloat()
            setStroke(ctx.dpPx(1f), Color.argb(120, 255, 200, 80))
        }
        fun line(res: Int, amber: Boolean = false, size: Float = 14f) = addView(TextView(ctx).apply {
            text = ctx.getString(res)
            textSize = size
            setTextColor(if (amber) AMBER else Color.WHITE)
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = ctx.dpPx(4f) })
        line(R.string.empty_title, amber = true, size = 15f)
        line(R.string.empty_1)
        line(R.string.empty_2)
        line(R.string.empty_3)
        line(R.string.empty_foot, size = 12f)
        visibility = View.GONE
    }

    private val panel = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val overlay = FrameLayout(ctx).apply { visibility = View.GONE }
    private val badges = List(3) { i ->
        TextView(ctx).apply {
            text = "${i + 1}"; gravity = Gravity.CENTER; textSize = 13f
            setTextColor(Color.BLACK)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(AMBER) }
        }
    }

    init {
        host.addView(card, FrameLayout.LayoutParams(ctx.dpPx(300f), -2, Gravity.TOP or Gravity.START))
        for (res in listOf(R.string.first_1, R.string.first_2, R.string.first_3)) {
            panel.addView(TextView(ctx).apply {
                text = ctx.getString(res); textSize = 14f
                setTextColor(Color.BLACK)
                setPadding(ctx.dpPx(10f), ctx.dpPx(6f), ctx.dpPx(10f), ctx.dpPx(6f))
                background = GradientDrawable().apply { setColor(AMBER); cornerRadius = ctx.dpPx(8f).toFloat() }
            }, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = ctx.dpPx(6f) })
        }
        panel.addView(Button(ctx).apply {
            isAllCaps = false
            text = ctx.getString(R.string.first_got_it)
            setOnClickListener { dismiss() }
        }, LinearLayout.LayoutParams(-2, ctx.dpPx(40f)))
        overlay.addView(panel, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        for (b in badges) overlay.addView(b, FrameLayout.LayoutParams(ctx.dpPx(22f), ctx.dpPx(22f), Gravity.TOP or Gravity.START))
        host.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        overlay.visibility = if (d1Showing) View.VISIBLE else View.GONE
    }

    /** Called whenever the frame count may have changed. */
    fun sync(frameCount: Int) {
        frames = frameCount
        if (frameCount > 0 && d1Showing) dismiss()
        card.visibility = if (frameCount == 0 && !d1Showing && !inReview) View.VISIBLE else View.GONE
    }

    private fun dismiss() {
        d1Showing = false
        overlay.visibility = View.GONE
        markSeen()
        sync(frames)
    }

    private var inReview = false

    /** Review covers the picture; neither piece of help belongs over it. */
    fun hideForReview(on: Boolean) {
        inReview = on
        overlay.visibility = if (d1Showing && !on) View.VISIBLE else View.GONE
        sync(frames)
    }

    /**
     * Put the callouts where [lay] (ViewfinderLayout, dp) says: clear of the onion
     * column, the lens row and the status line. Targets are shutter, thumbnail, Settings.
     */
    fun place(lay: ViewfinderLayout.Result, shutter: View, thumb: View, settings: View) {
        val hostH = host.height / ctx.resources.displayMetrics.density
        val lp = panel.layoutParams as FrameLayout.LayoutParams
        lp.gravity = Gravity.TOP or Gravity.START
        lp.width = ctx.dpPx(lay.d1.r - lay.d1.l)
        lp.leftMargin = ctx.dpPx(lay.d1.l)
        // Anchored by its bottom edge in portrait so a short block still ends above
        // the status line; centred in landscape.
        if (lay.landscape) {
            lp.gravity = Gravity.TOP or Gravity.START
            lp.topMargin = ctx.dpPx(lay.d1.t)
        } else {
            lp.gravity = Gravity.BOTTOM or Gravity.START
            lp.topMargin = 0
            lp.bottomMargin = ctx.dpPx(hostH - lay.d1.b)
        }
        panel.layoutParams = lp
        val cl = card.layoutParams as FrameLayout.LayoutParams
        cl.gravity = Gravity.TOP or Gravity.START
        cl.width = ctx.dpPx(lay.d2.r - lay.d2.l)
        cl.leftMargin = ctx.dpPx(lay.d2.l); cl.topMargin = ctx.dpPx(lay.d2.t)
        card.layoutParams = cl
        val h = IntArray(2); host.getLocationInWindow(h)
        listOf(shutter, thumb, settings).forEachIndexed { i, v ->
            val p = IntArray(2); v.getLocationInWindow(p)
            val blp = badges[i].layoutParams as FrameLayout.LayoutParams
            val l = p[0] - h[0] + v.width - ctx.dpPx(16f)
            val t = p[1] - h[1] - ctx.dpPx(4f)
            if (blp.leftMargin != l || blp.topMargin != t) {
                blp.leftMargin = l; blp.topMargin = t; badges[i].layoutParams = blp
            }
        }
    }
}
