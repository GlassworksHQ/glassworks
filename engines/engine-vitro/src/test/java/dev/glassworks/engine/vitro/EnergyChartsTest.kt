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
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ChartLegendView
import dev.glassworks.engine.vitro.cards.ChartTip
import dev.glassworks.engine.vitro.cards.ChartTips
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.ChartZoom
import dev.glassworks.engine.vitro.cards.ChartZoomSlider
import dev.glassworks.engine.vitro.cards.DeviceBars
import dev.glassworks.engine.vitro.cards.DevicePie
import dev.glassworks.engine.vitro.cards.DeviceSlice
import dev.glassworks.engine.vitro.cards.EnergyChart
import dev.glassworks.engine.vitro.cards.EnergyInk
import dev.glassworks.engine.vitro.cards.EnergyDevicesGraphCardView
import dev.glassworks.engine.vitro.cards.EnergyGaugeCardView
import dev.glassworks.engine.vitro.cards.EnergyGraphCardView
import dev.glassworks.engine.vitro.cards.LiveColors
import dev.glassworks.engine.vitro.cards.GraphWork
import dev.glassworks.engine.vitro.cards.EnergyTip
import dev.glassworks.engine.vitro.cards.HaAlert
import dev.glassworks.engine.vitro.cards.ZoomableChart
import dev.glassworks.engine.vitro.cards.energyChip
import dev.glassworks.engine.vitro.cards.Chips
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.energy.CompareMode
import dev.glassworks.engine.vitro.energy.EnergyAxis
import dev.glassworks.engine.vitro.energy.EnergyColor
import dev.glassworks.engine.vitro.energy.EnergyPoint
import dev.glassworks.engine.vitro.energy.EnergySeries
import dev.glassworks.engine.vitro.model.LovelaceParser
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
import java.time.Instant

