/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.graphics.PointF
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import org.json.JSONObject

/**
 * A case's `card_tap`: where on its card a finger taps once it has drawn, before the picture is taken
 * (`tools/vitro-parity/lib/cardtap.mjs` has the same arithmetic and checks the case). [x] is a share of the card's width;
 * its height is [y], a share of the card's, or [up], how far over its bottom in widths of the card.
 */
class CardTapStep(private val x: Float, private val y: Float?, private val up: Float) {
    fun point(left: Float, top: Float, width: Float, height: Float): PointF =
        PointF(left + width * x, if (y != null) top + height * y else top + height - width * up)

    /** The point on the screen, px, for [slot] of a screen's [dump]: a page's are CSS px in its view, Vitro's px on the screen. */
    fun onScreen(dump: JSONObject, slot: JSONObject): PointF {
        val page = dump.has("viewX")
        val s = if (page) dump.getDouble("dpr").toFloat() else 1f
        fun of(key: String) = slot.getDouble(key).toFloat() * s
        return point(of("x") + dump.optInt("viewX"), of("y") + dump.optInt("viewY"), of("w"), of("h"))
    }

    companion object {
        /** A page's answer to a tap: its hover, its script and what they draw. */
        const val SETTLE_MS = 700L

        fun of(tap: JSONObject): CardTapStep =
            CardTapStep(tap.getDouble("x").toFloat(), if (tap.has("y")) tap.getDouble("y").toFloat() else null, tap.optDouble("up", 0.0).toFloat())

        /** One finger down and up at [at], through [send]. */
        fun send(at: PointF, send: (MotionEvent) -> Unit) {
            val down = SystemClock.uptimeMillis()
            for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, at.x, at.y, 0)
                try {
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    send(event)
                } finally {
                    event.recycle()
                }
            }
        }
    }
}
