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
 * States and the connection keep going. Photos leave dashboard feeds and web cards running. Blackout pauses them.
 * An open sheet keeps the cards drawing and its own player running.
 * A hidden camera's More Info mutes playback and ends Talk even when the video stays live. Main thread.
 */
internal class DashboardCover(private val owner: VitroView) {
    var covered = false
        private set

    /** The panel sleeps by drawing black over the page ([dev.glassworks.engine.Page.setDark]). */
    var dark = false
        private set

    // The wake gesture uncovers the page on touch down. The black layer keeps the gesture until finger up.
    var mediaAsleep = false
        private set

    // Only attached feeds and web cards listen. Nothing searches cached dashboard trees on sleep or wake.
    private val media = mutableSetOf<Media>()

    class Media(val refresh: () -> Unit) {
        private var cover: DashboardCover? = null
        val asleep get() = cover?.mediaAsleep == true

        fun attach(owner: VitroView?) {
            cover = owner?.cover
            cover?.media?.add(this)
        }

        fun detach() {
            cover?.media?.remove(this)
            cover = null
        }
    }

    private fun sleepMedia(asleep: Boolean) {
        if (mediaAsleep == asleep) return
        mediaAsleep = asleep
        // Closing a stream can detach a view.
        for (item in media.toList()) if (item in media) item.refresh()
    }

    /** Something opened over the dashboard that people use before they're back on it: a dialog, a pop-up, a menu, the drawer. */
    var onDialog: (Boolean) -> Unit = {}
    private var native = false
    private var said = false

    /** Home Assistant's own page is in front, with a dialog of its own open. */
    var webDialog = false
        set(value) { field = value; sayDialog() }

    fun dialogs(open: Boolean) { native = open; sayDialog() }

    private fun sayDialog() {
        val open = native || webDialog
        if (said == open) return
        said = open
        onDialog(open)
    }

    /** True while HA's Assist dialog covers the dashboard ([dev.glassworks.engine.vitro.AssistDialog]). */
    var assistCovering = false
        set(value) {
            if (field == value) return
            field = value
            notifyHidden()
            owner.updateCamerasCovered()
            owner.idlePreparer.onScreenStateChanged()
        }

    /** Whether the camera controls are hidden, each time a cover comes or goes. */
    var onHidden: (Boolean) -> Unit = {}

    /** The screensaver or Assist is over the dashboard, or the screen is off. */
    val hides: Boolean get() = covered || dark || assistCovering

    private fun notifyHidden() {
        onHidden(hides)
        owner.followWaitingLayouts()
    }

    fun setDark(dark: Boolean) {
        if (this.dark == dark && mediaAsleep == dark) return
        this.dark = dark
        notifyHidden()
        sleepMedia(dark)
        OpenWindows.follow(owner)
        owner.keptViews.covered(covered || dark)
        owner.popUps.onVisibilityChanged()
        owner.idlePreparer.onScreenStateChanged()
    }

    /** The native cards wait now. */
    val resting: Boolean get() = covered && !owner.sheetOpen

    fun set(covered: Boolean) {
        if (this.covered == covered) return
        this.covered = covered
        notifyHidden()
        // They're over the screensaver, whatever is open under it.
        OpenWindows.follow(owner)
        // As the screensaver goes everything is there in full, what a time condition shows or hides too: no fade is left to see.
        HaMotion.settled {
            owner.updateCardsHidden()
            owner.followPeriodicChecks()
        }
        // Apply the latest entity pictures before restarting their feeds.
        if (!covered) sleepMedia(false)
        owner.keptViews.covered(covered || dark)
        owner.popUps.onVisibilityChanged()
        owner.idlePreparer.onScreenStateChanged()
    }
}

/** More Info or a Bubble Card pop-up is open over the dashboard. */
internal val VitroView.sheetOpen: Boolean get() = openSheet != null || popUps.sheet != null

/** Whether someone can see the native cards: the dashboard has the page, the activity is in front, nothing covers them. */
internal val VitroView.nativeShown: Boolean get() = dashboardShown && activityShown && !cover.resting
