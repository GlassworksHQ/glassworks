/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.view.View.MeasureSpec
import dev.glassworks.engine.vitro.cards.GeckoBigNumber
import dev.glassworks.engine.vitro.cards.HumidifierCardView
import dev.glassworks.engine.vitro.cards.ThermostatCardView
import dev.glassworks.engine.vitro.cards.ThermostatDialView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.roundToInt

/**
 * The small dial's info column at w150 (#2977): HA's `ha-big-number` is as tall as its decimals-and-unit column (38.55
 * CSS px at 32 px) where that outgrows the whole part's 35.84 line, so its column is 2.71 px taller than Vitro's was:
 * on the device run (main, 50264193350) Vitro's label sat 2 device px low and its number and current temperature 2
 * high. HA's baselines are that run's (1.5x): each text box's top plus the face's ascent as GeckoView rounds it up,
 * snapped to a device px, measured from the card's top. "Heating" at (184.85 - 40) x 1.5 + 20 = 237.3, "21" at
 * (208.35 - 40) x 1.5 + 45 = 297.5 (298), ".0" at (224.33 - 40) x 1.5 + 19 = 295.5 (296), "19.5 °C" at
 * (249.8 - 40) x 1.5 + 20 = 334.7 (335); the range has the same column. The humidifier's unit sits beside its number,
 * a row shorter than the whole part, so its column doesn't change: "Humidifying" at 239.3, "41%" at 333.7.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class ThermostatSmallDialColumnTest {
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

    /** Every text the dial draws, with the baseline it's drawn at in the dial's own coordinates. */
    private class Recorder(bmp: Bitmap) : Canvas(bmp) {
        val texts = ArrayList<Pair<String, Float>>()
        override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
            // The current reading has both "label" and "secondary". Only its color is secondary.
            if (text.startsWith("19.5")) assertSame(VitroFonts.system(500), paint.typeface)
            texts += text to y
            super.drawText(text, x, y, paint)
        }
    }

    /** [v]'s top in [card]: the dial is a child view, 182 device px down at w150. */
    private fun topIn(card: View, v: View): Int = if (v === card) 0 else v.top + topIn(card, v.parent as View)

    /** The dial's texts on the card at w150 in a 312 px sections cell, each at the device px Skia draws its baseline
     * on (a no-break space read as a space).
     */
    private fun baselines(card: View): Map<String, Int> {
        card.measure(
            MeasureSpec.makeMeasureSpec((150f * dp).toInt(), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec((312f * dp).toInt(), MeasureSpec.EXACTLY),
        )
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        val dial = all(card).single { it is ThermostatDialView }
        val rec = Recorder(Bitmap.createBitmap(dial.width, dial.height, Bitmap.Config.ARGB_8888))
        dial.draw(rec)
        val top = topIn(card, dial)
        return rec.texts.associate { (text, y) -> text.replace('\u00A0', ' ').replace('\u202F', ' ') to (top + y).roundToInt() }
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun thermostat(entity: String, state: String, attrs: Map<String, Any?>): Map<String, Int> {
        store.putLocal(EntityState(entity, state, attrs))
        return baselines(ThermostatCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "thermostat", "entity": "$entity"}"""))))
    }

    @Test fun theHeatingThermostatsColumnIsAsTallAsHas() {
        // s-thermostat-base.
        val drawn = thermostat(
            "climate.climate_heat", "heat",
            mapOf(
                "friendly_name" to "Hallway Thermostat", "hvac_modes" to listOf("off", "heat"), "min_temp" to 7,
                "max_temp" to 30, "target_temp_step" to 0.5, "current_temperature" to 19.5, "temperature" to 21,
                "hvac_action" to "heating", "supported_features" to 385,
            ),
        )
        assertEquals("the label ($drawn)", 237, drawn["Heating"])
        assertEquals("the whole part ($drawn)", 298, drawn["21"])
        assertEquals("the decimals ($drawn)", 296, drawn[".0"])
        assertEquals("the current temperature ($drawn)", 335, drawn["19.5 °C"])
    }

    @Test fun theRangesColumnIsAsTallAsHas() {
        // thermostat-heat-cool.
        val drawn = thermostat(
            "climate.living_room", "heat_cool",
            mapOf(
                "friendly_name" to "Living Room", "hvac_modes" to listOf("off", "heat", "cool", "heat_cool"), "min_temp" to 7,
                "max_temp" to 35, "target_temp_step" to 0.5, "current_temperature" to 22.5, "temperature" to null,
                "target_temp_high" to 24, "target_temp_low" to 20, "hvac_action" to "idle", "supported_features" to 386,
            ),
        )
        assertEquals("the label ($drawn)", 237, drawn["Idle"])
        assertEquals("the low end ($drawn)", 298, drawn["20"])
        assertEquals("the high end ($drawn)", 298, drawn["24"])
        assertEquals("the decimals ($drawn)", 296, drawn[".0"])
        assertEquals("the current temperature ($drawn)", 335, drawn["22.5 °C"])
    }

    @Test fun theHumidifiersColumnStaysPut() {
        // s-humidifier-base.
        store.putLocal(
            EntityState(
                "humidifier.humidifier_on", "on",
                mapOf(
                    "min_humidity" to 30, "max_humidity" to 80, "available_modes" to listOf("normal", "eco"),
                    "current_humidity" to 41, "humidity" to 45, "mode" to "normal", "action" to "humidifying",
                    "device_class" to "humidifier", "supported_features" to 1, "friendly_name" to "Nursery Humidifier",
                ),
            ),
        )
        val drawn = baselines(HumidifierCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "humidifier", "entity": "humidifier.humidifier_on"}"""))))
        assertEquals("the label ($drawn)", 239, drawn["Humidifying"])
        assertEquals("the current humidity ($drawn)", 333, drawn["41%"])
    }

    @Test fun theNumbersBoxIsTheTallerOfItsWholePartAndItsAddon() {
        // In CSS px (dp 1): 32 px, its decimals at 0.42 em and its unit at 0.33 em.
        assertEquals(17.8752f + 12.672f + 8f, GeckoBigNumber.height(32f, 13.44f, 10.56f, false, 1f), 0.001f)
        assertEquals(2f * (17.8752f + 12.672f + 8f), GeckoBigNumber.height(64f, 26.88f, 21.12f, false, 2f), 0.001f)
        // 57 px: the whole part's 63.84 line is the taller.
        assertEquals(63.84f, GeckoBigNumber.height(57f, 23.94f, 18.81f, false, 1f), 0.001f)
        // The unit beside the number (a humidifier): the whole part's line.
        assertEquals(35.84f, GeckoBigNumber.height(32f, 13.44f, 10.56f, true, 1f), 0.001f)
    }
}
