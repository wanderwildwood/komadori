package com.wanderwildwood.komadori

import android.app.Activity
import android.app.AlertDialog
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.TextView
import java.util.Locale

/**
 * The minimal editor for a frame's brightness, contrast and saturation: three
 * sliders, a live preview through [preview], and -- when a run is marked -- the
 * choice of applying to the run rather than the one frame.
 *
 * Kept apart from the activity so a later pass over the screens can replace it
 * whole; the engine it drives is ColorAdjust.
 */
object AdjustDialog {

    private const val STEPS = 200

    private class Slider(val label: Int, val min: Float, val max: Float, val start: Float) {
        fun toProgress(v: Float) = (((v - min) / (max - min)) * STEPS).toInt().coerceIn(0, STEPS)
        fun fromProgress(p: Int): Float {
            val v = min + (max - min) * p / STEPS
            // Snap to the neutral value near it, so "none" can be found by feel.
            return if (kotlin.math.abs(v - start) < (max - min) / STEPS * 1.5f) start else v
        }
    }

    /**
     * @param range the marked run, 1-based for the label, or null when none is marked
     * @param onDone the adjustment, and whether it goes on the whole marked run
     * @param preview called with each change, and with null when the dialog closes
     */
    fun build(
        activity: Activity,
        initial: Adjust,
        range: IntRange?,
        onDone: (Adjust, Boolean) -> Unit,
        preview: (Adjust?) -> Unit,
    ): AlertDialog.Builder {
        val pad = (16 * activity.resources.displayMetrics.density).toInt()
        var current = initial
        val sliders = listOf(
            Slider(R.string.adjust_brightness, -0.5f, 0.5f, 0f),
            Slider(R.string.adjust_contrast, 0.25f, 3f, 1f),
            Slider(R.string.adjust_saturation, 0f, 3f, 1f),
        )
        fun valueOf(a: Adjust, i: Int) = when (i) { 0 -> a.brightness; 1 -> a.contrast; else -> a.saturation }
        fun with(a: Adjust, i: Int, v: Float) = when (i) {
            0 -> a.copy(brightness = v); 1 -> a.copy(contrast = v); else -> a.copy(saturation = v)
        }
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        sliders.forEachIndexed { i, sl ->
            val label = TextView(activity)
            fun paint(v: Float) {
                label.text = activity.getString(sl.label, String.format(Locale.US, "%.2f", v))
            }
            paint(valueOf(current, i))
            val bar = SeekBar(activity).apply {
                max = STEPS
                progress = sl.toProgress(valueOf(current, i))
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                        if (!fromUser) return
                        val v = sl.fromProgress(p)
                        current = with(current, i, v)
                        paint(v)
                        preview(current)
                    }
                    override fun onStartTrackingTouch(sb: SeekBar) {}
                    override fun onStopTrackingTouch(sb: SeekBar) {}
                })
            }
            body.addView(label)
            body.addView(bar)
        }
        val scope = RadioGroup(activity).apply {
            orientation = RadioGroup.HORIZONTAL
            addView(RadioButton(activity).apply { id = 1; setText(R.string.adjust_this_frame) })
            if (range != null) addView(RadioButton(activity).apply {
                id = 2
                text = activity.getString(R.string.adjust_marked_run, range.first, range.last)
            })
            check(if (range != null) 2 else 1)
        }
        body.addView(scope)
        preview(current)
        return AlertDialog.Builder(activity)
            .setTitle(R.string.adjust_title)
            .setView(body)
            .setPositiveButton(R.string.card_ok) { _, _ ->
                onDone(current.clamped(), scope.checkedRadioButtonId == 2)
            }
            .setNeutralButton(R.string.adjust_reset) { _, _ ->
                onDone(Adjust.NONE, scope.checkedRadioButtonId == 2)
            }
            .setNegativeButton(R.string.cancel, null)
            .setOnDismissListener { preview(null) }
    }
}
