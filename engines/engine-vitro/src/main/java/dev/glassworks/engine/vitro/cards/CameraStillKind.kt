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
 * Which player's picture a live camera's still stands in for, before the player draws and when it can't: a video's (WebRTC
 * and HLS alike) or MJPEG's. The card fits the still as that picture, so nothing moves when it comes. Main thread only.
 */
internal class CameraStillKind(
    private val ctx: VitroCardContext,
    private val preparation: CameraPreparation,
    private val still: View?,
    /** The kinds HA offers; null while it hasn't said. */
    private val offered: () -> List<CameraStreamKind>?,
) {
    private var chosen: CameraStreamKind? = null

    /**
     * The player last chosen. Before a choice, and where nothing can play at all, what the camera would play: a video for one
     * with streams, also while HA hasn't said which.
     */
    val now: CameraStreamKind
        get() {
            chosen?.takeIf { ctx.cameraPlayers != null }?.let { return it }
            if (!preparation.offersStream()) return CameraStreamKind.MJPEG
            val kinds = offered() ?: return CameraStreamKind.HLS
            return CameraStreamChoice.streams(kinds, null, null).first { it.visible }.kind
        }

    /** The feed runs [plan] now. */
    fun choose(plan: List<PlannedStream>) {
        val before = now
        chosen = plan.firstOrNull { it.visible }?.kind
        if (now != before) still?.requestLayout()
    }
}
