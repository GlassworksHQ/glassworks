/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import dev.glassworks.engine.vitro.camera.CameraMicrophone
import dev.glassworks.engine.vitro.camera.CameraStream
import dev.glassworks.engine.vitro.camera.CameraStreamFactory
import dev.glassworks.engine.vitro.camera.CameraStreamKind

/**
 * A Talk case (#2880, `more_info_camera_talk`): the microphone state Vitro's camera sheet is told
 * (`CameraTalkRow.probeMicrophone`), as HA's dialog is sent `ha-camera-player`'s `microphone-changed`, at the meter's
 * pinned level, as HA's `--microphone-level` is set (lib/camera-talk.mjs). The host harness and the device run share it.
 */
object CameraTalkProbe {
    /** The meter's level for `on`; lib/camera-talk.mjs sets HA's `--microphone-level` to the same. */
    const val LEVEL = .5f

    /** The microphone states a case names, in HA's words (`WebRtcMicrophoneState`). */
    val STATES = listOf("off", "connecting", "on")

    fun state(name: String): CameraMicrophone.State = when (name) {
        "off" -> CameraMicrophone.State.OFF
        "connecting" -> CameraMicrophone.State.CONNECTING
        "on" -> CameraMicrophone.State.ON
        else -> error("`more_info_camera_talk` is one of $STATES, not $name")
    }

    fun level(name: String): Float = if (name == "on") LEVEL else 0f

    /**
     * The WebRTC player a Talk case gives Vitro: one that can talk, so the sheet keeps a two-way camera's dialog (as a
     * panel with engine-vitro-webrtc does), but never plays or opens a microphone. The fake's camera offers HLS only, so
     * nothing asks it for a stream; if something did, the sheet would hand off (no Talk player) and the case fail.
     */
    val webRtc: CameraStreamFactory = object : CameraStreamFactory {
        override val supportsTalk = true
        override fun createForTalk(entityId: String): CameraStream? = null
        override fun create(entityId: String, kind: CameraStreamKind): CameraStream? = null
    }
}
