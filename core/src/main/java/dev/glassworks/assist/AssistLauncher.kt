/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import android.app.Activity
import dev.glassworks.i18n.Catalog
import dev.glassworks.pane.CantRun
import dev.glassworks.pane.PaneDefinition
import dev.glassworks.ui.panelMessage

/** Optional capability of the frame's Assist pane. False requests HA's own dialog. */
interface AssistLauncher {
    fun openAssist(activity: Activity, startListening: Boolean, typeInstead: () -> Unit): Boolean
    fun closeAssistPrompt()
    /**
     * Pause voice for a camera. On dismissal, failure or setActive(false) (including activity pause),
     * stop the camera recorder before invoking the returned release function. Release pending requests too.
     * Stopping the Assist pane revokes a grant. Supply [revoked] to be notified on main and keep
     * a restarting voice input muted until the camera has stopped recording and called release.
     */
    fun acquireCameraMicrophone(revoked: (() -> Unit)? = null, ready: (Boolean) -> Unit): () -> Unit

    companion object {
        private val panelText = Catalog("panel")
        val mutedText: String get() = panelText("assist.muted")

        /** Vitro can reject a muted request before a pane is running. */
        fun showMuted(activity: Activity) = activity.panelMessage(mutedText, short = true)

        internal fun acquireForCamera(
            acquire: ((Boolean) -> Unit) -> () -> Unit, valid: () -> Boolean, ready: (Boolean) -> Unit,
        ): () -> Unit {
            // An idle pane can answer inline. Wait for its release handle before forwarding the result.
            var release: (() -> Unit)? = null
            var immediate: Boolean? = null
            fun finish(granted: Boolean) {
                val accepted = granted && valid()
                if (granted && !accepted) {
                    release?.invoke()
                    release = null
                }
                ready(accepted)
            }
            release = acquire { granted ->
                if (release == null) immediate = granted else finish(granted)
            }
            immediate?.let(::finish)
            return { release?.invoke(); release = null }
        }

        /** Definitions outlive a device run. A missing instance alone can mean deferred startup or teardown. */
        internal fun canTalkWithoutPane(definitions: List<PaneDefinition>): Boolean =
            definitions.none { it.id == "assist" && it !is CantRun }

        // Readable even before the device shell has built its panes.
        const val KEY_MIC_MUTED = "mic_muted"
    }
}
