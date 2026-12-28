/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import dev.glassworks.VoiceOverlay

/**
 * Coordinates the single Assist overlay's visibility signal for the timers, edge lights, and screen policy, firing
 * [onReveal] once when a voice run comes onto the screen (to hide any open settings menu) without firing it again
 * mid-run. Main thread.
 */
class VoiceShowing(private val onReveal: () -> Unit = {}, private val out: (Boolean) -> Unit) {
    private var showing = false

    fun showing(now: Boolean) {
        if (now == showing) return
        val reveal = now && !showing
        showing = now
        out(now)
        if (reveal) onReveal()
    }

    /** Updates [voice]; [onReveal] fires through [showing] only on the false -> true transition. */
    fun update(voice: VoiceOverlay, ui: VoiceUi, enabled: Boolean) {
        voice.update(ui, enabled)
    }
}
