/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View.MeasureSpec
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
import kotlin.math.roundToInt

/**
 * The thermostat's big number (`ha-big-number`) on its baselines as GeckoView draws them (#2235): its whole part and
 * decimals were a device px high on the device run, on the card and in More Info alike, where the label above them sat
 * where HA's does. HA's baselines are main fac8502's run 50215717885 (s-thermostat-base at w324, 1.5x): each run's
 * text box top plus the face's ascent as GeckoView rounds it up (the box is ceil(ascent) + ceil(descent) tall),
 * snapped to a device px. "Heating" (16 CSS px): (221.617 - 104) x 1.5 + 23 = 199.4, drawn at 199. "21" (57 CSS px):
 * (250.333 - 104) x 1.5 + 80 = 299.5, at 300: 101 px under the label. ".0" (23.93 CSS px): (281.667 - 104) x 1.5 + 34 =
 * 300.5, at 301: 102 under it. Measured from the label, so the card's place in the cell doesn't count.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class ThermostatBigNumberBaselineTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val dp: Float get() = activity.resources.displayMetrics.density

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN },
        callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )

    /** Every text the card draws, with the baseline it's drawn at. */
    private class Recorder(bmp: Bitmap) : Canvas(bmp) {
        val texts = ArrayList<Pair<String, Float>>()
        override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
            texts += text to y
            super.drawText(text, x, y, paint)
        }
    }

    /** s-thermostat-base: the hallway thermostat heating to 21 °C, current 19.5 °C, in a 312 px sections cell. */
    private fun baselines(widthCss: Float): Map<String, Float> {
        store.putLocal(
            EntityState(
                "climate.climate_heat", "heat",
                mapOf(
                    "friendly_name" to "Hallway Thermostat", "hvac_modes" to listOf("off", "heat"), "min_temp" to 7,
                    "max_temp" to 30, "target_temp_step" to 0.5, "current_temperature" to 19.5, "temperature" to 21,
                    "hvac_action" to "heating", "supported_features" to 385,
                ),
            ),
        )
        val c = ThermostatCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "thermostat", "entity": "climate.climate_heat"}""")))
        c.measure(
            MeasureSpec.makeMeasureSpec((widthCss * dp).toInt(), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec((312f * dp).toInt(), MeasureSpec.EXACTLY),
        )
        c.layout(0, 0, c.measuredWidth, c.measuredHeight)
        val rec = Recorder(Bitmap.createBitmap(c.measuredWidth, c.measuredHeight, Bitmap.Config.ARGB_8888))
        c.draw(rec)
        return rec.texts.toMap()
    }

    @Test fun theBigNumbersWholePartAndDecimalsSitOnGeckoViewsBaselines() {
        val drawn = baselines(324f)
        // Drawn at whole device px: Skia rounds a text's baseline as GeckoView snaps it.
        val label = drawn.getValue("Heating").roundToInt()
        assertEquals("the whole part, under the label (${drawn["21"]}, ${drawn["Heating"]})", 101, drawn.getValue("21").roundToInt() - label)
        assertEquals("the decimals, under the label (${drawn[".0"]}, ${drawn["Heating"]})", 102, drawn.getValue(".0").roundToInt() - label)
    }
}
