/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import android.app.Activity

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
        // Readable even before the device shell has built its panes.
        const val KEY_MIC_MUTED = "mic_muted"
    }
}
