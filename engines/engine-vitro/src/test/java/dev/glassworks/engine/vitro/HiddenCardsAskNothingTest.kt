/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.HomeSummaryCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardGate
import dev.glassworks.engine.vitro.ui.CardScope
import dev.glassworks.engine.vitro.ui.ViewBuildTag
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.WhileShown
import dev.glassworks.engine.vitro.ui.buildCard
import dev.glassworks.engine.vitro.ui.releaseBuildListeners
import dev.glassworks.engine.vitro.ui.whileShown
import dev.glassworks.engine.vitro.ui.wrapVisibility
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
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Rule

/**
 * A card its `visibility` or a conditional's `conditions` hide asks Home Assistant for nothing (#3834): HA takes such a
 * card out of the page (`hui-card.ts` `_setElementVisibility`, in 20260930.5, 20261028.8 and 20261125.6). Its
 * subscriptions end a few seconds after it hides, and are made again as it shows.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h1600dp")
class HiddenCardsAskNothingTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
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

    /** The questions with one answer, which only come when a test gives them, and who hears of the connection. */
    private val questions = ArrayList<Pair<String, (Boolean, Any?, JSONObject?) -> Unit>>()
    private val connection = ArrayList<(Boolean) -> Unit>()
    private var epoch = 1L

    private fun answer(type: String, result: Any?, error: JSONObject? = null) {
        questions.last { it.first == type }.second(error == null, result, error)
        idle(50)
    }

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
                callWs = { msg, done ->
                    asked += msg.getString("type")
                    questions += msg.getString("type") to done
                },
                watchConnection = { heard -> connection += heard; { connection -= heard } },
                haConnected = { true }, haConnectionEpoch = { epoch },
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
        val reconnected = askedIn(3_000) { for (up in listOf(false, true)) connection.toList().forEach { it(up) } }
        assertEquals("$name, hidden as the connection comes back", emptyList<String>(), reconnected)
        val again = askedIn(3_000) { gate(true) }
        assertEquals("$name, shown again, runs", ran, running)
        assertTrue("$name, shown again: $again", again.isNotEmpty() && again.containsAll(ran))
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

    /** Its answer comes in the seconds after it hid, and it's back before they're over: it goes on refreshing. */
    @Test fun aGraphAnsweredWhileItsHiddenForAMomentStillRefreshes() {
        gate(true)
        show(masonry(own(cards.getValue("statistics-graph"))))
        answer("recorder/get_statistics_metadata", JSONArray())
        gate(false); idle(1_000)
        answer("recorder/statistics_during_period", JSONObject())
        gate(true); idle(1_000)
        assertEquals(listOf("recorder/get_statistics_metadata"), askedIn(61 * 60_000L) {})
        // Hidden for good, it doesn't.
        gate(false); idle(6_000)
        assertEquals(emptyList<String>(), askedIn(61 * 60_000L) {})
    }

    /** Built hidden in a hidden card, off the page as both show again: back on it, it reads its history. */
    @Test fun aGraphBackOnThePageWithTheCardAroundItReadsItsHistory() {
        val inner = JSONObject(cards.getValue("mini-graph-card")).put("visibility", JSONArray("""[{"condition": "state", "entity": "light.desk", "state": "on"}]""")).toString()
        for (hiddenFirst in listOf(true, false)) {
            gate(!hiddenFirst)
            val vv = show(masonry(JSONObject("""{"type": "vertical-stack", "cards": [$inner]}""").put("visibility", JSONArray(on)).toString()))
            gate(false); idle(6_000)
            activity.setContentView(View(activity)); idle()
            gate(true); idle(6_000)
            assertEquals("back on the page", listOf("history"), askedIn(3_000) { activity.setContentView(vv) })
            assertEquals("and again when it's due", listOf("history"), askedIn(5 * 60_000L) { now += 5 * 60_000L })
        }
    }

    /** No connection as it shows: the value it had stays, with no error over it, and it asks once there is one. */
    @Test fun aStatisticKeepsItsValueWithoutAConnection() {
        val gone = JSONObject().put("code", "disconnected").put("message", "disconnected")
        gate(true)
        val vv = show(masonry(own(cards.getValue("statistic"))))
        answer("recorder/get_statistics_metadata", JSONArray().put(JSONObject().put("statistic_id", "sensor.temp")))
        answer("recorder/statistic_during_period", JSONObject().put("mean", 21.0))
        assertTrue(reads(vv, "21"))
        gate(false); idle(6_000)
        gate(true); idle()
        answer("recorder/statistic_during_period", null, gone)
        assertTrue("it stays", reads(vv, "21"))
        assertEquals(listOf("recorder/statistic_during_period"), askedIn(1_000) { connection.toList().forEach { it(true) } })
        answer("recorder/statistic_during_period", JSONObject().put("mean", 22.0))
        assertTrue(reads(vv, "22"))
        assertEquals("nothing was missed", emptyList<String>(), askedIn(1_000) { connection.toList().forEach { it(true) } })
        // The next connection is there before the last one's answers are: it asks at once.
        gate(false); idle(6_000); gate(true); idle()
        epoch++
        assertEquals(listOf("recorder/statistic_during_period"), askedIn(1_000) { answer("recorder/statistic_during_period", null, gone) })
        assertTrue(reads(vv, "22"))
        // An answer that says no is an error, as before.
        gate(false); idle(6_000); gate(true); idle()
        answer("recorder/statistic_during_period", null, JSONObject().put("code", "unknown_error").put("message", "No such statistic"))
        assertTrue(reads(vv, "No such statistic"))
    }

    @Test fun aHiddenCardToldAgainAndAgainStillStops() {
        val told = ArrayList<String>()
        val watch = WhileShown(Handler(Looper.getMainLooper()), { told += "start" }, { told += "stop" })
        watch.follow(true)
        repeat(4) { watch.follow(false); idle(2_000) }
        assertEquals(listOf("start", "stop"), told)
        watch.follow(false); watch.follow(true); watch.follow(false); idle(4_000); watch.follow(true); idle(10_000)
        assertEquals("back in time", listOf("start", "stop", "start"), told)
        assertTrue(watch.running)
        watch.follow(false); watch.end(); idle(10_000)
        assertEquals("stopped once", listOf("start", "stop", "start", "stop"), told)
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
        val first = gate.hold { val i = ++n; if (i == 1) gate.hide(); { ended += i } }
        assertEquals("hidden as it started", listOf(1), ended)
        gate.show()
        assertEquals(2, n)
        val end = gate.hold { { ended += 9 } }
        end(); end()
        assertEquals("ended once", listOf(1, 9), ended)
        gate.hide(); gate.hide()
        assertEquals(listOf(1, 9, 2), ended)
        first()
        gate.show()
        assertEquals("ended while hidden: not made again", 2, n)
        assertEquals(0, gate.holds)
    }

    /** Two cards that ask the same each get their own answer. */
    @Test fun cardsThatAskTheSameEachGetTheirAnswer() {
        for (name in listOf("mini-graph-card", "statistic", "history-graph")) {
            val card = cards.getValue(name)
            gate(false)
            show(masonry(JSONObject("""{"type": "vertical-stack", "cards": [$card, $card]}""").put("visibility", JSONArray(on)).toString()))
            val both = askedIn(3_000) { gate(true) }
            assertEquals("$name: $both", emptyList<String>(), both.groupBy { it }.filterValues { it.size != 2 }.keys.toList())
        }
    }

    private fun context(gate: CardGate?, config: JSONObject = JSONObject()): VitroCardContext {
        val session = testSession(
            haConfig = { config },
            store = store, callWs = { msg, _ -> asked += msg.getString("type") }, callService = { d, s, _, _ -> asked += "$d.$s" },
            subscribeTemplate = { _, _ -> hold("template") }, subscribeForecast = { _, _, _ -> hold("forecast") },
            subscribeWs = { msg, _, onError -> hold(msg.getString("type")).also { if (msg.has("refused")) onError(JSONObject()) } },
            subscribeWsFresh = { msg, _, _ -> hold(msg().getString("type")) },
            fetchHistory = { _, _, _ -> asked += "history" }, fetchStateHistory = { _, _, _, _, _ -> asked += "history" },
        )
        return VitroCardContext(session, CardScope(activity, ThemeResolver.resolve(ThemeCatalog(), true), ViewBuildTag(), gate = gate))
    }

    private fun msg(type: String) = JSONObject().put("type", type)

    /**
     * A dialog a card opened, a change it sends, an answer other cards wait for too: whatever hides the card, they go out at
     * once, and never later. Only what a card names in [VitroCardContext.whileShown] goes by its showing.
     */
    @Test fun everythingElseOfAHiddenCardGoesOutAtOnce() {
        val gate = CardGate(null, shown = false)
        val ctx = context(gate)
        ctx.callWs(msg("todo/item/update")) { _, _, _ -> }
        ctx.callService("light", "turn_on", null, null)
        ctx.callWs(msg("get_services")) { _, _, _ -> }
        ctx.subscribeWs(msg("camera/stream"), {}, {})
        ctx.subscribeWsFresh({ msg("logbook/event_stream") }, { _, _ -> }, {})
        ctx.subscribeWsStarted(msg("render_template"), {}, {}, {})
        ctx.subscribeTemplate("x") {}
        ctx.subscribeForecast("weather.home", "daily") {}
        ctx.fetchHistory(listOf("sensor.temp"), 24) {}
        ctx.fetchHistoryUntil(listOf("sensor.temp"), 24, 0L) {}
        ctx.fetchStateHistory("sensor.temp", 24, null, { null }) {}
        val all = listOf("todo/item/update", "light.turn_on", "get_services", "camera/stream", "logbook/event_stream", "render_template", "template", "forecast", "history", "history", "history")
        assertEquals(all, asked)
        gate.show(); gate.hide(); gate.show()
        assertEquals("nothing is sent again, and nothing ended", all, asked)
        assertEquals(5, running.size)
        assertEquals(0, gate.holds)
    }

    /** With `hide_empty` the card hides itself until its answer is in, so it can't wait to be seen: it goes by its view's gate. */
    @Test fun aSummaryThatHidesItselfAsksAsItsViewOpens() {
        val config = JSONObject("""{"version":"2027.1.0","time_zone":"UTC","components":["energy"]}""")
        for (kind in listOf("maintenance", "energy")) {
            asked.clear()
            val gate = CardGate(null, shown = false)
            val source = LovelaceParser.parseCard(JSONObject("""{"type":"home-summary","summary":"$kind","hide_empty":true}"""))
            val card = HomeSummaryCardView(context(gate, config), source)
            val page = FrameLayout(activity).apply { addView(card) }
            activity.setContentView(page)
            idle()
            assertEquals(kind, View.GONE, card.visibility)
            assertEquals("$kind asks nothing in a prepared view", emptyList<String>(), asked)
            gate.show()
            idle()
            assertEquals(kind, listOf("energy/get_prefs"), asked)
            page.removeView(card)
            assertEquals("$kind holds nothing once it left", 0, gate.holds)
        }
    }

    @Test fun aRefusedSubscriptionIsntAskedForAgain() {
        val gate = CardGate(null, shown = false)
        val ctx = context(gate)
        val errors = ArrayList<JSONObject?>()
        ctx.whileShown.subscribeWs(msg("todo/item/subscribe").put("refused", true), {}) { errors += it }
        assertEquals(emptyList<String>(), asked)
        gate.show()
        assertEquals("told once", 1, errors.size)
        gate.hide(); gate.show()
        assertEquals(listOf("todo/item/subscribe"), asked)
        assertEquals(0, gate.holds)
        // The same when it's refused before the card has its handle.
        ctx.whileShown.subscribeWs(msg("todo/item/subscribe").put("refused", true), {}) {}
        assertEquals(0, gate.holds)
    }

    /** A card inside one with conditions, built again and again (auto-entities as its entities change), leaves nothing there. */
    @Test fun aCardBuiltAgainInsideAnotherLeavesNothingBehind() {
        gate(true)
        val vv = show(masonry("""{"type": "markdown", "content": "x"}"""))
        val outer = CardGate(null, shown = true)
        val ctx = context(outer)
        val card = LovelaceParser.parseCard(JSONObject(own(cards.getValue("history-graph"))))
        fun build() = vv.wrapVisibility(card, vv.buildCard(card, ctx, false), ctx)
        val page = FrameLayout(activity)
        activity.setContentView(page)
        repeat(20) {
            val view = build()
            page.addView(view)
            idle(10)
            assertEquals(1, outer.within)
            page.removeView(view)
        }
        assertEquals("off the page", 0, outer.within)
        repeat(20) { releaseBuildListeners(build()) }
        assertEquals("never on it", 0, outer.within)
        assertEquals(emptyList<String>(), running)
        // Back on the page, it follows the card it's in again.
        val view = build()
        page.addView(view); idle(10)
        page.removeView(view)
        outer.hide()
        page.addView(view); idle(10)
        assertEquals("hidden meanwhile", emptyList<String>(), running)
        outer.show()
        assertEquals(listOf("history/stream"), running)
    }

    /** Who loads by a card's showing: the cards' own data. A dialog, a change or a shared answer never does (see [CardAsks]). */
    @Test fun onlyTheCardsOwnDataGoesByTheirShowing() {
        val root = File("src/main/java/dev/glassworks/engine/vitro").takeIf { it.isDirectory } ?: File("engines/engine-vitro/src/main/java/dev/glassworks/engine/vitro")
        val uses = root.walkTopDown().filter { it.extension == "kt" && it.name != "CardGate.kt" && "whileShown." in it.readText() }
        assertEquals(
            listOf(
                "AlarmPanelCard", "AreaCamera", "BubbleTemplates", "CardModSubscription", "ClockWeatherCard", "ForecastRequest", "GraphFooterView", "HistoryGraphCard", "HomeAdminCards", "HomeSummaryCard",
                "LegacyWeatherCard", "LiveCameraFeed", "MarkdownCard", "MiniGraphCard", "ModernCircularGaugeCard", "MushroomTileLayout", "PictureCard", "PictureImageElement", "StatisticCard", "TemplateVariables",
                "TileButtonFeatures", "TileForecastCommon", "TileLightColorFavoritesFeature", "TileNumericFavoriteFeature", "TileTrendGraphFeature", "TimerListCard", "TodoListCard", "WaitingRoom", "WeatherCard", "WeatherRow",
            ),
            uses.map { it.nameWithoutExtension }.sorted().toList(),
        )
    }
}
