/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.screen

import android.content.Context

/**
 * The presence source [ScreenPolicy] reads: the frame's own sensor, and readings a pane offers for a
 * device whose sensor can't see a person coming (the camera pane, #117, #1922). Someone is near when
 * either says so: a phone's proximity sensor reads far all the time someone stands across the room, and
 * mustn't clear the camera's near. With no offers it is the frame's source unchanged. Main thread.
 */
class PresenceRelay(private val own: PresenceSource?) : PresenceSource {
    private var listener: ((Boolean, Float) -> Unit)? = null
    private var ownNear = false
    private var offeredNear = false

    /** Whether the frame's own sensor is on this device. */
    fun ownSensor(context: Context): Boolean = own?.available(context) == true

    /**
     * Whether the frame's own sensor is on this device and sees a person coming ([PresenceSource.seesRoom]). A pane
     * offers readings only when it isn't: a phone's proximity sensor sees a hand, so the camera watches beside it.
     */
    fun roomSensor(context: Context): Boolean = own?.seesRoom == true && ownSensor(context)

    /** A reading from a pane, for a device without a room sensor. Dropped while the policy isn't started. */
    fun offer(near: Boolean, raw: Float) {
        val l = listener ?: return
        offeredNear = near
        l(ownNear || offeredNear, raw)
    }

    override fun start(context: Context, onReading: (near: Boolean, raw: Float) -> Unit) {
        listener = onReading
        ownNear = false
        offeredNear = false
        own?.start(context) { near, raw ->
            ownNear = near
            onReading(ownNear || offeredNear, raw)
        }
    }

    override fun stop(context: Context) {
        listener = null
        ownNear = false
        offeredNear = false
        own?.stop(context)
    }

    override fun setRange(context: Context, metres: Float): String? = own?.setRange(context, metres)

    override fun available(context: Context): Boolean = true
}
