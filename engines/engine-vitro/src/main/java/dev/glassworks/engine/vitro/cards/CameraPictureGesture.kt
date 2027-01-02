/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.MotionEvent
import android.view.ViewConfiguration
import dev.glassworks.engine.vitro.camera.CameraZoom
import kotlin.math.hypot

/** ha-camera-player.ts pointer handlers, using the previous and current pointer pair on each move. */
internal class CameraPictureGesture(
    private val density: Float,
    private val zoom: CameraZoom,
    private val tap: () -> Unit,
    /** False before 2026.12 (`HaChange.CAMERA_STREAM_STATE`): taps toggle controls without pinch, pan or double-tap zoom. */
    private val canZoom: () -> Boolean = { true },
    /** The zoom has changed: under a finger that's still there (true), or at once by two taps. */
    private val redraw: (held: Boolean) -> Unit,
) {
    private var startX = 0f
    private var startY = 0f
    private var x = 0f
    private var y = 0f
    private var distance = 0f
    private var multi = false
    private var lastTap = -1L
    private var tapX = 0f
    private var tapY = 0f

    fun handle(event: MotionEvent): Boolean {
        val count = event.pointerCount
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                multi = false
                startX = event.x
                startY = event.y
                x = startX
                y = startY
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                multi = true
                lastTap = -1L
                if (canZoom() && count == 2) pair(event, false)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!canZoom()) Unit
                else if (count == 2) pair(event, true)
                else if (count == 1 && zoom.scale > 1f) {
                    zoom.pan(event.x - x, event.y - y)
                    x = event.x
                    y = event.y
                    redraw(true)
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                distance = 0f
                val other = if (event.actionIndex == 0) 1 else 0
                x = event.getX(other)
                y = event.getY(other)
            }
            MotionEvent.ACTION_CANCEL -> lastTap = -1L
            MotionEvent.ACTION_UP -> {
                val quick = event.eventTime - event.downTime < 300
                if (!multi && quick && hypot(event.x - startX, event.y - startY) < 10 * density) {
                    val again = lastTap >= 0 && event.eventTime - lastTap <= ViewConfiguration.getDoubleTapTimeout() &&
                        hypot(event.x - tapX, event.y - tapY) < 10 * density
                    // HA's pointer-up toggles on both taps before the double-click zooms.
                    tap()
                    val zoomable = canZoom()
                    if (zoomable && again) {
                        zoom.zoomAt(if (zoom.scale > 1f) 1f else 2f, event.x, event.y)
                        redraw(false)
                        lastTap = -1L
                    } else if (zoomable) {
                        lastTap = event.eventTime
                        tapX = event.x
                        tapY = event.y
                    }
                } else lastTap = -1L
            }
        }
        return true
    }

    private fun pair(event: MotionEvent, move: Boolean) {
        val nextX = (event.x + event.getX(1)) / 2
        val nextY = (event.y + event.getY(1)) / 2
        val length = hypot(event.x - event.getX(1), event.y - event.getY(1))
        if (move && distance > 0f) {
            zoom.zoomAt(zoom.scale * length / distance, x, y)
            zoom.pan(nextX - x, nextY - y)
            redraw(true)
        }
        x = nextX
        y = nextY
        distance = length
    }
}
