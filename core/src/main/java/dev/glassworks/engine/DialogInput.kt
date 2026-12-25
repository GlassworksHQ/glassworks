/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine

import android.view.KeyEvent
import android.view.MotionEvent

/**
 * The activity an engine's page is in, asked about input to a dialog or a menu the engine opened. Those are windows of
 * their own: their touches never pass through the activity, which would turn the screen off, or go back to the start
 * page, while somebody uses them (#4119). Input there does what it does on the page: a touch counts as use, and one that
 * wakes the panel does nothing else, so nobody presses in the dark what they can't see. Main thread.
 */
interface DialogInput {
    /** Every event of a touch, before the dialog sees it. True: it woke the panel, and the dialog must not get it. */
    fun takesDialogTouch(ev: MotionEvent): Boolean

    /** Every key event, before the dialog sees it. True as for [takesDialogTouch]. */
    fun takesDialogKey(event: KeyEvent): Boolean

    /** Somebody typed in a field of ours, on the page or in a dialog ([TypingField]). */
    fun typed()
}
