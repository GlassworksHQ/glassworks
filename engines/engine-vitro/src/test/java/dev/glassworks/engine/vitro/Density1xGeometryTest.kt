/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ChartLegendView
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.cards.EnergyChart
import dev.glassworks.engine.vitro.cards.EnergyGraphCardView
import dev.glassworks.engine.vitro.cards.LegendItem
import dev.glassworks.engine.vitro.cards.LightCardView
import dev.glassworks.engine.vitro.cards.MeteoconView
import dev.glassworks.engine.vitro.cards.StatisticsBarChart
import dev.glassworks.engine.vitro.cards.gaugeExactHeightPx
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.energy.EnergyAxis
import dev.glassworks.engine.vitro.energy.EnergyColor
import dev.glassworks.engine.vitro.energy.EnergyPoint
import dev.glassworks.engine.vitro.energy.EnergySeries
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.panels.TargetPickerItems
import dev.glassworks.engine.vitro.panels.TargetPickerView
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.VitroCardContext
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Multi-density geometry checks for #4908 across all 10 Android densities (160, 213, 240, 280, 320, 360, 420,
 * 480, 520, 560 dpi) with fixed GeckoView-measured assertions at 1x (160 dpi) and 1.5x (240 dpi):
 * - Energy bar charts keep HA's `8:00 AM` / `4:00 PM` labels at w324 1x and 1.5x and quantize glyph widths to
 *   GeckoView's app-unit step (`round(60 / dp)`) at every density without overlap or clipping.
 * - History TargetPickerView 2-line rows stack with GeckoView's line box + fractional origin (`37` at 1x, `54` at 1.5x;
 *   at every density: second line starts at `round(primaryH)`, row text height = `round(primaryH + secondaryH)`, nothing clips).
 * - GaugeCard `exactHeightPx` uses FreeType outward `ceil` ascent/descent across 0/1/4 px borders, and LightCard rounds
 *   its 26.88 px lines so `"Hall"` sits at HA's baseline at 1x/1.5x and never clips across all 10 densities.
 * - MeteoconView header scale follows `!besideHeader` even when a 98:96 box rounds square (`41 x 41` at w150 1x).
 * - ChartLegendView entries clip at the padding box (`clipToPadding = false`), matching CSS `overflow: hidden`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Density1xGeometryTest {
    private val prevTz = TimeZone.getDefault()
    private val prevLoc = HaLocale.current
    private val left = graphWorkLeft()

    private val allDpis = listOf(160, 213, 240, 280, 320, 360, 420, 480, 520, 560)

    @Before
    fun setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        HaLocale.deviceZoneChanged(null)
        HaLocale.set(FrontendLocale(language = "en", timeFormat = "12"), notify = false)
    }

    @After
    fun tearDown() {
        HaLocale.set(prevLoc, notify = false)
        TimeZone.setDefault(prevTz)
        HaLocale.deviceZoneChanged(null)
    }

    private fun cardContext(
        qualifiers: String,
        store: EntityStore = EntityStore(),
        now: Long = Instant.parse("2026-11-12T16:08:00Z").toEpochMilli(),
        callWs: (JSONObject, (Boolean, Any?, JSONObject?) -> Unit) -> Unit = { _, done -> done(false, null, null) },
    ): Pair<Activity, VitroCardContext> {
        RuntimeEnvironment.setQualifiers(qualifiers)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val ctx = VitroCardContext(
            context = activity, haBase = FakeHaServer.BASE, store = store,
            theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
            haConfig = { JSONObject().put("time_zone", "UTC").put("location_name", "Home").put("currency", "USD") },
            accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} }, callWs = callWs, now = { now },
        )
        return activity to ctx
    }

    private fun all(v: View): List<View> =
        listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    private fun topIn(child: View, ancestor: View): Int {
        var y = 0
        var c: View = child
        while (c !== ancestor) {
            y += c.top
            c = c.parent as View
        }
        return y
    }

    @Test
    fun timeLabelWordsDoNotKernAcrossSpaces() {
        // GeckoView canvas.measureText, 12px Roboto at 60 and 40 app units per CSS pixel.
        assertEquals(2651f / 60, ChartView.width("4:00 PM", density = 1f), 0.001f)
        assertEquals(1767f / 40, ChartView.width("4:00 PM", density = 1.5f), 0.001f)
        assertEquals(2557f / 60, ChartView.width("12 Tage", density = 1f), 0.001f)
        assertEquals(1705f / 40, ChartView.width("12 Tage", density = 1.5f), 0.001f)
        for (dpi in allDpis) {
            val dp = dpi / 160f
            fun width(s: String) = ChartView.width(s, density = dp)
            for (label in listOf("4:00 PM", "12 Tage")) {
                val (first, second) = label.split(' ')
                assertEquals("$label at $dpi dpi", width(first) + width(" ") + width(second), width(label), 0.001f)
            }
        }
    }

    @Test
    fun statisticsBarsMeasureBothAxesAtTheCanvasDensity() {
        // statistics-graph-bars-energy, w324. At 1x the first pair overlaps by 0.005px
        // after ECharts' tolerance. That changes which hours survive the second pass.
        val start = Instant.parse("2026-11-12T00:00:00Z").toEpochMilli()
        val hour = 3_600_000L
        val bars = StatisticsBarChart.Bars(
            DoubleArray(24) { start + (it + 0.5) * hour }, DoubleArray(24) { (it % 5 + 1) / 10.0 }, Color.BLUE, Color.BLUE,
        )
        val chart = StatisticsBarChart(listOf(bars), start, start + 23 * hour + hour / 2, "kWh", 23.5 * 60)
        for (dpi in allDpis) {
            val (_, ctx) = cardContext("w1000dp-h900dp-${dpi}dpi")
            val dp = ctx.dp
            val width = 324f - 32f - 2f * CardSurface.borderPx(1f, dp) / dp
            val scene = chart.scene(width, 200f, ctx)
            val times = scene.texts.filter { it.align == Paint.Align.CENTER }
            if (dpi == 160) {
                assertEquals(listOf("8:00 AM", "4:00 PM"), times.map { it.text })
                assertEquals(118.99f, times.first().x, 0.02f)
            }
            val values = scene.texts.filter { it.align == Paint.Align.RIGHT }
            val widest = values.maxOf { ChartView.width(it.text, density = dp) }
            // 1px grid inset, 3px text margin and 8px label gap.
            assertEquals("$dpi dpi", 12f + widest, scene.plot!!.left, 0.001f)
            assertTrue("$dpi dpi", times.size >= 2)
            var right = 0f
            for (label in times) {
                val half = ChartView.width(label.text, bold = label.bold, density = dp) / 2f
                assertTrue("$dpi dpi ${label.text}", label.x - half >= right && label.x + half <= width)
                right = label.x + half
            }
        }
    }

    @Test
    fun energyBarChartKeepsHaTimeLabelsAt1x15xAndAllDensities() {
        // Verified against GeckoView canvas measureText at 1.0x (au=60) and 1.5x (au=40).
        assertEquals(38.0f, ChartView.width("Nov 12", 12f, bold = true, density = 1.0f), 0.02f)
        assertEquals(2667f / 60f, ChartView.width("4:00 AM", 12f, bold = false, density = 1.0f), 0.02f)
        assertEquals(1777f / 40f, ChartView.width("4:00 AM", 12f, bold = false, density = 1.5f), 0.02f)

        val start = Instant.parse("2026-11-12T00:00:00Z").toEpochMilli()
        val end = Instant.parse("2026-11-12T23:30:00Z").toEpochMilli()
        val points = (0 until 24).map { h -> EnergyPoint(start + h * 3_600_000L + 1_800_000L, (h % 5 + 1).toDouble()) }
        val chart = EnergyChart(
            listOf(EnergySeries("s1", "Water", "water", EnergyColor("energy-water-color"), compare = false, points = points)),
            EnergyAxis(start, end, null),
            "L",
        )
        // Fixed GeckoView expectations at w324: 290 CSS px at 1x, 291 CSS px at 1.5x.
        assertEquals(listOf("8:00 AM", "4:00 PM"), chart.Layout(290f, 200f, 1.0f).timeLabels.map { it.text })
        assertEquals(listOf("8:00 AM", "4:00 PM"), chart.Layout(291f, 200f, 1.5f).timeLabels.map { it.text })

        // Across all 10 densities: glyph widths quantize to appUnitsPerDevPx(dp) and labels never overlap or clip.
        for (dpi in allDpis) {
            val dp = dpi / 160f
            val au = GeckoTextCut.appUnitsPerDevPx(dp)
            for ((label, bold) in listOf("Nov 12" to true, "4:00 AM" to false, "12:00 PM" to false, "4:00 PM" to false)) {
                val quantized = ChartView.width(label, 12f, bold = bold, density = dp)
                val linear = ChartView.width(label, 12f, bold = bold, density = 0f)
                val ticks = quantized * au
                assertEquals("$dpi dpi '$label' is exact multiple of 1/$au CSS px", ticks.roundToInt().toFloat(), ticks, 1e-3f)
                assertTrue("$dpi dpi '$label' stays close to linear width", abs(quantized - linear) < 0.25f)
            }
            val borderCss = CardSurface.borderPx(1f, dp) * 2f / dp
            val innerCss = 324f - borderCss - 32f
            val labels = chart.Layout(innerCss, 200f, dp).timeLabels
            assertTrue("$dpi dpi has visible time labels", labels.size >= 2)
            for (l in labels) {
                assertTrue("$dpi dpi '${l.text}' left >= 0", l.left >= -0.01)
                assertTrue("$dpi dpi '${l.text}' right <= $innerCss", l.right <= innerCss + 0.01)
            }
            for (i in 0 until labels.lastIndex) {
                assertTrue("$dpi dpi '${labels[i].text}' and '${labels[i + 1].text}' do not overlap", labels[i].right <= labels[i + 1].left)
            }
        }

        // End-to-end EnergyGraphCardView at w324 for both 1x and 1.5x.
        for ((qualifiers, cardWidthPx) in listOf("w1000dp-h900dp-mdpi" to 324, "w1000dp-h900dp-hdpi" to 486)) {
            val store = EntityStore().apply {
                putLocal(EntityState("sensor.water", "5", mapOf("friendly_name" to "Water", "unit_of_measurement" to "L")))
            }
            val stats = JSONObject().put(
                "sensor.water",
                JSONArray((0 until 12).map { h ->
                    JSONObject()
                        .put("start", start + h * 3_600_000L)
                        .put("end", start + (h + 1) * 3_600_000L)
                        .put("change", (h % 4 + 1).toDouble())
                }),
            )
            val (act, ctx) = cardContext(qualifiers, store = store) { msg, done ->
                when (msg.getString("type")) {
                    "energy/get_prefs" -> done(
                        true,
                        JSONObject()
                            .put("energy_sources", JSONArray().put(JSONObject().put("type", "water").put("stat_energy_from", "sensor.water")))
                            .put("device_consumption", JSONArray())
                            .put("device_consumption_water", JSONArray())
                            .put("device_consumption_gas", JSONArray()),
                        null,
                    )
                    "energy/info" -> done(true, JSONObject().put("cost_sensors", JSONObject()).put("solar_forecast_domains", JSONArray()), null)
                    "recorder/get_statistics_metadata" -> done(
                        true,
                        JSONArray().put(JSONObject().put("statistic_id", "sensor.water").put("statistics_unit_of_measurement", "L")),
                        null,
                    )
                    "recorder/statistics_during_period" -> done(true, stats, null)
                    else -> done(false, null, null)
                }
            }
            val card = EnergyGraphCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"energy-water-graph"}""")), EnergyGraphCardView.Kind.WATER)
            act.setContentView(LinearLayout(act).apply { addView(card, LinearLayout.LayoutParams(cardWidthPx, ViewGroup.LayoutParams.WRAP_CONTENT)) })
            awaitGraphWork(left)
            repeat(4) { shadowOf(Looper.getMainLooper()).idle() }
            val chartView = all(card).filterIsInstance<ChartView>().single()
            val xTexts = chartView.builtScene!!.texts.filter { it.align == android.graphics.Paint.Align.CENTER }.map { it.text }
            assertEquals("w324 energy labels ($qualifiers)", listOf("8:00 AM", "4:00 PM"), xTexts)
            awaitGraphWork(left)
        }
    }

    @Test
    fun targetPickerSecondaryLineMatchesGeckoViewAcrossAllTenDensities() {
        val areas = JSONObject().put("hall", JSONObject().put("area_id", "hall").put("name", "Hall"))
        val devices = JSONObject().put("dev1", JSONObject().put("id", "dev1").put("name", "Porch").put("area_id", "hall"))
        val inputs = TargetPickerItems.Inputs(
            states = emptyMap(),
            entities = JSONObject(),
            devices = devices,
            areas = areas,
            floors = JSONObject(),
            labels = JSONArray(),
            configEntryDomains = emptyMap(),
            localize = { k, _ -> k },
        )
        // Fixed GeckoView-measured expectations at 1x and 1.5x.
        val fixedGecko = mapOf(160 to (42 to 37), 240 to (62 to 54))

        for (dpi in allDpis) {
            val (act, ctx) = cardContext("w1000dp-h900dp-${dpi}dpi")
            val dp = ctx.dp
            val picker = TargetPickerView(ctx, sheet = true, anchor = null, inputs = { inputs }, onPick = { _, _ -> }, onClose = {})
            act.setContentView(picker)
            shadowOf(Looper.getMainLooper()).idle()
            picker.measure(
                View.MeasureSpec.makeMeasureSpec((600 * dp).roundToInt(), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec((400 * dp).roundToInt(), View.MeasureSpec.EXACTLY),
            )
            picker.layout(0, 0, picker.measuredWidth, picker.measuredHeight)
            shadowOf(Looper.getMainLooper()).idle()
            val row = all(picker).single { it.contentDescription == "Porch" } as ViewGroup
            val primary = all(row).filterIsInstance<TextView>().single { it.text.toString() == "Porch" }
            val secondary = all(row).filterIsInstance<TextView>().single { it.text.toString() == "Hall" }
            val texts = secondary.parent as ViewGroup

            val primaryExact = 14f * 1.6f * dp
            val secondaryExact = 12f * 1.6f * dp
            val expectedSum = (primaryExact + secondaryExact).roundToInt()
            assertEquals("$dpi dpi primary height = round(exact primary)", primaryExact.roundToInt(), primary.height)
            assertEquals("$dpi dpi secondary starts at round(exact bottom of first)", primaryExact.roundToInt(), secondary.top)
            assertEquals("$dpi dpi row text stack height = round(exact sum)", expectedSum, texts.height)
            // Secondary baseline snaps from exact cumulative primaryH + GeckoView split.
            val fm = secondary.paint.fontMetrics
            val secAbove = CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, secondary.textSize, secondaryExact)
            val expectedSecBase = floor(primaryExact + secAbove + 0.5f).toInt()
            assertEquals("$dpi dpi secondary baseline follows GeckoView cumulative snap", expectedSecBase, secondary.top + secondary.baseline)
            // Nothing clips vertically inside the text box or row.
            assertTrue("$dpi dpi primary unclipped", primary.bottom <= texts.height)
            assertTrue("$dpi dpi secondary unclipped", secondary.bottom <= texts.height && secondary.top + secondary.baseline <= texts.height)
            assertTrue("$dpi dpi texts fit inside row", texts.bottom <= row.height)

            fixedGecko[dpi]?.let { (wantH, wantBase) ->
                assertEquals("$dpi dpi fixed GeckoView texts height", wantH, texts.height)
                assertEquals("$dpi dpi fixed GeckoView secondary baseline", wantBase, secondary.top + secondary.baseline)
            }
        }
    }

    @Test
    fun gaugeAndLightCardGeometryMatchGeckoViewAcrossAllTenDensities() {
        // Fixed GeckoView expectations at 1x and 1.5x.
        val gauge1x = gaugeExactHeightPx(244.9f, 2, 28f, 1.0f)
        assertEquals(181.0833f, gauge1x, 0.01f)
        assertEquals(442, (gauge1x + 8f + 244.9f + 8f).roundToInt())
        val gauge15x = gaugeExactHeightPx(250f * 1.5f + 24f * 1.5f + 2f, 2, 28f, 1.5f)
        assertEquals(296.05f, gauge15x, 0.05f)

        val fixedLight = mapOf(
            160 to Triple(27, 264, 239),
            240 to Triple(40, 395, 358),
        )

        for (dpi in allDpis) {
            val (_, ctx) = cardContext("w1000dp-h900dp-${dpi}dpi")
            val dp = ctx.dp
            assertEquals("actual density at $dpi dpi", dpi / 160f, dp, 0.0001f)

            // Gauge height across borders 0, 1, 4 CSS px at every density.
            val innerW = 245f * dp
            val b0 = CardSurface.borderPx(0f, dp) * 2
            val b1 = CardSurface.borderPx(1f, dp) * 2
            val b4 = CardSurface.borderPx(4f, dp) * 2
            val h0 = gaugeExactHeightPx(innerW + b0, b0, 28f, dp)
            val h1 = gaugeExactHeightPx(innerW + b1, b1, 28f, dp)
            val h4 = gaugeExactHeightPx(innerW + b4, b4, 28f, dp)
            assertEquals("$dpi dpi gauge 1px border adds exact borderPx", h0 + b1, h1, 0.01f)
            assertEquals("$dpi dpi gauge 4px border adds exact borderPx", h0 + b4, h4, 0.01f)
            // Verify FreeType outward ceil matches CssLineBoxSpan.normalLine formula for underSvg.
            val ascent = ceil(1900f / 2048f * 14 * dp - 1f / 64f).toInt()
            val descent = ceil(500f / 2048f * 14 * dp - 1f / 64f).toInt()
            val expectedUnderSvg = (1.6f * 14 * dp - ascent - descent) / 2 + descent
            val expectedGauge = floor(minOf(245.0 - 24.0, 250.0) * 0.55 * 60 + 1e-3) / 60
            val expectedH0 = ((expectedGauge + 24.0 + 28.0) * dp).toFloat() + expectedUnderSvg
            assertEquals("$dpi dpi gauge exact height (0px border)", expectedH0, h0, 0.01f)

            // LightCard at 245 CSS px cell width across all 10 densities.
            val store = EntityStore().apply {
                putLocal(
                    EntityState(
                        "light.hall",
                        "on",
                        mapOf("friendly_name" to "Hall", "brightness" to 128, "supported_color_modes" to listOf("brightness")),
                    ),
                )
            }
            for (scale in listOf(0.714f, 1f, 1.3f)) {
                val lightCtx = testContext(ctx.context, store, theme = ctx.theme.copy(fontScale = scale))
                val card = LightCardView(lightCtx, LovelaceParser.parseCard(JSONObject("""{"type":"light","entity":"light.hall"}""")))
                val w = (245f * dp).roundToInt()
                card.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                val h = card.exactHeightPx.roundToInt()
                card.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
                card.layout(0, 0, w, h)
                val tvs = all(card).filterIsInstance<TextView>()
                val name = tvs.single { it.text.toString() == "Hall" }
                val brightness = tvs.single { it !== name }
                val labels = name.parent as ViewGroup
                val lineExact = 1.6f * 16.8f * dp
                val lineRounded = lineExact.roundToInt()
                assertEquals("brightness font at $dpi dpi, scale $scale", 16.8f * dp, brightness.textSize, 0.01f)
                assertEquals("name font at $dpi dpi, scale $scale", 16.8f * dp, name.textSize, 0.01f)
                assertEquals("$dpi dpi scale $scale brightness height = round(26.88*dp)", lineRounded, brightness.height)
                assertEquals("$dpi dpi scale $scale name starts at round(exact bottom of first)", brightness.top + lineRounded, name.top)
                assertTrue("$dpi dpi scale $scale name height within 1 px of 26.88*dp (${name.height} vs $lineExact)", name.height in floor(lineExact).toInt()..ceil(lineExact).toInt())
                assertEquals("$dpi dpi scale $scale labels height = padding + sum of lines", labels.paddingTop + labels.paddingBottom + brightness.height + name.height, labels.height)
                assertEquals("$dpi dpi scale $scale labels end at the rounded exact sum", (2f * lineExact).roundToInt(), name.bottom - brightness.top)
                assertTrue("$dpi dpi scale $scale name unclipped inside labels", name.bottom <= labels.height)
                assertTrue("$dpi dpi scale $scale name unclipped inside card", topIn(name, card) + name.height <= card.height)
                assertTrue("$dpi dpi scale $scale Hall baseline inside card", topIn(name, card) + name.baseline < card.height)
                assertFalse("$dpi dpi scale $scale ExactHeight.of stays finite", dev.glassworks.engine.vitro.ui.ExactHeight.of(card, card.measuredHeight).isNaN())

                fixedLight[dpi]?.let { (wantBriH, wantCardH, wantHallBase) ->
                    assertEquals("$dpi dpi scale $scale fixed GeckoView brightness height", wantBriH, brightness.height)
                    assertEquals("$dpi dpi scale $scale fixed GeckoView LightCard height", wantCardH, h)
                    assertEquals("$dpi dpi scale $scale fixed GeckoView Hall baseline", wantHallBase, topIn(name, card) + name.baseline)
                }
            }
        }
    }

    @Test
    fun meteoconHeaderScalesAt1xAndAllDensities() {
        for (dpi in allDpis) {
            val (act, ctx) = cardContext("w1000dp-h900dp-${dpi}dpi")
            val side = (40.6f * ctx.dp).roundToInt()
            fun renderSpan(besideHeader: Boolean): Int {
                val v = MeteoconView(act, besideHeader = besideHeader) { true }
                v.set("fill", "partly-cloudy-day", animated = false)
                v.measure(View.MeasureSpec.makeMeasureSpec(side, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(side, View.MeasureSpec.EXACTLY))
                v.layout(0, 0, side, side)
                val bmp = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
                v.draw(Canvas(bmp))
                var minX = side
                var maxX = -1
                for (y in 0 until side) for (x in 0 until side) {
                    if (Color.alpha(bmp.getPixel(x, y)) > 32) {
                        if (x < minX) minX = x
                        if (x > maxX) maxX = x
                    }
                }
                return maxX - minX + 1
            }
            val headerSpan = renderSpan(besideHeader = false)
            val listSpan = renderSpan(besideHeader = true)
            assertTrue("$dpi dpi header icon ($headerSpan px) must scale 128/96 wider than list icon ($listSpan px) at ${side}x$side", headerSpan >= listSpan + (6 * ctx.dp).roundToInt())
        }
    }

    @Test
    fun chartLegendEntryClipsAtPaddingBoxAcrossAllDensities() {
        for (dpi in allDpis) {
            val (_, ctx) = cardContext("w1000dp-h900dp-${dpi}dpi")
            // The parity page has a fine pointer. Touch entries use a wider toggle and no padding.
            val legend = ChartLegendView(testContext(ctx.context, session = testSession(touch = false)))
            legend.setItems(listOf(LegendItem("s1", "Living room", Color.BLUE, "1,017.0 hPa")))
            // history-graph-narrow: w150, two cells, 8px gap, 1px borders and 16px padding.
            val w = (((150 - 8) / 2 - 2 * (16 + 1)) * ctx.dp).roundToInt()
            legend.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            legend.layout(0, 0, legend.measuredWidth, legend.measuredHeight)
            val entry = (0 until legend.childCount).map { legend.getChildAt(it) }.first { it is LinearLayout } as ViewGroup
            if (dpi == 160) {
                val value = all(entry).filterIsInstance<TextView>().single { it.text.startsWith("1,") }
                val bitmap = Bitmap.createBitmap(w, legend.height, Bitmap.Config.ARGB_8888)
                legend.draw(Canvas(bitmap))
                // Only the comma descends below the baseline in the visible prefix "1,".
                val baseline = topIn(value, legend) + value.baseline
                val edge = entry.right - entry.paddingRight
                assertTrue("comma ink in the right padding at w150", (edge until entry.right).any { x ->
                    (baseline until entry.bottom).any { y -> Color.alpha(bitmap.getPixel(x, y)) > 0 }
                })
            }
            assertTrue("$dpi dpi legend entry has non-zero height", entry.height > 0)
        }
    }
}
