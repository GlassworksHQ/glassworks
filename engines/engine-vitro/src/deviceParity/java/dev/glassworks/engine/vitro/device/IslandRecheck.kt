/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

/**
 * Whether a Vitro capture waits for its islands again (DeviceParityRun), apart so a unit test on the computer checks it
 * too (src/deviceParity is in both source sets).
 *
 * The island wait counts the islands on screen when it starts. Cards can become islands after it (#1721: CI's
 * `b135-1`, a mini-media-player on a screen of its own after a crash split, had none when the wait started and two at
 * the capture, composited down to a line), and a wait that found none ended at once: the islands were captured before
 * they drew, on every draw of that screen. A capture whose dump shows islands the wait didn't count waits for them.
 */
object IslandRecheck {
    /** A slot of a capture's dump: whether it holds islands, and how many of them are shown. */
    data class Slot(val island: Boolean, val shown: Int)

    /** The island slots on screen, as the island wait counts them (a slot whose islands are all hidden has none). */
    fun shown(slots: List<Slot>): Int = slots.count { it.island && it.shown > 0 }

    /** Whether islands the wait never counted ([waited] when it ended) are on the [captured] screen. */
    fun waitAgain(waited: Int, captured: List<Slot>): Boolean = shown(captured) > waited
}
