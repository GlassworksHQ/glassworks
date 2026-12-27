/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ClimateHandle
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.ThermostatDialView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.cos
import kotlin.math.sin

/** What a theme colors by a state's or a field's variable, as Home Assistant's `stateColorCss` and `ha-combo-box-item` read it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ThemeStateColorsTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    private fun context(vars: Map<String, String>, dark: Boolean = true, store: EntityStore = EntityStore()) = testContext(
        activity, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog.parse(JSONObject().put("themes", JSONObject().put("T", JSONObject(vars))).put("default_theme", "T")), dark, "T"),
    )

    /** The color of the ring's thumb at [share] of the ring, from the start: its border, 10.5 of 320 units from its middle. */
    private fun thumb(dial: ThermostatDialView, share: Float): String {
        val size = 320
        dial.measure(View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY))
        dial.layout(0, 0, size, size)
        val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { dial.draw(Canvas(it)) }
        val a = Math.toRadians(135.0 + 270.0 * share)
        // Outwards, where no arc is.
        val r = 145 + 10.5
        return Integer.toHexString(b.getPixel((160 + r * cos(a)).toInt(), (160 + r * sin(a)).toInt()))
    }

    private fun dial(vars: Map<String, String>, mode: String, kind: ThermostatDialView.() -> Unit = {}): String =
        thumb(ThermostatDialView(context(vars), "°C").apply { kind(); bind(0.0, 100.0, 1.0, 20.0, 50.0, mode, null) }, 0.5f)

    @Test fun aModesColorIsTheThemes() {
        for ((mode, color) in listOf("heat" to "ffff6f22", "cool" to "ff2196f3", "auto" to "ff4caf50", "dry" to "ffff9800", "fan_only" to "ff00bcd4", "heat_cool" to "ffffc107", "off" to "ff9e9e9e")) {
            assertEquals("$mode, by default", color, dial(emptyMap(), mode))
        }
        for (mode in listOf("heat", "cool", "auto", "dry", "fan_only", "heat_cool")) {
            assertEquals(mode, "ff123456", dial(mapOf("state-climate-$mode-color" to "#123456"), mode))
            assertEquals("$mode, another's", dial(emptyMap(), mode), dial(mapOf("state-climate-other-color" to "#123456"), mode))
        }
        assertEquals("through HA's own color", "ff123456", dial(mapOf("deep-orange-color" to "#123456"), "heat"))
        assertEquals("a value that isn't a color", "ffff6f22", dial(mapOf("state-climate-heat-color" to "banana"), "heat"))
        // `--state-climate-heat-cool-color` is what HA's page declares, and nothing reads it.
        assertEquals("ffffc107", dial(mapOf("state-climate-heat-cool-color" to "#123456"), "heat_cool"))
        assertEquals("ff123456", dial(mapOf("state-climate-active-color" to "#123456"), "heat_cool"))
        assertEquals("ff123456", dial(mapOf("state-active-color" to "#123456"), "heat_cool"))
    }

    @Test fun aWaterHeatersAndAHumidifiersToo() {
        for ((mode, color) in listOf("eco" to "ff4caf50", "electric" to "ffff9800", "gas" to "ffff9800", "heat_pump" to "ffff9800", "high_demand" to "ffff6f22", "performance" to "ffff6f22")) {
            assertEquals("$mode, by default", color, dial(emptyMap(), mode) { waterHeater = true })
            assertEquals(mode, "ff123456", dial(mapOf("state-water_heater-$mode-color" to "#123456"), mode) { waterHeater = true })
        }
        assertEquals("a mode HA has no color for is an active one's", "ffffc107", dial(emptyMap(), "boost") { waterHeater = true })
        assertEquals("ff2196f3", dial(emptyMap(), "on") { humidifier = true })
        assertEquals("ff123456", dial(mapOf("state-humidifier-on-color" to "#123456"), "on") { humidifier = true })
        for (own in listOf("humidifier", "dehumidifier")) {
            val vars = mapOf("state-humidifier-$own-on-color" to "#123456", "state-humidifier-on-color" to "#654321")
            assertEquals("ff123456", dial(vars, "on") { humidifier = true; deviceClass = own })
            assertEquals("without a device class HA doesn't ask for that name", "ff654321", dial(vars, "on") { humidifier = true })
        }
        assertEquals("a climate's own", "ff2196f3", dial(mapOf("state-climate-on-color" to "#123456"), "on") { humidifier = true })
    }

    /** `stateColorCss` for a state that isn't an active one; a range's two ends ask for "off" whatever the state is. */
    @Test fun offHasAColorOfItsOwn() {
        fun ends(vars: Map<String, String>, mode: String) = ThermostatDialView(context(vars), "°C").apply { bind(0.0, 100.0, 1.0, 50.0, null, mode, null, low = 30.0, high = 70.0) }
            .let { listOf(thumb(it, 0.3f), thumb(it, 0.7f)) }
        val vars = mapOf("state-climate-off-color" to "#111111", "state-climate-inactive-color" to "#222222", "state-inactive-color" to "#333333")
        for ((set, color) in listOf(vars to "ff111111", vars - "state-climate-off-color" to "ff222222", mapOf("state-inactive-color" to "#333333") to "ff333333", emptyMap<String, String>() to "ff9e9e9e")) {
            assertEquals("$set", color, dial(set, "off"))
            assertEquals("$set", listOf(color, color), ends(set, "off"))
        }
        assertEquals("one that's on isn't", "ffff6f22", dial(vars, "heat"))
        assertEquals("ff222222", dial(vars, "unknown"))
        assertEquals(listOf("ff111111", "ff111111"), ends(vars, "unknown"))
        assertEquals("a climate's own", "ff333333", dial(vars, "off") { waterHeater = true })
        assertEquals("ff123456", dial(mapOf("state-water_heater-off-color" to "#123456"), "off") { waterHeater = true })
        assertEquals("ff123456", dial(mapOf("state-humidifier-dehumidifier-off-color" to "#123456"), "off") { humidifier = true; deviceClass = "dehumidifier" })
    }

    @Test fun aRangesEndsAreHeatsAndCools() {
        val vars = mapOf("state-climate-heat-color" to "#aa0000", "state-climate-cool-color" to "#0000aa")
        fun range(mode: String) = ThermostatDialView(context(vars), "°C").apply { bind(0.0, 100.0, 1.0, 50.0, null, mode, null, low = 30.0, high = 70.0) }
        assertEquals(listOf("ffaa0000", "ff0000aa"), listOf(thumb(range("heat_cool"), 0.3f), thumb(range("heat_cool"), 0.7f)))
        assertEquals("the buttons under it", listOf(0xFFAA0000.toInt(), 0xFF0000AA.toInt()), ClimateHandle.entries.map(range("heat_cool")::handleColor))
        assertEquals("off", listOf("ff9e9e9e", "ff9e9e9e"), listOf(thumb(range("off"), 0.3f), thumb(range("off"), 0.7f)))
    }

    @Test fun aDropdownsLabel() {
        fun label(vars: Map<String, String>, dark: Boolean = true): String {
            val store = EntityStore().apply { putLocal(EntityState("input_select.mood", "Evening", mapOf("friendly_name" to "Mood", "options" to listOf("Evening", "Morning")))) }
            val card = EntitiesCardView(context(vars, dark, store), LovelaceParser.parseCard(JSONObject("""{"type":"entities","entities":["input_select.mood"]}""")))
            fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
            return Integer.toHexString(all(card).filterIsInstance<TextView>().single { it.text.toString() == "Mood" }.currentTextColor)
        }
        assertEquals("99ffffff", label(emptyMap()))
        assertEquals("99000000", label(emptyMap(), dark = false))
        assertEquals("ff123456", label(mapOf("mdc-select-label-ink-color" to "#123456")))
        assertEquals("ff123456", label(mapOf("input-label-ink-color" to "#123456")))
        assertEquals("ff123456", label(mapOf("input-label-ink-color" to "var(--secondary-text-color)", "secondary-text-color" to "#123456")))
        assertEquals("the select's own first", "ff123456", label(mapOf("mdc-select-label-ink-color" to "#123456", "input-label-ink-color" to "#654321")))
    }
}
