/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.content.ContextWrapper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Window
import android.widget.PopupWindow
import dev.glassworks.engine.DialogInput

/** The page's activity under [context], a card's own wrapped one too, when it asks for its dialogs' input. */
private fun inputOf(context: Context): DialogInput? {
    var c: Context? = context
    while (c is ContextWrapper) {
        if (c is DialogInput) return c
        c = c.baseContext
    }
    return null
}

private class InputFirst(private val activity: DialogInput, private val dialog: Window.Callback) : Window.Callback by dialog {
    override fun dispatchTouchEvent(event: MotionEvent) = activity.takesDialogTouch(event) || dialog.dispatchTouchEvent(event)
    override fun dispatchKeyEvent(event: KeyEvent) = activity.takesDialogKey(event) || dialog.dispatchKeyEvent(event)
}

/**
 * The dialog's touches and keys go by the activity first ([DialogInput]), once however often this is asked. Only the
 * window holds on to it, and goes with the dialog.
 */
internal fun Window.asksForInput(context: Context) {
    val dialog = callback?.takeIf { it !is InputFirst } ?: return
    callback = InputFirst(inputOf(context) ?: return, dialog)
}

/** A menu's or a tip's touches go by the activity first ([DialogInput]); one next to it closes it as before. */
internal fun PopupWindow.asksForInput(context: Context) {
    val activity = inputOf(context) ?: return
    setTouchInterceptor { _, event -> event.actionMasked != MotionEvent.ACTION_OUTSIDE && activity.takesDialogTouch(event) }
}
