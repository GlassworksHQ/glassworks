/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.vitro.cards.CameraPlayerOverlay
import dev.glassworks.engine.vitro.cards.CoverControlView
import dev.glassworks.engine.vitro.cards.HaControlSwitchView
import dev.glassworks.engine.vitro.cards.HaRowSlider
import dev.glassworks.engine.vitro.cards.MediaSlider
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.VerticalCoverSliderView
import dev.glassworks.engine.vitro.cards.VerticalSliderPillView
import dev.glassworks.engine.vitro.cards.isSheetSwipeLocked
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.ForecastDay
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * The controls that keep a bottom sheet still under a finger (`is-swipe-locked.ts`, frontend 20261125.5, #3720), each in
 * the dialog that has it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w800dp-h1280dp-port-mdpi")
class SheetSwipeLockTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun open(id: String, state: String, version: String, attrs: Map<String, Any?>): MoreInfoSheet {
        val store = EntityStore().apply { putLocal(EntityState(id, state, attrs)) }
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            accessToken = { FakeHaServer.TOKEN }, haConfig = { JSONObject().put("version", version) }, callService = { _, _, _, _ -> }, navigate = {},
            openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            subscribeForecast = { _, _, on -> on(listOf(ForecastDay("2026-12-04T23:00:00+00:00", "sunny", 24.0, 13.0, 0.0, null))); {} },
        )
        val sheet = MoreInfoSheet(ctx) {}
        activity.setContentView(sheet)
        sheet.show(id)
        ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
        return sheet
    }

    private fun locked(sheet: MoreInfoSheet, v: View): Boolean {
        val at = IntArray(2).also(v::getLocationInWindow)
        val from = IntArray(2).also(sheet.surface::getLocationInWindow)
        return isSheetSwipeLocked(sheet.surface, at[0] - from[0] + v.width / 2f, at[1] - from[1] + v.height / 2f)
    }

    private fun check(id: String, state: String, control: Class<out View>, version: String = "2026.12.0", vararg attrs: Pair<String, Any?>) {
        val sheet = open(id, state, version, mapOf("friendly_name" to "It") + attrs)
        val views = all(sheet).filter { it.isShown && control.isInstance(it) }
        assertTrue("$id has a ${control.simpleName}", views.isNotEmpty())
        for (v in views) assertTrue("$id: ${control.simpleName}", locked(sheet, v))
        // The header still moves it.
        assertFalse(isSheetSwipeLocked(sheet.surface, sheet.surface.width / 2f, 20f))
    }

    @Test fun aNumbersSlider() {
        check("number.level", "20", HaRowSlider::class.java, "2026.12.0", "min" to 0, "max" to 100, "step" to 1, "mode" to "slider")
        check("input_number.level", "20", HaRowSlider::class.java, "2026.12.0", "min" to 0, "max" to 100, "step" to 1, "mode" to "slider")
    }

    @Test fun aCover() {
        check("cover.shade", "open", CoverControlView::class.java, "2026.12.0", "supported_features" to 15, "current_position" to 60)
        check("cover.blind", "open", CoverControlView::class.java, "2026.12.0", "supported_features" to 240, "current_tilt_position" to 60)
        check("cover.shade", "open", VerticalCoverSliderView::class.java, "2026.11.3", "supported_features" to 15, "current_position" to 60)
    }

    @Test fun theLargeSwitch() {
        check("switch.plug", "on", HaControlSwitchView::class.java)
        check("light.lamp", "on", HaControlSwitchView::class.java, "2026.12.0", "supported_color_modes" to listOf("onoff"))
        check("lock.door", "locked", HaControlSwitchView::class.java)
    }

    @Test fun lightFanAndMediaSliders() {
        check("light.lamp", "on", VerticalSliderPillView::class.java, "2026.12.0", "supported_color_modes" to listOf("brightness"), "brightness" to 128)
        check("fan.big", "on", VerticalSliderPillView::class.java, "2026.12.0", "supported_features" to 1, "percentage_step" to 1, "percentage" to 40)
        check("media_player.tv", "playing", MediaSlider::class.java, "2026.12.0", "supported_features" to 6, "volume_level" to 0.5, "media_duration" to 100, "media_position" to 10)
    }

    @Test fun aCameraPictureOnlyWhileItsZoomedIn() {
        val sheet = open("camera.door", "idle", "2026.12.0", mapOf("friendly_name" to "It"))
        val picture = all(sheet).filterIsInstance<CameraPlayerOverlay>().single()
        picture.picture(1600, 900)
        assertFalse(locked(sheet, picture))
        // Ctrl and the wheel zoom in, as a pinch does.
        val now = SystemClock.uptimeMillis()
        val finger = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
        val at = MotionEvent.PointerCoords().apply { x = picture.width / 2f; y = picture.height / 2f; setAxisValue(MotionEvent.AXIS_VSCROLL, 3f) }
        val wheel = MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, 1, arrayOf(finger), arrayOf(at), KeyEvent.META_CTRL_ON, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
        picture.onGenericMotionEvent(wheel)
        wheel.recycle()
        assertTrue(locked(sheet, picture))
    }

    @Test fun aWeatherForecast() {
        val sheet = open("weather.home", "sunny", "2026.12.0", mapOf("friendly_name" to "It", "supported_features" to 1, "temperature" to 20))
        val row = all(sheet).single { it.isShown && it.javaClass.simpleName == "ForecastRow" }
        assertTrue(locked(sheet, row))
    }
}
