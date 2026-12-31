/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.ColorTempSliderView
import dev.glassworks.engine.vitro.cards.CoverTiltPositionSlider
import dev.glassworks.engine.vitro.cards.HaColorTempBarView
import dev.glassworks.engine.vitro.cards.HaHorizontalSliderView
import dev.glassworks.engine.vitro.cards.LightModeButton
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.SliderBubble
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.VerticalCoverSliderView
import dev.glassworks.engine.vitro.cards.VerticalSliderPillView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
 * The value beside a More Info slider while it moves (`ha-control-slider`'s tooltip, frontend 20261125.5, #3655): when
 * it's up, what it says, and where it stands.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SliderBubbleTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    @After fun tearDown() {
        HaDisplay.reset()
        HaLocale.reset()
    }

    private val calls = ArrayList<String>()

    private fun context(version: String = "2026.12.0") = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
        resources = emptyList(), accessToken = { FakeHaServer.TOKEN }, haConfig = { JSONObject().put("version", version) },
        callService = { d, s, data, _ -> calls += "$d.$s $data" }, navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    private fun open(s: EntityState, version: String = "2026.12.0"): MoreInfoSheet {
        store.putLocal(s)
        val sheet = MoreInfoSheet(context(version)) {}
        activity.setContentView(sheet)
        sheet.show(s.entityId)
        ShadowLooper.idleMainLooper()
        return sheet
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private inline fun <reified T : View> MoreInfoSheet.one(): T = all(this).filterIsInstance<T>().single { it.isShown }

    private fun View.finger(action: Int, up: Float) {
        val time = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(time, time, action, width / 2f, height * (1 - up), 0)
        dispatchTouchEvent(event)
        event.recycle()
    }

    private fun light(vararg attrs: Pair<String, Any?>) = EntityState("light.lamp", "on",
        mapOf<String, Any?>("friendly_name" to "Lamp", "supported_color_modes" to listOf("color_temp"), "color_mode" to "color_temp", "brightness" to 128,
            "color_temp_kelvin" to 4000, "min_color_temp_kelvin" to 2000, "max_color_temp_kelvin" to 6500) + attrs)

    private fun MoreInfoSheet.kelvins(): ColorTempSliderView {
        all(this).first { it.isShown && it is LightModeButton && it.contentDescription == HaText.ui("ui.dialogs.more_info_control.light.color_temp") }.performClick()
        ShadowLooper.idleMainLooper()
        return one()
    }

    private fun tile(state: EntityState, feature: String): TileCardView {
        store.putLocal(state)
        val ctx = context()
        val config = JSONObject("""{"type":"tile","entity":"${state.entityId}","features":[{"type":"$feature"}]}""")
        val options = config.getJSONArray("features").getJSONObject(0)
        if (feature == "light-color") options.put("controls", "saturation")
        if (feature == "fan-speed") options.put("style", "slider")
        val tile = TileCardView(ctx, CardConfig("tile", config))
        activity.setContentView(FrameLayout(activity).apply {
            addView(tile, FrameLayout.LayoutParams(ctx.px(280f), ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ctx.px(60f) })
        })
        ShadowLooper.idleMainLooper()
        return tile
    }

    private fun tileSlider(state: EntityState, feature: String) =
        all(tile(state, feature)).filterIsInstance<HaHorizontalSliderView>().single { it.isShown }

    private fun View.across(action: Int, fraction: Float) {
        val time = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(time, time, action, width * fraction, height / 2f, 0)
        dispatchTouchEvent(event)
        event.recycle()
    }

    private fun checkTileDrag(slider: View = tileSlider(light(), "light-brightness"), cursor: Boolean = false) {
        val root = slider.rootView
        val dp = activity.resources.displayMetrics.density
        val position = IntArray(2).also(slider::getLocationInWindow)
        val width = slider.width
        val height = (40 * dp).toInt()
        fun above(): Bitmap {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bitmap).apply { translate(-position[0].toFloat(), height - position[1].toFloat()) })
            return bitmap
        }
        slider.across(MotionEvent.ACTION_DOWN, 0.1f)
        val before = above()
        slider.across(MotionEvent.ACTION_MOVE, 0.5f)
        ShadowLooper.idleMainLooper(300, TimeUnit.MILLISECONDS)
        val during = above()
        val x = width / 2 - if (cursor) 0 else (slider.height / 4f + 4 * dp).toInt()
        val radius = (8 * dp).toInt()
        val y = height - (15 * dp).toInt()
        assertTrue("the value is above the handle", (x - radius..x + radius).any { i ->
            (y - radius..y + radius).any { j -> before.getPixel(i, j) != during.getPixel(i, j) }
        })
        assertTrue(calls.isEmpty())
        if (cursor) {
            slider.across(MotionEvent.ACTION_CANCEL, 0.5f)
            assertTrue(calls.isEmpty())
        } else {
            slider.across(MotionEvent.ACTION_UP, 0.5f)
            assertEquals(listOf("""light.turn_on {"entity_id":"light.lamp","brightness_pct":51}"""), calls)
        }
        before.recycle()
        during.recycle()
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "mdpi")
    fun aTileShowsItsValueAboveTheTrack() = checkTileDrag()

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "tvdpi")
    fun aTileShowsItsValueAtTvDensity() = checkTileDrag()

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "hdpi")
    fun aTileShowsItsValueAtHdpi() = checkTileDrag()

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "xhdpi")
    fun aTileShowsItsValueAtXhdpi() = checkTileDrag()

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "420dpi")
    fun aTileShowsItsValueAt420Dpi() = checkTileDrag()

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aColorTemperatureCursorShowsItsValue() {
        checkTileDrag(all(tile(light(), "light-color-temp")).filterIsInstance<HaColorTempBarView>().single(), cursor = true)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aTiltCursorShowsItsValue() {
        val state = EntityState("cover.blind", "open", mapOf("supported_features" to 128, "current_tilt_position" to 10))
        checkTileDrag(all(tile(state, "cover-tilt-position")).filterIsInstance<CoverTiltPositionSlider>().single(), cursor = true)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aSaturationCursorShowsItsValue() {
        val state = light("supported_color_modes" to listOf("hs"), "color_mode" to "hs", "hs_color" to listOf(20, 60))
        val axes = tile(state, "light-color").findViewWithTag<ViewGroup>("tile-feature:light-color")
        checkTileDrag(axes.getChildAt(0), cursor = true)
    }

    @Test fun itShowsWhileAFingerDragsAndNotForATap() {
        val slider = open(light()).one<VerticalSliderPillView>()
        val bubble = slider.bubble!!
        slider.finger(MotionEvent.ACTION_DOWN, 0.5f)
        assertNull("a tap has none", bubble.showing)
        slider.finger(MotionEvent.ACTION_MOVE, 0.25f)
        assertEquals("26%", bubble.showing)
        slider.finger(MotionEvent.ACTION_MOVE, -1f)
        assertEquals("never 0 %, a light's lowest", "1%", bubble.showing)
        slider.finger(MotionEvent.ACTION_UP, 0.5f)
        assertNull(bubble.showing)
        slider.finger(MotionEvent.ACTION_DOWN, 0.5f)
        slider.finger(MotionEvent.ACTION_MOVE, 1f)
        slider.finger(MotionEvent.ACTION_CANCEL, 1f)
        assertNull(bubble.showing)
    }

    @Test fun aBrightnessDragUpdatesThePercentWithoutSendingUntilRelease() {
        val slider = tileSlider(light(), "light-brightness")
        slider.across(MotionEvent.ACTION_DOWN, 0.25f)
        assertNull(slider.bubble)
        slider.across(MotionEvent.ACTION_MOVE, 0.5f)
        val bubble = slider.bubble!!
        assertEquals("51%", bubble.showing)
        val middle = bubble.box.centerX()
        slider.across(MotionEvent.ACTION_MOVE, -0.1f)
        assertEquals("1%", bubble.showing)
        assertTrue(bubble.box.left >= 0 && bubble.box.centerX() < middle)
        assertTrue(calls.isEmpty())
        slider.across(MotionEvent.ACTION_UP, 0f)
        assertNull(bubble.showing)
        assertEquals(listOf("""light.turn_on {"entity_id":"light.lamp","brightness_pct":1}"""), calls)
    }

    @Test fun tileDragsUseTheEntityStepAndUnitEvenWhenInverted() {
        fun check(s: EntityState, feature: String, expected: String) {
            val slider = tileSlider(s, feature)
            slider.across(MotionEvent.ACTION_DOWN, 0.9f)
            slider.across(MotionEvent.ACTION_MOVE, 0.25f)
            assertEquals(feature, expected, slider.bubble?.showing)
            slider.across(MotionEvent.ACTION_CANCEL, 0.25f)
            assertNull(slider.bubble?.showing)
            assertTrue(calls.isEmpty())
        }
        check(EntityState("cover.blind", "open", mapOf("supported_features" to 15, "current_position" to 10)), "cover-position", "75%")
        check(EntityState("media_player.tv", "playing", mapOf("supported_features" to 4, "volume_level" to 0.6)), "media-player-volume-slider", "25%")
        check(EntityState("fan.den", "on", mapOf("supported_features" to 1, "percentage_step" to 100.0 / 3, "percentage" to 70)), "fan-speed", "33%")
        HaLocale.set(FrontendLocale(language = "de"))
        check(EntityState("input_number.level", "1", mapOf("min" to 1, "max" to 3, "step" to 0.5, "unit_of_measurement" to "W")),
            "numeric-input", "1,5\u00A0W")
    }

    @Test fun anUnavailableOrDetachedTileDropsItsPreview() {
        val slider = tileSlider(light(), "light-brightness")
        slider.across(MotionEvent.ACTION_DOWN, 0.25f)
        slider.across(MotionEvent.ACTION_MOVE, 0.5f)
        val bubble = slider.bubble!!
        store.putLocal(light().copy(state = "unavailable"))
        ShadowLooper.idleMainLooper()
        assertNull(bubble.showing)
        store.putLocal(light())
        ShadowLooper.idleMainLooper()
        slider.across(MotionEvent.ACTION_DOWN, 0.25f)
        slider.across(MotionEvent.ACTION_MOVE, 0.5f)
        assertEquals("51%", bubble.showing)
        activity.setContentView(View(activity))
        assertNull(bubble.showing)
        assertTrue(!bubble.visible)
        assertTrue(calls.isEmpty())
    }

    @Test fun aLightThatGoesAwayOrAnotherModeEndsIt() {
        val sheet = open(light())
        val slider = sheet.one<VerticalSliderPillView>()
        fun drag() {
            slider.finger(MotionEvent.ACTION_DOWN, 0.5f)
            slider.finger(MotionEvent.ACTION_MOVE, 0.9f)
            assertEquals("90%", slider.bubble!!.showing)
        }
        drag()
        store.putLocal(light().copy(state = "unavailable"))
        ShadowLooper.idleMainLooper()
        assertNull(slider.bubble!!.showing)
        assertTrue(!slider.dragging)
        store.putLocal(light())
        ShadowLooper.idleMainLooper()
        drag()
        sheet.kelvins()
        assertNull(slider.bubble!!.showing)
        activity.setContentView(View(activity))
        assertTrue("gone with its slider", !slider.bubble!!.visible)
    }

    @Test fun aKeyShowsItUntilHalfASecondAfterItComesUp() {
        val slider = open(light()).one<VerticalSliderPillView>()
        slider.isFocusableInTouchMode = true
        slider.requestFocus()
        slider.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals("51%", slider.bubble!!.showing)
        slider.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT))
        ShadowLooper.idleMainLooper(400, TimeUnit.MILLISECONDS)
        assertTrue("still up", slider.bubble!!.visible)
        ShadowLooper.idleMainLooper(400, TimeUnit.MILLISECONDS)
        assertTrue("gone", !slider.bubble!!.visible)
    }

    private fun VerticalSliderPillView.tapKey() {
        isFocusableInTouchMode = true
        requestFocus()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_DPAD_RIGHT))
        ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
        assertTrue("up after the key", bubble!!.visible)
    }

    @Test fun hidingItTwiceStillHidesIt() {
        val slider = open(light()).one<VerticalSliderPillView>()
        // A tap within the half second after a key: its end hides what is already on its way out.
        slider.tapKey()
        slider.finger(MotionEvent.ACTION_DOWN, 0.5f)
        slider.finger(MotionEvent.ACTION_UP, 0.5f)
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        assertTrue("gone", !slider.bubble!!.visible)
        slider.tapKey()
        slider.bubble!!.hide(500)
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        assertTrue("gone", !slider.bubble!!.visible)
    }

    @Test fun anotherModeTakesItAwayAtOnce() {
        val sheet = open(light())
        val slider = sheet.one<VerticalSliderPillView>()
        slider.tapKey()
        all(sheet).first { it.isShown && it is LightModeButton && it.contentDescription == HaText.ui("ui.dialogs.more_info_control.light.color_temp") }.performClick()
        ShadowLooper.idleMainLooper(250, TimeUnit.MILLISECONDS)
        assertTrue("gone before the half second is over", !slider.bubble!!.visible)
    }

    @Test fun eachSliderSaysItsValueAsHasDoes() {
        val temp = open(light()).kelvins()
        temp.finger(MotionEvent.ACTION_DOWN, 1f)
        temp.finger(MotionEvent.ACTION_MOVE, 0f)
        assertEquals("6,500\u00A0K", temp.bubble!!.showing)
        // 91 speeds: the value sent keeps its fraction, the one shown doesn't (`round-value`).
        val fan = open(EntityState("fan.big", "on", mapOf("supported_features" to 1, "percentage_step" to 100.0 / 7, "percentage" to 100))).one<VerticalSliderPillView>()
        fan.finger(MotionEvent.ACTION_DOWN, 1f)
        fan.finger(MotionEvent.ACTION_MOVE, 0.45f)
        assertEquals("43%", fan.bubble!!.showing)
        val cover = open(EntityState("cover.shade", "open", mapOf("supported_features" to 15, "current_position" to 60)), "2026.11.3").one<VerticalCoverSliderView>()
        cover.finger(MotionEvent.ACTION_DOWN, 0.6f)
        cover.finger(MotionEvent.ACTION_MOVE, 0.2f)
        assertEquals("20%", cover.bubble!!.showing)
        store.putLocal(EntityState("cover.shade", "unavailable", mapOf("supported_features" to 15)))
        ShadowLooper.idleMainLooper()
        assertNull(cover.bubble!!.showing)
    }

    @Test fun theLanguageWritesTheNumberAndTheSpaceBeforeTheUnit() {
        HaLocale.set(FrontendLocale(language = "de"))
        val sheet = open(light())
        val slider = sheet.one<VerticalSliderPillView>()
        slider.finger(MotionEvent.ACTION_DOWN, 1f)
        slider.finger(MotionEvent.ACTION_MOVE, 0.5f)
        assertEquals("51\u00A0%", slider.bubble!!.showing)
    }

    /** The bubble's middle, up from the slider's bottom, and how far its right edge is from the slider's left. */
    private fun spot(sheet: MoreInfoSheet, slider: View, bubble: SliderBubble): Pair<Float, Float> {
        val a = IntArray(2).also(slider::getLocationInWindow)
        val b = IntArray(2).also(sheet::getLocationInWindow)
        return a[1] - b[1] + slider.height - bubble.box.centerY() to a[0] - b[0] - bubble.box.right
    }

    private fun checkSpots() {
        val dp = activity.resources.displayMetrics.density
        val spacing = 36.5f * dp
        val sheet = open(light())
        val slider = sheet.one<VerticalSliderPillView>()
        val h = slider.height
        val rtl = HaLocale.current.language == "he"
        val side = if (rtl) 0.5f else -0.5f
        slider.finger(MotionEvent.ACTION_DOWN, 0f)
        slider.finger(MotionEvent.ACTION_MOVE, 0.5f)
        // A handle: the room it takes off the track, then `.start`'s own offset, the other way in a right-to-left page.
        assertEquals(0.5f * (h - spacing) + side * spacing, spot(sheet, slider, slider.bubble!!).first, 1f)
        assertEquals("left of it, both ways", 4 * dp, spot(sheet, slider, slider.bubble!!).second, 1f)
        slider.finger(MotionEvent.ACTION_MOVE, 0f)
        assertEquals(maxOf(0f, side * spacing), spot(sheet, slider, slider.bubble!!).first, 1f)
        slider.finger(MotionEvent.ACTION_CANCEL, 0f)
        val temp = sheet.kelvins()
        temp.finger(MotionEvent.ACTION_DOWN, 0f)
        temp.finger(MotionEvent.ACTION_MOVE, 1f)
        assertEquals(h - spacing / 2, spot(sheet, temp, temp.bubble!!).first, 1f)
    }

    @Test fun itStandsToTheLeftLevelWithTheValue() = checkSpots()

    @Test fun itStaysOnTheLeftInARightToLeftPage() {
        HaLocale.set(FrontendLocale(language = "he"))
        checkSpots()
    }

    @Test
    @Config(qualifiers = "w320dp-h533dp-port-hdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun itIsNeverCutAtTheEdgeOfA480PxPanel() = staysInside(over = false)

    /** 240 CSS px: less room beside the slider than the widest value needs. */
    @Test
    @Config(qualifiers = "w240dp-h400dp-port-xhdpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun itMovesInWhereThereIsNoRoomBesideTheSlider() = staysInside(over = true)

    /** [over]: it reaches over the slider, since its text (measured as a panel does) is wider than the room beside it. */
    private fun staysInside(over: Boolean) {
        HaLocale.set(FrontendLocale(language = "de"))
        val sheet = open(light())
        val temp = sheet.kelvins()
        temp.finger(MotionEvent.ACTION_DOWN, 1f)
        temp.finger(MotionEvent.ACTION_MOVE, 0f)
        assertEquals("6.500\u00A0K", temp.bubble!!.showing)
        assertTrue("${temp.bubble!!.box} in ${sheet.width}", temp.bubble!!.box.left >= 0f && temp.bubble!!.box.right <= sheet.width)
        assertEquals("${temp.bubble!!.box}", over, spot(sheet, temp, temp.bubble!!).second < 0)
    }

    // A density of its own: tests share kept shadows, by density among the rest, and this counts the ones it makes.
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = [34], qualifiers = "w480dp-h800dp-340dpi")
    fun cursorBandAndSliderBubbleUseCachedShadowTiles() {
        val sheet = open(light())
        val temp = sheet.kelvins()
        val bmp = android.graphics.Bitmap.createBitmap(sheet.width.coerceAtLeast(1), sheet.height.coerceAtLeast(1), android.graphics.Bitmap.Config.ARGB_8888)
        val before = dev.glassworks.engine.vitro.ui.BoxShadows.made
        sheet.draw(android.graphics.Canvas(bmp))
        val atRest = dev.glassworks.engine.vitro.ui.BoxShadows.made
        assertTrue("the cursor's shadow is kept ($before -> $atRest)", atRest > before)
        temp.finger(MotionEvent.ACTION_DOWN, 0.3f)
        temp.finger(MotionEvent.ACTION_MOVE, 0.5f)
        ShadowLooper.idleMainLooper(300, TimeUnit.MILLISECONDS)
        assertTrue("the value is there", temp.bubble!!.visible)
        sheet.draw(android.graphics.Canvas(bmp))
        val afterFirst = dev.glassworks.engine.vitro.ui.BoxShadows.made
        assertTrue("its shadow is kept too ($atRest -> $afterFirst)", afterFirst > atRest)
        // Dragging further reuses the cached tiles without allocating new ones.
        temp.finger(MotionEvent.ACTION_MOVE, 0.7f)
        sheet.draw(android.graphics.Canvas(bmp))
        assertEquals("subsequent drag frames reuse cached shadow tiles", afterFirst, dev.glassworks.engine.vitro.ui.BoxShadows.made)
    }
}
