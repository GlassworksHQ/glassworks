/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pane

/**
 * A [Pane] that switches mains relays wired to the panel. The core shows a toggle for each while Home Assistant is
 * unreachable (#3524), so a light on the panel's own relay still has a switch. Home Assistant stays the way to switch
 * them the rest of the time: these are the pane's relay entities, not extra ones.
 */
interface LocalRelays {
    /** The relays the panel has now, in order; empty while none is known (no wall base). Any thread. */
    val localRelays: List<LocalRelay>
}

/** One relay of a [LocalRelays] pane. */
class LocalRelay(
    /** Its number, from 1, as in its entity's name. */
    val number: Int,
    /** On, off, or null when it can't be read. Never blocks: the pane's last reading. Any thread. */
    val on: () -> Boolean?,
    /** Switches it, exactly as Home Assistant's switch does. May block on the hardware, so never on the main thread. */
    val set: (Boolean) -> Unit,
)
