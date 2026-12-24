/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import dev.glassworks.EdgeGlowOverlay
import dev.glassworks.VoiceOverlay

/**
 * One "a voice run is on screen" signal from both Assist looks (#691): the orb and the edge glow each report their
 * own, and [out] hears true while either shows and false once neither does. The timers hold a voice-set timer while
 * it is true, so a switch of look mid-run (one look coming, the other going) doesn't let them go early. Main thread.
 */
class VoiceShowing(private val onReveal: () -> Unit = {}, private val out: (Boolean) -> Unit) {
    private var orb = false
    private var glow = false

    fun orb(showing: Boolean) { orb = showing; send() }

    fun glow(showing: Boolean) { glow = showing; send() }

    private fun send() = out(orb || glow)

    /** Compare both looks together so changing the look mid-run doesn't reveal the same run again. */
    fun update(voice: VoiceOverlay, spark: EdgeGlowOverlay, ui: VoiceUi, enabled: Boolean, edge: Boolean) {
        val wasShowing = orb || glow
        voice.update(ui, enabled && !edge)
        spark.update(ui, enabled && edge)
        if (!wasShowing && (orb || glow)) onReveal()
    }
}
