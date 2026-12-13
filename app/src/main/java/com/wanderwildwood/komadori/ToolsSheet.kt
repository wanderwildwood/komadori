package com.wanderwildwood.komadori

import android.content.Context
import android.graphics.Insets
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.text.style.TypefaceSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Tools, as a sheet over the live picture: what is switched while shooting, each as one
 * chip that carries its name and its state together, with the picture it changes still in
 * view behind. Guides, the level, the histogram, focus peaking and the marks show the
 * moment their chip is tapped.
 *
 * It stands along the bottom of a phone held upright and down the right-hand side of one
 * held on its side ([ToolsSheetRule]), covering the camera's own controls while it is
 * open. The camera is not touched: this is a view over the capture screen's window, like
 * the pages. It closes on Back, on a tap on the picture, on its own Close, and on Tools
 * again where that is still in view.
 *
 * The chips are the Tools place's rows ([SettingsLayout.sectionsOf]) and run the same
 * actions through the same [SettingsHost]; the helpers come and go as they do on a page.
 */
class ToolsSheet(private val host: Host, private val onClosed: () -> Unit) {

    /** What the sheet needs beyond a page of rows. */
    interface Host : SettingsHost {
        /** Whether what a chip that is not a switch sets is doing something now, so it is lit. */
        fun active(id: SettingId): Boolean
        /** A chip has run: the camera screen's own controls follow at once. */
        fun changed()
        fun openSettings()
    }

    /** As tall as its content, up to a limit; or exactly the height it is given. */
    private class Panel(ctx: Context) : LinearLayout(ctx) {
        var maxHeightPx = Int.MAX_VALUE
        var fill = false
        override fun onMeasure(w: Int, h: Int) {
            val given = MeasureSpec.getSize(h)
            val spec = if (fill) MeasureSpec.makeMeasureSpec(given, MeasureSpec.EXACTLY)
                else MeasureSpec.makeMeasureSpec(minOf(given, maxHeightPx), MeasureSpec.AT_MOST)
            super.onMeasure(w, spec)
        }
    }

    private class Chip(val id: SettingId, val view: TextView) {
        var lit: Boolean? = null
        var words = ""
    }

    private val act = host.activity
    private fun dp(v: Float) = act.dpPx(v)

    private val root = FrameLayout(act)
    private val panel = Panel(act)
    private val header = LinearLayout(act)
    private val title: TextView
    private val noteView = TextView(act)
    private val closeButton: TextView
    private val scroll = ScrollView(act)
    private val content = LinearLayout(act)
    private val settingsLink: TextView
    private val chips = mutableListOf<Chip>()
    private val heads = HashMap<SettingSection, View>()

    private var closed = false
    private var shown = false
    private var backCallback: Any? = null
    private var cutout: Insets = Insets.NONE
    private var arranged: Triple<Int, Int, Insets>? = null
    private var place = ToolsSheetRule.place(1f, 2f)
    private val settle = Runnable { refresh() }

    private val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { has ->
        if (has && !closed) refresh()
    }

    private val medium: Typeface = EarthViews.face(act, 500)
    private val bold: Typeface = EarthViews.face(act, 700)

