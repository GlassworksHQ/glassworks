/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.cards.GraphWork
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.TrendGraphFeatureView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * The tile's `trend-graph` feature ([TrendGraphFeatureView], HA's `hui-trend-graph-card-feature`): it asks HA for the
 * sensor's history and draws it, a flat line from the current state until then, and nothing for an entity it doesn't
 * support. The host parity harness compares the tile's structure only, so the drawing is checked here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TrendGraphFeatureTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val nowMs = 1_763_000_000_000L
    private val streams = ArrayList<JSONObject>()
    private var send: ((JSONObject) -> Unit)? = null
    private var refuse: ((JSONObject?) -> Unit)? = null

    private fun ctx(store: EntityStore, haConfig: JSONObject = JSONObject(), config: () -> JSONObject = { haConfig }) = VitroCardContext(
        context = activity, haBase = "http://192.0.2.1", store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(), accessToken = { null },
        haConfig = config,
        callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        subscribeWs = { msg, ev, err -> streams += msg; send = ev; refuse = err; {} }, now = { nowMs },
    )

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun settle() {
        val deadline = System.nanoTime() + 10_000_000_000L
        do {
            ShadowLooper.idleMainLooper()
            if (GraphWork.pending.get() == 0) break
            Thread.sleep(5)
        } while (System.nanoTime() < deadline)
        ShadowLooper.idleMainLooper()
    }

    /** A tile with a trend graph of [entity] ([state], [attrs]), laid out 400 x 200 device px. */
    private fun tile(entity: String, state: String, attrs: Map<String, Any?>, haConfig: JSONObject = JSONObject()): TrendGraphFeatureView? {
        val store = EntityStore()
        store.putLocal(EntityState(entity, state, attrs, lastUpdated = nowMs / 1000.0 - 600))
        return all(laidOut(TileCardView(ctx(store, haConfig), LovelaceParser.parseCard(JSONObject().put("type", "tile").put("entity", entity)
            .put("features", JSONArray().put(JSONObject().put("type", "trend-graph")))))))
            .filterIsInstance<TrendGraphFeatureView>().singleOrNull()
    }

    /** [card] on screen, laid out 400 x 200 device px. */
    private fun laidOut(card: TileCardView): TileCardView {
        val root = FrameLayout(activity)
        activity.setContentView(root)
        root.addView(card, FrameLayout.LayoutParams(400, 200))
        card.measure(MeasureSpec.makeMeasureSpec(400, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(200, MeasureSpec.EXACTLY))
        card.layout(0, 0, 400, 200)
        settle()
        return card
    }

    private fun relayout(card: TileCardView) {
        card.measure(MeasureSpec.makeMeasureSpec(400, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(200, MeasureSpec.EXACTLY))
        card.layout(0, 0, 400, 200)
        settle()
    }

    private fun tileConfig(entity: String, vararg extra: Pair<String, Any>, features: Int = 1, feature: JSONObject = JSONObject().put("type", "trend-graph")) =
        LovelaceParser.parseCard(JSONObject().put("type", "tile").put("entity", entity).apply { extra.forEach { (k, v) -> put(k, v) } }
            .put("features", JSONArray().apply { repeat(features) { put(JSONObject(feature.toString())) } }))

    @Test fun aPairOfBlankGraphsInlineKeepsItsRow() {
        // CodeRabbit on #1933: an unsupported trend graph keeps its room (INVISIBLE), and so does a row of two of them
        // beside the info's inline feature (`features_position: inline`), its divider too.
        val store = EntityStore()
        store.putLocal(EntityState("sensor.mode", "eco", mapOf("friendly_name" to "Mode")))
        val card = laidOut(TileCardView(ctx(store), tileConfig("sensor.mode", "features_position" to "inline", features = 3)))
        val graphs = all(card).filterIsInstance<TrendGraphFeatureView>()
        assertEquals(3, graphs.size)
        val line = graphs[1].parent as View
        assertEquals("the pair's row stays", View.VISIBLE, line.visibility)
        assertEquals("its right column too", View.VISIBLE, (graphs[2].parent as View).visibility)
    }

    @Test fun aRefusedGraphIsFreshOnceItsMissingEntityIsBack() {
        // CodeRabbit on #1933: hui-tile-card renders its features anew once a missing entity is back, so a refusal
        // from before doesn't stay.
        val store = EntityStore()
        store.putLocal(EntityState("sensor.lounge", "21.0", temperature, lastUpdated = nowMs / 1000.0 - 600))
        // HA's components known, with history: a refusal is final (`_error`) while the entity stays.
        val card = laidOut(TileCardView(ctx(store, JSONObject().put("components", JSONArray().put("history"))), tileConfig("sensor.lounge")))
        refuse!!(JSONObject().put("code", "unauthorized").put("message", "Unauthorized"))
        settle()
        val before = all(card).filterIsInstance<TrendGraphFeatureView>().single()
        assertEquals("Unauthorized", before.errorForTests)
        // The entity goes (HA's snapshot no longer has it), then comes back.
        val owner = Any()
        store.clear()
        store.resetSnapshot(owner)
        store.markSnapshot(setOf("sensor.lounge"), owner)
        settle()
        val asked = streams.size
        store.putLocal(EntityState("sensor.lounge", "21.0", temperature, lastUpdated = nowMs / 1000.0 - 60))
        relayout(card)
        val after = all(card).filterIsInstance<TrendGraphFeatureView>().single()
        assertEquals("no refusal kept", null, after.errorForTests)
        assertTrue("asked again: $streams", streams.size > asked)
    }

    @Test fun aQuotedHoursToShowIsThatManyHours() {
        // CodeRabbit on #1933: `hours_to_show: "6"` (a number the compat rule lets through) is 6 hours, as HA's
        // arithmetic coerces it, not the default 24.
        val store = EntityStore()
        store.putLocal(EntityState("sensor.lounge", "21.0", temperature, lastUpdated = nowMs / 1000.0 - 600))
        laidOut(TileCardView(ctx(store), tileConfig("sensor.lounge", feature = JSONObject().put("type", "trend-graph").put("hours_to_show", "6"))))
        val stream = streams.last { it.optString("type") == "history/stream" }
        assertEquals(dev.glassworks.engine.vitro.cards.HaGraph.isoString(nowMs - 6 * 3_600_000L), stream.getString("start_time"))
    }

    @Test fun aRefusalBeforeHasComponentsAreKnownIsntFinal() {
        // CodeRabbit on #1933: a kept dashboard draws before `get_config`; a refusal then isn't the graph's last word.
        var config = JSONObject()
        val store = EntityStore()
        store.putLocal(EntityState("sensor.lounge", "21.0", temperature, lastUpdated = nowMs / 1000.0 - 600))
        val card = laidOut(TileCardView(ctx(store, config = { config }), tileConfig("sensor.lounge")))
        refuse!!(JSONObject().put("code", "not_loaded").put("message", "History not loaded yet"))
        settle()
        val graph = all(card).filterIsInstance<TrendGraphFeatureView>().single()
        assertEquals("no refusal shown while the components are unknown", null, graph.errorForTests)
        val asked = streams.size
        config = JSONObject().put("components", JSONArray().put("history"))
        store.putLocal(EntityState("sensor.lounge", "21.2", temperature, lastUpdated = nowMs / 1000.0 - 30))
        settle()
        assertTrue("asked again once they are: $streams", streams.size > asked)
    }

    @Test fun anEmptyHistoryBeforeTheStateDrawsTheReadingOnceItComes() {
        // CodeRabbit on #1933: an empty answer stands for the current state (`limitedHistoryFromStateObj`), whenever
        // the state comes, not only when it was there first.
        val store = EntityStore()
        val card = laidOut(TileCardView(ctx(store), tileConfig("sensor.lounge")))
        send!!(JSONObject().put("states", JSONObject()))
        settle()
        store.putLocal(EntityState("sensor.lounge", "21.0", temperature, lastUpdated = nowMs / 1000.0 - 600))
        relayout(card)
        val graph = all(card).filterIsInstance<TrendGraphFeatureView>().single()
        assertEquals(View.VISIBLE, graph.visibility)
        assertNotNull("the reading's flat line", graph.lineBoundsForTests())
    }

    private val temperature = mapOf("friendly_name" to "Lounge", "unit_of_measurement" to "°C", "device_class" to "temperature")

    @Test fun itDrawsTheSensorsHistoryOnceHaSendsIt() {
        val graph = tile("sensor.lounge", "21.0", temperature)!!
        assertEquals(View.VISIBLE, graph.visibility)
        // `history/stream` for the sensor, over the last 24 hours.
        val stream = streams.last { it.optString("type") == "history/stream" }
        assertEquals("sensor.lounge", stream.getJSONArray("entity_ids").getString(0))
        // Before the history: the current state's flat line (HA's loading state).
        assertFalse(graph.hasHistoryForTests)
        assertEquals("flat before the history", 0f, graph.lineBoundsForTests()!!.height(), 0.5f)
        // Its history: a rise from 18 to 24 degrees, which the line follows.
        val states = JSONArray()
        for ((ago, v) in listOf(20 * 3600 to "18.0", 12 * 3600 to "20.0", 6 * 3600 to "22.0", 3600 to "24.0")) {
            states.put(JSONObject().put("s", v).put("lu", nowMs / 1000.0 - ago))
        }
        send!!(JSONObject().put("states", JSONObject().put("sensor.lounge", states)))
        settle()
        assertTrue(graph.hasHistoryForTests)
        assertTrue("the line rises: ${graph.lineBoundsForTests()}", graph.lineBoundsForTests()!!.height() > 10f)
    }

    @Test fun withoutHasHistoryIntegrationItNeverAsks() {
        // `isComponentLoaded(hass.config, "history")`: HA's components without it, no stream (the loading line stays).
        val config = JSONObject().put("components", JSONArray().put("sensor").put("frontend"))
        val graph = tile("sensor.lounge", "21.0", temperature, config)!!
        assertTrue("no history asked for: $streams", streams.none { it.optString("type") == "history/stream" })
        assertFalse(graph.hasHistoryForTests)
        // With it, it asks.
        streams.clear()
        tile("sensor.lounge", "21.0", temperature, JSONObject().put("components", JSONArray().put("history")))
        assertTrue(streams.any { it.optString("type") == "history/stream" })
    }

    @Test fun aGraphAttachedBeforeItsSensorsStateStillDrawsItsHistory() {
        // Codacy on #1933: the history is asked for whether the state is in yet or not (HA's `_subscribeHistory` doesn't
        // wait on it); the state and its history arriving later draw the graph.
        val store = EntityStore()
        val card = TileCardView(ctx(store), LovelaceParser.parseCard(JSONObject().put("type", "tile").put("entity", "sensor.lounge")
            .put("features", JSONArray().put(JSONObject().put("type", "trend-graph")))))
        val root = FrameLayout(activity)
        activity.setContentView(root)
        root.addView(card, FrameLayout.LayoutParams(400, 200))
        card.measure(MeasureSpec.makeMeasureSpec(400, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(200, MeasureSpec.EXACTLY))
        card.layout(0, 0, 400, 200)
        settle()
        assertTrue("asked for before the state: $streams", streams.any { it.optString("type") == "history/stream" })
        store.putLocal(EntityState("sensor.lounge", "24.0", temperature, lastUpdated = nowMs / 1000.0 - 600))
        val states = JSONArray()
        for ((ago, v) in listOf(20 * 3600 to "18.0", 3600 to "24.0")) states.put(JSONObject().put("s", v).put("lu", nowMs / 1000.0 - ago))
        send!!(JSONObject().put("states", JSONObject().put("sensor.lounge", states)))
        settle()
        card.measure(MeasureSpec.makeMeasureSpec(400, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(200, MeasureSpec.EXACTLY))
        card.layout(0, 0, 400, 200)
        settle()
        val graph = all(card).filterIsInstance<TrendGraphFeatureView>().single()
        assertEquals(View.VISIBLE, graph.visibility)
        assertTrue("its history drawn: ${graph.lineBoundsForTests()}", graph.lineBoundsForTests()!!.height() > 10f)
    }

    @Test fun anEntityItDoesntSupportDrawsNothingButKeepsItsRoom() {
        // `supportsTrendGraphCardFeature`: a sensor with no unit or state class has no trend graph. HA's feature host is
        // `height: var(--feature-height)` all the same, so the tile keeps its 42 px, blank (device parity, #1933).
        val graph = tile("sensor.mode", "eco", mapOf("friendly_name" to "Mode"))!!
        assertEquals(View.INVISIBLE, graph.visibility)
        assertEquals("its 42 px", (42 * activity.resources.displayMetrics.density).toInt(), graph.height)
    }
}
