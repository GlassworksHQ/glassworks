/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

/**
 * Whether a Vitro capture waits for its islands again (DeviceParityRun), and until when, apart so a unit test on the
 * computer checks it too (src/deviceParity is in both source sets).
 *
 * The island wait counts the islands on screen when it starts. Cards can become islands after it (#1721: CI's
 * `b135-1`, a mini-media-player on a screen of its own after a crash split, had none when the wait started and two at
 * the capture, composited down to a line), and a wait that found none ended at once: the islands were captured before
 * they drew, on every draw of that screen. A capture whose dump shows islands the wait didn't count waits for them.
 */
object IslandRecheck {
    /** A slot of a dump: whether it holds islands, how many of them are shown, and the shown ones' page ids. */
    data class Slot(val island: Boolean, val shown: Int, val ids: List<String>)

    /**
     * The islands on screen as the island wait counts them, by their pages' ids: a slot whose islands are all hidden
     * has none, and one shown with no page (no island server: its placeholder) is counted by its slot (`#index`).
     */
    fun counted(slots: List<Slot>): Set<String> = slots.withIndex().flatMap { (k, s) ->
        if (!s.island || s.shown <= 0) emptyList() else s.ids.ifEmpty { listOf("#$k") }
    }.toSet()

    /**
     * Whether the [captured] screen shows islands the wait never counted ([waited], its last pass's [counted]): more of
     * them, or others (a card whose island was made anew has a new page id, though the count is the same).
     */
    fun waitAgain(waited: Set<String>, captured: List<Slot>): Boolean = !waited.containsAll(counted(captured))

    /**
     * When a wait again ends: by its own [maxWaitMs], and never past the screen's budget ([t0] + [timeoutMs]) less what
     * the capture after it keeps ([reserveMs]), as the first island wait. Null when that's already past: no time is left,
     * and what's undrawn is reported as before. Past the budget, the screen ran into the driver's watchdog
     * (device.mjs: 2 x budget + 60 s for both sides together), which stops it and draws it again.
     */
    fun deadline(now: Long, t0: Long, timeoutMs: Long, maxWaitMs: Long, reserveMs: Long): Long? =
        minOf(now + maxWaitMs, t0 + timeoutMs - reserveMs).takeIf { it > now }
}
