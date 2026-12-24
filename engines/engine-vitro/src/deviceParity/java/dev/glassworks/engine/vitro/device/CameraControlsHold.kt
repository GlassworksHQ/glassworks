/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.view.View
import dev.glassworks.engine.vitro.cards.CameraPlayerOverlay
import dev.glassworks.engine.vitro.cards.CameraStreamBadge

/**
 * Vitro's side of a capture's camera controls (#2930), as the web probe settles HA's camera player overlay (#2940): every
 * camera's controls (its stream badge, and through it the fullscreen and zoom buttons) hidden for the capture and held
 * so until the screen is done, whatever its last stream status change was and whatever comes during the capture. A
 * badge shown because its stream is still connecting or upgrading stays shown, as HA's does. Main thread.
 */
internal object CameraControlsHold {
    /**
     * Holds every camera badge in [views] hidden, or with [zoomed] up, over a picture zoomed as two taps in its middle do
     * (`more_info_camera_zoom`, #2424); closing lets them go.
     */
    fun hold(views: Sequence<View>, zoomed: Boolean = false): AutoCloseable {
        val all = views.toList()
        val badges = all.filterIsInstance<CameraStreamBadge>()
        if (zoomed) for (o in all.filterIsInstance<CameraPlayerOverlay>()) o.zoomMiddle()
        for (b in badges) {
            b.captureShows = zoomed
            b.captureHold = true
        }
        return AutoCloseable {
            for (b in badges) {
                b.captureHold = false
                b.captureShows = false
            }
        }
    }
}
