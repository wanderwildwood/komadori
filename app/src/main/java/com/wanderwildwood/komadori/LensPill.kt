package com.wanderwildwood.komadori

import android.animation.ValueAnimator
import android.content.Context
import android.transition.ChangeBounds
import android.transition.Fade
import android.transition.TransitionManager
import android.transition.TransitionSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * What the lens pill shows, as plain values so it can be tested off-device.
 *
 * Free, it is a selector: every lens side by side, the chosen one lit, the unit after
 * them. Held -- while the exposure lock is on, which pins one sensor's exposure and
 * focus and so cannot follow a change of lens -- it closes in on the chosen lens and
 * says only that: "23mm", plain words on the pill's own surface, nothing lit and
 * nothing beside it to pick. A selector that cannot select would be a promise the
 * lock does not keep.
 */
object LensPillState {

    /** One lens as the pill needs it: its id and its 35mm-equivalent focal length. */
    data class Item(val id: String, val mm: Int)

    /** One piece of the pill: its words, whether it is lit as the choice, whether a tap picks it. */
    data class Segment(val id: String, val text: String, val chosen: Boolean, val selectable: Boolean)

    data class Shown(
        /** A phone with one lens has no pill at all. */
        val visible: Boolean,
        /** Closed in on the chosen lens: one plain label, not a selector. */
        val collapsed: Boolean,
        val segments: List<Segment>,
        /** The unit after the numbers; the collapsed label carries its own. */
        val unitShown: Boolean,
    )

    fun of(lenses: List<Item>, currentId: String?, held: Boolean, unit: String): Shown {
        if (lenses.size < 2) return Shown(visible = false, collapsed = false, segments = emptyList(), unitShown = false)
        val current = lenses.firstOrNull { it.id == currentId }
        // Nothing chosen yet (the camera still opening) leaves nothing to close in on.
        if (held && current != null) {
            return Shown(visible = true, collapsed = true, unitShown = false,
                segments = listOf(Segment(current.id, "${current.mm}$unit", chosen = false, selectable = false)))
        }
        return Shown(visible = true, collapsed = false, unitShown = true,
            segments = lenses.map { Segment(it.id, "${it.mm}", chosen = it.id == currentId, selectable = true) })
    }
}

/**
 * Every lens the phone has, side by side, the current one in moss. Tapping one selects
 * it. With fewer than two lenses it is hidden entirely. Scrolls sideways when it is
 * given less room than it wants.
 *
 * While the lens is held ([setHeld], the exposure lock) it closes in on the chosen lens
 * and is a plain label; let go, it opens out into the selector again ([LensPillState]).
 */
class LensPill(ctx: Context) : HorizontalScrollView(ctx) {

    private val row = LinearLayout(ctx)
    private val segments = ArrayList<Pair<Lens, TextView>>()
    private val unit = TextView(ctx)
    private var onPick: (Lens) -> Unit = {}
    private var onHeldTap: () -> Unit = {}
    private var currentId: String? = null
    private var held = false
    private var shown = LensPillState.of(emptyList(), null, false, "")
    private var scale = 1f
    var maxWidthPx = Int.MAX_VALUE

    /** Whether the lens is held, as [setHeld] last said. */
    val isHeld: Boolean get() = held

    /** Whether it is closed in on the chosen lens, as a plain label. */
    val isCollapsed: Boolean get() = shown.collapsed

    /** The words it shows now, left to right; the unit after the numbers is not one of them. */
    fun shownTexts(): List<String> = shown.segments.map { it.text }

    /** How many of its pieces a tap would pick a lens with: every one as a selector, none as a label. */
    fun selectableCount(): Int = shown.segments.count { it.selectable }

    /** The pieces standing in the pill now, left to right (the self-test taps and reads them). */
    fun pieces(): List<TextView> = segments.map { it.second }.filter { it.visibility == View.VISIBLE }

