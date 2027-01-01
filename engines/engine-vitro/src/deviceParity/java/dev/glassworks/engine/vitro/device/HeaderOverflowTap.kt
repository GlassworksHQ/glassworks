/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import org.json.JSONObject

/**
 * One touch per overflow screen. Both Gecko and Android use the input source to decide whether to draw a focus ring.
 *
 * Holds the finger down briefly ([holdMs]), instead of delivering `ACTION_UP` immediately with a future timestamp (#5270).
 *
 * Gecko can press the button again by itself once the menu is open (#5681). A tap reaches the page at input priority. The
 * notice that the touch ended, which also sets `:active`, comes at normal priority (Gecko 159's PBrowser and PAPZ, and
 * ElementStateManager), so on a busy page it can come after the click has cleared `:active`, and nothing clears it then but
 * the next touch. On the emulator that was 0.3 s after the release: while the screen is still waited for ([web]), or already
 * captured ([pressedAgain]). Either way it gets one `ACTION_DOWN` + `ACTION_CANCEL` on the trigger, once a screen, which
 * clears `:active` without a `click`, closing the menu, or focusing items.
 */
internal class HeaderOverflowTap(
    private val send: (MotionEvent) -> Unit,
    private val sleep: (Long) -> Unit = SystemClock::sleep,
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val holdMs: Long = HOLD_MS,
    private val recoverAfterMs: Long = RECOVER_AFTER_MS,
    private val onRecover: (String) -> Unit = {},
) {
    private var sent = false
    private var recovered = false
    private var lastX = 0f
    private var lastY = 0f
    private var stuckSince = 0L

    fun web(dump: JSONObject) {
        val trigger = dump.optJSONObject("overflowTap")
        if (trigger != null) {
            stuckSince = 0L
            val dpr = dump.getDouble("dpr")
            tap(
                (dump.getInt("viewX") + trigger.getDouble("x") * dpr).toFloat(),
                (dump.getInt("viewY") + trigger.getDouble("y") * dpr).toFloat(),
            )
            return
        }
        val reason = dump.optString("overflowReason")
        if (!sent || recovered || !isStuckPress(reason)) {
            stuckSince = 0L
            return
        }
        val t = now()
        if (stuckSince == 0L) {
            stuckSince = t
            return
        }
        if (t - stuckSince < recoverAfterMs) return
        recover(reason)
    }

    /**
     * Whether a capture between these [dumps] shows the button pressed, so it's none of the open menu. The first time, the
     * press is ended for the next capture. One that comes back after that stays, and is never captured.
     */
    fun pressedAgain(vararg dumps: JSONObject?): Boolean {
        val reason = dumps.firstNotNullOfOrNull { d -> d?.optString("overflowReason")?.takeIf(::isStuckPress) } ?: return false
        if (sent && !recovered && reason == ACTIVE) recover(reason)
        return true
    }

    private fun recover(reason: String) {
        recovered = true
        stuckSince = 0L
        onRecover(reason)
        cancel(lastX, lastY)
    }

    fun tap(x: Float, y: Float) {
        if (sent) return // Another poll can see the trigger before the popup opens.
        sent = true
        lastX = x
        lastY = y
        dispatchPair(x, y, MotionEvent.ACTION_UP)
    }

    private fun cancel(x: Float, y: Float) {
        dispatchPair(x, y, MotionEvent.ACTION_CANCEL)
    }

    private fun dispatchPair(x: Float, y: Float, endAction: Int) {
        val down = SystemClock.uptimeMillis()
        dispatch(down, down, MotionEvent.ACTION_DOWN, x, y)
        if (holdMs > 0L) sleep(holdMs)
        dispatch(down, SystemClock.uptimeMillis(), endAction, x, y)
    }

    private fun dispatch(downTime: Long, eventTime: Long, action: Int, x: Float, y: Float) {
        val event = MotionEvent.obtain(downTime, eventTime, action, x, y, 0)
        try {
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            send(event)
        } finally {
            event.recycle()
        }
    }

    companion object {
        const val HOLD_MS = 60L
        const val RECOVER_AFTER_MS = 1_500L

        private const val ACTIVE = "still :active"

        internal fun isStuckPress(reason: String): Boolean =
            reason == ACTIVE || reason.startsWith("fill not clear")
    }
}
