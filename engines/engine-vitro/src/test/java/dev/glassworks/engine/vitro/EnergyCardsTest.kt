/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ClockWeatherCardView
import dev.glassworks.engine.vitro.cards.EnergyDistributionCardView
import dev.glassworks.engine.vitro.cards.EnergyFlowView
import dev.glassworks.engine.vitro.cards.EnergyGaugeCardView
import dev.glassworks.engine.vitro.cards.EnergyTip
import dev.glassworks.engine.vitro.cards.HaButton
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.device.WholeTops
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.Attention
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import java.time.Instant

/** HA's energy cards as they run: what they ask Home Assistant, what they say without their data, and when their dots move. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h900dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EnergyCardsTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val calls = ArrayList<String>()
    private val now = Instant.parse("2026-11-12T16:08:00Z").toEpochMilli()

    /** The home's energy sources, and the kWh each statistic grew by today; null for a home with no energy set up. */
    private var sources: JSONArray? = JSONArray()
        .put(JSONObject().put("type", "grid").put("stat_energy_from", "sensor.in").put("stat_energy_to", "sensor.out"))
        .put(JSONObject().put("type", "solar").put("stat_energy_from", "sensor.sun"))
        .put(JSONObject().put("type", "battery").put("stat_energy_from", "sensor.bat_out").put("stat_energy_to", "sensor.bat_in"))
    private var growth = mapOf("sensor.in" to 4.0, "sensor.out" to 2.0, "sensor.sun" to 9.0, "sensor.bat_out" to 1.0, "sensor.bat_in" to 3.0)
    private var fossil = JSONObject()
    private var panels: JSONObject? = JSONObject().put("energy", JSONObject().put("url_path", "energy"))

    private fun answer(msg: JSONObject, done: (Boolean, Any?, JSONObject?) -> Unit) {
        calls += msg.getString("type")
        when (msg.getString("type")) {
            "energy/get_prefs" -> sources?.let {
                done(true, JSONObject().put("energy_sources", it).put("device_consumption", JSONArray()).put("device_consumption_water", JSONArray()).put("device_consumption_gas", JSONArray()), null)
            } ?: done(false, null, JSONObject().put("code", "not_found"))
            "energy/info" -> done(true, JSONObject().put("cost_sensors", JSONObject()).put("solar_forecast_domains", JSONArray()), null)
            "recorder/get_statistics_metadata" -> done(true, JSONArray(growth.keys.map { JSONObject().put("statistic_id", it).put("statistics_unit_of_measurement", "kWh").put("unit_class", "energy") }), null)
            "recorder/statistics_during_period" -> {
                val start = Instant.parse(msg.getString("start_time")).toEpochMilli()
                done(true, JSONObject().apply {
                    growth.forEach { (id, kwh) -> put(id, JSONArray().put(JSONObject().put("start", start).put("end", start + 3_600_000).put("change", kwh))) }
                }, null)
            }
            "energy/fossil_energy_consumption" -> done(true, fossil, null)
            "get_panels" -> done(panels != null, panels, null)
            else -> done(false, null, JSONObject().put("code", "unknown_command"))
        }
    }

    private val ctx: VitroCardContext by lazy {
        VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = EntityStore().apply { putLocal(EntityState("light.a", "on", emptyMap())) },
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            haConfig = { JSONObject().put("time_zone", "America/Chicago").put("location_name", "Home") },
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, callWs = ::answer, now = { now },
        )
    }

    private fun card(config: String): CardSurface {
        val parsed = LovelaceParser.parseCard(JSONObject(config))
        val gauge = EnergyGaugeCardView.Kind.entries.firstOrNull { "energy-" + it.words.replace('_', '-') == parsed.type }
        return when {
            gauge != null -> EnergyGaugeCardView(ctx, parsed, gauge)
            parsed.type == "tile" -> TileCardView(ctx, parsed)
            parsed.type == "custom:clock-weather-card" -> ClockWeatherCardView(ctx, parsed)
            else -> EnergyDistributionCardView(ctx, parsed)
        }
    }

    private fun idle() = repeat(4) { shadowOf(Looper.getMainLooper()).idle() }
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun texts(v: View) = all(v).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }.map { it.text.toString() }
    private fun said(v: View) = all(v).filter { it.isShown }.mapNotNull { it.contentDescription?.toString()?.replace('\u00A0', ' ') }

    private fun show(card: View, h: Int = 700, w: Int = 486) = show(listOf(card), h, w)

    private fun show(cards: List<View>, h: Int, w: Int = 486) {
        activity.setContentView(LinearLayout(activity).apply { cards.forEach { addView(it, LinearLayout.LayoutParams(w, h)) } })
        idle()
    }

    private fun draw(v: View) {
        val b = Bitmap.createBitmap(v.width.coerceAtLeast(1), v.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
    }

    private val distribution = """{"type": "energy-distribution"}"""

    // ------------------------------------------------------------------ what they ask

    @Test
    fun everyEnergyCardSharesOneCollection() {
        val cards = listOf("energy-distribution", "energy-grid-neutrality-gauge", "energy-self-sufficiency-gauge", "energy-solar-consumed-gauge").map { card("""{"type": "$it"}""") }
        show(cards, h = 400)
        for (type in listOf("energy/get_prefs", "energy/info", "recorder/get_statistics_metadata", "recorder/statistics_during_period")) {
            assertEquals("$type of $calls", 1, calls.count { it == type })
        }
        // Another key is another collection.
        calls.clear()
        show(card("""{"type": "energy-distribution", "collection_key": "energy_other"}"""))
        assertEquals(1, calls.count { it == "energy/get_prefs" })
    }

    /** At 150 px (the device run's narrowest) HA's third circle runs out of the card, uncut, and its link takes two whole lines. */
    @Test
    fun aNarrowCardCutsNeitherItsLastCircleNorItsLink() {
        sources!!.put(JSONObject().put("type", "gas").put("stat_energy_from", "sensor.gas"))
        growth = growth + ("sensor.gas" to 2.0)
        fossil.put("2026-11-12T06:00:00Z", 1.0)
        dev.glassworks.engine.vitro.data.HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray().put(JSONObject().put("ei", "sensor.fossil").put("pl", "co2signal"))))
        ctx.store.putLocal(EntityState("sensor.fossil", "40", mapOf("unit_of_measurement" to "%")))
        ctx.store.putLocal(EntityState("sensor.gas", "2", mapOf("unit_of_measurement" to "kWh")))
        val c = card("""{"type": "energy-distribution", "link_dashboard": true}""")
        show(c, w = 225)
        assertEquals("ha-card { min-width: 210px }", 315, c.width)
        val gas = all(c).firstOrNull { it.contentDescription?.startsWith("Gas") == true } ?: error("${said(c)}")
        var x = gas.left
        var p = gas.parent as View
        while (p !== c) {
            assertFalse("${p.javaClass.simpleName} cuts nothing", (p as ViewGroup).clipChildren || p.clipToPadding && p.paddingRight > 0)
            x += p.left
            p = p.parent as View
        }
        assertTrue("at $x px, past the card's edge", x + gas.width > c.width && c.contentSpills && !c.clipChildren)
        val button = all(c).filterIsInstance<HaButton>().single()
        val label = button.labelView as TextView
        assertEquals("32 px, its two lines inside", listOf(48, 2, true), listOf(button.height, label.lineCount, label.height <= button.height))
        assertEquals("from the start", 0f, label.layout.getLineLeft(1), 0f)
        // With the room for them it's a card like any other again.
        c.layoutParams = LinearLayout.LayoutParams(600, 700)
        idle()
        assertFalse(c.contentSpills)
        dev.glassworks.engine.vitro.data.HaDisplay.reset()
    }

    /**
     * In a cell narrower than its 210 px the card starts where the cell does, and runs out at the other side: on the right,
     * or on the left on a right-to-left page. The card beside it stays in its own cell.
     */
    @Test
    fun aCardWiderThanItsCellRunsOutAtTheEndOfTheLine() {
        fun left(v: View, of: View): Int { var x = 0f; var p: View = v; while (p !== of) { x += p.x; p = p.parent as View }; return Math.round(x) }
        val cell = 225
        fun places(host: ViewGroup): List<Pair<Int, Int>> {
            val views = List(2) { card("""{"type": "energy-distribution"}""") }
            views.forEach { v ->
                host.addView(v, when (host) {
                    is dev.glassworks.engine.vitro.ui.HaGridLayout -> dev.glassworks.engine.vitro.ui.HaGridLayout.LayoutParams(1)
                    is dev.glassworks.engine.vitro.ui.HorizontalStackRow -> LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    else -> LinearLayout.LayoutParams(cell, ViewGroup.LayoutParams.WRAP_CONTENT)
                })
            }
            activity.setContentView(LinearLayout(activity).apply { addView(host, LinearLayout.LayoutParams(2 * cell, ViewGroup.LayoutParams.WRAP_CONTENT)) })
            idle()
            views.forEach { assertEquals(315, it.width) }
            if (host is HaGridLayout) {
                val alignment = WholeTops(host, WholeTops.Web.NONE)
                views.forEach { v ->
                    alignment.align(v)
                    assertEquals("alignment keeps the card's 210 px minimum width", 315, v.width)
                }
            }
            return views.map { v ->
                val x = left(v, host)
                // The device report measures both sides from the cell.
                if (host is dev.glassworks.engine.vitro.ui.HaGridLayout) assertEquals(cell, dev.glassworks.engine.vitro.device.VitroDump.slotWidth(v))
                x to dev.glassworks.engine.vitro.device.VitroDump.slotLeft(v, x)
            }
        }
        fun grid() = dev.glassworks.engine.vitro.ui.HaGridLayout(activity, 2, 0, 0, stretch = false)
        fun row() = dev.glassworks.engine.vitro.ui.HorizontalStackRow(activity, 0)
        fun column() = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        assertEquals("a section, left to right", listOf(0 to 0, cell to cell), places(grid()))
        assertEquals("a horizontal stack", listOf(0 to 0, cell to cell), places(row()))
        assertEquals("a column", listOf(0 to 0, 0 to 0), places(column()))
        dev.glassworks.engine.vitro.data.HaLocale.set(dev.glassworks.engine.vitro.data.FrontendLocale(language = "he"), notify = false)
        try {
            assertEquals("a section, right to left", listOf(cell - 90 to cell, -90 to 0), places(grid()))
            assertEquals("a horizontal stack", listOf(cell - 90 to cell, -90 to 0), places(row()))
            assertEquals("a column", listOf(-90 to 0, -90 to 0), places(column()))
        } finally {
            dev.glassworks.engine.vitro.data.HaLocale.set(dev.glassworks.engine.vitro.data.FrontendLocale(), notify = false)
        }
    }

    /** HA's words are a flex item as wide as its text or its room: on one line in the middle, wrapped from the room's start. */
    @Test
    fun aGaugesWordsStartAtTheStartOnceTheyWrap() {
        growth = emptyMap()
        val c = card("""{"type": "energy-solar-consumed-gauge"}""")
        fun at(width: Int): Pair<Int, Int> {
            (c.parent as? ViewGroup)?.removeView(c)
            show(c, h = 300, w = width)
            val words = all(c).filterIsInstance<TextView>().single { it.isShown && it.text.isNotEmpty() }
            assertTrue(words.text.toString(), words.text.startsWith("You have not"))
            return words.lineCount to words.left
        }
        assertEquals("three lines from the card's padding", 3 to 24, at(225))
        at(900).let { (lines, left) -> assertEquals(1, lines); assertTrue("$left px in: in the middle", left > 200) }
    }

    @Test
    fun aCardThatIsntAnEnergyCardAsksForNoEnergy() {
        show(card("""{"type": "tile", "entity": "light.a"}"""))
        assertEquals("$calls", emptyList<String>(), calls.filter { it.startsWith("energy/") || it.startsWith("recorder/") })
    }

    @Test
    fun aHiddenViewLetsTheCollectionGo() {
        val c = card(distribution)
        show(c)
        assertEquals(1, calls.count { it == "energy/get_prefs" })
        (c.parent as View).visibility = View.GONE
        idle()
        calls.clear()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofHours(3))
        assertEquals("nothing is asked for a view that isn't shown", emptyList<String>(), calls)
    }

    @Test
    fun onlyACardThatLinksToTheEnergyDashboardAsksForThePanels() {
        val link = "Go to the energy dashboard"
        val plain = card(distribution)
        show(plain)
        assertTrue("$calls", "get_panels" !in calls)
        val c = card("""{"type": "energy-distribution", "link_dashboard": true}""")
        show(c, h = 900)
        assertEquals(1, calls.count { it == "get_panels" })
        assertTrue("${texts(c)}", link in texts(c))
        // A Home Assistant without that dashboard: no link.
        panels = JSONObject()
        val d = card("""{"type": "energy-distribution", "link_dashboard": true}""")
        show(d, h = 900)
        assertTrue("${texts(d)}", link !in texts(d))
    }

    @Test
    fun aRefusedRequestForThePanelsIsMadeAgain() {
        panels = null
        val c = card("""{"type": "energy-distribution", "link_dashboard": true}""") as EnergyDistributionCardView
        show(c, h = 900)
        assertTrue("Go to the energy dashboard" !in texts(c))
        panels = JSONObject().put("energy", JSONObject())
        ctx.session.energyCollection("energy_lovelace").refresh()
        idle()
        assertTrue("${texts(c)}", "Go to the energy dashboard" in texts(c))
    }

    @Test
    fun aCardThatFailsDoesntKeepTheOthersFromTheirData() {
        val failing = object : dev.glassworks.engine.vitro.cards.EnergyCardView(ctx, LovelaceParser.parseCard(JSONObject(distribution))) {
            override fun show(d: dev.glassworks.engine.vitro.energy.EnergyData) = error("this card's own")
        }
        val good = card(distribution)
        show(listOf(failing, good), h = 700)
        assertTrue("${said(good)}", said(good).any { it.startsWith("Solar, 9") })
    }

    // ------------------------------------------------------------------ a battery's charge

    private fun charge(percent: String) = ctx.store.putLocal(EntityState("sensor.charge", percent, mapOf("unit_of_measurement" to "%")))
    private fun withCharge() {
        sources = JSONArray().put(JSONObject().put("type", "battery").put("stat_energy_from", "sensor.bat_out").put("stat_energy_to", "sensor.bat_in").put("stat_soc", "sensor.charge"))
    }

    @Test
    fun aBatterysReportsChangeItsCircleAndBuildNothing() {
        withCharge()
        charge("64")
        val c = card(distribution)
        show(c)
        assertTrue("${texts(c)}", "64%" in texts(c).map { it.replace('\u00A0', ' ') })
        val views = all(c)
        charge("63")
        idle()
        assertTrue("${texts(c)}", "63%" in texts(c))
        assertEquals("the very same views", views, all(c))
        assertTrue("${said(c)}", said(c).any { it.startsWith("Battery, 63%") })
        // Without a charge its circle has one line fewer: that is a new one.
        charge("unavailable")
        idle()
        assertTrue("${texts(c)}", texts(c).none { it.endsWith("%") })
        charge("20")
        idle()
        assertTrue("${texts(c)}", "20%" in texts(c))
    }

    @Test
    fun aWaitingCardCatchesUpWithItsBatteryOnce() {
        withCharge()
        charge("64")
        val c = card(distribution)
        show(c)
        c.setViewHidden(true)
        val before = c.rendersRun
        for (p in 63 downTo 50) charge("$p")
        idle()
        assertEquals("nothing while it waits", before, c.rendersRun)
        assertTrue("64%" in texts(c))
        c.setViewHidden(false)
        idle()
        assertEquals("once as it's back", before + 1, c.rendersRun)
        assertTrue("${texts(c)}", "50%" in texts(c))
    }

    // ------------------------------------------------------------------ what they say

    @Test
    fun theCirclesSayWhereTheEnergyWent() {
        val c = card(distribution)
        show(c)
        val said = said(c)
        assertTrue("$said", said.containsAll(listOf("Solar, 9 kWh", "Grid, ← 2 kWh, → 4 kWh", "Home, 9 kWh", "Battery, ↓ 3 kWh, ↑ 1 kWh")))
    }

    @Test
    fun theSectionsBelowTwoRowsOfEnergyGaugesGetTheirCombinedHeight() {
        val sections = HaGridLayout(activity, 1, 0, 0, stretch = false)
        val gauges = HaGridLayout(activity, 2, 12, 12, stretch = true)
        val first = card("""{"type":"energy-solar-consumed-gauge"}""")
        val second = card("""{"type":"energy-self-sufficiency-gauge"}""")
        gauges.addView(first, HaGridLayout.LayoutParams(1))
        gauges.addView(View(activity), HaGridLayout.LayoutParams(1, fixedHeight = 0))
        gauges.addView(second, HaGridLayout.LayoutParams(1))
        val chart = FrameLayout(activity).apply { minimumHeight = 100; addView(View(activity)); addView(View(activity)) }
        sections.addView(card("""{"type":"energy-distribution","title":"Energy distribution"}"""), HaGridLayout.LayoutParams(1))
        sections.addView(gauges, HaGridLayout.LayoutParams(1))
        sections.addView(chart, HaGridLayout.LayoutParams(1))
        show(sections, w = 696, h = 1600)
        // The title leaves 0.2 px. Two 260.4 px rows and a 12 px gap then take 533 whole px.
        assertEquals(261, first.height)
        assertEquals(260, second.height)
        assertEquals(533, chart.top - gauges.top)
    }

    @Test
    fun theEnergyDialAndLabelStayCenteredWhenTheGridGivesThemAnOddPixel() {
        val gauge = card("""{"type":"energy-solar-consumed-gauge"}""")
        show(gauge, w = 363, h = 363)
        val dial = all(gauge).filterIsInstance<dev.glassworks.engine.vitro.cards.GaugeCanvasView>().single()
        val label = all(gauge).filterIsInstance<TextView>().single { it.isShown }
        assertEquals("center the dial and label together", Math.round((gauge.height - dial.height - 12 - label.height) / 2f),
            dial.top + (dial.parent as View).top)
    }

    @Test
    fun aGaugeWithoutItsNumbersSaysSo() {
        growth = emptyMap()
        // HA's words for each, never a blank.
        for ((type, words) in listOf(
            "energy-self-sufficiency-gauge" to "Self-sufficiency couldn't be calculated",
            "energy-solar-consumed-gauge" to "You have not produced any solar energy",
        )) {
            val c = card("""{"type": "$type"}""")
            show(c, h = 400)
            assertEquals(type, listOf(words), texts(c))
        }
    }

    @Test
    fun aGaugeForWhatTheHomeDoesntHaveTakesNoRoom() {
        // HA's cards render nothing at all: no grid to be neutral with, no solar to use, no CO2 signal to go by.
        sources = JSONArray().put(JSONObject().put("type", "gas").put("stat_energy_from", "sensor.gas"))
        for (type in listOf("energy-grid-neutrality-gauge", "energy-solar-consumed-gauge", "energy-carbon-consumed-gauge")) {
            val c = card("""{"type": "$type"}""")
            show(c, h = ViewGroup.LayoutParams.WRAP_CONTENT)
            assertEquals(type, 0f to 0, c.alpha to c.height)
        }
    }

    @Test
    fun theLowCarbonGaugeNeedsASignalWithAState() {
        dev.glassworks.engine.vitro.data.HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray().put(JSONObject().put("ei", "sensor.fossil").put("pl", "co2signal"))))
        try {
            // HA takes the first CO2 signal that has a state: one without is none, after a short wait for it.
            val without = card("""{"type": "energy-carbon-consumed-gauge", "collection_key": "energy_a"}""")
            show(without, h = 400)
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(4))
            assertEquals(0f, without.alpha)
            // One that goes while the card shows leaves HA's warning in its place.
            ctx.store.putLocal(EntityState("sensor.fossil", "40", mapOf("unit_of_measurement" to "%")))
            val c = card("""{"type": "energy-carbon-consumed-gauge", "collection_key": "energy_b"}""")
            show(c, h = ViewGroup.LayoutParams.WRAP_CONTENT)
            assertTrue((c as EnergyGaugeCardView).exactHeightPx.isFinite())
            assertTrue("${texts(c)}", "Low-carbon electricity consumed" in texts(c))
            ctx.store.resetSnapshot(this)
            ctx.store.markSnapshot(setOf("sensor.fossil"), this)
            ctx.store.applyCompressedEvent(JSONObject().put("r", JSONArray().put("sensor.fossil")))
            idle()
            assertEquals(1f, c.alpha)
            assertTrue(c.exactHeightPx.isNaN())
            assertTrue("${texts(c)}", c.entityNotFoundView != null && "Low-carbon electricity consumed" !in texts(c))
        } finally {
            dev.glassworks.engine.vitro.data.HaDisplay.reset()
        }
    }

    @Test
    fun aGaugesInformationButtonExplainsIt() {
        val c = card("""{"type": "energy-self-sufficiency-gauge"}""")
        show(c, h = 400)
        val info = all(c).single { it.isShown && it.isClickable && it.contentDescription != null }
        info.performClick()
        idle()
        val tip = shadowOf(activity.application).latestPopupWindow
        assertTrue(tip.isShowing)
        assertEquals(info.contentDescription.toString(), (tip.contentView as TextView).text.toString())
        // Again: it goes. And it goes with its card.
        info.performClick()
        idle()
        assertFalse(tip.isShowing)
        info.performClick()
        idle()
        val next = shadowOf(activity.application).latestPopupWindow
        (c.parent as View).visibility = View.GONE
        idle()
        assertFalse(next.isShowing)
    }

    @Test
    fun theExplanationIsWhereTheresRoomForIt() {
        // 236 px of words and 22 px between: left of the button, or right of one near the left edge.
        assertEquals(800 - 354 - 33, EnergyTip.left(button = 800, buttonWidth = 36, width = 354, gap = 33, screen = 1500))
        assertEquals(100 + 36 + 33, EnergyTip.left(button = 100, buttonWidth = 36, width = 354, gap = 33, screen = 1500))
        // Neither: the side with more of it, kept on the screen.
        assertEquals(0, EnergyTip.left(button = 260, buttonWidth = 36, width = 354, gap = 33, screen = 480))
        assertEquals(480 - 354, EnergyTip.left(button = 150, buttonWidth = 36, width = 354, gap = 33, screen = 480))
    }

    // ------------------------------------------------------------------ the dots

    /** The window tells its scroll listeners on its next frame, which a test has none of. */
    private fun scrolled(v: View) = org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(v.viewTreeObserver, "dispatchOnScrollChanged")

    private fun flow(c: View) = all(c).filterIsInstance<EnergyFlowView>().single()

    @Test
    fun theDotsMoveOnlyWhileTheyreSeen() {
        val c = card(distribution) as EnergyDistributionCardView
        show(c)
        draw(c)
        assertTrue("on screen they run", flow(c).moving)
        c.setViewHidden(true)
        draw(c)
        assertFalse("not while the card waits", flow(c).moving)
        c.setViewHidden(false)
        draw(c)
        assertTrue("they run again", flow(c).moving)
        val parent = c.parent as ViewGroup
        parent.removeAllViews()
        assertFalse("nor once it's gone", flow(c).moving)
    }

    @Test
    fun theDotsStandWhileNobodyIsThereAndGoOnWithATouch() {
        val c = card(distribution)
        show(c)
        draw(c)
        assertTrue(flow(c).moving)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(Attention.AWAY_MS / 2))
        draw(c)
        assertTrue("somebody was there half a minute ago", flow(c).moving)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(Attention.AWAY_MS))
        draw(c)
        assertFalse("a panel nobody has touched for a minute", flow(c).moving)
        // New numbers don't bring anyone back; a touch does.
        flow(c).invalidate()
        draw(c)
        assertFalse(flow(c).moving)
        Attention.here()
        draw(c)
        assertTrue(flow(c).moving)
    }

    /** A layout that brings a card back into view isn't somebody there, as its dashboard coming back is (#3615). */
    @Test
    fun aCardThatOnlyComesBackIntoViewSaysNothingOfAnyoneThere() {
        for (config in listOf(distribution, """{"type": "custom:clock-weather-card", "entity": "weather.home"}""")) {
            val c = card(config)
            show(c)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(Attention.AWAY_MS + 1_000))
            assertTrue(Attention.away())
            c.setCulled(true)
            c.setCulled(false)
            assertEquals("the card its type says", "clock-weather" in config, c is ClockWeatherCardView)
            assertTrue("${c.javaClass.simpleName} in view again", Attention.away())
            c.setViewHidden(true)
            assertTrue("its dashboard gone", Attention.away())
            c.setViewHidden(false)
            assertFalse("and back", Attention.away())
        }
    }

    /** A card scrolled away before its dashboard went: that the dashboard is back still counts (#3626 review). */
    @Test
    fun aCardOutOfViewWhenItsDashboardWentStillSeesItComeBack() {
        fun CardSurface.out(away: Boolean) = setCulled(away)
        fun CardSurface.gone(away: Boolean) = setViewHidden(away)
        val orders = mapOf<String, CardSurface.() -> Unit>(
            "in view before the dashboard is back" to { out(true); gone(true); out(false); gone(false) },
            "in view after it" to { out(true); gone(true); gone(false); out(false) },
        )
        for (config in listOf(distribution, """{"type": "custom:clock-weather-card", "entity": "weather.home"}""")) for ((order, moves) in orders) {
            val c = card(config)
            show(c)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(Attention.AWAY_MS + 1_000))
            assertTrue(Attention.away())
            c.moves()
            assertFalse("${c.javaClass.simpleName}: $order", Attention.away())
        }
    }

    @Test
    fun aFrameOfTheDotsDrawsNothingElseAgain() {
        val c = card(distribution)
        show(c)
        draw(c)
        assertTrue("what stands still is one picture", flow(c).layered)
        val config = LovelaceParser.parseCard(JSONObject(distribution))
        val stack = LovelaceParser.parseCard(JSONObject("""{"type": "vertical-stack", "cards": [$distribution]}"""))
        assertTrue("so the card is no layer that each frame would draw again", VitroView.keepsMoving(config, activity) && VitroView.keepsMoving(stack, activity))
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        assertFalse("nothing moves: a card like any other", VitroView.keepsMoving(config, activity))
        flow(c).follow(back = true)
        assertFalse(flow(c).layered)
    }

    @Test
    fun scrolledOutOfSightTheDotsStop() {
        val c = card(distribution)
        val scroll = ScrollView(activity).apply {
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(c, LinearLayout.LayoutParams(486, 700))
                addView(View(activity), LinearLayout.LayoutParams(486, 5000))
            })
        }
        activity.setContentView(FrameLayout(activity).apply { addView(scroll, FrameLayout.LayoutParams(486, 800)) })
        idle()
        draw(c)
        assertTrue(flow(c).moving)
        scroll.scrollTo(0, 2000)
        scrolled(scroll)
        draw(c)
        assertFalse("scrolled away", flow(c).moving)
        scroll.scrollTo(0, 0)
        scrolled(scroll)
        idle()
        draw(c)
        assertTrue("scrolled back", flow(c).moving)
    }

    @Test
    fun withTheSystemsAnimationsOffThereAreNoDots() {
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        val c = card(distribution)
        show(c)
        draw(c)
        assertFalse(flow(c).moving)
    }

    @Test
    fun aHomeWithNoFlowsDrawsNoFrames() {
        growth = emptyMap()
        val c = card(distribution)
        show(c)
        draw(c)
        assertFalse(flow(c).moving)
    }
}
