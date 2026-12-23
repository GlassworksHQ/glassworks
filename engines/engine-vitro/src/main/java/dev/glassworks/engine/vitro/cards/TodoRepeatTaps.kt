/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.os.SystemClock
import kotlin.math.abs

/**
 * The later taps of a double tap on a to-do row. A tap here deletes or checks an item at once and the rows below move up, so
 * the second tap would land on the next item. (HA's rows move when the list comes back from the server.) Each tap ignored
 * starts the wait again, so a third doesn't get through either. [slop]: how far apart two taps of one double tap are, px.
 */
internal class TodoRepeatTaps(private val slop: Int) {
    private var x = 0f
    private var y = 0f

    /** Counts the touches, so that a click without one (TalkBack, a keyboard) is never taken for the last touch's. */
    private var touches = 0

    private var deletedAt = NEVER

    private var toggledAt = NEVER
    private var toggledUid = ""
    private var toggledTouch = 0
    private var toggledX = 0f
    private var toggledY = 0f

    fun down(x: Float, y: Float) {
        this.x = x
        this.y = y
        touches++
    }

    /** Whether a delete tap now is a repeat of the last: any within [WAIT_MS], wherever it lands. */
    fun delete(): Boolean {
        val now = SystemClock.uptimeMillis()
        val repeat = now - deletedAt < WAIT_MS
        deletedAt = now
        return repeat
    }

    /**
     * Whether a tap on [uid]'s box now is a repeat of one on another item: at the same place, within [WAIT_MS]. Checking
     * items one after the other down the list goes as fast as before.
     */
    fun toggle(uid: String): Boolean {
        val now = SystemClock.uptimeMillis()
        val repeat = uid != toggledUid && touches != toggledTouch && now - toggledAt < WAIT_MS &&
            abs(x - toggledX) <= slop && abs(y - toggledY) <= slop
        toggledAt = now
        toggledTouch = touches
        if (!repeat) {
            toggledUid = uid
            toggledX = x
            toggledY = y
        }
        return repeat
    }

    private companion object {
        const val WAIT_MS = 500L
        const val NEVER = -WAIT_MS
    }
}