    init {
        // The whole screen, clear: a tap anywhere on the picture puts the sheet away
        // (and is not a tap on the picture underneath, which would move the focus).
        root.isClickable = true
        root.contentDescription = act.getString(R.string.tools_close_desc)
        root.setOnClickListener { close() }

        panel.orientation = LinearLayout.VERTICAL
        // Taps between the chips are not taps on the picture.
        panel.isClickable = true

        header.gravity = Gravity.CENTER_VERTICAL
        header.setPadding(dp(16f), 0, dp(4f), 0)
        title = TextView(act).apply {
            text = act.getString(R.string.tools_title)
            textSize = 17f
            setTextColor(Earth.TEXT)
            typeface = medium
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL
            IconLabel.put(this, Icons.TOOLS, sizeDp = 18f, gapDp = 8f)
        }
        header.addView(title, LinearLayout.LayoutParams(-2, -2))
        // What the last tap did, or why a chip cannot run: beside the title, so saying
        // something never moves the chips.
        noteView.apply {
            textSize = 12f
            quiet()
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            setPadding(dp(12f), 0, dp(4f), 0)
        }
        header.addView(noteView, LinearLayout.LayoutParams(0, -2, 1f))
        closeButton = IconLabel.only(act, Icons.CLOSE, act.getString(R.string.tools_close_desc)) { close() }
        header.addView(closeButton, LinearLayout.LayoutParams(dp(48f), dp(48f)))
        panel.addView(header, LinearLayout.LayoutParams(-1, dp(48f)))

        content.orientation = LinearLayout.VERTICAL
        content.setPadding(dp(16f), 0, dp(10f), dp(8f))
        for ((section, ids) in SettingsLayout.sectionsOf(SettingPlace.TOOLS)) {
            val head = TextView(act).apply {
                text = act.getString(section.titleRes)
                textSize = 12f
                quiet()
                typeface = medium
                includeFontPadding = false
            }
            heads[section] = head
            content.addView(head, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(6f); bottomMargin = dp(8f)
            })
            val flow = FlowRow(act)
            for (id in ids) {
                val chip = Chip(id, buildChip(id))
                chips += chip
                flow.addView(chip.view, ViewGroup.MarginLayoutParams(-2, dp(CHIP_DP)).apply {
                    rightMargin = dp(6f); bottomMargin = dp(8f)
                })
            }
            content.addView(flow, LinearLayout.LayoutParams(-1, -2))
        }
        settingsLink = TextView(act).apply {
            text = act.getString(R.string.tools_settings_link)
            textSize = 13f
            quiet()
            gravity = Gravity.CENTER_VERTICAL
            includeFontPadding = false
            background = EarthViews.ghost(act)
            setPadding(dp(4f), 0, dp(10f), 0)
            IconLabel.put(this, Icons.SETTINGS, sizeDp = 16f, gapDp = 6f)
            setOnClickListener { host.openSettings() }
        }
        content.addView(settingsLink, LinearLayout.LayoutParams(-2, dp(CHIP_DP)))

