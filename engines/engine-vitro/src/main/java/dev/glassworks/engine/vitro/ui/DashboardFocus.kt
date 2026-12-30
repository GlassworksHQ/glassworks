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

/** A dashboard camera view (`!foreground`) whose drawing pauses while a sheet or modal dialog covers it. */
internal interface DashboardCamera {
    fun setCoveredBySheet(covered: Boolean)
    fun recheckVisibility() {}
}

internal fun android.view.View.findVitroView(): VitroView? {
    var p = parent
    while (p is android.view.View) {
        if (p is VitroView) return p
        p = p.parent
    }
    return null
}

/** The enclosing Bubble pop-up while its slide-in animation is still moving its shell onto the screen, or null. */
internal fun android.view.View.openingPopUp(): dev.glassworks.engine.vitro.cards.BubblePopUpSheet? {
    var p = parent
    while (p is android.view.View) {
        if (p is dev.glassworks.engine.vitro.cards.BubblePopUpSheet) return p.takeIf { it.opening }
        p = p.parent
    }
    return null
}

/** Whether [this] will intersect a [screen]-px tall window once [popUp]'s slide-in `translationY` settles to 0. */
internal fun android.view.View.onScreenAfterPopUpSlide(popUp: dev.glassworks.engine.vitro.cards.BubblePopUpSheet, screen: Int): Boolean {
    val at = IntArray(2).also(::getLocationInWindow)
    val y = at[1] - popUp.shell.translationY
    return y < screen && y + height > 0
}

/** Rechecks on-screen visibility for cameras inside the open Bubble pop-up once its slide-in animation settles. */
internal fun VitroView.recheckPopUpCameras() {
    fun apply(root: android.view.View) {
        if (root is DashboardCamera) root.recheckVisibility()
        if (root is ViewGroup) for (i in 0 until root.childCount) apply(root.getChildAt(i))
    }
    popUps.content?.let(::apply)
}

/** Whether a sheet or modal dialog currently covers [v] on this dashboard (a pop-up doesn't cover its own cards). */
internal fun VitroView.isCoveredByOverlay(v: android.view.View): Boolean {
    val overlay = openSheet != null || cover.assistCovering || OpenWindows.hasModalDialog(this)
    if (overlay) return true
    if (popUps.sheet == null) return false
    val popup = popUps.content ?: return true
    var p: android.view.View? = v
    while (p != null) {
        if (p === popup) return false
        p = p.parent as? android.view.View
    }
    return true
}

/** Pauses or resumes drawing on `!foreground` dashboard cameras, marquees, and weather icons behind any open overlay. */
internal fun VitroView.updateCamerasCovered() {
    val overlay = openSheet != null || cover.assistCovering || OpenWindows.hasModalDialog(this)
    val dashboard = overlay || popUps.sheet != null || sidebar.open
    fun apply(root: android.view.View, covered: Boolean) {
        if (root is DashboardCamera) root.setCoveredBySheet(covered)
        if (root is dev.glassworks.engine.vitro.cards.BubbleTextLine) root.setCoveredByOverlay(covered)
        if (root is dev.glassworks.engine.vitro.cards.MeteoconView) root.setCoveredByOverlay(covered)
        if (root is ViewGroup) for (i in 0 until root.childCount) apply(root.getChildAt(i), covered)
    }
    viewCache.values.forEach { apply(it, dashboard) }
    viewCache.overlayFrames.values.forEach { apply(it, dashboard) }
    (popUps.sheet ?: popUps.content)?.let { apply(it, overlay) }
}

private fun settleRipples(v: android.view.View) {
    if (v.visibility != android.view.View.VISIBLE) return
    val fg = v.foreground
    if (fg is dev.glassworks.engine.vitro.cards.HaRipple && fg.drawable != null) {
        if (v.isPressed) v.isPressed = false
        fg.cancelAnimation()
    }
    if (v is ViewGroup) for (i in 0 until v.childCount) settleRipples(v.getChildAt(i))
}

/**
 * Keep keyboard and TalkBack focus off the page behind a modal drawer, menu or More Info sheet ([block]), and behind an
 * open pop-up ([PopUpHost]), which itself stays reachable until one of those is over it.
 */
internal fun VitroView.blockDashboardFocus(block: Boolean) {
    val under = block || popUps.sheet != null
    val panel = nativePanel
    for (v in insetViews + listOfNotNull(panel)) {
        val hidden = under || (panel != null && v !== panel)
        (v as? ViewGroup)?.descendantFocusability = if (hidden) FOCUS_BLOCK_DESCENDANTS else FOCUS_AFTER_DESCENDANTS
        v.importantForAccessibility = when {
            hidden -> IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            v === panel -> IMPORTANT_FOR_ACCESSIBILITY_NO // The overlay catches taps. Only its controls take focus.
            else -> IMPORTANT_FOR_ACCESSIBILITY_AUTO
        }
    }
    popUps.cover(block)
    val coverDock = under && !sidebar.open
    sidebar.descendantFocusability = if (coverDock) FOCUS_BLOCK_DESCENDANTS else FOCUS_AFTER_DESCENDANTS
    sidebar.importantForAccessibility = if (coverDock) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else IMPORTANT_FOR_ACCESSIBILITY_NO
    idlePreparer.onScreenStateChanged()
    updateCamerasCovered()
    if (under) settleRipples(shell)
}

/**
 * Removes every More Info sheet that's closed or closing and sets the dashboard's focus and TalkBack state from
 * whether a live sheet is still open. Safe to run any number of times.
 */
internal fun VitroView.tidyMoreInfo() {
    if (moreInfo?.isDismissed == true) moreInfo = null
    for (i in childCount - 1 downTo 0) {
        val child = getChildAt(i)
        if (child is dev.glassworks.engine.vitro.cards.MoreInfoSheet && child !== moreInfo && child.isDismissed) removeViewAt(i)
    }
    blockDashboardFocus(moreInfo != null)
}
