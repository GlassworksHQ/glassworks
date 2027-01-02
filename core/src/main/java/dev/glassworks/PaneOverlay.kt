/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.app.Activity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout

/**
 * A pane's layer over the dashboard in the app's activity: the voice overlay, the timers, the notifications,
 * the camera's privacy dot. The app builds them ([AppParts.overlays]); the activity adds them in that order
 * and tells them about the screen, Back and its end.
 */
interface PaneOverlay {
    /** The layer's view once built, or null while an on-demand layer has nothing to show yet. */
    val view: View?

    /** How the activity lays [view] out in its full-screen frame. */
    val layoutParams: FrameLayout.LayoutParams

    /** Above the settings menu and the Thread join screen, never covered (the camera's privacy dot). */
    val aboveMenus: Boolean get() = false

    /**
     * Gives an on-demand layer the activity's hook to add its [view] at its declared position when it is first built.
     * Main thread.
     */
    fun attach(mount: (View, FrameLayout.LayoutParams) -> Unit) {}

    /** The screen's state changed (on, off, dimmed). Main thread. */
    fun screenChanged() {}

    /**
     * Something under this layer must be seen and answered now: a shard's urgent [card] (a call), a notification's [view].
     * One that covers it steps aside until it's gone, and then comes back as it was. A video pauses meanwhile. Main thread.
     */
    fun makeRoom(card: Boolean, view: Boolean) {}

    /** Back was pressed: true if this layer closed something of its own. Main thread. */
    fun back(): Boolean = false

    /** The activity is going away: let go of what the layer listens to. Main thread. */
    fun destroy() {}
}

/** A [PaneOverlay.view] that can have the whole screen: a finished timer, Assist, the video player, a notification's view. */
interface CoversScreen {
    /** It has the whole screen now. One that is only fading out has let go of it. Main thread. */
    val coversScreen: Boolean

    /** It takes every touch now, on its way out too. Nothing under it can be read, focused or hear a key then ([TopLayer]). Main thread. */
    val hidesBehind: Boolean get() = false

    /** A key pressed while it's the topmost one, and its release: true if it's for this layer. Main thread. */
    fun takesKey(event: KeyEvent): Boolean = false
}

/** What the activity gives the overlays the app builds for it. */
interface OverlayHost {
    val activity: Activity

    /** Shows a Home Assistant view full screen in the page, or goes back to the dashboard with null. Main thread. */
    fun openInPage(url: String?)

    /**
     * Where the page sits: in [area] (px, in the activity's window), or full screen with null. A
     * notification's half-screen view (#230) shrinks the page into its dialog. Main thread.
     */
    fun placePage(area: android.graphics.Rect?) {}

    /** A layer's control lies over the page's bottom edge at [area], or none does any more ([dev.glassworks.engine.Page.setBottomCover]). Main thread. */
    fun coverBottom(area: android.graphics.Rect?) {}

    /** A still picture of the page as it is now, or null ([dev.glassworks.engine.Page.capture]). Main thread. */
    fun capturePage(done: (android.graphics.Bitmap?) -> Unit) = done(null)

    /**
     * Draws a dashboard view beside the page, to place in the layer ([dev.glassworks.engine.Page.openBlock]): a
     * notification's card. Null when the page can't, as the browser engine's. Main thread.
     */
    fun openBlock(
        block: dev.glassworks.engine.ViewBlock,
        done: (view: View?, problem: dev.glassworks.engine.ViewProblem?) -> Unit,
    ): AutoCloseable? = null

    /** Closes the settings menu if it is open. Main thread. */
    fun hideMenu()

    /** A layer took the whole screen or gave it back ([CoversScreen]), without [hideMenu]. Main thread. */
    fun layersChanged() {}

    /** Opens More Info of [entityId] in the page, over whatever shows (a live activity's badge). Main thread. */
    fun openMoreInfo(entityId: String) {}

    /**
     * A tap on a layer opened something, which counts as activity where the touch didn't: on what it draws over the
     * screensaver ([IdleInterruption.takesTouchOverIdle]). Main thread.
     */
    fun userActivity() {}

    /** Runs [block] on the main thread. */
    fun post(block: () -> Unit)
}
