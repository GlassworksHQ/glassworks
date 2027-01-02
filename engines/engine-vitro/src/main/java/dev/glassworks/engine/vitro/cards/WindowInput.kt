/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Window
import android.widget.PopupWindow
import dev.glassworks.engine.DialogInput
import dev.glassworks.engine.dialogInput
import dev.glassworks.engine.vitro.ui.TapElsewhere
import dev.glassworks.platform.Platform

private class InputFirst(window: Window, private val activity: DialogInput?, private val dialog: Window.Callback) : Window.Callback by dialog {
    private val elsewhere = TapElsewhere(window::peekDecorView)

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (activity?.takesDialogTouch(event) == true) return true
        elsewhere.before(event)
        return dialog.dispatchTouchEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent) = activity?.takesDialogKey(event) == true || dialog.dispatchKeyEvent(event)
}

/**
 * The dialog's touches and keys go by the activity first ([DialogInput]), once however often this is asked, and a tap next
 * to the field somebody types in leaves it ([TapElsewhere]). Only the window holds on to it, and goes with the dialog.
 * Also guards the window root when autofill is unsupported (#4660).
 */
internal fun Window.asksForInput(context: Context) {
    Platform.guardAutofill(this)
    val dialog = callback?.takeIf { it !is InputFirst } ?: return
    callback = InputFirst(this, context.dialogInput(), dialog)
}

/** A menu's or a tip's touches go by the activity first ([DialogInput]); one next to it closes it as before. */
internal fun PopupWindow.asksForInput(context: Context) {
    contentView?.let(Platform::guardAutofill)
    val activity = context.dialogInput() ?: return
    setTouchInterceptor { _, event -> event.actionMasked != MotionEvent.ACTION_OUTSIDE && activity.takesDialogTouch(event) }
}
