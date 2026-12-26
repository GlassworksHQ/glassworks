/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.cards.EntityCardView
import dev.glassworks.engine.vitro.cards.HaStateDisplay
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.TableIntlSource
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A state as HA's `computeStateToParts` writes it (compute_state_display.ts, frontend 20261125.6): money (#3661), numeric
 * sensors whose state isn't a number (#3668), and units an integration translates (#3665). The expected texts are what
 * Firefox 159, the browser the panel's GeckoView comes from, writes for HA's options.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class HaMoneyTest {
    private val before = HaLocale.current

    @Before
    fun english() = locale("en")

    @After
    fun reset() {
        HaLocale.set(before, notify = false)
        HaDisplay.reset()
    }

    private fun locale(language: String, numbers: String = "language") =
        HaLocale.set(FrontendLocale(language = language, numberFormat = numbers), notify = false)

    private fun money(state: String, unit: String? = "USD", id: String = "sensor.cost", step: Any? = null) =
        EntityState(id, state, mapOf("device_class" to "monetary", "unit_of_measurement" to unit) + (if (step == null) emptyMap() else mapOf("step" to step)))

    private fun text(state: String, unit: String? = "USD") = money(state, unit).formattedState()

    @Test
    fun moneyIsWrittenAsTheLanguageWritesIt() {
        val expected = mapOf(
            "en" to listOf("\$12.50", "-\$1,234.00", "CHF\u00A05.00", "¥1,234.00"),
            "de" to listOf("12,50\u00A0\$", "-1.234,00\u00A0\$", "5,00\u00A0CHF", "1.234,00\u00A0¥"),
            "de-CH" to listOf("\$\u00A012.50", "\$-1'234.00", "CHF\u00A05.00", "¥\u00A01'234.00"),
            "nl" to listOf("US\$\u00A012,50", "US\$\u00A0-1.234,00", "CHF\u00A05,00", "JP¥\u00A01.234,00"),
            "he" to listOf("\u200F12.50\u00A0\u200F\$", "\u200F\u200E-1,234.00\u00A0\u200F\$", "\u200F5.00\u00A0\u200FCHF", "\u200F1,234.00\u00A0\u200F¥"),
        )
        for ((language, texts) in expected) {
            locale(language)
            assertEquals(language, texts, listOf(text("12.5"), text("-1234"), text("5", "CHF"), text("1234", "JPY")))
        }
    }

    @Test
    fun theNumberFormatPicksTheLanguageOfMoneyToo() {
        locale("en", "decimal_comma")
        assertEquals("1.234,50\u00A0€", text("1234.5", "EUR"))
        locale("en", "none")
        assertEquals("€1234.50", text("1234.5", "EUR"))
        locale("de", "comma_decimal")
        assertEquals("€1,234.50", text("1234.5", "EUR"))
    }

    @Test
    fun malayalamGroupsMoneyByThrees() {
        locale("ml")
        assertEquals("\$1,234,567.50", text("1234567.5"))
        assertEquals("a plain number by twos", "12,34,567.5", HaFormat.formatNumber("1234567.5"))
    }

    @Test
    fun aLowerCaseCodeIsACurrencyAndAnotherUnitIsNot() {
        assertEquals("\$12.50", text("12.5", "usd"))
        assertEquals("12.5\u00A0USD/kWh", text("12.5", "USD/kWh"))
        assertEquals("12.5\u00A0€", text("12.5", "€"))
        assertEquals("12.5", text("12.5", null))
    }

    @Test
    fun aStateThatIsNoNumberHasNoUnit() {
        assertEquals("n/a", text("n/a"))
        assertEquals("even with a unit that's no currency", "n/a", text("n/a", "USD/kWh"))
        assertEquals("\$0.00", text(""))
        assertEquals("\$", text("Infinity"))
    }

    @Test
    fun thePrecisionSetsTheDecimalsAndAWholeStepLeavesThePlainNumber() {
        HaDisplay.applyRegistry(JSONObject("""{"entities": [{"ei": "sensor.exact", "pl": "x", "dp": 0}, {"ei": "sensor.fine", "pl": "x", "dp": 4}]}"""))
        assertEquals("\$13", money("12.5", id = "sensor.exact").formattedState())
        assertEquals("\$12.5000", money("12.5", id = "sensor.fine").formattedState())
        // `maximumFractionDigits: 0` under the two decimals: Intl throws, and HA falls back to the number and its unit.
        assertEquals("5\u00A0USD", money("5", id = "number.budget", step = 1).formattedState())
        assertEquals("\$5.50", money("5.5", id = "number.budget", step = 1).formattedState())
        assertEquals("\$5.00", money("5", id = "number.budget", step = 0.5).formattedState())
    }

    @Test
    fun theEntityCardPutsTheUnitWhereTheLanguageDoes() {
        val s = money("-12.5")
        val none = JSONObject()
        assertEquals("-12.50" to "\$", EntityCardView.valueAndUnit(none, s))
        assertTrue(EntityCardView.unitComesFirst(none, s))
        assertEquals("a card's own unit follows the value", "-12.50" to "bucks", EntityCardView.valueAndUnit(JSONObject("""{"unit": "bucks"}"""), s))
        assertFalse(EntityCardView.unitComesFirst(JSONObject("""{"unit": "bucks"}"""), s))
        locale("de")
        assertEquals("-12,50" to "\$", EntityCardView.valueAndUnit(none, s))
        assertFalse(EntityCardView.unitComesFirst(none, s))
        assertEquals("" , EntityCardView.valueAndUnit(none, money("unavailable")).second)
    }

    @Test
    fun aNumericSensorsWordsStayAsTheyAre() {
        HaDisplay.applyTranslations(JSONObject("""{"resources": {"component.sensor.entity_component._.state.standby": "Bereit"}}"""), true, listOf("sensor"))
        fun state(attributes: Map<String, Any?>) = EntityState("sensor.pump", "standby", attributes).formattedState()
        assertEquals("standby", state(mapOf("state_class" to "measurement")))
        assertEquals("standby", state(mapOf("device_class" to "power")))
        assertEquals("standby\u00A0W", state(mapOf("unit_of_measurement" to "W")))
        assertEquals("a sensor of words is translated", "Bereit", state(emptyMap()))
    }

    @Test
    fun aUnitFollowsTheUsersLanguageWhenItsIntegrationTranslatesIt() {
        HaDisplay.applyRegistry(JSONObject("""{"entities": [{"ei": "sensor.queue", "pl": "mail", "tk": "queue"}]}"""))
        val s = EntityState("sensor.queue", "3", mapOf("unit_of_measurement" to "messages", "state_class" to "measurement"))
        assertEquals("3\u00A0messages", s.formattedState())
        HaDisplay.applyTranslations(JSONObject("""{"resources": {"component.mail.entity.sensor.queue.unit_of_measurement": "Nachrichten"}}"""), false, listOf("mail"))
        assertEquals("3\u00A0Nachrichten", s.formattedState())
        assertEquals("3" to "Nachrichten", EntityCardView.valueAndUnit(JSONObject(), s))
    }

    @Test
    fun largeNumbersInNestedAttributesKeepTheirJavaScriptValue() {
        val s = EntityState("sensor.counter", "1", emptyMap())
        val data = mapOf("readings" to listOf(1e20, -1e20, 1e21, 1e-7))
        assertEquals("""{"readings":[100000000000000000000,-100000000000000000000,1e+21,1e-7]}""",
            HaStateDisplay.attributeValue(s, "readings", data, JSONObject()))
    }

    @Test
    fun aMediaDurationKeepsItsLeadingZero() {
        val s = EntityState("media_player.tv", "playing", emptyMap())
        fun shown(seconds: Number) = HaStateDisplay.attributeValue(s, "media_duration", seconds, JSONObject())
        assertEquals(listOf("02:03", "1:02:03", "00:45"), listOf(shown(123), shown(3723), shown(45)))
        // home-assistant/frontend#56704 (0b9b812) floors the duration before splitting it.
        assertEquals("03:33", shown(213.787))
        assertEquals("00:59", shown(59.9))
        assertEquals("01:03", shown(63.217829))
        assertEquals("59:59", shown(3599.9999))
        assertEquals("1:00:00", shown(3600.0))
        assertEquals("-01:04", shown(-63.5))
    }

    @Test
    fun anAmountThatIsNoStateHasTheCurrencysOwnDecimals() {
        // `formatNumber(value, locale, {style: "currency", currency})`, as the energy charts write a cost.
        fun cost(v: Double, code: String = "USD") = HaFormat.formatCurrency(v, code)
        assertEquals(listOf("\$1,234.00", "\$0.13", "-\$0.00", "\$∞"), listOf(cost(1234.0), cost(0.125), cost(-0.0), cost(Double.POSITIVE_INFINITY)))
        assertEquals("no cents, unless there are some", listOf("¥1,234", "¥1,234.5"), listOf(cost(1234.0, "JPY"), cost(1234.5, "jpy")))
        assertEquals("three decimals, cut to two", "KWD\u00A01.24", cost(1.235, "KWD"))
        assertEquals("the forint has two in the panel's browser", "HUF\u00A05.00", cost(5.0, "HUF"))
        assertEquals("a code nobody knows is one all the same", "XYZ\u00A05.00", cost(5.0, "XYZ"))
        assertEquals(listOf(null, null), listOf(cost(5.0, "€"), cost(5.0, "")))
        locale("he")
        assertEquals("\u200F\u200E-1,234.50\u00A0\u200F₪", cost(-1234.5, "ILS"))
        locale("en", "none")
        assertEquals("€1234.50", cost(1234.5, "EUR"))
    }

    @Test
    fun everyTableWritesMoney() {
        for (tag in TableIntlSource.languages) {
            val data = TableIntlSource.data(tag)
            val dollars = data.currency("USD", negative = false)
            assertNotNull(tag, dollars)
            assertEquals("$tag: an unknown code is its own symbol", "XYZ", data.currency("XYZ", negative = true)!!.symbol)
        }
        assertNull(HaFormat.moneyParts("1", "US"))
    }
}
