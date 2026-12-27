/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.app.Dialog
import android.content.ContextWrapper
import android.graphics.Color
import android.os.Build
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.PopupWindow
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 29, 34], application = Application::class)
class PanelWindowTest {

    private fun activity(): Activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    private fun decorFitsSystemWindows(window: Window): Boolean {
        val field = window.javaClass.getDeclaredField("mDecorFitsSystemWindows")
        field.isAccessible = true
        return field.getBoolean(window)
    }

    private fun viewRootInsetsBehavior(view: View): Int? {
        val root = view.javaClass.getMethod("getViewRootImpl").invoke(view)
            ?: view.parent?.takeIf { it.javaClass.name == "android.view.ViewRootImpl" }
            ?: return null
        val attrs = root.javaClass.getDeclaredField("mWindowAttributes").apply { isAccessible = true }.get(root)
            as WindowManager.LayoutParams
        val insetsFlags = attrs.javaClass.getField("insetsFlags").get(attrs) ?: return null
        return insetsFlags.javaClass.getField("behavior").getInt(insetsFlags)
    }

    @Test
    fun ownerIntentFollowsHideBarsAndNotPocket() {
        val pocket = activity()
        assertFalse("activity without hideBars keeps bars visible", pocket.wantsHiddenBars())

        val wrapped = ContextWrapper(pocket)
        assertFalse(wrapped.wantsHiddenBars())

        pocket.window.hideBars()
        assertTrue("hideBars marks owner intent", pocket.wantsHiddenBars())
        assertTrue("ContextWrapper resolves to owning activity", wrapped.wantsHiddenBars())
    }

