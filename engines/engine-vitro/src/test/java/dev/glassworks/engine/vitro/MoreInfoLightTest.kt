/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ColorTempSliderView
import dev.glassworks.engine.vitro.cards.FavoriteColorsView
import dev.glassworks.engine.vitro.cards.HaControlSelectMenu
import dev.glassworks.engine.vitro.cards.LightModeButton
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.RgbColorWheelView
import dev.glassworks.engine.vitro.cards.VerticalSliderPillView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowLooper

/**
 * The sheet's light dialog as HA's `more-info-light` draws it (#1908, frontend 20261125.5): the brightness in the
 * header, the slider's `brightness_pct` (never off), the power and white buttons, the favorite colors only for an
 * entity with a registry entry (its own, else HA's defaults), and the effect menu.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MoreInfoLightTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val services = ArrayList<String>()
    private var admin = false
    private var version: String? = null
    private var entry: JSONObject? = JSONObject().put("entity_id", ID).put("options", JSONObject())

    @After fun tearDown() = HaDisplay.reset()

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
        resources = emptyList(), accessToken = { FakeHaServer.TOKEN },
        callService = { domain, service, data, _ -> services += "$domain.$service ${data?.toString()}" }, navigate = {},
        openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        callWs = { msg, done -> if (msg.optString("type") == "config/entity_registry/get") done(entry != null, entry, null) },
        haUser = { JSONObject().put("is_admin", admin) },
        haConfig = { JSONObject().put("version", version) },
    )

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }.map { it.text.toString() }
    private fun named(v: View, prefix: String) = all(v).filter { it.isShown && it.contentDescription?.toString()?.startsWith(prefix) == true }

    private fun open(state: String = "on", vararg attrs: Pair<String, Any?>): MoreInfoSheet {
        store.putLocal(EntityState(ID, state, mapOf("friendly_name" to "Ceiling") + attrs))
        val sheet = MoreInfoSheet(ctx()) {}
        activity.setContentView(sheet)
        sheet.show(ID)
        ShadowLooper.idleMainLooper()
        return sheet
    }

    /** The empty track, in the light's color at 20 %: gray while it's off, as in Home Assistant (54, 54, 54 on its dark dialog). */
    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun anOffLightsSliderIsAsPaleAsHomeAssistants() {
        fun track(state: String, brightness: Int?): Int {
            val slider = all(open(state, "supported_color_modes" to listOf("brightness"), "color_mode" to "brightness".takeIf { brightness != null }, "brightness" to brightness)).filterIsInstance<VerticalSliderPillView>().single { it.isShown }
            ShadowLooper.idleMainLooper(300, java.util.concurrent.TimeUnit.MILLISECONDS) // its color fades in
            slider.layout(0, 0, 130, 320)
            val bitmap = Bitmap.createBitmap(130, 320, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(0xFF1C1C1C.toInt())
            slider.draw(Canvas(bitmap))
            return bitmap.getPixel(65, 80)
        }
        fun near(want: Int, got: Int) = listOf(Color.red(want) to Color.red(got), Color.green(want) to Color.green(got), Color.blue(want) to Color.blue(got))
            .forEach { (w, g) -> assertEquals("%06X, not %06X".format(want and 0xFFFFFF, got and 0xFFFFFF), w.toFloat(), g.toFloat(), 1f) }
        near(0xFF363636.toInt(), track("off", null))
        // --state-light-active-color, amber, over the level.
        near(0xFF493D18.toInt(), track("on", 26))
    }

    private fun colorButton(mode: String): View {
        val sheet = open("on", "supported_color_modes" to listOf(mode), "color_mode" to mode,
            "brightness" to 200, "rgb_color" to listOf(255, 0, 0))
        fun eyedropper() = all(sheet).filterIsInstance<MdiIconView>().filter { it.isShown && it.icon == "mdi:eyedropper" }
        assertTrue(eyedropper().isEmpty())
        named(sheet, "Color").first().performClick()
        return eyedropper().single().parent as View
    }

    @Test
    fun theNativeColorInputValidatesTheHexAndAppliesHueAndSaturationOnlyOnConfirmation() {
        colorButton("hs").performClick()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        val field = all(dialog.window!!.decorView).filterIsInstance<EditText>().single()
        val ok = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        assertEquals("#FF0000", field.text.toString())
        field.setText("#bad")
        assertFalse(ok.isEnabled)
        field.setText("#00ff00")
        assertTrue(ok.isEnabled)
        assertTrue(services.isEmpty())
        ok.performClick()
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("""light.turn_on {"entity_id":"$ID","hs_color":[120,100]}"""), services)
    }

    /** Drags [wheel]'s marker to its top edge, and reads the marker over it off [root]'s pixels. */
    private fun assertMarkerOverTheTopEdge(what: String, root: View, wheel: RgbColorWheelView) {
        assertTrue("$what: a wheel of ${wheel.width} by ${wheel.height}", minOf(wheel.width, wheel.height) >= 200)
        fun touch(action: Int, y: Float) = MotionEvent.obtain(0, 0, action, wheel.width / 2f, y, 0).let { wheel.dispatchTouchEvent(it); it.recycle() }
        touch(MotionEvent.ACTION_DOWN, wheel.height / 2f)
        touch(MotionEvent.ACTION_MOVE, 1f)
        touch(MotionEvent.ACTION_MOVE, 0f)
        val picture = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }
        val at = IntArray(2).also(wheel::getLocationInWindow)
        val from = IntArray(2).also(root::getLocationInWindow)
        val side = minOf(wheel.width, wheel.height)
        val top = at[1] - from[1] + (wheel.height - side) / 2f
        // 400-unit px over the edge: its middle is 25 up, and its ring 40 further.
        fun over(units: Float) = picture.getPixel(at[0] - from[0] + wheel.width / 2, Math.round(top - units * side / 400f))
        val fill = over(25f)
        assertTrue("$what: violet, ${Integer.toHexString(fill)}", Color.red(fill) in 118..138 && Color.green(fill) < 10 && Color.blue(fill) > 245)
        val ring = over(65f)
        // At the small wheel it's 2.5 px wide, and blended at its sides: far lighter than the violet inside it.
        assertTrue("$what: its ring, ${Integer.toHexString(ring)}", Color.green(ring) > 150)
        // And its shadow is there right over the ring, and fades out: cut off, it'd be as light as the dialog at once.
        val shades = (70..94 step 2).map { Color.green(over(it.toFloat())) }
        assertTrue("$what: its shadow, $shades", if (shades.last() < 128) shades.first() < shades.last() else shades.last() - shades.first() >= 10)
        assertTrue("$what: without a step, $shades", shades.zipWithNext().all { (a, b) -> kotlin.math.abs(a - b) <= 18 })
        touch(MotionEvent.ACTION_CANCEL, 0f)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w720dp-h1280dp-mdpi")
    fun aDraggedMarkerIsWholeOverTheWheelsTopEdgeInTheDialogAndInItsColorInput() {
        val eyedropper = colorButton("hs")
        // The wheel comes with the tap: it has its place first.
        ShadowLooper.idleMainLooper()
        val sheet = generateSequence(eyedropper) { it.parent as? View }.last()
        assertMarkerOverTheTopEdge("the dialog", sheet, all(sheet).filterIsInstance<RgbColorWheelView>().single { it.isShown })
        eyedropper.performClick()
        ShadowLooper.idleMainLooper()
        val input = ShadowAlertDialog.getLatestAlertDialog().window!!.decorView
        assertMarkerOverTheTopEdge("the color input", input, all(input).filterIsInstance<RgbColorWheelView>().single())
    }

    @Test
    fun aLateFontKeepsAnUnfinishedColorEditOpen() {
        val button = colorButton("rgb")
        val sheet = generateSequence(button) { it.parent as? View }.filterIsInstance<MoreInfoSheet>().single()
        button.performClick()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        val field = all(dialog.window!!.decorView).filterIsInstance<EditText>().single()
        field.setText("#00")
        sheet.rebuildForFonts()
        ShadowLooper.idleMainLooper(100, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertTrue(dialog.isShowing)
        assertEquals("#00", field.text.toString())
        assertTrue(services.isEmpty())
        field.append("00FF")
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("""light.turn_on {"entity_id":"$ID","rgb_color":[0,0,255]}"""), services)
    }

    @Test
    fun theNativeColorInputCancelsCleanlyAndAnRgbLightReceivesRgb() {
        val button = colorButton("rgb")
        button.performClick()
        ShadowAlertDialog.getLatestAlertDialog().cancel()
        ShadowLooper.idleMainLooper()
        assertTrue(services.isEmpty())
        button.performClick()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        all(dialog.window!!.decorView).filterIsInstance<EditText>().single().setText("#0000FF")
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("""light.turn_on {"entity_id":"$ID","rgb_color":[0,0,255]}"""), services)
    }

    @Test
    fun anRgbInputKeepsBlackAndDimChannelsInTheCommandAndOptimisticState() {
        val button = colorButton("rgb")
        for ((hex, channels) in listOf("#000000" to listOf(0, 0, 0), "#102030" to listOf(16, 32, 48))) {
            button.performClick()
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            all(dialog.window!!.decorView).filterIsInstance<EditText>().single().setText(hex)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            ShadowLooper.idleMainLooper()
            assertEquals("""light.turn_on {"entity_id":"$ID","rgb_color":${JSONArray(channels)}}""", services.last())
            assertEquals(channels, store[ID]!!.attributes["rgb_color"])
            button.performClick()
            val reopened = ShadowAlertDialog.getLatestAlertDialog()
            assertEquals(hex, all(reopened.window!!.decorView).filterIsInstance<EditText>().single().text.toString())
            reopened.cancel()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun wheelPicksRestoreColorOnWhiteOnlyLightsAndPreserveNonzeroColorBrightness() {
        for ((mode, channels) in listOf("rgbw" to listOf(0, 0, 0, 42), "rgbww" to listOf(0, 0, 0, 46, 87),
            "rgbw" to listOf(0, 64, 0, 9))) {
            val key = "${mode}_color"
            val sheet = open("on", "supported_color_modes" to listOf(mode), "color_mode" to mode,
                key to channels, "brightness" to 200)
            named(sheet, "Color").first().performClick()
            val wheel = all(sheet).filterIsInstance<RgbColorWheelView>().single { it.isShown }
            wheel.layout(0, 0, 200, 200)
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(0L, 1L, action, 200f, 100f, 0)
                wheel.dispatchTouchEvent(event)
                event.recycle()
            }
            val red = if (channels[1] == 64) 64 else 255
            val expected = listOf(red, 0, 0) + channels.drop(3)
            assertEquals("""light.turn_on {"entity_id":"$ID","$key":${JSONArray(expected)}}""", services.last())
            assertEquals(expected.take(3), store[ID]!!.attributes["rgb_color"])
            assertEquals(expected, store[ID]!!.attributes[key])
            sheet.dismiss()
        }
    }

    private fun wheel(state: String, mode: String, channels: List<Int>, brightness: Int = 255): RgbColorWheelView {
        val sheet = open(state, "supported_color_modes" to listOf(mode), "color_mode" to mode,
            "${mode}_color" to channels, "brightness" to brightness)
        named(sheet, "Color").first().performClick()
        return all(sheet).filterIsInstance<RgbColorWheelView>().single { it.isShown }.apply { layout(0, 0, 200, 200) }
    }

    private fun RgbColorWheelView.touch(action: Int, x: Float, y: Float) {
        val time = android.os.SystemClock.uptimeMillis()
        // Advancing the clock can run a layout. Keep the same point on the 200-unit test wheel.
        val radius = minOf(width, height) / 2f
        val event = MotionEvent.obtain(time, time, action,
            width / 2f + (x - 100) * radius / 100, height / 2f + (y - 100) * radius / 100, 0)
        dispatchTouchEvent(event)
        event.recycle()
    }

    @Test @Config(qualifiers = "hdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theWheelShowsItsBackdropAtTheWedgeTipsAndPaintsTheSpectrumClockwise() {
        val wheel = wheel("on", "rgb", listOf(255, 0, 0))
        wheel.layout(0, 0, 480, 480)
        fun paint(background: Int): Bitmap = Bitmap.createBitmap(480, 480, Bitmap.Config.ARGB_8888).apply {
            eraseColor(background)
            wheel.draw(Canvas(this))
        }
        val dark = paint(Color.rgb(28, 28, 28))
        val light = paint(Color.WHITE)
        val center = Color.red(dark.getPixel(240, 240))
        assertTrue("wheel center: $center", center in 190..239)
        assertTrue(Color.red(light.getPixel(240, 240)) > center + 10)
        assertTrue(Color.red(dark.getPixel(0, 240)) < 12)
        assertTrue(Color.green(dark.getPixel(0, 240)) > 230)
        assertTrue(Color.blue(dark.getPixel(0, 240)) > 230)
        assertEquals(Color.rgb(28, 28, 28), dark.getPixel(40, 40))
        // HA clips the scaled canvas with border-radius: 50%. Even after bilinear filtering,
        // the outer half of the first pixel beyond the rim shows the dialog background.
        var samples = 0
        var spill = 0
        for (y in 0 until 480) for (x in 0 until 480) {
            val r = kotlin.math.hypot(x + 0.5 - 240, y + 0.5 - 240)
            if (r !in 240.5..241.0) continue
            val pixel = dark.getPixel(x, y)
            spill += maxOf(Color.red(pixel), Color.green(pixel), Color.blue(pixel)) - 28
            samples++
        }
        assertTrue("wheel edge: ${spill.toFloat() / samples}", spill < 3 * samples)
        assertTrue(Color.green(dark.getPixel(240, 469)) > Color.blue(dark.getPixel(240, 469)))
    }

    @Test @Config(qualifiers = "hdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theLightStateHeadingUsesTheMeasuredRobotoRunForPercentages() {
        val sheet = open("on", "brightness" to 181, "supported_color_modes" to listOf("brightness"))
        val heading = all(sheet).filterIsInstance<TextView>().single { it.isShown && it.text.toString() == "71%" }
        assertEquals(54f, heading.textSize, 0f)
        val advances = dev.glassworks.engine.vitro.ui.GeckoTextCut.advances(heading.text, heading.paint, 40)
        val beforePercent = advances.take(2).sum() / 40f
        val native = heading.paint.getRunAdvance("71%", 0, 3, 0, 3, false, 2)
        // #2195: in the centered 71% run the final glyph crosses a quarter-pixel boundary.
        // GeckoView starts at 759.875 on the 1620 px capture. Android starts at x=760.
        val run = advances.sum() / 40f
        assertEquals(100.25f, run, 0.01f)
        assertEquals(60.7f, beforePercent, 0.01f)
        val gecko = (1620 - run) / 2 + beforePercent
        val android = 810 - heading.paint.measureText("71%").toInt() / 2 + native
        assertEquals(820.5f, Math.round(gecko * 4) / 4f, 0f)
        assertEquals(820.75f, Math.round(android * 4) / 4f, 0f)
    }

    @Test fun draggingAnOffRgbwLightUsesFullColorAndKeepsWhite() {
        val wheel = wheel("off", "rgbw", listOf(40, 0, 0, 10))
        wheel.touch(MotionEvent.ACTION_DOWN, 100f, 100f)
        wheel.touch(MotionEvent.ACTION_MOVE, 50f, 13f)
        wheel.touch(MotionEvent.ACTION_UP, 50f, 13f)
        assertEquals("""light.turn_on {"entity_id":"$ID","rgbw_color":[0,0,255,10]}""", services.last())
    }

    @Test fun anRgbwwPeakThatRoundsToZeroPercentAlsoUsesFullColor() {
        val wheel = wheel("on", "rgbww", listOf(1, 0, 0, 42, 13))
        wheel.touch(MotionEvent.ACTION_DOWN, 100f, 100f)
        wheel.touch(MotionEvent.ACTION_UP, 50f, 13f)
        assertEquals("""light.turn_on {"entity_id":"$ID","rgbww_color":[0,0,255,42,13]}""", services.single())
    }

    @Test fun draggingFromTheDimmestRedKeepsTheLightOnDuringPreviewAndRelease() {
        val wheel = wheel("on", "rgb", listOf(1, 0, 0))
        wheel.touch(MotionEvent.ACTION_DOWN, 100f, 100f)
        wheel.touch(MotionEvent.ACTION_MOVE, 50f, 13f)
        wheel.touch(MotionEvent.ACTION_UP, 50f, 13f)
        val blue = """light.turn_on {"entity_id":"$ID","rgb_color":[0,0,1]}"""
        assertEquals(listOf(blue, blue), services)
        val light = store[ID]!!
        assertEquals("on", light.state)
        assertEquals(255, light.attributes["brightness"])
        assertEquals(listOf(0, 0, 1), light.attributes["rgb_color"])
    }

    @Test fun aLowBrightnessThatRoundsToZeroRetainsThePeakAndScalesEachChannel() {
        version = "2027.1.0"
        val wheel = wheel("on", "rgb", listOf(64, 0, 0), brightness = 2)
        wheel.touch(MotionEvent.ACTION_DOWN, 100f, 100f)
        wheel.touch(MotionEvent.ACTION_UP, 13f, 50f)
        assertEquals("""light.turn_on {"entity_id":"$ID","rgb_color":[0,32,64]}""", services.single())
        assertEquals(2, store[ID]!!.attributes["brightness"])
    }

    @Test fun aDimRgbWheelMovesTheOldPeakIntoBrightness() {
        val wheel = wheel("on", "rgb", listOf(128, 0, 0))
        wheel.touch(MotionEvent.ACTION_DOWN, 100f, 100f)
        wheel.touch(MotionEvent.ACTION_MOVE, 50f, 187f)
        wheel.touch(MotionEvent.ACTION_UP, 50f, 187f)
        val green = """light.turn_on {"entity_id":"$ID","rgb_color":[0,255,0],"brightness_pct":50}"""
        assertEquals(green, services.last())
        assertEquals(listOf(green, green), services)
        assertEquals(128, store[ID]!!.attributes["brightness"])
    }

    @Test fun januaryKeepsThePickedRgbAndExistingWhitesAndUsesHueAndSaturationOtherwise() {
        version = "2027.1.0"
        for ((mode, expected) in listOf(
            "rgb" to listOf(16, 24, 32),
            "rgbw" to listOf(16, 24, 32, 17),
            "rgbww" to listOf(16, 24, 32, 17, 53),
            "hs" to listOf(210, 50),
            "xy" to listOf(210, 50),
        )) {
            services.clear()
            val sheet = open("on", "supported_color_modes" to listOf(mode), "color_mode" to mode,
                "rgb_color" to listOf(32, 0, 0), "brightness" to 1,
                "rgbw_color" to listOf(32, 0, 0, 17).takeIf { mode == "rgbw" },
                "rgbww_color" to listOf(32, 0, 0, 17, 53).takeIf { mode == "rgbww" })
            named(sheet, "Color").first().performClick()
            val icon = all(sheet).filterIsInstance<MdiIconView>().single { it.isShown && it.icon == "mdi:eyedropper" }
            (icon.parent as View).performClick()
            val dialog = ShadowAlertDialog.getLatestAlertDialog()
            all(dialog.window!!.decorView).filterIsInstance<EditText>().single().setText("#101820")
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            ShadowLooper.idleMainLooper()
            val key = if (mode == "xy") "hs_color" else "${mode}_color"
            assertEquals(mode, """light.turn_on {"entity_id":"$ID","$key":${JSONArray(expected)}}""", services.single())
            assertEquals("on", store[ID]!!.state)
            sheet.dismiss()
        }
    }

    @Test fun aDimWheelPickKeepsItsFullColorFromJanuary() {
        // At 30 degrees the middle channel is 127.5. Before January the picker also scales it up.
        for (release in listOf("2026.10.5", "2026.11.2", "2026.12.0", "2027.1.0b1")) {
            version = release
            services.clear()
            val wheel = wheel("on", "rgb", listOf(50, 0, 0))
            wheel.touch(MotionEvent.ACTION_DOWN, 100f, 100f)
            wheel.touch(MotionEvent.ACTION_UP, 187f, 150f)
            val january = release == "2027.1.0b1"
            val expected = if (january) "[255,127.5,0]" else "[255,255,0]"
            assertEquals(release, """light.turn_on {"entity_id":"$ID","rgb_color":$expected,"brightness_pct":20}""", services.single())
            assertEquals(listOf(255, if (january) 128 else 255, 0), store[ID]!!.attributes["rgb_color"])
            assertEquals("on", store[ID]!!.state)
        }
    }

    @Test fun januarySendsFractionalChannelsAndOnlyRoundsWhenRestoringAnUnrepresentablePeak() {
        version = "2027.1.0"
        for ((peak, expected) in listOf(255 to "[255,12.75,12.75]", 10 to "[10,1,1]")) {
            services.clear()
            val wheel = wheel("on", "rgb", listOf(peak, 0, 0), brightness = 1)
            wheel.touch(MotionEvent.ACTION_DOWN, 100f, 100f)
            wheel.touch(MotionEvent.ACTION_UP, 195f, 100f)
            assertEquals("""light.turn_on {"entity_id":"$ID","rgb_color":$expected}""", services.single())
            assertEquals(1, store[ID]!!.attributes["brightness"])
            assertEquals("on", store[ID]!!.state)
        }
    }

    @Test fun aLateReportChangesTheBrightnessButNotTheHueOfTheFinalPick() {
        version = "2027.1.0"
        val wheel = wheel("on", "rgb", listOf(128, 0, 0))
        wheel.touch(MotionEvent.ACTION_DOWN, 100f, 100f)
        wheel.touch(MotionEvent.ACTION_MOVE, 187f, 150f)
        val before = store[ID]!!
        store.putLocal(before.copy(attributes = before.attributes + ("rgb_color" to listOf(0, 64, 0))))
        ShadowLooper.idleMainLooper()
        wheel.touch(MotionEvent.ACTION_UP, 187f, 150f)
        ShadowLooper.idleMainLooper(600, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(listOf(
            """light.turn_on {"entity_id":"$ID","rgb_color":[255,127.5,0],"brightness_pct":50}""",
            """light.turn_on {"entity_id":"$ID","rgb_color":[255,127.5,0],"brightness_pct":25}""",
        ), services)
    }

    @Test fun wheelDragSendsTheLatestPreviewEveryHalfSecondAndReleasesOnce() {
        val wheel = wheel("on", "rgb", listOf(255, 0, 0))
        val red = """light.turn_on {"entity_id":"$ID","rgb_color":[255,0,0]}"""
        val green = """light.turn_on {"entity_id":"$ID","rgb_color":[0,255,0]}"""
        val blue = """light.turn_on {"entity_id":"$ID","rgb_color":[0,0,255]}"""
        wheel.touch(MotionEvent.ACTION_DOWN, 100f, 100f)
        assertTrue(services.isEmpty())
        wheel.touch(MotionEvent.ACTION_MOVE, 50f, 187f)
        assertEquals(listOf(green), services)
        wheel.touch(MotionEvent.ACTION_MOVE, 200f, 100f)
        wheel.touch(MotionEvent.ACTION_MOVE, 50f, 13f)
        ShadowLooper.idleMainLooper(499, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(listOf(green), services)
        ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(listOf(green, blue), services)
        wheel.touch(MotionEvent.ACTION_MOVE, 50f, 187f)
        wheel.touch(MotionEvent.ACTION_UP, 200f, 100f)
        ShadowLooper.idleMainLooper(600, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(listOf(green, blue, red), services)
    }

    /** The color temperature slider of a 2000 to 6500 K light at 4000 K, 450 px tall: 10 K for each px (#3652). */
    private fun temperature(min: Int? = 2000): ColorTempSliderView {
        val sheet = open("on", "supported_color_modes" to listOf("color_temp"), "color_mode" to "color_temp", "brightness" to 200,
            "color_temp_kelvin" to 4000, "min_color_temp_kelvin" to min, "max_color_temp_kelvin" to 6500)
        all(sheet).first { it.isShown && it is LightModeButton && it.contentDescription == HaText.ui("ui.dialogs.more_info_control.light.color_temp") }.performClick()
        ShadowLooper.idleMainLooper()
        return all(sheet).filterIsInstance<ColorTempSliderView>().single { it.isShown }
    }

    private fun ColorTempSliderView.finger(action: Int, kelvin: Int) {
        val time = android.os.SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(time, time, action, width / 2f, (kelvin - 2000) * height / 4500f, 0)
        dispatchTouchEvent(event)
        event.recycle()
    }

    private fun kelvins() = services.map { JSONObject(it.removePrefix("light.turn_on ")).also { d -> assertEquals(setOf("entity_id", "color_temp_kelvin"), d.keys().asSequence().toSet()) }.getInt("color_temp_kelvin") }

    @Test fun aLightWithoutAMinimumUsesHomeAssistantsWarmEnd() {
        val temp = temperature(min = null)
        temp.finger(MotionEvent.ACTION_DOWN, 2000) // the top edge
        temp.finger(MotionEvent.ACTION_UP, 2000)
        assertEquals(listOf(2700), kelvins())
    }

    @Test fun theColorTemperatureIsSentToTheKelvin() {
        val temp = temperature()
        temp.finger(MotionEvent.ACTION_DOWN, 3333)
        assertTrue(services.isEmpty())
        temp.finger(MotionEvent.ACTION_UP, 3333)
        assertEquals(listOf("""light.turn_on {"entity_id":"$ID","color_temp_kelvin":3333}"""), services)
        assertEquals(3333, store[ID]!!.attributes["color_temp_kelvin"])
    }

    @Test fun aColorTemperatureDragSendsTheLatestEveryHalfSecondThenTheFinalOne() {
        val temp = temperature()
        temp.finger(MotionEvent.ACTION_DOWN, 4000)
        temp.finger(MotionEvent.ACTION_MOVE, 5000)
        assertEquals(listOf(5000), kelvins())
        temp.finger(MotionEvent.ACTION_MOVE, 5201)
        temp.finger(MotionEvent.ACTION_MOVE, 5402)
        ShadowLooper.idleMainLooper(499, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(listOf(5000), kelvins())
        ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(listOf(5000, 5402), kelvins())
        // The same temperature again is nothing new.
        ShadowLooper.idleMainLooper(600, java.util.concurrent.TimeUnit.MILLISECONDS)
        temp.finger(MotionEvent.ACTION_MOVE, 5402)
        assertEquals(listOf(5000, 5402), kelvins())
        // One waits when the finger lifts: the final value goes at once, and nothing after it.
        temp.finger(MotionEvent.ACTION_MOVE, 5500)
        temp.finger(MotionEvent.ACTION_MOVE, 5600)
        temp.finger(MotionEvent.ACTION_UP, 5701)
        ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
        assertEquals(listOf(5000, 5402, 5500, 5701), kelvins())
    }

    @Test fun aColorTemperatureDragThatEndsEarlySendsNothingMore() {
        fun drag(end: (ColorTempSliderView) -> Unit) {
            val temp = temperature()
            services.clear()
            temp.finger(MotionEvent.ACTION_DOWN, 4000)
            temp.finger(MotionEvent.ACTION_MOVE, 5000)
            temp.finger(MotionEvent.ACTION_MOVE, 5500)
            end(temp)
            ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
            temp.finger(MotionEvent.ACTION_UP, 5500)
            ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals(listOf(5000), kelvins())
            assertFalse(temp.dragging)
        }
        drag { it.finger(MotionEvent.ACTION_CANCEL, 5500) }
        drag { store.putLocal(store[ID]!!.copy(state = "unavailable")) }
        drag { activity.setContentView(View(activity)) }
    }

    private fun ColorTempSliderView.said(): Pair<Boolean, String?> {
        val info = android.view.accessibility.AccessibilityNodeInfo.obtain()
        onInitializeAccessibilityNodeInfo(info)
        return (info.rangeInfo != null) to info.stateDescription?.toString()
    }

    /** Whether the slider draws its cursor band: a row whose center is `--secondary-text-color` inside the full-width white band. */
    private fun ColorTempSliderView.barRow(): Int? {
        val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        draw(Canvas(image))
        val handle = ctx().theme.secondaryTextColor
        return (0 until height).firstOrNull { image.getPixel(width / 2, it) == handle && image.getPixel(width / 8, it) == Color.WHITE }
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun theColorTemperatureHasNoBarWithoutATemperature() {
        val temp = temperature()
        fun put(state: String, mode: String?, kelvin: Int?) {
            store.putLocal(store[ID]!!.let { it.copy(state = state, attributes = it.attributes + ("color_mode" to mode) + ("color_temp_kelvin" to kelvin)) })
            ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
        }
        assertEquals(true to "4,000\u00A0K", temp.said())
        assertTrue(temp.barRow() != null)
        // Showing a color, with or without a temperature beside it.
        put("on", "hs", 4000)
        assertEquals(false to "Unknown", temp.said())
        assertEquals(null, temp.barRow())
        put("on", "color_temp", 2500)
        assertEquals(true to "2,500\u00A0K", temp.said())
        val row = temp.barRow()!!
        val expectedCenter = (temp.height - temp.width / 4f) / 9f + temp.width / 8f
        assertTrue("row=$row expected=$expectedCenter", kotlin.math.abs(row - expectedCenter) < 4 * temp.resources.displayMetrics.density)
        put("off", null, null)
        assertEquals(false to "Unknown", temp.said())
        assertEquals(null, temp.barRow())
        // A drag starts where the finger is, and a cancelled one takes the bar away again.
        temp.finger(MotionEvent.ACTION_DOWN, 3000)
        assertEquals("3,000\u00A0K", temp.said().second)
        assertTrue(temp.barRow()!! in 1 until temp.height / 3)
        temp.finger(MotionEvent.ACTION_CANCEL, 3000)
        assertEquals(false to "Unknown", temp.said())
        assertTrue(services.isEmpty())
        temp.finger(MotionEvent.ACTION_DOWN, 3000)
        temp.finger(MotionEvent.ACTION_UP, 3000)
        assertEquals(listOf(3000), kelvins())
        assertEquals("on", store[ID]!!.state)
        assertEquals("3,000\u00A0K", temp.said().second)
    }

    @Test fun theWheelMarksTheColorOfTheLightsOwnModeAndNothingWhenItsOff() {
        // rgbw: `rgbw_color`'s first three, not `rgb_color` with the white mixed in.
        val wheel = wheel("on", "rgbw", listOf(0, 0, 255, 128))
        assertTrue(wheel.marked)
        assertEquals(240f to 1f, wheel.hueSat)
        store.putLocal(store[ID]!!.copy(state = "off"))
        ShadowLooper.idleMainLooper()
        assertFalse(wheel.marked)
        // The color input starts from black then, as an empty `<input type="color">`.
        assertEquals(Color.BLACK, wheel.inputColor)
        wheel.touch(MotionEvent.ACTION_DOWN, 200f, 100f)
        assertTrue(wheel.marked)
        assertEquals(0f to 1f, wheel.hueSat)
        wheel.touch(MotionEvent.ACTION_CANCEL, 200f, 100f)
        assertFalse(wheel.marked)
        assertTrue(services.isEmpty())
    }

    @Test fun aHeldKeySendsTheColorTemperatureOnRelease() {
        val temp = temperature()
        fun key(action: Int, repeat: Int = 0) = temp.dispatchKeyEvent(android.view.KeyEvent(0, 0, action, android.view.KeyEvent.KEYCODE_DPAD_RIGHT, repeat))
        temp.isFocusableInTouchMode = true
        temp.requestFocus()
        repeat(3) { key(android.view.KeyEvent.ACTION_DOWN, it) }
        ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
        assertTrue(services.isEmpty())
        key(android.view.KeyEvent.ACTION_UP)
        assertEquals(listOf(4003), kelvins())
    }

    @Test fun cancellingTheWheelDropsItsTrailingPreview() {
        val wheel = wheel("on", "rgb", listOf(255, 0, 0))
        wheel.touch(MotionEvent.ACTION_DOWN, 100f, 100f)
        wheel.touch(MotionEvent.ACTION_MOVE, 50f, 187f)
        wheel.touch(MotionEvent.ACTION_MOVE, 50f, 13f)
        wheel.touch(MotionEvent.ACTION_CANCEL, 50f, 13f)
        ShadowLooper.idleMainLooper(600, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals(1, services.size)
        assertFalse(wheel.dragging)
    }

    @Test
    fun losingTheLightClosesItsColorInput() {
        val button = colorButton("hs")
        button.performClick()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        assertTrue(dialog.isShowing)
        store.putLocal(store[ID]!!.copy(state = "unavailable"))
        ShadowLooper.idleMainLooper()
        assertFalse(dialog.isShowing)
        assertFalse(button.isEnabled)
        assertTrue(services.isEmpty())
    }

    @Test
    fun rgbwPreservesTheWhiteChannelWhileApplyingThePickedColor() {
        val sheet = open("on", "supported_color_modes" to listOf("rgbw"), "color_mode" to "rgbw",
            "rgbw_color" to listOf(255, 0, 0, 72), "brightness" to 200)
        named(sheet, "Color").first().performClick()
        val icon = all(sheet).filterIsInstance<MdiIconView>().single { it.isShown && it.icon == "mdi:eyedropper" }
        (icon.parent as View).performClick()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        all(dialog.window!!.decorView).filterIsInstance<EditText>().single().setText("#008000")
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("""light.turn_on {"entity_id":"$ID","rgbw_color":[0,128,0,72]}"""), services)
    }

    @Test
    fun theHeaderShowsTheBrightnessAndTheSliderNeverTurnsTheLightOff() {
        val sheet = open("on", "supported_color_modes" to listOf("brightness"), "color_mode" to "brightness", "brightness" to 153)
        assertTrue(texts(sheet).toString(), "60%" in texts(sheet) || "60 %" in texts(sheet))
        val slider = all(sheet).filterIsInstance<VerticalSliderPillView>().single { it.isShown }
        slider.onRelease!!.invoke(0)
        // `ha-control-slider` min 1, and HA's `brightness_pct`.
        assertEquals(listOf("""light.turn_on {"entity_id":"$ID","brightness_pct":1}"""), services)
    }

    @Test
    fun thePowerAndWhiteButtonsAreHas() {
        val sheet = open("on", "supported_color_modes" to listOf("hs", "white"), "color_mode" to "white", "brightness" to 200)
        named(sheet, "Toggle").single().performClick()
        named(sheet, "Set white").single().performClick()
        assertEquals(listOf(
            """light.turn_off {"entity_id":"$ID"}""",
            """light.turn_on {"entity_id":"$ID","white":true}""",
        ), services)
        // No white mode: no white button.
        val plain = open("on", "supported_color_modes" to listOf("hs"), "color_mode" to "hs", "brightness" to 200)
        assertTrue(named(plain, "Set white").isEmpty())
    }

    @Test
    fun theFavoritesAreHasDefaultsOnlyForAnEntityWithAnEntry() {
        // A color-temperature light, 2000–6000 K: four temperatures across its range, no colors.
        val sheet = open("on", "supported_color_modes" to listOf("color_temp"), "color_mode" to "color_temp", "brightness" to 200,
            "min_color_temp_kelvin" to 2000, "max_color_temp_kelvin" to 6500)
        val favorites = named(sheet, "Set favorite color")
        assertEquals(4, favorites.size)
        favorites.last().performClick()
        assertEquals(listOf("""light.turn_on {"entity_id":"$ID","color_temp_kelvin":6500}"""), services)
        // A color light adds HA's four colors.
        val color = open("on", "supported_color_modes" to listOf("hs", "color_temp"), "color_mode" to "hs", "brightness" to 200,
            "min_color_temp_kelvin" to 2000, "max_color_temp_kelvin" to 6500)
        assertEquals(8, named(color, "Set favorite color").size)
        // No registry entry: none (HA shows them only with `this.entry`).
        entry = null
        assertTrue(named(open("on", "supported_color_modes" to listOf("hs"), "color_mode" to "hs"), "Set favorite color").isEmpty())
    }

    @Test fun holdingAFavoriteOpensHasEditorForAnAdminAndIsATapForAnyoneElse() {
        entry = JSONObject("""{"entity_id":"$ID","options":{"light":{"favorite_colors":[{"rgb_color":[1,2,3]},{"color_temp_kelvin":2700}]}}}""")
        fun hold(state: String = "on"): List<String> {
            services.clear()
            val sheet = open(state, "supported_color_modes" to listOf("hs"), "color_mode" to "hs", "rgb_color" to listOf(255, 0, 0))
            val opened = ArrayList<String>()
            sheet.inFrontend = { id, view, reason -> opened += "$id $view $reason" }
            val favorite = all(sheet).filterIsInstance<FavoriteColorsView>().single().getChildAt(1)
            favorite.performLongClick()
            ShadowLooper.idleMainLooper()
            return opened
        }
        assertTrue(hold().isEmpty())
        assertEquals(listOf("""light.turn_on {"entity_id":"$ID","color_temp_kelvin":2700}"""), services)
        assertTrue(hold("unavailable").isEmpty())
        assertTrue(services.isEmpty())
        admin = true
        assertEquals(listOf("$ID edit_colors favorites (edit mode)"), hold())
        assertTrue(services.isEmpty())
        assertTrue(hold("unavailable").isEmpty())
        assertTrue(services.isEmpty())
    }

    @Test
    fun theEntrysOwnFavoritesWinAndAnEmptyListHidesThem() {
        entry = JSONObject().put("entity_id", ID).put("options", JSONObject().put("light", JSONObject()
            .put("favorite_colors", JSONArray().put(JSONObject().put("hs_color", JSONArray().put(120).put(100))))))
        val sheet = open("on", "supported_color_modes" to listOf("hs"), "color_mode" to "hs", "brightness" to 200)
        val one = named(sheet, "Set favorite color")
        assertEquals(1, one.size)
        one.single().performClick()
        assertEquals(listOf("""light.turn_on {"entity_id":"$ID","hs_color":[120,100]}"""), services)
        entry = JSONObject().put("entity_id", ID).put("options", JSONObject().put("light", JSONObject().put("favorite_colors", JSONArray())))
        assertTrue(named(open("on", "supported_color_modes" to listOf("hs"), "color_mode" to "hs"), "Set favorite color").isEmpty())
    }

    @Test
    fun theEffectMenuSetsAnotherEffect() {
        val sheet = open("on", "supported_color_modes" to listOf("rgb"), "color_mode" to "rgb", "brightness" to 255,
            "supported_features" to 4, "effect_list" to listOf("none", "rainbow"), "effect" to "rainbow")
        val menu = all(sheet).filterIsInstance<HaControlSelectMenu>().single { it.isShown }
        assertEquals(listOf("Effect", "rainbow"), texts(menu))
        menu.onPick!!.invoke("rainbow")
        menu.onPick!!.invoke("none")
        assertEquals(listOf("""light.turn_on {"entity_id":"$ID","effect":"none"}"""), services)
        // Without EFFECT, or without the list: no menu.
        val none = open("on", "supported_color_modes" to listOf("rgb"), "color_mode" to "rgb", "effect_list" to listOf("rainbow"))
        assertTrue(all(none).filterIsInstance<HaControlSelectMenu>().none { it.isShown })
    }

    private companion object {
        const val ID = "light.ceiling"
    }

    @Test
    fun aLightWithoutBrightnessGetsHasSwitchWhichTogglesIt() {
        // ha-state-control-toggle (ha-control-switch, the bulb icons) for `supported_color_modes: [onoff]`; no slider.
        val sheet = open("on", "supported_color_modes" to listOf("onoff"), "color_mode" to "onoff")
        val switch = all(sheet).filterIsInstance<dev.glassworks.engine.vitro.cards.HaControlSwitchView>().single { it.isShown }
        assertTrue(all(sheet).filterIsInstance<VerticalSliderPillView>().none { it.isShown })
        // `column-reverse`, checked `translateY(-100%)`: an on light's button is the top half.
        assertTrue(switch.height > 0)
        assertEquals(switch.paddingTop, switch.getChildAt(0).top)
        switch.performClick()
        assertTrue(services.toString(), services.single().startsWith("light.turn_off"))
        // Off, it's the bottom half.
        store.putLocal(EntityState(ID, "off", mapOf("friendly_name" to "Ceiling", "supported_color_modes" to listOf("onoff"), "color_mode" to "onoff")))
        ShadowLooper.idleMainLooper()
        assertTrue(switch.getChildAt(0).top >= (switch.height - switch.paddingBottom) / 2)
    }

    @Test
    fun theSlidersBarLeavesRoomForTheHandleWhileTheLightIsOn() {
        // ha-state-control-light-brightness: `.showHandle=${stateActive(stateObj)}`. With it, `--slider-size` is the
        // height less two `--handle-margin`s (thickness / 8) and the 4 px handle, so 50 % (of 1–100) sits
        // (1 − 49/99) of that size from the top; off, the whole height.
        val sheet = open("on", "supported_color_modes" to listOf("brightness"), "color_mode" to "brightness", "brightness" to 128)
        val slider = all(sheet).filterIsInstance<VerticalSliderPillView>().single { it.isShown }
        slider.setPercent(50)
        val dp = slider.resources.displayMetrics.density
        val w = slider.width.toFloat()
        val h = slider.height.toFloat()
        assertTrue(w > 0f && h > 0f)
        assertEquals((1f - 49f / 99f) * (h - 2f * w / 8f - 4f * dp), slider.barTop(), 0.5f)
        assertTrue(slider.showHandle)
        // Off: no handle room (the bar is empty then, so the whole height is what it travels).
        store.putLocal(EntityState(ID, "off", mapOf("friendly_name" to "Ceiling", "supported_color_modes" to listOf("brightness"), "color_mode" to "brightness")))
        ShadowLooper.idleMainLooper()
        assertFalse(slider.showHandle)
    }

    @Test
    fun anUnavailableLightsSlidersTakeNoTouchKeyOrTalkBackEdit() {
        // ha-state-control-light-brightness and light-color-temp-picker: `.disabled=${state === UNAVAILABLE}`.
        val sheet = open("unavailable", "supported_color_modes" to listOf("color_temp"), "min_color_temp_kelvin" to 2000, "max_color_temp_kelvin" to 6500)
        val slider = all(sheet).filterIsInstance<VerticalSliderPillView>().single { it.isShown }
        val temp = all(sheet).filterIsInstance<dev.glassworks.engine.vitro.cards.ColorTempSliderView>().single()
        for (v in listOf<View>(slider, temp)) {
            assertFalse(v.isEnabled)
            val down = android.view.MotionEvent.obtain(0L, 0L, android.view.MotionEvent.ACTION_DOWN, 10f, 10f, 0)
            val up = android.view.MotionEvent.obtain(0L, 10L, android.view.MotionEvent.ACTION_UP, 10f, 10f, 0)
            assertFalse(v.onTouchEvent(down))
            v.onTouchEvent(up)
            assertFalse(v.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
            assertFalse(v.onKeyDown(android.view.KeyEvent.KEYCODE_MOVE_END, android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_MOVE_END)))
        }
        ShadowLooper.idleMainLooper()
        assertEquals(emptyList<String>(), services)
    }

    @Test
    fun theBrightnessSlidersTalkBackRangeStartsAtOne() {
        // ha-control-slider's `min` is 1 for a light: TalkBack and keys can't reach 0 % (off) either.
        val sheet = open("on", "supported_color_modes" to listOf("brightness"), "color_mode" to "brightness", "brightness" to 128)
        val slider = all(sheet).filterIsInstance<VerticalSliderPillView>().single { it.isShown }
        val info = android.view.accessibility.AccessibilityNodeInfo.obtain()
        slider.onInitializeAccessibilityNodeInfo(info)
        assertEquals(1f, info.rangeInfo.min)
        slider.onKeyDown(android.view.KeyEvent.KEYCODE_MOVE_HOME, android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_MOVE_HOME))
        slider.onKeyUp(android.view.KeyEvent.KEYCODE_MOVE_HOME, android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, android.view.KeyEvent.KEYCODE_MOVE_HOME))
        ShadowLooper.idleMainLooper()
        assertEquals(listOf("""light.turn_on {"entity_id":"$ID","brightness_pct":1}"""), services)
    }

    /** #3705: ha-control-slider mode="cursor" draws a full-width white band (height = thickness / 4) with a centered 50% gray line inside both ends. */
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test
    fun colorTempSliderDrawsFullWidthCursorBandWithCenteredHandleInsideBothEnds() {
        val temp = temperature()
        val w = temp.width
        val h = temp.height
        val dp = temp.resources.displayMetrics.density
        val cursorH = w / 4f
        val handleColor = ctx().theme.secondaryTextColor

        fun renderAt(kelvin: Int?): Bitmap {
            store.putLocal(
                store[ID]!!.let {
                    it.copy(
                        state = if (kelvin == null) "off" else "on",
                        attributes = it.attributes + ("color_mode" to if (kelvin == null) null else "color_temp") + ("color_temp_kelvin" to kelvin),
                    )
                },
            )
            ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
            return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { temp.draw(Canvas(it)) }
        }

        // Midpoint (4250 K): full-width white band (height = w/4) with centered 50%-wide gray line (4 dp tall).
        val mid = renderAt(4250)
        val midTop = (0.5f * (h - cursorH))
        val midCenter = (midTop + cursorH / 2f).toInt()
        assertEquals("band spans full width near left edge", Color.WHITE, mid.getPixel(w / 8, midCenter))
        assertEquals("band spans full width near right edge", Color.WHITE, mid.getPixel(w - w / 8, midCenter))
        assertEquals("centered handle uses --secondary-text-color", handleColor, mid.getPixel(w / 2, midCenter))
        // White rows at x = w / 8 span the full cursor height (~w/4).
        val whiteRows = (0 until h).filter { mid.getPixel(w / 8, it) == Color.WHITE }
        assertTrue("band height ~w/4 (${cursorH.toInt()} px), got ${whiteRows.size}", kotlin.math.abs(whiteRows.size - cursorH) <= 3f)
        // Handle spans 50% width: inside (x = 0.35*w) is gray, outside (x = 0.2*w) is white.
        assertEquals("handle covers 50% width inside", handleColor, mid.getPixel((w * 0.35f).toInt(), midCenter))
        assertEquals("handle leaves white outside 50% width", Color.WHITE, mid.getPixel((w * 0.2f).toInt(), midCenter))

        // Top end (minK = 2000 K): band starts at y = 0, center at cursorH / 2, pill corner still clipped.
        val topImg = renderAt(2000)
        val topCenter = (cursorH / 2f).toInt()
        assertEquals("minK handle sits at cursorH/2", handleColor, topImg.getPixel(w / 2, topCenter))
        assertEquals("minK band fills white at y = 2 inside top", Color.WHITE, topImg.getPixel(w / 2, 2))
        assertEquals("pill corner remains clipped at top-left", 0, Color.alpha(topImg.getPixel(0, 0)))

        // Bottom end (maxK = 6500 K): band ends at y = h, center at h - cursorH / 2, pill corner clipped.
        val botImg = renderAt(6500)
        val botCenter = (h - cursorH / 2f).toInt()
        assertEquals("maxK handle sits at h - cursorH/2", handleColor, botImg.getPixel(w / 2, botCenter))
        assertEquals("maxK band fills white at y = h - 3 inside bottom", Color.WHITE, botImg.getPixel(w / 2, h - 3))
        assertEquals("pill corner remains clipped at bottom-left", 0, Color.alpha(botImg.getPixel(0, h - 1)))

        // Off / null temperature: no white band and no gray handle.
        val offImg = renderAt(null)
        assertTrue("off slider draws no full-width white band", (0 until h).none { offImg.getPixel(w / 8, it) == Color.WHITE })

        // Blurred shadow path (software canvas): pixels just below the band are darkened relative to the bare gradient.
        val belowY = (midTop + cursorH + 1f * dp).toInt().coerceAtMost(h - 1)
        val bare = offImg.getPixel(w / 2, belowY)
        val shadowed = mid.getPixel(w / 2, belowY)
        assertTrue(
            "blurred shadow darkens gradient below band: bare=#${Integer.toHexString(bare)}, shadowed=#${Integer.toHexString(shadowed)}",
            Color.red(shadowed) < Color.red(bare) - 5 && Color.green(shadowed) < Color.green(bare) - 5,
        )
    }

    /** Pre-API 28 hardware canvas fallback: CursorBandPaint draws a 2 dp offset band on both More Info and tile sliders. */
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Config(sdk = [27])
    @Test
    fun cursorBandDrawsOffsetShadowFallbackOnPreApi28HardwareCanvas() {
        val temp = temperature()
        val w = temp.width
        val h = temp.height
        val dp = temp.resources.displayMetrics.density
        val cursorH = w / 4f
        val midTop = 0.5f * (h - cursorH)

        fun hwCanvas(bmp: Bitmap): Canvas = object : Canvas(bmp) {
            override fun isHardwareAccelerated(): Boolean = true
        }

        // Bare gradient (off) on the same hardware canvas for comparison.
        store.putLocal(
            store[ID]!!.let {
                it.copy(state = "off", attributes = it.attributes + ("color_mode" to null) + ("color_temp_kelvin" to null))
            },
        )
        ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
        val offBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { temp.draw(hwCanvas(it)) }

        store.putLocal(
            store[ID]!!.let {
                it.copy(state = "on", attributes = it.attributes + ("color_mode" to "color_temp") + ("color_temp_kelvin" to 4250))
            },
        )
        ShadowLooper.idleMainLooper(1, java.util.concurrent.TimeUnit.SECONDS)
        val onBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { temp.draw(hwCanvas(it)) }
        // Draw a second frame to confirm the fallback still renders when cachedBlur does not change.
        val secondBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { temp.draw(hwCanvas(it)) }

        val shadowY = (midTop + cursorH + 1f * dp).toInt().coerceAtMost(h - 1)
        val farY = (midTop + cursorH + 4f * dp).toInt().coerceAtMost(h - 1)
        for ((label, img) in listOf("first frame" to onBmp, "second frame" to secondBmp)) {
            val bare = offBmp.getPixel(w / 2, shadowY)
            val shadowed = img.getPixel(w / 2, shadowY)
            // 0x33000000 (20% black) over the gradient lowers each channel by ~20%.
            assertTrue(
                "$label fallback darkens 2 dp strip below band: bare=#${Integer.toHexString(bare)}, shadowed=#${Integer.toHexString(shadowed)}",
                Color.red(shadowed) < Color.red(bare) - 20 && Color.green(shadowed) < Color.green(bare) - 20,
            )
            // Beyond the 2 dp offset, the flat fallback leaves the gradient untouched.
            assertEquals("$label leaves gradient untouched past 2 dp offset", offBmp.getPixel(w / 2, farY), img.getPixel(w / 2, farY))
        }

        // Tile slider cursor (ColorSliderCursor) shares CursorBandPaint and draws the same 2 dp fallback.
        val tileCtx = ctx()
        val tileW = tileCtx.px(160f)
        val tileH = tileCtx.px(40f)
        val cursor = dev.glassworks.engine.vitro.cards.ColorSliderCursor(tileCtx)
        val tileBmp = Bitmap.createBitmap(tileW, tileH + tileCtx.px(6f), Bitmap.Config.ARGB_8888)
        val tileCanvas = hwCanvas(tileBmp).apply { drawColor(Color.WHITE) }
        // Draw cursor inside a taller bitmap so its 2 dp offset shadow below y = 0..tileH isn't clipped, or check inside clip at y = tileH - 1.
        // Inside the clip (0..tileH), the band occupies [left, left+cs] x [0, tileH], so the 2 dp downward offset covers [left, left+cs] x [2dp, tileH]
        // and leaves a crisp shadow along the rounded bottom corners; check directly via CursorBandPaint on a non-clipped rect as well.
        val probeBmp = Bitmap.createBitmap(tileW, tileH, Bitmap.Config.ARGB_8888)
        val probeCanvas = hwCanvas(probeBmp).apply { drawColor(Color.LTGRAY) }
        val bandPaint = dev.glassworks.engine.vitro.cards.CursorBandPaint(tileCtx.dp)
        val bandRect = android.graphics.RectF(20f, 10f, 100f, 20f)
        bandPaint.draw(probeCanvas, bandRect, 4f * tileCtx.dp)
        val tileShadowPx = probeBmp.getPixel(60, (20f + 1f * tileCtx.dp).toInt())
        assertTrue(
            "CursorBandPaint darkens 2 dp strip below band on pre-API 28 hardware canvas",
            Color.red(tileShadowPx) < Color.red(Color.LTGRAY) - 20,
        )
        // Exercise ColorSliderCursor.draw itself on pre-API 28 hardware canvas (no crash, white band drawn).
        cursor.draw(tileCanvas, tileW.toFloat(), tileH.toFloat(), 0.5f)
        assertEquals(Color.WHITE, tileBmp.getPixel(tileW / 2, 2))
    }

    /** #3766: more-info-light.ts `.wheel.color-temp` uses amber rgb(255,160,0) top, white middle, light blue rgb(166,209,255) bottom. */
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test
    fun colorTempModeButtonDrawsHomeAssistantsAmberWhiteBlueGradient() {
        val c = ctx()
        val size = c.px(48f)
        val button = LightModeButton(activity, dev.glassworks.engine.vitro.cards.LightMode.TEMP, c.theme)
        button.measure(View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY))
        button.layout(0, 0, size, size)
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        button.draw(Canvas(bmp))

        val cx = size / 2
        val cy = size / 2
        val inner = 14f * c.dp
        val topY = (cy - inner + 2f).toInt()
        val botY = (cy + inner - 2f).toInt()
        val topPx = bmp.getPixel(cx, topY)
        val midPx = bmp.getPixel(cx, cy)
        val botPx = bmp.getPixel(cx, botY)

        fun assertClose(label: String, actual: Int, r: Int, g: Int, b: Int) {
            assertTrue(
                "$label: expected ~rgb($r,$g,$b), got rgb(${Color.red(actual)},${Color.green(actual)},${Color.blue(actual)}) (#${Integer.toHexString(actual)})",
                kotlin.math.abs(Color.red(actual) - r) <= 4 &&
                    kotlin.math.abs(Color.green(actual) - g) <= 4 &&
                    kotlin.math.abs(Color.blue(actual) - b) <= 4,
            )
        }

        // Exact linear interpolation of linear-gradient(0, rgb(166,209,255) 0%, white 50%, rgb(255,160,0) 100%).
        val topT = ((topY + 0.5f) - (cy - inner)) / inner
        val botT = ((cy + inner) - (botY + 0.5f)) / inner
        assertClose("middle pixel", midPx, 255, 255, 255)
        assertClose(
            "top pixel",
            topPx,
            255,
            Math.round(160f + topT * (255f - 160f)),
            Math.round(0f + topT * 255f),
        )
        assertClose(
            "bottom pixel",
            botPx,
            Math.round(166f + botT * (255f - 166f)),
            Math.round(209f + botT * (255f - 209f)),
            255,
        )
    }

    @Test
    fun haMotionSnapsUnderLayeredShell() {
        val vitro = dev.glassworks.engine.vitro.ui.VitroView(activity, store, 0xFF111111.toInt())
        val inShell = View(activity)
        val inOverlay = View(activity)
        vitro.shell.addView(inShell)
        vitro.addView(inOverlay)
        activity.setContentView(vitro)

        vitro.shell.setLayerType(View.LAYER_TYPE_NONE, null)
        val animUnlayered = dev.glassworks.engine.vitro.cards.HaMotion.run(inShell, 160L) {}
        assertTrue("animates when shell is unlayered", animUnlayered != null)
        animUnlayered?.cancel()

        vitro.shell.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        var snapped = -1f
        val animLayered = dev.glassworks.engine.vitro.cards.HaMotion.run(inShell, 160L) { snapped = it }
        assertEquals("snaps instead of animating under layered shell", null, animLayered)
        assertEquals(1f, snapped, 0f)

        val animOverlay = dev.glassworks.engine.vitro.cards.HaMotion.run(inOverlay, 160L) {}
        assertTrue("overlay sibling still animates normally", animOverlay != null)
        animOverlay?.cancel()
    }

    /** The dialog goes to another light under a finger: the drag it ends there leaves the next one's layers alone. */
    @Test
    fun aDragEndedByAnotherLightLeavesTheNextOnesLayers() {
        val sheet = open("on", "supported_color_modes" to listOf("color_temp"), "color_mode" to "color_temp", "brightness" to 200,
            "color_temp_kelvin" to 4000, "min_color_temp_kelvin" to 2000, "max_color_temp_kelvin" to 6500)
        fun View.down() = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, width / 2f, height / 2f, 0).let { dispatchTouchEvent(it); it.recycle() }
        all(sheet).filterIsInstance<dev.glassworks.engine.vitro.cards.LightModeButton>()
            .first { it.isShown && it.contentDescription == dev.glassworks.engine.vitro.data.HaText.ui("ui.dialogs.more_info_control.light.color_temp") }.performClick()
        ShadowLooper.idleMainLooper()
        all(sheet).filterIsInstance<dev.glassworks.engine.vitro.cards.ColorTempSliderView>().single { it.isShown }.down()

        store.putLocal(EntityState("light.next", "on", mapOf("friendly_name" to "Next", "supported_color_modes" to listOf("brightness"), "color_mode" to "brightness", "brightness" to 200)))
        sheet.show("light.next")
        ShadowLooper.idleMainLooper()
        all(sheet).filterIsInstance<VerticalSliderPillView>().single { it.isShown }.down()
        val header = all(sheet).single { v ->
            v.layerType == View.LAYER_TYPE_HARDWARE && generateSequence(v.parent as? View) { it.parent as? View }.none { it is dev.glassworks.engine.vitro.cards.MoreInfoLightView }
        }
        ShadowLooper.idleMainLooper(dev.glassworks.engine.vitro.cards.CONTROL_DRAG_COOLDOWN_MS + 100, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertEquals("the finger is still down", View.LAYER_TYPE_HARDWARE, header.layerType)
    }

    @Test
    fun sliderDragLayersMoreInfoChrome() {
        val sheet = open("on", "supported_color_modes" to listOf("brightness"), "color_mode" to "brightness", "brightness" to 200)
        val slider = all(sheet).filterIsInstance<VerticalSliderPillView>().single { it.isShown }
        slider.layout(0, 0, 120, 260)
        val lightHeader = all(sheet).filterIsInstance<dev.glassworks.engine.vitro.cards.MoreInfoStateHeader>().single()
        lightHeader.layout(0, 0, 200, 60)
        assertEquals(View.LAYER_TYPE_NONE, lightHeader.layerType)

        val down = MotionEvent.obtain(0L, 0L, MotionEvent.ACTION_DOWN, 60f, 120f, 0)
        slider.onTouchEvent(down)
        down.recycle()
        assertEquals("chrome layered during slider drag", View.LAYER_TYPE_HARDWARE, lightHeader.layerType)
        val up = MotionEvent.obtain(0L, 16L, MotionEvent.ACTION_UP, 60f, 160f, 0)
        slider.onTouchEvent(up)
        up.recycle()
        ShadowLooper.idleMainLooper(
            dev.glassworks.engine.vitro.cards.CONTROL_DRAG_COOLDOWN_MS + 100,
            java.util.concurrent.TimeUnit.MILLISECONDS,
        )
        assertEquals("chrome layer released after cooldown", View.LAYER_TYPE_NONE, lightHeader.layerType)
    }
}
