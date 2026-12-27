/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.camera.CameraStreamFactories
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import dev.glassworks.engine.vitro.GuardedHandler

/**
 * Every running feed hears of a player registered later ([CameraStreamFactories.watch]), on the main thread:
 * [CameraPlayers][dev.glassworks.engine.vitro.camera.CameraPlayers] looks a kind's player up each time, but a camera that already chose
 * without it would only choose again on its next event. Main thread.
 */
internal object CameraPlayerWatch {
    private var watching = false

    /** Tells [heard] of each such kind from now on, for as long as the process lives. Only the first call counts. */
    fun once(heard: (CameraStreamKind) -> Unit) {
        if (watching) return
        watching = true
        val main = GuardedHandler()
        CameraStreamFactories.watch { kind -> main.post { heard(kind) } }
    }
}
