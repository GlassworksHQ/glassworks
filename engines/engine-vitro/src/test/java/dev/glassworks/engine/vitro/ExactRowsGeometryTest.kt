/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ChartLegendView
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.EnergyGraphCardView
import dev.glassworks.engine.vitro.cards.EnergySourcesTableCardView
import dev.glassworks.engine.vitro.cards.EntityRowSupport
import dev.glassworks.engine.vitro.cards.FractionalColumn
import dev.glassworks.engine.vitro.cards.GeckoSnap
import dev.glassworks.engine.vitro.cards.LegendItem
import dev.glassworks.engine.vitro.cards.MoreInfoBody
import dev.glassworks.engine.vitro.cards.MoreInfoLogbookView
import dev.glassworks.engine.vitro.cards.drawnBaseline
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.energy.CompareMode
import dev.glassworks.engine.vitro.energy.EnergyData
import dev.glassworks.engine.vitro.energy.EnergyInfo
import dev.glassworks.engine.vitro.energy.EnergyPrefs
import dev.glassworks.engine.vitro.energy.StatisticValue
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.TimeZone
import org.junit.Rule

/**
 * Fractional CSS row and baseline geometry for #4767 (Energy Sources table at 1x, 4/3x, 1.5x, 2x)
 * and #4678 (More Info Activity rows at 213 dpi, 1.5x, 2.4x).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ExactRowsGeometryTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    private val now = 1_794_499_680_000L
    private val nowSec = now / 1000.0
    private val savedZone = TimeZone.getDefault()

    @Before fun setChicago() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/Chicago"))
        HaLocale.deviceZoneChanged(null)
    }

    @After fun restoreZone() {
        TimeZone.setDefault(savedZone)
        HaLocale.deviceZoneChanged(null)
    }

    private class CarrierFrameLayout(activity: Activity) : FrameLayout(activity) {
        class Params(w: Int, h: Int, override var originFractionY: Float) : LayoutParams(w, h), ExactOrigin.CarrierY
    }

    private fun ctx(activity: Activity, borderCss: Float = 1f, subscribe: (((JSONObject, Boolean) -> Unit) -> Unit)? = null): VitroCardContext {
        val store = EntityStore().apply {
            putLocal(EntityState("sensor.grid_in", "1", mapOf("friendly_name" to "Grid low tariff", "unit_of_measurement" to "kWh")))
            putLocal(EntityState("sensor.grid_out", "1", mapOf("friendly_name" to "Grid export", "unit_of_measurement" to "kWh")))
            putLocal(EntityState("sensor.solar", "1", mapOf("friendly_name" to "Roof solar", "unit_of_measurement" to "kWh")))
            putLocal(EntityState("event.front_doorbell", "2026-11-12T15:43:00+00:00", mapOf("friendly_name" to "Front Doorbell Press", "event_type" to "pressed")))
        }
        val catalog = if (borderCss == 1f) ThemeCatalog() else ThemeCatalog(
            defaultTheme = "custom", defaultDarkTheme = "custom",
            themes = mapOf("custom" to ThemeCatalog.ThemeDefinition(base = mapOf("ha-card-border-width" to "${borderCss.toInt()}px"))),
        )
        return VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(catalog, dark = true), resources = emptyList(),
            haConfig = { JSONObject().put("time_zone", "America/Chicago").put("location_name", "Home").put("currency", "USD") },
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, callWs = { _, _ -> },
            subscribeWsFresh = { _, onEvent, _ -> subscribe?.invoke(onEvent); ({}) },
            now = { now },
        )
    }

    private fun tableData(comparing: Boolean = false): EnergyData {
        val sources = JSONArray()
            .put(JSONObject().put("type", "solar").put("stat_energy_from", "sensor.solar"))
            .put(JSONObject().put("type", "grid").put("stat_energy_from", "sensor.grid_in").put("stat_energy_to", "sensor.grid_out"))
        val stats = mapOf(
            "sensor.solar" to listOf(StatisticValue(0L, 3600_000L, 4.2)),
            "sensor.grid_in" to listOf(StatisticValue(0L, 3600_000L, 3.1)),
            "sensor.grid_out" to listOf(StatisticValue(0L, 3600_000L, 0.8)),
        )
        val prev = if (comparing) stats.mapValues { (_, v) -> listOf(StatisticValue(0L, 3600_000L, v[0].change!! / 2.0)) } else null
        return EnergyData(
            start = 0L, end = 3600_000L, prefs = EnergyPrefs.parse(JSONObject().put("energy_sources", sources)),
            info = EnergyInfo(JSONObject()), stats = stats, statsMetadata = emptyMap(),
            compareMode = if (comparing) CompareMode.PREVIOUS else CompareMode.NONE, statsCompare = prev,
        )
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun baselineIn(tv: TextView, ancestor: View): Int = GeckoSnap.topIn(tv, ancestor) + tv.drawnBaseline

    private fun place(view: View, widthPx: Int) {
        view.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    @Test fun wrappedSectionLabelsKeepEachBaselineInsideItsCssLineBox() {
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("+${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val c = ctx(controller.get())
                val dp = c.dp
                // At 213 dpi the original label just fits. Use longer words to exercise wrapping at every density.
                val twoLines = if (dpi == 160) "Explicit row types" else "Living room switches"
                for ((words, narrowLines) in listOf(twoLines to 2, "Bedroom Bathroom Basement" to 3)) {
                    val column = FractionalColumn(c.context)
                    column.addView(EntityRowSupport.buildSectionRow(c, words, isFirstWithoutHeader = true))
                    column.addView(EntityRowSupport.buildSectionRow(c, words, isFirstWithoutHeader = false))
                    val labels = all(column).filterIsInstance<TextView>()
                    assertEquals(2, labels.size)
                    for (width in listOf(150, 498, 150)) {
                        place(column, Math.round(width * dp) - 2 * CardSurface.borderPx(1f, dp))
                        val count = if (width == 498) 1 else narrowLines
                        val line = 22.4f * dp
                        val firstHeight = count * line + 8f * dp
                        if (dpi == 160 && width == 150) {
                            assertEquals("first baseline at 1×", 16, baselineIn(labels.first(), column))
                        }
                        for ((i, label) in labels.withIndex()) {
                            val where = "$dpi dpi, $width px, section $i, $words, label width ${label.width}"
                            assertEquals(where, count, label.lineCount)
                            // The second label follows the first section, 8 px, a 1 px divider and 16 px.
                            val start = if (i == 0) 0f else firstHeight + 25f * dp
                            val lineAu = GeckoSnap.au(line, dp)
                            val first = GeckoSnap.au(start, dp) + GeckoSnap.baselineInLine(label.paint, lineAu, dp)
                            val layout = label.layout
                            for (j in 0 until count) {
                                val actual = baselineIn(label, column) + layout.getLineBaseline(j) - layout.getLineBaseline(0)
                                assertEquals("$where, line $j", GeckoSnap.snap(first + j * lineAu, dp), actual)
                            }
                        }
                        assertEquals("both section heights at $dpi", Math.round(2 * firstHeight + 25f * dp), column.height)
                    }
                }
            }
        }
    }

    @Test fun solarChartSnapsItsBottomFromTheStackAndTitleAtFractionalWidths() {
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("+${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val c = ctx(controller.get())
                val config = LovelaceParser.parseCard(JSONObject("{type:'energy-solar-graph',title:'Solar production'}"))
                val card = EnergyGraphCardView(c, config, EnergyGraphCardView.Kind.SOLAR)
                val cell = HaGridLayout.LayoutParams(12).apply { exactWidthCss = 497.8f }
                card.layoutParams = cell
                val chart = all(card).filterIsInstance<ChartView>().single()
                val legend = all(card).filterIsInstance<ChartLegendView>().single()
                legend.setItems(listOf(LegendItem("solar", "Roof solar", 0xFF4CAF50.toInt(), null)))
                val border = CardSurface.borderPx(1f, c.dp)
                val scale = 60.0 / GeckoSnap.perPx(c.dp)
                val width = 497.8 * c.dp
                val plot = (width - 2 * border - 32 * scale) / 2
                // theme-color-names at 1.5x: 2413.05 + 1 + 73.2 + 348.35 ends at 2835.6, snapped to 2836.
                for (fraction in listOf(0f, 0.05f, -0.4f, 0.4f)) {
                    cell.originFractionY = fraction
                    ExactOrigin.relayoutY(card)
                    place(card, Math.round(width).toInt())
                    val top = fraction + border + 48.8 * c.dp
                    val where = "$dpi dpi, fraction $fraction"
                    assertEquals("top $where", ExactOrigin.roundHalfUp(top), GeckoSnap.topIn(chart, card))
                    assertEquals("bottom $where", ExactOrigin.roundHalfUp(top + plot), GeckoSnap.topIn(chart, card) + chart.height)
                    // A stretch or a shorter fixed slot changes the space below the legend, not the plot edges.
                    val natural = card.height
                    for (height in listOf(natural + 5, natural - 5)) {
                        card.measure(
                            View.MeasureSpec.makeMeasureSpec(card.width, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
                        )
                        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
                        val row = (0 until legend.childCount).map { legend.getChildAt(it) }.first { it.visibility == View.VISIBLE }
                        // The first touch row is centered 12 + 40/2 CSS px below the plot.
                        val rowTop = top + plot + 32 * c.dp - row.height / 2.0
                        assertEquals("slot $where", height, card.height)
                        assertEquals("first legend row $where h=$height", ExactOrigin.roundHalfUp(rowTop), GeckoSnap.topIn(row, card))
                        assertEquals("plot bottom $where h=$height", ExactOrigin.roundHalfUp(top + plot), GeckoSnap.topIn(chart, card) + chart.height)
                    }
                }
            }
        }
    }

    @Test fun wideEnergyChartKeepsItsTitleInsetAndCappedHeightAboveTotals() {
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("+${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val c = ctx(controller.get())
                val config = LovelaceParser.parseCard(JSONObject("{type:'energy-usage-graph',title:'Electricity'}"))
                val card = EnergyGraphCardView(c, config, EnergyGraphCardView.Kind.USAGE)
                place(card, Math.round(800f * c.dp))
                val chart = all(card).filterIsInstance<ChartView>().single()
                val border = CardSurface.borderPx(1f, c.dp)
                // GeckoView uses 45 app units per device pixel at 213 dpi. The chart starts
                // below 20 CSS px of padding and one 28.8 px line, and ends 350 px later.
                val scale = 60.0 / Math.round(60f / c.dp)
                assertEquals("CSS height at $dpi", 350f, chart.heightCss, 0f)
                assertEquals("chart top at $dpi", border + Math.round(48.8 * c.dp).toInt(), GeckoSnap.topIn(chart, card))
                assertEquals("chart height at $dpi", Math.round(350 * scale).toInt(), chart.height)
            }
        }
    }

    @Test fun energyGraphsAboveTotalsKeepExactHeightAndBaselinesAcrossDensitiesAndBorders() {
        val cases = listOf(
            Triple("1x", 160, 1f),
            Triple("213dpi-raw", 213, 213f / 160f),
            Triple("213dpi-gecko", 213, 60f / 45f),
            Triple("1.5x", 240, 1.5f),
            Triple("2x", 320, 2f),
            Triple("420dpi-raw", 420, 2.625f),
            Triple("420dpi-gecko", 420, 60f / 23f),
        )
        for ((label, dpi, dp) in cases) {
            RuntimeEnvironment.setQualifiers("w1000dp-h1600dp-${dpi}dpi")
            for (borderCss in listOf(0f, 1f, 4f)) {
                for ((widthCss, usageTitle) in listOf(800 to "Electricity", 360 to "Electricity usage across the entire household today")) {
                    Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                        val activity = controller.get()
                        activity.resources.displayMetrics.density = dp
                        val c = ctx(activity, borderCss = borderCss)
                        val usage = EnergyGraphCardView(c, LovelaceParser.parseCard(JSONObject().put("type", "energy-usage-graph").put("title", usageTitle)), EnergyGraphCardView.Kind.USAGE)
                        val solar = EnergyGraphCardView(c, LovelaceParser.parseCard(JSONObject().put("type", "energy-solar-graph").put("title", "Solar production")), EnergyGraphCardView.Kind.SOLAR)
                        val totals = EnergySourcesTableCardView(c, LovelaceParser.parseCard(JSONObject("""{"type":"energy-sources-table","title":"Totals"}""")))
                        totals.show(tableData())

                        val grid = HaGridLayout(activity, 12, 8f * dp, 8f * dp, stretch = true)
                        grid.addView(usage, HaGridLayout.LayoutParams(12))
                        grid.addView(solar, HaGridLayout.LayoutParams(12))
                        grid.addView(totals, HaGridLayout.LayoutParams(12))
                        place(grid, ExactOrigin.roundHalfUp(widthCss * dp.toDouble()))

                        val where = "$label border=$borderCss w=$widthCss"
                        val usageExact = ExactHeight.of(usage, usage.measuredHeight)
                        val solarExact = ExactHeight.of(solar, solar.measuredHeight)
                        assertTrue("usage reports exact height ($where)", !usageExact.isNaN())
                        assertTrue("solar reports exact height ($where)", !solarExact.isNaN())

                        val border = CardSurface.borderPx(borderCss, dp)
                        val chartDp = 60f / GeckoSnap.perPx(dp)
                        val usageTitleView = all(usage).filterIsInstance<TextView>().first { it.text.toString() == usageTitle }
                        if (widthCss == 360) assertTrue("2-line title wraps ($where)", usageTitleView.lineCount >= 2)
                        val usageChart = all(usage).filterIsInstance<ChartView>().single()
                        val solarChart = all(solar).filterIsInstance<ChartView>().single()
                        val expectedUsage = 2 * border + (20.0 + usageTitleView.lineCount * 28.8 + 16.0) * dp + usageChart.heightCss * chartDp
                        val expectedSolar = 2 * border + (20.0 + 28.8 + 16.0) * dp + solarChart.heightCss * chartDp
                        assertEquals("usage exact height ($where)", expectedUsage, usageExact, 0.02)
                        assertEquals("solar exact height ($where)", expectedSolar, solarExact, 0.02)

                        val exactTotalsTop = expectedUsage + 8.0 * dp + expectedSolar + 8.0 * dp
                        assertEquals("Totals card top ($where)", ExactOrigin.roundHalfUp(exactTotalsTop), totals.top)
                        assertEquals("Totals originFractionY ($where)", ExactOrigin.fraction(exactTotalsTop), ExactOrigin.ofY(totals), 0.002f)

                        val texts = all(totals).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE && it.text.isNotEmpty() }
                        val source = texts.first { it.text.toString() == "Source" }
                        val roof = texts.first { it.text.toString() == "Roof solar" }
                        val total = texts.first { it.text.toString() == "Grid total" }
                        val line = CardSurface.borderPx(1f, dp)
                        val tableTop = ExactOrigin.ofY(totals) + border + (20.0 + 28.8) * dp
                        fun expectedBase(top: Double, box: Double, tv: TextView) =
                            GeckoSnap.centeredBaseline(GeckoSnap.au(top.toFloat(), dp), GeckoSnap.au(box.toFloat(), dp), GeckoSnap.lineAu(tv.paint, dp), tv.paint, dp)
                        assertEquals("Source baseline ($where)", expectedBase(tableTop, 56.0 * dp - line, source), baselineIn(source, totals))
                        assertEquals("Roof solar baseline ($where)", expectedBase(tableTop + 56.0 * dp, 52.0 * dp - line, roof), baselineIn(roof, totals))
                        assertEquals("Grid total baseline ($where)", expectedBase(tableTop + 56.0 * dp + 4 * 52.0 * dp + line, 52.0 * dp - line, total), baselineIn(total, totals))
                    }
                }
            }
        }
    }

    @Test fun touchChartLegendAtFourThirdsAlignsDrawnRowsWithExactHeight() {
        // #4767 review #4: twelve 40 CSS px touch rows at 4/3x are 12 * 40 * 4/3 = 640 px (+ 16 px top
        // padding = 656 px). Rounding each row to 53 px drew 636 px while exactHeightPx reported 640+16.
        val dp = 60f / 45f
        RuntimeEnvironment.setQualifiers("w400dp-h1200dp-213dpi")
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            activity.resources.displayMetrics.density = dp
            val base = ctx(activity)
            assertTrue("default session is touch", base.touch)
            val legend = ChartLegendView(base).apply { expanded = true }
            legend.setItems((1..12).map { i -> LegendItem("s$i", "Very long sensor label number $i", 0xFF4CAF50.toInt(), null) })
            place(legend, ExactOrigin.roundHalfUp(180.0 * dp))
            assertEquals("12 touch rows + Less chip + 12 CSS px top pad reported", 688f, legend.exactHeightPx, 0.01f)
            assertEquals("measured height matches exact height", 688, legend.measuredHeight)
            val visibleRows = (0 until legend.childCount).map { legend.getChildAt(it) }.filter { it.visibility == View.VISIBLE }
            assertEquals("12 entry rows + Less chip row drawn", 13, visibleRows.size)
            assertEquals("last row bottom matches exact height (not 4 px short)", 688, visibleRows.last().bottom)
            assertEquals("12 touch rows vertical span (640 px, not 636)", 640, visibleRows[11].bottom - visibleRows.first().top)
        }
    }

    @Test fun energySourcesTableAt1xHalfOriginMatchesGeckoBaselinesWithoutTwoPixelDrift() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val c = ctx(activity)
            val dp = c.dp
            assertEquals(1f, dp, 0.001f)
            val card = EnergySourcesTableCardView(c, LovelaceParser.parseCard(JSONObject("""{"type":"energy-sources-table","title":"Totals"}""")))
            val host = CarrierFrameLayout(activity)
            val lp = CarrierFrameLayout.Params(MATCH_PARENT, WRAP_CONTENT, -0.5f)
            host.addView(card, lp)
            card.show(tableData())
            place(host, 600)

            val border = CardSurface.borderPx(1f, dp)
            // Title (20 + 28.8 = 48.8) + header (56) + 5 rows (solar, solar total, grid in, grid out, grid total), plus 2 borders.
            assertEquals(border * 2 + 48.8 + 56.0 + 5 * 52.0, ExactHeight.of(card, card.measuredHeight), 0.01)

            val texts = all(card).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE && it.text.isNotEmpty() }
            val source = texts.first { it.text.toString() == "Source" }
            val roof = texts.first { it.text.toString() == "Roof solar" }
            val total = texts.first { it.text.toString() == "Grid total" }

            fun expectedBaseline(exactTop: Double, boxH: Double, tv: TextView): Int {
                val topAu = GeckoSnap.au(exactTop.toFloat(), dp)
                val boxAu = GeckoSnap.au(boxH.toFloat(), dp)
                return GeckoSnap.centeredBaseline(topAu, boxAu, GeckoSnap.lineAu(tv.paint, dp), tv.paint, dp)
            }
            val tableTop = -0.5 + border + 48.8
            assertEquals("Source baseline at 1x, -0.5 origin", expectedBaseline(tableTop, 56.0 - border, source), baselineIn(source, card))
            assertEquals("Roof solar baseline at 1x, -0.5 origin", expectedBaseline(tableTop + 56.0, 52.0 - border, roof), baselineIn(roof, card))
            // Grid total is last row: top border (over=true), no bottom border (under=false).
            assertEquals("Grid total baseline at 1x, -0.5 origin", expectedBaseline(tableTop + 56.0 + 4 * 52.0 + border, 52.0 - border, total), baselineIn(total, card))

            // Changing originFractionY via layOutFromOriginY updates row baselines cleanly.
            lp.originFractionY = 0f
            card.layOutFromOriginY()
            val wholeTop = border + 48.8
            assertEquals("Source baseline at 1x, 0 origin", expectedBaseline(wholeTop, 56.0 - border, source), baselineIn(source, card))
            assertEquals("Roof solar baseline at 1x, 0 origin", expectedBaseline(wholeTop + 56.0, 52.0 - border, roof), baselineIn(roof, card))
        }
    }

    @Test @Config(qualifiers = "w1000dp-h900dp-hdpi")
    fun energySourcesTableAt15xComparingCentersBothLinesExactly() {
        verifyEnergyTableDensity(comparing = true)
    }

    @Test @Config(qualifiers = "w1000dp-h900dp-213dpi")
    fun energySourcesTableAt213dpiCentersRowsExactly() {
        verifyEnergyTableDensity(comparing = false)
    }

    @Test @Config(qualifiers = "w1000dp-h900dp-xhdpi")
    fun energySourcesTableAt2xCentersRowsExactly() {
        verifyEnergyTableDensity(comparing = false)
    }

    private fun verifyEnergyTableDensity(comparing: Boolean) {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val c = ctx(activity)
            val dp = c.dp
            val card = EnergySourcesTableCardView(c, LovelaceParser.parseCard(JSONObject("""{"type":"energy-sources-table","title":"Totals"}""")))
            val host = CarrierFrameLayout(activity)
            host.addView(card, CarrierFrameLayout.Params(MATCH_PARENT, WRAP_CONTENT, 0f))
            card.show(tableData(comparing = comparing))
            place(host, (600 * dp).toInt())

            val border = CardSurface.borderPx(1f, dp)
            val texts = all(card).filterIsInstance<TextView>().filter { it.visibility == View.VISIBLE && it.text.isNotEmpty() }
            val source = texts.first { it.text.toString() == "Source" }
            val roof = texts.first { it.text.toString() == "Roof solar" }

            val tableTop = border + (20.0 + 24.0 * 1.2) * dp
            val headerRow = source.parent as View
            val headerExact = ExactHeight.of(headerRow, headerRow.measuredHeight)
            assertTrue("header reports exact height", !headerExact.isNaN())
            assertEquals(
                GeckoSnap.centeredBaseline(GeckoSnap.au(tableTop.toFloat(), dp), GeckoSnap.au((headerExact - border).toFloat(), dp), GeckoSnap.lineAu(source.paint, dp), source.paint, dp),
                baselineIn(source, card),
            )
            val row0Top = tableTop + headerExact
            assertEquals(
                GeckoSnap.centeredBaseline(GeckoSnap.au(row0Top.toFloat(), dp), GeckoSnap.au((52.0 * dp - border).toFloat(), dp), GeckoSnap.lineAu(roof.paint, dp), roof.paint, dp),
                baselineIn(roof, card),
            )
        }
    }

    @Test @Config(qualifiers = "w1000dp-h900dp-213dpi")
    fun moreInfoActivityAt213dpiMatchesGeckoBaselinesForDateValueAndTime() {
        verifyMoreInfoActivityDensity()
    }

    @Test @Config(qualifiers = "w1000dp-h900dp-hdpi")
    fun moreInfoActivityAt15xMatchesGeckoBaselinesForDateValueAndTime() {
        verifyMoreInfoActivityDensity()
    }

    @Test @Config(qualifiers = "w1000dp-h900dp-384dpi")
    fun moreInfoActivityAt24xMatchesGeckoBaselinesForDateValueAndTime() {
        verifyMoreInfoActivityDensity()
    }

    @Test fun activityKeepsTheInlineTrackAndTheValueInsideItAcrossDensities() {
        val panelScales = listOf(160, 213, 240, 280, 320, 360, 420, 480, 520, 560).map { it / 160f }
        for (dp in panelScales + listOf(1.33f, 4f / 3f)) {
            val dpi = Math.round(dp * 160)
            RuntimeEnvironment.setQualifiers("+${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val activity = controller.get()
                var emit: ((JSONObject, Boolean) -> Unit)? = null
                // App zoom also allows scales between Android's integer densities.
                activity.resources.displayMetrics.density = dp
                val c = ctx(activity) { emit = it }
                assertEquals(dp, c.dp, 0.001f)
                val logbook = MoreInfoLogbookView(c, "sensor.laundry", false, { _, _ -> }, {})
                val body = MoreInfoBody(c)
                body.addView(logbook, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                activity.setContentView(body)
                val events = JSONArray()
                val thai = "พร้อมใช้งาน"
                // The stream sends oldest first. The list puts the newest entry at the top.
                for (minutesAgo in 6 downTo 1) {
                    events.put(JSONObject().put("entity_id", "sensor.laundry")
                        .put("state", if (minutesAgo == 1) thai else "Waiting for the rinse cycle to start")
                        .put("when", nowSec - minutesAgo * 60))
                }
                emit!!.invoke(JSONObject().put("events", events), true)
                ShadowLooper.idleMainLooper()
                place(body, Math.round(500f * dp))

                // HA: 32 + 8 heading, 8 + 8 + 22.4 date, then six 40px tracks including dividers.
                assertEquals("uncapped at $dp", Math.round(318.4f * dp), logbook.measuredHeight)
                // Thai uses a taller fallback font. Its single line still fits the 40px track.
                val first = logbook.rows.first().first
                val fallback = all(first).filterIsInstance<TextView>().single { it.text.toString() == thai }
                assertEquals("Thai lines at $dp", 1, fallback.lineCount)
                assertEquals("Thai row at $dp", Math.round(118.4f * dp) - Math.round(78.4f * dp), first.height)
                val third = logbook.rows[2].first
                assertEquals("third row at $dp", Math.round(158.4f * dp), GeckoSnap.topIn(third, logbook))
                assertEquals("third row end at $dp", Math.round(198.4f * dp), GeckoSnap.topIn(third, logbook) + third.height)
                val value = all(third).filterIsInstance<TextView>().first()
                // On S1 the sheet ends 9.6 CSS px into the third row. The preceding blank leading
                // belongs to the line box, outside the actual text run.
                val top = GeckoSnap.topIn(value, logbook) + value.totalPaddingTop
                assertTrue("third value at $dp starts at $top", top >= Math.round(168f * dp))

                logbook.setHeightCap(true)
                place(body, Math.round(500f * dp))
                assertEquals("capped at $dp", Math.round(290f * dp), logbook.measuredHeight)
                val viewport = all(logbook).filterIsInstance<ScrollView>().single()
                assertEquals("scroll edge at $dp", logbook.height, GeckoSnap.topIn(viewport, logbook) + viewport.height)

                // A narrow column still stacks full 1.6em lines, with the divider inside the track.
                place(body, Math.round(282f * dp))
                assertTrue("value wraps at $dp, width=${value.width}", value.lineCount > 1)
                val wrapped = value.lineCount * 22.4f * dp + CardSurface.borderPx(1f, dp)
                assertEquals("wrapped value at $dp", wrapped, third.height.toFloat(), 1f)
            }
        }
    }

    private fun verifyMoreInfoActivityDensity() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            var emit: ((JSONObject, Boolean) -> Unit)? = null
            val c = ctx(activity) { emit = it }
            val dp = c.dp
            val logbook = MoreInfoLogbookView(c, "event.front_doorbell", capped = false, onEntry = { _, _ -> }, onShowMore = {})
            val body = MoreInfoBody(c)
            body.addView(logbook, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            activity.setContentView(body)
            val events = JSONArray()
                .put(JSONObject().put("entity_id", "event.front_doorbell").put("state", "2026-11-12T15:43:00+00:00").put("when", nowSec - 1500))
                .put(JSONObject().put("entity_id", "event.front_doorbell").put("state", "2026-11-12T10:08:00+00:00").put("when", nowSec - 21600))
            emit!!.invoke(JSONObject().put("events", events).put("start_time", nowSec - 86_400).put("end_time", nowSec), false)
            ShadowLooper.idleMainLooper()

            val border = CardSurface.borderPx(1f, dp)
            for (bodyStart in listOf(0f, 0.3f, -0.4f)) {
                body.startAt(bodyStart / dp)
                place(body, (500 * dp).toInt())

                val exactListTop = ExactOrigin.fraction(bodyStart.toDouble()) + 40.0 * dp
                val dateH = (16.0 + 14.0 * 1.6) * dp
                val rowH = 40.0 * dp
                assertEquals(40.0 * dp + dateH + 2 * rowH, ExactHeight.of(logbook, logbook.measuredHeight), 0.05)

                val allViews = all(logbook).filterIsInstance<TextView>().filter { it.isShown && it.text.isNotEmpty() }
                val today = allViews.first { it.text.toString().startsWith("Today · ") }
                val primaries = allViews.filter { it.text.toString().contains("detected", ignoreCase = true) }
                assertEquals("two activity rows", 2, primaries.size)
                val row0 = logbook.rows[0].first
                val row1 = logbook.rows[1].first
                val time0 = all(row0).filterIsInstance<TextView>().last()
                val time1 = all(row1).filterIsInstance<TextView>().last()

                // Today header baseline from exact list top.
                val dateBaseline = GeckoSnap.snap(
                    GeckoSnap.au((exactListTop + 16.0 * dp).toFloat(), dp) + GeckoSnap.baselineInLine(today.paint, GeckoSnap.lineAu(today.paint, dp), dp),
                    dp,
                )
                assertEquals("Today baseline (start=$bodyStart)", dateBaseline, baselineIn(today, body))

                // Row 0 (has bottom border) and Row 1 (last of day, no bottom border).
                val row0Top = exactListTop + dateH
                val row1Top = row0Top + rowH
                assertEquals(
                    "Row 0 primary (start=$bodyStart)",
                    GeckoSnap.centeredBaseline(GeckoSnap.au(row0Top.toFloat(), dp), GeckoSnap.au((rowH - border).toFloat(), dp), GeckoSnap.lineAu(primaries[0].paint, dp), primaries[0].paint, dp),
                    baselineIn(primaries[0], body),
                )
                assertEquals(
                    "Row 0 time (start=$bodyStart)",
                    GeckoSnap.centeredBaseline(GeckoSnap.au(row0Top.toFloat(), dp), GeckoSnap.au((rowH - border).toFloat(), dp), GeckoSnap.au(time0.textSize, dp), time0.paint, dp),
                    baselineIn(time0, body),
                )
                assertEquals(
                    "Row 1 primary (start=$bodyStart)",
                    GeckoSnap.centeredBaseline(GeckoSnap.au(row1Top.toFloat(), dp), GeckoSnap.au(rowH.toFloat(), dp), GeckoSnap.lineAu(primaries[1].paint, dp), primaries[1].paint, dp),
                    baselineIn(primaries[1], body),
                )
                assertEquals(
                    "Row 1 time (start=$bodyStart)",
                    GeckoSnap.centeredBaseline(GeckoSnap.au(row1Top.toFloat(), dp), GeckoSnap.au(rowH.toFloat(), dp), GeckoSnap.au(time1.textSize, dp), time1.paint, dp),
                    baselineIn(time1, body),
                )
            }
        }
    }
}