/** HA's energy charts as a person uses them: what they ask Home Assistant, say on a tap, hide by their legend and remember. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h900dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EnergyChartsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val calls = ArrayList<JSONObject>()
    private val opened = ArrayList<String>()
    private val now = Instant.parse("2026-11-12T16:08:00Z").toEpochMilli()

    /** Six in the morning in Chicago, the first hour of [growth]. */
    private val six = Instant.parse("2026-11-12T12:00:00Z").toEpochMilli()

    private var sources: JSONArray? = JSONArray()
        .put(JSONObject().put("type", "grid").put("stat_energy_from", "sensor.in").put("stat_energy_to", "sensor.out"))
        .put(JSONObject().put("type", "solar").put("stat_energy_from", "sensor.sun"))
    private var devices = JSONArray()

    /** What each statistic grew by in the hours from [six]. */
    private var growth = mapOf("sensor.in" to listOf(2.0, 1.0), "sensor.out" to listOf(0.0, 0.5), "sensor.sun" to listOf(0.05, 3.0))
    private var units = mapOf<String, String>()
    private var version = "2026.12.4"
    private var currency = "USD"
    private var forecast: JSONObject? = null
    private var holdForecast = false
    private var releaseForecast: (() -> Unit)? = null

    private fun answer(msg: JSONObject, done: (Boolean, Any?, JSONObject?) -> Unit) {
        calls += msg
        when (msg.getString("type")) {
            "energy/get_prefs" -> sources?.let {
                val prefs = if (version == "2027.1.0b1") {
                    JSONObject().put("sources", it).put("devices", devices).put("fixed_costs", JSONArray())
                } else {
                    JSONObject().put("energy_sources", it).put("device_consumption", devices)
                        .put("device_consumption_water", JSONArray()).put("device_consumption_gas", JSONArray())
                }
                done(true, prefs, null)
            } ?: done(false, null, JSONObject().put("code", "not_found"))
            "energy/info" -> done(true, JSONObject().put("cost_sensors", JSONObject()).put("solar_forecast_domains", JSONArray()), null)
            "energy/solar_forecast" -> if (holdForecast) releaseForecast = { done(forecast != null, forecast, null) }
                else done(forecast != null, forecast, null)
            "recorder/get_statistics_metadata" -> done(true, JSONArray(growth.keys.map { JSONObject().put("statistic_id", it).put("statistics_unit_of_measurement", units[it] ?: "kWh") }), null)
            "recorder/statistics_during_period" -> if (refuse(msg)) done(false, null, JSONObject().put("code", "unknown_error")) else done(true, statistics(msg), null)
            else -> done(false, null, JSONObject().put("code", "unknown_command"))
        }
    }

    private var refuse: (JSONObject) -> Boolean = { false }

    private fun statistics(msg: JSONObject) = JSONObject().apply {
        val ids = msg.getJSONArray("statistic_ids").let { a -> (0 until a.length()).map(a::getString) }
        val type = msg.getJSONArray("types").getString(0)
        val length = if (msg.getString("period") == "5minute") 300_000L else 3_600_000L
        // The day before is the same day with half of it.
        val before = Instant.parse(msg.getString("start_time")).toEpochMilli() < now - 86_400_000L
        val first = if (before) six - 86_400_000L else six
        for (id in ids) growth[id]?.let { values ->
            put(id, JSONArray(values.mapIndexed { i, v -> JSONObject().put("start", first + i * length).put("end", first + (i + 1) * length).put(type, if (before) v / 2 else v) }))
        }
    }

    private val ctx: VitroCardContext by lazy {
        VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            haConfig = { JSONObject().put("version", version).put("time_zone", "America/Chicago").put("location_name", "Home").put("currency", currency) },
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = { opened += it },
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, callWs = ::answer, now = { now },
        )
    }

    private val zone = java.util.TimeZone.getDefault()
    private val kept get() = RuntimeEnvironment.getApplication().getSharedPreferences("vitro_energy", Context.MODE_PRIVATE)

    @Before
    fun anotherPanel() {
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("America/Chicago"))
        HaLocale.deviceZoneChanged(null)
        kept.edit().clear().commit()
        mapOf("sensor.in" to "Grid in", "sensor.out" to "Grid out", "sensor.sun" to "Roof", "sensor.car" to "Car", "sensor.oven" to "Oven", "sensor.tv" to "TV", "sensor.cost" to "Cost").forEach { (id, name) -> put(id, name) }
    }

    @After
    fun home() {
        held.forEach { it.countDown() }
        try {
            idle()
        } finally {
            // Also when a graph never comes back: the zone and the language are the whole process's.
            ChartTips.close()
            EnergyTip.close()
            HaLocale.set(FrontendLocale(), notify = false)
            java.util.TimeZone.setDefault(zone)
            HaLocale.deviceZoneChanged(null)
        }
    }

    private fun put(id: String, name: String, state: String = "1", unit: String = "kWh") =
        ctx.store.putLocal(EntityState(id, state, mapOf("friendly_name" to name, "unit_of_measurement" to unit)))

    private fun card(type: String, options: String = ""): CardSurface {
        val config = LovelaceParser.parseCard(JSONObject("{type:'$type'$options}"))
        val kinds = EnergyGraphCardView.Kind.entries.associateBy {
            when (it) { EnergyGraphCardView.Kind.DEVICES -> "energy-devices-detail-graph"; EnergyGraphCardView.Kind.POWER -> "power-sources-graph"; else -> "energy-${it.name.lowercase()}-graph" }
        }
        return kinds[type]?.let { EnergyGraphCardView(ctx, config, it) } ?: EnergyDevicesGraphCardView(ctx, config)
    }

    private val left = graphWorkLeft()

    /** The power chart is made on the graph thread and comes back here. */
    private fun idle() {
        awaitGraphWork(left)
        repeat(4) { shadowOf(Looper.getMainLooper()).idle() }
    }
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }.map { it.text.toString().replace('\u00A0', ' ').replace('\u202F', ' ') }
    private fun chart(v: View) = all(v).filterIsInstance<ChartView>().single()

    private val held = ArrayList<java.util.concurrent.CountDownLatch>()

    /** Keeps the graph thread busy until it's counted down, or the test is over: a failed one would hang all that follow. */
    private fun busy() = java.util.concurrent.CountDownLatch(1).also { latch ->
        held += latch
        GraphWork.run(ctx.main, { latch.await() }) {}
    }

    private fun <T : View> show(card: T, width: Float = 480f): T {
        (card.parent as? ViewGroup)?.removeView(card)
        activity.setContentView(LinearLayout(activity).apply { addView(card, LinearLayout.LayoutParams(ctx.px(width), LinearLayout.LayoutParams.WRAP_CONTENT)) })
        idle()
        chart(card).draw(Canvas(Bitmap.createBitmap(chart(card).width.coerceAtLeast(1), chart(card).height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)))
        return card
    }

    /** A finger at [x] and [y], CSS px in the chart. */
    private fun tap(card: View, x: Float, y: Float, after: Long = 400) {
        val chart = chart(card)
        // Two within 300 ms zoom.
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(after))
        val at = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(at, at, action, x * ctx.dp, y * ctx.dp, 0).let { chart.dispatchTouchEvent(it); it.recycle() }
        idle()
    }

    /** What the box over the chart says, null without one. */
    private fun tip(): String? = ChartTips.showing?.words?.replace('\u00A0', ' ')?.replace('\u202F', ' ')

    /** The box over the hour [i] after [six]. */
    private fun at(card: View, i: Int): String? {
        val w = chart(card).width / ctx.dp
        val hour = java.time.LocalTime.of(6 + i, 0).format(java.time.format.DateTimeFormatter.ofPattern("h:mm a", java.util.Locale.US)) + " –"
        return generateSequence(0f) { it + 4f }.takeWhile { it < w }.firstNotNullOfOrNull { x -> tap(card, x, 60f); tip()?.takeIf { hour in it.lineSequence().first() } }
    }

    private fun entry(card: View, name: String) = (all(card).filterIsInstance<TextView>().first { it.isShown && it.text.toString() == name }.parent as View)

    // ------------------------------------------------------------------ what a tap says

    /** #3635: a chart whose comparison was refused shows today's bars and says so; one about nothing but what's missing says only that. */
    @Test
    fun aChartSaysWhatHomeAssistantRefused() {
        val failed = HaText.ui("ui.components.data-table.load_error")
        assertTrue(failed.isNotEmpty())
        val before = "2026-11-12T00"
        refuse = { it.getString("start_time") < before }
        val usage = show(card("energy-usage-graph")) as EnergyGraphCardView
        assertFalse("nothing is compared", failed in texts(usage))
        usage.collection!!.run { setCompare(dev.glassworks.engine.vitro.energy.CompareMode.PREVIOUS); refresh() }
        idle()
        assertTrue(texts(usage).toString(), failed in texts(usage))
        assertEquals("the chart stays", 1f, chart(usage).alphaIn(usage))
        refuse = { false }
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(31))
        idle()
        assertFalse("and it's gone once the rest is here", failed in texts(usage))
        usage.collection!!.run { setCompare(dev.glassworks.engine.vitro.energy.CompareMode.NONE); refresh() }
        // The power chart, a new one.
        sources = JSONArray().put(JSONObject().put("type", "grid").put("stat_energy_from", "sensor.in").put("stat_energy_to", "sensor.out").put("stat_rate", "sensor.watts"))
        growth = growth + ("sensor.watts" to listOf(1.0, 2.0))
        put("sensor.watts", "Watts", unit = "W")
        refuse = { it.getJSONArray("types").getString(0) == "mean" }
        val power = card("power-sources-graph", ",collection_key:'energy_power'")
        show(power)
        assertTrue(failed in texts(power))
        assertEquals("no empty day", 0f, chart(power).alphaIn(power))
        refuse = { false }
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(31))
        idle()
        assertFalse(failed in texts(power))
        assertEquals(1f, chart(power).alphaIn(power))
    }

    /** One row of a section is 56 px, and four of its columns can be 150 px: the notice is whole there, in German too. */
    @Test
    fun aLowGaugeSaysItWhole() {
        val key = "ui.components.data-table.load_error"
        HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray().put(JSONObject().put("ei", "sensor.fossil").put("pl", "co2signal"))))
        put("sensor.fossil", "Fossil", "40", "%")
        val before = HaText.installed()
        for ((language, said) in listOf("en" to HaText.ui(key), "de" to "Daten konnten nicht geladen werden")) {
            HaText.install(language, before + (key to said))
            // Home Assistant here knows no `energy/fossil_energy_consumption`.
            val gauge = EnergyGaugeCardView(ctx, LovelaceParser.parseCard(JSONObject("{type:'energy-carbon-consumed-gauge'}")), EnergyGaugeCardView.Kind.CARBON)
            activity.setContentView(LinearLayout(activity).apply { addView(gauge, LinearLayout.LayoutParams(ctx.px(150f), ctx.px(56f))) })
            idle()
            val notice = all(gauge).filterIsInstance<HaAlert>().single()
            assertTrue("$said: inside the card", notice.top >= 0 && notice.bottom <= gauge.height)
            val words = all(notice).filterIsInstance<TextView>().single()
            assertEquals(said, words.text.toString().replace('\n', ' '))
            val lines = words.layout
            val lowest = words.top + words.totalPaddingTop + lines.getLineBaseline(lines.lineCount - 1) + words.paint.fontMetrics.descent
            val highest = words.top + words.totalPaddingTop + lines.getLineBaseline(0) + words.paint.fontMetrics.ascent
            assertTrue("$said: its words are whole, $highest to $lowest of ${notice.height}", highest >= 0 && lowest <= notice.height && lowest - words.top <= words.height)
        }
        HaText.install("en", before)
        HaDisplay.reset()
    }

    /** What's left of a view's own alpha under every one it's in, up to [card]. */
    private fun View.alphaIn(card: View): Float = generateSequence(this) { v -> (v.parent as? View)?.takeIf { it !== card } }.fold(1f) { a, v -> a * v.alpha }

    @Test
    fun aTapSaysWhatEachSourceGaveInThatHour() {
        val c = show(card("energy-usage-graph"))
        assertEquals("6:00 AM – 7:00 AM\nGrid in: 2 kWh\nSolar: 0.05 kWh\nTotal 2.05 kWh".lines().sorted(), at(c, 0)?.lines()?.sorted())
        // What went back is under the axis, after the others and not in their total.
        assertEquals("Grid out: -0.5 kWh", at(c, 1)?.lines()?.dropLast(1)?.last())
        assertTrue("a pointer is drawn at that hour", chart(c).over != null)
        (c.parent as ViewGroup).removeView(c)
        idle()
        assertNull("the box goes with its card", tip())
        assertNull(chart(c).over)
    }

    /** #4045. The devices as bars have their time nowhere, so there a finger does nothing. */
    @Test
    fun aSidewaysFingerTakesTheBoxAlong() {
        fun drag(card: View): List<String?> {
            val chart = chart(card)
            val at = SystemClock.uptimeMillis()
            val y = 60 * ctx.dp
            fun send(action: Int, x: Float) { MotionEvent.obtain(at, at, action, x, y, 0).let { chart.dispatchTouchEvent(it); it.recycle() }; idle() }
            // Over the two hours that have something, a day being 24 of them.
            val xs = (21..35 step 2).map { chart.width * it / 100f }
            send(MotionEvent.ACTION_DOWN, xs[0])
            val said = xs.drop(1).map { send(MotionEvent.ACTION_MOVE, it); tip() }
            send(MotionEvent.ACTION_UP, xs.last())
            return said
        }
        val usage = show(card("energy-usage-graph"))
        val said = drag(usage)
        assertTrue("$said", said.filterNotNull().distinct().size >= 2)
        assertTrue("$said", said.last() != null)
        assertEquals("it stays as the finger lifts", said.last(), tip())
        ChartTips.close()
        devices = JSONArray().put(JSONObject().put("stat_consumption", "sensor.car"))
        growth = growth + ("sensor.car" to listOf(1.0, 2.0))
        val bars = show(card("energy-devices-graph", ",collection_key:'energy_bars'"))
        assertEquals(emptyList<String>(), drag(bars).filterNotNull())
    }

    @Test
    fun aComparedDayIsSaidUnderTheDayItself() {
        val c = card("energy-solar-graph")
        ctx.session.energyCollection("energy_lovelace").setCompare(CompareMode.PREVIOUS)
        show(c)
        assertEquals("Nov 12: 7:00 AM – 8:00 AM\nProduction Roof: 3 kWh\nNov 11: 7:00 AM – 8:00 AM\nProduction Roof: 1.5 kWh", at(c, 1))
    }

    /** Home Assistant leaves out what formats as "0", which no number does in a language with digits of its own (#3625 review). */
    @Test
    fun whatIsZeroIsLeftOutInEveryLanguagesDigits() {
        HaLocale.set(FrontendLocale(language = "bn"), notify = false)
        growth = mapOf("sensor.in" to listOf(0.0, 1.0, 0.0), "sensor.out" to listOf(0.0, 0.0, 0.0), "sensor.sun" to listOf(2.0, 0.0004, 0.0))
        val c = show(card("energy-usage-graph"))
        val zero = HaFormat.formatNumber(0.0)
        assertTrue("Bengali has its own: $zero", zero != "0")
        val rows = generateSequence(0f) { it + 4f }.takeWhile { it < chart(c).width / ctx.dp }.mapNotNull { x -> tap(c, x, 60f); ChartTips.showing }.flatMap { t -> t.parts.flatMap { p -> p.rows } }.map { it.name to it.value.orEmpty() }.toSet()
        assertEquals("one source an hour: $rows", 2, rows.size)
        assertTrue("$rows", rows.none { it.second.startsWith("$zero ") || it.second.startsWith("$zero\u00A0") })
        val told = chart(c)
        ChartTips.close()
        told.performClick()
        idle()
        assertTrue("TalkBack's is the last hour with something in it", ChartTips.showing != null)
    }

    /** A box with a total in it goes with its chart, and with the total (#3625 review); another card's stays. */
    @Test
    fun aTotalsBoxGoesWithItsTotal() {
        val c = card("energy-usage-graph", ",title:'Usage'")
        val other = card("energy-solar-graph", ",title:'Solar'")
        activity.setContentView(LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; for (v in listOf(c, other)) addView(v, LinearLayout.LayoutParams(ctx.px(480f), LinearLayout.LayoutParams.WRAP_CONTENT)) })
        idle()
        fun chip(v: View) = all(v).filterIsInstance<TextView>().first { it.isShown && it.hasOnClickListeners() && "kWh" in it.text }
        fun open(v: View) { chip(v).performClick(); idle(); assertTrue(EnergyTip.showing) }
        open(c)
        growth = growth + ("sensor.in" to listOf(4.0, 1.0))
        ctx.session.energyCollection("energy_lovelace").refresh()
        idle()
        assertFalse("new data, new totals", EnergyTip.showing)
        open(c)
        (c.parent as ViewGroup).removeView(c)
        idle()
        assertFalse("no chart", EnergyTip.showing)
        show(c)
        activity.setContentView(LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; (c.parent as ViewGroup).removeView(c); for (v in listOf(c, other)) { (v.parent as? ViewGroup)?.removeView(v); addView(v, LinearLayout.LayoutParams(ctx.px(480f), LinearLayout.LayoutParams.WRAP_CONTENT)) } })
        idle()
        open(other)
        (c.parent as ViewGroup).removeView(c)
        idle()
        assertTrue("another card's", EnergyTip.showing)
        val gauge = EnergyGaugeCardView(ctx, LovelaceParser.parseCard(JSONObject("{type:'energy-solar-consumed-gauge'}")), EnergyGaugeCardView.Kind.SOLAR)
        (other.parent as ViewGroup).addView(gauge, LinearLayout.LayoutParams(ctx.px(240f), ctx.px(240f)))
        idle()
        (gauge.parent as ViewGroup).removeView(gauge)
        idle()
        assertTrue("a gauge that goes away closes only its own (#3678)", EnergyTip.showing)
        EnergyTip.close()
    }

    /** A long name is cut so that the box fits a small screen with its value in it (#3625 review). */
    @Test
    fun aLongNameLeavesItsValueInTheWindow() {
        val long = "The dehumidifier in the laundry room behind the kitchen"
        fun box(name: String, area: String? = null, most: Float) = ChartTips.Box(ctx, ChartTip(listOf(ChartTip.Part("6:00 AM – 7:00 AM", listOf(ChartTip.Row(0, name, "12.34 kWh", area), ChartTip.Row(0, "Car", "2 kWh"))))), most)
        assertTrue("wider than an S1 without that", box(long, "Laundry room", 2_000f).widthCss > 320f)
        for (area in listOf(null, "Laundry room", "The laundry room behind the kitchen on the ground floor")) {
            val b = box(long, area, 304f)
            assertTrue("$area: ${b.widthCss}", b.widthCss <= 304f)
            val row = b.drawnRows.first()
            assertTrue("$area: $row", row.endsWith(": 12.34 kWh") && "\u2026" in row && row.startsWith("The dehumidifier"))
            assertEquals("one that fits stays", "Car: 2 kWh", b.drawnRows[1])
        }
        assertEquals("nothing's cut where there's room", "$long · Laundry room: 12.34 kWh", box(long, "Laundry room", 2_000f).drawnRows.first())
        assertTrue("TalkBack reads it whole", long in box(long, null, 304f).contentDescription)
    }

    /** Two periods of ten devices are taller than a 480 px screen: the lists give way, never the titles and the totals (#3678). */
    @Test
    fun aLongListKeepsItsTotalsOnTheScreen() {
        fun part(name: String, n: Int) = ChartTip.Part(name, (1..n).map { ChartTip.Row(0, "Device $it", "$it kWh") }, "Total $name")
        val tip = ChartTip(listOf(part("today", 10), part("yesterday", 10)))
        assertTrue("taller without that", ChartTips.Box(ctx, tip, 1_000f).heightCss > 464f)
        for (most in listOf(464f, 300f, 220f)) {
            val box = ChartTips.Box(ctx, tip, 1_000f, most)
            assertTrue("$most: ${box.heightCss}", box.heightCss <= most && box.heightCss > most - 40f)
            assertEquals("$most: ${box.drawnRows}", if (most > 400f) 1 else 2, box.drawnRows.count { it == "\u2026" })
            assertTrue("$most: the first ones stay", box.drawnRows.first() == "Device 1: 1 kWh")
            assertTrue("TalkBack reads them all", "Device 10: 10 kWh" in box.contentDescription && "Total yesterday" in box.contentDescription)
        }
        val fits = ChartTip(listOf(part("today", 3)))
        assertSame("nothing goes where all of it fits", fits, fits.within(5))
        // The longer list gives way first.
        assertEquals(listOf(4, 2), ChartTip(listOf(part("today", 9), part("yesterday", 2))).within(4 + 1 + 6).parts.map { it.rows.size })
    }

    /** A touch the page took over to scroll isn't where TalkBack's next tap is (#3678). */
    @Test
    fun aCancelledTouchIsNoPlaceForTheNextTap() {
        val c = show(card("energy-usage-graph"))
        val chart = chart(c)
        fun send(action: Int) = MotionEvent.obtain(0, 0, action, 4f, 60f, 0).also { chart.dispatchTouchEvent(it); it.recycle() }
        chart.performClick()
        idle()
        val nowhere = tip()
        assertTrue("$nowhere", nowhere != null)
        ChartTips.close()
        send(MotionEvent.ACTION_DOWN)
        send(MotionEvent.ACTION_CANCEL)
        chart.performClick()
        idle()
        assertEquals(nowhere, tip())
    }

    @Test
    fun theBoxIsAsLargeAsHomeAssistants() {
        // Measured in Firefox: the usage, solar and power charts' boxes and the donut's.
        fun size(vararg rows: String, title: String, total: String? = null): Pair<Float, Float> {
            val box = ChartTips.Box(ctx, ChartTip(listOf(ChartTip.Part(title, rows.map { ChartTip.Row(0, it.substringBefore(": "), it.substringAfter(": ")) }, total))), 1_000f)
            return box.widthCss to box.heightCss
        }
        fun same(w: Float, h: Float, got: Pair<Float, Float>) {
            assertEquals(w, got.first, 1f)
            assertEquals(h, got.second, 0.5f)
        }
        same(197.3f, 129.33f, size("High tariff: 0.3 kWh", "Low tariff consumed: 0.3 kWh", "Battery discharge: 0.1 kWh", "Solar: 0.1 kWh", title = "3:00 AM – 4:00 AM", total = "Total 0.8 kWh"))
        same(193.28f, 111.33f, size("Production Roof solar: 2 kWh", "Production Garage: 0.8 kWh", "Forecast Roof solar: 2.5 kWh", title = "6:00 AM – 7:00 AM", total = "Total produced 2.8 kWh"))
        same(152.12f, 111.33f, size("Solar: 2.2 kW", "Battery: -0.6 kW", "Grid: -1.2 kW", "Consumption: 0.4 kW", title = "7:17 AM"))
        same(173.35f, 57.33f, size("Energy: 3.1 kWh (33.51%)", title = "Car charger"))
    }

    @Test
    fun theBoxStaysInTheWindowAndOnAPhoneInTheChart() {
        // Past the tap, before it at the chart's end, and never out of the window.
        assertEquals(70f, ChartTips.place(50f, 100f, 400f, 20f, 1000f, false, 2f), 0f)
        assertEquals(230f, ChartTips.place(350f, 100f, 400f, 20f, 1000f, false, 2f), 0f)
        assertEquals(70f, ChartTips.place(50f, 390f, 400f, 20f, 1000f, false, 2f), 0f)
        assertEquals(-12f, ChartTips.place(50f, 990f, 400f, 20f, 1000f, false, 2f), 0f)
        assertEquals(0f, ChartTips.place(100f, 300f, 360f, 20f, 400f, true, 2f), 0f)
    }

    // ------------------------------------------------------------------ the legend

    @Test
    fun theLegendHidesASeriesAndALongPressTheOthers() {
        val c = show(card("energy-usage-graph"))
        entry(c, "Grid in").performClick()
        idle(); show(c)
        assertFalse("${at(c, 0)}", "Grid in" in at(c, 0).orEmpty())
        entry(c, "Grid in").performLongClick()
        idle(); show(c)
        assertEquals("6:00 AM – 7:00 AM\nGrid in: 2 kWh", at(c, 0))
        entry(c, "Grid in").performLongClick()
        idle(); show(c)
        assertTrue("${at(c, 0)}", "Solar: 0.05 kWh" in at(c, 0).orEmpty())
    }

    private fun withDevices() {
        devices = JSONArray(listOf("sensor.car", "sensor.oven", "sensor.tv").map { JSONObject().put("stat_consumption", it) })
        growth = growth + mapOf("sensor.car" to listOf(1.0, 1.5), "sensor.oven" to listOf(0.5, 0.0), "sensor.tv" to listOf(0.004, 0.02))
    }

    @Test
    fun aQuotedDeviceLimitLeavesOnlyTheLargestAndTheRestIsUntracked() {
        withDevices()
        val detail = show(card("energy-devices-detail-graph", ",max_devices:'1'"))
        val first = at(detail, 0).orEmpty()
        assertTrue(first, "Car: 1 kWh" in first && "Untracked consumption: 1.05 kWh" in first)
        assertFalse(first, "Oven" in first || "TV" in first)
        val summary = show(card("energy-devices-graph", ",max_devices:'1',modes:['bar']"))
        assertEquals("Car 2.5 kWh", chart(summary).contentDescription.toString().replace('\u00A0', ' '))
    }

    @Test
    fun aFractionalLimitComparesTheDeviceRankInDetailButTruncatesTheSummary() {
        withDevices()
        val detail = show(card("energy-devices-detail-graph", ",max_devices:1.5"))
        val first = at(detail, 0).orEmpty()
        assertTrue(first, "Oven: 0.5 kWh" in first && "TV" !in first)
        val summary = show(card("energy-devices-graph", ",max_devices:1.5,modes:['bar']"))
        assertEquals("Car 2.5 kWh", chart(summary).contentDescription.toString().replace('\u00A0', ' '))
        val empty = show(card("energy-devices-graph", ",max_devices:0.5,modes:['bar']"))
        assertTrue("splice(0.5) removes every bar", chart(empty).builtScene!!.fills.isEmpty())
    }

    @Test
    fun hiddenDevicesStayHiddenTheNextTime() {
        withDevices()
        val c = show(card("energy-devices-detail-graph"))
        assertEquals("6:00 AM – 7:00 AM", at(c, 0)?.lines()?.first())
        assertEquals(listOf("Car: 1 kWh", "Oven: 0.5 kWh", "TV: 0.004 kWh"), at(c, 0)?.lines()?.subList(1, 4))
        entry(c, "Oven").performClick()
        idle()
        val again = show(card("energy-devices-detail-graph"))
        assertFalse("${at(again, 0)}", "Oven" in at(again, 0).orEmpty())
        assertTrue("${at(again, 0)}", "Car: 1 kWh" in at(again, 0).orEmpty())
        // A name in its legend opens the device.
        all(again).filterIsInstance<TextView>().first { it.text.toString() == "Car" }.performClick()
        assertEquals(listOf("sensor.car"), opened)
    }

    @Test
    fun aBarLabelOpensARecordedDeviceWithoutAStateButSkipsExternalStatistics() {
        devices = JSONArray(listOf("sensor.old_pump", "meter:external").map { JSONObject().put("stat_consumption", it) })
        growth = growth + mapOf("sensor.old_pump" to listOf(2.0), "meter:external" to listOf(1.0))
        ctx.store.markSnapshot(setOf("sensor.old_pump"))
        val bars = show(card("energy-devices-graph", ",modes:['bar']"))
        assertTrue(chart(bars).contentDescription.toString().contains("sensor.old_pump"))
        tap(bars, 12f, 24f)
        tap(bars, 12f, 64f)
        assertEquals(listOf("sensor.old_pump"), opened)
    }

    @Test
    fun aCardKeepsWhatAnotherOneHasHidden() {
        withDevices()
        val all = show(card("energy-devices-detail-graph"))
        entry(all, "TV").performClick()
        idle()
        // The two largest alone: the TV isn't in this one's legend.
        val few = show(card("energy-devices-detail-graph", ",max_devices:2"))
        entry(few, "Oven").performClick()
        idle()
        entry(few, "Oven").performClick()
        idle()
        val again = show(card("energy-devices-detail-graph"))
        assertFalse("${at(again, 0)}", "TV" in at(again, 0).orEmpty())
        assertTrue("${at(again, 0)}", "Oven: 0.5 kWh" in at(again, 0).orEmpty())
    }

    @Test
    fun talkBackReadsTheChartItsLegendAndAPeriod() {
        withDevices()
        val c = show(card("energy-devices-detail-graph"))
        val chart = chart(c)
        assertTrue("${chart.contentDescription}", "kWh" in chart.contentDescription.toString())
        assertTrue(chart.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        assertEquals("Car, 2.5 kWh", entry(c, "Car").contentDescription.toString().replace('\u00A0', ' '))
        // Its double tap has no place: the last period there's something to say of.
        chart.performClick()
        idle()
        assertTrue("${tip()}", tip().orEmpty().startsWith("7:00 AM"))
        assertEquals("Car 2.5 kWh, Oven 0.5 kWh, TV 0.02 kWh", chart(show(card("energy-devices-graph", ",modes:['bar']"))).contentDescription.toString().replace('\u00A0', ' '))
    }

    @Test
    fun talkBacksTapOnADevicesChartSaysTheOneThatUsedTheMost() {
        withDevices()
        // The donut has what no device took, too.
        for ((shape, most) in listOf("bar" to "Car", "pie" to "Untracked consumption")) {
            chart(show(card("energy-devices-graph", ",modes:['$shape']"))).performClick()
            idle()
            val said = tip().orEmpty()
            assertTrue("$shape: $said", said.startsWith(most) && "kWh" in said)
        }
    }

    @Test
    fun aDevicesChartIsAControlWithItsDevicesInIt() {
        withDevices()
        for (shape in listOf("bar", "pie")) assertTrue(shape, devicesChartIsAControl(shape))
    }

    @Test
    fun aDevicesChartWithNoAnswerYetIsNoControl() {
        sources = null
        for (shape in listOf("bar", "pie")) assertFalse(shape, devicesChartIsAControl(shape))
    }

    private fun devicesChartIsAControl(shape: String): Boolean = chart(show(card("energy-devices-graph", ",modes:['$shape']"))).let {
        assertEquals("$shape, to TalkBack", it.isClickable, it.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        it.isClickable
    }

    @Test
    fun theTotalsWrapWhereTheTitleLeavesThemNoRoom() {
        sources = JSONArray().put(JSONObject().put("type", "grid").put("stat_energy_from", "sensor.in").put("stat_cost", "sensor.cost"))
        growth = mapOf("sensor.in" to listOf(2.0, 1.0), "sensor.cost" to listOf(0.5, 0.31))
        fun chips(width: Float): List<Pair<Int, Int>> {
            val c = card("energy-usage-graph", ",title:'Energy usage'")
            activity.setContentView(LinearLayout(activity).apply { addView(c, LinearLayout.LayoutParams(ctx.px(width), LinearLayout.LayoutParams.WRAP_CONTENT)) })
            idle()
            return all(c).filterIsInstance<TextView>().filter { "0.81" in it.text || it.text.startsWith("3") && "kWh" in it.text }.map { v -> IntArray(2).also(v::getLocationInWindow).let { it[0] + v.width to it[1] } }
        }
        chips(480f).let { (a, b) -> assertEquals("side by side", a.second, b.second); assertTrue(a.first < b.first) }
        chips(200f).let { (a, b) -> assertTrue("one over the other", a.second < b.second); assertEquals("at the header's end", a.first, b.first) }
    }

    /** A legend's entries follow each other by their texts' own widths, as the browser's row does: whole px each put the later ones 1 px on. */
    @Test
    fun theLegendsEntriesAddUpToTheirOwnWidths() {
        sources = JSONArray().put(JSONObject().put("type", "grid").put("stat_energy_from", "sensor.in").put("stat_rate", "sensor.grid_power")).put(JSONObject().put("type", "solar").put("stat_energy_from", "sensor.sun").put("stat_rate", "sensor.sun_power"))
        growth = growth + mapOf("sensor.grid_power" to listOf(0.4, 0.5), "sensor.sun_power" to listOf(1.0, 1.2))
        put("sensor.grid_power", "Grid power", "400", "W")
        put("sensor.sun_power", "Sun power", "1.2", "kW")
        val legend = all(show(card("power-sources-graph"), 700f)).filterIsInstance<ChartLegendView>().single()
        fun left(v: View): Float { var x = 0f; var p: View = v; while (p !== legend) { x += p.x; p = p.parent as View }; return x }
        val texts = all(legend).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }.sortedBy(::left)
        assertTrue("one row with values: ${texts.map { it.text }}", texts.size >= 4 && texts.map { (it.parent as View).top }.distinct().size == 1)
        fun own(v: TextView) = android.text.Layout.getDesiredWidth(v.text, v.paint)
        for ((name, value) in texts.chunked(2)) assertEquals("${value.text} after ${name.text}", left(name) + own(name) + ctx.px(4f), left(value), 0.01f)
        val gaps = texts.chunked(2).zipWithNext { (_, value), (next, _) -> left(next) - left(value) - own(value) }
        for (g in gaps) assertEquals("$gaps", gaps[0], g, 0.01f)
    }

    // ------------------------------------------------------------------ the devices' bars and donut

    @Test
    fun aCorrectionCountsInUseButTakesNoSliceWhenCompoundDevicesAreHidden() {
        sources = JSONArray().put(sources!!.getJSONObject(0))
        devices = JSONArray(listOf("sensor.car", "sensor.oven").map { JSONObject().put("stat_consumption", it) })
        growth = mapOf("sensor.in" to listOf(10.0), "sensor.car" to listOf(5.0), "sensor.oven" to listOf(-1.0))
        val pie = show(card("energy-devices-graph", ",modes:['pie'],hide_compound_stats:true"))
        val said = chart(pie).contentDescription.toString().replace('\u00A0', ' ').replace('\u202F', ' ')
        assertTrue(said, "Untracked consumption 6 kWh" in said)
        assertFalse(names(480f, "Car" to 5.0, "Oven" to -1.0).contains("Oven"))
        val bars = show(card("energy-devices-graph", ",modes:['bar'],hide_compound_stats:true"))
        assertTrue(chart(bars).builtScene!!.texts.any { it.text.startsWith("-") })
        val normal = show(card("energy-devices-graph", ",modes:['bar']"))
        assertFalse(chart(normal).builtScene!!.texts.any { it.text.startsWith("-") })
    }

    @Test
    fun theDevicesChartRemembersItsShapeAndSaysADevicesShare() {
        withDevices()
        val c = show(card("energy-devices-graph"))
        assertTrue("bars have no legend", all(c).filterIsInstance<ChartLegendView>().single().visibility == View.GONE)
        val turn = all(c).first { it.contentDescription?.toString() == "Change chart type" }
        turn.performClick()
        idle(); show(c)
        val w = chart(c).width / ctx.dp
        val h = chart(c).height / ctx.dp
        val said = LinkedHashSet<String?>()
        var x = 0f
        while (x < w) { tap(c, x, h / 2); said += tip(); x += 6f }
        assertTrue("$said", said.any { it?.startsWith("Car\nEnergy: 2.5 kWh (") == true && it.endsWith("%)") })
        // The donut the next time too.
        val again = show(card("energy-devices-graph"))
        assertTrue(all(again).filterIsInstance<ChartLegendView>().single().visibility == View.VISIBLE)
        // Only one shape: no button for another, and the one kept isn't one of its own.
        val bars = show(card("energy-devices-graph", ",modes:['bar']"))
        assertTrue(all(bars).none { it.contentDescription?.toString() == "Change chart type" })
        assertTrue(all(bars).filterIsInstance<ChartLegendView>().single().visibility == View.GONE)
    }

    /** The names round a donut [width] wide, each as its lines, by their slices' order. */
    private fun names(width: Float, vararg devices: Pair<String, Double>): List<String> {
        val slices = devices.map { (name, v) -> DeviceSlice(name, 0, v, null, null) }
        return DevicePie(slices, false, emptyList(), mobile = false).scene(width, 300f, ctx).scene.texts.map { it.text }
    }

    @Test
    fun aDeviceWithoutANameLeavesTheDonutAsItIs() {
        // Two small slices side by side: their names are moved apart, and wrapped again.
        assertEquals(listOf("Heat pump", "TV"), names(700f, "Heat pump" to 90.0, "" to 5.0, "TV" to 5.0))
        assertEquals(emptyList<String>(), names(700f, "" to 90.0, "" to 5.0, "" to 5.0))
    }

    @Test
    fun aNameMovedOffAnotherIsWrappedInItsOwnWidth() {
        // Letters that aren't ASCII are taken for wider than they are: a name that fits is broken all the same, as HA's is.
        val moved = names(700f, "Heat pump" to 90.0, "\u0422\u0435\u043b\u0435\u0432\u0438\u0437\u043e\u0440" to 5.0, "Dryer" to 5.0)
        assertTrue("$moved", "Dryer" in moved && "\u0422\u0435\u043b\u0435\u0432\u0438\u0437\u043e\u0440" !in moved)
        assertEquals("\u0422\u0435\u043b\u0435\u0432\u0438\u0437\u043e\u0440", moved.filter { it[0] >= '\u0400' }.joinToString(""))
    }

    /** The six devices of the parity cases, in a 150 px card's donut. */
    private fun narrowDonut(vararg total: String): List<String> {
        val slices = listOf("Car charger" to 3.1, "Kitchen circuit (untracked)" to 2.83, "Heat pump energy" to 2.35, "Fridge" to 0.49, "Lights and everything else upstairs" to 0.38, "Gas pump energy" to 0.1)
            .map { (name, v) -> DeviceSlice(name, 0, v, null, null) }
        return DevicePie(slices, false, total.toList(), mobile = false).scene(116f, 108f, ctx).scene.texts.map { it.text }
    }

    /** The total is a slice's name too: a smaller slice's under it isn't drawn. */
    @Test
    fun aNameOverTheTotalGivesWayToIt() {
        assertTrue("${narrowDonut()}", "Kitche" in narrowDonut())
        val shown = narrowDonut("Total", "9.25 kWh")
        assertTrue("$shown", "Kitche" !in shown && "Fri" in shown && shown.takeLast(2) == listOf("Total", "9.25 kWh"))
    }

    /** Which of two names stays goes by the boxes round their slices, to the last bit where the slices are one size: ECharts 6.1.0's own, run in Node. */
    @Test
    fun aSlicesBoxIsECharts() {
        fun boxes(width: Int, height: Int, vararg values: Double): List<Double> {
            val size = minOf(width, height) / 2.0
            return DevicePie.turns(values.toList()).map { (from, to) ->
                DevicePie.Companion.Reach().also { DevicePie.sector(width / 2.0, height / 2.0, size * 0.4, size * 0.7, from, to, it) }.size
            }
        }
        assertEquals(listOf(982.2158613177596, 780.5952382924402, 982.2158613177606, 982.215861317759, 780.5952382924407, 982.2158613177612), boxes(116, 200, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0))
        assertEquals(listOf(848.3239707432798, 673.5610375480003, 848.32397074328, 848.3239707432796, 673.5610375480009, 848.3239707432809), boxes(116, 108, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0))
        assertEquals(listOf(2972.944707039902, 2381.845380638401, 2972.9447070399033, 2972.9447070399037, 2381.8453806384023, 2972.9447070399056), boxes(290, 200, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0))
        assertEquals(listOf(4259.834041252815, 4259.834041252816, 4259.834041252814, 4259.834041252813), boxes(464, 184, 1.0, 1.0, 1.0, 1.0))
        for ((mine, theirs) in boxes(116, 108, 3.1, 2.83, 2.35, 0.49, 0.38, 0.1) zip listOf(2181.7416724836658, 1569.906223820942, 1236.9647327276407, 247.48868967930673, 176.0497741849328, 59.87587427347534)) assertEquals(theirs, mine, 1e-9)
    }

    @Test
    fun correctionsAloneDrawToTheLeftOfZero() {
        val devices = listOf(DeviceSlice("Oven", 0, -5.0, null, null), DeviceSlice("Car", 0, 0.0, null, null))
        val bars = DeviceBars.scene(devices, false, 480f, 200f, false, ctx)
        val labels = bars.scene.texts
        val ticks = labels.filter { it.text.toDoubleOrNull() != null }
        assertEquals("-5", ticks.first().text)
        assertEquals("0", ticks.last().text)
        val zero = ticks.last().x
        val y = labels.single { it.text == "Oven" }.cy
        assertSame(devices.first(), bars.at(ticks.first().x + 1f, y)?.slice)
        assertSame(devices.first(), bars.at(zero - 1f, y)?.slice)
        assertNull(bars.at(zero + 1f, y))
    }

    /** ECharts makes room for the longest name as it's drawn, and 3 px, not for the width it may have at most. */
    @Test
    fun theBarsStartBesideTheLongestName() {
        for (names in listOf(listOf("Car", "Heat pump energy"), listOf("Fridge", "Lights and everything else upstairs"))) {
            val texts = DeviceBars.scene(names.map { DeviceSlice(it, 0, 1.0, null, null) }, false, 480f, 200f, false, ctx).scene.texts
            assertEquals(names[1], 5f + ChartView.width(names[1]) + 3f, texts.first { it.text == names[1] }.x, 0.2f)
        }
    }

    /** In a 150 px card a one-word title stays whole on one line and its button runs into the padding, as the emulator showed in Hebrew. */
    @Test
    fun aTitlesWordIsNeverBrokenForItsButton() {
        withDevices()
        fun parts(title: String): Triple<TextView, View, View> {
            val c = show(card("energy-devices-graph", ",title:'$title'"), 150f)
            val text = all(c).filterIsInstance<TextView>().first { it.text.toString() == title }
            return Triple(text, (text.parent as ViewGroup).getChildAt(1), text.parent as View)
        }
        parts("Consumption").let { (text, button, row) ->
            assertEquals("one line", 1, text.lineCount)
            assertEquals("the button right after it, whole", listOf(text.right, ctx.px(48f)), listOf(button.left, button.width))
            assertTrue("into the padding", button.right > row.width - row.paddingRight)
        }
        parts("Heat use").let { (text, button, row) ->
            assertEquals("two words, two lines", 2, text.lineCount)
            assertEquals(row.width - row.paddingRight, button.right)
        }
    }

    @Test
    fun aLegendPastItsShareStaysInItsBox() {
        withDevices()
        val c = show(card("energy-devices-graph", ",modes:['pie'],expand_legend:true"), 150f)
        val box = all(c).filterIsInstance<ChartLegendView>().single().parent as View
        assertEquals(android.graphics.Rect(0, 0, box.width, box.height), box.clipBounds)
    }

    // ------------------------------------------------------------------ power

    @Test
    fun thePowerChartAsksForItsPowerAndItsLegendFollowsTheSensors() {
        sources = JSONArray().put(JSONObject().put("type", "grid").put("stat_energy_from", "sensor.in").put("stat_rate", "sensor.grid_power")).put(JSONObject().put("type", "solar").put("stat_energy_from", "sensor.sun").put("stat_rate", "sensor.sun_power"))
        growth = growth + mapOf("sensor.grid_power" to listOf(0.4, 0.5), "sensor.sun_power" to listOf(1.0, 1.2))
        put("sensor.grid_power", "Grid power", "400", "W")
        put("sensor.sun_power", "Sun power", "1.2", "kW")
        val c = show(card("power-sources-graph"))
        val asked = calls.filter { it.getString("type") == "recorder/statistics_during_period" && it.getJSONArray("types").getString(0) == "mean" }
        // Five minutes at a time, and the hours for what those don't have any more.
        assertEquals(listOf("5minute", "hour"), asked.map { it.getString("period") })
        assertTrue("${texts(c)}", texts(c).containsAll(listOf("400 W", "1.2 kW", "1.6 kW")))
        val views = all(c)
        put("sensor.grid_power", "Grid power", "-200", "W")
        idle()
        assertEquals("and build nothing", views, all(c))
        assertTrue("${texts(c)}", texts(c).containsAll(listOf("-200 W", "1 kW")))
        assertEquals("the reports ask for nothing", asked.size, calls.count { it.optJSONArray("types")?.optString(0) == "mean" })
    }

    /** A week of power stopped the main thread for a third of a second on an S1 (#3601): only the finished picture comes there. */
    @Test
    fun thePowerChartIsMadeAsideAndALegendTapDoesntStopNewData() {
        sources = JSONArray().put(JSONObject().put("type", "grid").put("stat_energy_from", "sensor.in").put("stat_rate", "sensor.grid_power")).put(JSONObject().put("type", "solar").put("stat_energy_from", "sensor.sun").put("stat_rate", "sensor.sun_power"))
        growth = growth + mapOf("sensor.grid_power" to listOf(0.4, 0.5), "sensor.sun_power" to listOf(1.0, 1.2))
        put("sensor.grid_power", "Grid power", "400", "W")
        put("sensor.sun_power", "Sun power", "1.2", "kW")
        val c = show(card("power-sources-graph"))
        val first = chart(c).builtScene
        fun highest() = chart(c).builtScene!!.texts.mapNotNull { it.text.toDoubleOrNull() }.max()
        assertTrue("up to 1.7 kW: ${highest()}", highest() < 5)
        // The graph thread is busy as new data comes and somebody hides the sun.
        val busy = busy()
        growth = growth + ("sensor.grid_power" to listOf(4.0, 9.0))
        ctx.session.energyCollection("energy_lovelace").refresh()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("the last picture stays until the next is done", chart(c).builtScene === first)
        entry(c, "Solar").performClick()
        shadowOf(Looper.getMainLooper()).idle()
        busy.countDown()
        idle()
        assertTrue("the new data is there: ${highest()}", highest() > 5)
        assertTrue("and the sun is hidden", "sun" !in at(c, 1).orEmpty().lowercase() && "solar" !in at(c, 1).orEmpty().lowercase())
    }

    @Test @Config(qualifiers = "w1000dp-h900dp-213dpi")
    fun energyPinchUsesTheAxisScaleAtFourThirds() = checkPinchScale(60f / 45)

    @Test @Config(qualifiers = "w1000dp-h900dp-420dpi")
    fun energyPinchUsesTheAxisScaleAtTwoAndFiveEighths() = checkPinchScale(60f / 23)

    private fun checkPinchScale(cssPx: Float) {
        growth = growth.mapValues { (_, v) -> List(10) { v[it % 2] + it } }
        val card = show(card("energy-usage-graph"), 800f)
        val host = all(card).filterIsInstance<ZoomableChart>().single()
        val gesture = ChartPinches(card, host, "usage", ::idle)
        val w = host.width.toFloat()
        gesture.move(0.4f * w to 0.6f * w, 0.2f * w to 0.8f * w)
        try {
            val layer = checkNotNull(gesture.layer)
            assertTrue(layer.shows)
            val plot = checkNotNull(host.chart.builtScene?.plot)
            val (sx, sy) = host.chart.stretch()
            val clip = checkNotNull(layer.clipBounds)
            assertEquals(kotlin.math.ceil(plot.right * (cssPx * sx)).toInt(), clip.right)
            assertEquals(kotlin.math.ceil((plot.bottom + 1f) * (cssPx * sy)).toInt(), clip.bottom)
        } finally {
            gesture.lift()
        }
    }

    @Test @Config(qualifiers = "w1000dp-h900dp-420dpi")
    fun chartKeepsTheFractionOfAGridCellMeasuredInPagePixels() {
        val chart = ChartView(activity, 60f / 23)
        val cell = android.widget.FrameLayout(activity)
        val params = dev.glassworks.engine.vitro.ui.HaGridLayout.LayoutParams(1).apply { exactWidthCss = 400.25f }
        android.widget.FrameLayout(activity).addView(cell)
        cell.layoutParams = params
        cell.addView(chart)
        cell.layout(0, 0, 1050, 500)
        chart.layout(29, 0, 1021, 500)
        assertEquals((400.25f * ctx.dp - 58) / (60f / 23), chart.boxWidthCss(), 0.001f)
    }

    /** What was being made for a card that left the screen is dropped with it; back on screen it's asked for again. */
    @Test
    fun fingersOnAnEnergyChartLeaveAllAroundItAsItIs() {
        growth = growth.mapValues { (_, v) -> List(10) { v[it % 2] + it } }
        for (type in listOf("energy-usage-graph", "energy-solar-graph")) pinched(type)
        sources = JSONArray().put(JSONObject().put("type", "grid").put("stat_energy_from", "sensor.in").put("stat_rate", "sensor.grid_power")).put(JSONObject().put("type", "solar").put("stat_energy_from", "sensor.sun").put("stat_rate", "sensor.sun_power"))
        growth = growth + mapOf("sensor.grid_power" to List(100) { 0.4 + it % 7 / 10.0 }, "sensor.sun_power" to List(100) { 1.0 + it % 5 / 10.0 })
        put("sensor.grid_power", "Grid power", "400", "W")
        put("sensor.sun_power", "Sun power", "1.2", "kW")
        pinched("power-sources-graph")
    }

    private fun pinched(type: String) {
        val card = show(card(type))
        val host = all(card).filterIsInstance<dev.glassworks.engine.vitro.cards.ZoomableChart>().single()
        ChartPinches(card, host, type) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20)); idle() }.check()
    }

    @Test
    fun aPowerChartTakenAwayWhileItsMadeDrawsOnceItsBack() {
        sources = JSONArray().put(JSONObject().put("type", "grid").put("stat_energy_from", "sensor.in").put("stat_rate", "sensor.grid_power"))
        growth = growth + mapOf("sensor.grid_power" to listOf(0.4, 0.5))
        put("sensor.grid_power", "Grid power", "400", "W")
        val busy = busy()
        val c = card("power-sources-graph")
        val box = android.widget.FrameLayout(activity)
        activity.setContentView(box)
        fun add() = box.addView(c, ViewGroup.LayoutParams(ctx.px(480f), ViewGroup.LayoutParams.WRAP_CONTENT))
        add()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull("still being made", chart(c).builtScene)
        box.removeView(c)
        shadowOf(Looper.getMainLooper()).idle()
        busy.countDown()
        idle()
        assertNull("nothing is drawn on a card that's gone", chart(c).builtScene)
        add()
        idle()
        assertTrue("it's there again: ${texts(c)}", chart(c).builtScene != null && "400 W" in texts(c))
    }

    @Test
    fun thePowerChartSaysNothingOfAComparison() {
        sources = JSONArray().put(JSONObject().put("type", "grid").put("stat_energy_from", "sensor.in").put("stat_rate", "sensor.grid_power"))
        growth = growth + mapOf("sensor.grid_power" to listOf(0.4, 0.5))
        put("sensor.grid_power", "Grid power", "400", "W")
        ctx.session.energyCollection("energy_lovelace").setCompare(CompareMode.PREVIOUS)
        val c = show(card("power-sources-graph"))
        tap(c, 200f, 60f)
        // The time alone, without the day a chart with two of them says.
        assertTrue("${tip()}", tip().orEmpty().lines().first().matches(Regex("\\d+:\\d\\d [AP]M")))
    }

    /** In a 150 px card a total's chip runs into the header's padding, whole. */
    @Test
    fun aChipThatRunsIntoThePaddingIsWhole() {
        growth = growth + ("sensor.in" to listOf(1234.5, 6789.25))
        val c = show(card("energy-usage-graph", ",title:'Energy usage'"), 150f)
        val chip = all(c).filterIsInstance<TextView>().first { "kWh" in it.text && (it.parent as? View)?.javaClass?.simpleName == "Chips" }
        val at = android.graphics.Rect(0, 0, chip.width, chip.height).also { (c as ViewGroup).offsetDescendantRectToMyCoords(chip, it) }
        assertTrue("it's past the content: $at of ${c.width}", at.right > c.width - ctx.px(16f))
        val b = Bitmap.createBitmap(c.width, c.height, Bitmap.Config.ARGB_8888).also { c.draw(Canvas(it)) }
        val y = at.centerY()
        fun at(x: Int) = b.getPixel(x.coerceIn(0, b.width - 1), y)
        // Its border's 1 px (2 at most) against the padding just past it.
        assertTrue("its end border is drawn", (1..2).any { at(at.right - it) != at(at.right - 6) })
    }

    /** 64.4 + 12 + 39.2 px at a density of 1.5: the chart starts 116 px under the chips' top, not 64 + 12 + 39. */
    @Test
    fun theChipsHeightsAreAddedUpBeforeTheyreRounded() {
        val chips = Chips(ctx)
        for (words in listOf("8.45 kWh", "$0.67")) chips.addView(energyChip(ctx, words, words))
        chips.measure(View.MeasureSpec.makeMeasureSpec(ctx.px(52f), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        chips.layout(0, 0, chips.measuredWidth, chips.measuredHeight)
        val of = (0 until chips.childCount).map { chips.getChildAt(it) as TextView }
        assertEquals("two lines over one", listOf(2, 1), of.map { it.lineCount })
        val line = 1f
        var end = 0f
        for ((i, v) in of.withIndex()) {
            assertEquals("chip $i", Math.round(end), v.top)
            end += v.lineCount * 16.8f * ctx.dp + 8 * ctx.dp + 2 * line
            assertEquals("chip $i", Math.round(end), v.bottom)
            if (i < of.size - 1) end += 8 * ctx.dp
        }
        assertEquals(Math.round(end), chips.height)
        assertEquals("the emulator's own page", 116, chips.height)
    }

    // ------------------------------------------------------------------ zoomed (#3830)

    private fun host(v: View) = all(v).filterIsInstance<ZoomableChart>().single()
    private fun top(v: View) = chart(v).builtScene!!.texts.mapNotNull { it.text.toDoubleOrNull() }.max()

    @Test
    fun twoTapsZoomAnEnergyChartAndTheNextTwoShowAllOfIt() {
        for (type in listOf("energy-usage-graph", "energy-solar-graph", "energy-gas-graph", "energy-water-graph", "energy-devices-detail-graph")) {
            val c = show(card(type, ",collection_key:'energy_${type.replace('-', '_')}'"))
            val bottom = chart(c).builtScene!!.plot!!.bottom
            tap(c, 200f, 60f)
            tap(c, 200f, 60f, after = 50)
            assertTrue(type, host(c).zoom.isZoomed)
            assertNull("$type: no box over it", tip())
            assertTrue("$type: the slider", all(c).any { it is ChartZoomSlider && it.isShown })
            assertEquals("$type: the plot gives it its room", 36f, bottom - chart(c).builtScene!!.plot!!.bottom, 0.01f)
            tap(c, 200f, 60f)
            tap(c, 200f, 60f, after = 50)
            assertEquals(type, ChartZoom.WHOLE, host(c).zoom)
            assertEquals(type, bottom, chart(c).builtScene!!.plot!!.bottom, 0.01f)
        }
    }

    /** The devices as bars have their amounts across, and as a donut no axis: neither zooms. */
    @Test
    fun theDevicesChartDoesntZoom() {
        withDevices()
        val c = show(card("energy-devices-graph"))
        assertEquals(0, all(c).count { it is ZoomableChart })
    }

    @Test
    fun whatShowsSetsTheAxisAndTheBoxAndNewDataKeepsTheZoom() {
        growth = growth + ("sensor.in" to listOf(20.0, 1.0))
        val c = show(card("energy-usage-graph"))
        assertTrue("${top(c)}", top(c) >= 20)
        // A quarter of the day, from a quarter to seven: the hour with 20 kWh is past the start.
        host(c).show(28.0, 53.0)
        idle()
        assertTrue("3.5 kWh at most: ${top(c)}", top(c) < 5)
        assertEquals("still from zero", 0.0, chart(c).builtScene!!.texts.mapNotNull { it.text.toDoubleOrNull() }.filter { it >= 0 }.min(), 0.0)
        assertTrue(at(c, 1)!!.startsWith("7:00 AM"))
        assertNull("the hour before isn't there", at(c, 0))
        ChartTips.close()
        growth = growth + ("sensor.in" to listOf(20.0, 9.0))
        ctx.session.energyCollection("energy_lovelace").refresh()
        idle()
        assertEquals(ChartZoom(28.0, 53.0), host(c).zoom)
        assertTrue("${top(c)}", top(c) > 9)
    }

    /** `AXIS_STATISTICS` comes before `dataZoom` filters: a bar's place is by all the bars, also with one of them showing. */
    @Test
    fun aBarsPlaceIsByAllOfThemAndAZoomedEndHasNoRoom() {
        val hour = 3_600_000L
        val bars = EnergySeries("a", "A", "s", EnergyColor("--energy-solar-color"), false, (0..23).map { EnergyPoint(six + it * hour + hour / 2, 1.0 + it) })
        val chart = EnergyChart(listOf(bars), EnergyAxis(six, six + 24 * hour, null), "kWh")
        val whole = chart.Layout(480f, 240f)
        val perHour = { l: EnergyChart.Layout -> l.x(six + 11 * hour) - l.x(six + 10 * hour) }
        assertEquals("half a bar's room at the start", perHour(whole) / 2, whole.x(six) - whole.grid.left, 0.01f)
        // Five past ten to a quarter past eleven: the bar of ten to eleven, 11 kWh.
        val one = chart.at(ChartZoom(42.0, 47.0)).Layout(480f, 240f)
        assertEquals(1, one.chart.stacked.single().points.size)
        assertEquals("no room at a zoomed end", one.grid.left, one.x(six + Math.round(24 * hour * 0.42)), 0.01f)
        assertEquals("as wide as an hour allows", chart.columns(perHour(one)).first, one.bars.first, 0.01f)
        val end = chart.at(ChartZoom(50.0, 100.0)).Layout(480f, 240f)
        assertEquals(end.grid.left, end.x(six + 12 * hour), 0.01f)
        assertEquals("an end that isn't zoomed keeps it", perHour(end) / 2, end.grid.right - end.x(six + 24 * hour), 0.01f)
        assertTrue("only what shows sets the axis", one.y(11.0) > one.grid.top - 1 && whole.y(24.0) > whole.grid.top - 1 && one.y(24.0) < one.grid.top)
    }

    /**
     * Up to Android 11 a path of nothing but `addRect` boxes is drawn as a Region of whole px, without its outline, and each box
     * added costs more than the last. A series of bars with no rounded corner is one path of many boxes.
     */
    @Test
    @Config(sdk = [29])
    fun barsWithoutCornersAreDrawnAsTheirOwnShape() {
        val hour = 3_600_000L
        val bars = EnergySeries("a", "A", "s", EnergyColor("--energy-solar-color"), false, (0..23).map { EnergyPoint(six + it * hour + hour / 2, 1.0 + it) })
        val scene = EnergyChart(listOf(bars), EnergyAxis(six, six + 24 * hour, null), "kWh").Layout(480f, 240f).scene(EnergyInk(chartTestContext(six + 24 * hour)))
        val path = scene.fills.single().path
        assertFalse(path.isEmpty)
        val simple = android.graphics.Path::class.java.getField("isSimplePath").getBoolean(path)
        val region = android.graphics.Path::class.java.getField("rects").get(path)
        assertFalse("a Region of whole px", simple && region != null)
        assertNull(region)
    }

    /** `boundaryFilter`: a chart of lines keeps the next point past each end, so they reach both sides. */
    @Test
    fun aZoomedPowerLineReachesBothSides() {
        val hour = 3_600_000L
        val line = EnergySeries("a", "A", "positive", EnergyColor("--energy-solar-color"), false, (0..24).map { EnergyPoint(six + it * hour, 1.0 + it) }, EnergySeries.Line.POWER)
        val l = EnergyChart(listOf(line), EnergyAxis(six, six + 24 * hour, null), "kW").at(ChartZoom(42.0, 60.0)).Layout(480f, 240f)
        // From ten past ten to twenty past two: the full hours from 11 to 14, and 10 and 15.
        assertEquals((10..15).map { six + it * hour }, l.times)
        assertEquals("a pointer only in the plot", listOf(false, true, true, true, true, false), l.times.map { l.pointer(it, ctx).strokes.isNotEmpty() })
    }

    @Test
    fun powerAxesAndAnOpenTooltipTakeTheLastColorAnswer() {
        sources = JSONArray().put(JSONObject().put("type", "grid").put("stat_energy_from", "sensor.in").put("stat_rate", "sensor.grid_power"))
        growth = growth + mapOf("sensor.grid_power" to listOf(0.4, 0.5))
        put("sensor.grid_power", "Grid power", "400", "W")
        val live = LiveColors(null, emptyMap(), ctx.theme)
        ctx.scope.colors = live
        val card = show(card("power-sources-graph"))
        val chart = chart(card)
        chart.performClick()
        val words = checkNotNull(tip())
        fun fill(): Int {
            val box = all(checkNotNull(ChartTips.placed).first).filterIsInstance<ChartTips.Box>().single()
            return (box.background as android.graphics.drawable.GradientDrawable).color!!.defaultColor
        }
        val before = fill()
        val busy = busy()
        try {
            live.answer(card, mapOf("primary-text-color" to "red"))
            live.answer(card, mapOf("primary-text-color" to "black", "divider-color" to "blue",
                "info-color" to "cyan", "card-background-color" to "white"))
            assertEquals(words, tip())
            assertEquals(Color.WHITE, fill())
            assertEquals(Color.CYAN, chart.over!!.strokes.first().color)
        } finally {
            busy.countDown()
        }
        idle()
        assertEquals(Color.BLACK, chart.builtScene!!.texts.first().color)
        assertEquals(Color.BLUE, chart.builtScene!!.strokes.first().color)
        live.answer(card, emptyMap())
        idle()
        assertEquals(before, fill())
        assertEquals(ctx.theme.primaryTextColor, chart.builtScene!!.texts.first().color)
    }

    /** Its data is there before its place is: the first frame has the chart, whatever the graph thread is at. */
    @Test
    fun aPowerCardThatOpensFilledIsNeverEmpty() {
        sources = JSONArray().put(JSONObject().put("type", "grid").put("stat_energy_from", "sensor.in").put("stat_rate", "sensor.grid_power"))
        growth = growth + mapOf("sensor.grid_power" to listOf(0.4, 0.5))
        put("sensor.grid_power", "Grid power", "400", "W")
        val c = card("power-sources-graph")
        var lays = false
        // In the window, without a size yet.
        val box = object : ViewGroup(activity) {
            override fun onMeasure(w: Int, h: Int) {
                if (lays) getChildAt(0).measure(MeasureSpec.makeMeasureSpec(ctx.px(480f), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                setMeasuredDimension(ctx.px(480f), ctx.px(500f))
            }
            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                if (lays) getChildAt(0).let { it.layout(0, 0, it.measuredWidth, it.measuredHeight) }
            }
        }.apply { addView(c) }
        activity.setContentView(box)
        idle()
        assertNull("nowhere to draw yet", chart(c).builtScene)
        val busy = busy()
        lays = true
        box.requestLayout()
        box.measure(View.MeasureSpec.makeMeasureSpec(ctx.px(480f), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(ctx.px(500f), View.MeasureSpec.EXACTLY))
        box.layout(0, 0, box.measuredWidth, box.measuredHeight)
        val first = chart(c).builtScene
        busy.countDown()
        assertTrue("drawn with its first layout", first != null && first.strokes.isNotEmpty())
    }

    /** Seen on an S1: for 0.3 s the legend stood under an empty chart, its "no data" words already gone. */
    @Test
    fun aPowerCardChangesOnceItsFirstLinesAreThere() {
        sources = JSONArray().put(JSONObject().put("type", "grid").put("stat_energy_from", "sensor.in").put("stat_rate", "sensor.grid_power"))
        put("sensor.grid_power", "Grid power", "400", "W")
        val c = show(card("power-sources-graph", ",collection_key:'energy_empty'"))
        // Another card, laid out before its data comes.
        growth = growth + mapOf("sensor.grid_power" to listOf(0.4, 0.5))
        val words = HaText.ui("ui.panel.lovelace.cards.energy.no_data")
        val next = card("power-sources-graph", ",collection_key:'energy_filled'")
        (c.parent as ViewGroup).addView(next, LinearLayout.LayoutParams(ctx.px(480f), LinearLayout.LayoutParams.WRAP_CONTENT))
        val busy = busy()
        shadowOf(Looper.getMainLooper()).idle()
        // The words are broken into lines on the card.
        fun said() = texts(next).map { it.replace('\n', ' ') }
        assertTrue("${said()}", words in said())
        assertTrue("no legend yet: ${said()}", "400 W" !in said())
        busy.countDown()
        idle()
        assertTrue("${said()}", words !in said() && "400 W" in said() && chart(next).builtScene!!.strokes.isNotEmpty())
    }

    /** `ha-chart-base` stays as the period changes, and its new options say nothing of a window: ECharts keeps the percentages. */
    @Test
    fun anotherPeriodKeepsTheZoom() {
        val c = show(card("energy-usage-graph"))
        host(c).show(25.0, 50.0)
        idle()
        val from = chart(c).builtScene!!.from
        val day = 86_400_000L
        val collection = ctx.session.energyCollection("energy_lovelace")
        collection.setPeriod(six - 6 * 3_600_000L - day, six - 6 * 3_600_000L - 1)
        collection.refresh()
        idle()
        assertEquals(ChartZoom(25.0, 50.0), host(c).zoom)
        assertEquals("the same hours, a day before", from - day, chart(c).builtScene!!.from, 3_600_000.0)
    }

    /** A step of the power chart's zoom doesn't wait for its lines, and shows the last one asked for once they come. */
    @Test
    fun thePowerChartsStepsAreDrawnAside() {
        sources = JSONArray().put(JSONObject().put("type", "grid").put("stat_energy_from", "sensor.in").put("stat_rate", "sensor.grid_power"))
        growth = growth + mapOf("sensor.grid_power" to listOf(0.4, 0.5))
        put("sensor.grid_power", "Grid power", "400", "W")
        val c = show(card("power-sources-graph"))
        val before = chart(c).builtScene
        val busy = busy()
        for (to in listOf(60.0, 50.0, 40.0)) {
            host(c).show(20.0, to)
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(40))
        }
        assertSame("what was drawn stays", before, chart(c).builtScene)
        busy.countDown()
        idle()
        val day = before!!.span
        assertEquals("a fifth of the day", 0.2, chart(c).builtScene!!.span / day, 0.01)
    }

    /** The graph thread at a stop: [reached] once it has done all it was given before, going on with [free]. */
    private inner class Stop {
        private val here = java.util.concurrent.CountDownLatch(1)
        private val on = java.util.concurrent.CountDownLatch(1).also { held += it }
        init { GraphWork.run(ctx.main, { here.countDown(); on.await() }) {} }
        fun reached() = assertTrue("the graph thread came", here.await(20, java.util.concurrent.TimeUnit.SECONDS))
        fun free() = on.countDown()
    }

    /** What has come from the graph thread is taken in, and a step of a zoom gets its frame. */
    private fun frame() = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(40))

    private fun powerCard(): CardSurface {
        sources = JSONArray().put(JSONObject().put("type", "grid").put("stat_energy_from", "sensor.in").put("stat_rate", "sensor.grid_power"))
        growth = growth + mapOf("sensor.grid_power" to List(48) { 0.4 + it / 100.0 })
        put("sensor.grid_power", "Grid power", "400", "W")
        return show(card("power-sources-graph"))
    }

    /** A step of the old day's zoom that's drawn as the new day comes is too late: the old day isn't seen again. */
    @Test
    fun aLateStepOfThePeriodBeforeIsntShown() {
        val c = powerCard()
        val today = chart(c).builtScene!!.from
        var stop = Stop()
        /** The graph thread does what it has, and the main thread what comes of it. */
        fun step() { val next = Stop(); stop.free(); next.reached(); stop = next; frame() }
        val collection = ctx.session.energyCollection("energy_lovelace")
        val day = 86_400_000L
        collection.setPeriod(six - 6 * 3_600_000L - day, six - 6 * 3_600_000L - 1)
        collection.refresh()
        frame()
        // Its sums, then its series. Its lines are next, and a finger zooms the day that still shows.
        step()
        step()
        assertEquals("still today", today, chart(c).builtScene!!.from, 0.0)
        host(c).show(20.0, 60.0)
        frame()
        step()
        assertTrue("the day before from now on", chart(c).builtScene!!.from < today - day / 2)
        stop.free()
        idle()
        assertTrue(chart(c).builtScene!!.from < today - day / 2)
    }

    /** While a step waits for its lines, the box is by what shows. */
    @Test
    fun theBoxIsByTheStepThatShows() {
        val c = powerCard()
        fun said(x: Float): String { tapOnly(c, x); return tip().orEmpty().lines().first() }
        val whole = said(200f)
        host(c).show(20.0, 60.0)
        idle()
        val part = said(200f)
        assertTrue("$whole, $part", whole != part && part.isNotEmpty())
        host(c).show(0.0, 100.0)
        idle()
        assertEquals(whole, said(200f))
        val first = Stop()
        first.reached()
        host(c).show(20.0, 60.0)
        frame()
        val second = Stop()
        host(c).show(20.0, 40.0)
        frame()
        first.free()
        second.reached()
        frame()
        val shows = chart(c).builtScene!!
        assertEquals("two fifths of the day show, the last step is still to come", 0.4, shows.span / 86_400_000.0, 0.02)
        assertEquals(part, said(200f))
        second.free()
        idle()
    }

    /** [tap] that doesn't wait for the graph thread. */
    private fun tapOnly(card: View, x: Float) {
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(400))
        val at = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(at, at, action, x * ctx.dp, 60f * ctx.dp, 0).let { chart(card).dispatchTouchEvent(it); it.recycle() }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun aPowerChartsAreaHasItsLinesNamedColor() {
        // docs/vitro-differences.md: Home Assistant can't make the area's color from a name (`hex2rgb`), and draws it with none.
        sources = JSONArray().put(JSONObject().put("type", "solar").put("stat_energy_from", "sensor.sun").put("stat_rate", "sensor.sun_power"))
        growth = growth + mapOf("sensor.sun_power" to listOf(1.0, 1.2))
        put("sensor.sun_power", "Sun power", "1.2", "kW")
        val named = ThemeCatalog(themes = mapOf("T" to ThemeCatalog.ThemeDefinition(base = mapOf("energy-solar-color" to "red"))))
        val c = show(EnergyGraphCardView(ctx.withTheme(ThemeResolver.resolve(named, true, "T")), LovelaceParser.parseCard(JSONObject("{type:'power-sources-graph'}")), EnergyGraphCardView.Kind.POWER))
        val v = chart(c)
        val drawn = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }
        val seen = IntArray(v.width * v.height).also { drawn.getPixels(it, 0, v.width, 0, 0, v.width, v.height) }
        // See-through, from 0x86 to 0x2D, where the line is opaque.
        val area = seen.count { Color.alpha(it) in 0x28..0x8C && Color.red(it) > 0xF0 && Color.green(it) < 8 && Color.blue(it) < 8 }
        assertTrue("$area px of red area", area > 200)
    }

    // ------------------------------------------------------------------ what they ask and say

    @Test
    fun aLateForecastCannotRestoreThePreviousMeter() {
        sources = JSONArray("""[{"type":"solar","stat_energy_from":"sensor.sun","config_entry_solar_forecast":["entry"]}]""")
        holdForecast = true
        val c = show(card("energy-solar-graph", ",title:'Solar'"))
        val next = JSONObject("""{"energy_sources":[{"type":"solar","stat_energy_from":"sensor.garden"}]}""")
        put("sensor.garden", "Garden")
        growth = mapOf("sensor.garden" to listOf(4.0))
        ctx.session.energyCollection("energy_lovelace").applyPrefs(dev.glassworks.engine.vitro.energy.EnergyPrefs.parse(next))
        idle()
        assertTrue("replacement meter: ${texts(c)}", "4 kWh" in texts(c))
        releaseForecast!!()
        idle()
        assertTrue("late reply: ${texts(c)}", "4 kWh" in texts(c))
    }

    private fun styled(type: String, extra: String = "", host: String = ""): View {
        val css = "$host ha-card { --primary-text-color: red; --secondary-text-color: magenta; }"
        val config = LovelaceParser.parseCard(JSONObject("{type:'$type',card_mod:{style:'$css'}$extra}"))
        val view = VitroView(activity, ctx.store, Color.BLACK).apply { useTestSession(ctx.session) }
        return show(view.buildCard(config, ctx, false))
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w960dp-h900dp-160dpi")
    fun solarForecastsAt160dpi() = solarForecasts()

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w960dp-h900dp-213dpi")
    fun solarForecastsAt213dpi() = solarForecasts()

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w960dp-h900dp-240dpi")
    fun solarForecastsAt240dpi() = solarForecasts()

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w960dp-h900dp-320dpi")
    fun solarForecastsAt320dpi() = solarForecasts()

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) @Config(qualifiers = "w960dp-h900dp-420dpi")
    fun solarForecastsAt420dpi() = solarForecasts()

    private fun solarForecasts() {
        sources = JSONArray("""[
            {"type":"solar","stat_energy_from":"sensor.sun","config_entry_solar_forecast":["roof"]},
            {"type":"solar","stat_energy_from":"sensor.in","config_entry_solar_forecast":["garden"]}
        ]""")
        fun hours(times: IntProgression, wh: Int) = JSONObject().put("wh_hours", JSONObject().apply {
            for (hour in times) put("2026-11-12T${hour}:00:00+00:00", wh)
        })
        forecast = JSONObject().put("roof", hours(12..22, 1000)).put("garden", hours(14..20 step 2, 2000))
        fun spans(tag: String): List<android.graphics.RectF> {
            val view = show(card("energy-solar-graph"))
            previewShot(view, tag)
            return chart(view).builtScene!!.strokes.filter { it.dash != null }.map {
                android.graphics.RectF().apply { it.path.computeBounds(this, true) }
            }
        }
        val old = spans("solar-before")
        assertEquals(2, old.size)
        assertTrue(old.first().width() > old.last().width())
        version = "2027.1.0b1"
        sources = JSONArray(sources.toString()).apply {
            for (i in 0 until length()) getJSONObject(i).put("resource", "electricity").put("type", "production")
        }
        val aligned = spans("solar-after")
        assertEquals(2, aligned.size)
        assertEquals(aligned.first().left, aligned.last().left, 0.01f)
        assertEquals(aligned.first().right, aligned.last().right, 0.01f)
        assertTrue("the sparse series drops between samples", aligned.last().height() > 0f)
    }

    private fun roof() {
        sources = JSONArray().put(JSONObject().put("type", "solar").put("stat_energy_from", "sensor.sun").put("config_entry_solar_forecast", JSONArray().put("entry")))
        forecast = JSONObject().put("entry", JSONObject().put("wh_hours", JSONObject().put("2026-11-12T13:00:00+00:00", 2500)))
    }

    @Test fun theForecastReadsTheHostEvenWithAStaticCardStyle() {
        roof()
        ctx.cardVars = mapOf("primary-text-color" to "cyan")
        val scene = chart(styled("energy-solar-graph")).builtScene!!
        assertEquals(Color.RED, scene.texts.first().color)
        assertEquals(Color.CYAN, scene.strokes.single { it.dash != null }.color)
    }

    @Test fun theForecastKeepsTheCardsOwnHostRuleAboveTheStack() {
        roof()
        ctx.cardVars = mapOf("primary-text-color" to "cyan")
        val card = styled("energy-solar-graph", host = ":host { --primary-text-color: lime; }")
        assertEquals(Color.GREEN, chart(card).builtScene!!.strokes.single { it.dash != null }.color)
    }

    @Test fun theForecastAndBothDotsFollowTheStackWithTheTipOpen() {
        roof()
        val live = LiveColors(null, emptyMap(), ctx.theme)
        ctx.scope.colors = live
        val card = styled("energy-solar-graph")
        val chart = chart(card)
        assertTrue("forecast", "Forecast Roof" in at(card, 1).orEmpty())
        fun colors() = listOf(chart.builtScene!!.strokes.single { it.dash != null }.color,
            chart.over!!.fills.last().color, ChartTips.showing!!.parts.first().rows.single { it.name == "Forecast Roof" }.color)
        live.answer(card, mapOf("primary-text-color" to "lime"))
        assertEquals(List(3) { Color.GREEN }, colors())
        assertEquals(Color.RED, chart.builtScene!!.texts.first().color)
        live.answer(card, emptyMap())
        assertEquals(List(3) { ctx.theme.primaryTextColor }, colors())
    }

    @Test fun theDonutTotalReadsTheStackWhileNamesReadTheSurface() {
        withDevices()
        val live = LiveColors(null, emptyMap(), ctx.theme)
        ctx.scope.colors = live
        val card = styled("energy-devices-graph", ",modes:['pie']")
        fun colors() = chart(card).builtScene!!.texts.let { words ->
            listOf(words.first { !it.bold }.color, words.first { it.bold }.color)
        }
        live.answer(card, mapOf("secondary-text-color" to "cyan"))
        assertEquals(listOf(Color.RED, Color.CYAN), colors())
        live.answer(card, emptyMap())
        assertEquals(listOf(Color.RED, ctx.theme.secondaryTextColor), colors())
    }

    @Test fun anEnergyTotalRepaintsItsLettersAndOutline() {
        val live = LiveColors(null, emptyMap(), ctx.theme)
        ctx.scope.colors = live
        val card = show(card("energy-usage-graph", ",title:'Energy usage'"))
        val total = all(card).filterIsInstance<TextView>().first { it.parent is Chips }
        fun colors(): Pair<Int, Int> {
            val image = Bitmap.createBitmap(total.width, total.height, Bitmap.Config.ARGB_8888)
            total.draw(Canvas(image))
            return total.currentTextColor to image.getPixel(0, image.height / 2)
        }
        val base = colors()
        live.answer(card, mapOf("primary-text-color" to "lime", "divider-color" to "blue"))
        assertEquals(Color.GREEN to Color.BLUE, colors())
        live.answer(card, emptyMap())
        assertEquals(base, colors())
    }

    @Test
    fun onlyAChartWithAForecastAsksForIt() {
        show(card("energy-solar-graph"))
        assertEquals(0, calls.count { it.getString("type") == "energy/solar_forecast" })
        sources = JSONArray().put(JSONObject().put("type", "solar").put("stat_energy_from", "sensor.sun").put("config_entry_solar_forecast", JSONArray().put("entry")))
        forecast = JSONObject().put("entry", JSONObject().put("wh_hours", JSONObject().put("2026-11-12T13:00:00+00:00", 2500)))
        val c = show(card("energy-solar-graph", ",collection_key:'energy_other'"))
        assertEquals(1, calls.count { it.getString("type") == "energy/solar_forecast" })
        assertTrue("${at(c, 1)}", "Forecast Roof: 2.5 kWh" in at(c, 1).orEmpty())
    }

    @Test
    fun comparisonWithoutTheMeterShowsTheNoDataMessage() {
        sources = JSONArray().put(sources!!.getJSONObject(0))
        val collection = ctx.session.energyCollection("energy_lovelace")
        assertTrue(texts(show(card("energy-gas-graph"))).isEmpty())
        collection.setCompare(CompareMode.PREVIOUS)
        collection.refresh()
        idle()
        for (type in listOf("energy-gas-graph", "energy-water-graph", "energy-solar-graph")) {
            val words = texts(show(card(type))).joinToString(" ").replace('\n', ' ')
            assertTrue("$type $words", "There is no data to show" in words)
        }
    }

    @Test
    fun aChartWithNothingToDrawSaysHomeAssistantsWords() {
        growth = emptyMap()
        val words = "There is no data to show. It can take up to 2 hours for new data to arrive after you configure your energy dashboard."
        val c = show(card("energy-usage-graph"))
        fun lines(v: View) = texts(v).map { it.replace('\n', ' ') }
        assertEquals(listOf(words), lines(c))
        assertTrue("one request for a period of nothing", calls.count { it.getString("type") == "recorder/statistics_during_period" } == 1)
        // Read from the start of their room once they wrap, on 22.4 px lines, as wide as the card less a fifth on each side.
        val said = all(c).filterIsInstance<TextView>().single { it.isShown && it.contentDescription?.toString() == words }
        assertEquals(0.6f * (480f - 2) - 32, said.width / ctx.dp, 1f)
        assertEquals(0f, said.layout.getLineLeft(0), 0.5f)
        assertEquals(22.4f, (said.layout.getLineTop(1) - said.layout.getLineTop(0)) / ctx.dp, 0.7f)
        sources = null
        assertEquals("no energy set up", listOf(words), lines(show(card("energy-usage-graph", ",collection_key:'energy_other'"))))
    }

    /** `position: absolute`: at 150 px HA's words are as wide as their longest one, and the card as tall as without them. */
    @Test
    fun theWordsOfAnEmptyChartNeitherBreakNorMakeANarrowCardTaller() {
        val readings = growth
        growth = emptyMap()
        val empty = show(card("energy-usage-graph"), 150f)
        val said = all(empty).filterIsInstance<TextView>().single { it.isShown && it.contentDescription?.startsWith("There is no data") == true }
        assertTrue(said.text.toString(), "dashboard." in said.text.split('\n') && "configure" in said.text.split('\n', ' '))
        assertTrue("${said.height} px of words in ${empty.height}", empty.height < said.height)
        assertTrue(empty.contentSpills)
        assertFalse(show(empty).contentSpills)
        assertTrue(show(empty, 150f).contentSpills)
        growth = readings
        ctx.session.energyCollection("energy_lovelace").refresh()
        idle()
        assertFalse(empty.contentSpills)
    }

    /** `.card-header`'s flex row at 150 px, as GeckoView lays it out: the total on two lines beside a title on two. */
    @Test
    fun aNarrowHeaderWrapsItsTitleAndItsTotals() {
        val c = show(card("energy-usage-graph", ",title:'Energy usage'"), 150f)
        val title = all(c).filterIsInstance<TextView>().single { it.isShown && it.text.toString().replace('\n', ' ') == "Energy usage" }
        val chip = all(c).filterIsInstance<TextView>().first { it.isShown && "kWh" in it.text && it.tag != null }
        assertEquals(listOf(2, 2), listOf(title.lineCount, chip.lineCount))
        fun x(v: View): Int { var at = 0; var w = v; while (w !== c) { at += w.left; w = w.parent as View }; return at }
        val ends = x(title) + title.layout.getLineMax(0)
        assertTrue("the total starts at ${x(chip)} px and the title ends at $ends", x(chip) + 1 >= ends)
    }

    @Test
    fun theTotalsAreInTheHomesCurrency() {
        sources = JSONArray().put(JSONObject().put("type", "grid").put("stat_energy_from", "sensor.in").put("stat_cost", "sensor.cost"))
        growth = mapOf("sensor.in" to listOf(2.0, 1.0), "sensor.cost" to listOf(0.5, 0.31))
        val said = texts(show(card("energy-usage-graph", ",title:'Usage'")))
        assertTrue("$said", said.any { "$0.81" in it } && said.any { "3 kWh" in it })
        currency = ""
        val none = texts(show(card("energy-usage-graph", ",title:'Usage'")))
        assertTrue("$none", none.none { "0.81" in it })
    }

    @Test
    fun powerGraphDrawsLivePointRightAfterServerMidnightInAnotherLocalZone() {
        val prevTz = java.util.TimeZone.getDefault()
        val previousLocale = HaLocale.current
        val previousServerZone = HaLocale.serverTimeZone
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
            HaLocale.deviceZoneChanged(null)
            HaLocale.applyConfig(JSONObject().put("time_zone", "Europe/Berlin"))
            HaLocale.set(FrontendLocale(timeZone = "server"), notify = false)
            // 00:01 in Berlin (23:01 UTC the prior evening): server day spans two UTC calendar dates.
            val afterServerMidnight = Instant.parse("2026-11-11T23:01:00Z").toEpochMilli()
            sources = JSONArray().put(JSONObject().put("type", "grid").put("stat_energy_from", "sensor.in").put("stat_rate", "sensor.grid_w"))
            growth = emptyMap()
            val store = EntityStore().apply {
                putLocal(EntityState("sensor.in", "1", mapOf("unit_of_measurement" to "kWh", "friendly_name" to "Grid in")))
                putLocal(EntityState("sensor.grid_w", "500", mapOf("unit_of_measurement" to "W", "friendly_name" to "Grid power")))
            }
            val serverCtx = VitroCardContext(
                context = activity, haBase = FakeHaServer.BASE, store = store,
                theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
                haConfig = { JSONObject().put("time_zone", "Europe/Berlin").put("location_name", "Home").put("currency", "EUR") },
                accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
                fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, callWs = ::answer,
                now = { afterServerMidnight }, pageUrl = { "${FakeHaServer.BASE}/energy/now?historyBack=1&backPath=/home" },
            )
            val c = EnergyGraphCardView(
                serverCtx,
                LovelaceParser.parseCard(JSONObject("{type:'power-sources-graph',collection_key:'energy_dashboard_now'}")),
                EnergyGraphCardView.Kind.POWER,
            )
            show(c)
            val words = "There is no data to show. It can take up to 2 hours for new data to arrive after you configure your energy dashboard."
            assertTrue("live point suppresses no-data message", texts(c).none { it.replace('\n', ' ') == words })
            val dayStart = Instant.parse("2026-11-11T23:00:00Z").toEpochMilli()
            assertEquals(dayStart, serverCtx.session.energyCollection("energy_dashboard_now").start)
            chart(c).performClick()
            val point = tip().orEmpty()
            assertTrue("the live point at server midnight: $point", "12:01 AM" in point && "0.5 kW" in point)
        } finally {
            java.util.TimeZone.setDefault(prevTz)
            HaLocale.reset()
            previousServerZone?.let { HaLocale.applyConfig(JSONObject().put("time_zone", it)) }
            HaLocale.set(previousLocale, notify = false)
        }
    }

    /**
     * HA 2026.11 lacks `energy_devices_detail_graph.other_devices` and `energy_usage_graph.total_cost`.
     * Without 2026.12 classpath English, both fall back to HA's own localized keys that 2026.11 ships.
     */
    @Test
    fun energyChartsOn2026_11KeepLocalizedOtherDevicesAndTotalCost() {
        val absent = setOf(
            "ui.panel.lovelace.cards.energy.energy_devices_detail_graph.other_devices",
            "ui.panel.lovelace.cards.energy.energy_usage_graph.total_cost",
        )
        val previousLocale = HaLocale.current
        try {
            version = "2026.11.3"
            for ((lang, otherWant, costPrefix) in listOf(
                Triple("en", "Other devices (3)", "Total costs"),
                Triple("de", "Andere Geräte (3)", "Gesamtkosten"),
            )) {
                val raw = JSONObject(javaClass.getResource("locale/strings-$lang.json")!!.readText())
                val map = HashMap<String, String>()
                for (k in raw.keys()) if (k !in absent) map[k] = raw.getString(k)
                HaLocale.set(FrontendLocale(language = lang), notify = false)
                HaText.useClasspathEnglish = false
                HaText.install(lang, map)

                // 13 devices -> top 10 listed + 3 grouped under the fallback "Other devices (3)".
                sources = JSONArray().put(JSONObject().put("type", "grid").put("stat_energy_from", "sensor.in").put("stat_cost", "sensor.cost"))
                val many = JSONArray()
                val readings = LinkedHashMap<String, List<Double>>().apply {
                    put("sensor.in", listOf(20.0, 10.0))
                    put("sensor.cost", listOf(0.5, 0.31))
                }
                for (i in 1..13) {
                    val id = "sensor.dev_$i"
                    many.put(JSONObject().put("stat_consumption", id))
                    readings[id] = listOf(1.4 - i * 0.05)
                }
                devices = many
                growth = readings
                ctx.session.energyCollection("energy_lovelace").refresh()
                idle()

                val detail = show(card("energy-devices-detail-graph"))
                val hour = if (lang == "de") "06:00 –" else "6:00 AM –"
                val w = chart(detail).width / ctx.dp
                val tooltip = generateSequence(0f) { it + 4f }.takeWhile { it < w }
                    .firstNotNullOfOrNull { x -> tap(detail, x, 60f); tip()?.takeIf { hour in it.lineSequence().first() } }
                    .orEmpty()
                assertTrue("$lang tooltip: $tooltip", otherWant in tooltip)
                EnergyTip.closeFrom(detail)

                val usage = show(card("energy-usage-graph", ",title:'Usage'"))
                val costChip = all(usage).filterIsInstance<TextView>().single { it.isShown && it.tag != null && "0" in it.text && "81" in it.text }
                val said = costChip.contentDescription?.toString().orEmpty()
                assertTrue("$lang cost chip: '$said'", said.startsWith("$costPrefix ") && "81" in said)
            }
        } finally {
            HaText.useClasspathEnglish = true
            HaText.reset()
            HaLocale.set(previousLocale, notify = false)
        }
    }
}
