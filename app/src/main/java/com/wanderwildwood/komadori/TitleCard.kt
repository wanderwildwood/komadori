package com.wanderwildwood.komadori

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import java.io.ByteArrayOutputStream

/**
 * A title or credit card, drawn at the film's own frame size and saved as an
 * ordinary JPEG frame. Being a frame is the whole design: export, review, delete,
 * move and holds already work on frames, so a card needs nothing of its own.
 */
object TitleCard {

    /** The card as JPEG bytes, [w] x [h], text as large as fits inside the margins. */
    fun render(card: Card, w: Int, h: Int): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bmp)
            canvas.drawColor(if (card.dark) Color.BLACK else Color.WHITE)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (card.dark) Color.WHITE else Color.BLACK
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
                textAlign = Paint.Align.CENTER
            }
            val boxW = w * (1 - 2 * CardLayout.MARGIN)
            val boxH = h * (1 - 2 * CardLayout.MARGIN)
            val fit = CardLayout.fit(card.text, boxW, boxH, minSize = h / 60f, maxSize = h / 5f) { s, size ->
                paint.textSize = size
                paint.measureText(s)
            }
            paint.textSize = fit.size
            val ys = CardLayout.baselines(fit.lines.size, fit.size, h.toFloat())
            for ((i, line) in fit.lines.withIndex()) canvas.drawText(line, w / 2f, ys[i], paint)
            return ByteArrayOutputStream().use { out ->
                check(bmp.compress(Bitmap.CompressFormat.JPEG, 95, out)) { "the card would not encode" }
                out.toByteArray()
            }
        } finally {
            bmp.recycle()
        }
    }

    /**
     * The minimal editor: the words, black or white, and -- for a new card -- how
     * many seconds it stays up. [onDone] gets the card and the seconds (null when
     * editing, where the hold is left as it is).
     */
    fun dialog(
        activity: Activity,
        initial: Card?,
        onDone: (Card, Int?) -> Unit,
    ): AlertDialog.Builder {
        val pad = (16 * activity.resources.displayMetrics.density).toInt()
        val text = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 2
            setText(initial?.text ?: "")
            hint = activity.getString(R.string.card_hint)
        }
        fun radios(labels: List<String>, checked: Int): RadioGroup =
            RadioGroup(activity).apply {
                orientation = RadioGroup.HORIZONTAL
                labels.forEachIndexed { i, l ->
                    addView(RadioButton(activity).apply { id = i + 1; this.text = l })
                }
                check(checked + 1)
            }
        val colour = radios(listOf(activity.getString(R.string.card_black),
            activity.getString(R.string.card_white)), if (initial?.dark == false) 1 else 0)
        val seconds = listOf(1, 2, 3, 5)
        val length = radios(seconds.map { activity.getString(R.string.card_seconds, it) }, 1)
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(text)
            addView(colour)
            if (initial == null) {
                addView(TextView(activity).apply { setText(R.string.card_length) })
                addView(length)
            }
        }
        return AlertDialog.Builder(activity)
            .setTitle(if (initial == null) R.string.card_new else R.string.card_edit)
            .setView(body)
            .setPositiveButton(R.string.card_ok) { _, _ ->
                val words = text.text.toString().trim()
                if (words.isEmpty()) return@setPositiveButton
                val card = Card(words, dark = colour.checkedRadioButtonId != 2)
                val secs = if (initial == null)
                    seconds.getOrElse(length.checkedRadioButtonId - 1) { 2 } else null
                onDone(card, secs)
            }
            .setNegativeButton(R.string.cancel, null)
    }
}