    init {
        isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        row.gravity = Gravity.CENTER_VERTICAL
        addView(row)
        background = EarthViews.surface(ctx)
        visibility = View.GONE
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val size = MeasureSpec.getSize(widthSpec)
        val cap = if (MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED) maxWidthPx
                  else min(size, maxWidthPx)
        super.onMeasure(MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST), heightSpec)
    }

    private fun min(a: Int, b: Int) = if (a < b) a else b

    /**
     * The lenses to offer. [pick] is a tap on one while the pill is a selector;
     * [heldTap] is a tap on the label it becomes while the lens is held.
     */
    fun setLenses(lenses: List<Lens>, heldTap: () -> Unit = {}, pick: (Lens) -> Unit) {
        onPick = pick
        onHeldTap = heldTap
        row.removeAllViews()
        segments.clear()
        for (l in lenses) {
            val t = TextView(context).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                setOnClickListener { if (shown.collapsed) onHeldTap() else onPick(l) }
            }
            segments.add(l to t)
            row.addView(t)
        }
        unit.text = context.getString(R.string.bar_mm)
        unit.quiet()
        row.addView(unit)
        applyScale(scale)
    }

    fun setCurrent(id: String) {
        if (currentId == id) return
        currentId = id
        render()
        bringCurrentIntoView()
    }

    /**
     * Hold the lens (the exposure lock went on) or let it go. The change is a brief,
     * quiet one: the pill closes in on the chosen lens or opens out from it in about
     * [ANIM_MS], and at once where the system's animations are off or the pill is not
     * on screen to be watched.
     */
    fun setHeld(on: Boolean) {
        if (held == on) return
        held = on
        val before = shown.collapsed
        val next = LensPillState.of(items(), currentId, held, unit.text.toString())
        if (next.collapsed != before) animateNextLayout()
        render()
        if (!shown.collapsed) bringCurrentIntoView()
    }

    private fun items() = segments.map { LensPillState.Item(it.first.id, it.first.equivMm) }

    /** Let the row this pill stands in (Lock and the rate line beside it) move with the change. */
    private fun animateNextLayout() {
        val root = parent as? ViewGroup ?: return
        if (!isLaidOut || !isShown || !ValueAnimator.areAnimatorsEnabled()) return
        TransitionManager.beginDelayedTransition(root, TransitionSet().apply {
            ordering = TransitionSet.ORDERING_TOGETHER
            addTransition(ChangeBounds())
            addTransition(Fade())
            duration = ANIM_MS
        })
    }

    /** Bring a lens that is off the edge into view. */
    private fun bringCurrentIntoView() {
        segments.firstOrNull { it.first.id == currentId }?.second?.let { t -> post { requestChildRectangleOnScreen(t) } }
    }

    private fun requestChildRectangleOnScreen(t: View) {
        if (t.visibility != View.VISIBLE) return
        val r = android.graphics.Rect(0, 0, t.width, t.height)
        offsetDescendantRectToMyCoords(t, r)
        smoothScrollTo(maxOf(0, r.centerX() - width / 2), 0)
    }

    /** Dress the pieces for what [LensPillState] says is shown. */
    private fun render() {
        shown = LensPillState.of(items(), currentId, held, unit.text.toString())
        val c = context
        val byId = shown.segments.associateBy { it.id }
        for ((l, t) in segments) {
            val seg = byId[l.id]
            t.visibility = if (seg == null) View.GONE else View.VISIBLE
            if (seg == null) continue
            t.text = seg.text
            // The chosen segment of the selector is lit; the held label is plain words on
            // the pill's own surface, a little wider at the sides since it stands alone.
            t.setTextColor(EarthViews.ink(if (seg.chosen) EarthViews.Look.ON else EarthViews.Look.PLAIN))
            t.background = if (seg.chosen) EarthViews.surface(c, Earth.MOSS, Earth.MOSS, radiusDp = 6f * scale) else null
            t.isSelected = seg.chosen
            val side = c.dpPx((if (shown.collapsed) 13f else 11f) * scale)
            t.setPadding(side, 0, side, 0)
        }
        unit.visibility = if (shown.unitShown) View.VISIBLE else View.GONE
        visibility = if (shown.visible) View.VISIBLE else View.GONE
    }

    fun applyScale(f: Float) {
        scale = f
        val c = context
        for ((_, t) in segments) {
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f * f)
            t.layoutParams = LinearLayout.LayoutParams(-2, c.dpPx(34f * f)).apply {
                leftMargin = c.dpPx(2f); rightMargin = c.dpPx(2f)
            }
        }
        unit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f * f)
        unit.setPadding(c.dpPx(4f * f), 0, c.dpPx(10f * f), 0)
        unit.layoutParams = LinearLayout.LayoutParams(-2, c.dpPx(34f * f))
        unit.gravity = Gravity.CENTER
        setPadding(c.dpPx(2f), c.dpPx(2f), c.dpPx(2f), c.dpPx(2f))
        render()
    }

    companion object {
        /** How long the pill takes to close in on the chosen lens, or to open out again. */
        const val ANIM_MS = 150L
    }
}

/**
 * The top of the shown controls: the lens pill, Lock, and a quiet line with the film's rate
 * and length. Hidden with the rest of the controls. (Onion is its own control under this
 * row, at the head of its slider.)
 */
class LensRow(ctx: Context, val lock: TextView) : LinearLayout(ctx) {
    val pill = LensPill(ctx)

    /** "12 fps · 2.0 s": quiet words, not a control. */
    val info = TextView(ctx).apply {
        quiet()
        // On the status line's own surface: bare, it was lost over a bright picture.
        background = EarthViews.surface(ctx, radiusDp = 6f)
        setPadding(ctx.dpPx(8f), ctx.dpPx(4f), ctx.dpPx(8f), ctx.dpPx(4f))
        maxLines = 1
        gravity = Gravity.CENTER_VERTICAL
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(pill, LayoutParams(-2, -2))
        lock.isAllCaps = false
        lock.minHeight = 0; lock.minimumHeight = 0; lock.minWidth = 0; lock.minimumWidth = 0
        lock.maxLines = 1
        lock.gravity = Gravity.CENTER
        addView(lock)
        addView(info)
    }

    /** Size for scale [f]; the pill gets whatever width is left of [rowWidthPx]. */
    fun fit(f: Float, rowWidthPx: Int) {
        val c = context
        pill.applyScale(f)
        lock.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f * f)
        lock.setPadding(c.dpPx(10f * f), 0, c.dpPx(10f * f), 0)
        IconLabel.put(lock, Icons.LOCK, sizeDp = 15f * f, gapDp = 5f * f)
        lock.layoutParams = LayoutParams(-2, c.dpPx(ViewfinderLayout.LENS_H * f)).apply {
            // Hard against the row's left edge on a phone with one lens, where no pill stands before it.
            leftMargin = if (pill.visibility == View.VISIBLE) c.dpPx(8f) else 0
        }
        info.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f * f)
        info.layoutParams = LayoutParams(-2, -2).apply { leftMargin = c.dpPx(8f) }
        // Room for Lock at its widest ("Lock · on") and the rate line; the rest is the pill's.
        pill.maxWidthPx = maxOf(c.dpPx(90f), rowWidthPx - c.dpPx(206f * f + 14f))
        pill.requestLayout()
    }
}
