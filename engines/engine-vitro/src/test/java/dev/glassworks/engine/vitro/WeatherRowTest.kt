/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.EntityRowSupport
import dev.glassworks.engine.vitro.cards.WeatherForecastHelpers
import dev.glassworks.engine.vitro.cards.WeatherRow
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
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
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import kotlin.math.roundToInt

/** `hui-weather-entity-row` ([WeatherRow]) and the row types that are their entity's own, as HA's frontend 20261125.5 has them. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [29], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
class WeatherRowTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private val opened = ArrayList<String>()
    private val asked = ArrayList<String>()
    private var stopped = 0
    private var push: ((JSONArray) -> Unit)? = null
    private var refuse: ((JSONObject?) -> Unit)? = null

    /** Noon, UTC, 12 September 2026. */
    private val noon = 1789214400000L
    private var now = noon

    @After fun leftToRight() = HaLocale.set(FrontendLocale(), notify = false)

    private fun ctx() = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> },
        navigate = {}, openMoreInfo = { opened += it },
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        subscribeWs = { msg, onEvent, onError ->
            asked += "${msg.getString("entity_id")} ${msg.getString("forecast_type")}"
            push = { onEvent(JSONObject().put("type", msg.getString("forecast_type")).put("forecast", it)) }
            refuse = onError;
            { stopped++ }
        },
        now = { now },
    )

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun put(state: String, vararg attrs: Pair<String, Any?>, id: String = "weather.home") = store.putLocal(EntityState(id, state, attrs.toMap() + ("friendly_name" to "Home")))

    private val root by lazy { FrameLayout(activity).also { activity.setContentView(it) } }
    private fun show(row: String, wide: Int = 460): EntitiesCardView {
        val card = EntitiesCardView(ctx(), LovelaceParser.parseCard(JSONObject("""{"type": "entities", "entities": [$row]}""")))
        root.addView(card, FrameLayout.LayoutParams((wide * activity.resources.displayMetrics.density).roundToInt(), ViewGroup.LayoutParams.WRAP_CONTENT))
        repeat(3) { idle() }
        return card
    }

    private fun EntitiesCardView.row() = all(this).filterIsInstance<WeatherRow>().single()
    private fun TextView.shown() = if (visibility == View.VISIBLE) text.toString() else null
    private fun days(vararg list: String) = JSONArray("[${list.joinToString(",")}]")
    private fun day(d: Int, high: Any?, low: Any?, rain: Any? = null) =
        """{"datetime": "2026-09-${d}T12:00:00+00:00", "condition": "sunny", "temperature": $high, "templow": $low, "precipitation": $rain}"""

    @Test fun theEndIsTheTemperatureOverTodaysHighAndLow() {
        put("partlycloudy", "temperature" to 16.7, "temperature_unit" to "°C", "humidity" to 64, "supported_features" to 3)
        val row = show("\"weather.home\"").row()
        assertEquals("before the forecast: the humidity", listOf("16.7\u00A0°C", "64%"), listOf(row.temperature, row.extra).map { it.shown() })
        assertEquals(View.VISIBLE, row.extraIcon.visibility)
        push!!(days(day(12, 21.4, 0), day(13, 30, 1), day(14, 30, 1)))
        idle()
        assertEquals("a 0° low is a value, and a decimal stays", "21.4\u00A0°C / 0\u00A0°C", row.extra.shown())
        assertEquals("no icon beside it", View.GONE, row.extraIcon.visibility)
        val end = row.width - row.paddingRight
        assertEquals("both end at the row's end", listOf(end, end), listOf(row.temperature.right, row.extra.right))
        assertEquals("partlycloudy", row.picture.currentCondition)
    }

    @Test fun aForecastFromTomorrowShowsItsFirstPrecipitation() {
        put("rainy", "temperature" to 14, "temperature_unit" to "°C", "precipitation_unit" to "mm", "humidity" to 64, "supported_features" to 1)
        val row = show("\"weather.home\"").row()
        push!!(days(day(13, 20, 10, 2.35), day(14, 20, 10, 9), day(15, 20, 10)))
        idle()
        assertEquals("2.4\u00A0mm", row.extra.shown())
        assertEquals(View.VISIBLE, row.extraIcon.visibility)
        // `getForecast` needs more than two entries.
        push!!(days(day(12, 20, 10, 2), day(13, 20, 10, 9)))
        idle()
        assertEquals("64%", row.extra.shown())
    }

    @Test fun aStateWithoutATemperatureIsItsState() {
        put("unavailable", "temperature" to 3)
        val row = show("\"weather.home\"").row()
        assertEquals("Unavailable", row.temperature.shown())
        assertEquals(null, row.extra.shown())
        assertEquals("the entity's icon, as HA has no picture for it", listOf(View.GONE, View.VISIBLE), listOf(row.picture, row.glyph).map { it.visibility })
        put("exceptional")
        idle()
        assertEquals("Exceptional", row.temperature.text.toString().replaceFirstChar { it.uppercase() })
        assertEquals("HA's alert glyph", View.VISIBLE, row.picture.visibility)
    }

    /** `getDefaultForecastType`, and `connectedCallback`/`disconnectedCallback`. */
    @Test fun theForecastIsTheDailyOneAndHeldWhileTheRowIsThere() {
        fun type(features: Any?) = WeatherForecastHelpers.defaultForecastType(EntityState("weather.x", "sunny", mapOf("supported_features" to features)))?.wire
        assertEquals(listOf("daily", "twice_daily", "hourly", null, null), listOf(7, 6, 2, 0, null).map(::type))
        put("sunny", "supported_features" to 7)
        val card = show("\"weather.home\"")
        put("cloudy", "supported_features" to 7)
        idle()
        assertEquals(listOf("weather.home daily"), asked)
        root.removeView(card)
        idle()
        assertEquals(1, stopped)
        root.addView(card)
        idle()
        assertEquals(2, asked.size)
    }

    /** HA just started and the integration isn't there yet. HA's own row never asks again; this one does, at most every 30 s. */
    @Test fun aRefusedForecastIsAskedForAgainAtAChangeOfTheEntity() {
        fun state(t: Int) { put("cloudy", "temperature" to t, "supported_features" to 1); idle() }
        fun later(ms: Long) { now += ms; shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)) }
        state(1)
        val card = show("\"weather.home\"")
        refuse!!(JSONObject().put("code", "invalid_entity_id"))
        idle()
        later(60_000)
        assertEquals("nothing changed: not asked again", 1, asked.size)
        state(2)
        assertEquals("a change after 30 s asks at once", 2, asked.size)
        refuse!!(null)
        idle()
        later(10_000)
        state(3)
        state(4)
        assertEquals("one before 30 s waits", 2, asked.size)
        later(21_000)
        assertEquals("and asks once when they're over", 3, asked.size)
        push!!(days(day(12, 21, 10), day(13, 30, 1), day(14, 30, 1)))
        idle()
        assertTrue(card.row().extra.shown()!!.startsWith("21"))
        later(60_000)
        state(5)
        assertEquals("answered: held, not asked for", 3, asked.size)
        // A row taken off the page doesn't ask.
        refuse!!(null)
        idle()
        state(6)
        root.removeView(card)
        later(60_000)
        assertEquals(3, asked.size)
    }

    @Test fun itsNameSecondaryLineAndTapAreTheRowsOwnAndItsIconAndColorAreNot() {
        put("sunny", "temperature" to 20, "supported_features" to 0)
        val row = show("""{"type": "weather-entity", "entity": "weather.home", "name": "Garden", "icon": "mdi:home", "color": "red", "secondary_info": "entity-id"}""").row()
        assertEquals(listOf("Garden", "weather.home"), listOf(row.name, row.secondary!!).map { it.shown() })
        assertEquals("sunny", row.picture.currentCondition)
        assertEquals(View.GONE, row.glyph.visibility)
        row.performClick()
        assertEquals(listOf("weather.home"), opened)
    }

    /** A narrow row: the name keeps 60 px and the end breaks between its words, never inside the row's edges' reach. */
    @Test fun aNarrowRowKeepsTheNamesSixtyPixels() {
        put("sunny", "temperature" to 20, "temperature_unit" to "°C", "supported_features" to 1)
        val row = show("\"weather.home\"", wide = 220).row()
        push!!(days(day(12, 21.4, 10.8), day(13, 30, 1), day(14, 30, 1)))
        idle()
        assertEquals(60f, row.name.width / activity.resources.displayMetrics.density, 1f)
        assertTrue("${row.extra.lineCount} lines", row.extra.lineCount > 1)
        assertTrue(row.height >= (row.temperature.lineCount + row.extra.lineCount) * row.temperature.lineHeight - 2)
    }

    /** Right to left the row runs from the right; its end's lines keep `text-align: right` and `direction: ltr`. */
    @Test fun aRightToLeftPageTurnsTheRowAndNotItsEndsLines() {
        HaLocale.set(FrontendLocale(language = "he"), notify = false)
        put("rainy", "temperature" to 14, "temperature_unit" to "°C", "humidity" to 64)
        val row = show("\"weather.home\"").row()
        assertEquals("the picture is at the right", row.width - row.paddingRight, row.picture.right)
        assertTrue("the name is left of it", row.name.right <= row.picture.left)
        assertTrue("the end is left of the name", row.temperature.right <= row.name.left)
        assertEquals("both lines end together", row.temperature.right, row.extra.right)
        assertTrue("the icon stays before its text", row.extraIcon.right <= row.extra.left)
        assertEquals("from the row's end edge", row.paddingLeft, minOf(row.temperature.left, row.extraIcon.left))
    }

    /** `own` in the option list: each type is its domain's plain row, drawn as the row without a type is. */
    @Test fun aRowTypeThatIsItsDomainsOwnIsThePlainRow() {
        put("heat", "current_temperature" to 20.5, "temperature" to 21, id = "climate.hall")
        val plain = show("\"climate.hall\"")
        val typed = show("""{"type": "climate-entity", "entity": "climate.hall"}""")
        fun texts(c: EntitiesCardView) = all(c).filterIsInstance<TextView>().map { it.text.toString() }
        assertEquals(texts(plain), texts(typed))
        val config = LovelaceParser.parseCard(JSONObject("""{"type": "entities", "entities": [{"type": "climate-entity", "entity": "climate.hall"}]}"""))
        assertEquals(1, config.entities().size)
        assertEquals(EntityRowSupport.RowMode.CLIMATE, EntityRowSupport.rowMode(config.entities().single()))
    }
}
