/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.View
import dev.glassworks.engine.vitro.VitroFailures

/**
 * Runs [block], card code that a card's view runs from a callback of its own: a `post` or `postDelayed`, a
 * `postOnAnimation` frame, or an animator's update. Android calls those straight from the main looper, outside the
 * card's measure, layout, draw and update guards, so a throw there would end the app (a once-a-minute tick would end it
 * once a minute). Here the throw goes to the nearest card guard at or above this view, a [CardSurface] or a
 * [ContainedCard], which shows HA's error card in the card's place, as a throw in its state update does. Nothing runs
 * once that card has failed. A view in no card (More Info's, or a failed card's own views, which leave it) has the throw
 * logged and dropped ([VitroFailures]).
 *
 * False when [block] didn't run or threw: a timer that posts itself again stops there.
 */
internal fun View.runGuarded(where: String, block: () -> Unit): Boolean {
    var v: Any? = this
    while (v is View) {
        if (v is CardSurface) return v.guardedCallback(where, block)
        if (v is ContainedCard) return v.guardedCallback(where, block)
        v = v.parent
    }
    return try {
        block()
        true
    } catch (e: Exception) {
        VitroFailures.report(where, null, e)
        false
    }
}

/** A [Runnable] that runs [block] through [runGuarded], for a view's own `post`, `postDelayed` or `postOnAnimation`. */
internal fun View.guardedRunnable(where: String, block: () -> Unit): Runnable = Runnable { runGuarded(where, block) }
