/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaRowSlider
import dev.glassworks.engine.vitro.cards.LightChannels
import dev.glassworks.engine.vitro.cards.LightModeButton
import dev.glassworks.engine.vitro.cards.LightTint
import dev.glassworks.engine.vitro.cards.LightWhiteSliders
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.RgbColorWheelView
import dev.glassworks.engine.vitro.cards.isSheetSwipeLocked
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/**
 * The color brightness and white sliders under the color wheel of an RGBW or RGBWW light (`light-color-rgb-picker`,
 * frontend 20261125.5, #3654): which ones show, the channels each sends, and what a slow light's late reports do.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LightWhiteTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val calls = ArrayList<String>()
    private val replies = ArrayList<(Boolean) -> Unit>()

    @After fun tearDown() = HaDisplay.reset()

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
        resources = emptyList(), accessToken = { FakeHaServer.TOKEN },
        callService = { domain, service, data, _ -> calls += "$domain.$service $data" },
        callServiceThen = { domain, service, data, _, done -> calls += "$domain.$service $data"; replies += done },
        navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        callWs = { _, done -> done(false, null, null) },
    )

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun light(state: String, supported: String, vararg attrs: Pair<String, Any?>) =
        EntityState(ID, state, mapOf("friendly_name" to "Strip", "supported_color_modes" to listOf(supported)) + attrs)

    private fun report(s: EntityState) {
        store.putLocal(s)
        ShadowLooper.idleMainLooper()
    }

    private fun open(s: EntityState): MoreInfoSheet {
        calls.clear()
        store.putLocal(s)
        val sheet = MoreInfoSheet(ctx()) {}
        activity.setContentView(sheet)
        sheet.show(ID)
        ShadowLooper.idleMainLooper()
        all(sheet).first { it.isShown && it.contentDescription == "Color" }.performClick()
        ShadowLooper.idleMainLooper()
        return sheet
    }

    private fun MoreInfoSheet.sliders() = all(this).filterIsInstance<HaRowSlider>().filter { it.isShown }
    private fun MoreInfoSheet.values() = sliders().map { it.value.toInt() }
    private fun MoreInfoSheet.wheel() = all(this).filterIsInstance<RgbColorWheelView>().single { it.isShown }

    private fun View.touch(action: Int, x: Float, y: Float) {
        val time = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(time, time, action, x, y, 0)
        dispatchTouchEvent(event)
        event.recycle()
    }

    /** Drags slider [i] from its start to [percent] and lets go. */
    private fun MoreInfoSheet.slide(i: Int, percent: Int) {
        val slider = sliders()[i]
        val inset = 8 * slider.resources.displayMetrics.density
        val x = inset + (slider.width - 2 * inset) * percent / 100f
        val before = calls.size
        slider.touch(MotionEvent.ACTION_DOWN, inset, slider.height / 2f)
        slider.touch(MotionEvent.ACTION_MOVE, x, slider.height / 2f)
        assertEquals("nothing is sent while it moves", before, calls.size)
        slider.touch(MotionEvent.ACTION_UP, x, slider.height / 2f)
        ShadowLooper.idleMainLooper()
    }

    private fun MoreInfoSheet.pickBlue() = wheel().run {
        // 240°, up and to the left, at the rim.
        val r = minOf(width, height) / 2f
        val (x, y) = width / 2f - r * 0.5f to height / 2f - r * 0.867f
        touch(MotionEvent.ACTION_DOWN, x, y)
        touch(MotionEvent.ACTION_UP, x, y)
        ShadowLooper.idleMainLooper()
    }

    private fun sent(key: String, vararg channels: Int) =
        """light.turn_on {"entity_id":"$ID","$key":[${channels.joinToString(",")}]}"""

    @Test fun anRgbwLightHasColorBrightnessAndWhite() {
        val s = open(light("on", "rgbw", "color_mode" to "rgbw", "rgbw_color" to listOf(255, 128, 0, 51)))
        val captions = all(all(s).filterIsInstance<LightWhiteSliders>().single()).filterIsInstance<TextView>().map { it.text.toString() }
        assertEquals(listOf("Color brightness *", "White brightness *"), captions)
        assertEquals(listOf(100, 20), s.values())
        s.slide(1, 60)
        assertEquals(sent("rgbw_color", 255, 128, 0, 153), calls.single())
        s.slide(0, 37)
        assertEquals(sent("rgbw_color", 94, 47, 0, 153), calls.last())
        // From 37 % the color is brought back to full first (`_adjustColorBrightness` with `invert`).
        s.slide(0, 80)
        assertEquals(sent("rgbw_color", 203, 102, 0, 153), calls.last())
        s.pickBlue()
        assertEquals(sent("rgbw_color", 0, 0, 204, 153), calls.last())
        assertEquals(4, calls.size)
    }

    @Test fun anRgbwwLightHasColdAndWarmWhite() {
        val s = open(light("on", "rgbww", "color_mode" to "rgbww", "rgbww_color" to listOf(0, 255, 0, 51, 102)))
        assertEquals(listOf(100, 20, 40), s.values())
        s.slide(1, 100)
        assertEquals(sent("rgbww_color", 0, 255, 0, 255, 102), calls.last())
        s.slide(2, 0)
        assertEquals(sent("rgbww_color", 0, 255, 0, 255, 0), calls.last())
        s.slide(0, 0)
        assertEquals(sent("rgbww_color", 0, 0, 0, 255, 0), calls.last())
        // Black has no color to bring back: white, as in HA.
        s.slide(0, 50)
        assertEquals(sent("rgbww_color", 128, 128, 128, 255, 0), calls.last())
    }

    @Test fun aLightInAnotherModeOrOffStartsFromTheColorItHas() {
        // In `color_temp` mode the light reports the temperature's color, and no white channels.
        var s = open(light("on", "rgbww", "color_mode" to "color_temp", "rgb_color" to listOf(255, 200, 100)))
        assertEquals(listOf(100, 0, 0), s.values())
        s.slide(2, 20)
        assertEquals(sent("rgbww_color", 255, 200, 100, 0, 51), calls.single())
        s = open(light("off", "rgbw"))
        assertEquals(listOf(0, 0), s.values())
        s.slide(1, 40)
        assertEquals(sent("rgbw_color", 0, 0, 0, 102), calls.single())
        s = open(light("off", "rgbw"))
        s.slide(0, 50)
        assertEquals(sent("rgbw_color", 128, 128, 128, 0), calls.single())
    }

    @Config(qualifiers = "w800dp-h1280dp-port-mdpi")
    @Test fun aFingerOnASliderNeverMovesTheSheet() {
        val s = open(light("on", "rgbww", "color_mode" to "rgbww", "rgbww_color" to listOf(0, 255, 0, 51, 102)))
        val sheet = IntArray(2).also(s.surface::getLocationInWindow)
        fun locked(v: View, x: Float): Boolean {
            val at = IntArray(2).also(v::getLocationInWindow)
            return isSheetSwipeLocked(s.surface, at[0] - sheet[0] + x, at[1] - sheet[1] + v.height / 2f)
        }
        for (slider in s.sliders()) assertTrue(locked(slider, slider.width / 2f))
        // Its caption is the sheet's.
        val caption = all(s).filterIsInstance<TextView>().first { it.text.toString() == "Color brightness *" }
        assertTrue(!locked(caption, 5f))
    }

    @Test @Config(qualifiers = "w480dp-h800dp-port-mdpi") fun pickerAt1() = checkPicker()
    @Test @Config(qualifiers = "w480dp-h800dp-port-tvdpi") fun pickerAt133() = checkPicker()
    @Test @Config(qualifiers = "w480dp-h800dp-port-hdpi") fun pickerAt15() = checkPicker()
    @Test @Config(qualifiers = "w480dp-h800dp-port-xhdpi") fun pickerAt2() = checkPicker()
    @Test @Config(qualifiers = "w480dp-h800dp-port-420dpi") fun pickerAt2625() = checkPicker()

    private fun checkPicker() {
        fun View.origin() = IntArray(2).also(::getLocationInWindow)
        for (mode in listOf("rgb", "rgbw", "rgbww")) {
            val channels = listOf(64, 32, 0, 51, 102).take(mode.length)
            val sheet = open(light("on", mode, "color_mode" to mode, "${mode}_color" to channels))
            val wheel = sheet.wheel()
            val left = sheet.surface.origin()[0]
            val right = left + sheet.surface.width
            val (x, y) = wheel.origin()
            assertTrue(wheel.width > 0 && wheel.height > 0 && x >= left && x + wheel.width <= right)
            val rows = sheet.sliders()
            assertEquals(if (mode == "rgb") 0 else mode.length - 2, rows.size)
            var bottom = y + wheel.height
            for (row in rows) {
                val (start, top) = row.origin()
                assertTrue(row.width > 0 && start >= left && start + row.width <= right)
                assertTrue(row.height > 0 && top >= bottom)
                bottom = top + row.height
            }
            sheet.dismiss()
        }
    }

    @Test fun otherLightsHaveNoneAndTheyLeaveWithTheWheel() {
        for (mode in listOf("rgb", "hs", "xy")) assertTrue(open(light("on", mode, "color_mode" to mode, "rgb_color" to listOf(255, 0, 0))).sliders().isEmpty())
        val s = open(light("on", "rgbw", "color_mode" to "rgbw", "rgbw_color" to listOf(255, 0, 0, 0)))
        assertEquals(2, s.sliders().size)
        all(s).first { it.isShown && it.contentDescription == "Brightness" && it.isClickable }.performClick()
        ShadowLooper.idleMainLooper()
        assertTrue(s.sliders().isEmpty())
        report(light("unavailable", "rgbw"))
        assertTrue(calls.isEmpty())
    }

    @Test fun aSlowLightsLateReportDoesntBringAnOldChannelBack() {
        val first = light("on", "rgbw", "color_mode" to "rgbw", "rgbw_color" to listOf(255, 0, 0, 0))
        val s = open(first)
        s.slide(1, 100)
        s.slide(0, 40)
        assertEquals(sent("rgbw_color", 102, 0, 0, 255), calls.last())
        // Only now does it report the first of the two, then the state it was in before (another attribute changed).
        report(first.copy(attributes = first.attributes + ("rgbw_color" to listOf(255, 0, 0, 255))))
        assertEquals(listOf(40, 100), s.values())
        report(first.copy(attributes = first.attributes + ("effect" to "none")))
        assertEquals(listOf(40, 100), s.values())
        s.pickBlue()
        assertEquals(sent("rgbw_color", 0, 0, 102, 255), calls.last())
        // It reports what it was sent. From then on every report counts, someone else's change too.
        report(first.copy(attributes = first.attributes + ("rgbw_color" to listOf(0, 0, 102, 255))))
        report(first.copy(attributes = first.attributes + ("rgbw_color" to listOf(0, 255, 0, 0))))
        assertEquals(listOf(100, 0), s.values())
        s.slide(1, 20)
        assertEquals(sent("rgbw_color", 0, 255, 0, 51), calls.last())
    }

    @Test fun aColorChosenAgainWhileTheLightIsOffIsSentInFull() {
        val s = open(light("on", "rgbw", "color_mode" to "rgbw", "rgbw_color" to listOf(102, 0, 0, 0)))
        fun choose(mode: String) {
            all(s).first { it.isShown && it is LightModeButton && it.contentDescription == mode }.performClick()
            ShadowLooper.idleMainLooper()
        }
        choose("Brightness")
        report(light("off", "rgbw"))
        choose("Color")
        assertEquals(listOf(0, 0), s.values())
        s.pickBlue()
        assertEquals(sent("rgbw_color", 0, 0, 255, 0), calls.last())
        // Turned off while the picker shows, it keeps the brightness, as HA's does. (The light reports the pick first:
        // until then an older color is a late report.)
        report(light("on", "rgbw", "color_mode" to "rgbw", "rgbw_color" to listOf(0, 0, 255, 0)))
        report(light("on", "rgbw", "color_mode" to "rgbw", "rgbw_color" to listOf(102, 0, 0, 0)))
        report(light("off", "rgbw"))
        s.pickBlue()
        assertEquals(sent("rgbw_color", 0, 0, 102, 0), calls.last())
    }

    @Test fun aCanceledWheelDragLeavesTheColorItSentLast() {
        val s = open(light("on", "rgbw", "color_mode" to "rgbw", "rgbw_color" to listOf(0, 255, 0, 0)))
        s.pickBlue()
        val before = store[ID]
        val wheel = s.wheel()
        val y = wheel.height / 2f
        wheel.touch(MotionEvent.ACTION_DOWN, wheel.width / 2f, y)
        wheel.touch(MotionEvent.ACTION_MOVE, wheel.width + 20f, y)
        assertEquals(sent("rgbw_color", 255, 0, 0, 0), calls.last())
        assertTrue("the store keeps what the pick wrote", store[ID] === before)
        wheel.touch(MotionEvent.ACTION_CANCEL, wheel.width + 20f, y)
        ShadowLooper.idleMainLooper()
        assertEquals("the wheel is red, as the light is", 0f to 1f, s.wheel().hueSat)
        // A late report of the blue doesn't bring it back, and the white goes with the red.
        report(light("on", "rgbw", "color_mode" to "rgbw", "rgbw_color" to listOf(0, 0, 255, 0)))
        assertEquals(0f to 1f, s.wheel().hueSat)
        s.slide(1, 20)
        assertEquals(sent("rgbw_color", 255, 0, 0, 51), calls.last())
    }

    @Test fun aRefusedPreviewGoesBackToTheLightsColor() {
        val s = open(light("on", "rgbw", "color_mode" to "rgbw", "rgbw_color" to listOf(0, 255, 0, 0)))
        val wheel = s.wheel()
        val y = wheel.height / 2f
        wheel.touch(MotionEvent.ACTION_DOWN, wheel.width / 2f, y)
        wheel.touch(MotionEvent.ACTION_MOVE, wheel.width + 20f, y)
        wheel.touch(MotionEvent.ACTION_CANCEL, wheel.width + 20f, y)
        assertEquals(0f to 1f, wheel.hueSat)
        replies.last()(false)
        ShadowLooper.idleMainLooper()
        assertEquals(120f to 1f, wheel.hueSat)
    }

    @Test fun aLightThatNeverReportsTheChangeOrRefusesItShowsItsOwnChannelsAgain() {
        val before = light("on", "rgbw", "color_mode" to "rgbw", "rgbw_color" to listOf(255, 0, 0, 0))
        val s = open(before)
        s.slide(1, 100)
        report(before.copy(attributes = before.attributes + ("effect" to "none")))
        assertEquals(listOf(100, 100), s.values())
        ShadowLooper.idleMainLooper(VitroCardContext.OPTIMISTIC_SETTLE_MS + 100, TimeUnit.MILLISECONDS)
        assertEquals(listOf(100, 0), s.values())
        s.slide(1, 60)
        replies.last()(false)
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(100, 0), s.values())
    }

    // Expected values from HA's own `adjustRgb`, `rgbw2rgb`, `rgbww2rgb` and `_adjustColorBrightness`, run in Node.

    @Test fun theWheelIsTintedAsHasIs() {
        fun hex(color: Int) = String.format(java.util.Locale.ROOT, "%06x", color and 0xffffff)
        assertEquals("5555ff", hex(LightTint(255.0, white = 127.5).at(240.0, 1.0)))
        assertEquals("808080", hex(LightTint(102.0, white = 127.5).at(0.0, 0.0)))
        assertEquals("664c22", hex(LightTint(102.0, white = 51.0).at(37.0, 1.0)))
        val warm = LightTint(153.0, cold = 76.5, warm = 178.5, minKelvin = 2000.0, maxKelvin = 6535.0)
        assertEquals("78b322", hex(warm.at(120.0, 1.0)))
        assertEquals("71b338", hex(warm.at(120.0, 1.0, marker = true)))
        assertEquals("80d4ff", hex(LightTint(cold = 0.0, warm = 0.0, minKelvin = 2000.0, maxKelvin = 6535.0).at(200.0, 0.5)))
        assertEquals("800000", hex(LightTint(127.5).at(0.0, 1.0)))
        assertEquals("000000", hex(LightTint(0.0, white = 0.0).at(0.0, 1.0)))
    }

    @Test fun theColorIsScaledAsHasIs() {
        assertEquals(listOf(94, 47, 0), LightChannels.adjust(listOf(255, 128, 0), 37 * 2.55))
        assertEquals(listOf(254, 127, 0), LightChannels.adjust(listOf(94, 47, 0), 37 * 2.55, invert = true))
        assertEquals(listOf(64, 64, 64), LightChannels.adjust(listOf(0, 0, 0), 25 * 2.55))
    }

    /** A full color's marker is centered on the rim: its outer half shows past the wheel, as HA's does. */
    @Config(qualifiers = "w800dp-h1280dp-port-mdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun theMarkerOnTheRimIsDrawnWhole() {
        // Cyan is at the left, red at the right, 90° and 270° at the bottom and the top.
        for ((color, side) in listOf(listOf(0, 255, 255) to (-1 to 0), listOf(255, 0, 0) to (1 to 0), listOf(128, 255, 0) to (0 to 1), listOf(128, 0, 255) to (0 to -1))) {
            val s = open(light("on", "rgb", "color_mode" to "rgb", "rgb_color" to color))
            val wheel = s.wheel()
            val a = IntArray(2).also(wheel::getLocationInWindow)
            val b = IntArray(2).also(s::getLocationInWindow)
            val image = Bitmap.createBitmap(s.width, s.height, Bitmap.Config.ARGB_8888)
            s.draw(Canvas(image))
            val r = minOf(wheel.width, wheel.height) / 2f
            // The marker's radius is 16 of the wheel's 200: 8 past the rim is inside it.
            val out = r * 1.04f
            val px = image.getPixel((a[0] - b[0] + wheel.width / 2f + side.first * out).toInt(), (a[1] - b[1] + wheel.height / 2f + side.second * out).toInt())
            val (red, green, blue) = color
            assertTrue("$color at $side: #${Integer.toHexString(px)}", kotlin.math.abs(Color.red(px) - red) < 12 && kotlin.math.abs(Color.green(px) - green) < 12 && kotlin.math.abs(Color.blue(px) - blue) < 12)
        }
    }

    @Test fun theWheelFollowsTheSliders() {
        val s = open(light("on", "rgbw", "color_mode" to "rgbw", "rgbw_color" to listOf(255, 0, 0, 0)))
        assertEquals(LightTint(255.0, white = 0.0), s.wheel().tint)
        s.slide(1, 60)
        assertEquals(LightTint(255.0, white = 153.0), s.wheel().tint)
        report(light("off", "rgbw"))
        assertEquals("the color's brightness stays while it's off", LightTint(255.0), s.wheel().tint)
    }

    private companion object {
        const val ID = "light.strip"
    }
}
