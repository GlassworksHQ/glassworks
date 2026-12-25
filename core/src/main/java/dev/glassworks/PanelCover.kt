/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

/**
 * Whether something the person would see is in front of the dashboard ([PanelExtensions.attach]'s `covered`): one of
 * the panel's own layers (setup, the settings menu, joining a Thread network, the loading screen, a pane's card that
 * interrupts the idle screen), or another window, such as another app or a system dialog.
 *
 * Another window shows as the activity losing its window focus, but so does a display that went dark: Android stops
 * the activity when the screen turns off, on a timeout as much as when Home Assistant turns it off, and the window
 * reports no focus until it's back. So losing focus counts only while the screen is on. A shard's wake for a panel
 * that slept on its own, or shows its screensaver, is then a wake as a touch would be (#2489), while a screen Home
 * Assistant turned off is still refused by the screen policy ([dev.glassworks.screen.ScreenPolicy.wakeFor]).
 */
object PanelCover {
    /**
     * [screenOn]: the display is lit (Android's `PowerManager.isInteractive`). [windowFocus]: the activity's window has
     * the focus. [panelLayer]: one of the panel's own layers is in front.
     */
    fun covered(screenOn: Boolean, windowFocus: Boolean, panelLayer: Boolean): Boolean =
        panelLayer || (screenOn && !windowFocus)

    /**
     * [covered]'s `windowFocus`, for an activity whose window [has] it or is [due] it: Android resumes an activity a moment
     * before its window gets the focus back. That counts as having it for someone [arriving], or the dashboard would show
     * before the screensaver they're to find.
     */
    fun focus(has: Boolean, due: Boolean, arriving: Boolean): Boolean = has || due && arriving
}
