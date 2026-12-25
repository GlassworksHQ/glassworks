/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.camera.CameraSlot
import dev.glassworks.engine.vitro.camera.CameraStream

/**
 * The sound of a [LiveCameraFeed]'s streams (#2347). Only a two-way camera's More Info opts in ([onSound]), as it's the only
 * one that plays any: everything else stays silent. Main thread.
 */
internal class CameraFeedSound {
    private var streams: List<Pair<CameraStream, Boolean>> = emptyList()
    private var twoWay = false

    /** Whether the stream that shows has sound, each time that may have changed. */
    var onSound: ((hasSound: Boolean) -> Unit)? = null

    /** Silences the stream that shows, and any that takes its place. */
    var muted = false
        set(value) {
            field = value
            apply()
        }

    /**
     * The feed's streams now, and which one shows. [twoWay] is null while Home Assistant's answer is asked for again after a
     * reconnect: a stream that plays on is heard meanwhile.
     */
    fun follow(slots: Collection<CameraSlot>, foreground: Boolean, twoWay: Boolean?) {
        if (onSound == null) return
        twoWay?.let { this.twoWay = foreground && it }
        streams = slots.map { it.stream to (it.frame.alpha > 0f) }
        apply()
    }

    fun listenTo(stream: CameraStream) {
        if (onSound != null) stream.sound?.onSound = ::apply
    }

    /** Only what shows is heard: one that loads beside it is silent. */
    private fun apply() {
        val told = onSound ?: return
        var has = false
        for ((stream, shows) in streams) {
            val sound = stream.sound ?: continue
            val heard = twoWay && shows
            sound.muted = muted || !heard
            if (heard) has = sound.hasSound
        }
        told(has)
    }
}
