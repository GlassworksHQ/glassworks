/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.device

import android.content.Intent
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.test.platform.app.InstrumentationRegistry
import dev.glassworks.engine.vitro.cards.ChartTips
import dev.glassworks.engine.vitro.cards.GraphWork
import dev.glassworks.engine.vitro.cards.HaGraph
import dev.glassworks.engine.vitro.cards.HistoryGraphCardView
import dev.glassworks.engine.vitro.cards.LineChartHost
import dev.glassworks.engine.vitro.cards.ZoomableChart
import dev.glassworks.engine.vitro.cards.plotted
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.panels.HistoryPanelView
import dev.glassworks.engine.vitro.panels.HistoryQuery
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * What a history graph card costs the main thread while nobody touches it: its redraw each `minute`, one new
 * `value`, and a `tap`. From a sensor's four hours to four sensors' week, a value a minute each. `held` is the
 * longest the main thread worked between two frames (CPU ms), `all` its work altogether, and `drawn` how long until the
 * chart shows it (wall ms). Five times each, of which the first isn't counted. No Home Assistant, no network. Opt in with
 * `-e history_redraw true`.
 */
class HistoryRedrawProbe {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private var clock = 1_800_000_000_000L

    private fun chartIn(v: View): ZoomableChart? =
        v as? ZoomableChart ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { chartIn(g.getChildAt(it)) } }

    private class Cost(val held: Double, val all: Double, val drawn: Double)

    /** Runs [what] on the main thread and watches its frames until [seen] and nothing is left to do. */
    private fun cost(what: () -> Unit, seen: () -> Boolean): Cost {
        val done = CountDownLatch(1)
        val times = ArrayList<Double>()
        var shown = Double.NaN
        ins.runOnMainSync {
            var before = 0L
            var from = 0L
            var quiet = 0
            var left = 0
            Choreographer.getInstance().postFrameCallback(object : Choreographer.FrameCallback {
                override fun doFrame(now: Long) {
                    val t = Debug.threadCpuTimeNanos()
                    if (from == 0L) {
                        left = GraphWork.pending.get()
                        from = SystemClock.elapsedRealtimeNanos()
                        before = t
                        what()
                    } else {
                        times += (t - before) / 1e6
                        before = t
                        if (shown.isNaN() && seen()) shown = (SystemClock.elapsedRealtimeNanos() - from) / 1e6
                        quiet = if (!shown.isNaN() && GraphWork.pending.get() <= left) quiet + 1 else 0
                        if (quiet > 4) return done.countDown()
                    }
                    Choreographer.getInstance().postFrameCallback(this)
                }
            })
        }
        check(done.await(60, TimeUnit.SECONDS)) { "it was never drawn" }
        return Cost(times.max(), times.sum(), shown)
    }

    @Test fun aRedrawAValueAndATap() {
        assumeTrue("-e history_redraw true", InstrumentationRegistry.getArguments().getString("history_redraw") == "true")
        val activity = ins.startActivitySync(Intent(ins.targetContext, ParityActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ParityActivity
        try {
            for ((sensors, hours) in listOf(1 to 4, 1 to 8, 1 to 14, 1 to 24, 4 to 24, 4 to 168)) {
                val ids = (1..sensors).map { "sensor.t$it" }
                var stream: ((JSONObject, Boolean) -> Unit)? = null
                lateinit var card: HistoryGraphCardView
                ins.runOnMainSync {
                    val ctx = VitroCardContext(
                        context = activity, haBase = "http://192.0.2.10:8123", store = EntityStore(), theme = ThemeResolver.resolve(ThemeCatalog(), true),
                        resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
                        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, now = { clock }, subscribeWsFresh = { _, onEvent, _ -> stream = onEvent; { } },
                    )
                    for (id in ids) ctx.store.putLocal(EntityState(id, "20", mapOf("unit_of_measurement" to "°C")))
                    card = HistoryGraphCardView(ctx, LovelaceParser.parseCard(JSONObject().put("type", "history-graph").put("hours_to_show", hours).put("entities", JSONArray(ids))))
                    activity.root.removeAllViews()
                    activity.root.addView(card, FrameLayout.LayoutParams(minOf(activity.resources.displayMetrics.widthPixels, ctx.px(500f)), ViewGroup.LayoutParams.WRAP_CONTENT))
                }
                val states = history(ids, hours)
                val left = GraphWork.pending.get()
                ins.runOnMainSync { checkNotNull(stream) { "the card asked for no history" }(states, true) }
                var chart: ZoomableChart? = null
                for (i in 0 until 400) {
                    ins.waitForIdleSync()
                    ins.runOnMainSync { chart = chartIn(card)?.takeIf { it.chart.plotted } }
                    if (chart != null && GraphWork.pending.get() <= left) break
                    Thread.sleep(50)
                }
                check(GraphWork.pending.get() <= left) { "${GraphWork.pending.get() - left} graph job(s) still pending after 20 s" }
                val host = checkNotNull(chart) { "no chart was drawn" }
                val render = HistoryGraphCardView::class.java.getDeclaredMethod("render").apply { isAccessible = true }
                fun anew(): () -> Boolean { val was = host.chart.builtScene; return { host.chart.builtScene !== was } }
                val ways = listOf<Pair<String, () -> Cost>>(
                    "minute" to { clock += 60_000; cost({ render.invoke(card) }, anew()) },
                    "value" to {
                        clock += 60_000
                        val one = JSONObject().put("states", JSONObject().put(ids[0], JSONArray().put(JSONObject().put("s", "21.${clock / 60_000 % 10}").put("lu", clock / 1000.0))))
                        cost({ stream!!(one, false) }, anew())
                    },
                    "tap" to { cost({ ChartTips.close(); host.chart.performClick() }, { ChartTips.showing != null }).also { ins.runOnMainSync { ChartTips.close() } } },
                )
                for ((name, way) in ways) {
                    val costs = (0..4).map { way() }.drop(1)
                    fun mid(of: (Cost) -> Double) = costs.map(of).sorted()[2]
                    Log.i("HistoryRedraw", "%d sensors, %d hours, %s: held %.1f (most %.1f), all %.1f, drawn %.0f ms".format(Locale.ROOT, sensors, hours, name, mid { it.held }, costs.maxOf { it.held }, mid { it.all }, mid { it.drawn }))
                }
            }
        } finally {
            ins.runOnMainSync { activity.finish() }
        }
    }

    /** The History panel with four sensors' day and week: its `load`, from HA's answer to the charts, and a new `value`. */
    @Test fun aLongRangeInThePanel() {
        assumeTrue("-e history_redraw true", InstrumentationRegistry.getArguments().getString("history_redraw") == "true")
        val activity = ins.startActivitySync(Intent(ins.targetContext, ParityActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ParityActivity
        try {
            val ids = (1..4).map { "sensor.t$it" }
            for (hours in listOf(24, 168)) {
                val loads = ArrayList<Cost>()
                val values = ArrayList<Cost>()
                for (round in 0..3) {
                    var stream: ((JSONObject, Boolean) -> Unit)? = null
                    var stats: ((Boolean, Any?, JSONObject?) -> Unit)? = null
                    lateinit var panel: HistoryPanelView
                    ins.runOnMainSync {
                        val ctx = VitroCardContext(
                            context = activity, haBase = "http://192.0.2.10:8123", store = EntityStore(), theme = ThemeResolver.resolve(ThemeCatalog(), true),
                            resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
                            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, now = { clock },
                            callWs = { msg, done -> if (msg.optString("type") == "recorder/statistics_during_period") stats = done else done(false, null, null) },
                            subscribeWsFresh = { _, onEvent, _ -> stream = onEvent; { } },
                        )
                        for (id in ids) ctx.store.putLocal(EntityState(id, "20", mapOf("unit_of_measurement" to "°C")))
                        val at = { ms: Long -> java.net.URLEncoder.encode(HaGraph.isoString(ms), "UTF-8") }
                        panel = HistoryPanelView(ctx, HistoryQuery.of("/history?entity_id=${ids.joinToString("%2C")}&start_date=${at(clock - hours * 3_600_000L)}&end_date=${at(clock + 3_600_000)}", clock), { }, { }, { })
                        activity.root.removeAllViews()
                        activity.root.addView(panel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                    }
                    for (i in 0 until 100) { ins.waitForIdleSync(); if (stream != null && stats != null) break; Thread.sleep(50) }
                    ins.runOnMainSync { checkNotNull(stats) { "no statistics were asked for" }(true, JSONObject(), null) }
                    ins.waitForIdleSync()
                    var shown: LineChartHost? = null
                    fun anew(): () -> Boolean { val was = shown; return { lineIn(panel)?.takeIf { it !== was && it.chart.plotted }?.also { shown = it } != null } }
                    val states = history(ids, hours)
                    loads += cost({ checkNotNull(stream) { "no history was asked for" }(states, true) }, anew())
                    clock += 60_000
                    val one = JSONObject().put("states", JSONObject().put(ids[0], JSONArray().put(JSONObject().put("s", "21.5").put("lu", clock / 1000.0))))
                    values += cost({ stream!!(one, false) }, anew())
                }
                for ((name, all) in listOf("load" to loads, "value" to values)) {
                    val costs = all.drop(1)
                    fun mid(of: (Cost) -> Double) = costs.map(of).sorted()[1]
                    Log.i("HistoryRedraw", "panel, 4 sensors, %d hours, %s: held %.1f (most %.1f), all %.1f, drawn %.0f ms".format(Locale.ROOT, hours, name, mid { it.held }, costs.maxOf { it.held }, mid { it.all }, mid { it.drawn }))
                }
            }
        } finally {
            ins.runOnMainSync { activity.finish() }
        }
    }

    private fun lineIn(v: View): LineChartHost? =
        v as? LineChartHost ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { lineIn(g.getChildAt(it)) } }

    /** [hours] of [ids], a value a minute each, as the stream's first answer. */
    private fun history(ids: List<String>, hours: Int): JSONObject {
        val states = JSONObject()
        ids.forEachIndexed { n, id ->
            val r = Random(n)
            var v = 20.0
            states.put(id, JSONArray((hours * 60 downTo 1).map { v += r.nextDouble() - 0.5; JSONObject().put("s", String.format(Locale.ROOT, "%.1f", v)).put("lu", (clock - it * 60_000L) / 1000.0) }))
        }
        return JSONObject().put("states", states)
    }
}