    @Test
    fun dialogOpensUnfocusableThenRestoresFocusabilityAndKeepsHardwareKeys() {
        val act = activity()
        act.window.hideBars()

        var flagsDuringShow = 0
        var receivedKey = false
        val dialog = object : Dialog(act, android.R.style.Theme_Translucent_NoTitleBar) {
            override fun show() {
                flagsDuringShow = window!!.attributes.flags
                super.show()
            }

            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER) {
                    receivedKey = true
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }
        dialog.setContentView(FrameLayout(act))

        val behindKeyboard = dialog.showForPanel(act)
        try {
            assertTrue("edge-to-edge panel dialog must pad for keyboard", behindKeyboard)
            assertNotEquals(
                "dialog must have FLAG_NOT_FOCUSABLE when show() runs",
                0,
                flagsDuringShow and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            )
            assertEquals(
                "FLAG_NOT_FOCUSABLE must be cleared right after showForPanel",
                0,
                dialog.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            )
            assertTrue(dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)))
            assertTrue("hardware keys must work after opening", receivedKey)
        } finally {
            dialog.dismiss()
        }
    }

    @Test @Config(sdk = [23, 29])
    fun legacyPanelDialogHidesBarsEvenWhenOwnerFlagsDegradedAndSetsTransparentBars() {
        val act = activity()
        act.window.hideBars()
        // Simulate owner having lost HIDE_NAVIGATION | FULLSCREEN during a prior transient bar or focus loss.
        act.window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE

        val dialog = Dialog(act, android.R.style.Theme_Translucent_NoTitleBar)
        dialog.setContentView(FrameLayout(act))
        dialog.showForPanel(act)
        try {
            val w = dialog.window!!
            val ui = w.decorView.systemUiVisibility
            assertNotEquals(0, w.attributes.flags and WindowManager.LayoutParams.FLAG_FULLSCREEN)
            assertNotEquals(0, w.attributes.flags and WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            assertEquals(Color.TRANSPARENT, w.statusBarColor)
            assertEquals(Color.TRANSPARENT, w.navigationBarColor)
            assertNotEquals(0, ui and View.SYSTEM_UI_FLAG_HIDE_NAVIGATION)
            assertNotEquals(0, ui and View.SYSTEM_UI_FLAG_FULLSCREEN)
            assertNotEquals(0, ui and View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)
        } finally {
            dialog.dismiss()
        }
    }

    @Test
    fun pocketDialogLeavesBarsUntouchedAndDoesNotToggleFocusability() {
        val pocket = activity()
        var flagsDuringShow = 0
        val dialog = object : Dialog(pocket, android.R.style.Theme_Translucent_NoTitleBar) {
            override fun show() {
                flagsDuringShow = window!!.attributes.flags
                super.show()
            }
        }
        dialog.setContentView(FrameLayout(pocket))

        val behindKeyboard = dialog.showForPanel(pocket)
        try {
            assertFalse("Pocket dialog on SDK <= 34 does not draw behind keyboard", behindKeyboard)
            assertEquals(0, flagsDuringShow and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            assertEquals(0, dialog.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_FULLSCREEN)
            assertEquals(0, dialog.window!!.decorView.systemUiVisibility and View.SYSTEM_UI_FLAG_HIDE_NAVIGATION)
        } finally {
            dialog.dismiss()
        }
    }

    @Test
    fun restoresFocusabilityWhenShowThrowsOrDismissesImmediately() {
        val act = activity()
        act.window.hideBars()

        val throwing = object : Dialog(act, android.R.style.Theme_Translucent_NoTitleBar) {
            override fun show() {
                throw WindowManager.BadTokenException("gone")
            }
        }
        throwing.setContentView(FrameLayout(act))
        assertThrows(WindowManager.BadTokenException::class.java) { throwing.showForPanel(act) }
        assertEquals(
            "FLAG_NOT_FOCUSABLE must be cleared even when show() throws",
            0,
            throwing.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        )

        val syncDismiss = object : Dialog(act, android.R.style.Theme_Translucent_NoTitleBar) {
            override fun show() {
                super.show()
                dismiss()
            }
        }
        syncDismiss.setContentView(FrameLayout(act))
        syncDismiss.showForPanel(act)
        assertFalse(syncDismiss.isShowing)
        assertEquals(
            "FLAG_NOT_FOCUSABLE must be cleared even when dismissed synchronously inside show()",
            0,
            syncDismiss.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        )

        val onShowDismiss = Dialog(act, android.R.style.Theme_Translucent_NoTitleBar)
        onShowDismiss.setContentView(FrameLayout(act))
        onShowDismiss.setOnShowListener { it.dismiss() }
        onShowDismiss.showForPanel(act)
        ShadowLooper.idleMainLooper()
        assertFalse(onShowDismiss.isShowing)
        assertEquals(
            "FLAG_NOT_FOCUSABLE must be cleared even when dismissed inside onShow",
            0,
            onShowDismiss.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        )
    }

    @Test @Config(sdk = [29, 34])
    fun intentionallyNonFocusableDialogStaysNonFocusable() {
        val act = activity()
        act.window.hideBars()
        val dialog = Dialog(act, android.R.style.Theme_Translucent_NoTitleBar)
        dialog.setContentView(FrameLayout(act))
        dialog.window!!.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
        dialog.showForPanel(act)
        try {
            assertNotEquals(
                "must not clear FLAG_NOT_FOCUSABLE when caller set it intentionally",
                0,
                dialog.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            )
        } finally {
            dialog.dismiss()
        }
    }

    @Test @Config(sdk = [29, 30, 34])
    fun floatingAlertAndFullscreenDialogApplyDistinctInsetPolicies() {
        val act = activity()
        act.window.hideBars()

        val alert = AlertDialog.Builder(act)
            .setTitle("Licence")
            .setMessage("MPL-2.0")
            .setPositiveButton(android.R.string.ok, null)
            .create()
        val alertBehindKeyboard = alert.showForPanel(act)
        ShadowLooper.idleMainLooper()
        try {
            assertTrue(alert.isShowing)
            val w = alert.window!!
            assertTrue("AlertDialog window must be resolved as floating before applying bars", w.isFloating)
            assertFalse("floating AlertDialog showForPanel must return false (keep IME fitting)", alertBehindKeyboard)
            assertEquals(0, w.attributes.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            if (Build.VERSION.SDK_INT >= 30) {
                assertTrue("floating AlertDialog must keep decorFitsSystemWindows = true", decorFitsSystemWindows(w))
                assertEquals(
                    "floating AlertDialog must keep transient swipe behavior after restoring focusability",
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE,
                    w.insetsController!!.systemBarsBehavior,
                )
                assertEquals(
                    "ViewRootImpl layout params must keep transient swipe behavior",
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE,
                    viewRootInsetsBehavior(w.decorView),
                )
            } else {
                assertEquals(
                    "floating AlertDialog must not set FLAG_FULLSCREEN (breaks adjustResize)",
                    0,
                    w.attributes.flags and WindowManager.LayoutParams.FLAG_FULLSCREEN,
                )
                assertEquals(
                    "floating AlertDialog must not set FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS",
                    0,
                    w.attributes.flags and WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS,
                )
                val ui = w.decorView.systemUiVisibility
                assertEquals(0, ui and View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
                assertEquals(0, ui and View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN)
                assertNotEquals(0, ui and View.SYSTEM_UI_FLAG_HIDE_NAVIGATION)
                assertNotEquals(0, ui and View.SYSTEM_UI_FLAG_FULLSCREEN)
                assertNotEquals(0, ui and View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)
            }
        } finally {
            alert.dismiss()
        }

        val builderAlert = AlertDialog.Builder(act)
            .setTitle("Licence")
            .setMessage("MPL-2.0")
            .setPositiveButton(android.R.string.ok, null)
            .showForPanel(act)
        try {
            assertTrue(builderAlert.isShowing)
            assertTrue(builderAlert.window!!.isFloating)
        } finally {
            builderAlert.dismiss()
        }

        val full = Dialog(act, android.R.style.Theme_Translucent_NoTitleBar)
        full.setContentView(FrameLayout(act))
        val fullBehindKeyboard = full.showForPanel(act)
        ShadowLooper.idleMainLooper()
        try {
            assertTrue(full.isShowing)
            val w = full.window!!
            assertFalse("non-floating panel dialog must not be floating", w.isFloating)
            assertTrue("non-floating panel dialog showForPanel must return true", fullBehindKeyboard)
            assertEquals(0, w.attributes.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            if (Build.VERSION.SDK_INT >= 30) {
                assertFalse("non-floating panel dialog must lay out edge-to-edge", decorFitsSystemWindows(w))
                assertEquals(
                    "non-floating panel dialog must keep transient swipe behavior after restoring focusability",
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE,
                    w.insetsController!!.systemBarsBehavior,
                )
                assertEquals(
                    "ViewRootImpl layout params must keep transient swipe behavior",
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE,
                    viewRootInsetsBehavior(w.decorView),
                )
            } else {
                assertNotEquals(0, w.attributes.flags and WindowManager.LayoutParams.FLAG_FULLSCREEN)
                assertNotEquals(0, w.attributes.flags and WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
                val ui = w.decorView.systemUiVisibility
                assertNotEquals(0, ui and View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
                assertNotEquals(0, ui and View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN)
                assertNotEquals(0, ui and View.SYSTEM_UI_FLAG_HIDE_NAVIGATION)
                assertNotEquals(0, ui and View.SYSTEM_UI_FLAG_FULLSCREEN)
            }
        } finally {
            full.dismiss()
        }
    }

    @Test @Config(sdk = [23, 29, 30, 34])
    fun popupShowForPanelTogglesFocusabilityAndPreservesNonFocusablePopups() {
        val act = activity()
        act.window.hideBars()
        val anchor = FrameLayout(act)
        act.setContentView(anchor)

        var focusableDuringShow = true
        val focusable = PopupWindow(TextView(act), ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, true)
        focusable.showForPanel(act) {
            focusableDuringShow = isFocusable
            showAtLocation(anchor, Gravity.CENTER, 0, 0)
        }
        ShadowLooper.idleMainLooper()
        try {
            assertFalse("focusable popup must open unfocusable first on panel", focusableDuringShow)
            assertTrue("focusability must be restored after show", focusable.isFocusable)
            if (Build.VERSION.SDK_INT >= 30) {
                val root = focusable.contentView.rootView
                assertEquals(
                    "popup root must keep BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE after update()",
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE,
                    root.windowInsetsController!!.systemBarsBehavior,
                )
                assertEquals(
                    "popup ViewRootImpl layout params must keep BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE after update()",
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE,
                    viewRootInsetsBehavior(root),
                )
                focusable.updateForPanel(act, 4, 4, 120, 48)
                ShadowLooper.idleMainLooper()
                assertEquals(
                    "updateForPanel must preserve BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE on API 30",
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE,
                    viewRootInsetsBehavior(root),
                )
            }
        } finally {
            focusable.dismiss()
        }

        // Restores focusability even if show() throws.
        val failing = PopupWindow(TextView(act), ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, true)
        assertThrows(IllegalStateException::class.java) {
            failing.showForPanel(act) { throw IllegalStateException("detached") }
        }
        assertTrue(failing.isFocusable)

        // Non-focusable popup (like ChartTips) stays non-focusable.
        val nonFocusable = PopupWindow(TextView(act), ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, false)
        nonFocusable.showForPanel(act) { showAtLocation(anchor, Gravity.CENTER, 0, 0) }
        try {
            assertFalse(nonFocusable.isFocusable)
        } finally {
            nonFocusable.dismiss()
        }

        // Pocket (bars visible) never toggles focusability or hides bars on a popup.
        val pocket = activity()
        val pocketAnchor = FrameLayout(pocket)
        pocket.setContentView(pocketAnchor)
        var pocketFocusableDuringShow = false
        val pocketPopup = PopupWindow(TextView(pocket), ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, true)
        pocketPopup.showForPanel(pocket) {
            pocketFocusableDuringShow = isFocusable
            showAtLocation(pocketAnchor, Gravity.CENTER, 0, 0)
        }
        try {
            assertTrue("Pocket popup keeps isFocusable unchanged during show", pocketFocusableDuringShow)
            assertEquals(0, pocketPopup.contentView.rootView.systemUiVisibility and View.SYSTEM_UI_FLAG_HIDE_NAVIGATION)
        } finally {
            pocketPopup.dismiss()
        }
    }
}
