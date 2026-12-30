/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaGraph
import dev.glassworks.engine.vitro.cards.WeatherCardView
import dev.glassworks.engine.vitro.data.EntityState
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** January's weather card has the room its forecast will take, so the card under it stays where it is (#5278). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WeatherFirstReadTest {
    private var open: FirstReadPage? = null
    private fun weather(state: String = "sunny") =
        EntityState("weather.home", state, mapOf("friendly_name" to "Home", "temperature" to 12.2, "temperature_unit" to "°C", "humidity" to 76))

    private fun page(
        type: String = "daily", version: String? = "2027.1.0", density: Float = 1f, more: String = "", sections: Boolean = false, state: String = "sunny", width: Int = 480,
    ): FirstReadPage {
        open?.close()
        return FirstReadPage(version, """{"type":"weather-forecast","entity":"weather.home","forecast_type":"$type"$more}""", density, width, listOf(weather(state)), sections = sections)
            .also { open = it }
    }

    private fun forecast(type: String, count: Int = 8) = JSONObject().put("type", type).put("forecast", JSONArray().apply {
        val step = when (type) { "hourly" -> 1; "twice_daily" -> 12; else -> 24 } * 3_600_000L
        repeat(count) { i ->
            put(JSONObject().put("datetime", HaGraph.isoString(VitroClock.now() + i * step)).put("condition", "cloudy").put("temperature", 15 + i).apply {
                if (type != "hourly") put("templow", 7 + i)
                if (type == "twice_daily") put("is_daytime", i % 2 == 0)
            })
        }
    })

    private val FirstReadPage.card get() = all().filterIsInstance<WeatherCardView>().single()
    private val FirstReadPage.reads get() = subscriptions("weather/subscribe_forecast")
    private fun FirstReadPage.answer(event: JSONObject) { reads.last { !it.ended }.event(event); idle() }
    private fun FirstReadPage.shows(text: String) = all(card).any { it is TextView && it.isShown && it.text.toString() == text }

    @After fun close() { open?.close() }

    @Test fun nothingMovesAtAnyDensity() {
        for (density in FirstReadPage.DENSITIES) for (sections in listOf(false, true)) for (type in listOf("daily", "hourly", "twice_daily")) {
            for (more in listOf("", ""","show_current":false""", ""","forecast_slots":3""")) {
                val p = page(type, density = density, sections = sections, more = more)
                p.idle(100)
                p.answer(forecast(type))
                assertEquals("$type$more at $density, sections $sections: ${p.places}", 1, p.places.size)
                assertNull(p.card.loadingSlot)
                assertTrue(p.shows("15°"))
            }
        }
    }

    @Test fun everyWidthKeepsItsPlace() {
        for (width in listOf(150, 250, 340, 1280)) for (type in listOf("daily", "twice_daily")) {
            val p = page(type, width = width, density = 1.5f)
            p.answer(forecast(type))
            assertEquals("$width $type", 1, p.places.size)
        }
    }

    @Test fun aForecastAloneNeverShowsTheConditionsFirst() {
        val p = page(more = ""","show_current":false""")
        p.idle(10_100)
        assertNull(p.card.loadingSlot)
        assertFalse(p.shows("Home"))
        assertEquals(View.INVISIBLE, p.card.standIn.visibility)
        p.answer(forecast("daily"))
        assertFalse(p.shows("Home"))
        assertEquals(View.VISIBLE, p.card.standIn.visibility)
        assertEquals("one request", 1, p.reads.size)
        assertTrue(p.watchers.isEmpty())
    }

    @Test fun anEmptyOrRefusedForecastMovesOnceToTheConditions() {
        for (refused in listOf(false, true)) {
            val p = page(more = ""","show_current":false""")
            if (refused) { p.reads.single().failed(JSONObject().put("code", "forecast_not_supported")); p.idle() }
            else p.answer(forecast("daily", 0))
            assertNull(p.card.loadingSlot)
            assertTrue(p.shows("Home"))
            assertEquals(2, p.places.size)
        }
    }

    @Test fun laterAnswersAreFollowedWithoutASecondWait() {
        val p = page()
        p.answer(forecast("daily"))
        p.watchers.toList().forEach { heard -> heard(false); heard(true) }
        p.idle()
        assertTrue(p.shows("15°"))
        p.answer(forecast("daily", 5))
        assertEquals(1, p.places.size)
        p.root.removeView(p.page)
        p.idle()
        p.root.addView(p.page)
        p.idle()
        assertTrue("its last forecast, until the next", p.shows("15°"))
        assertNull(p.card.loadingSlot)
        assertEquals(1, p.places.size)
    }

    @Test fun anUnavailableEntityWaitsForNothing() {
        val p = page(state = "unavailable")
        assertNull(p.card.loadingSlot)
        p.store.putLocal(weather())
        p.idle()
        p.answer(forecast("daily"))
        assertEquals("once, as it's back", 2, p.places.size)
        val gone = page()
        assertNotNull(gone.card.loadingSlot)
        gone.store.putLocal(weather("unavailable"))
        gone.idle()
        assertNull(gone.card.loadingSlot)
    }

    @Test fun withoutARequestNothingIsHeld() {
        for (p in listOf<() -> FirstReadPage>({ page("legacy") }, { page(more = ""","show_forecast":false""") })) {
            val it = p()
            assertNull(it.card.loadingSlot)
            assertTrue(it.reads.isEmpty())
            assertTrue(it.shows("Home"))
        }
    }

    @Test fun aHiddenCardAsksNothingAndHoldsNoTimer() {
        val p = page(more = ""","visibility":[{"condition":"state","entity":"input_boolean.gate","state":"on"}]""")
        p.idle(20_000)
        assertTrue(p.reads.isEmpty())
        assertTrue(p.watchers.isEmpty())
        p.store.putLocal(EntityState("input_boolean.gate", "on", emptyMap()))
        p.idle()
        assertNotNull(p.card.loadingSlot)
        val at = p.below()
        p.answer(forecast("daily"))
        assertEquals(at, p.below())
    }

    @Test fun earlierReleasesAndAnUnknownOneAreAsBefore() {
        for (version in listOf("2026.10.0", "2026.11.3", "2026.12.4", null)) {
            val p = page(version = version)
            assertNull(p.card.loadingSlot)
            assertTrue(p.shows("Home"))
            assertEquals(View.VISIBLE, p.card.standIn.visibility)
            assertEquals(1, p.subscriptions("forecast").size)
            assertTrue(p.reads.isEmpty())
        }
    }
}