        // The bar stays in view: it is what says there are more chips below.
        scroll.isVerticalScrollBarEnabled = true
        scroll.isScrollbarFadingEnabled = false
        scroll.addView(content, ViewGroup.LayoutParams(-1, -2))
        panel.addView(scroll)
        root.addView(panel)
    }

    private fun buildChip(id: SettingId) = TextView(act).apply {
        textSize = 13f
        gravity = Gravity.CENTER
        maxLines = 1
        // A long value is cut short rather than running off the sheet (see arrange).
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
        setPadding(dp(14f), 0, dp(14f), 0)
        ToolsSheetRule.icon(id)?.let { IconLabel.put(this, it, sizeDp = 16f, gapDp = 6f) }
        setOnClickListener { tap(id) }
    }

    /** A chip's surface at rest: moss while lit, otherwise the ground with a thin edge. */
    private fun chipFill(lit: Boolean): Drawable =
        if (lit) EarthViews.surface(act, Earth.MOSS, Earth.MOSS, CHIP_DP / 2)
        else EarthViews.surface(act, Earth.GROUND, Earth.EDGE, CHIP_DP / 2)

    /** The same, taking the edge's shade while pressed. No ripple, as everywhere. */
    private fun chipSurface(lit: Boolean): Drawable = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed),
            EarthViews.surface(act, if (lit) Earth.MOSS else Earth.EDGE, if (lit) Earth.INK else Earth.EDGE, CHIP_DP / 2))
        addState(intArrayOf(), chipFill(lit))
    }

    /** What a tap on [id]'s chip does: the same as a finger on it. */
    fun tap(id: SettingId) {
        if (closed) return
        val row = SettingsLayout.rowFor(id, host.rows())
        val why = SettingsLayout.blocked(row)
        if (why != null) { note(why); return }
        noteView.text = ""
        host.run(id)
        host.changed()
        refresh()
        // Again a moment later, for state that settles after the action.
        panel.removeCallbacks(settle)
        panel.postDelayed(settle, 500)
    }

    /** Re-reads every chip's state, so nothing shows stale words and helpers come and go. */
    fun refresh() {
        if (closed) return
        val rows = host.rows()
        val on = act.getString(R.string.set_on)
        val off = act.getString(R.string.set_off)
        for (c in chips) {
            val r = SettingsLayout.rowFor(c.id, rows)
            c.view.visibility = if (r.shown) View.VISIBLE else View.GONE
            c.view.alpha = if (r.enabled) 1f else 0.4f
            val lit = ToolsSheetRule.lit(r, r.enabled && host.active(c.id))
            val name = act.getString(c.id.labelRes)
            val value = ToolsSheetRule.value(r, on, off)
            val opens = SettingsLayout.opensSomething(c.id.kind)
            val words = "$name|$value|$opens"
            if (lit != c.lit || words != c.words) {
                c.view.text = chipWords(name, value, opens, lit)
                c.view.contentDescription = if (value.isEmpty()) name else "$name, $value"
                c.view.setTextColor(if (lit) Earth.INK else Earth.TEXT)
                c.words = words
            }
            if (lit != c.lit) {
                val was = c.lit
                c.lit = lit
                c.view.isSelected = lit
                if (was == null || !shown) c.view.background = chipSurface(lit)
                else Motion.crossFade(c.view, chipFill(was), chipFill(lit), chipSurface(lit))
            }
        }
    }

    /** "Level · On", "Interval · 2s ›": the name, then its state a little quieter, in one line. */
    private fun chipWords(name: String, value: String, opens: Boolean, lit: Boolean): CharSequence {
        val b = SpannableStringBuilder(name)
        b.setSpan(TypefaceSpan(medium), 0, b.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val from = b.length
        if (value.isNotEmpty()) b.append(act.getString(R.string.tools_chip_sep)).append(value)
        if (opens) b.append(' ').append(act.getString(R.string.set_chevron))
        if (b.length > from) {
            b.setSpan(AbsoluteSizeSpan(12, true), from, b.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            // Lit, the state is dark and heavy on moss; unlit, it stands back.
            if (lit) b.setSpan(TypefaceSpan(bold), from, b.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            else b.setSpan(ForegroundColorSpan(Earth.QUIET), from, b.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return b
    }

    /** Beside the title: what the last tap did, or why a dimmed chip cannot run. */
    fun note(msg: String) {
        if (closed || msg.isBlank()) return
        noteView.text = msg
    }

    fun scrollTo(section: SettingSection) {
        val v = heads[section] ?: return
        scroll.post { scroll.scrollTo(0, v.top) }
    }

    val isOpen get() = !closed

    // ------------------------------------------------------------ for the harness

    /** Whether [id]'s chip is on the sheet now. */
    fun isChipShown(id: SettingId): Boolean = chips.firstOrNull { it.id == id }?.view?.visibility == View.VISIBLE

    /** What [id]'s chip reads, name and state as one line. */
    fun chipText(id: SettingId): String = chips.firstOrNull { it.id == id }?.view?.text?.toString().orEmpty()

    /** Whether [id]'s chip is lit. */
    fun isChipLit(id: SettingId): Boolean = chips.firstOrNull { it.id == id }?.lit == true

    /** Every chip of the Tools place, shown or not. */
    val chipIds: List<SettingId> get() = chips.map { it.id }

    /** The sheet itself, where it stands on the screen. */
    val sheetView: View get() = panel

    /** The clear layer over the picture: a tap on it is a tap on the picture. */
    val pictureLayer: View get() = root

    val closeView: View get() = closeButton
    val settingsLinkView: View get() = settingsLink

    /** Everything on the sheet that must keep clear of the camera hole, by name. */
    fun controls(): List<Pair<String, View>> =
        listOf<Pair<String, View>>("Tools title" to title, "Close" to closeButton, "Settings link" to settingsLink) +
            chips.filter { it.view.visibility == View.VISIBLE }.map { it.id.name to it.view }

    /** Whether the sheet is where it is laid out, not still sliding. */
    val isSettled: Boolean get() = panel.translationX == 0f && panel.translationY == 0f

    // ------------------------------------------------------------ placing

    /** Lay the sheet out for the screen as it is now: its side, its size, the hole's band. */
    private fun arrange() {
        val w = root.width
        val h = root.height
        if (w <= 0 || h <= 0) return
        val key = Triple(w, h, cutout)
        if (key == arranged) return
        arranged = key
        val d = act.resources.displayMetrics.density
        place = ToolsSheetRule.place(w / d, h / d,
            SafeInset.ofPx(cutout.left, cutout.top, cutout.right, cutout.bottom, d))
        val p = place
        fun px(v: Float) = (v * d + 0.5f).toInt()
        panel.fill = p.onSide
        panel.maxHeightPx = px(p.heightDp)
        panel.setPadding(px(p.pad.l), px(p.pad.t), px(p.pad.r), px(p.pad.b))
        panel.background = if (p.onSide) LayerDrawable(arrayOf(ColorDrawable(Earth.EDGE), ColorDrawable(Earth.SURFACE)))
            .apply { setLayerInset(1, dp(1f), 0, 0, 0) }
        else GradientDrawable().apply {
            setColor(Earth.SURFACE)
            setStroke(dp(1f), Earth.EDGE)
            val r = dp(14f).toFloat()
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
        scroll.layoutParams = if (p.onSide) LinearLayout.LayoutParams(-1, 0, 1f) else LinearLayout.LayoutParams(-1, -2)
        // No chip is wider than a line of the sheet.
        val line = (if (p.onSide) px(p.widthDp) else w) - px(p.pad.l) - px(p.pad.r) -
            content.paddingLeft - content.paddingRight - dp(6f)
        for (c in chips) c.view.maxWidth = line
        panel.layoutParams = if (p.onSide) FrameLayout.LayoutParams(px(p.widthDp), -1, Gravity.END)
            else FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)
    }

    fun show() {
        act.addContentView(root, ViewGroup.LayoutParams(-1, -1))
        root.setOnApplyWindowInsetsListener { _, wi ->
            val c = CutoutPad.of(wi)
            if (c != cutout) { cutout = c; arrange() }
            wi
        }
        root.rootWindowInsets?.let { cutout = CutoutPad.of(it) }
        root.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or_, ob ->
            if (r - l != or_ - ol || b - t != ob - ot) root.post { arrange() }
        }
        // Placed before the first frame is drawn, then slid in from the edge it stands on.
        root.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (arranged == null) {
                    // Not drawn where it was first put: laid out again at its place first.
                    arrange()
                    return false
                }
                root.viewTreeObserver.removeOnPreDrawListener(this)
                shown = true
                if (place.onSide) Motion.slideIn(panel, panel.width.toFloat(), 0f)
                else Motion.slideIn(panel, 0f, panel.height.toFloat())
                return true
            }
        })
        root.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)
        root.requestApplyInsets()
        if (Build.VERSION.SDK_INT >= 33) {
            val cb = android.window.OnBackInvokedCallback { close() }
            backCallback = cb
            act.onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
        }
        refresh()
    }

    /**
     * Closes the sheet. True if it was open (so a back press has been used up). It is
     * closed from this moment; with [slide] the surface takes a moment to leave.
     */
    fun close(slide: Boolean = true): Boolean {
        if (closed) return false
        closed = true
        panel.removeCallbacks(settle)
        if (root.viewTreeObserver.isAlive) root.viewTreeObserver.removeOnWindowFocusChangeListener(focusListener)
        if (Build.VERSION.SDK_INT >= 33) {
            (backCallback as? android.window.OnBackInvokedCallback)?.let {
                act.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it)
            }
        }
        val gone = { (root.parent as? ViewGroup)?.removeView(root); Unit }
        if (slide && shown && panel.isShown) {
            if (place.onSide) Motion.slideOut(panel, panel.width.toFloat(), 0f, gone)
            else Motion.slideOut(panel, 0f, panel.height.toFloat(), gone)
        } else gone()
        onClosed()
        return true
    }

    private companion object {
        /** A chip's height: a fingertip, and its corners half of it. */
        const val CHIP_DP = 40f
    }
}
