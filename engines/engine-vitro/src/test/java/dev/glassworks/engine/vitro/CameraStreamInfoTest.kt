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
import dev.glassworks.engine.vitro.camera.CameraStreamKind.HLS
import dev.glassworks.engine.vitro.camera.CameraStreamKind.WEB_RTC
import dev.glassworks.engine.vitro.cards.CameraStatus
import dev.glassworks.engine.hideBars
import dev.glassworks.engine.vitro.cards.CameraStreamInfo
import dev.glassworks.engine.vitro.cards.DialogSurface
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeDefaults
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

// Robolectric has no system bar process. Supply the last insets delivered to the attached API 34 host.
internal fun Activity.hostBarVisibility(status: Boolean, navigation: Boolean) {
    val decor = window.decorView
    val insets = WindowInsets.Builder()
        .setVisible(WindowInsets.Type.statusBars(), status)
        .setVisible(WindowInsets.Type.navigationBars(), navigation)
        .build()
    org.robolectric.util.ReflectionHelpers.setField(decor.parent, "mLastWindowInsets", insets)
    assertEquals(status, decor.rootWindowInsets.isVisible(WindowInsets.Type.statusBars()))
    assertEquals(navigation, decor.rootWindowInsets.isVisible(WindowInsets.Type.navigationBars()))
}

