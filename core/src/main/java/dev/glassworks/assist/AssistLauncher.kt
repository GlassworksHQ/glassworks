/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import android.app.Activity
import dev.glassworks.pane.CantRun
import dev.glassworks.pane.PaneDefinition

/** Optional capability of the frame's Assist pane. False requests HA's own dialog. */
interface AssistLauncher {
    fun openAssist(activity: Activity, startListening: Boolean, typeInstead: () -> Unit): Boolean
    fun closeAssistPrompt()
    /**
     * Pause voice for a camera. On dismissal, failure or setActive(false) (including activity pause),
     * stop the camera recorder before invoking the returned release function. Release pending requests too.
     */
    fun acquireCameraMicrophone(ready: (Boolean) -> Unit): () -> Unit

    companion object {
        internal fun acquireForCamera(
            acquire: ((Boolean) -> Unit) -> () -> Unit, valid: () -> Boolean, ready: (Boolean) -> Unit,
        ): () -> Unit = acquire { released -> ready(released && valid()) }

        /** Definitions outlive a device run. A missing instance alone can mean deferred startup or teardown. */
        internal fun canTalkWithoutPane(definitions: List<PaneDefinition>): Boolean =
            definitions.none { it.id == "assist" && it !is CantRun }

        // Readable even before the device shell has built its panes.
        const val KEY_MIC_MUTED = "mic_muted"
    }
}
