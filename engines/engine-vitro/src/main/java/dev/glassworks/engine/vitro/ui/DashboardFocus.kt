/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
import android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
import android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
import android.view.ViewGroup
import android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS
import android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
import dev.glassworks.engine.vitro.panels.nativePanel

/**
 * Keep keyboard and TalkBack focus off the page behind a modal drawer, menu or More Info sheet ([block]), and behind an
 * open pop-up ([PopUpHost]), which itself stays reachable until one of those is over it.
 */
internal fun VitroView.blockDashboardFocus(block: Boolean) {
    val under = block || popUps.sheet != null
    val mode = if (under) FOCUS_BLOCK_DESCENDANTS else FOCUS_AFTER_DESCENDANTS
    val a11y = if (under) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else IMPORTANT_FOR_ACCESSIBILITY_AUTO
    // The page's parts: its backdrop, cards, pinned cards and status text, and a native History or Logbook panel.
    for (v in insetViews + listOfNotNull(nativePanel)) {
        (v as? ViewGroup)?.descendantFocusability = mode
        v.importantForAccessibility = a11y
    }
    popUps.cover(block)
    val coverDock = under && !sidebar.open
    sidebar.descendantFocusability = if (coverDock) FOCUS_BLOCK_DESCENDANTS else FOCUS_AFTER_DESCENDANTS
    sidebar.importantForAccessibility = if (coverDock) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else IMPORTANT_FOR_ACCESSIBILITY_NO
    idlePreparer.onScreenStateChanged()
}
