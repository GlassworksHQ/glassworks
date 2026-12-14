/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN
import android.widget.TextView
import dev.glassworks.engine.vitro.camera.CameraStreamKind.WEB_RTC
import dev.glassworks.engine.vitro.cards.CameraStatus
import dev.glassworks.engine.vitro.cards.CameraStreamInfo
import dev.glassworks.engine.vitro.cards.DialogSurface
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration

/** HA 20261125.1 dialog-camera-stream-info, measured with WebRTC in use and HLS unsupported. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-mdpi")
class CameraStreamInfoTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun open(dark: Boolean = true): Dialog {
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), dark), resources = emptyList(),
            accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        return CameraStreamInfo(ctx, CameraStatus(WEB_RTC, false), listOf(WEB_RTC)).show()
    }

    private fun layout(dialog: Dialog): ViewGroup {
        val root = dialog.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
        fun exact(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)
        root.measure(exact(960), exact(480))
        root.layout(0, 0, 960, 480)
        return root
    }

    private fun View.textView(prefix: String): TextView {
        val views = ArrayList<View>()
        findViewsWithText(views, prefix, View.FIND_VIEWS_WITH_TEXT)
        return views.filterIsInstance<TextView>().single { it.text.startsWith(prefix) }
    }

    @Test fun protocolUsesTheListHeadlineAndSupportingTextStylesInBothThemes() {
        for (dark in listOf(false, true)) {
            val dialog = open(dark)
            val root = layout(dialog)
            val intro = root.textView("Home Assistant starts")
            val name = root.textView("WebRTC")
            val description = root.textView("Real-time video")
            val secondary = if (dark) 0xff9b9b9b.toInt() else 0xff5e5e5e.toInt()
            assertEquals(14f, intro.textSize, 0f)
            assertEquals(secondary, intro.currentTextColor)
            assertEquals(14f, name.textSize, 0f)
            assertEquals(if (dark) 0xffe1e1e1.toInt() else 0xff141414.toInt(), name.currentTextColor)
            assertEquals(12f, description.textSize, 0f)
            assertEquals(secondary, description.currentTextColor)
            dialog.dismiss()
        }
    }

    @Test fun contentHeightIncludesRowPaddingLineBoxesAndTheExpansionBorder() {
        val dialog = open()
        val panel = layout(dialog).getChildAt(0) as DialogSurface
        val tag = panel.textView("In use")
        val row = tag.parent as ViewGroup
        assertEquals(12, row.paddingTop)
        assertEquals(12, row.paddingBottom)
        assertEquals(56, row.getChildAt(1).left)
        assertEquals(16, tag.left - row.getChildAt(1).right)
        assertEquals(22, panel.textView("WebRTC").height)
        val supporting = panel.textView("Real-time video")
        assertEquals(Math.round(19.2f * supporting.lineCount), supporting.height)
        val expansion = panel.textView("Not supported").parent as View
        assertEquals(50, (expansion.parent as View).height)
        assertEquals(480, panel.bottom)
        assertEquals(68 + panel.textView("Home Assistant starts").height + 8 + row.height + 24 + 50 + 24, panel.height)
        assertEquals(4, (panel.getChildAt(0) as ViewGroup).getChildAt(0).left)
        dialog.dismiss()
    }

    @Test fun currentTagUsesTheSuccessQuietPaletteAndTheRowsLineHeight() {
        for (dark in listOf(false, true)) {
            val dialog = open(dark)
            val tag = layout(dialog).textView("In use")
            assertEquals(20, tag.height)
            assertEquals(if (dark) 0xff5dc36f.toInt() else 0xff00883c.toInt(), tag.currentTextColor)
            val fill = tag.background as android.graphics.drawable.GradientDrawable
            assertEquals(if (dark) 0xff031608.toInt() else 0xffe3f9e3.toInt(), fill.color!!.defaultColor)
            dialog.dismiss()
        }
    }

    @Test fun detailsHideNavigationAndStatusBarsWithTransientSwipeOnModernAndroid() {
        val dialog = open()
        val bars = dialog.window!!.insetsController!!
        // API 34's controller tracks the requested types even without a system bar process in Robolectric.
        val requested = bars.javaClass.getMethod("getRequestedVisibleTypes").invoke(bars) as Int
        assertEquals(0, requested and WindowInsets.Type.navigationBars())
        assertEquals(0, requested and WindowInsets.Type.statusBars())
        assertEquals(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE, bars.systemBarsBehavior)
        dialog.dismiss()
    }

    @Test @Config(sdk = [29]) fun detailsPreserveThePlayersFullscreenFlagAndEscapeClosesOnlyThePopup() {
        assertEquals(0, open().also { it.dismiss() }.window!!.attributes.flags and FLAG_FULLSCREEN)
        activity.window.addFlags(FLAG_FULLSCREEN)
        val dialog = open()
        assertEquals(FLAG_FULLSCREEN, dialog.window!!.attributes.flags and FLAG_FULLSCREEN)
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            dialog.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_ESCAPE))
        }
        shadowOf(activity.mainLooper).idleFor(Duration.ofMillis(250))
        assertFalse(dialog.isShowing)
        assertFalse(activity.isFinishing)
    }

    @Test fun draggingDownOnTheHandleDismissesTheDetails() {
        // Advance vsync with the test clock so 110 ms samples the exit before its final frame.
        val paused = ShadowChoreographer.isPaused()
        val delay = ShadowChoreographer.getFrameDelay()
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        try {
            checkSwipe()
        } finally {
            ShadowChoreographer.setFrameDelay(delay)
            ShadowChoreographer.setPaused(paused)
        }
    }

    private fun checkSwipe() {
        val dialog = open()
        val root = layout(dialog)
        val panel = root.getChildAt(0)
        fun send(action: Int, ms: Long, dy: Float) {
            val event = MotionEvent.obtain(0, ms, action, 480f, panel.top + 8f + dy, 0)
            root.dispatchTouchEvent(event)
            event.recycle()
        }
        send(MotionEvent.ACTION_DOWN, 0, 0f)
        send(MotionEvent.ACTION_MOVE, 40, 40f)
        send(MotionEvent.ACTION_MOVE, 80, 80f)
        assertTrue(panel.translationY > 0)
        val atRelease = panel.translationY
        send(MotionEvent.ACTION_UP, 90, 80f)
        assertTrue("the sheet must not disappear at the finger", dialog.isShowing)
        shadowOf(activity.mainLooper).idleFor(Duration.ofMillis(110))
        assertTrue("the exit must still be running after 110 ms", dialog.isShowing)
        assertTrue("the panel travels down from $atRelease, now ${panel.translationY}", panel.translationY > atRelease)
        assertTrue("the scrim fades with it", root.alpha > 0f && root.alpha < 1f)
        shadowOf(activity.mainLooper).idleFor(Duration.ofMillis(140))
        assertFalse(dialog.isShowing)
    }
}
