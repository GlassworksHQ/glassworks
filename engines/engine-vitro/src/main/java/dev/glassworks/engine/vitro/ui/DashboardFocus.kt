/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.annotation.TargetApi
import android.content.Context
import android.graphics.Rect
import android.graphics.Region
import android.os.Build
import android.os.SystemClock
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
import android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
import android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
import android.view.ViewGroup
import android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS
import android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
import android.view.ViewParent
import android.webkit.WebView
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.IslandCard
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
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

/** An open pop-up is over the page's cards, or a native panel that nothing of them shows through. */
private val VitroView.pageCovered: Boolean get() = popUps.sheet != null || nativePanel?.hidesPage == true

/** Whether a sheet, modal dialog or native panel currently covers [v] on this dashboard (a pop-up doesn't cover its own cards). */
internal fun VitroView.isCoveredByOverlay(v: android.view.View): Boolean {
    val overlay = openSheet != null || cover.assistCovering || OpenWindows.hasModalDialog(this)
    if (overlay) return true
    if (!pageCovered) return false
    val popup = popUps.sheet ?: popUps.content ?: return true
    var p: android.view.View? = v
    while (p != null) {
        if (p === popup) return false
        p = p.parent as? android.view.View
    }
    return true
}

/** Pauses or resumes drawing on `!foreground` dashboard cameras behind any open sheet, pop-up, modal dialog or native panel. */
internal fun VitroView.updateCamerasCovered() {
    val overlay = openSheet != null || cover.assistCovering || OpenWindows.hasModalDialog(this)
    val dashboard = overlay || pageCovered
    fun apply(root: android.view.View, covered: Boolean) {
        if (root is DashboardCamera) root.setCoveredBySheet(covered)
        if (root is ViewGroup) for (i in 0 until root.childCount) apply(root.getChildAt(i), covered)
    }
    viewCache.values.forEach { apply(it, dashboard) }
    viewCache.overlayFrames.values.forEach { apply(it, dashboard) }
    (popUps.sheet ?: popUps.content)?.let { apply(it, overlay) }
    cover.dialogs(overlay || popUps.sheet != null || sidebar.open || header.menu.open)
}

/** Ends the ripple of the tap that opened what covers the page: each of its frames would draw the page's whole layer again. */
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
    updateShellLayer()
    session?.stateDraws?.let { draws ->
        draws.hold = { moreInfo?.isEntering == true }
        moreInfo?.onEnterEnd = {
            if (isAttachedToWindow) draws.releaseHoldBehind { postOnAnimation(it) } else draws.releaseHold()
        }
        if (!block) draws.releaseHold()
    }
    // Off its layer, the page is drawn again in each frame anyway: there a ripple runs out, as in Home Assistant.
    if (shell.layerType == View.LAYER_TYPE_HARDWARE) {
        settleRipples(shell)
        dev.glassworks.engine.vitro.cards.HaMotion.settleUnder(shell)
    }
}

private const val MAX_SHELL_LAYER_PIXELS = 2_073_600L

/**
 * Dashboard shell container under modal overlays ([VitroView.shell]). Skips [gatherTransparentRegion] walks when an
 * overlay surface sits above it, and tracks descendant redraw bursts while hardware-layered so a rapidly updating
 * dashboard (≥ 4 distinct redraw frames/sec, e.g. 5 Hz live sensors or a smooth analog seconds hand) drops the
 * full-screen shell FBO instead of re-rasterizing it on every tick.
 */
internal class ShellLayout(
    context: Context,
    private val surfaces: DashboardSurfaces,
) : LinearLayout(context) {
    init { orientation = VERTICAL }

    /** True once the current modal cover saw ≥ [BUSY_REDRAWS] distinct redraw frames within [BUSY_WINDOW_MS], or memory ran low. */
    internal var layerBusy = false
        private set

    private var windowStartMs = 0L
    private var lastRedrawMs = 0L
    private var redrawCount = 0

    internal fun resetLayerGuard() {
        layerBusy = false
        windowStartMs = 0L
        lastRedrawMs = 0L
        redrawCount = 0
    }

    private fun noteChildInvalidation() {
        if (layerType != LAYER_TYPE_HARDWARE || layerBusy) return
        val now = SystemClock.uptimeMillis()
        // Collapse multiple cards invalidating in the same frame/burst into one redraw.
        if (redrawCount > 0 && now - lastRedrawMs < REDRAW_COALESCE_MS) return
        lastRedrawMs = now
        if (redrawCount == 0 || now - windowStartMs >= BUSY_WINDOW_MS) {
            windowStartMs = now
            redrawCount = 1
        } else if (++redrawCount >= BUSY_REDRAWS && now - windowStartMs >= BUSY_MIN_SPAN_MS) {
            dropLayer()
        }
    }

    /** Gives the layer back until the next time something covers the page: it's busy, or Android is low on memory. */
    internal fun dropLayer() {
        if (layerType != LAYER_TYPE_HARDWARE) return
        layerBusy = true
        setLayerType(LAYER_TYPE_NONE, null)
    }

    @TargetApi(Build.VERSION_CODES.O)
    override fun onDescendantInvalidated(child: View, target: View) {
        super.onDescendantInvalidated(child, target)
        noteChildInvalidation()
    }

    @Deprecated("ViewGroup's, deprecated in API 26, where onDescendantInvalidated takes over")
    override fun invalidateChildInParent(location: IntArray, dirty: Rect): ViewParent? {
        noteChildInvalidation()
        return super.invalidateChildInParent(location, dirty)
    }

    // A surface in the overlay above the dashboard doesn't need a walk through the cards below it.
    override fun gatherTransparentRegion(region: Region?): Boolean =
        surfaces.canSkip(this, region) || super.gatherTransparentRegion(region)

    private companion object {
        const val REDRAW_COALESCE_MS = 32L
        const val BUSY_MIN_SPAN_MS = 450L
        const val BUSY_WINDOW_MS = 1_000L
        const val BUSY_REDRAWS = 4
    }
}

private fun VitroView.hasAttachedMoreInfo(): Boolean =
    (0 until childCount).any { getChildAt(it) is MoreInfoSheet }

private fun hasShellLayerBlocker(v: View): Boolean {
    if (v.visibility != View.VISIBLE) return false
    if (v is SurfaceView || v is TextureView || v is WebView || v is IslandCard) return true
    if (v is ViewGroup) {
        for (i in 0 until v.childCount) if (hasShellLayerBlocker(v.getChildAt(i))) return true
    }
    return false
}

/**
 * Caches the dashboard [VitroView.shell] on a hardware layer while a modal sheet, pop-up or sidebar covers it so
 * animating the overlay or dragging controls inside it does not re-rasterize unlayered dashboard cards behind the scrim.
 */
internal fun VitroView.updateShellLayer() {
    val cover = isAttachedToWindow && (moreInfo != null || popUps.sheet != null || sidebar.open || hasAttachedMoreInfo())
    if (!cover) shell.resetLayerGuard()
    val want = if (
        cover &&
        !shell.layerBusy &&
        shell.width > 0 && shell.height > 0 &&
        shell.width.toLong() * shell.height <= MAX_SHELL_LAYER_PIXELS &&
        !hasShellLayerBlocker(shell)
    ) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_NONE
    if (shell.layerType != want) {
        shell.setLayerType(want, null)
    }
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
