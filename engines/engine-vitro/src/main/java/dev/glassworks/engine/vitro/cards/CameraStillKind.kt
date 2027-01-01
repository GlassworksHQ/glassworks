/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import dev.glassworks.engine.vitro.camera.CameraStreamChoice
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import dev.glassworks.engine.vitro.camera.PlannedStream
import dev.glassworks.engine.vitro.ui.VitroCardContext

/**
 * Which player's picture a live camera's card shows, or its still stands in for before the player draws and when it can't:
 * a video's (WebRTC and HLS alike) or MJPEG's. The card fits the still as that picture, so nothing moves when it comes.
 *
 * MJPEG that plays only until the video can is shown as the video, so nothing moves when it comes: every video slot is taken
 * (Home Assistant has no such limit and shows the video throughout), the panel's WebRTC is still getting ready, or Home
 * Assistant didn't answer which streams the camera has and is asked again. Once the camera's video failed it's MJPEG's
 * until a video draws: a try in between ([CameraVideoRetry]) moves nothing. Main thread only.
 */
internal class CameraStillKind(
    private val ctx: VitroCardContext,
    private val preparation: CameraPreparation,
    private val still: View?,
    /** The kinds HA offers; null while it hasn't said. */
    private val offered: () -> List<CameraStreamKind>?,
) {
    private var chosen: CameraStreamKind? = null
    private var videoFailed = false

    /**
     * The player last chosen, or the video one waits for. Before a choice, and where nothing can play at all, what the camera would play: a video for one
     * with streams, also while HA hasn't said which.
     */
    val now: CameraStreamKind
        get() {
            chosen?.takeIf { ctx.cameraPlayers != null }?.let { return it }
            if (!preparation.offersStream()) return CameraStreamKind.MJPEG
            val kinds = offered() ?: return CameraStreamKind.HLS
            return CameraStreamChoice.streams(kinds, null, null).first { it.visible }.kind
        }

    /** A new run: what failed in the last one says nothing any more. */
    fun reset() { videoFailed = false }

    /**
     * The feed runs [plan] now, until the video can play ([videoComes]) or as the camera's own. [video]: a video shows a
     * picture (true), the camera's video failed (false), or neither.
     */
    fun choose(plan: List<PlannedStream>, videoComes: Boolean, video: Boolean?) {
        val before = now
        if (video != null) videoFailed = !video
        chosen = if (videoFailed) CameraStreamKind.MJPEG else if (videoComes) CameraStreamKind.HLS else plan.firstOrNull { it.visible }?.kind
        if (now != before) still?.requestLayout()
    }
}
