/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.device

/**
 * Who holds the speaker ([dev.glassworks.pane.PanelEvent.SpeakerClaimed]): an announcement, the assistant, a notification, a video, a shard.
 * Home Assistant's music pauses for the first of them and goes on after the last. What a person does with it meanwhile stands.
 * On one thread only, esphome-main.
 */
internal class SpeakerTurns(private val plays: () -> Boolean, private val pause: () -> Unit, private val resume: () -> Unit) {
    private val holders = HashSet<String>()
    private var goesOn = false

    fun claimed(owner: String, on: Boolean) {
        if (on) {
            holders += owner
            // At each claim, also one that's held already: music can have started since.
            if (plays()) { goesOn = true; pause() }
        } else if (holders.remove(owner) && holders.isEmpty() && goesOn) {
            goesOn = false
            resume()
        }
    }

    /** A person pressed Play, Pause or Stop, or picked something else: nothing comes back by itself. */
    fun byHand() { goesOn = false }
}
