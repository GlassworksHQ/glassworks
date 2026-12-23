/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.os.SystemClock
import android.view.View

/** How long after a dialog opens a new touch on its answer doesn't count, ms: a double tap's second tap comes sooner. */
internal const val EARLY_TOUCH_MS = 250L

/**
 * Different from HA on purpose (#3928): a button that sends something ignores a touch that began less than
 * [EARLY_TOUCH_MS] after its dialog opened. Without it, the second tap of a double tap on a card answers a dialog that
 * opened under the finger. HA's dialog takes it while it fades in. A click that isn't a touch (a key, TalkBack) counts
 * at once.
 *
 * It takes the view's one touch listener: another one set later (on HaButton itself, say) would replace it without a
 * word, and the protection with it. Both dialogs' double-tap tests fail then.
 */
@SuppressLint("ClickableViewAccessibility")
internal fun View.ignoresEarlyTouches() {
    var opened = SystemClock.uptimeMillis()
    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) { opened = SystemClock.uptimeMillis() }
        override fun onViewDetachedFromWindow(v: View) = Unit
    })
    setOnTouchListener { _, e -> e.downTime - opened < EARLY_TOUCH_MS }
}