/** HA 20261125.1 dialog-camera-stream-info, measured with WebRTC in use and HLS unsupported. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-mdpi")
class CameraStreamInfoTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun open(dark: Boolean = true): Dialog = details(dark).show()

    private fun details(
        dark: Boolean, status: CameraStatus = CameraStatus(WEB_RTC, false), version: String? = null, catalog: ThemeCatalog = ThemeCatalog(),
    ): CameraStreamInfo {
        val ctx = VitroCardContext(
            haConfig = { org.json.JSONObject().apply { version?.let { put("version", it) } } },
            context = activity, haBase = FakeHaServer.BASE, store = EntityStore(),
            theme = ThemeResolver.resolve(catalog, dark), resources = emptyList(),
            accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        )
        return CameraStreamInfo(ctx, status, listOfNotNull(status.type, status.upgrading))
    }

    private fun layout(dialog: Dialog, width: Int = 960, height: Int = 480): ViewGroup {
        val root = dialog.findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ViewGroup
        fun exact(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)
        root.measure(exact(width), exact(height))
        root.layout(0, 0, width, height)
        return root
    }

    private fun View.textView(prefix: String): TextView {
        val views = ArrayList<View>()
        findViewsWithText(views, prefix, View.FIND_VIEWS_WITH_TEXT)
        return views.filterIsInstance<TextView>().single { it.text.startsWith(prefix) }
    }

    /** Before 2026.12 (HaChange.CAMERA_STREAM_STATE) the dialog has no alert for an unavailable or disconnected camera. */
    @Test fun theUnavailableAndDisconnectedAlertsComeWith2026_12() {
        fun alerts(v: View): Int = (if (v is dev.glassworks.engine.vitro.cards.HaAlert) 1 else 0) +
            ((v as? ViewGroup)?.let { g -> (0 until g.childCount).sumOf { alerts(g.getChildAt(it)) } } ?: 0)
        for (status in listOf(CameraStatus(connecting = false, unavailable = true), CameraStatus(connecting = false, disconnected = "home_assistant"))) {
            for ((version, count) in listOf("2026.11.3" to 0, "2026.12.2" to 1)) {
                val dialog = details(true, status, version).show()
                assertEquals("$status on $version", count, alerts(layout(dialog)))
                dialog.dismiss()
            }
        }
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
        // The first 22.4 px line leaves 0.4 px for the supporting block at mdpi.
        assertEquals(Math.round(22.4f + 19.2f * supporting.lineCount), supporting.bottom)
        assertEquals(22, supporting.top)
        val expansion = panel.textView("Not supported").parent as View
        assertEquals(50, (expansion.parent as View).height)
        assertEquals(480, panel.bottom)
        assertEquals(68 + panel.textView("Home Assistant starts").height + 8 + row.height + 24 + 50 + 24, panel.height)
        assertEquals(4, (panel.getChildAt(0) as ViewGroup).getChildAt(0).left)
        dialog.dismiss()
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun compactProtocolKeepsTheFractionOfTheHeadlineAcrossTwoDescriptionLines() {
        checkProtocol(1440, 720, lines = 2, top = 305)
    }

    @Test @Config(qualifiers = "w720dp-h1280dp-port-hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun narrowProtocolKeepsTheThirdLineAndSheetPosition() {
        checkProtocol(1080, 1920, lines = 3, top = 1448)
    }

    private fun checkProtocol(width: Int, height: Int, lines: Int, top: Int) {
        for (dark in listOf(false, true)) {
            val dialog = open(dark)
            val panel = layout(dialog, width, height).getChildAt(0) as DialogSurface
            val description = panel.textView("Real-time video")
            assertEquals(lines, description.lineCount)
            // ha-row-item stacks the 14 px headline and 12 px supporting text at line-height 1.6.
            val column = description.parent as View
            assertEquals(Math.round((14 + 12 * lines) * 1.6f * 1.5f), column.height)
            assertEquals(column.height, description.bottom)
            assertEquals(top, panel.top)
            // GeckoView at 1.5x, inclusive x=1340..1403 compact and 980..1043 narrow.
            val tag = panel.textView("In use")
            assertEquals(64, tag.width)
            assertEquals(1, tag.lineCount)
            // The 40.45 px label needs 41 px inside the snapped box. Only the end gives up a pixel.
            assertEquals(12, tag.paddingStart)
            assertEquals(11, tag.paddingEnd)
            assertEquals(30, tag.height)
            val box = android.graphics.Rect(0, 0, tag.width, tag.height)
            panel.offsetDescendantRectToMyCoords(tag, box)
            assertEquals(width - 36, box.right)
            dialog.dismiss()
        }
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun connectingTagRoundsUpAndKeepsBothInsets() {
        val status = CameraStatus(HLS, connecting = false, upgrading = WEB_RTC)
        val dialog = details(dark = true, status = status).show()
        val tag = layout(dialog, 1440, 720).textView("Connecting")
        // At 1.5x, Roboto Medium's 76.64 px run rounds up to 77 px between two 12 px insets.
        assertEquals(101, tag.width)
        assertEquals(12, tag.paddingEnd)
        assertEquals(1, tag.lineCount)
        assertEquals(0xff9b9b9b.toInt(), tag.currentTextColor)
        val fill = tag.background as android.graphics.drawable.GradientDrawable
        assertEquals(0xff141414.toInt(), fill.color!!.defaultColor)
        dialog.dismiss()
    }

    /**
     * A theme that sets only `primary-color`: from 2026.12 HA derives its primary palette from it, and the "enhanced by
     * cloud" tag follows (`--ha-color-on-primary-quiet` over `--ha-color-fill-primary-quiet-resting`). Read only where
     * the theme set the name itself, the tag kept HA's default blue (#3092).
     */
    @Test fun cloudTagFollowsAThemesOwnPrimaryColor() {
        val catalog = ThemeCatalog(defaultTheme = "red", themes = mapOf("red" to ThemeCatalog.ThemeDefinition(base = mapOf("primary-color" to "#d32f2f"))))
        for (dark in listOf(false, true)) {
            val theme = ThemeResolver.resolve(catalog, dark)
            val dialog = details(dark, catalog = catalog).show()
            val label = HaText.ui("ui.dialogs.camera_stream_info.enhanced_by_cloud")
            // Shown once HA answers that cloud is on; found here whether or not it shows yet.
            fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
            val tag = all(layout(dialog)).filterIsInstance<TextView>().single { it.text.toString() == label }
            assertEquals(theme.color("ha-color-on-primary-quiet"), tag.currentTextColor)
            assertNotEquals(ThemeDefaults.color("ha-color-on-primary-quiet", dark), tag.currentTextColor)
            val fill = tag.background as android.graphics.drawable.GradientDrawable
            assertEquals(theme.color("ha-color-fill-primary-quiet-resting"), fill.color!!.defaultColor)
            dialog.dismiss()
        }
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
        activity.window.hideBars()
        // Even if a transient nav bar is visible on the host right now, a panel dialog still hides both bars (#4800).
        activity.hostBarVisibility(status = false, navigation = true)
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
        val details = details(dark = true)
        val dialog = details.show()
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
        // Seek the running animator directly. Robolectric can dispatch every frame on a single looper tick.
        val exit = requireNotNull(details.exitMotion)
        assertTrue(exit.isStarted)
        assertEquals(180L, exit.duration)
        exit.currentPlayTime = 110L
        assertTrue("the exit must still be running after 110 ms", dialog.isShowing)
        assertTrue("the panel travels down from $atRelease, now ${panel.translationY}", panel.translationY > atRelease)
        assertTrue("the scrim fades with it", root.alpha > 0f && root.alpha < 1f)
        shadowOf(activity.mainLooper).idleFor(Duration.ofMillis(250))
        assertFalse(dialog.isShowing)
    }
}
