/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.screen

import android.os.SystemClock

/** Main thread. A call protects its controls from idle and remote off. It never wakes or brightens the screen itself. */
internal class IntercomScreen(private val screen: ScreenPolicy) {
    private var showing = false
    private var until = 0L
    private var pending: String? = null
    private var sleepAt = 0L

    fun show(visible: Boolean) {
        if (showing == visible) return
        showing = visible
        if (visible) {
            until = SystemClock.elapsedRealtime() + MAX_MS
            screen.stayOn(REASON, true)
        } else release()
    }

    private fun release() {
        until = 0L
        screen.stayOn(REASON, false)
        // Give someone touching the panel after hangup a chance to cancel a queued off.
        sleepAt = SystemClock.elapsedRealtime() + ScreenPolicy.TICK_MS
    }

    fun deferOff(reason: String): Boolean {
        val held = until != 0L && screen.screenOn
        pending = reason.takeIf { held }
        return held
    }

    fun cancelOff() { pending = null }

    fun touched() {
        if (!showing) cancelOff()
    }

    fun tick() {
        val now = SystemClock.elapsedRealtime()
        // The same stuck card must leave before it can start another hold.
        if (until != 0L && now >= until) release()
        val reason = pending ?: return
        if (until != 0L || now < sleepAt) return
        cancelOff()
        if (screen.screenOn) screen.sleep(reason)
    }

    fun stop() {
        cancelOff()
        show(false)
    }

    companion object {
        private const val REASON = "intercom call"
        // A lost hangup cannot keep a panel awake indefinitely. Long calls keep their audio.
        const val MAX_MS = 2 * 60 * 60_000L
    }
}
