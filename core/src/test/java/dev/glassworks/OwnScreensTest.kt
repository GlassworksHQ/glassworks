/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.app.Activity
import android.graphics.PixelFormat
import android.os.Looper
import android.provider.Settings
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager.LayoutParams
import android.view.inspector.WindowInspector
import android.widget.ListView
import android.widget.TextView
import dev.glassworks.auth.ThreadJoin.State
import dev.glassworks.frame.Input
import dev.glassworks.platform.OverlayWindow
import dev.glassworks.pocket.setup.SetupFlowApp
import dev.glassworks.provisioning.ImprovOverlay
import dev.glassworks.setup.SetupMessage
import dev.glassworks.setup.ThreadJoinOverlay
import dev.glassworks.testing.FreshFrames
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowSettings

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = SetupFlowApp::class)
class OwnScreensTest {
    @get:Rule val frames = FreshFrames()
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun views(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i)))
    }

    private fun tap(v: View) {
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(0, 0, action, 1f, 1f, 0)
            try { assertTrue(v.dispatchTouchEvent(event)) } finally { event.recycle() }
        }
    }

    @Test @Config(sdk = [23, 34]) fun threadKeepsTheWarningUntilDismissedAndOnlyTimesItOutWithoutTouch() {
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        for (input in Input.values()) {
            val overlay = ThreadJoinOverlay(activity, input)
            activity.setContentView(overlay)
            var closes = 0
            overlay.onClose = { closes++; overlay.hide() }
            fun show(state: State) = overlay.render(state, "http://192.0.2.10:8099/thread", 0)
            show(State.NeedsAdmin(600_000, ""))
            pass(500)
            tap(overlay)
            assertTrue(overlay.isShowing)
            val image = views(overlay).filterIsInstance<android.widget.ImageView>().single()
            val qr = checkNotNull(image.drawable)
            show(State.Working)
            assertTrue(image.isShown && image.drawable === qr)
            show(State.Joined("Lake House", revoked = false))
            assertFalse(image.isShown)
            val close = views(overlay).filterIsInstance<TextView>().singleOrNull { it.isClickable }
            pass(29_900)
            assertEquals(0, closes)
            if (input == Input.TOUCH) {
                pass(600_000)
                assertTrue(overlay.isShowing)
                checkNotNull(close).performClick()
            } else {
                assertTrue(close == null)
                pass(100)
            }
            assertEquals(1, closes)
            assertEquals(View.GONE, overlay.visibility)
            show(State.Joined("Lake House"))
            pass(7_900)
            assertEquals(1, closes)
            pass(100)
            assertEquals(2, closes)
            show(State.NeedsAdmin(600_000, ""))
            pass(599_900)
            assertEquals(2, closes)
            pass(100)
            assertEquals(3, closes)
        }
    }

    @Test fun leaveFinishesSynchronouslyWhenTheAttachedWindowIsHidden() {
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        val page = SetupMessage(activity)
        activity.setContentView(page)
        pass(300)
        assertTrue(dev.glassworks.ui.Motion.animatorsOn(activity))
        activity.window.decorView.visibility = View.INVISIBLE
        assertTrue(page.isAttachedToWindow)
        assertFalse(page.isShown)
        var finished = false
        page.leave { finished = true }
        assertTrue(finished)
    }

    @Test fun improvKeepsItsOwnNonFocusableWindowAndCountsTouches() {
        ShadowSettings.setCanDrawOverlays(true)
        val overlay = ImprovOverlay(activity)
        try {
            val model = ImprovOverlay.Model("Allowed for 1:42", "Ready", "Waiting", secondary = "Stop" to {})
            overlay.show(model)
            pass(400)
            val window = WindowInspector.getGlobalWindowViews().last()
            val lp = window.layoutParams as LayoutParams
            assertEquals(OverlayWindow.type(), lp.type)
            assertEquals("${activity.glassworks.build.product} Wi-Fi setup", lp.title)
            assertEquals(PixelFormat.OPAQUE, lp.format)
            val flags = LayoutParams.FLAG_KEEP_SCREEN_ON or LayoutParams.FLAG_NOT_FOCUSABLE or
                LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_FULLSCREEN
            assertEquals(flags, lp.flags and flags)
            var touched = false
            activity.glassworks.screen.onIdle = { touched = true }
            tap(window)
            assertTrue(touched)
            val stop = views(window).filterIsInstance<TextView>().single { it.isClickable }
            overlay.show(model.copy(label = "Allowed for 1:41"))
            assertTrue(stop.isAttachedToWindow)
            assertTrue(views(window).filterIsInstance<TextView>().single { it.text == "Ready" }.isAccessibilityHeading)
            overlay.hide()
            pass(300)
            assertFalse(window.isAttachedToWindow)
        } finally {
            overlay.hide()
            ShadowSettings.setCanDrawOverlays(false)
        }
    }

    @Test fun backDismissesEitherLicensePageAndCloseLeavesTheDocument() {
        for (action in listOf("list", "document", "close")) {
            Licences.show(activity)
            pass(400)
            var dialog = ShadowAlertDialog.getLatestAlertDialog()
            if (action != "list") {
                val list = views(dialog.window!!.decorView).filterIsInstance<ListView>().single()
                list.performItemClick(list.getChildAt(1), 1, 1L)
                assertFalse(dialog.isShowing)
                dialog = ShadowAlertDialog.getLatestAlertDialog()
                pass(400)
            }
            assertTrue(dialog.isShowing)
            if (action == "close") {
                views(dialog.window!!.decorView).filterIsInstance<TextView>().single { it.text == "Close" }.performClick()
            } else {
                dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK))
                dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK))
            }
            pass(400)
            assertFalse(dialog.isShowing)
        }
    }
}
