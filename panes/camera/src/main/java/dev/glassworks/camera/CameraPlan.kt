/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.camera

/**
 * What the camera pane runs now. [detect]: the motion detector, for the screen and the ONVIF events.
 * [feedScreen]: its readings go to the screen policy, because the device has no presence sensor of its
 * own that sees a person coming (a phone's proximity sensor sees a hand, #1922). [stream]: the RTSP and
 * ONVIF servers. Stills need nothing running: the camera entity asks for one when Home Assistant does,
 * and [CameraPolicy] decides if it may leave.
 */
data class CameraPlan(val detect: Boolean, val feedScreen: Boolean, val stream: Boolean) {
    companion object {
        val NOTHING = CameraPlan(detect = false, feedScreen = false, stream = false)

        /**
         * [permitted]: Android allows the camera. [roomSensor]: the frame's own presence sensor is on this
         * device and sees a person coming ([dev.glassworks.screen.PresenceSource.seesRoom]), so the screen doesn't
         * use the camera (the approved design). A phone's proximity sensor isn't one: the camera feeds the screen
         * beside it (#1922). [signedIn]: the stream has
         * a username and password; there is no default. [streams]: the camera can feed the encoder ([StreamFit]).
         */
        fun of(policy: CameraPolicy, permitted: Boolean, roomSensor: Boolean, signedIn: Boolean, streams: Boolean): CameraPlan {
            if (!permitted || policy.privacy) return NOTHING
            val stream = policy.streamMayRun && signedIn && streams
            return CameraPlan(detect = !roomSensor || stream, feedScreen = !roomSensor, stream = stream)
        }
    }
}
