/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ChartLegendView
import dev.glassworks.engine.vitro.cards.ChartView
import dev.glassworks.engine.vitro.cards.EnergyChart
import dev.glassworks.engine.vitro.cards.EnergyGraphCardView
import dev.glassworks.engine.vitro.cards.LegendItem
import dev.glassworks.engine.vitro.cards.LightCardView
import dev.glassworks.engine.vitro.cards.MeteoconView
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
import kotlin.math.roundToInt

/**
 * 1x (160 dpi, e.g. Dahua VTH5341G) and 1.5x (240 dpi, S1) geometry regressions from #4908:
 * - Energy bar charts at w324 keep HA's `8:00 AM` / `4:00 PM` labels at both 1x and 1.5x via GeckoView's
 *   per-glyph app-unit canvas rounding (`round(60 / dp)`).
 * - History TargetPickerView 2-line rows stack with GeckoView's line box + fractional origin (`37` at 1x, `54` at 1.5x).
 * - GaugeCard `exactHeightPx` rounds FreeType ascent/descent outward (`ceil`), and LightCard rounds its 26.88 px lines
 *   so `"Hall"` in `grid-exact-columns` sits at HA's row at both 1x and 1.5x.
 * - MeteoconView header scale follows `!besideHeader` even when a 98:96 box rounds square (`41 x 41` at w150 1x).
 * - ChartLegendView entries clip at the padding box (`clipToPadding = false`), matching CSS `overflow: hidden`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Density1xGeometryTest {
    private val prevTz = TimeZone.getDefault()
    private val prevLoc = HaLocale.current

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
    fun energyBarChartKeepsHaTimeLabelsAt1xAnd15x() {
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
        // w324 card: 324 - 2 (border) - 32 (padding) = 290 CSS px at 1x, 291 CSS px at 1.5x.
        assertEquals(listOf("8:00 AM", "4:00 PM"), chart.Layout(290f, 200f, 1.0f).timeLabels.map { it.text })
        assertEquals(listOf("8:00 AM", "4:00 PM"), chart.Layout(291f, 200f, 1.5f).timeLabels.map { it.text })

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
            repeat(4) { shadowOf(Looper.getMainLooper()).idle() }
            val chartView = all(card).filterIsInstance<ChartView>().single()
            val xTexts = chartView.builtScene!!.texts.filter { it.align == android.graphics.Paint.Align.CENTER }.map { it.text }
            assertEquals("w324 energy labels ($qualifiers)", listOf("8:00 AM", "4:00 PM"), xTexts)
        }
    }

    @Test
    fun targetPickerSecondaryLineMatchesGeckoViewAt1xAnd15x() {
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
        for ((qualifiers, wantTextsH, wantSecondaryBase) in listOf(
            Triple("w1000dp-h900dp-mdpi", 42, 37),
            Triple("w1000dp-h900dp-hdpi", 62, 54),
        )) {
            val (act, ctx) = cardContext(qualifiers)
            val picker = TargetPickerView(ctx, sheet = true, anchor = null, inputs = { inputs }, onPick = { _, _ -> }, onClose = {})
            act.setContentView(picker)
            shadowOf(Looper.getMainLooper()).idle()
            picker.measure(
                View.MeasureSpec.makeMeasureSpec((600 * ctx.dp).roundToInt(), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec((400 * ctx.dp).roundToInt(), View.MeasureSpec.EXACTLY),
            )
            picker.layout(0, 0, picker.measuredWidth, picker.measuredHeight)
            shadowOf(Looper.getMainLooper()).idle()
            val row = all(picker).single { it.contentDescription == "Porch" } as ViewGroup
            val secondary = all(row).filterIsInstance<TextView>().single { it.text.toString() == "Hall" }
            val texts = secondary.parent as ViewGroup
            assertEquals("texts height ($qualifiers)", wantTextsH, texts.height)
            assertEquals("secondary baseline ($qualifiers)", wantSecondaryBase, secondary.top + secondary.baseline)
        }
    }

    @Test
    fun gaugeAndLightCardGeometryMatchGeckoViewAt1xAnd15x() {
        // GaugeCard exactHeightPx: ceil FreeType descent gives 6.7 px underSvg at 1x (not 6.2) and keeps 9.8 px at 1.5x.
        val gauge1x = gaugeExactHeightPx(244.9f, 2, 28f, 1.0f)
        assertEquals(181.0833f, gauge1x, 0.01f)
        // Row 0 (Gauge) + 8 gap + Row 1 (square PictureElements 244.9) + 8 gap -> Row 2 top rounds to 442 at 1x.
        assertEquals(442, (gauge1x + 8f + 244.9f + 8f).roundToInt())
        val gauge15x = gaugeExactHeightPx(250f * 1.5f + 24f * 1.5f + 2f, 2, 28f, 1.5f)
        // At 1.5x, 250 CSS px gauge + 24 pad + 28 name + 9.8 underSvg + 2 border = 296.05 px.
        assertEquals(296.05f, gauge15x, 0.05f)

        // LightCard in w498 2-column grid (245 CSS px cell): brightnessView rounds to 27 px at 1x (not truncated 26).
        for ((qualifiers, widthPx, wantBriH, wantCardH, wantHallBase) in listOf(
            listOf("w1000dp-h900dp-mdpi", 245, 27, 264, 239),
            listOf("w1000dp-h900dp-hdpi", 367, 40, 395, 358),
        )) {
            val store = EntityStore().apply {
                putLocal(
                    EntityState(
                        "light.hall",
                        "on",
                        mapOf("friendly_name" to "Hall", "brightness" to 128, "supported_color_modes" to listOf("brightness")),
                    ),
                )
            }
            val (_, ctx) = cardContext(qualifiers as String, store = store)
            val card = LightCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"light","entity":"light.hall"}""")))
            val w = widthPx as Int
            card.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            val h = card.exactHeightPx.roundToInt()
            assertEquals("LightCard height ($qualifiers)", wantCardH, h)
            card.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            card.layout(0, 0, w, h)
            val tvs = all(card).filterIsInstance<TextView>()
            val name = tvs.single { it.text.toString() == "Hall" }
            val brightness = tvs.single { it !== name }
            assertEquals("brightnessView height ($qualifiers)", wantBriH, brightness.height)
            assertEquals("Hall baseline ($qualifiers)", wantHallBase, topIn(name, card) + name.baseline)
        }
    }

    @Test
    fun meteoconHeaderScalesAt1xWhenBoxRoundsSquare() {
        val (act, _) = cardContext("w1000dp-h900dp-mdpi")
        fun renderSpan(besideHeader: Boolean): Int {
            val v = MeteoconView(act, besideHeader = besideHeader) { true }
            v.set("fill", "partly-cloudy-day", animated = false)
            // At w150 1x, iconCss = 40.6 -> 41 x 41 px (98:96 rounds to the same integer).
            v.measure(View.MeasureSpec.makeMeasureSpec(41, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(41, View.MeasureSpec.EXACTLY))
            v.layout(0, 0, 41, 41)
            val bmp = Bitmap.createBitmap(41, 41, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(bmp))
            var minX = 41
            var maxX = -1
            for (y in 0 until 41) for (x in 0 until 41) {
                if (Color.alpha(bmp.getPixel(x, y)) > 32) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                }
            }
            return maxX - minX + 1
        }
        val headerSpan = renderSpan(besideHeader = false)
        val listSpan = renderSpan(besideHeader = true)
        assertTrue("header icon ($headerSpan px) must scale 128/96 wider than list icon ($listSpan px) at 41x41", headerSpan >= listSpan + 6)
    }

    @Test
    fun chartLegendEntryClipsAtPaddingBoxNotContentBox() {
        val (_, ctx) = cardContext("w1000dp-h900dp-mdpi")
        val legend = ChartLegendView(ctx)
        legend.setItems(listOf(LegendItem("s1", "Living room", Color.BLUE, "1,017.0 hPa")))
        legend.measure(View.MeasureSpec.makeMeasureSpec(37, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        legend.layout(0, 0, legend.measuredWidth, legend.measuredHeight)
        val entry = (0 until legend.childCount).map { legend.getChildAt(it) }.first { it is LinearLayout } as ViewGroup
        assertFalse("CSS overflow:hidden clips at padding box, keeping 2 px right padding drawable", entry.clipToPadding)
    }
}
