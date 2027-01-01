/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.content.Context
import android.content.Intent
import android.view.View
import dev.glassworks.engine.SidebarLive
import dev.glassworks.ui.OverlayLook

/**
 * Glassworks Pocket's own updates, as the rest of Pocket sees them. The GitHub builds have them (src/selfUpdate,
 * [PocketUpdatingFactory]). The Google Play build has none of it: Play's policy bans an app installing its updates, so
 * that build doesn't compile a line of it. Main thread.
 */
internal interface PocketUpdating {

    /** What Pocket is to it while it's in front of someone. */
    interface Front {
        /** Opens one of Android's screens. False if it can't. */
        fun start(intent: Intent): Boolean

        /** The open home's id and the page someone has in front of them, to go on at after the update. */
        fun page(): Pair<String, String>?

        /** Shows Pocket's settings, where the update says what it needs. */
        fun settings()

        /** An update came or went: the sidebar's rows are others now. */
        fun rows()
    }

    /** The dashboard is drawn: from now on it's looked for a newer version, when that's due and someone has it in front of them. */
    fun shown()

    /** [front] is in front of someone, until [paused]. */
    fun resumed(front: Front)
    fun paused(front: Front)

    /** What the sidebar says while there's a newer version, or null. */
    val news: SidebarLive?

    /** Someone tapped [news]: does it, or shows where it's asked first with [settings]. */
    fun tapped(settings: () -> Unit)

    /** There's something to say about an update: [card] goes first in the settings. */
    val calls: Boolean

    /** The update in Pocket's settings. */
    fun card(context: Context, look: OverlayLook): View

    /** The page the home [id] was at as this version was being installed, once. */
    fun takePage(id: String?): String?
}
