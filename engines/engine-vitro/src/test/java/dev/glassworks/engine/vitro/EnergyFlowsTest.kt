/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ChartTips
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.EnergyGridBalanceCardView
import dev.glassworks.engine.vitro.cards.EnergySankeyCardView
import dev.glassworks.engine.vitro.cards.EnergySourcesTableCardView
import dev.glassworks.engine.vitro.cards.LiveColors
import dev.glassworks.engine.vitro.cards.SankeyLines
import dev.glassworks.engine.vitro.cards.ZrText
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.energy.CompareMode
import dev.glassworks.engine.vitro.energy.EnergyColor
import dev.glassworks.engine.vitro.energy.Sankey
import dev.glassworks.engine.vitro.energy.SankeyLayout
import dev.glassworks.engine.vitro.energy.SankeyLink
import dev.glassworks.engine.vitro.energy.SankeyNode
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.SectionConfig
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.SaverTaps
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildSection
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import dev.glassworks.engine.vitro.ui.HostViewport

/** HA's energy sources table, grid balance and flows as a person uses them: what they say, and what a tap on them does. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h900dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EnergyFlowsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val opened = ArrayList<String>()
    private val now = Instant.parse("2026-11-12T16:08:00Z").toEpochMilli()

    private fun source(type: String, vararg stats: Pair<String, String>) = JSONObject().put("type", type).apply { for ((k, v) in stats) put(k, v) }

    private var sources = JSONArray()
        .put(source("grid", "stat_energy_from" to "sensor.in", "stat_energy_to" to "sensor.out", "stat_cost" to "sensor.cost", "stat_rate" to "sensor.grid_power"))
        .put(source("solar", "stat_energy_from" to "sensor.sun", "stat_rate" to "sensor.sun_power"))
    private val devices = JSONArray().put(JSONObject().put("stat_consumption", "sensor.car").put("stat_rate", "sensor.car_power"))
    private var waterDevices = JSONArray()
    private var gasDevices = JSONArray()
    private var growth = mapOf("sensor.in" to 3.0, "sensor.out" to 0.5, "sensor.sun" to 3.05, "sensor.car" to 2.0, "sensor.cost" to 1.25)

    private fun answer(msg: JSONObject, done: (Boolean, Any?, JSONObject?) -> Unit) = when (msg.getString("type")) {
        "energy/get_prefs" -> done(true, JSONObject().put("energy_sources", sources).put("device_consumption", devices).put("device_consumption_water", waterDevices).put("device_consumption_gas", gasDevices), null)
        "energy/info" -> done(true, JSONObject().put("cost_sensors", JSONObject()).put("solar_forecast_domains", JSONArray()), null)
        "recorder/get_statistics_metadata" -> done(true, JSONArray(growth.keys.map { JSONObject().put("statistic_id", it).put("statistics_unit_of_measurement", if (it in WET) "L" else "kWh") }), null)
        "recorder/statistics_during_period" -> done(true, statistics(msg), null)
        else -> done(false, null, JSONObject().put("code", "unknown_command"))
    }

    /** Each statistic's whole growth in one hour; the day before it was half of it. */
    private fun statistics(msg: JSONObject) = JSONObject().apply {
        val before = Instant.parse(msg.getString("start_time")).toEpochMilli() < now - 86_400_000L
        val at = Instant.parse(if (before) "2026-11-11T12:00:00Z" else "2026-11-12T12:00:00Z").toEpochMilli()
        val ids = msg.getJSONArray("statistic_ids").let { a -> (0 until a.length()).map(a::getString) }
        for (id in ids) growth[id]?.let { put(id, JSONArray().put(JSONObject().put("start", at).put("end", at + 3_600_000L).put(msg.getJSONArray("types").getString(0), if (before) it / 2 else it))) }
    }

    private val ctx: VitroCardContext by lazy {
        VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = EntityStore(),
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            haConfig = { JSONObject().put("version", version).put("time_zone", "America/Chicago").put("location_name", "Home").put("currency", "USD").put("unit_system", JSONObject().put("length", if (metric) "km" else "mi").put("volume", "L")) },
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = { opened += it },
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, callWs = ::answer, now = { now },
        )
    }

    private var version = "2026.12.0"
    private var metric = false
    private val zone = java.util.TimeZone.getDefault()

    @Before
    fun chicago() {
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("America/Chicago"))
        HaLocale.deviceZoneChanged(null)
        mapOf("sensor.in" to "Grid in", "sensor.out" to "Grid out", "sensor.sun" to "Roof", "sensor.car" to "Car", "sensor.cost" to "Cost").forEach { (id, name) -> put(id, name) }
        power(grid = "-200", sun = "1500", car = "600")
    }

    @After
    fun home() {
        ChartTips.close()
        java.util.TimeZone.setDefault(zone)
        HaLocale.deviceZoneChanged(null)
    }

    private fun put(id: String, name: String, state: String = "1", unit: String = "kWh") =
        ctx.store.putLocal(EntityState(id, state, mapOf("friendly_name" to name, "unit_of_measurement" to unit)))

    private fun power(grid: String, sun: String, car: String) {
        put("sensor.grid_power", "Grid power", grid, "W")
        put("sensor.sun_power", "Roof power", sun, "W")
        put("sensor.car_power", "Car power", car, "W")
    }

    private fun card(type: String, options: String = ""): CardSurface {
        val config = LovelaceParser.parseCard(JSONObject("{type:'$type'$options}"))
        return when (type) {
            "energy-sources-table" -> EnergySourcesTableCardView(ctx, config)
            "energy-grid-balance" -> EnergyGridBalanceCardView(ctx, config)
            else -> EnergySankeyCardView(ctx, config, EnergySankeyCardView.Kind.valueOf(type.removeSuffix("-sankey").replace('-', '_').uppercase()))
        }
    }

    private fun idle() = repeat(4) { shadowOf(Looper.getMainLooper()).idle() }

    /** Past the 2 s the power flow leaves between two draws. */
    private fun later(ms: Long = 2_100) {
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))
        idle()
    }
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun plain(s: CharSequence) = s.toString().replace('\u00A0', ' ').replace('\u202F', ' ')
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }.map { plain(it.text) }
    private fun chart(v: View) = all(v).filterIsInstance<ChartView>().single()

    private fun <T : View> show(card: T, width: Int = 900): T {
        (card.parent as? ViewGroup)?.removeView(card)
        activity.setContentView(LinearLayout(activity).apply { addView(card, LinearLayout.LayoutParams(width, LinearLayout.LayoutParams.WRAP_CONTENT)) })
        idle()
        card.draw(Canvas(Bitmap.createBitmap(card.width.coerceAtLeast(1), card.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)))
        return card
    }

    private fun tip(): String? = ChartTips.showing?.words?.let(::plain)

    /** What a tap on each spot of a chart says, up to [last], and what it opens (in [opened]). */
    private fun tips(card: View, last: String? = null): Set<String> {
        val chart = chart(card)
        val said = LinkedHashSet<String>()
        var at = SystemClock.uptimeMillis()
        for (y in 4 until chart.height step 12) for (x in 4 until chart.width step 12) {
            at += 301 // Independent taps, past the double-tap interval.
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(at, at, action, x.toFloat(), y.toFloat(), 0).let { chart.dispatchTouchEvent(it); it.recycle() }
            idle()
            tip()?.let { said += it }
            if (last != null && tip() == last) return said
        }
        return said
    }

    // ------------------------------------------------------------------ the table

    @Test
    fun theTableUsesHaCardHeaderSpacingForTotals() {
        val table = show(card("energy-sources-table", ",title:'Totals'"))
        val title = all(table).filterIsInstance<TextView>().single { plain(it.text) == "Totals" }
        assertEquals(-0.012f, title.letterSpacing, 0.0001f)
    }

    @Test
    fun theTableSaysEachSourceAndWhatItCost() {
        val c = show(card("energy-sources-table"))
        assertEquals(
            listOf("Source", "Energy", "Cost", "Roof", "3.05 kWh", "Solar total", "3.05 kWh", "Grid in", "3 kWh", "$1.25", "Grid out", "-0.5 kWh", "-$0.00", "Grid total", "2.5 kWh", "$1.25"),
            texts(c),
        )
        val row = all(c).first { it.contentDescription?.let(::plain) == "Grid in, 3 kWh, $1.25" }
        row.performClick()
        assertEquals("a row opens its statistic's entity", listOf("sensor.in"), opened)
        assertFalse("a total has none", all(c).any { it.contentDescription?.startsWith("Grid total") == true })
    }

    @Test
    fun theTableHoldsOnlyItsTypesOrTheirTotals() {
        assertEquals(listOf("Source", "Energy", "Roof", "3.05 kWh", "Solar total", "3.05 kWh"), texts(show(card("energy-sources-table", ",types:['solar']"))))
        val totals = texts(show(card("energy-sources-table", ",show_only_totals:true")))
        assertFalse("no source of its own", "Roof" in totals || "Grid in" in totals)
        assertTrue("2.5 kWh" in totals)
    }

    @Test
    fun aComparedDayIsUnderEachNumber() {
        val c = card("energy-sources-table")
        ctx.session.energyCollection("energy_lovelace").setCompare(CompareMode.PREVIOUS)
        val said = texts(show(c))
        assertEquals("Previous energy", said[2])
        assertEquals(listOf("Roof", "3.05 kWh", "1.53 kWh"), said.dropWhile { it != "Roof" }.take(3))
    }

    @Test
    fun aBatteryMeasuredByDirectionIsCalledByItsMeter() {
        sources.put(source("battery", "stat_energy_from" to "", "stat_energy_to" to "", "stat_energy_to_home" to "sensor.wall", "stat_energy_from_solar" to "sensor.wall_in"))
        growth = growth + mapOf("sensor.wall" to 1.5, "sensor.wall_in" to 2.0)
        put("sensor.wall", "Wall battery")
        put("sensor.wall_in", "Wall charge")
        val said = texts(show(card("energy-sources-table")))
        assertTrue(said.toString(), "Wall battery discharged" in said && "Wall battery charged" in said)
    }

    @Test
    fun aTableWiderThanItsCardScrollsToTheSide() {
        fun scroll(width: Int) = all(show(card("energy-sources-table"), width)).filterIsInstance<HorizontalScrollView>().single()
        assertFalse("there's room for it", scroll(900).canScrollHorizontally(1))
        assertTrue("the costs are to the side", scroll(300).canScrollHorizontally(1))
    }

    /** A table of its header alone has no bullets: in a narrow card their cell gives way down to its side's 16 px, as on the emulator at 150 px. */
    @Test
    fun aTableWithoutBulletsGivesTheirRoomToTheNumbers() {
        fun nameAt(width: Int, options: String): Int {
            val c = show(card("energy-sources-table", options), width)
            var x = 0
            var v: View = all(c).filterIsInstance<TextView>().first { it.text.toString() == "Source" }.also { x += it.paddingLeft }
            while (v !== c) { x += v.left; v = v.parent as View }
            return Math.round(x / ctx.dp)
        }
        assertEquals("the card's border, 48 and 16 px, where there's room", 1 + 48 + 16, nameAt(900, ",types:[]"))
        assertEquals("its border, 16 and 16 px", 1 + 16 + 16, nameAt(225, ",types:[]"))
        assertEquals("a bullet keeps its 32", nameAt(900, ""), nameAt(225, ""))
    }

    /** The numbers' columns take their widest text's own width and 32 px, no more: each px too much cut the names' last letters. */
    @Test
    fun theNumbersColumnsAreAsWideAsTheirTexts() {
        for (language in listOf("en", "he")) {
            HaLocale.set(dev.glassworks.engine.vitro.data.FrontendLocale(language = language), notify = false)
            try {
                val c = show(card("energy-sources-table"))
                val rows = all(c).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }.groupBy { v -> generateSequence(v.parent) { it.parent }.first { p -> (p as? ViewGroup)?.let { it.childCount == 4 } == true } }
                assertTrue("$language: ${rows.size} rows", rows.size > 4)
                for (column in 2..3) {
                    val cells = rows.keys.map { (it as ViewGroup).getChildAt(column) as ViewGroup }
                    val widest = cells.maxOf { cell -> (cell.getChildAt(0) as TextView).let { android.text.Layout.getDesiredWidth(it.text.filter { ch -> ch != '\u200E' && ch != '\u200F' }, it.paint) } }
                    assertEquals("$language, column $column", widest + 2 * 16f * ctx.dp, cells[0].width.toFloat(), 1f)
                }
            } finally {
                HaLocale.set(dev.glassworks.engine.vitro.data.FrontendLocale(), notify = false)
            }
        }
    }

    /** The marks browsers write in Hebrew put the space on the number's left; Android's older data had it before the "$". */
    @Test
    fun hebrewMoneyIsWrittenAsBrowsersDo() {
        val he = dev.glassworks.engine.vitro.data.FrontendLocale(language = "he")
        fun money(v: Double, currency: String = "USD") = dev.glassworks.engine.vitro.data.HaFormat.formatCurrency(v, currency, he)
        assertEquals("\u200F0.67\u00A0\u200F$", money(0.67))
        assertEquals("\u200F\u200E-1,234.50\u00A0\u200F$", money(-1234.5))
        assertEquals("\u200F\u200E-0.00\u00A0\u200F$", money(-0.0))
        assertEquals("\u200F3.41\u00A0\u200F\u20AA", money(3.41, "ILS"))
    }

    @Test
    fun twoKindsThatCostHaveATotal() {
        sources.put(source("gas", "stat_energy_from" to "sensor.gas", "stat_cost" to "sensor.gas_cost"))
        growth = growth + mapOf("sensor.gas" to 4.0, "sensor.gas_cost" to 2.0)
        put("sensor.gas", "Gas", unit = "m³")
        put("sensor.gas_cost", "Gas cost", unit = "USD")
        assertEquals(listOf("Total costs", "$3.25"), texts(show(card("energy-sources-table"))).takeLast(2))
    }

    // ------------------------------------------------------------------ the balance

    @Test
    fun theBalanceIsWhatCameLessWhatWent() {
        val c = show(card("energy-grid-balance"))
        assertEquals(listOf("Grid energy balance", "3 kWh", "-", "0.5 kWh", "=", "2.5 kWh"), texts(c))
        val said = all(c).filter { it.isClickable }.mapNotNull { it.contentDescription?.let(::plain) }
        assertEquals("the bar says what the numbers do", said.take(3).sorted(), said.drop(3).sorted())
        assertEquals(6, said.size)
        assertEquals("Total energy imported: 3 kWh", said.first())
    }

    /** The device run's `energy-grid-balance`: 180 device px tall at 1.5x, and 223 at 150 px, where the numbers take three lines. */
    @Test
    fun theGridBalanceIsAsTallAsItsExactLines() {
        assertEquals(180, show(card("energy-grid-balance"), 1008).height)
        assertEquals(223, show(card("energy-grid-balance"), 225).height)
    }

    // ------------------------------------------------------------------ the flows

    @Test
    fun aFlowsHomeTakesANamedColorAsCss() {
        // hui-energy-sankey-card.ts and hui-power-sankey-card.ts read `--primary-color` straight: `red` is the browser's.
        val named = ThemeCatalog(themes = mapOf("T" to ThemeCatalog.ThemeDefinition(base = mapOf("primary-color" to "red"))))
        val themed = ctx.withTheme(ThemeResolver.resolve(named, true, "T"))
        for ((type, kind) in listOf("energy-sankey" to EnergySankeyCardView.Kind.ENERGY, "power-sankey" to EnergySankeyCardView.Kind.POWER)) {
            val card = show(EnergySankeyCardView(themed, LovelaceParser.parseCard(JSONObject("{type:'$type'}")), kind))
            val drawn = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888).also { card.draw(Canvas(it)) }
            val seen = IntArray(card.width * card.height).also { drawn.getPixels(it, 0, card.width, 0, 0, card.width, card.height) }.toSet()
            assertTrue("$type: the home is CSS red", 0xFFFF0000.toInt() in seen)
            assertTrue("$type: and not the palette's", 0xFFF44336.toInt() !in seen)
        }
    }

    @Test
    fun aTextLimitDoesNotApplyTheDefaultSankeyCap() {
        for (i in 1..20) {
            val id = "sensor.light_$i"
            devices.put(JSONObject().put("stat_consumption", id))
            growth = growth + (id to 0.1)
            put(id, "Light $i")
        }
        fun names(option: String) = plain(chart(show(card("energy-sankey", option))).contentDescription)
        assertTrue("Other" in names(""))
        val uncapped = names(",max_devices:'1'")
        assertFalse(uncapped, "Other" in uncapped)
        assertTrue(uncapped, "Light 20" in uncapped && "Car" in uncapped)
    }

    @Test
    fun aTapOnAFlowSaysWhatItCarries() {
        val said = tips(show(card("energy-sankey")))
        assertTrue(said.toString(), "Home\n5.55 kWh" in said)
        assertTrue("a link", "Home → Car\n2 kWh" in said)
        assertTrue("what no device took", "Untracked consumption\n3.55 kWh" in said)
        assertFalse("a device opens its entity instead", "Car\n2 kWh" in said)
        assertEquals(setOf("sensor.car"), opened.toSet())
    }

    private fun finger(chart: ChartView, action: Int, at: Long, x: Float = 2f, y: Float = 2f) {
        val e = MotionEvent.obtain(at, at, action, x, y, 0)
        chart.dispatchTouchEvent(e)
        e.recycle()
    }

    private fun tap(chart: ChartView, at: Long, x: Float = 2f, y: Float = 2f) {
        finger(chart, MotionEvent.ACTION_DOWN, at, x, y)
        finger(chart, MotionEvent.ACTION_UP, at + 30, x, y)
    }

    @Test
    fun zoomedLabelsKeepTheFontLimitAndWrapLikeTheStaticChartAtEveryDensity() {
        for (dp in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
            val au = dev.glassworks.engine.vitro.ui.GeckoTextCut.appUnitsPerDevPx(dp)
            for (text in listOf("Lights and everything else upstairs", "Low tariff exported", "Kitchen\n\u200E3.1\u00A0kWh", "מים חמים")) {
                val label = SankeyLines(text, au)
                for (room in listOf(13.44f, 64f, 139.667f)) for (height in listOf(9f, 18f, 36f, 150f)) {
                    val size = label.fit(room, height, true)
                    val expected = ZrText.fit(text, 12f, room, height, au)
                    assertEquals("$text $dp $room $height", expected, size, 0.001f)
                    assertTrue(size <= 12f)
                    label.wrap(room.toDouble(), size)
                    val lines = (0 until label.count).map { text.substring(label.start(it), label.end(it)) }
                    assertEquals(ZrText.wrap(text, room.toDouble()) { ZrText.charWidth(it, size, au) }, lines)
                }
                assertEquals("October used unwrapped height", 12f, label.fit(10f, 40f, false), 0f)
            }
        }
    }

    @Test fun aZoomedFlowAndItsResetButtonFollowTheStack() {
        val live = LiveColors(null, emptyMap(), ctx.theme)
        ctx.scope.colors = live
        val card = show(card("energy-sankey"))
        val chart = chart(card)
        val now = SystemClock.uptimeMillis()
        tap(chart, now)
        tap(chart, now + 100)
        val reset = resetButton(card)
        fun colors(): List<Int> {
            assertTrue(reset.isShown)
            val icon = all(reset).filterIsInstance<MdiIconView>().single()
            val surface = (reset.background as GradientDrawable).color!!.defaultColor
            return listOf(chart.builtScene!!.texts.first().color, icon.tintColor, surface)
        }
        val base = colors()
        live.answer(card, mapOf("primary-text-color" to "lime", "primary-color" to "cyan", "card-background-color" to "red"))
        assertEquals(listOf(Color.GREEN, Color.CYAN, Color.RED), colors())
        live.answer(card, emptyMap())
        assertEquals(base, colors())
    }

    @Test
    fun allSixFlowsZoomAndAReadingKeepsTheViewingPosition() {
        fun zoom(type: String): View {
            val c = show(card(type, ",collection_key:'energy_$type'"))
            val chart = chart(c)
            val t = SystemClock.uptimeMillis()
            tap(chart, t)
            tap(chart, t + 100)
            assertTrue(type, resetButton(c).isShown)
            return c
        }
        zoom("energy-sankey")
        val powerCard = zoom("power-sankey")
        val before = chart(powerCard).builtScene
        power(grid = "-100", sun = "1500", car = "600")
        later()
        assertTrue(before !== chart(powerCard).builtScene)
        assertTrue(resetButton(powerCard).isShown)
        power(grid = "0", sun = "0", car = "0")
        later()
        assertFalse(resetButton(powerCard).isShown)
        meters()
        growth = growth + mapOf("sensor.gas" to 12.0, "sensor.boiler" to 8.0)
        for (type in listOf("water-sankey", "water-flow-sankey", "gas-sankey", "gas-flow-sankey")) zoom(type)
    }

    private fun resetButton(card: View) = all(card).single {
        it.contentDescription == HaText.ui("ui.components.history_charts.zoom_reset")
    }

    @Test
    fun theSecondTapZoomsOnReleaseInOctoberAndOnPressSinceNovember() {
        for (month in 10..12) {
            version = "2026.$month.0"
            val c = show(card("energy-sankey"))
            val chart = chart(c)
            val scene = chart.builtScene
            val button = resetButton(c)
            assertFalse(button.isShown)
            val t = SystemClock.uptimeMillis()
            tap(chart, t)
            tap(chart, t + 330)
            assertFalse("300 ms is too late", button.isShown)
            finger(chart, MotionEvent.ACTION_DOWN, t + 410)
            assertEquals(version, month >= 11, button.isShown)
            finger(chart, MotionEvent.ACTION_UP, t + 440)
            assertTrue(button.isShown)
            assertEquals(ctx.px(if (month == 10) 4f else 16f), chart.width - button.right)
            tap(chart, t + 900)
            tap(chart, t + 1000)
            assertFalse(button.isShown)
            assertTrue("gestures keep the original scene", chart.builtScene === scene)
        }
    }

    @Test
    fun aDeviceNodeLeavesTheTapToTheScreensaverButOpensOnTheDashboard() {
        val card = show(card("energy-sankey", ",layout:'horizontal'"))
        val chart = chart(card)
        val scene = requireNotNull(chart.builtScene)
        val car = scene.texts.single { it.text == "Car" }
        val node = scene.rects.single { it.rect.contains(car.x - 10, car.cy) }.rect
        val x = node.centerX() * ctx.dp
        val y = node.centerY() * ctx.dp
        val origin = IntArray(2).also(card::getLocationInWindow)
        val plot = IntArray(2).also(chart::getLocationInWindow)
        assertFalse(SaverTaps.takes(card, x + plot[0] - origin[0], y + plot[1] - origin[1]))
        tap(chart, SystemClock.uptimeMillis(), x, y)
        assertEquals(listOf("sensor.car"), opened)
    }

    @Test
    fun aZoomedFlowOpensTheNodeUnderTheFingerAndShowsTheLinksValue() {
        val c = show(card("energy-sankey", ",layout:'horizontal'"))
        val chart = chart(c)
        val scene = requireNotNull(chart.builtScene)
        // Bring the car into the middle at 2x. It starts in the last column.
        val car = scene.texts.single { it.text == "Car" }
        val node = scene.rects.single { it.rect.contains(car.x - 10, car.cy) }.rect
        val w = chart.width / ctx.dp
        val columns = scene.rects.map { it.rect.left }.distinct().size
        val center = (w - (w / columns - 30f)) / 2
        val dx = (w / 2 - (2 * node.centerX() - center)) * ctx.dp
        val dy = chart.height - 2 * node.centerY() * ctx.dp
        val t = SystemClock.uptimeMillis()
        tap(chart, t)
        tap(chart, t + 120)
        val x = chart.width / 2f
        val y = chart.height / 2f
        finger(chart, MotionEvent.ACTION_DOWN, t + 600, x, y)
        finger(chart, MotionEvent.ACTION_MOVE, t + 640, x + dx, y + dy)
        finger(chart, MotionEvent.ACTION_UP, t + 660, x + dx, y + dy)
        assertTrue(opened.isEmpty())
        tap(chart, t + 900, x, y)
        assertEquals(listOf("sensor.car"), opened)
        tap(chart, t + 1400, x - 24 * ctx.dp, y)
        assertEquals("Home → Car\n2 kWh", tip())
        assertTrue(chart.builtScene === scene)
    }

    @Test
    fun resettingRestoresTheSamePictureOnNarrowAndWideFlows() {
        MdiIcons.init(activity)
        assertTrue(MdiIcons.catalogSize() > 0)
        for (dark in listOf(false, true)) for (vertical in listOf(false, true)) {
            val layout = if (vertical) "vertical" else "horizontal"
            val config = LovelaceParser.parseCard(JSONObject("{type:'energy-sankey',layout:'$layout',show_values:true}"))
            val themed = ctx.withTheme(ThemeResolver.resolve(ThemeCatalog(), dark))
            val c = show(EnergySankeyCardView(themed, config, EnergySankeyCardView.Kind.ENERGY), ctx.px(if (vertical) 360f else 900f))
            val chart = chart(c)
            fun picture() = Bitmap.createBitmap(c.width, c.height, Bitmap.Config.ARGB_8888).also { c.draw(Canvas(it)) }
            settleChartLabels()
            val before = picture()
            val t = SystemClock.uptimeMillis()
            tap(chart, t)
            tap(chart, t + 100)
            val after = picture()
            assertTrue(resetButton(c).performClick())
            assertFalse(resetButton(c).isShown)
            val restored = picture()
            System.getProperty("vitro.mockupDir")?.let { dir ->
                for ((state, image) in listOf("before" to before, "after" to after, "reset" to restored)) {
                    val file = java.io.File(dir, "flow-$layout-dark-$dark-$state.png")
                    file.parentFile?.mkdirs()
                    file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
                }
            }
            assertFalse(before.sameAs(after))
            assertTrue("reset $layout dark=$dark", before.sameAs(restored))
        }
    }

    /** HA sorts the places along a flow as text, and draws its tenth before its second. */
    @Test
    fun manyLevelsStandInTheirOrder() {
        val nodes = (0..11).map { SankeyNode("n$it", "", 1.0, EnergyColor("--primary-color"), it) }
        val layout = SankeyLayout(Sankey(nodes, nodes.zipWithNext { a, b -> SankeyLink(a.id, b.id, 1.0) }), false, 1200.0, 100.0)
        assertEquals((0..11).map { it * 100.0 }, layout.boxes.sortedBy { it.node.index }.map { it.along })
    }

    @Test
    fun aFlowWithoutAnythingSaysSo() {
        growth = emptyMap()
        val c = show(card("energy-sankey", ",title:'Flow'"))
        assertEquals(listOf("Flow", "There is no data for this period."), texts(c))
        assertEquals(View.GONE, chart(c).visibility)
    }

    @Test
    fun thePowerFlowFollowsItsSensors() {
        val c = show(card("power-sankey"))
        val said = tips(c)
        assertTrue(said.toString(), "Home\n1.3 kW" in said)
        assertTrue("what goes back", "Solar → Grid\n200 W" in said)
        assertEquals(setOf("sensor.car_power"), opened.toSet())
        power(grid = "0", sun = "0", car = "0")
        later()
        assertEquals(View.GONE, chart(c).visibility)
        assertTrue(texts(c).single().startsWith("There is no data to show."))
        power(grid = "450", sun = "0", car = "0")
        later()
        assertTrue("Grid\n450 W" in tips(show(c)))
    }

    /** HA opens a chart's box on a tap there (`triggerOn: "click"`), where ECharts leaves it as it is as the data changes. */
    @Test
    fun aSensorLeavesTheBoxAsItIsUntilTheFlowGoes() {
        val c = show(card("power-sankey"))
        tips(c, last = "Home\n1.3 kW")
        power(grid = "-100", sun = "1500", car = "600")
        later()
        assertTrue("the flow follows", plain(chart(c).contentDescription).contains("Home 1.4 kW"))
        assertEquals("Home\n1.3 kW", tip())
        // The home is still there, but what it gave back isn't.
        tips(c, last = "Solar → Grid\n100 W")
        power(grid = "0", sun = "1500", car = "600")
        later()
        assertEquals("Solar → Grid\n100 W", tip())
        power(grid = "0", sun = "0", car = "0")
        later()
        assertEquals("the box goes with the chart", null, tip())
    }

    @Test
    fun aSensorLeavesAnotherCardsBoxAlone() {
        val energy = card("energy-sankey")
        val power = card("power-sankey")
        val row = LinearLayout(activity).apply { for (c in listOf(energy, power)) addView(c, LinearLayout.LayoutParams(700, LinearLayout.LayoutParams.WRAP_CONTENT)) }
        activity.setContentView(row)
        idle()
        tips(energy, last = "Home\n5.55 kWh")
        power(grid = "-100", sun = "1500", car = "600")
        later()
        assertEquals("Home\n5.55 kWh", tip())
        power(grid = "0", sun = "0", car = "0")
        later()
        assertEquals("nor when its own chart goes", "Home\n5.55 kWh", tip())
        row.removeView(power)
        idle()
        assertEquals("nor when the card does", "Home\n5.55 kWh", tip())
        row.removeView(energy)
        idle()
        assertEquals(null, tip())
    }

    /** Its double tap has no place, and opens nothing: what most goes through, on either flow. */
    @Test
    fun talkBacksTapOnAFlowSaysTheHomesPart() {
        for ((type, home) in listOf("energy-sankey" to "Home\n5.55 kWh", "power-sankey" to "Home\n1.3 kW")) {
            chart(show(card(type))).performClick()
            idle()
            assertEquals(type, home, tip())
            ChartTips.close()
        }
        assertTrue(opened.toString(), opened.isEmpty())
    }

    /** A sensor that says the same again draws nothing again; one that says another power does. */
    @Test
    fun onlyAnotherPowerDrawsTheFlowAgain() {
        val c = show(card("power-sankey"))
        val before = chart(c).contentDescription
        fun drawnAgain(change: () -> Unit): Boolean {
            chart(c).contentDescription = "as it was"
            change()
            later()
            return chart(c).contentDescription != "as it was"
        }
        assertFalse(drawnAgain { power(grid = "-200", sun = "1500", car = "600") })
        assertFalse("the same in another way", drawnAgain { put("sensor.sun_power", "Roof power", "1500.0", "W") })
        assertTrue(drawnAgain { power(grid = "-200", sun = "1600", car = "600") })
        assertTrue(before != chart(c).contentDescription)
    }

    // ------------------------------------------------------------------ water and gas

    private fun meters() {
        sources = JSONArray().put(source("water", "stat_energy_from" to "sensor.main", "stat_rate" to "sensor.main_rate")).put(source("gas", "stat_energy_from" to "sensor.gas", "stat_rate" to "sensor.gas_rate"))
        waterDevices = JSONArray().put(JSONObject().put("stat_consumption", "sensor.tub").put("stat_rate", "sensor.tub_rate"))
        gasDevices = JSONArray().put(JSONObject().put("stat_consumption", "sensor.boiler").put("stat_rate", "sensor.boiler_rate"))
        growth = mapOf("sensor.main" to 210.0, "sensor.tub" to 150.0)
        put("sensor.main", "Water meter", unit = "L"); put("sensor.tub", "Bathtub", unit = "L"); put("sensor.gas", "Gas meter", unit = "m\u00B3"); put("sensor.boiler", "Boiler gas", unit = "m\u00B3")
        put("sensor.main_rate", "Main", "12.34", "L/min"); put("sensor.tub_rate", "Bathtub now", "0.6", "m\u00B3/h")
        put("sensor.gas_rate", "Gas now", "2.5", "m\u00B3/h"); put("sensor.boiler_rate", "Boiler", "1.25", "m\u00B3/h")
    }

    @Test
    fun theWaterOfThePeriodGoesFromItsMeterThroughTheHome() {
        meters()
        val said = tips(show(card("water-sankey")))
        assertTrue(said.toString(), "Home\n210 L" in said && "Water meter → Home\n210 L" in said && "Untracked consumption\n60 L" in said)
        assertEquals("a device opens its entity", setOf("sensor.tub"), opened.toSet())
    }

    /** In liters or gallons a minute, whatever each sensor's own unit is; a tap opens the meter too. */
    @Test
    fun theWaterOfNowStartsAtItsOnlyMeter() {
        meters()
        metric = true
        val c = show(card("water-flow-sankey"))
        val said = tips(c)
        assertTrue(said.toString(), "Main → Bathtub now\n10 L/min" in said && "Untracked consumption\n2.3 L/min" in said)
        assertTrue("no home", said.none { it.startsWith("Home") })
        assertEquals(setOf("sensor.main_rate", "sensor.tub_rate"), opened.toSet())
        put("sensor.tub_rate", "Bathtub now", "0.3", "m\u00B3/h")
        later()
        assertTrue("it follows its sensors", "Main → Bathtub now\n5 L/min" in tips(c))
        metric = false
        assertTrue("where a mile is a mile", "Main → Bathtub now\n1.3 gal/min" in tips(show(card("water-flow-sankey"))))
    }

    /** Gas is written in its first sensor's unit, and drawn again when only that changes. */
    @Test
    fun theGasOfNowIsInItsMetersUnit() {
        meters()
        val c = show(card("gas-flow-sankey"))
        assertTrue("Gas now → Boiler\n1.25 m\u00B3/h" in tips(c))
        put("sensor.gas_rate", "Gas now", "0.05", "m\u00B3/min")
        later()
        val said = tips(c)
        assertTrue(said.toString(), "Gas now → Boiler\n0.021 m\u00B3/min" in said)
    }

    @Test
    fun aMeterWithNothingToSaySaysSo() {
        for ((type, words) in listOf("water-sankey" to "There is no data for this period.", "gas-sankey" to "There is no data for this period.", "water-flow-sankey" to "There is no data to show.", "gas-flow-sankey" to "There is no data to show.")) {
            assertTrue(type, texts(show(card(type))).single().startsWith(words))
        }
    }

    /** The names' sizes follow the readings: a letter is measured once, and gives the width at any of them. */
    @Test
    fun aLetterIsAsWideAsMeasuredAtEverySize() {
        for (i in 0..200) {
            val size = 1f + i * 0.0567f
            for (ch in "Wi.8 ") assertEquals("$ch at $size", dev.glassworks.engine.vitro.cards.ChartView.width("$ch", size).toDouble(), dev.glassworks.engine.vitro.cards.ZrText.charWidth(ch, size), 0.0)
            assertEquals(size.toDouble(), dev.glassworks.engine.vitro.cards.ZrText.charWidth('\u5BB6', size), 0.0)
        }
    }

    /**
     * Near HA's 1 px wrap margin in `fit-label-font-size.ts`, GeckoView's canvas shapes each glyph to
     * `AppUnitsPerDevPixel` (40 at 1.5x): "Lights and everything else" (138.64 px unrounded, 138.75 px at 1/40) steps
     * past the 138.67 px check room so HA keeps 12 px and wraps the space onto the next line in the 139.67 px draw
     * box (#4192), while `"\u200E3.1\u00A0kWh"` (64.00 px at 1/40 vs 64.02 at 1/60) still stays on one line in a 64 px
     * vertical node box.
     */
    @Test
    fun aSankeyLabelAtTheOnePixelWrapEdgeFollowsGeckoAppUnits() {
        val au = dev.glassworks.engine.vitro.ui.GeckoTextCut.appUnitsPerDevPx(1.5f)
        assertEquals(40, au)
        val text = "Lights and everything else upstairs"
        val beside = 1048f / 6f - 35f // 139.6667 CSS px (6-column panel sankey at 1080 CSS px)
        val size = dev.glassworks.engine.vitro.cards.ZrText.fit(text, 12f, beside, 150f, au)
        assertEquals("keeps 12 px instead of shrinking to ~11.75 px", 12f, size, 0.01f)
        val lines = dev.glassworks.engine.vitro.cards.ZrText.wrap(text, beside.toDouble()) {
            dev.glassworks.engine.vitro.cards.ZrText.charWidth(it, size, au)
        }
        assertEquals(listOf("Lights and everything else", " upstairs"), lines)
        val value = "\u200E3.1\u00A0kWh"
        assertEquals(
            "vertical node value fits its 64 px room at 1/40 instead of breaking off 'h'",
            listOf(value),
            dev.glassworks.engine.vitro.cards.ZrText.wrap(value, 64.0) { dev.glassworks.engine.vitro.cards.ZrText.charWidth(it, 12f, au) },
        )
        // w324/s-energy-sankey-combine_sources-false: ResizeObserver contentRect.width is 436 / 1.5 = 290.6667 CSS px
        // (whereas clientWidth rounds up to 291, where 13.5 px lets "Low tariff" stay on one line at 1/40).
        val narrow = 436f / 1.5f / 6f - 35f // 13.4444 CSS px
        val narrowSize = dev.glassworks.engine.vitro.cards.ZrText.fit("Low tariff exported", 12f, narrow, 60f, au)
        assertEquals(
            listOf("Low ", "tariff ", "exported"),
            dev.glassworks.engine.vitro.cards.ZrText.wrap("Low tariff exported", narrow.toDouble()) {
                dev.glassworks.engine.vitro.cards.ZrText.charWidth(it, narrowSize, au)
            },
        )
    }

    /** A sub-CSS-px resize keeps ECharts' rounded clientWidth the same but changes [ChartView.boxWidthCss], so the scene must rebuild. */
    @Test
    fun chartViewRebuildsSceneWhenSubCssPixelWidthChanges() {
        val chartView = ChartView(activity, 1.5f)
        var builds = 0
        var lastBoxW = -1f
        chartView.setSizedScene { _, _ ->
            builds++
            lastBoxW = chartView.boxWidthCss()
            dev.glassworks.engine.vitro.cards.ChartScene()
        }
        // 437 / 1.5 = 291.3333 CSS px -> clientSize = 291; 436 / 1.5 = 290.6667 CSS px -> clientSize = 291.
        chartView.layout(0, 0, 437, 200)
        assertEquals(1, builds)
        assertEquals(437f / 1.5f, lastBoxW, 0.001f)
        chartView.layout(0, 0, 436, 200)
        assertEquals("sub-CSS-px width change invalidates cached scene even when rounded clientWidth matches", 2, builds)
        assertEquals(436f / 1.5f, lastBoxW, 0.001f)
        chartView.layout(0, 0, 436, 200)
        assertEquals("unchanged width does not rebuild", 2, builds)
    }

    /** Twenty-five readings in two seconds: the first and the last are drawn, and nothing else until something changes. */
    @Test
    fun busySensorsDrawThePowerFlowEveryTwoSeconds() {
        val c = show(card("power-sankey"))
        later()
        var draws = 0
        var said = chart(c).contentDescription
        fun look() {
            idle()
            if (chart(c).contentDescription != said) draws++
            said = chart(c).contentDescription
        }
        put("sensor.sun_power", "Roof power", "1501", "W")
        look()
        assertEquals("at once after a quiet while", 1, draws)
        for (i in 2..25) {
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(75))
            put("sensor.sun_power", "Roof power", "${1500 + 100 * i}", "W")
            look()
        }
        assertEquals("nothing in between", 1, draws)
        later()
        look()
        assertEquals("the last one too", 2, draws)
        assertTrue(plain(said), "Home 3.8 kW" in plain(said))
    }

    /** A dashboard behind something else says nothing to its cards, and tells them once when it's back. */
    @Test
    fun aPausedPowerFlowDrawsWhenItIsBack() {
        val c = show(card("power-sankey"))
        val before = plain(chart(c).contentDescription)
        later()
        c.setCulled(true)
        power(grid = "-200", sun = "2500", car = "600")
        later()
        assertEquals(before, plain(chart(c).contentDescription))
        c.setCulled(false)
        later()
        assertTrue(plain(chart(c).contentDescription), "Home 2.3 kW" in plain(chart(c).contentDescription))
    }

    /** No sensor says anything when a room is renamed or a device moved to another: Home Assistant's registries do. */
    @Test
    fun aRenamedRoomIsRenamedInBothFlows() {
        fun room(id: String, name: String) {
            HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray().apply { for (e in listOf("sensor.car", "sensor.car_power")) put(JSONObject().put("ei", e).put("ai", id)) }))
            HaDisplay.applyAreas(JSONArray().put(JSONObject().put("area_id", id).put("name", name)))
            ctx.store.renotifyAll()
            idle()
        }
        try {
            room("garage", "Garage")
            for (type in listOf("energy-sankey", "power-sankey")) {
                val c = show(card(type))
                fun said() = plain(chart(c).contentDescription)
                assertTrue("$type: ${said()}", "Garage" in said())
                room("garage", "Workshop")
                assertTrue("$type renamed: ${said()}", "Workshop" in said() && "Garage" !in said())
                room("carport", "Carport")
                assertTrue("$type moved: ${said()}", "Carport" in said())
                room("garage", "Garage")
            }
        } finally {
            HaDisplay.reset()
        }
    }

    /** HA 20261125.7 leaves the chart zero height in an automatic row. Keep it visible in Vitro (#5631). */
    @Test
    fun anAutoRowKeepsTheFlowVisible() {
        val dashboard = VitroView(activity, ctx.store, Color.BLACK).apply { useTestSession(ctx.session) }
        for ((layout, height) in listOf("horizontal" to 400, "vertical" to 500)) for (margin in listOf(0, 24)) {
            val raw = JSONObject("{type:'energy-sankey',title:'Energy flow',layout:'$layout',grid_options:{rows:'auto'}}")
            if (margin > 0) raw.put("card_mod", JSONObject().put("style", "ha-card { margin-top: ${margin}px; }"))
            val section = SectionConfig("grid", null, 1, listOf(LovelaceParser.parseCard(raw)), emptyList())
            val grid = show(dashboard.buildSection(section, ctx, 1, cardOffset = 0), ctx.px(432f))
            assertEquals("$layout with $margin px above", ctx.px((height + margin).toFloat()), grid.height)
            val chart = chart(grid)
            assertTrue(chart.isShown && chart.height > 0)
            assertTrue(requireNotNull(chart.builtScene).texts.any { it.text == "Car" })
        }
    }

    /** `ha-card { height: 400px }`, 500 from the top down, and all it's given only in a grid or a panel. */
    @Test
    fun aFlowFillsAGridAndAPanelAndNoStack() {
        fun height(layout: String?, options: String): Float {
            ctx.cardLayout = layout
            val c = card("energy-sankey", options)
            c.measure(View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(ctx.px(700f), View.MeasureSpec.EXACTLY))
            return c.measuredHeight / ctx.dp
        }
        assertEquals("beside a taller card in a horizontal stack", 400f, height(null, ",layout:'horizontal'"), 0.5f)
        assertEquals(500f, height(null, ",layout:'vertical'"), 0.5f)
        for (layout in listOf("grid", "panel")) assertEquals(layout, 700f, height(layout, ",layout:'horizontal'"), 0.5f)
    }

    /** `layout: auto` follows HA's `mobileSizeQuery`, 450 px wide or 500 high, as the window changes (#3831). */
    @Test
    fun aFlowTurnsWithTheWindow() {
        for (type in listOf("energy-sankey", "power-sankey")) {
            val page = HostViewport(activity.resources).also { ctx.session.viewport = it }
            val c = show(card(type))
            fun tall() = Math.round(c.height / ctx.dp)
            /** Whether the flow is drawn again in a window that size. */
            fun turns(w: Int, h: Int, card: View = c): Boolean {
                val before = chart(card).builtScene
                page.roots.clear()
                page.roots += card
                page.resized(ctx.px(w.toFloat()), ctx.px(h.toFloat()))
                idle()
                return chart(card).builtScene !== before
            }
            assertEquals("$type, a wide window", 400, tall())
            for ((w, h) in listOf(800 to 900, 451 to 900, 451 to 501)) assertFalse("$type at $w x $h", turns(w, h))
            assertTrue("$type, 450 wide", turns(450, 900))
            assertEquals(500, tall())
            for ((w, h) in listOf(449 to 900, 300 to 480, 1000 to 500)) assertFalse("$type still a phone's at $w x $h", turns(w, h))
            assertTrue("$type and back", turns(1000, 501))
            assertEquals(400, tall())
            assertTrue("$type: 500 high", turns(1000, 500))
            assertEquals(500, tall())
            val own = show(card(type, ",layout:'horizontal'"))
            assertFalse("$type with a layout of its own", turns(400, 900, own))
        }
    }

    @Test
    fun aFlowIsReadWithItsValues() {
        val said = plain(chart(show(card("energy-sankey"))).contentDescription)
        assertTrue(said, "Home 5.55 kWh" in said && "Car 2 kWh" in said)
    }

    private companion object {
        /** Measured in liters. */
        val WET = setOf("sensor.main", "sensor.tub")
    }
}
