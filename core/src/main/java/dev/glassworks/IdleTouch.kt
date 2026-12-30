/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.view.MotionEvent

/**
 * Which way a gesture goes while a screensaver may be up. A touch anywhere wakes the dashboard: the screensaver
 * ([consume]) takes the gesture and goes. Except one that begins on something a layer draws over the screensaver without
 * interrupting it (a live badge, [IdleInterruption.takesTouchOverIdle]; a button of the dashboard view there): that gesture is the layer's, from its first
 * touch to its last, and the screensaver stays. Main thread.
 */
internal class IdleTouch(
    private val screensaverShowing: () -> Boolean,
    private val takesOverIdle: (x: Float, y: Float) -> Boolean,
    private val consume: (action: Int) -> Boolean,
) {
    enum class Route {
        /** The screensaver took the gesture to wake up: nothing under it sees it. */
        WAKE,

        /** The gesture is on something over the screensaver: the screen stays on, the screensaver stays. */
        OVER_IDLE,

        /** Any other: it goes to what is under it, and counts as activity. */
        NORMAL,
    }

    /** This gesture began on something over the screensaver. */
    private var overIdle = false

    fun route(ev: MotionEvent): Route {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) overIdle = screensaverShowing() && takesOverIdle(ev.x, ev.y)
        return when {
            overIdle -> Route.OVER_IDLE
            consume(ev.actionMasked) -> Route.WAKE
            else -> Route.NORMAL
        }
    }
}
