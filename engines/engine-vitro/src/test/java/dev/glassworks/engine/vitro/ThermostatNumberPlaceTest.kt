/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.view.View
import android.view.View.MeasureSpec
import dev.glassworks.engine.vitro.cards.HumidifierCardView
import dev.glassworks.engine.vitro.cards.MoreInfoClimateView
import dev.glassworks.engine.vitro.cards.ThermostatCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * How far from the middle the dial's big number and the reading over it start, at 1.5x (#2235). The numbers are HA's own,
 * read from its page in the device run 51434036336 (e7eb44b1c5), in device px. Android's rounded-up widths put them up to
 * a px off.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThermostatNumberPlaceTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
        resources = emptyList(), accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    /** Where each text's first letter starts, px from the left: Android's pen is half a letter spacing before it. */
    private class Recorder(bmp: Bitmap) : Canvas(bmp) {
        val starts = ArrayList<Pair<String, Float>>()
        private val m = FloatArray(9)
        private fun note(text: String, x: Float, paint: Paint) {
            matrix.getValues(m)
            starts += text.replace('\u00A0', ' ') to x + m[Matrix.MTRANS_X] + paint.letterSpacing * paint.textSize / 2f
        }
        override fun drawText(text: String, x: Float, y: Float, paint: Paint) { note(text, x, paint); super.drawText(text, x, y, paint) }
        override fun drawText(text: CharSequence, start: Int, end: Int, x: Float, y: Float, paint: Paint) { note(text.substring(start, end), x, paint); super.drawText(text, start, end, x, y, paint) }
        override fun drawText(text: String, start: Int, end: Int, x: Float, y: Float, paint: Paint) { note(text.substring(start, end), x, paint); super.drawText(text, start, end, x, y, paint) }
        override fun drawText(text: CharArray, index: Int, count: Int, x: Float, y: Float, paint: Paint) { note(String(text, index, count), x, paint); super.drawText(text, index, count, x, y, paint) }
        override fun drawTextRun(text: CharArray, index: Int, count: Int, contextIndex: Int, contextCount: Int, x: Float, y: Float, isRtl: Boolean, paint: Paint) {
            note(String(text, index, count), x, paint); super.drawTextRun(text, index, count, contextIndex, contextCount, x, y, isRtl, paint)
        }
        override fun drawTextRun(text: CharSequence, start: Int, end: Int, contextStart: Int, contextEnd: Int, x: Float, y: Float, isRtl: Boolean, paint: Paint) {
            note(text.substring(start, end), x, paint); super.drawTextRun(text, start, end, contextStart, contextEnd, x, y, isRtl, paint)
        }
    }

    private fun check(what: String, view: View, height: Int, want: List<Pair<String, Double>>, width: Int = 486) {
        view.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, if (height == 0) MeasureSpec.UNSPECIFIED else MeasureSpec.EXACTLY))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val rec = Recorder(Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888))
        view.draw(rec)
        for ((text, x) in want) {
            val drawn = rec.starts.firstOrNull { it.first == text } ?: throw AssertionError("$what: no '$text' in ${rec.starts.map { it.first }}")
            val got = drawn.second - view.width / 2f
            assertEquals("$what: '$text'", x, got.toDouble(), 0.2)
        }
    }

    private fun climate(vararg more: Pair<String, Any?>) = EntityState(
        "climate.living_room", "heat",
        mapOf("friendly_name" to "Living Room", "hvac_modes" to listOf("off", "heat"), "min_temp" to 7, "max_temp" to 30, "target_temp_step" to 0.5) + more,
    ).also(store::putLocal)

    @Test fun oneTargetAndTheReadingInMoreInfo() {
        val s = climate("supported_features" to 1, "temperature" to 22, "current_temperature" to 21.5, "hvac_action" to "heating")
        val view = MoreInfoClimateView(ctx(), s.entityId).apply { bind(s) }
        check("More Info", view, 0, listOf("22" to -62.13, ".0" to 33.23, "21.5 \u00B0C" to -49.0), width = 798)
    }

    @Test fun aRangesTwoTargetsOnACard() {
        climate("supported_features" to 2, "target_temp_low" to 20, "target_temp_high" to 24, "current_temperature" to 22.5, "hvac_action" to "idle")
        val view = ThermostatCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "thermostat", "entity": "climate.living_room"}""")))
        check("the range", view, 0, listOf("Idle" to -19.97, "20" to -142.25, "24" to 18.0))
    }

    @Test fun aHumidifiersTargetAndItsUnitBesideIt() {
        store.putLocal(EntityState("humidifier.bedroom", "on", mapOf("friendly_name" to "Bedroom Humidifier", "humidity" to 45, "current_humidity" to 41, "min_humidity" to 30, "max_humidity" to 80, "action" to "humidifying", "device_class" to "humidifier")))
        val view = HumidifierCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "humidifier", "entity": "humidifier.bedroom"}""")))
        check("the humidifier", view, 0, listOf("Humidifying" to -66.05, "45" to -59.32, "%" to 39.02))
    }
}
