/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HaGraph
import dev.glassworks.engine.vitro.cards.WeatherCardView
import dev.glassworks.engine.vitro.data.EntityState
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    private val FirstReadPage.waits get() = card.standIn.visibility == View.INVISIBLE
    private val FirstReadPage.reads get() = subscriptions("weather/subscribe_forecast")
    private fun FirstReadPage.answer(event: JSONObject) { reads.last { !it.ended }.event(event); idle() }
    private fun FirstReadPage.shows(text: String) = all(card).any { it is TextView && it.isShown && it.text.toString() == text }

    @After fun close() { open?.close() }

    @Test fun tapsOnTheWaitingForecastNeverReachTheCard() {
        for (density in FirstReadPage.DENSITIES) {
            val p = page(density = density)
            val days = p.card.standIn
            p.touch(days)
            p.idle(600)
            assertTrue(p.card.room.shows)
            p.touch(days)
            p.touch(days) { p.answer(forecast("daily")) }
            assertEquals("a finger that started on the forecast placeholder", emptyList<String>(), p.opened)
            // The real days have their own horizontal scroller. It gets the very next gesture.
            val actions = mutableListOf<Int>()
            days.setOnTouchListener { _, event -> actions += event.actionMasked; false }
            p.touch(days)
            assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP), actions)
        }
    }

    @Test fun aWaitingForecastKeepsTheCardsOwnActionButTakesNoHoldOrDoubleTap() {
        val p = page(more = ""","show_current":false,"hold_action":{"action":"more-info"},"double_tap_action":{"action":"more-info"}""")
        val days = p.card.standIn
        p.idle(600)
        p.touch(days) { p.idle(800) }
        p.touch(days)
        p.touch(days)
        p.idle(600)
        assertTrue(p.opened.isEmpty())
        assertFalse(days.isShown)
        assertTrue(p.card.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals(listOf("weather.home"), p.opened)
    }

    @Test fun thePageCanScrollFromTheWaitingForecast() {
        val p = page()
        val scroll = requireNotNull(p.page.currentScroll())
        scroll.getChildAt(0).minimumHeight = 2 * p.root.height
        p.idle(600)
        p.touch(p.card.standIn, dy = -90)
        val moved = scroll.scrollY
        assertTrue(moved > 0)
        p.touch(p.card.standIn, dy = 90)
        assertTrue(scroll.scrollY < moved)
        assertTrue(p.opened.isEmpty())
    }

    @Test fun nothingMovesAtAnyDensity() {
        for (density in FirstReadPage.DENSITIES) for (sections in listOf(false, true)) for (type in listOf("daily", "hourly", "twice_daily")) {
            for (more in listOf("", ""","show_current":false""", ""","forecast_slots":3""")) {
                val p = page(type, density = density, sections = sections, more = more)
                p.idle(100)
                p.answer(forecast(type))
                assertEquals("$type$more at $density, sections $sections: ${p.places}", 1, p.places.size)
                assertFalse(p.waits)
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
        assertFalse(p.shows("Home"))
        p.idle(600)
        assertTrue(p.waits && p.card.room.shows)
        assertFalse(p.shows("Home"))
        assertEquals(View.INVISIBLE, p.card.standIn.visibility)
        p.answer(forecast("daily"))
        assertFalse(p.shows("Home"))
        assertEquals(View.VISIBLE, p.card.standIn.visibility)
        assertEquals("one request", 1, p.reads.size)
        assertFalse(p.card.room.shows)
    }

    @Test fun anEmptyOrRefusedForecastMovesOnceToTheConditions() {
        for (refused in listOf(false, true)) {
            val p = page(more = ""","show_current":false""")
            if (refused) { p.reads.single().failed(JSONObject().put("code", "forecast_not_supported")); p.idle() }
            else p.answer(forecast("daily", 0))
            assertFalse(p.waits)
            assertTrue(p.shows("Home"))
            assertEquals(2, p.places.size)
        }
    }

    private fun FirstReadPage.refuse(code: String) { reads.last { !it.ended }.failed(JSONObject().put("code", code)); idle() }

    /** Home Assistant starts, and the integration isn't there yet: `invalid_entity_id`, and `_subscribed` cleared two seconds later. */
    @Test fun aForecastHomeAssistantIsNotReadyForIsAskedForAgain() {
        val p = page()
        val at = p.places.single()
        repeat(2) { n ->
            assertTrue(p.waits)
            p.refuse("invalid_entity_id")
            assertFalse("no room for what isn't asked for", p.waits)
            p.idle(1_900)
            assertEquals(n + 1, p.reads.size)
            p.idle(200)
            assertEquals(n + 2, p.reads.size)
        }
        assertTrue("and its room again", p.waits)
        assertEquals(at, p.places.last())
        p.idle(600)
        assertTrue(p.card.room.shows)
        p.answer(forecast("daily"))
        assertTrue(p.shows("15°"))
        assertEquals(at, p.below())
        assertFalse(p.card.room.shows)
        p.idle(60_000)
        assertEquals("answered: held", 3, p.reads.size)
        assertEquals("one at a time", 1, p.reads.count { !it.ended })
    }

    @Test fun anotherRefusalIsHeardOnce() {
        val p = page()
        p.refuse("forecast_not_supported")
        p.idle(60_000)
        p.store.putLocal(weather("rainy"))
        p.idle(60_000)
        assertEquals(1, p.reads.size)
        assertFalse(p.waits)
    }

    @Test fun anEntityThatComesLaterGetsItsForecast() {
        open?.close()
        val p = FirstReadPage("2027.1.0", """{"type":"weather-forecast","entity":"weather.home","forecast_type":"daily"}""", states = emptyList()).also { open = it }
        p.refuse("invalid_entity_id")
        p.idle(60_000)
        assertEquals("nothing to ask for", 1, p.reads.size)
        p.store.putLocal(weather())
        p.idle()
        assertEquals(2, p.reads.size)
        assertTrue(p.waits)
        p.answer(forecast("daily"))
        assertTrue(p.shows("15°"))
        p.store.putLocal(weather("rainy"))
        p.idle(60_000)
        assertEquals(2, p.reads.size)
    }

    @Test fun aRefusedCardBehindAConditionAsksWhileItShows() {
        val p = page(more = ""","visibility":[{"condition":"state","entity":"input_boolean.gate","state":"on"}]""")
        fun gate(state: String) { p.store.putLocal(EntityState("input_boolean.gate", state, emptyMap())); p.idle() }
        gate("on")
        p.refuse("invalid_entity_id")
        p.idle(2_100)
        assertEquals(2, p.reads.size)
        p.refuse("invalid_entity_id")
        gate("off")
        p.idle(60_000)
        // For its first seconds out of sight it goes on as if it still showed.
        val hidden = p.reads.size
        p.idle(60_000)
        assertEquals("hidden: not asked", hidden, p.reads.size)
        assertTrue(hidden <= 3 && p.reads.all { it.ended })
        gate("on")
        assertEquals("shown again: asked at once", hidden + 1, p.reads.size)
        assertTrue(p.waits)
        p.answer(forecast("daily"))
        assertTrue(p.shows("15°"))
        // A refusal nothing is asked again for by itself is asked for again too, as the card comes back.
        val other = page(more = ""","visibility":[{"condition":"state","entity":"input_boolean.gate","state":"on"}]""")
        fun switch(state: String) { other.store.putLocal(EntityState("input_boolean.gate", state, emptyMap())); other.idle(20_000) }
        switch("on")
        other.refuse("forecast_not_supported")
        switch("off")
        switch("on")
        assertEquals(2, other.reads.size)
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
        assertFalse(p.waits)
        assertEquals(1, p.places.size)
    }

    @Test fun anUnavailableEntityWaitsForNothing() {
        val p = page(state = "unavailable")
        p.idle(600)
        assertFalse(p.card.room.shows)
        p.store.putLocal(weather())
        p.idle()
        p.answer(forecast("daily"))
        assertEquals("once, as it's back", 2, p.places.size)
        val gone = page()
        gone.idle(600)
        assertTrue(gone.card.room.shows)
        gone.store.putLocal(weather("unavailable"))
        gone.idle()
        assertFalse(gone.card.room.shows)
    }

    @Test fun withoutARequestNothingIsHeld() {
        for (p in listOf<() -> FirstReadPage>({ page("legacy") }, { page(more = ""","show_forecast":false""") })) {
            val it = p()
            assertFalse(it.waits)
            assertTrue(it.reads.isEmpty())
            assertTrue(it.shows("Home"))
        }
    }

    @Test fun aHiddenCardAsksNothingAndHoldsNoTimer() {
        val p = page(more = ""","visibility":[{"condition":"state","entity":"input_boolean.gate","state":"on"}]""")
        p.idle(20_000)
        assertTrue(p.reads.isEmpty())
        assertFalse(p.card.room.shows)
        p.store.putLocal(EntityState("input_boolean.gate", "on", emptyMap()))
        p.idle()
        assertTrue(p.waits)
        val at = p.below()
        p.answer(forecast("daily"))
        assertEquals(at, p.below())
    }

    @Test fun earlierReleasesAndAnUnknownOneAreAsBefore() {
        for (version in listOf("2026.10.0", "2026.11.3", "2026.12.4", null)) {
            val p = page(version = version)
            assertFalse(p.waits)
            assertTrue(p.shows("Home"))
            assertEquals(View.VISIBLE, p.card.standIn.visibility)
            assertEquals(1, p.subscriptions("forecast").size)
            assertTrue(p.reads.isEmpty())
        }
    }
}
