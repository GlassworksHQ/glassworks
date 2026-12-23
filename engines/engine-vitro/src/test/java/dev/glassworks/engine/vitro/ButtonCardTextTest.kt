/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ButtonCardTemplates
import dev.glassworks.engine.vitro.cards.CustomButtonCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.MdiIconView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** What button-card 7.1.1 writes: `computeStateDisplay` (#3693), `_buildName` and `_buildLabel` (#3694), and a blank `show_*` (#3695). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ButtonCardTextTest {
    private val activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private var version = "2026.12.2"
    private val ctx by lazy { testContext(activity, session = testSession(store, haConfig = { JSONObject().put("version", version) })) }

    @After fun restore() {
        HaLocale.reset()
        HaDisplay.reset()
    }

    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) List(v.childCount) { all(v.getChildAt(it)) }.flatten() else emptyList()

    private fun view(options: String, templates: String = "{}"): View {
        val raw = ButtonCardTemplates.expand(JSONObject("""{"type": "custom:button-card"$options}"""), JSONObject(templates))!!
        val v = CustomButtonCardView(ctx, LovelaceParser.parseCard(raw))
        activity.setContentView(v)
        shadowOf(Looper.getMainLooper()).idle()
        return v
    }

    private fun texts(options: String, templates: String = "{}"): List<String> =
        all(view(options, templates)).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE && it.text.isNotEmpty() }.map { it.text.toString() }

    /** The state it writes for [state] with these attributes, or null when it writes none. */
    private fun state(id: String, state: String, vararg attributes: Pair<String, Any?>, options: String = ""): String? =
        state(id, state, attributes.toMap(), options)

    private fun state(id: String, state: String, attributes: Map<String, Any?>, options: String = ""): String? {
        store.putLocal(EntityState(id, state, attributes))
        val texts = texts(""", "entity": "$id", "show_name": false, "show_state": true$options""")
        assertTrue("$id, $state: one text or none, not $texts", texts.size <= 1)
        return texts.firstOrNull()
    }

    private fun language(tag: String, numbers: String = "language") = HaLocale.set(FrontendLocale(language = tag, numberFormat = numbers), notify = false)

    @Test fun aDurationIsAClock() {
        fun duration(value: String, unit: String) = state("sensor.wash", value, "device_class" to "duration", "unit_of_measurement" to unit)
        for ((value, unit, shown) in listOf(
            Triple("65", "min", "1:05:00"), Triple("5", "min", "5:00"), Triple("42", "s", "42"), Triple("1.25", "s", "1.250"),
            Triple("90.5", "s", "1:30"), Triple("2.5", "h", "2:30:00"), Triple("1.5", "d", "36:00:00"), Triple("7", "ms", "0.007"),
            Triple("3661", "s", "1:01:01"), Triple("0", "min", "0"), Triple("-5", "min", "0"), Triple("soon", "min", "0"),
        )) assertEquals("$value $unit", shown, duration(value, unit))
        assertEquals("a unit it doesn't convert", "3 weeks", duration("3", "weeks"))
        assertEquals("no unit: a number", "3", state("sensor.wash", "3", "device_class" to "duration", "state_class" to "measurement"))
    }

    @Test fun anUpdateIsItsVersion() {
        fun update(state: String, vararg a: Pair<String, Any?>) = state("update.core", state, a.toMap())
        assertEquals("2026.12.3", update("on", "latest_version" to "2026.12.3"))
        assertEquals("Installing", update("on", "latest_version" to "2026.12.3", "in_progress" to true))
        assertEquals("Installing (42%)", update("on", "in_progress" to 42, "supported_features" to 5))
        assertEquals("no progress to tell", "Installing", update("on", "in_progress" to 42, "supported_features" to 1))
        assertEquals("not started", "2", update("on", "latest_version" to "2", "in_progress" to 0, "supported_features" to 1))
        assertEquals("nothing to say", null, update("on"))
        assertEquals("Up-to-date", update("off", "latest_version" to "2", "installed_version" to "2", "skipped_version" to null))
        assertEquals("skipped", "3", update("off", "latest_version" to "3", "skipped_version" to "3"))
        assertEquals("no version at all", "Unavailable", update("off"))
    }

    @Test fun noStateIsInTheUsersLanguage() {
        language("de")
        HaText.install("de", mapOf("state.default.unavailable" to "Nicht verfügbar", "state.default.unknown" to "Unbekannt"))
        try {
            assertEquals("Nicht verfügbar", state("sensor.a", "unavailable", "unit_of_measurement" to "°C"))
            assertEquals("Unbekannt", state("light.a", "unknown"))
        } finally {
            HaText.reset()
        }
        language("en")
        assertEquals("Unavailable", state("light.a", "unavailable"))
    }

    @Test fun aPercentHasItsLanguagesSpaceAndAUnitAPlainOne() {
        fun humidity(options: String = "") = state("sensor.h", "41.5", "unit_of_measurement" to "%", options = options)
        for ((tag, shown) in listOf("en" to "41.5%", "de" to "41,5 %", "fr" to "41,5 %", "sv" to "41,5 %", "es" to "41,5%",
            // button-card lists Czech as "cz", which Home Assistant never says.
            "cs" to "41,5%")) {
            language(tag)
            assertEquals(tag, shown, humidity())
        }
        language("en")
        assertEquals("21 °C", state("sensor.t", "21", "unit_of_measurement" to "°C"))
        assertEquals("its own unit", "41.5 rh", humidity(""", "units": "rh""""))
        assertEquals("180 °", state("sensor.t", "180", "unit_of_measurement" to "°"))
        assertEquals("text keeps the unit", "low °C", state("sensor.t", "low", "unit_of_measurement" to "°C"))
    }

    @Test fun precisionIsTheCardsForAnyNumber() {
        for (id in listOf("counter.a", "number.a", "input_number.a")) {
            assertEquals(id, "4.0", state(id, "4", "step" to 1, options = """, "numeric_precision": 1"""))
            assertEquals("$id, as text", "4.00", state(id, "4", "step" to 1, options = """, "numeric_precision": "2""""))
            assertEquals(id, "4", state(id, "4.0", "step" to 1))
            assertEquals("$id, a step of tenths", "4.3", state(id, "4.27", "step" to 0.1))
            assertEquals("$id, as reported", "4.270", state(id, "4.270"))
        }
        HaDisplay.applyRegistry(JSONObject("""{"entities": [{"ei": "sensor.p", "dp": 1}]}"""))
        fun power(options: String) = state("sensor.p", "12.345", "unit_of_measurement" to "W", options = options)
        assertEquals("the entity's own", "12.3 W", power(""))
        assertEquals("the card's", "12.35 W", power(""", "numeric_precision": 2"""))
        assertEquals("a blank one: as reported", "12.345 W", power(""", "numeric_precision": null"""))
    }

    @Test fun aWordIsHomeAssistantsAndTextStays() {
        assertEquals("On", state("light.a", "on", "brightness" to 128))
        HaDisplay.applyTranslations(JSONObject().put("resources", JSONObject()
            .put("component.sensor.entity_component._.name", "Sensor").put("component.light.entity_component._.state.on", "Ein")), true, listOf("sensor", "light"))
        assertEquals("Ein", state("light.a", "on"))
        assertEquals("low_battery", state("sensor.a", "low_battery"))
        assertEquals("a numeric class with no unit is text here", "5.0", state("sensor.a", "5.0", "device_class" to "humidity"))
    }

    @Test fun aNameOrALabelMayBeANumber() {
        store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Desk")))
        fun name(options: String, templates: String = "{}") = texts(""", "entity": "light.a"$options""", templates)
        assertEquals(listOf("1984"), name(""", "name": 1984"""))
        assertEquals(listOf("true"), name(""", "name": true"""))
        for (blank in listOf("0", "null", "\"\"", "false")) assertEquals(blank, listOf("Desk"), name(""", "name": $blank"""))
        assertEquals(listOf("Desk", "7"), name(""", "show_label": true, "label": 7"""))
        assertEquals(listOf("Desk"), name(""", "show_label": true, "label": 0"""))
        assertEquals("a state's", listOf("3", "4"), name(""", "name": 1, "label": 2, "show_label": true, "state": [{"value": "on", "name": 3, "label": 4}]"""))
        assertEquals(listOf("Desk", "12"), name(""", "show_state": true, "state_display": 12"""))
        store.putLocal(EntityState("light.front_porch", "on", emptyMap()))
        assertEquals("no name anywhere", listOf("front porch"), texts(""", "entity": "light.front_porch""""))
    }

    @Test fun aNameMayBeTheNamePickers() {
        HaDisplay.applyRegistry(JSONObject("""{"entities": [{"ei": "light.a", "en": "Ceiling", "di": "d1", "ai": "study"}]}"""))
        HaDisplay.applyDevices(JSONArray("""[{"id": "d1", "name": "Hue bridge"}]"""))
        HaDisplay.applyAreas(JSONArray("""[{"area_id": "study", "name": "Study"}]"""))
        store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Hue bridge Ceiling")))
        fun name(json: String, more: String = "", templates: String = "{}") = texts(""", "entity": "light.a", "name": $json$more""", templates).joinToString("|")
        assertEquals("Ceiling", name("""{"type": "entity"}"""))
        assertEquals("Study Ceiling", name("""[{"type": "area"}, {"type": "entity"}]"""))
        assertEquals("Hue bridge / Ceiling", name("""[{"type": "device"}, {"type": "text", "text": "/"}, {"type": "entity"}]"""))
        assertEquals("text alone needs no entity", listOf("Good night"), texts(""", "name": [{"type": "text", "text": "Good"}, {"type": "text", "text": "night"}]"""))
        assertEquals("a part with no entity to read", emptyList<String>(), texts(""", "name": {"type": "area"}"""))
        // `mergeConfig`: the card's name replaces its template's, it doesn't add to it.
        val template = """{"room": {"name": [{"type": "area"}]}}"""
        assertEquals("Study", texts(""", "entity": "light.a", "template": "room"""", template).joinToString("|"))
        assertEquals("Ceiling", name("""[{"type": "entity"}]""", """, "template": "room"""", template))
        assertEquals("a state's too", "Ceiling", texts(""", "entity": "light.a", "template": "s", "state": [{"id": "x", "value": "on", "name": [{"type": "entity"}]}]""",
            """{"s": {"state": [{"id": "x", "name": [{"type": "area"}]}]}}""").joinToString("|"))
    }

    /** `unsafeHTML`: a character reference is its character, in a friendly name as in a configured one. */
    @Test fun aFriendlyNameIsDecoded() {
        store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Heating &amp; cooling &#176;")))
        assertEquals(listOf("Heating & cooling °"), texts(""", "entity": "light.a""""))
        assertEquals("Heating & cooling °", spoken(""", "entity": "light.a", "show_name": false"""))
    }

    /** A reference to no character stays as it's written: it never stops the card. */
    @Test fun aReferenceToNoCharacterStaysAsItIs() {
        for (ref in listOf("&#x110000;", "&#1114112;", "&#xD800;", "&#57343;", "&#0;", "&#99999999999999999999;", "&#xFFFFFFFFFF;", "&copy;")) {
            store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Desk $ref")))
            assertEquals(listOf("Desk $ref"), texts(""", "entity": "light.a""""))
        }
        store.putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "&#x10FFFF;&#xD7FF;&#x1F525;")))
        assertEquals(listOf("\uDBFF\uDFFF\uD7FF\uD83D\uDD25"), texts(""", "entity": "light.a""""))
    }

    private fun spoken(options: String): String? =
        all(view(options)).first { it.javaClass.simpleName == "Surface" }.contentDescription?.toString()

    /** `formatEntityName(state, undefined)`: the registry's parts from Home Assistant 2026.11, the friendly name before. */
    @Test fun withNoNameItIsWhatThatHomeAssistantCallsIt() {
        fun entity(id: String, own: String?, nextPart: String?) = JSONObject().put("ei", id).put("en", own ?: JSONObject.NULL).put("di", "d1").put("ai", "study")
            .apply { if (nextPart != null) put("np", nextPart) }
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray(listOf(
            entity("light.area", "Ceiling", null), entity("light.linked", "Ceiling", "device"), entity("light.main", null, null)))))
        HaDisplay.applyDevices(JSONArray("""[{"id": "d1", "name": "Hue bridge"}]"""))
        fun both(id: String, friendly: String?): String {
            store.putLocal(EntityState(id, "on", if (friendly == null) emptyMap() else mapOf("friendly_name" to friendly)))
            val drawn = texts(""", "entity": "$id"""").joinToString("|")
            assertEquals("$id: spoken as drawn", drawn, spoken(""", "entity": "$id", "show_name": false"""))
            return drawn
        }
        for (v in listOf("2026.11.0", "2026.12.2")) {
            version = v
            assertEquals("$v: an area of its own", "Ceiling", both("light.area", "Hue bridge Ceiling"))
            assertEquals("$v: named after its device", "Hue bridge Ceiling", both("light.linked", "Old name"))
            assertEquals("$v: the device's main entity", "Hue bridge", both("light.main", "Old name"))
            assertEquals("$v: not in the registry", "Desk", both("light.loose", "Desk"))
            assertEquals("$v: no name at all", "front porch", both("light.front_porch", null))
        }
        version = "2026.10.4"
        assertEquals("Hue bridge Ceiling", both("light.area", "Hue bridge Ceiling"))
        assertEquals("Old name", both("light.linked", "Old name"))
        assertEquals("front porch", both("light.front_porch", null))
    }

    /** button-card's own `formatNumber`: `none` leaves the text as it is, and `quote_decimal`, which it doesn't know, is the language's. */
    @Test fun numbersFollowTheFormatsButtonCardKnows() {
        fun power(options: String = "") = state("sensor.p", "1234.5678", "unit_of_measurement" to "W", options = options)
        for ((tag, format, shown) in listOf(
            Triple("en", "none", "1234.5678 W"), Triple("de", "none", "1234.5678 W"),
            Triple("en", "quote_decimal", "1,234.57 W"), Triple("de", "quote_decimal", "1.234,57 W"),
            Triple("en", "decimal_comma", "1.234,57 W"),
        )) {
            language(tag, format)
            assertEquals("$tag, $format", shown, power(""", "numeric_precision": 2"""))
        }
        language("en", "none")
        assertEquals("1234.5678", state("sensor.cost", "1234.5678", "device_class" to "monetary", "unit_of_measurement" to "EUR", options = """, "numeric_precision": 1"""))
    }

    @Test fun moneyIsInTheUsersFormat() {
        fun money(value: String, code: String = "EUR", options: String = "") =
            state("sensor.cost", value, "device_class" to "monetary", "unit_of_measurement" to code, options = options)?.replace('\u00A0', ' ')?.replace('\u202F', ' ')
        assertEquals("€12.34", money("12.34"))
        assertEquals("-$1,234.50", money("-1234.5", "USD"))
        assertEquals("the card's currency", "$12.34", money("12.34", options = """, "units": "USD""""))
        assertEquals("the card's precision", "€12.3400", money("12.34", options = """, "numeric_precision": 4"""))
        assertEquals("€12", money("12.34", options = """, "numeric_precision": 0"""))
        assertEquals("two decimals for any currency", "¥1,200.00", money("1200", "JPY"))
        assertEquals("not a currency: a number and its unit", "0.31 EUR/kWh", money("0.31", "EUR/kWh"))
        assertEquals("not a number", "soon", money("soon"))
        language("de")
        assertEquals("12,34 €", money("12.34"))
        assertEquals("-1.234,50 €", money("-1234.5"))
        assertEquals("12,3 €", money("12.34", options = """, "numeric_precision": 1"""))
        language("en", "decimal_comma")
        assertEquals("12,34 €", money("12.34"))
    }

    /** `_applyConfig` puts its defaults under the card's own keys, so a blank one is off, but only `false` hides the name. */
    @Test fun aBlankShowOptionIsOff() {
        store.putLocal(EntityState("sensor.t", "21", mapOf("friendly_name" to "Desk", "unit_of_measurement" to "°C")))
        fun shown(options: String): String {
            val v = view(""", "entity": "sensor.t", "icon": "mdi:lamp"$options""")
            val seen = all(v).filter { it.visibility == View.VISIBLE }
            return (seen.filterIsInstance<MdiIconView>().map { "icon" } + seen.filterIsInstance<TextView>().filter { it.text.isNotEmpty() }.map { it.text.toString() }).joinToString()
        }
        assertEquals("icon, Desk", shown(""))
        assertEquals("Desk", shown(""", "show_icon": null"""))
        assertEquals("Desk", shown(""", "show_icon": 0"""))
        assertEquals("icon, Desk", shown(""", "show_icon": "false""""))
        assertEquals("icon, Desk", shown(""", "show_name": null"""))
        assertEquals("icon", shown(""", "show_name": false"""))
        assertEquals("icon, Desk, 21 °C", shown(""", "show_state": true"""))
        assertEquals("icon, Desk, 21 °C", shown(""", "show_state": 1"""))
        assertEquals("icon, Desk, 21", shown(""", "show_state": true, "show_units": null"""))
        assertEquals("icon, Desk", shown(""", "show_state": null, "show_label": null, "label": "x""""))
    }
}
