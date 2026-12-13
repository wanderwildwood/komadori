package com.wanderwildwood.komadori

import android.content.Context
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableWrapper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.TextView
import java.lang.ref.WeakReference

/**
 * An icon and its word, as one control in the Earth look.
 *
 * The word is always there: as the button's text, or, for the few icons that stand alone,
 * as its description. The icon rides on the label itself (a TextView's own drawable), so:
 *
 *  - the text stays exactly the word -- whatever reads or rewrites a button's text
 *    (a toggle's "Lock · on", the harness, a screen reader) sees no difference;
 *  - the icon is drawn in the words' colour of the moment, so [dress] and [quiet] colour
 *    both at once and an icon can never be left light on moss;
 *  - the two are centred as one group, also in a button wider than they are (a plain
 *    TextView pins its drawable to the edge and centres only the words).
 *
 * [put] adds an icon to a label that already exists; [beside], [over] and [only] build new
 * ones.
 */
internal object IconLabel {

    /** Where the icon stands: before the word on its line, or above it. */
    enum class Place { BESIDE, OVER }

    /**
     * Put [icon] on [t], [place]d by its words, [sizeDp] square with [gapDp] between the
     * two; null takes it off again. The label keeps its text, its look and its listener.
     * Give it equal padding on both sides, or the group sits off centre by the difference.
     */
    fun put(t: TextView, icon: Icons?, place: Place = Place.BESIDE, sizeDp: Float = 18f, gapDp: Float = 6f) {
        if (icon == null) { t.setCompoundDrawablesRelative(null, null, null, null); return }
        val ctx = t.context
        val size = ctx.dpPx(sizeDp)
        val d = Grouped(icon, ctx.getDrawable(icon.res)!!.mutate(), t, place).apply { setBounds(0, 0, size, size) }
        t.compoundDrawablePadding = ctx.dpPx(gapDp)
        set(t, d)
    }

    /**
     * Change the icon [t] carries to [icon], where and as large as the one it has (Play
     * becoming Stop). A label with no icon yet gets it beside its words.
     */
    fun swap(t: TextView, icon: Icons) {
        val now = t.compoundDrawablesRelative.filterIsInstance<Grouped>().firstOrNull()
        if (now == null) { put(t, icon); return }
        if (now.icon == icon) return
        set(t, Grouped(icon, t.context.getDrawable(icon.res)!!.mutate(), t, now.place).apply { bounds = now.bounds })
    }

    /** The icon [t] carries, if any. */
    fun of(t: TextView): Icons? = t.compoundDrawablesRelative.filterIsInstance<Grouped>().firstOrNull()?.icon

    private fun set(t: TextView, d: Grouped) {
        if (d.place == Place.BESIDE) t.setCompoundDrawablesRelative(d, null, null, null)
        else t.setCompoundDrawablesRelative(null, d, null, null)
    }

    /** A button with [icon] before [label]: the usual one. */
    fun beside(
        ctx: Context, icon: Icons, label: CharSequence,
        look: EarthViews.Look = EarthViews.Look.PLAIN, onClick: (() -> Unit)? = null,
    ): TextView = base(ctx, label, label, look, onClick).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        minHeight = ctx.dpPx(40f)
        setPadding(ctx.dpPx(12f), 0, ctx.dpPx(12f), 0)
        put(this, icon, Place.BESIDE)
    }

    /** A button with [icon] above [label]: for a row of several, where each is narrow. */
    fun over(
        ctx: Context, icon: Icons, label: CharSequence,
        look: EarthViews.Look = EarthViews.Look.PLAIN, onClick: (() -> Unit)? = null,
    ): TextView = base(ctx, label, label, look, onClick).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        minHeight = ctx.dpPx(52f)
        minWidth = ctx.dpPx(52f)
        setPadding(ctx.dpPx(6f), ctx.dpPx(6f), ctx.dpPx(6f), ctx.dpPx(6f))
        put(this, icon, Place.OVER, sizeDp = 20f, gapDp = 3f)
    }

    /**
     * [icon] alone, a fingertip square, for where there is truly no room for the word:
     * [description] is what a screen reader says. With no [look] it has no surface of its
     * own (a header's Back, a sheet's Close) and takes the edge's shade while pressed.
     */
    fun only(
        ctx: Context, icon: Icons, description: CharSequence,
        look: EarthViews.Look? = null, sizeDp: Float = 22f, onClick: (() -> Unit)? = null,
    ): TextView = base(ctx, "", description, look, onClick).apply {
        minHeight = ctx.dpPx(48f)
        minWidth = ctx.dpPx(48f)
        put(this, icon, Place.BESIDE, sizeDp, gapDp = 0f)
    }

    /** [icon] on its own in [colour], [sizeDp] square: for a picture view or a canvas. */
    fun drawable(ctx: Context, icon: Icons, colour: Int = Earth.TEXT, sizeDp: Float = 24f): Drawable =
        ctx.getDrawable(icon.res)!!.mutate().apply {
            setTint(colour)
            val s = ctx.dpPx(sizeDp)
            setBounds(0, 0, s, s)
        }

    private fun base(
        ctx: Context, label: CharSequence, description: CharSequence,
        look: EarthViews.Look?, onClick: (() -> Unit)?,
    ): TextView = TextView(ctx).apply {
        text = label
        contentDescription = description
        gravity = Gravity.CENTER
        maxLines = 1
        includeFontPadding = false
        if (look != null) dress(look) else {
            background = EarthViews.ghost(ctx)
            setTextColor(Earth.TEXT)
        }
        if (onClick != null) setOnClickListener { onClick() }
    }

    /**
     * The icon as its label draws it: tinted with the words' colour of the moment, and
     * moved up against the words when the label centres them, so icon and words are
     * centred as one.
     */
    private class Grouped(val icon: Icons, drawn: Drawable, owner: TextView, val place: Place) : DrawableWrapper(drawn) {
        private val owner = WeakReference(owner)
        private var tinted: Int? = null

        override fun draw(canvas: Canvas) {
            val t = owner.get()
            if (t == null) { super.draw(canvas); return }
            val colour = t.currentTextColor
            if (tinted != colour) { tinted = colour; drawable?.setTint(colour) }
            val l = t.layout
            var dx = 0f
            var dy = 0f
            if (l != null) {
                if (place == Place.BESIDE &&
                    (t.gravity and Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.CENTER_HORIZONTAL) {
                    var widest = 0f
                    for (i in 0 until l.lineCount) widest = maxOf(widest, l.getLineWidth(i))
                    val room = t.width - t.compoundPaddingLeft - t.compoundPaddingRight
                    dx = ((room - widest) / 2f).coerceAtLeast(0f)
                    if (t.layoutDirection == View.LAYOUT_DIRECTION_RTL) dx = -dx
                }
                if (place == Place.OVER &&
                    (t.gravity and Gravity.VERTICAL_GRAVITY_MASK) == Gravity.CENTER_VERTICAL) {
                    val room = t.height - t.compoundPaddingTop - t.compoundPaddingBottom
                    dy = ((room - l.height) / 2f).coerceAtLeast(0f)
                }
            }
            canvas.save()
            canvas.translate(dx, dy)
            super.draw(canvas)
            canvas.restore()
        }
    }
}
