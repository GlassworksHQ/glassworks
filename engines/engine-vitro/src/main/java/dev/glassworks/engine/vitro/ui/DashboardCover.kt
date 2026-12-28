/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.cards.HaMotion

/**
 * Whether the panel's screensaver hides [owner]'s dashboard (#3942). Nobody sees the native cards then, so they wait as
 * they do with the screen off: no live change is drawn and no clock ticks, and all are current again before [set] with
 * false returns, while the screensaver still covers them.
 *
 * Only drawing waits. States and the connection go on, and so do web cards and live cameras: a page may play a sound, and
 * a stopped one can show an empty frame as it comes back. An open sheet (More Info with its camera and Talk, a pop-up)
 * keeps the cards going too: someone left it open to watch it. Main thread.
 */
internal class DashboardCover(private val owner: VitroView) {
    var covered = false
        private set

    /** The panel sleeps by drawing black over the page ([dev.glassworks.engine.Page.setDark]). */
    var dark = false
        private set

    /** True while HA's Assist dialog covers the dashboard ([dev.glassworks.engine.vitro.AssistDialog]). */
    var assistCovering = false
        set(value) {
            if (field == value) return
            field = value
            owner.updateCamerasCovered()
            owner.idlePreparer.onScreenStateChanged()
        }

    /** Whether either hides the page, each time one of them comes or goes. */
    var onHidden: (Boolean) -> Unit = {}

    fun setDark(dark: Boolean) {
        if (this.dark == dark) return
        this.dark = dark
        onHidden(covered || dark)
        OpenWindows.follow(owner)
        owner.idlePreparer.onScreenStateChanged()
    }

    /** The native cards wait now. */
    val resting: Boolean get() = covered && !owner.sheetOpen

    fun set(covered: Boolean) {
        if (this.covered == covered) return
        this.covered = covered
        onHidden(covered || dark)
        // They're over the screensaver, whatever is open under it.
        OpenWindows.follow(owner)
        // As the screensaver goes everything is there in full, what a time condition shows or hides too: no fade is left to see.
        HaMotion.settled {
            owner.updateCardsHidden()
            owner.followPeriodicChecks()
        }
        owner.idlePreparer.onScreenStateChanged()
    }
}

/** More Info or a Bubble Card pop-up is open over the dashboard. */
internal val VitroView.sheetOpen: Boolean get() = openSheet != null || popUps.sheet != null

/** Whether someone can see the native cards: the dashboard has the page, the activity is in front, nothing covers them. */
internal val VitroView.nativeShown: Boolean get() = dashboardShown && activityShown && !cover.resting
