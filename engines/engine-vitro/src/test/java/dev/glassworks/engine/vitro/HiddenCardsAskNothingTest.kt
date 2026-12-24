/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.CardGate
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/**
 * A card its `visibility` or a conditional's `conditions` hide asks Home Assistant for nothing (#3834): HA takes such a
 * card out of the page (`hui-card.ts` `_setElementVisibility`, in 20260930.5, 20261028.8 and 20261125.6). Its
 * subscriptions end a few seconds after it hides, and are made again as it shows.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h1600dp")
class HiddenCardsAskNothingTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore()
    private var now = 1_795_543_680_000L

    /** One subscription Home Assistant was asked for, and whether it still runs. */
    private class Sub(val what: String, val event: (String) -> Unit) {
        var live = true
    }

    /** What was asked, each once it's sent, and every subscription made. */
    private val asked = ArrayList<String>()
    private val subs = ArrayList<Sub>()
    private val running: List<String> get() = subs.filter { it.live }.map { it.what }

    @After fun unfreeze() = VitroClock.reset()

    private fun hold(what: String, event: (String) -> Unit = {}): () -> Unit {
        asked += what
        val sub = Sub(what, event).also(subs::add)
        return { sub.live = false }
    }

    private fun gate(on: Boolean) = store.putLocal(EntityState("input_boolean.gate", if (on) "on" else "off", emptyMap()))

    private fun idle(ms: Long = 500) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    private fun show(view: String): VitroView {
        VitroClock.freeze(now)
        for ((id, state) in listOf("sensor.temp" to "21.5", "weather.home" to "sunny", "calendar.home" to "off", "todo.home" to "2", "light.desk" to "on")) {
            store.putLocal(EntityState(id, state, mapOf("friendly_name" to id.substringAfter('.'), "unit_of_measurement" to "°C", "state_class" to "measurement", "supported_features" to 3)))
        }
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.holdFirstBuildForStatesMs = 0
        vv.useTestSession(
            testSession(
                store = store,
                haBase = FakeHaServer.BASE,
                accessToken = { FakeHaServer.TOKEN },
                callWs = { msg, _ -> asked += msg.getString("type") },
                fetchHistory = { _, _, _ -> asked += "history" },
                fetchStateHistory = { _, _, _, _, _ -> asked += "history" },
                subscribeTemplate = { _, onRendered -> hold("template", onRendered) },
                subscribeForecast = { _, _, _ -> hold("forecast") },
                subscribeWs = { msg, _, _ -> hold(msg.getString("type")) },
                subscribeWsFresh = { msg, _, _ -> hold(msg().getString("type")) },
                now = { now },
            ),
        )
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [$view]}""")), null)
        activity.setContentView(vv)
        idle(3_000)
        return vv
    }

    private val on = """[{"condition": "state", "entity": "input_boolean.gate", "state": "on"}]"""
    private fun masonry(card: String) = """{"cards": [$card]}"""
    private fun own(card: String) = JSONObject(card).put("visibility", JSONArray(on)).toString()

    private val cards = mapOf(
        "history-graph" to """{"type": "history-graph", "entities": ["sensor.temp"]}""",
        "sensor" to """{"type": "sensor", "entity": "sensor.temp", "graph": "line"}""",
        "tile with a trend" to """{"type": "tile", "entity": "sensor.temp", "features": [{"type": "trend-graph"}]}""",
        "calendar" to """{"type": "calendar", "entities": ["calendar.home"]}""",
        "logbook" to """{"type": "logbook", "target": {"entity_id": ["light.desk"]}}""",
        "todo-list" to """{"type": "todo-list", "entity": "todo.home"}""",
        "statistic" to """{"type": "statistic", "entity": "sensor.temp", "period": {"calendar": {"period": "day"}}, "stat_type": "mean"}""",
        "statistics-graph" to """{"type": "statistics-graph", "entities": ["sensor.temp"]}""",
        "weather-forecast" to """{"type": "weather-forecast", "entity": "weather.home", "forecast_type": "daily"}""",
        "clock-weather-card" to """{"type": "custom:clock-weather-card", "entity": "weather.home"}""",
        "markdown" to """{"type": "markdown", "content": "{{ states('sensor.temp') }}"}""",
        "mushroom-template-card" to """{"type": "custom:mushroom-template-card", "primary": "{{ states('sensor.temp') }}"}""",
        "mini-graph-card" to """{"type": "custom:mini-graph-card", "entities": ["sensor.temp"]}""",
    )

    /** Whether [text] is on the page and shown. */
    private fun reads(root: View, text: String): Boolean =
        root is TextView && root.text.toString() == text && root.isShown || root is ViewGroup && (0 until root.childCount).any { reads(root.getChildAt(it), text) }

    /** What is asked from now on, within [ms]. */
    private fun askedIn(ms: Long, change: () -> Unit): List<String> {
        asked.clear()
        change()
        idle(ms)
        return asked.toList()
    }

    /** Hidden it asks nothing; shown it asks, once; hidden for a while nothing runs; shown again what ran runs again. */
    private fun waits(name: String, view: String) {
        subs.clear()
        gate(false)
        assertEquals("$name, hidden", emptyList<String>(), askedIn(3_000) { show(view) })
        val first = askedIn(3_000) { gate(true) }
        assertTrue("$name asks as it shows", first.isNotEmpty())
        assertEquals("$name asks once: $first", first.distinct().size, first.size - if (name == "clock-weather-card") 1 else 0)
        val ran = running
        assertEquals("$name, hidden again", emptyList<String>(), askedIn(60_000) { gate(false) })
        assertEquals("$name, hidden again, runs", emptyList<String>(), running)
        val again = askedIn(3_000) { gate(true) }
        assertEquals("$name, shown again, runs", ran, running)
        assertTrue("$name, shown again: $again", again.containsAll(ran))
        // Gone from the page, nothing of it is left.
        activity.setContentView(View(activity))
        idle()
        assertEquals("$name, gone", emptyList<String>(), running)
    }

    @Test fun aCardItsVisibilityHidesAsksForNothing() {
        for ((name, card) in cards) waits(name, masonry(own(card)))
    }

    @Test fun soDoesOneInsideAHiddenCard() {
        val graph = cards.getValue("history-graph")
        val stack = JSONObject("""{"type": "vertical-stack", "cards": [$graph]}""").put("visibility", JSONArray(on)).toString()
        waits("a stack's", masonry(stack))
        waits("a conditional's", masonry("""{"type": "conditional", "conditions": $on, "card": $graph}"""))
        waits("a grid section's", """{"type": "sections", "sections": [{"type": "grid", "cards": [${own(graph)}]}]}""")
        waits("a panel view's", """{"type": "panel", "cards": [${own(graph)}]}""")
        // Its own condition holds: the stack's hides it all the same, and it shows only while both do.
        val both = """[{"condition": "state", "entity": "light.desk", "state": "on"}]"""
        val inner = JSONObject(graph).put("visibility", JSONArray(both)).toString()
        waits("a card with conditions of its own", masonry(JSONObject("""{"type": "vertical-stack", "cards": [$inner]}""").put("visibility", JSONArray(on)).toString()))
        subs.clear(); gate(true)
        show(masonry(JSONObject("""{"type": "vertical-stack", "cards": [$inner]}""").put("visibility", JSONArray(on)).toString()))
        assertEquals(listOf("history/stream"), running)
        store.putLocal(EntityState("light.desk", "off", emptyMap()))
        idle(6_000)
        assertEquals("only the inner one hides", emptyList<String>(), running)
        gate(false); idle(6_000)
        store.putLocal(EntityState("light.desk", "on", emptyMap()))
        idle(6_000)
        assertEquals("the stack is hidden", emptyList<String>(), running)
        gate(true); idle()
        assertEquals(listOf("history/stream"), running)
    }

    @Test fun aConditionThatFlipsEndsNothing() {
        for (name in listOf("history-graph", "calendar", "logbook", "todo-list", "statistics-graph", "mini-graph-card", "weather-forecast")) {
            subs.clear(); gate(true)
            show(masonry(own(cards.getValue(name))))
            val ran = subs.filter { it.live }
            val flips = askedIn(500) { repeat(10) { gate(it % 2 == 1); idle(1_000) } }
            assertEquals("$name asks nothing more", emptyList<String>(), flips)
            assertEquals("$name keeps what it had", ran, subs.filter { it.live })
            assertEquals("$name, hidden for less than the wait", ran.size, running.size)
        }
    }

    @Test fun aCardThatShowsAgainDrawsWhatItHadAtOnce() {
        gate(true)
        val vv = show(masonry(own(cards.getValue("markdown"))))
        subs.single().event("Warm inside")
        idle()
        assertTrue(reads(vv, "Warm inside"))
        gate(false); idle(60_000)
        assertEquals(false, reads(vv, "Warm inside"))
        gate(true); idle(400)
        assertTrue("before the new answer", reads(vv, "Warm inside"))
        subs.last { it.live }.event("Cold inside")
        idle()
        assertTrue("and then the new one", reads(vv, "Cold inside"))
    }

    /** `show_empty: false` hides the card by its text: it goes on asking for that, unless its conditions hide it. */
    @Test fun aCardThatHidesItselfStillAsks() {
        val card = """{"type": "markdown", "content": "{{ states('sensor.temp') }}", "show_empty": false}"""
        gate(true)
        val vv = show(masonry(own(card)))
        subs.single().event("")
        idle(60_000)
        assertEquals(listOf("template"), running)
        subs.single().event("Back")
        idle()
        assertTrue(reads(vv, "Back"))
        gate(false); idle(6_000)
        assertEquals(emptyList<String>(), running)
    }

    @Test fun aCardWithoutConditionsAsksAsItOpens() {
        for (name in listOf("calendar", "logbook", "todo-list", "history-graph")) {
            val first = askedIn(0) { show(masonry(cards.getValue(name))) }
            assertEquals("$name asks once: $first", first.distinct(), first)
        }
    }

    @Test fun aSubscriptionEndedWhileItStartsIsLetGo() {
        val gate = CardGate(null, shown = true)
        val ended = ArrayList<Int>()
        var n = 0
        gate.hold { val i = ++n; if (i == 1) gate.hide(); { ended += i } }
        assertEquals("hidden as it started", listOf(1), ended)
        gate.show()
        assertEquals(2, n)
        val end = gate.hold { { ended += 9 } }
        end(); end()
        assertEquals("ended once", listOf(1, 9), ended)
        gate.hide(); gate.hide()
        assertEquals(listOf(1, 9, 2), ended)
        assertEquals(0, gate.running)
        // Questions wait, the last of each kind.
        val asked = ArrayList<String>()
        gate.ask({ "a" }) { asked += "old" }
        gate.ask({ "b" }) { asked += "other" }
        gate.ask({ "a" }) { asked += "new" }
        assertEquals(emptyList<String>(), asked)
        gate.show()
        assertEquals(listOf("other", "new"), asked)
        gate.ask({ "a" }) { asked += "now" }
        assertEquals("now", asked.last())
    }
}
