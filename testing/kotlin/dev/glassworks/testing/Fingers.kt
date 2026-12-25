/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.testing

import android.os.SystemClock
import android.view.MotionEvent

/** Several fingers on a screen, one after the other as they land, for [to]: a view's or a window's touch dispatch. 16 ms an event. */
class Fingers(private val to: (MotionEvent) -> Unit) {
    private class At(var x: Float, var y: Float)

    private val on = ArrayList<At>()
    private var began = 0L
    private var now = SystemClock.uptimeMillis()

    fun down(count: Int, x: Float = 300f, y: Float = 600f) = apply { repeat(count) { add(x + it * 90f, y + it * 30f) } }

    fun add(x: Float = 500f, y: Float = 700f) = apply {
        on += At(x, y)
        if (on.size == 1) { began = now; send(MotionEvent.ACTION_DOWN) } else send(MotionEvent.ACTION_POINTER_DOWN, on.size - 1)
    }

    /** All of them, in a few steps, to [dx] and [dy] px from where they are. */
    fun move(dx: Float, dy: Float, steps: Int = 1) = apply { repeat(steps) { each(FloatArray(on.size) { dx / steps }, FloatArray(on.size) { dy / steps }) } }

    fun each(dx: FloatArray, dy: FloatArray) = apply {
        on.forEachIndexed { i, f -> f.x += dx[i]; f.y += dy[i] }
        send(MotionEvent.ACTION_MOVE)
    }

    fun lift() = apply {
        while (on.size > 1) { send(MotionEvent.ACTION_POINTER_UP, on.size - 1); on.removeAt(on.size - 1) }
        send(MotionEvent.ACTION_UP)
        on.clear()
    }

    fun cancel() = apply { send(MotionEvent.ACTION_CANCEL); on.clear() }

    /** Android takes the last one back, as it does with the heel of a hand from 13 on (FLAG_CANCELED). */
    fun takeBack() = apply { send(MotionEvent.ACTION_POINTER_UP, on.size - 1, flags = 0x20); on.removeAt(on.size - 1) }

    private fun send(action: Int, index: Int = 0, flags: Int = 0) {
        now += 16
        val names = Array(on.size) { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val at = Array(on.size) { i -> MotionEvent.PointerCoords().apply { x = on[i].x; y = on[i].y; pressure = 1f; size = 1f } }
        val e = MotionEvent.obtain(began, now, action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), on.size, names, at, 0, 0, 1f, 1f, 0, 0, 0, flags)
        try { to(e) } finally { e.recycle() }
    }
}
