/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.ChartLegendView
import dev.glassworks.engine.vitro.cards.ChartTips
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.EnergyChart
import dev.glassworks.engine.vitro.cards.EnergyGraphCardView
import dev.glassworks.engine.vitro.cards.EnergyTip
import dev.glassworks.engine.vitro.cards.HaTimelineChart
import dev.glassworks.engine.vitro.cards.HistoryGraphCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.HaPalette
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildCard
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Instant

/**
 * Energy, Power, Sankey, History, and Statistics charts inside a stack with its own palette read the local
 * `--energy-*`, `--graph-color-*`, `--color-*`, and host `--primary-text-color` variables across chart, legend,
 * pointer, and tooltip, including live template changes and withdrawals (#5443).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StackChartPalettesTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val now = Instant.parse("2026-11-12T16:08:00Z").toEpochMilli()
    private val six = Instant.parse("2026-11-12T12:00:00Z").toEpochMilli()
    private val zone = java.util.TimeZone.getDefault()
    private val kept get() = RuntimeEnvironment.getApplication().getSharedPreferences("vitro_energy", Context.MODE_PRIVATE)
    private val left = graphWorkLeft()

    private var sources: JSONArray = JSONArray()
        .put(JSONObject().put("type", "grid").put("stat_energy_from", "sensor.in").put("stat_energy_to", "sensor.out").put("stat_rate", "sensor.grid_w"))
        .put(JSONObject().put("type", "solar").put("stat_energy_from", "sensor.sun").put("stat_rate", "sensor.sun_w"))
    private var devices: JSONArray = JSONArray()
        .put(JSONObject().put("stat_consumption", "sensor.oven").put("name", "Oven"))
        .put(JSONObject().put("stat_consumption", "sensor.car").put("name", "Car"))
    private var growth = mapOf(
        "sensor.in" to listOf(2.0, 1.5, 1.0),
        "sensor.out" to listOf(0.0, 0.4, 0.6),
        "sensor.sun" to listOf(0.8, 2.6, 3.2),
        "sensor.sun2" to listOf(0.4, 1.2, 1.6),
        "sensor.oven" to listOf(1.2, 0.8, 0.5),
        "sensor.car" to listOf(0.5, 0.6, 0.4),
        "sensor.grid_w" to listOf(0.8, 0.5, 0.3),
        "sensor.sun_w" to listOf(0.6, 1.8, 2.4),
        "sensor.temp" to listOf(20.5, 21.8, 22.4, 21.9),
        "sensor.temp2" to listOf(19.0, 20.1, 20.8, 20.3),
        "sensor.temp3" to listOf(18.2, 18.9, 19.5, 19.1),
        "sensor.temp4" to listOf(17.4, 18.0, 18.5, 18.1),
    )

    private val templateCallbacks = LinkedHashMap<String, (String) -> Unit>()

    private fun answerWs(msg: JSONObject, done: (Boolean, Any?, JSONObject?) -> Unit) {
        when (msg.getString("type")) {
            "energy/get_prefs" -> done(true, JSONObject()
                .put("energy_sources", sources)
                .put("device_consumption", devices)
                .put("device_consumption_water", JSONArray())
                .put("device_consumption_gas", JSONArray()), null)
            "energy/info" -> done(true, JSONObject().put("cost_sensors", JSONObject()).put("solar_forecast_domains", JSONArray()), null)
            "energy/solar_forecast" -> done(true, JSONObject(), null)
            "recorder/get_statistics_metadata" -> {
                val ids = msg.getJSONArray("statistic_ids").let { a -> (0 until a.length()).map(a::getString) }
                done(true, JSONArray(ids.map { id ->
                    val unit = if (id.startsWith("sensor.temp")) "°C" else if (id.endsWith("_w")) "kW" else "kWh"
                    JSONObject().put("statistic_id", id).put("statistics_unit_of_measurement", unit)
                        .put("display_unit_of_measurement", unit).put("unit_class", if (id.startsWith("sensor.temp")) "temperature" else null)
                }), null)
            }
            "recorder/statistics_during_period" -> {
                val ids = msg.getJSONArray("statistic_ids").let { a -> (0 until a.length()).map(a::getString) }
                val types = msg.getJSONArray("types").let { a -> (0 until a.length()).map(a::getString) }
                val period = msg.getString("period")
                val length = if (period == "5minute") 300_000L else 3_600_000L
                val out = JSONObject()
                for (id in ids) growth[id]?.let { values ->
                    out.put(id, JSONArray(values.mapIndexed { i, v ->
                        JSONObject().put("start", six + i * length).put("end", six + (i + 1) * length).apply {
                            for (t in types) put(t, when (t) {
                                "min" -> v - 0.5
                                "max" -> v + 0.5
                                else -> v
                            })
                        }
                    }))
                }
                done(true, out, null)
            }
            else -> done(false, null, JSONObject().put("code", "unknown_command"))
        }
    }

    private fun historyStream(msg: () -> JSONObject, onEvent: (JSONObject, Boolean) -> Unit): () -> Unit {
        val ids = msg().optJSONArray("entity_ids")?.let { a -> (0 until a.length()).map(a::getString) }.orEmpty()
        val states = JSONObject()
        for (id in ids) {
            when (id) {
                "sensor.temp", "sensor.temp2", "sensor.temp3" -> {
                    states.put(id, JSONArray((4 downTo 0).map { i ->
                        JSONObject().put("s", (20.0 + i * 0.6).toString()).put("lu", (now - i * 1_800_000L) / 1000.0)
                    }))
                }
                "select.mode" -> {
                    states.put(id, JSONArray()
                        .put(JSONObject().put("s", "eco").put("lu", (now - 7_200_000L) / 1000.0))
                        .put(JSONObject().put("s", "boost").put("lu", (now - 3_600_000L) / 1000.0)))
                }
                "climate.living" -> {
                    states.put(id, JSONArray()
                        .put(JSONObject().put("s", "heat").put("lu", (now - 7_200_000L) / 1000.0)
                            .put("a", JSONObject().put("current_temperature", 20.0).put("temperature", 22.0).put("hvac_action", "heating")))
                        .put(JSONObject().put("s", "heat").put("lu", (now - 3_600_000L) / 1000.0)
                            .put("a", JSONObject().put("current_temperature", 21.0).put("temperature", 22.0).put("hvac_action", "heating"))))
                }
                "humidifier.room" -> {
                    states.put(id, JSONArray()
                        .put(JSONObject().put("s", "on").put("lu", (now - 7_200_000L) / 1000.0)
                            .put("a", JSONObject().put("humidity", 50).put("current_humidity", 42).put("action", "humidifying")))
                        .put(JSONObject().put("s", "on").put("lu", (now - 3_600_000L) / 1000.0)
                            .put("a", JSONObject().put("humidity", 50).put("current_humidity", 46).put("action", "humidifying"))))
                }
                "person.alex" -> {
                    states.put(id, JSONArray()
                        .put(JSONObject().put("s", "Work").put("lu", (now - 7_200_000L) / 1000.0)))
                }
            }
        }
        onEvent(JSONObject().put("states", states), true)
        return {}
    }

    private fun makeCtx(theme: ResolvedTheme = ThemeResolver.resolve(ThemeCatalog(), true)) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = EntityStore(),
        theme = theme, resources = emptyList(),
        haConfig = { JSONObject().put("version", "2026.12.4").put("time_zone", "America/Chicago").put("location_name", "Home").put("currency", "USD").put("unit_system", JSONObject().put("temperature", "°C")) },
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> },
        subscribeTemplate = { template, onRendered ->
            templateCallbacks[template] = onRendered
            ({ templateCallbacks.remove(template) })
        },
        subscribeWsFresh = { msg, onEvent, _ -> historyStream(msg, onEvent) },
        callWs = ::answerWs, now = { now },
    )

    private var activeCtx: VitroCardContext? = null
    private val ctx: VitroCardContext get() = activeCtx ?: makeCtx().also { activeCtx = it }

    @Before
    fun setUp() {
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("America/Chicago"))
        HaLocale.deviceZoneChanged(null)
        HaTimelineChart.resetGenericColors()
        kept.edit().clear().commit()
        templateCallbacks.clear()
        activeCtx = makeCtx()
        seedStore(ctx.store)
    }

    private fun seedStore(store: EntityStore) {
        fun putInto(id: String, name: String, state: String, unit: String) =
            store.putLocal(EntityState(id, state, mapOf("friendly_name" to name, "unit_of_measurement" to unit)))
        putInto("sensor.in", "Grid in", "2.0", "kWh")
        putInto("sensor.out", "Grid out", "0.5", "kWh")
        putInto("sensor.sun", "Roof", "3.0", "kWh")
        putInto("sensor.sun2", "Garage", "1.5", "kWh")
        putInto("sensor.oven", "Oven", "1.2", "kWh")
        putInto("sensor.car", "Car", "0.6", "kWh")
        putInto("sensor.grid_w", "Grid power", "500", "W")
        putInto("sensor.sun_w", "Solar power", "1800", "W")
        putInto("sensor.temp", "Living Temp", "22.4", "°C")
        putInto("sensor.temp2", "Hall Temp", "21.2", "°C")
        putInto("sensor.temp3", "Office Temp", "20.8", "°C")
        putInto("sensor.temp4", "Porch Temp", "18.1", "°C")
        store.putLocal(EntityState("select.mode", "eco", mapOf("friendly_name" to "Mode", "options" to listOf("eco", "boost"))))
        store.putLocal(EntityState("climate.living", "heat", mapOf("friendly_name" to "Thermostat", "current_temperature" to 21.0, "temperature" to 22.0, "hvac_action" to "heating")))
        store.putLocal(EntityState("humidifier.room", "on", mapOf("friendly_name" to "Humidifier", "humidity" to 50, "current_humidity" to 46, "action" to "humidifying")))
        store.putLocal(EntityState("person.alex", "Work", mapOf("friendly_name" to "Alex")))
        store.markSnapshot(emptySet())
    }

    @After
    fun tearDown() {
        idle()
        ChartTips.close()
        EnergyTip.close()
        HaTimelineChart.resetGenericColors()
        HaLocale.set(FrontendLocale(), notify = false)
        java.util.TimeZone.setDefault(zone)
        HaLocale.deviceZoneChanged(null)
    }

    private fun idle() {
        awaitGraphWork(left)
        repeat(6) { shadowOf(Looper.getMainLooper()).idle() }
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun buildView(cardJson: JSONObject): View {
        val card = LovelaceParser.parseCard(cardJson)
        val vv = VitroView(activity, ctx.store, Color.BLACK).apply { useTestSession(ctx.session) }
        val built = vv.buildCard(card, ctx, false)
        val wPx = Math.round(480f * ctx.dp)
        val hPx = Math.round(900f * ctx.dp)
        activity.setContentView(LinearLayout(activity).apply {
            setBackgroundColor(ctx.theme.backgroundColor)
            addView(built, LinearLayout.LayoutParams(wPx, LinearLayout.LayoutParams.WRAP_CONTENT))
        })
        idle()
        val root = built.parent as View
        val wSpec = View.MeasureSpec.makeMeasureSpec(wPx, View.MeasureSpec.EXACTLY)
        val hSpec = View.MeasureSpec.makeMeasureSpec(hPx, View.MeasureSpec.AT_MOST)
        repeat(2) {
            root.measure(wSpec, hSpec)
            root.layout(0, 0, root.measuredWidth, root.measuredHeight)
            idle()
        }
        drawCharts(built)
        return built
    }

    private fun drawCharts(v: View) {
        for (c in all(v).filterIsInstance<ChartView>()) {
            c.draw(Canvas(Bitmap.createBitmap(c.width.coerceAtLeast(1), c.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)))
        }
    }

    private fun buildStack(stackCss: String, childJson: JSONObject): View = buildView(
        JSONObject()
            .put("type", "vertical-stack")
            .put("card_mod", JSONObject().put("style", stackCss))
            .put("cards", JSONArray().put(childJson)),
    )

    private fun capture(v: View, name: String) {
        val dir = System.getProperty("vitro.mockupDir") ?: return
        val w = v.width.coerceAtLeast(1)
        val h = v.height.coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(ctx.theme.backgroundColor)
        v.draw(canvas)
        val file = File(dir, "$name.png")
        file.parentFile?.mkdirs()
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
    }

    private fun legendColors(v: View): List<Int> {
        val legend = all(v).filterIsInstance<ChartLegendView>().first()
        val itemsField = ChartLegendView::class.java.getDeclaredField("items").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val items = itemsField.get(legend) as List<dev.glassworks.engine.vitro.cards.LegendItem>
        return items.map { it.color }
    }

    @Test
    fun solarGraphInStackReadsHostSolarColorWithShadeAndTooltipAndIgnoresHaCard() {
        sources = JSONArray()
            .put(JSONObject().put("type", "solar").put("stat_energy_from", "sensor.sun"))
            .put(JSONObject().put("type", "solar").put("stat_energy_from", "sensor.sun2"))
        val child = JSONObject()
            .put("type", "energy-solar-graph")
            .put("title", "Solar")
            .put("card_mod", JSONObject().put("style", "ha-card { --energy-solar-color: #112233; }"))
        val stack = buildStack(":host { --energy-solar-color: #ff00ff; }", child)
        capture(stack, "5443-solar-stack")

        val chart = all(stack).filterIsInstance<ChartView>().single()
        val fills = chart.builtScene!!.fills.map { it.color }
        val strokes = chart.builtScene!!.strokes.filter { it.width == 1f && it.dash == null && it.clip == null }
        val expected0 = 0xFFFF00FF.toInt()
        val expected1 = (0xFF000000.toInt() or (HaPalette.shade(0xFF00FF, 1) ?: 0xFF00FF))
        assertTrue("first solar bar fill uses stack magenta: ${fills.map { Integer.toHexString(it) }}",
            EnergyChart.see(expected0, 0x7F) in fills)
        assertTrue("second solar bar fill keeps HA shade from stack magenta: ${fills.map { Integer.toHexString(it) }}",
            EnergyChart.see(expected1, 0x7F) in fills)
        assertTrue("first solar bar stroke uses stack magenta", strokes.any { it.color == expected0 })

        // Tooltip dot also uses stack magenta with bar alpha (0x7F).
        chart.performClick()
        idle()
        val tipColors = ChartTips.showing!!.parts.first().rows.mapNotNull { it.color }
        assertTrue("solar tooltip dot uses stack magenta: ${tipColors.map { Integer.toHexString(it) }}",
            EnergyChart.see(expected0, 0x7F) in tipColors)
    }

    @Test
    fun solarGraphTemplateUpdatesAndWithdrawsPaletteWhileTooltipIsOpen() {
        val tmpl = "{{ ':host { --energy-solar-color: #ff00ff; }' }}"
        val stack = buildStack(tmpl, JSONObject().put("type", "energy-solar-graph"))
        val chart = all(stack).filterIsInstance<ChartView>().single()
        val defaultFill = chart.builtScene!!.fills.first().color

        chart.performClick()
        idle()
        val answer = requireNotNull(templateCallbacks[tmpl])
        answer(":host { --energy-solar-color: #ff00ff; }")
        idle()
        assertEquals("chart bar fill updated by template", EnergyChart.see(0xFFFF00FF.toInt(), 0x7F), chart.builtScene!!.fills.first().color)
        assertEquals("open tooltip dot updated by template", EnergyChart.see(0xFFFF00FF.toInt(), 0x7F), ChartTips.showing!!.parts.first().rows.first().color)

        // Withdraw value: restores theme default.
        answer("")
        idle()
        assertEquals("chart bar fill restored after withdrawal", defaultFill, chart.builtScene!!.fills.first().color)
        assertEquals("open tooltip dot restored after withdrawal", defaultFill, ChartTips.showing!!.parts.first().rows.first().color)
    }

    @Test
    fun powerGraphUsageLinePointerLegendAndTooltipReadHostPrimaryTextNotHaCard() {
        val child = JSONObject()
            .put("type", "power-sources-graph")
            .put("title", "Power")
            .put("card_mod", JSONObject().put("style", "ha-card { --primary-text-color: #ff0000; --energy-solar-color: #112233; }"))
        val stack = buildStack(":host { --energy-solar-color: #ff00ff; --primary-text-color: #00eeff; }", child)
        capture(stack, "5443-power-stack")

        val chart = all(stack).filterIsInstance<ChartView>().single()
        val usageLine = chart.builtScene!!.strokes.single { it.dash != null }
        assertEquals("Power Usage line reads stack host --primary-text-color, not inner ha-card", 0xFF00EEFF.toInt(), usageLine.color)
        val solarLine = chart.builtScene!!.strokes.first { it.width == 1f && it.clip != null && it.color == 0xFFFF00FF.toInt() }
        assertEquals("Power Solar line reads stack host --energy-solar-color", 0xFFFF00FF.toInt(), solarLine.color)

        val legend = legendColors(stack)
        assertTrue("Power Usage legend uses host --primary-text-color: ${legend.map { Integer.toHexString(it) }}", 0xFF00EEFF.toInt() in legend)
        assertTrue("Power Solar legend uses host --energy-solar-color with 0xBF alpha", EnergyChart.see(0xFFFF00FF.toInt(), 0xBF) in legend)

        // Open tooltip: pointer dot AND tooltip row dot for Usage both use host #00eeff.
        chart.performClick()
        idle()
        val pointerColors = chart.over!!.fills.map { it.color }
        assertTrue("Power Usage pointer dot uses host --primary-text-color: ${pointerColors.map { Integer.toHexString(it) }}",
            0xFF00EEFF.toInt() in pointerColors)
        val tipColors = ChartTips.showing!!.parts.first().rows.mapNotNull { it.color }
        assertTrue("Power Usage tooltip dot uses host --primary-text-color: ${tipColors.map { Integer.toHexString(it) }}",
            0xFF00EEFF.toInt() in tipColors)
    }

    @Test
    fun energyDevicesAndSankeyCardsReadStackPaletteIgnoringInnerHaCard() {
        val devicesChild = JSONObject()
            .put("type", "energy-devices-graph")
            .put("modes", JSONArray().put("pie"))
            .put("card_mod", JSONObject().put("style", "ha-card { --graph-color-1: #112233; }"))
        val devicesStack = buildStack(":host { --graph-color-1: #00cc99; }", devicesChild)
        val devLegend = legendColors(devicesStack)
        assertTrue("Devices pie legend uses stack --graph-color-1: ${devLegend.map { Integer.toHexString(it) }}",
            EnergyChart.see(0xFF00CC99.toInt(), 0x7F) in devLegend)

        val sankeyChild = JSONObject()
            .put("type", "energy-sankey")
            .put("card_mod", JSONObject().put("style", "ha-card { --energy-solar-color: #112233; }"))
        val sankeyStack = buildStack(":host { --energy-solar-color: #ff00ff; }", sankeyChild)
        val sankeyChart = all(sankeyStack).filterIsInstance<ChartView>().single()
        val nodeColors = sankeyChart.builtScene!!.rects.map { it.color }
        assertTrue("Sankey solar node uses stack --energy-solar-color: ${nodeColors.map { Integer.toHexString(it) }}",
            0xFFFF00FF.toInt() in nodeColors)
    }

    @Test
    fun statisticsGraphInStackReadsGraphColorAcrossChartLegendTooltipAndLiveTemplate() {
        val tmpl = "{{ ':host { --graph-color-1: #00cc99; }' }}"
        val child = JSONObject()
            .put("type", "statistics-graph")
            .put("title", "Statistics")
            .put("entities", JSONArray().put("sensor.temp"))
            .put("stat_types", JSONArray().put("mean"))
        val stack = buildStack(tmpl, child)
        val chart = all(stack).filterIsInstance<ChartView>().single()
        val defaultLine = chart.builtScene!!.strokes.first { it.width == 1.5f }.color
        val answer = requireNotNull(templateCallbacks[tmpl])

        // Open tooltip BEFORE template change, then update via template.
        chart.performClick()
        idle()
        answer(":host { --graph-color-1: #00cc99; }")
        idle()
        capture(stack, "5443-statistics-stack")

        val teal = 0xFF00CC99.toInt()
        assertEquals("Statistics line uses stack --graph-color-1", teal, chart.builtScene!!.strokes.first { it.width == 1.5f }.color)
        assertEquals("Statistics legend uses stack --graph-color-1", listOf(teal), legendColors(stack))
        assertEquals("Statistics open tooltip dot updated to stack --graph-color-1", teal, ChartTips.showing!!.parts.first().rows.firstNotNullOf { it.color })

        // Withdraw value: restores default palette color across chart, legend, tooltip.
        answer("")
        idle()
        assertEquals("Statistics line restored on withdrawal", defaultLine, chart.builtScene!!.strokes.first { it.width == 1.5f }.color)
        assertEquals("Statistics legend restored on withdrawal", listOf(defaultLine), legendColors(stack))
        assertEquals("Statistics open tooltip restored on withdrawal", defaultLine, ChartTips.showing!!.parts.first().rows.firstNotNullOf { it.color })
    }

    @Test
    fun historyGraphLineAndTimelineInStackReadGraphColorAcrossChartLegendTooltipAndLiveTemplate() {
        val tmpl = "{{ ':host { --graph-color-1: #00cc99; }' }}"
        val child = JSONObject()
            .put("type", "history-graph")
            .put("title", "History")
            .put("entities", JSONArray().put("sensor.temp").put("select.mode"))
        val stack = buildStack(tmpl, child)
        val charts = all(stack).filterIsInstance<ChartView>()
        assertEquals("timeline + line chart", 2, charts.size)
        val timelineChart = charts[0]
        val lineChart = charts[1]
        val defaultLine = lineChart.builtScene!!.strokes.last { it.width == 1.5f }.color
        val defaultTimeline = timelineChart.builtScene!!.rects.first().color
        val answer = requireNotNull(templateCallbacks[tmpl])

        // Open tooltip on line chart, then update via template.
        lineChart.performClick()
        idle()
        answer(":host { --graph-color-1: #00cc99; }")
        idle()
        capture(stack, "5443-history-stack")

        val teal = 0xFF00CC99.toInt()
        val lineStrokes = lineChart.builtScene!!.strokes.filter { it.width == 1.5f }
        assertEquals("History solid line uses stack --graph-color-1", teal, lineStrokes.last().color)
        assertEquals("History faded statistics line preserves 50% alpha on stack color", CardSurface.withAlpha(teal, 0.5f), lineStrokes.first().color)
        assertEquals("History legend uses stack --graph-color-1", listOf(teal), legendColors(stack))
        assertEquals("History open tooltip dot updated to stack --graph-color-1", teal, ChartTips.showing!!.parts.first().rows.firstNotNullOf { it.color })
        assertEquals("History enum timeline bar uses stack --graph-color-1", teal, timelineChart.builtScene!!.rects.first().color)

        // Withdraw value: restores default colors across line, timeline, legend, and open tooltip.
        answer("")
        idle()
        assertEquals("History line restored on withdrawal", defaultLine, lineChart.builtScene!!.strokes.last { it.width == 1.5f }.color)
        assertEquals("History timeline restored on withdrawal", defaultTimeline, timelineChart.builtScene!!.rects.first().color)
        assertEquals("History legend restored on withdrawal", listOf(defaultLine), legendColors(stack))
        assertEquals("History open tooltip restored on withdrawal", defaultLine, ChartTips.showing!!.parts.first().rows.firstNotNullOf { it.color })
    }

    @Test
    fun solarCardCachesHostCssAcrossDragsAndReparsesOnlyOnStyleChange() {
        val cardTmpl = "{{ ':host { --energy-solar-color: #ff00ff; }' }}"
        val child = JSONObject()
            .put("type", "energy-solar-graph")
            .put("card_mod", JSONObject().put("style", cardTmpl))
        val stack = buildStack(":host { --primary-text-color: #00eeff; }", child)
        val card = all(stack).filterIsInstance<EnergyGraphCardView>().single()
        val chart = all(stack).filterIsInstance<ChartView>().single()
        val answer = requireNotNull(templateCallbacks[cardTmpl])
        answer(":host { --energy-solar-color: #ff00ff; }")
        idle()

        val parsesBeforeDrag = card.hostPalette.hostParseCount
        assertEquals("host CSS parsed once for card :host rule", 1, parsesBeforeDrag)
        val plot = chart.builtScene!!.plot!!
        // Drag across 5 x positions on the chart: must not re-parse :host CSS on any step.
        val boxMethod = EnergyGraphCardView::class.java.getDeclaredMethod("box", Float::class.java, Float::class.java, Boolean::class.java).apply { isAccessible = true }
        for (i in 0 until 5) {
            val x = plot.left + plot.width() * (i + 1) / 6f
            boxMethod.invoke(card, x, plot.centerY(), true)
            idle()
        }
        assertEquals("host CSS NOT re-parsed during drag", parsesBeforeDrag, card.hostPalette.hostParseCount)

        // Live template change on card :host triggers one new parse and updates the chart fill.
        answer(":host { --energy-solar-color: #00cc99; }")
        idle()
        assertEquals("host CSS re-parsed once when card :host changes", parsesBeforeDrag + 1, card.hostPalette.hostParseCount)
        assertEquals("solar fill reflects new card :host color", EnergyChart.see(0xFF00CC99.toInt(), 0x7F), chart.builtScene!!.fills.first().color)
    }

    @Test
    fun powerCardHostOverridesStackWhileIgnoringHaCardAndUpdatesLive() {
        val tmpl = "{{ ':host { --primary-text-color: #00ff00; }' }} ha-card { --primary-text-color: #ff0000; }"
        val child = JSONObject()
            .put("type", "power-sources-graph")
            .put("card_mod", JSONObject().put("style", tmpl))
        val stack = buildStack(":host { --primary-text-color: #00eeff; }", child)
        val chart = all(stack).filterIsInstance<ChartView>().single()
        val answer = requireNotNull(templateCallbacks[tmpl])

        // Before template resolves, Usage line uses stack #00eeff (not ha-card red).
        assertEquals(0xFF00EEFF.toInt(), chart.builtScene!!.strokes.single { it.dash != null }.color)
        chart.performClick()
        idle()

        // Card :host template resolves to green: Usage line, pointer, legend, open tooltip all update.
        answer(":host { --primary-text-color: #00ff00; } ha-card { --primary-text-color: #ff0000; }")
        idle()
        assertEquals(0xFF00FF00.toInt(), chart.builtScene!!.strokes.single { it.dash != null }.color)
        assertTrue(0xFF00FF00.toInt() in legendColors(stack))
        assertTrue(0xFF00FF00.toInt() in chart.over!!.fills.map { it.color })
        assertTrue(0xFF00FF00.toInt() in ChartTips.showing!!.parts.first().rows.mapNotNull { it.color })

        // Withdraw card :host override: falls back to stack #00eeff (still ignoring ha-card red).
        answer("ha-card { --primary-text-color: #ff0000; }")
        idle()
        assertEquals(0xFF00EEFF.toInt(), chart.builtScene!!.strokes.single { it.dash != null }.color)
        assertTrue(0xFF00EEFF.toInt() in ChartTips.showing!!.parts.first().rows.mapNotNull { it.color })
    }

    @Test
    fun energyUsageGraphInStackUpdatesBarsLegendTooltipAndLiveTemplate() {
        val tmpl = "{{ ':host { --energy-grid-consumption-color: #aa00ff; --energy-solar-color: #ffaa00; }' }}"
        val stack = buildStack(tmpl, JSONObject().put("type", "energy-usage-graph"))
        val chart = all(stack).filterIsInstance<ChartView>().single()
        val defaultFills = chart.builtScene!!.fills.map { it.color }.toSet()
        val answer = requireNotNull(templateCallbacks[tmpl])

        chart.performClick()
        idle()
        answer(":host { --energy-grid-consumption-color: #aa00ff; --energy-solar-color: #ffaa00; }")
        idle()
        val purple = EnergyChart.see(0xFFAA00FF.toInt(), 0x7F)
        val amber = EnergyChart.see(0xFFFFAA00.toInt(), 0x7F)
        assertTrue("usage grid bar updated", purple in chart.builtScene!!.fills.map { it.color })
        assertTrue("usage solar bar updated", amber in chart.builtScene!!.fills.map { it.color })
        assertTrue("usage legend updated", purple in legendColors(stack) && amber in legendColors(stack))
        val tipColors = ChartTips.showing!!.parts.first().rows.mapNotNull { it.color }
        assertTrue("usage open tooltip updated", purple in tipColors || amber in tipColors)

        answer("")
        idle()
        assertEquals("usage bars restored after withdrawal", defaultFills, chart.builtScene!!.fills.map { it.color }.toSet())
    }

    @Test
    fun devicesAndSankeyUpdateAndWithdrawOnLiveTemplate() {
        val devTmpl = "{{ ':host { --graph-color-1: #00cc99; }' }}"
        val devStack = buildStack(devTmpl, JSONObject().put("type", "energy-devices-graph").put("modes", JSONArray().put("pie")))
        val defaultDevLegend = legendColors(devStack)
        requireNotNull(templateCallbacks[devTmpl]).invoke(":host { --graph-color-1: #00cc99; }")
        idle()
        assertTrue("devices pie legend updated by template", EnergyChart.see(0xFF00CC99.toInt(), 0x7F) in legendColors(devStack))
        requireNotNull(templateCallbacks[devTmpl]).invoke("")
        idle()
        assertEquals("devices pie legend restored after withdrawal", defaultDevLegend, legendColors(devStack))

        val skTmpl = "{{ ':host { --energy-solar-color: #ff00ff; }' }}"
        val skStack = buildStack(skTmpl, JSONObject().put("type", "energy-sankey"))
        val skChart = all(skStack).filterIsInstance<ChartView>().single()
        val defaultNodes = skChart.builtScene!!.rects.map { it.color }
        requireNotNull(templateCallbacks[skTmpl]).invoke(":host { --energy-solar-color: #ff00ff; }")
        idle()
        assertTrue("sankey solar node updated by template", 0xFFFF00FF.toInt() in skChart.builtScene!!.rects.map { it.color })
        requireNotNull(templateCallbacks[skTmpl]).invoke("")
        idle()
        assertEquals("sankey nodes restored after withdrawal", defaultNodes, skChart.builtScene!!.rects.map { it.color })
    }

    @Test
    fun statisticsBarChartAndInnerHaCardOverrideStackPalette() {
        val child = JSONObject()
            .put("type", "statistics-graph")
            .put("chart_type", "bar")
            .put("entities", JSONArray().put("sensor.temp"))
            .put("stat_types", JSONArray().put("mean"))
            .put("card_mod", JSONObject().put("style", "ha-card { --graph-color-1: #ff5500; }"))
        val stack = buildStack(":host { --graph-color-1: #00cc99; }", child)
        val chart = all(stack).filterIsInstance<ChartView>().single()
        val orange = 0xFFFF5500.toInt()
        val barFill = CardSurface.withAlpha(orange, 0.5f)
        assertEquals("Statistics bar chart uses inner ha-card --graph-color-1 over stack",
            barFill, chart.builtScene!!.fills.first().color)
        assertEquals("Statistics bar legend uses inner ha-card --graph-color-1 with bar alpha", listOf(barFill), legendColors(stack))
    }

    @Test
    fun historyGraphPlainCardZeroLookupsAndStyledCardResolvesOnceAcrossRedraws() {
        val plain = buildView(JSONObject()
            .put("type", "history-graph")
            .put("entities", JSONArray().put("sensor.temp"))) as HistoryGraphCardView
        assertEquals("plain history-graph without card_mod does 0 palette lookups", 0, plain.graphPalette.lookups)
        // Trigger 5 redraws via state updates: plain card still does 0 lookups.
        for (i in 1..5) {
            ctx.store.putLocal(EntityState("sensor.temp", (22.0 + i * 0.1).toString(), mapOf("friendly_name" to "Living Temp", "unit_of_measurement" to "°C"), lastUpdated = now / 1000.0 + i))
            idle()
        }
        assertEquals("plain history-graph stays at 0 palette lookups after 5 redraws", 0, plain.graphPalette.lookups)

        val tmpl = "{{ ':host { --graph-color-1: #00cc99; }' }}"
        val stack = buildStack(tmpl, JSONObject().put("type", "history-graph").put("entities", JSONArray().put("sensor.temp")))
        val styled = all(stack).filterIsInstance<HistoryGraphCardView>().single()
        val answer = requireNotNull(templateCallbacks[tmpl])
        answer(":host { --graph-color-1: #00cc99; }")
        idle()
        val lookupsAfterFirst = styled.graphPalette.lookups
        assertTrue("styled history-graph resolved its series color once: $lookupsAfterFirst", lookupsAfterFirst in 1..2)
        // Trigger 5 redraws without changing theme/variables: cached color is reused with 0 new lookups.
        for (i in 1..5) {
            ctx.store.putLocal(EntityState("sensor.temp", (23.0 + i * 0.1).toString(), mapOf("friendly_name" to "Living Temp", "unit_of_measurement" to "°C"), lastUpdated = now / 1000.0 + 10 + i))
            idle()
        }
        assertEquals("styled history-graph does 0 extra lookups across 5 redraws", lookupsAfterFirst, styled.graphPalette.lookups)

        // Changing the live template invalidates the cache and performs 1 new lookup.
        answer(":host { --graph-color-1: #ff00aa; }")
        idle()
        assertEquals("template color change resolves 1 new lookup", lookupsAfterFirst + 1, styled.graphPalette.lookups)
    }

    @Test
    fun energyUsageLegendUpdatesWhenStackTemplateChangesPrimaryTextAndEnergyColorTogether() {
        // ZoomableChart's own onColors runs before EnergyGraphCardView's when --primary-text-color changes.
        // Its scene rebuild must not consume the palette change before refreshPalette() updates the legend.
        val tmpl = "{{ ':host { --primary-text-color: #00eeff; --energy-grid-consumption-color: #aa00ff; }' }}"
        val stack = buildStack(tmpl, JSONObject().put("type", "energy-usage-graph"))
        val chart = all(stack).filterIsInstance<ChartView>().single()
        val answer = requireNotNull(templateCallbacks[tmpl])

        chart.performClick()
        idle()
        answer(":host { --primary-text-color: #00eeff; --energy-grid-consumption-color: #aa00ff; }")
        idle()
        val purple = EnergyChart.see(0xFFAA00FF.toInt(), 0x7F)
        assertTrue("usage bar updated when primary-text-color also changed", purple in chart.builtScene!!.fills.map { it.color })
        assertTrue("usage legend updated when primary-text-color also changed: ${legendColors(stack).map { Integer.toHexString(it) }}",
            purple in legendColors(stack))
        val tipColors = ChartTips.showing!!.parts.first().rows.mapNotNull { it.color }
        assertTrue("usage open tooltip updated when primary-text-color also changed", purple in tipColors)
    }

    @Test
    fun climateAndHumidifierHistoryUseCssColorsPreservingAlphaAndCssRed() {
        // state-history-chart-line passes getPropertyValue() straight to ECharts as CSS (not theme2hex),
        // so `red` is CSS #ff0000 (not --red-color) and `#ff000080` keeps its alpha channel.
        val stackCss = ":host { --red-color: #112233; --state-climate-heat-color: red; --state-humidifier-on-color: #ff000080; }"
        val child = JSONObject()
            .put("type", "history-graph")
            .put("entities", JSONArray().put("climate.living").put("humidifier.room"))
        val stack = buildStack(stackCss, child)
        val card = all(stack).filterIsInstance<HistoryGraphCardView>().single()
        val snap = card.graphPalette.snapshot()
        assertEquals("climate heat var resolves CSS red (#ff0000), not --red-color #112233",
            0xFFFF0000.toInt(), snap.byVar("state-climate-heat-color") { 0 })
        assertEquals("humidifier on var preserves 8-digit hex alpha (#ff000080)",
            0x80FF0000.toInt(), snap.byVar("state-humidifier-on-color") { 0 })

        val charts = all(stack).filterIsInstance<ChartView>()
        assertEquals("climate + humidifier line charts", 2, charts.size)
        val climateFill = charts[0].builtScene!!.fills.first().color
        val expectedClimate = dev.glassworks.engine.vitro.cards.areaStyleColor(0xFFFF0000.toInt(), 0x7F)
        assertEquals("climate heat fill draws CSS red (#ff0000), not --red-color", expectedClimate, climateFill)
    }

    @Test
    fun literalThemeNamesAskDashboardThemeNotStackWhileVarCallsAskStack() {
        // HA's theme2hex() calls resolveThemeColor() with document.body, never the card/stack scope.
        // Only explicit var(--primary-color) resolves against the stack.
        val stackCss = ":host { --primary-color: #112233; --red-color: #445566; --graph-color-1: primary; --graph-color-2: var(--primary-color); --energy-solar-color: red; }"
        val historyChild = JSONObject()
            .put("type", "history-graph")
            .put("entities", JSONArray()
                .put("sensor.temp")
                .put("sensor.temp2")
                .put(JSONObject().put("entity", "sensor.temp3").put("color", "red")))
        val historyStack = buildStack(stackCss, historyChild)
        val strokes = all(historyStack).filterIsInstance<ChartView>().single().builtScene!!.strokes.filter { it.width == 1.5f }
        val solid = strokes.map { it.color }.filter { Color.alpha(it) == 255 }.distinct()
        val themePrimary = ctx.theme.primaryColor or 0xFF000000.toInt()
        val themeRed = 0xFFF44336.toInt()
        assertTrue("literal `primary` in --graph-color-1 asks theme (${Integer.toHexString(themePrimary)}), not stack #112233: ${solid.map { Integer.toHexString(it) }}",
            themePrimary in solid)
        assertTrue("var(--primary-color) in --graph-color-2 resolves against stack #112233", 0xFF112233.toInt() in solid)
        assertTrue("entity `color: red` asks theme #f44336, not stack #445566", themeRed in solid)
        assertTrue("stack --red-color #445566 did not hijack entity color", 0xFF445566.toInt() !in solid)

        val solarStack = buildStack(stackCss, JSONObject().put("type", "energy-solar-graph"))
        val solarFill = all(solarStack).filterIsInstance<ChartView>().single().builtScene!!.fills.first().color
        assertEquals("literal `red` in --energy-solar-color asks theme #f44336, not stack #445566",
            EnergyChart.see(themeRed, 0x7F), solarFill)
    }

    @Test
    fun localInitialAndUnresolvableVarHideDashboardThemeColors() {
        val customTheme = ThemeResolver.resolve(ThemeCatalog(themes = mapOf(
            "custom" to ThemeCatalog.ThemeDefinition(base = mapOf(
                "energy-solar-color" to "#123456",
                "energy-solar-color-1" to "#654321",
                "graph-color-1" to "#abcdef",
                "color-1" to "#234567",
                "state-climate-heat-color" to "#345678",
                "state-person-work-color" to "#456789",
            )),
        )), dark = true, overrideTheme = "custom")
        activeCtx = makeCtx(customTheme)
        seedStore(ctx.store)

        // Energy indexed var hidden by `initial` falls back to shaded base, not theme's #654321.
        sources = JSONArray()
            .put(JSONObject().put("type", "solar").put("stat_energy_from", "sensor.sun"))
            .put(JSONObject().put("type", "solar").put("stat_energy_from", "sensor.sun2"))
        val idxHidden = buildStack(":host { --energy-solar-color-1: initial; }", JSONObject().put("type", "energy-solar-graph"))
        val idxFills = all(idxHidden).filterIsInstance<ChartView>().single().builtScene!!.fills.map { it.color }
        assertTrue("local initial hides theme --energy-solar-color-1", EnergyChart.see(0xFF654321.toInt(), 0x7F) !in idxFills)
        val shadedBase = 0xFF000000.toInt() or (HaPalette.shade(0x123456, 1) ?: 0x123456)
        assertTrue("hidden indexed solar series shades base #123456", EnergyChart.see(shadedBase, 0x7F) in idxFills)

        // Energy base var hidden by unresolvable var() does not leak theme's #123456.
        val baseHidden = buildStack(":host { --energy-solar-color: var(--missing-var); }", JSONObject().put("type", "energy-solar-graph"))
        val baseFills = all(baseHidden).filterIsInstance<ChartView>().single().builtScene!!.fills.map { it.color }
        assertTrue("local unresolvable var() hides theme --energy-solar-color", EnergyChart.see(0xFF123456.toInt(), 0x7F) !in baseFills)

        // Graph --graph-color-1: initial hides theme #abcdef and falls through to theme --color-1 (#234567).
        val graphFallthrough = buildStack(":host { --graph-color-1: initial; }",
            JSONObject().put("type", "history-graph").put("entities", JSONArray().put("sensor.temp")))
        val fallthroughLine = all(graphFallthrough).filterIsInstance<ChartView>().single().builtScene!!.strokes.last { it.width == 1.5f }.color
        assertEquals("local initial on --graph-color-1 hides theme #abcdef and falls through to --color-1", 0xFF234567.toInt(), fallthroughLine)

        // Both --graph-color-1 and --color-1 hidden locally: does not leak theme's #234567.
        val bothHidden = buildStack(":host { --graph-color-1: initial; --color-1: var(--missing-var); }",
            JSONObject().put("type", "history-graph").put("entities", JSONArray().put("sensor.temp")))
        val bothHiddenLine = all(bothHidden).filterIsInstance<ChartView>().single().builtScene!!.strokes.last { it.width == 1.5f }.color
        assertNotEquals("local unresolvable var() hides theme --color-1", 0xFF234567.toInt(), bothHiddenLine)

        // Climate --state-climate-heat-color: initial hides theme #345678 and takes next graph color (index 1).
        val climateHidden = buildStack(":host { --state-climate-heat-color: initial; --graph-color-2: #00cc99; }",
            JSONObject().put("type", "history-graph").put("entities", JSONArray().put("climate.living")))
        val climateFill = all(climateHidden).filterIsInstance<ChartView>().single().builtScene!!.fills.first().color
        assertNotEquals("local initial hides theme --state-climate-heat-color",
            dev.glassworks.engine.vitro.cards.areaStyleColor(0xFF345678.toInt(), 0x7F), climateFill)
        assertEquals("empty climate heat color falls back to graph color index 1",
            dev.glassworks.engine.vitro.cards.areaStyleColor(0xFF00CC99.toInt(), 0x7F), climateFill)

        // Timeline zone --state-person-work-color: var(--missing) hides theme #456789 and takes generic graph color.
        val zoneHidden = buildStack(":host { --state-person-work-color: var(--missing-var); --graph-color-1: #00aaee; }",
            JSONObject().put("type", "history-graph").put("entities", JSONArray().put("person.alex")))
        val zoneBar = all(zoneHidden).filterIsInstance<ChartView>().single().builtScene!!.rects.first().color
        assertNotEquals("local unresolvable var() hides theme --state-person-work-color", 0xFF456789.toInt(), zoneBar)
        assertEquals("hidden zone state falls through to generic graph color", 0xFF00AAEE.toInt(), zoneBar)
    }

    @Test
    fun historyGraphSkipsResampleOnUnrelatedTemplateAndWaitsWhilePaused() {
        val tmpl = "{{ ':host { --graph-color-1: #00cc99; }' }}"
        val stack = buildStack(tmpl, JSONObject().put("type", "history-graph").put("entities", JSONArray().put("sensor.temp")))
        val card = all(stack).filterIsInstance<HistoryGraphCardView>().single()
        val chart = all(stack).filterIsInstance<ChartView>().single()
        val answer = requireNotNull(templateCallbacks[tmpl])
        val countAfterInit = card.resampleCount

        // Template changing an unrelated CSS variable must not resample history.
        answer(":host { --unrelated-var: 42px; }")
        idle()
        assertEquals("unrelated template change does not resample history", countAfterInit, card.resampleCount)

        // Off-screen (culled/paused): a real palette change waits instead of resampling immediately.
        card.setCulled(true)
        answer(":host { --graph-color-1: #00cc99; }")
        idle()
        assertEquals("paused history-graph defers palette resample while off-screen", countAfterInit, card.resampleCount)

        // Back on screen: deferred resample runs and applies the new stack color.
        card.setCulled(false)
        idle()
        assertTrue("resumed history-graph resamples once with new palette", card.resampleCount > countAfterInit)
        assertEquals("resumed history-graph line updated to #00cc99",
            0xFF00CC99.toInt(), chart.builtScene!!.strokes.last { it.width == 1.5f }.color)
    }

    @Test
    fun statisticsGraphEntityColorSupportsThemeNamesCssNamesHexRgbaAndSkipsPaletteIndex() {
        // #5596: HA resolves entities[].color via theme2hex(entity.color) against document.body (theme),
        // and only advances getGraphColorByIndex for entities without an explicit color.
        val tmpl = "{{ ':host { --graph-color-1: #00cc99; --amber-color: #112233; }' }}"
        val child = JSONObject()
            .put("type", "statistics-graph")
            .put("title", "Statistics Colors")
            .put("stat_types", JSONArray().put("mean"))
            .put("entities", JSONArray()
                .put(JSONObject().put("entity", "sensor.temp").put("color", "amber"))
                .put(JSONObject().put("entity", "sensor.temp2").put("color", "rebeccapurple"))
                .put(JSONObject().put("entity", "sensor.temp3").put("color", "#ff880080"))
                .put("sensor.temp4"))
        val stack = buildStack(tmpl, child)
        val chart = all(stack).filterIsInstance<ChartView>().single()
        val answer = requireNotNull(templateCallbacks[tmpl])
        answer(":host { --graph-color-1: #00cc99; --amber-color: #112233; }")
        idle()
        capture(stack, "5596-vitro-stat-colors")

        val amber = 0xFFFFC107.toInt()
        val rebecca = 0xFF663399.toInt()
        val orangeOpaque = 0xFFFF8800.toInt()
        val stackTeal = 0xFF00CC99.toInt()
        val expected = listOf(amber, rebecca, orangeOpaque, stackTeal)
        val lineColors = chart.builtScene!!.strokes.filter { it.width == 1.5f }.map { it.color }
        assertEquals("line series use amber (theme, not stack #112233), rebeccapurple, #ff8800 (alpha dropped), and index-0 teal",
            expected, lineColors)
        assertEquals("legend matches explicit entity colors + index-0 stack color", expected, legendColors(stack))

        // Open tooltip shows the exact same explicit and index-0 colors.
        chart.performClick()
        idle()
        val tipColors = ChartTips.showing!!.parts.first().rows.mapNotNull { it.color }
        assertEquals("tooltip dots match explicit entity colors + index-0 stack color", expected, tipColors)

        // Bar chart and rgba() also follow theme2hex (opaque #0a141e) and band alpha.
        val barCard = buildView(JSONObject()
            .put("type", "statistics-graph")
            .put("chart_type", "bar")
            .put("stat_types", JSONArray().put("mean"))
            .put("entities", JSONArray()
                .put(JSONObject().put("entity", "sensor.temp").put("color", "rgba(10, 20, 30, 0.5)"))
                .put(JSONObject().put("entity", "sensor.temp2").put("color", "#f0a"))))
        val barChart = all(barCard).filterIsInstance<ChartView>().single()
        val rgbaOpaque = 0xFF0A141E.toInt()
        val shortHex = 0xFFFF00AA.toInt()
        assertEquals("bar legend uses opaque rgba() and expanded #rgb with bar alpha",
            listOf(CardSurface.withAlpha(rgbaOpaque, 0.5f), CardSurface.withAlpha(shortHex, 0.5f)),
            legendColors(barCard))
        assertTrue("bar fill uses rgba() color", CardSurface.withAlpha(rgbaOpaque, 0.5f) in barChart.builtScene!!.fills.map { it.color })
    }

    @Test
    fun statisticsGraphEntityColorDuplicateLastWinsAndClearingRestoresPalette() {
        // Matches HA's _computeColors() forEach: later entry overwrites earlier one; entry without color clears it.
        val stack = buildStack(":host { --graph-color-1: #00cc99; }", JSONObject()
            .put("type", "statistics-graph")
            .put("stat_types", JSONArray().put("mean"))
            .put("entities", JSONArray()
                .put(JSONObject().put("entity", "sensor.temp").put("color", "#ff0000"))
                .put(JSONObject().put("entity", "sensor.temp").put("color", "#0000ff"))
                .put(JSONObject().put("entity", "sensor.temp2").put("color", "#ff0000"))
                .put("sensor.temp2")))
        assertEquals("last color wins for sensor.temp; cleared sensor.temp2 gets index 0 (#00cc99)",
            listOf(0xFF0000FF.toInt(), 0xFF00CC99.toInt()), legendColors(stack))
    }

    @Test
    fun historyGraphEntityColorDuplicateLastWinsAndStringEntryClears() {
        // Matches HA's hui-history-graph-card.ts setConfig / _computeColors: later duplicate wins; string entry clears.
        val stack = buildStack(":host { --graph-color-1: #00cc99; }", JSONObject()
            .put("type", "history-graph")
            .put("entities", JSONArray()
                .put(JSONObject().put("entity", "sensor.temp").put("color", "#ff0000"))
                .put(JSONObject().put("entity", "sensor.temp").put("color", "#0000ff"))
                .put(JSONObject().put("entity", "sensor.temp2").put("color", "#ff0000"))
                .put("sensor.temp2")))
        val strokes = all(stack).filterIsInstance<ChartView>().single().builtScene!!.strokes
            .filter { it.width == 1.5f && Color.alpha(it.color) == 255 }.map { it.color }
        assertEquals("history-graph last color wins (#0000ff); string entry clears sensor.temp2 to index 0 (#00cc99)",
            listOf(0xFF0000FF.toInt(), 0xFF00CC99.toInt()), strokes)
    }

    @Test
    fun entityConfigColorReadsPageThemeNotCardOrViewThemeForBothGraphs() {
        // HA's theme2hex() resolves theme color names against document.body (the page theme),
        // while uncolored series read --graph-color-1 from the card/view theme.
        val catalog = ThemeCatalog(themes = mapOf(
            "PageTheme" to ThemeCatalog.ThemeDefinition(base = mapOf("amber-color" to "#123456", "graph-color-1" to "#11aaee")),
            "CardTheme" to ThemeCatalog.ThemeDefinition(base = mapOf("amber-color" to "#ff00ff", "graph-color-1" to "#00cc99")),
        ))
        val pageTheme = ThemeResolver.resolve(catalog, dark = true, overrideTheme = "PageTheme")
        val cardTheme = ThemeResolver.resolve(catalog, dark = true, overrideTheme = "CardTheme")
        val base = makeCtx(cardTheme)
        seedStore(base.store)
        activeCtx = VitroCardContext(base.session, base.scope.copy(build = base.scope.build.copy(pageTheme = { pageTheme })))

        val statView = buildView(JSONObject()
            .put("type", "statistics-graph")
            .put("stat_types", JSONArray().put("mean"))
            .put("entities", JSONArray()
                .put(JSONObject().put("entity", "sensor.temp").put("color", "amber"))
                .put("sensor.temp2")))
        assertEquals("statistics-graph explicit amber asks page theme (#123456), uncolored uses card theme #00cc99",
            listOf(0xFF123456.toInt(), 0xFF00CC99.toInt()), legendColors(statView))

        val histView = buildView(JSONObject()
            .put("type", "history-graph")
            .put("entities", JSONArray()
                .put(JSONObject().put("entity", "sensor.temp").put("color", "amber"))
                .put("sensor.temp2")))
        val histStrokes = all(histView).filterIsInstance<ChartView>().single().builtScene!!.strokes
            .filter { it.width == 1.5f && Color.alpha(it.color) == 255 }.map { it.color }
        assertEquals("history-graph explicit amber asks page theme (#123456), uncolored uses card theme #00cc99",
            listOf(0xFF123456.toInt(), 0xFF00CC99.toInt()), histStrokes)
    }

    private fun checkStackLayoutAtCurrentDensity(expectedDp: Float) {
        assertEquals(expectedDp, ctx.dp, 0.02f)
        val stack = buildView(JSONObject()
            .put("type", "vertical-stack")
            .put("card_mod", JSONObject().put("style", ":host { --energy-solar-color: #ff00ff; --graph-color-1: #00cc99; }"))
            .put("cards", JSONArray()
                .put(JSONObject().put("type", "energy-solar-graph").put("title", "Solar"))
                .put(JSONObject().put("type", "history-graph").put("title", "History").put("entities", JSONArray().put("sensor.temp")))
                .put(JSONObject().put("type", "statistics-graph").put("title", "Stats").put("stat_types", JSONArray().put("mean"))
                    .put("entities", JSONArray().put(JSONObject().put("entity", "sensor.temp").put("color", "amber")).put("sensor.temp2")))))
        val charts = all(stack).filterIsInstance<ChartView>()
        val legends = all(stack).filterIsInstance<ChartLegendView>()
        assertEquals(3, charts.size)
        assertTrue("legends present", legends.isNotEmpty())
        for (c in charts) {
            assertTrue("chart has positive size at dp=$expectedDp", c.width > 0 && c.height > 0)
            assertNotNull("chart built scene at dp=$expectedDp", c.builtScene)
        }
        assertTrue("solar bar magenta at dp=$expectedDp", EnergyChart.see(0xFFFF00FF.toInt(), 0x7F) in charts[0].builtScene!!.fills.map { it.color })
        assertEquals("history line teal at dp=$expectedDp", 0xFF00CC99.toInt(), charts[1].builtScene!!.strokes.last { it.width == 1.5f }.color)
        assertEquals("statistics colors at dp=$expectedDp", listOf(0xFFFFC107.toInt(), 0xFF00CC99.toInt()),
            charts[2].builtScene!!.strokes.filter { it.width == 1.5f }.map { it.color })
    }

    @Test @Config(qualifiers = "w1000dp-h900dp-mdpi") fun layoutAtDensity100() = checkStackLayoutAtCurrentDensity(1f)
    @Test @Config(qualifiers = "w1000dp-h900dp-tvdpi") fun layoutAtDensity133() = checkStackLayoutAtCurrentDensity(1.33125f)
    @Test @Config(qualifiers = "w1000dp-h900dp-hdpi") fun layoutAtDensity150() = checkStackLayoutAtCurrentDensity(1.5f)
    @Test @Config(qualifiers = "w1000dp-h900dp-xhdpi") fun layoutAtDensity200() = checkStackLayoutAtCurrentDensity(2f)
    @Test @Config(qualifiers = "w1000dp-h900dp-420dpi") fun layoutAtDensity2625() = checkStackLayoutAtCurrentDensity(2.625f)
}
