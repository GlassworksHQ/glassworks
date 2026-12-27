/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.PopupWindow
import dev.glassworks.platform.Platform
import java.util.Collections
import java.util.WeakHashMap

@Suppress("DEPRECATION")
private const val LEGACY_IMMERSIVE_UI =
    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
        View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
        View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
        View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
        View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
        View.SYSTEM_UI_FLAG_FULLSCREEN

@Suppress("DEPRECATION")
private const val LEGACY_FLOATING_IMMERSIVE_UI =
    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
        View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
        View.SYSTEM_UI_FLAG_FULLSCREEN

/**
 * Owning activity windows that requested hidden system bars via [Window.hideBars]. Secondary windows follow this
 * declared policy instead of instantaneous bar visibility or insets (#4800).
 */
private val hiddenBarWindows: MutableSet<Window> =
    Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap()))

private tailrec fun Context.owningActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext?.owningActivity()
    else -> null
}

/**
 * Hides Android's bars and lays the window out behind them, as the panel's own window is. Also records this window's
 * intent so dialogs and popups opened over it always hide bars regardless of transient bar visibility (#4800).
 */
@Suppress("DEPRECATION")
fun Window.hideBars() {
    hiddenBarWindows += this
    if (!Platform.hideSystemBarsWithInsets(this, edgeToEdge = true)) {
        decorView.systemUiVisibility = LEGACY_IMMERSIVE_UI
    }
}

/**
 * Whether [this] context's owning activity wants Android's system bars hidden (it called [Window.hideBars], or its
 * window carries [WindowManager.LayoutParams.FLAG_FULLSCREEN]). Pocket and phone activities return false.
 */
@Suppress("DEPRECATION")
fun Context.wantsHiddenBars(): Boolean {
    val owner = owningActivity()?.window ?: return false
    return owner in hiddenBarWindows || (owner.attributes.flags and WindowManager.LayoutParams.FLAG_FULLSCREEN != 0)
}

/** True when [this] dialog window draws behind the soft keyboard and must pad its content itself ([onKeyboardCovers]). */
fun Window.drawsBehindKeyboard(context: Context): Boolean {
    val edgeToEdge = !isFloating && context.wantsHiddenBars()
    return Platform.edgeToEdgeBehindKeyboard(this, immersive = edgeToEdge)
}

@Suppress("DEPRECATION")
private fun applyLegacyDialogBars(window: Window, edgeToEdge: Boolean) {
    if (edgeToEdge) {
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
    }
    window.decorView.systemUiVisibility = if (edgeToEdge) LEGACY_IMMERSIVE_UI else LEGACY_FLOATING_IMMERSIVE_UI
}

@Suppress("DEPRECATION")
private fun hideViewBars(view: View) {
    if (!Platform.hideViewSystemBars(view)) {
        view.systemUiVisibility = LEGACY_IMMERSIVE_UI
    }
}

/**
 * Opens [this] dialog while preserving the owning activity's bar policy ([wantsHiddenBars]) and autofill guard (#4660):
 * on a wall panel, opens unfocusable, hides Android's bars unconditionally (ignoring transient bars or null insets),
 * calls [Dialog.show], and restores focusability in `finally` even if [Dialog.show] throws or dismisses immediately.
 * On Pocket / phone activities with visible bars, leaves Android's bars untouched.
 *
 * Returns true when the dialog draws behind the soft keyboard ([Window.drawsBehindKeyboard]).
 */
@Suppress("DEPRECATION")
fun Dialog.showForPanel(context: Context = this.context): Boolean {
    val w = window
    if (w == null) {
        show()
        return false
    }
    val hides = context.wantsHiddenBars()
    if (!hides) {
        show()
        Platform.guardAutofill(w)
        return Platform.edgeToEdgeBehindKeyboard(w, immersive = false)
    }
    // PhoneWindow only resolves windowIsFloating inside generateLayout() when the decor is installed.
    // Dialog.create() runs onCreate() (and AlertDialog's requestFeature) safely before touching decorView.
    if (w.peekDecorView() == null) {
        create()
        w.decorView
    }
    val edgeToEdge = !w.isFloating
    val restoreFocusable = w.attributes.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE == 0
    if (restoreFocusable) w.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
    try {
        if (!Platform.hasWindowInsetsController) {
            applyLegacyDialogBars(w, edgeToEdge)
        }
        show()
        Platform.guardAutofill(w)
        if (!Platform.hideSystemBarsWithInsets(w, edgeToEdge = edgeToEdge)) {
            applyLegacyDialogBars(w, edgeToEdge)
        }
    } finally {
        if (restoreFocusable) {
            runCatching { w.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) }
            // On Android 11 (API 30), clearFlags() -> updateViewLayout() copies PhoneWindow's LayoutParams
            // (insetsFlags.behavior = 0) over ViewRootImpl's, reverting to BEHAVIOR_SHOW_BARS_BY_TOUCH.
            if (isShowing) {
                runCatching { Platform.hideSystemBarsWithInsets(w, edgeToEdge = edgeToEdge) }
            }
        }
    }
    return Platform.edgeToEdgeBehindKeyboard(w, immersive = edgeToEdge)
}

/** Creates and shows this alert dialog through [Dialog.showForPanel]. */
fun AlertDialog.Builder.showForPanel(context: Context = this.context): AlertDialog =
    create().also { it.showForPanel(context) }

/**
 * Opens [this] popup while preserving the owning activity's bar policy ([wantsHiddenBars]) and autofill guard (#4660):
 * on a wall panel, opens a focusable popup unfocusable first, applies immersive bar hiding to its attached window root,
 * restores focusability in `finally` (even if [show] throws or dismisses immediately), and re-applies bar hiding after
 * [update] so Android 11's `ViewRootImpl.setLayoutParams` cannot revert `systemBarsBehavior` to touch-to-show.
 */
fun PopupWindow.showForPanel(context: Context, show: PopupWindow.() -> Unit) {
    contentView?.let(Platform::guardAutofill)
    val hides = context.wantsHiddenBars()
    val restoreFocusable = hides && isFocusable
    if (restoreFocusable) isFocusable = false
    try {
        show()
        if (hides) contentView?.rootView?.let(::hideViewBars)
    } finally {
        if (restoreFocusable) {
            isFocusable = true
            if (isShowing) {
                runCatching { update() }
                if (isShowing) contentView?.rootView?.let(::hideViewBars)
            }
        }
    }
}

/** Updates a showing popup's bounds and re-applies panel bar hiding so Android 11 `update()` keeps swipe-only bars. */
fun PopupWindow.updateForPanel(context: Context, x: Int, y: Int, width: Int, height: Int) {
    update(x, y, width, height)
    if (isShowing && context.wantsHiddenBars()) contentView?.rootView?.let(::hideViewBars)
}
