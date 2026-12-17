/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import dev.glassworks.engine.vitro.camera.CameraStreamFactories
import dev.glassworks.engine.vitro.camera.CameraStreamKind

/**
 * A two-way camera's screen (#2880): Vitro's page gets [CameraTalkProbe]'s WebRTC player, which can talk and never
 * plays, as a panel with engine-vitro-webrtc can talk. Only that screen: the device APK has no WebRTC player, and one
 * registered changes which stream every camera after it chooses. Close it in the screen's `finally`, so a screen that
 * fails halfway leaves no player for the next.
 */
object TalkPlayer {
    fun open(canTalk: Boolean): AutoCloseable {
        if (!canTalk) return AutoCloseable {}
        CameraStreamFactories.register(CameraStreamKind.WEB_RTC) { CameraTalkProbe.webRtc }
        return AutoCloseable { CameraStreamFactories.unregister(CameraStreamKind.WEB_RTC) }
    }
}
