package com.wanderwildwood.komadori

import android.app.AlertDialog
import android.content.res.ColorStateList
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.TextView

/**
 * Words inside a dialog, in the ink the dialog's own title is written in.
 *
 * The app draws its dialogs on a dark surface with light words. Some phones draw every
 * dialog their own way: the Mudita Kompakt puts it on white with a black title, whatever
 * the app's theme asks for. The title and the buttons follow, being the system's own
 * views, but the words the app puts in the middle kept their light colour and all but
 * vanished. So after a dialog is on screen the title is read, and where it is dark the
 * app's light words in the dialog's own view are written in the title's colour.
 * Buttons keep theirs: they bring their own dark background with them. A radio button
 * or a switch is a button too, but it has no background behind its words, so it is
 * written in the ink like any other words, and so is its circle, whether the app tinted it
 * or the theme did.
 */
object DialogInk {

    /** Dark enough to read on white, so a title in it means the dialog is a light one. */
    fun isDark(color: Int): Boolean = Tint.contrast(color or OPAQUE, WHITE) >= Earth.TEXT_MIN

    /** The colour [current] should be written in on a dialog whose title is [title]. */
    fun inkFor(current: Int, title: Int): Int =
        if (isDark(title) && !isDark(current)) title else current

    /** A hint is quieter than the words: the title's colour at about six tenths. */
    fun hintFor(title: Int): Int = (title and 0x00FFFFFF) or (0x99 shl 24)

    private const val OPAQUE = 0xFF000000.toInt()
    private const val WHITE = 0xFFFFFFFF.toInt()
    private val CHECKED = intArrayOf(android.R.attr.state_checked)
    private val UNCHECKED = intArrayOf(-android.R.attr.state_checked)

    fun match(dialog: AlertDialog) {
        val id = dialog.context.resources.getIdentifier("alertTitle", "id", "android")
        val title = (if (id != 0) dialog.findViewById<TextView>(id) else null)
            ?.takeIf { it.visibility == View.VISIBLE && !it.text.isNullOrEmpty() }
            ?: dialog.findViewById<TextView>(android.R.id.message)
            ?: return
        val ink = title.currentTextColor
        if (!isDark(ink)) return
        dialog.findViewById<View>(android.R.id.custom)?.let { paint(it, ink) }
    }

    /** A colour the view's theme gives [attr], or null when it gives none. */
    private fun themeColor(v: View, attr: Int): Int? {
        val a = v.context.obtainStyledAttributes(intArrayOf(attr))
        return try { if (a.hasValue(0)) a.getColor(0, 0) else null } finally { a.recycle() }
    }

    private fun paint(v: View, ink: Int) {
        when (v) {
            is CompoundButton -> {
                v.setTextColor(inkFor(v.currentTextColor, ink))
                // The app's own radio buttons carry no tint of their own: the theme colours
                // their circles through colorControlActivated and colorControlNormal, both
                // light, so those are read and inked the same way.
                val tl = v.buttonTintList
                val on = tl?.getColorForState(CHECKED, tl.defaultColor)
                    ?: themeColor(v, android.R.attr.colorControlActivated)
                val off = tl?.getColorForState(UNCHECKED, tl.defaultColor)
                    ?: themeColor(v, android.R.attr.colorControlNormal)
                if (on != null && off != null)
                    v.buttonTintList = ColorStateList(arrayOf(CHECKED, intArrayOf()),
                        intArrayOf(inkFor(on, ink), inkFor(off, ink)))
            }
            is Button -> return
            is EditText -> {
                v.setTextColor(inkFor(v.currentTextColor, ink))
                v.setHintTextColor(hintFor(ink))
            }
            is TextView -> v.setTextColor(inkFor(v.currentTextColor, ink))
            is ViewGroup -> for (i in 0 until v.childCount) paint(v.getChildAt(i), ink)
        }
    }
}
