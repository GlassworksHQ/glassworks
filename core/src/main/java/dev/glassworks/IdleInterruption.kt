/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

/**
 * A pane's layer that takes the dashboard, or a good part of it, for a while without keeping the screensaver away: the voice
 * overlay, a video. What setup left to ask waits meanwhile ([dev.glassworks.setup.DashboardNotes]).
 */
interface OverDashboard {
    val overDashboard: Boolean
}

/** Implemented by pane layers whose container can stay visible even when it has nothing to show. */
interface IdleInterruption {
    val interruptsIdle: Boolean

    /**
     * Whether the point ([x], [y], in the window) is on something this layer draws over the screensaver without
     * interrupting it, such as a live badge: a touch there is that thing's, and the screensaver keeps running.
     */
    fun takesTouchOverIdle(x: Float, y: Float): Boolean = false
}
