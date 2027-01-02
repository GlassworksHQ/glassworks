/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import kotlin.math.hypot

/**
 * A double tap on a screen that goes with the first one: a finished timer, the video's Close, the screensaver. The second
 * tap was meant for that screen too, so it does nothing to what is there now. Only that one tap, where and when Android
 * counts it as the same double tap. Another screen can have come up in its place: a second tap on Decline doesn't stop the
 * timer that was waiting for the call to end. [covered]: the screen that is up now, or null. Main thread.
 */
internal class SecondTap(context: Context, private val covered: () -> Any?) {
    private val near = ViewConfiguration.get(context).scaledDoubleTapSlop
    private val within = ViewConfiguration.getDoubleTapTimeout()

    /** The screen the gesture began on. */
    private var onScreen: Any? = null
    private var upAt = 0L
    private var x = 0f
    private var y = 0f
    private var taking = false

    /** Hears every gesture of the window, before anything acts on it. True: this one is the second tap. */
    fun takes(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val now = covered()
                taking = onScreen != null && onScreen != now && ev.eventTime - upAt in 1..within && hypot(ev.x - x, ev.y - y) <= near
                onScreen = now
            }
            MotionEvent.ACTION_UP -> {
                upAt = ev.eventTime
                x = ev.x
                y = ev.y
            }
            MotionEvent.ACTION_CANCEL -> onScreen = null
        }
        return taking
    }
}
