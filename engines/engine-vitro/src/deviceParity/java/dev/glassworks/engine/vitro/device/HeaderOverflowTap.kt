/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import org.json.JSONObject

/** One touch per overflow screen. Both Gecko and Android use the input source to decide whether to draw a focus ring. */
internal class HeaderOverflowTap(private val send: (MotionEvent) -> Unit) {
    private var sent = false

    fun web(dump: JSONObject) {
        val trigger = dump.optJSONObject("overflowTap") ?: return
        val dpr = dump.getDouble("dpr")
        tap(
            (dump.getInt("viewX") + trigger.getDouble("x") * dpr).toFloat(),
            (dump.getInt("viewY") + trigger.getDouble("y") * dpr).toFloat(),
        )
    }

    fun tap(x: Float, y: Float) {
        if (sent) return // Another poll can see the trigger before the popup opens.
        sent = true
        val down = SystemClock.uptimeMillis()
        for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            try {
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                send(event)
            } finally {
                event.recycle()
            }
        }
    }
}
