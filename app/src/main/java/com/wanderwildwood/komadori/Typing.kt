package com.wanderwildwood.komadori

import android.app.AlertDialog
import android.content.DialogInterface
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText

/**
 * One line to type, and a way to finish with the keyboard still up.
 *
 * On a phone on its side the keyboard covered the Rename button of the name dialog (and
 * the Note and Move to frame dialogs), so the only way out was Back to put the keyboard
 * away and then the button; the first try tapped a key instead and added a stray letter.
 * Two things fix it, either one enough on its own:
 *
 *  - the keyboard's own action key says what the button says ("Rename") and does it;
 *  - the dialog's window is resized to the room above the keyboard rather than left
 *    under it, so its buttons move up with it.
 */
internal object Typing {

    /** Ready [input] as one line whose keyboard action key reads [action] and does what the dialog's main button does. */
    fun oneLine(input: EditText, action: String, onAction: () -> Unit) {
        input.setSingleLine()
        input.imeOptions = EditorInfo.IME_ACTION_DONE
        input.setImeActionLabel(action, EditorInfo.IME_ACTION_DONE)
        input.setOnEditorActionListener { _, id, ev ->
            val enter = ev != null && ev.keyCode == KeyEvent.KEYCODE_ENTER && ev.action == KeyEvent.ACTION_DOWN
            if (id == EditorInfo.IME_ACTION_DONE || enter) { onAction(); true } else false
        }
    }

    /**
     * After [dialog] is shown: its main button is reachable with the keyboard up, by the
     * keyboard's action key and on screen, and the keyboard comes up with the field ready.
     */
    fun reachable(dialog: AlertDialog, input: EditText, action: String) {
        oneLine(input, action) { dialog.getButton(DialogInterface.BUTTON_POSITIVE)?.performClick() }
        // The cursor at the end, ready to add to the name rather than type before it.
        input.setSelection(input.text?.length ?: 0)
        resizeForKeyboard(dialog)
        input.requestFocus()
        showKeyboard(input)
    }

    /**
     * Brings the keyboard up for [input] once its window has the focus. The window's
     * SOFT_INPUT_STATE_VISIBLE alone left it down on the Xiaomi (Android 16, Gboard,
     * 12-14): the field had the focus and the cursor, and no keyboard came up.
     */
    private fun showKeyboard(input: EditText) {
        val show = { input.windowInsetsController?.show(WindowInsets.Type.ime()) }
        if (input.hasWindowFocus()) { input.post { show() }; return }
        input.viewTreeObserver.addOnWindowFocusChangeListener(
            object : ViewTreeObserver.OnWindowFocusChangeListener {
                override fun onWindowFocusChanged(hasFocus: Boolean) {
                    if (!hasFocus) return
                    input.viewTreeObserver.removeOnWindowFocusChangeListener(this)
                    input.post { show() }
                }
            })
    }

    /** The dialog's window takes the room above the keyboard, so nothing in it is left under it. */
    fun resizeForKeyboard(dialog: AlertDialog) {
        val w = dialog.window ?: return
        w.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        // The app's window is full-screen, and a dialog over a full-screen window is not
        // resized for the keyboard: on a phone on its side the dialog stayed centred and
        // its buttons under the keyboard (seen on the Pixel 4a, 12-14; following the
        // keyboard's insets did not move it either). A dialog for typing opens with the
        // keyboard up, so it simply sits at the top of the screen, above the keyboard.
        val lp = w.attributes
        lp.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        lp.y = 0
        w.attributes = lp
    }
}
