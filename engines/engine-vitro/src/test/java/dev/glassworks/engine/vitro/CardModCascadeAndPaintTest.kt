/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EnergyDistributionCardView
import dev.glassworks.engine.vitro.cards.EnergyFlowStill
import dev.glassworks.engine.vitro.cards.EnergyGaugeCardView
import dev.glassworks.engine.vitro.cards.EnergyGridBalanceCardView
import dev.glassworks.engine.vitro.cards.EnergySourcesTableCardView
import dev.glassworks.engine.vitro.cards.HaAlert
import dev.glassworks.engine.vitro.cards.HaButton
import dev.glassworks.engine.vitro.cards.HaRowSlider
import dev.glassworks.engine.vitro.cards.HaSwitchView
import dev.glassworks.engine.vitro.cards.PictureStateBadge
import dev.glassworks.engine.vitro.cards.livePaint
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildCard
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Verifies the three shared card-mod cascade & paint fixes (#5642):
 * 1. `:host` custom properties resolve in the host's scope before `ha-card`'s declarations apply.
 * 2. Paint variables (`background-color`, SVG `stroke`, `border` shorthand) set to `initial`, empty,
 *    unresolvable `var(--missing)`, or an invalid token never turn into `primaryInk`; they use
 *    their CSS property's fallback or draw nothing, while inherited `color:` and longhand
 *    `border-color:` keep `primaryInk`/`cardInk`.
 * 3. `energy-distribution`'s dashboard link pressed fill follows `--ha-color-fill-primary-quiet-active`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CardModCascadeAndPaintTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val now = Instant.parse("2026-11-12T16:08:00Z").toEpochMilli()
    private val six = Instant.parse("2026-11-12T12:00:00Z").toEpochMilli()
    private val zone = java.util.TimeZone.getDefault()
    private val kept get() = RuntimeEnvironment.getApplication().getSharedPreferences("vitro_energy", Context.MODE_PRIVATE)
    private val left = graphWorkLeft()

    private val sources = JSONArray(
        """[
            {"type":"home","stat_energy_to":"sensor.home_in","name":"Main House"},
            {"type":"grid","stat_energy_from":"sensor.grid_in","stat_energy_to":"sensor.grid_out","stat_cost":"sensor.grid_cost","stat_compensation":"sensor.grid_comp"},
            {"type":"solar","stat_energy_from":"sensor.solar"},
            {"type":"battery","stat_energy_from":"sensor.bat_out","stat_energy_to":"sensor.bat_in","stat_soc":"sensor.bat_soc"}
        ]""",
    )

    private val growth = mapOf(
        "sensor.home_in" to listOf(4.2, 3.8),
        "sensor.grid_in" to listOf(3.0, 2.0),
        "sensor.grid_out" to listOf(0.8, 0.4),
        "sensor.grid_cost" to listOf(0.9, 0.6),
        "sensor.grid_comp" to listOf(0.15, 0.08),
        "sensor.solar" to listOf(2.4, 3.1),
        "sensor.bat_in" to listOf(1.1, 0.5),
        "sensor.bat_out" to listOf(0.9, 1.2),
    )

    private val templateCallbacks = LinkedHashMap<String, (String) -> Unit>()

    private fun answerWs(msg: JSONObject, done: (Boolean, Any?, JSONObject?) -> Unit) {
        when (msg.getString("type")) {
            "energy/get_prefs" -> done(
                true,
                JSONObject()
                    .put("energy_sources", sources)
                    .put("device_consumption", JSONArray())
                    .put("device_consumption_water", JSONArray())
                    .put("device_consumption_gas", JSONArray()),
                null,
            )
            "energy/info" -> done(true, JSONObject().put("cost_sensors", JSONObject()).put("solar_forecast_domains", JSONArray()), null)
            "energy/fossil_energy_consumption" -> done(true, JSONObject(), null)
            "get_panels" -> done(true, JSONObject().put("energy", JSONObject().put("url_path", "energy")), null)
            "recorder/get_statistics_metadata" -> {
                val ids = msg.getJSONArray("statistic_ids").let { a -> (0 until a.length()).map(a::getString) }
                done(
                    true,
                    JSONArray(
                        ids.map { id ->
                            val unit = if (id.endsWith("cost") || id.endsWith("comp")) "USD" else "kWh"
                            JSONObject()
                                .put("statistic_id", id)
                                .put("statistics_unit_of_measurement", unit)
                                .put("display_unit_of_measurement", unit)
                        },
                    ),
                    null,
                )
            }
            "recorder/statistics_during_period" -> {
                val ids = msg.getJSONArray("statistic_ids").let { a -> (0 until a.length()).map(a::getString) }
                val out = JSONObject()
                for (id in ids) {
                    growth[id]?.let { values ->
                        out.put(
                            id,
                            JSONArray(
                                values.mapIndexed { i, v ->
                                    JSONObject()
                                        .put("start", six + i * 3_600_000L)
                                        .put("end", six + (i + 1) * 3_600_000L)
                                        .put("change", v)
                                },
                            ),
                        )
                    }
                }
                done(true, out, null)
            }
            else -> done(false, null, JSONObject().put("code", "unknown_command"))
        }
    }

    @Before
    fun setUp() {
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
        HaLocale.deviceZoneChanged(null)
        HaLocale.set(FrontendLocale(language = "en", numberFormat = "language"), notify = false)
        HaDisplay.reset()
        kept.edit().clear().commit()
        templateCallbacks.clear()
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        RuntimeEnvironment.getApplication().getSharedPreferences("vitro_card_mod_sizes", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        idle()
        HaDisplay.reset()
        kept.edit().clear().commit()
        HaLocale.set(FrontendLocale(), notify = false)
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        java.util.TimeZone.setDefault(zone)
        HaLocale.deviceZoneChanged(null)
    }

    private fun testTheme(dark: Boolean = true): ResolvedTheme =
        ThemeResolver.resolve(ThemeCatalog.parse(JSONObject("{}")), dark)

    private fun storeWithEntities(): EntityStore = EntityStore().apply {
        putLocal(EntityState("sensor.bat_soc", "64", mapOf("unit_of_measurement" to "%")))
        putLocal(
            EntityState(
                "input_number.brightness",
                "55",
                mapOf("min" to 0.0, "max" to 100.0, "step" to 1.0, "mode" to "slider", "friendly_name" to "Brightness"),
            ),
        )
        putLocal(EntityState("input_boolean.lamp", "off", mapOf("friendly_name" to "Lamp")))
        putLocal(
            EntityState(
                "input_select.mode",
                "unavailable",
                mapOf("options" to listOf("Eco", "Comfort"), "friendly_name" to "Mode"),
            ),
        )
        putLocal(
            EntityState(
                "input_number.unavail_level",
                "unavailable",
                mapOf("min" to 0.0, "max" to 100.0, "step" to 1.0, "friendly_name" to "Level"),
            ),
        )
        putLocal(EntityState("sensor.room_temp", "21.5", mapOf("unit_of_measurement" to "°C", "friendly_name" to "Room")))
        markSnapshot(emptySet())
    }

    private fun ctx(dark: Boolean = true, density: Float = 1f): VitroCardContext {
        val context: Context = if (density == 1f) activity else {
            val cfg = Configuration(activity.resources.configuration).apply { densityDpi = (density * 160f).roundToInt() }
            activity.createConfigurationContext(cfg)
        }
        val theme = testTheme(dark)
        return VitroCardContext(
            context = context,
            haBase = "http://192.0.2.10:8123",
            store = storeWithEntities(),
            theme = theme,
            resources = emptyList(),
            accessToken = { "tok" },
            haConfig = { JSONObject().put("currency", "USD").put("time_zone", "UTC").put("version", "2026.12.4") },
            callService = { _, _, _, _ -> },
            callWs = ::answerWs,
            navigate = {},
            openMoreInfo = {},
            fetchHistory = { _, _, done -> done(emptyMap()) },
            subscribeTemplate = { tpl, onAnswer ->
                templateCallbacks[tpl] = onAnswer
                { templateCallbacks.remove(tpl) }
            },
            now = { now },
        )
    }

    private fun buildAndLayout(json: String, c: VitroCardContext = ctx(), widthCss: Int = 464): View {
        val card = LovelaceParser.parseCard(JSONObject(json))
        val vitro = VitroView(c.context, c.store, c.theme.backgroundColor).apply { useTestSession(c.session) }
        val view = vitro.buildCard(card, c, false)
        val w = (widthCss * c.dp).roundToInt()
        val root = FrameLayout(c.context).apply {
            setBackgroundColor(c.theme.backgroundColor)
            addView(view, FrameLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val container = activity.findViewById<ViewGroup>(android.R.id.content)
        container.removeAllViews()
        container.addView(root, ViewGroup.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT))
        idle()
        root.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        idle()
        root.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        return view
    }

    private fun idle() {
        awaitGraphWork(left)
        repeat(8) { shadowOf(Looper.getMainLooper()).idle() }
    }

    private fun allViews(root: View): List<View> {
        val out = ArrayList<View>()
        fun walk(v: View) {
            out += v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return out
    }

    private fun renderBitmap(view: View): Bitmap {
        val w = view.width.coerceAtLeast(1)
        val h = view.height.coerceAtLeast(1)
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bmp ->
            val canvas = Canvas(bmp)
            view.draw(canvas)
        }
    }

    private fun closeColor(a: Int, b: Int, tol: Int = 8): Boolean =
        abs(Color.red(a) - Color.red(b)) <= tol &&
            abs(Color.green(a) - Color.green(b)) <= tol &&
            abs(Color.blue(a) - Color.blue(b)) <= tol

    private fun hasPixelCloseTo(bmp: Bitmap, target: Int, tol: Int = 8, xRange: IntRange = 0 until bmp.width, yRange: IntRange = 0 until bmp.height): Boolean {
        for (y in yRange) for (x in xRange) {
            if (closeColor(bmp.getPixel(x, y), target, tol)) return true
        }
        return false
    }

    // ---- Part 1: :host var cascade before ha-card ----

    @Test
    fun hostVarResolvesBeforeHaCardOverrideStatic() {
        val theme = testTheme(dark = true)
        val mod = ThemeResolver.parseCardMod(
            """
            :host {
              --primary-color: #ff8800;
              --energy-solar-color: var(--primary-color);
              --imp-color: #ff8800 !important;
              --inh-color: #ff8800;
              --uns-color: #ff8800;
              --ini-color: #ff8800;
              --from-theme: var(--accent-color);
            }
            ha-card {
              --primary-color: #ff00cc;
              --imp-color: #00aaee;
              --inh-color: #00aaee;
              --inh-color: inherit;
              --uns-color: #00aaee;
              --uns-color: unset;
              --ini-color: initial;
              --accent-color: #112233;
            }
            """.trimIndent(),
            theme.vars,
            theme,
        )
        assertEquals(":host --energy-solar-color resolves against :host --primary-color", "#ff8800", mod.customProperties["energy-solar-color"])
        assertEquals("ha-card --primary-color overrides :host", "#ff00cc", mod.customProperties["primary-color"])
        assertEquals("ha-card overrides :host !important", "#00aaee", mod.customProperties["imp-color"])
        assertEquals("ha-card inherit restores :host value", "#ff8800", mod.customProperties["inh-color"])
        assertEquals("ha-card unset restores :host value", "#ff8800", mod.customProperties["uns-color"])
        assertFalse("ha-card initial masks :host value", "ini-color" in mod.customProperties)
        assertEquals("ha-card initial stays in declarations as initial", "initial", mod.declarations["ini-color"])
        assertEquals(":host var(--accent-color) resolves against theme before ha-card override", "#ff9800", mod.customProperties["from-theme"])
    }

    @Test
    fun hostVarResolvesBeforeHaCardInEnergyDistributionStaticAndLive() {
        val orange = 0xFFFF8800.toInt()
        val staticView = buildAndLayout(
            """{
                "type": "energy-distribution",
                "title": "Energy today",
                "link_dashboard": true,
                "card_mod": {
                    "style": ":host { --primary-color: #ff8800; --energy-solar-color: var(--primary-color); } ha-card { --primary-color: #ff00cc; }"
                }
            }""",
        ) as EnergyDistributionCardView
        val flow = allViews(staticView).filterIsInstance<EnergyFlowStill>().single()
        assertEquals("static solar circle uses :host orange", orange, flow.palette.solar)
        assertEquals("static solar line uses :host orange", orange, flow.lines.first { it.name == "solar" }.color)

        // Same cascade delivered via live Jinja template answer.
        val tpl = "{{ ':host { --primary-color: #ff8800; --energy-solar-color: var(--primary-color); } ha-card { --primary-color: #ff00cc; }' }}"
        val liveView = buildAndLayout(
            """{
                "type": "energy-distribution",
                "title": "Energy today",
                "card_mod": { "style": "$tpl" }
            }""",
        ) as EnergyDistributionCardView
        val liveFlow = allViews(liveView).filterIsInstance<EnergyFlowStill>().single()
        val cb = templateCallbacks[tpl] ?: error("template not subscribed")
        cb(":host { --primary-color: #ff8800; --energy-solar-color: var(--primary-color); } ha-card { --primary-color: #ff00cc; }")
        idle()
        assertEquals("live solar circle uses :host orange", orange, liveFlow.palette.solar)
        assertEquals("live solar line uses :host orange", orange, liveFlow.lines.first { it.name == "solar" }.color)
    }

    // ---- Part 2: paint variables with initial / empty / var(--missing) / invalid ----

    @Test
    fun energyDistributionPaintResetsDrawNothingWhileCirclesStayInkAndActionsUseFallback() {
        val c = ctx(dark = true)
        val primaryInk = c.theme.primaryTextColor
        val view = buildAndLayout(
            """{
                "type": "energy-distribution",
                "title": "Energy today",
                "link_dashboard": true,
                "card_mod": {
                    "style": "ha-card { --energy-solar-color: initial; --energy-grid-consumption-color: ; --energy-battery-out-color: var(--missing); --energy-grid-return-color: banana; --divider-color: initial; }"
                }
            }""",
            c,
        ) as EnergyDistributionCardView
        val flow = allViews(view).filterIsInstance<EnergyFlowStill>().single()
        // SVG strokes (lines): initial / empty / var(--missing) / banana all draw nothing (Color.TRANSPARENT).
        assertEquals("solar SVG stroke is transparent on initial", Color.TRANSPARENT, flow.lines.first { it.name == "solar" }.color)
        assertEquals("grid-to-home SVG stroke is transparent on empty", Color.TRANSPARENT, flow.lines.first { it.name == "grid" }.color)
        assertEquals("battery-out SVG stroke is transparent on var(--missing)", Color.TRANSPARENT, flow.lines.first { it.name == "battery-house" }.color)
        assertEquals("grid-return SVG stroke is transparent on banana", Color.TRANSPARENT, flow.lines.first { it.name == "return" }.color)
        // Untouched battery-in still has its theme pink.
        assertEquals("battery-in SVG stroke keeps theme color", c.theme.color("energy-battery-in-color"), flow.lines.first { it.name == "battery-solar" }.color)
        // Circles (border-color longhand) stay primaryInk.
        assertEquals("solar circle border-color keeps primaryInk", primaryInk, flow.palette.solar)
        assertEquals("grid circle border-color keeps primaryInk", primaryInk, flow.palette.gridConsumption)
        assertEquals("battery-out circle border-color keeps primaryInk", primaryInk, flow.palette.batteryOut)

        // .card-actions border-top: 1px solid var(--divider-color, #e8e8e8) -> #e8e8e8 on initial!
        val bmpInitial = renderBitmap(view)
        val linkBtn = allViews(view).filterIsInstance<HaButton>().single()
        var barTopY = 0
        var bp: View = linkBtn.parent as View
        while (bp !== view) { barTopY += bp.top; bp = bp.parent as View }
        assertEquals(".card-actions top border is #e8e8e8 on --divider-color: initial", 0xFFE8E8E8.toInt(), bmpInitial.getPixel(view.width / 2, barTopY))

        // .card-actions border-top with --divider-color: banana -> shorthand IACVT -> no border (card bg)!
        val bananaView = buildAndLayout(
            """{
                "type": "energy-distribution",
                "title": "Energy today",
                "link_dashboard": true,
                "card_mod": { "style": "ha-card { --divider-color: banana; }" }
            }""",
            ctx(dark = true),
        ) as EnergyDistributionCardView
        val bmpBanana = renderBitmap(bananaView)
        var bananaBarTopY = 0
        var bbp: View = allViews(bananaView).filterIsInstance<HaButton>().single().parent as View
        while (bbp !== bananaView) { bananaBarTopY += bbp.top; bbp = bbp.parent as View }
        assertEquals(".card-actions top border is transparent on --divider-color: banana", c.theme.cardBackgroundColor, bmpBanana.getPixel(bananaView.width / 2, bananaBarTopY))

        // .card-actions border-top with --divider-color: ; (empty) -> valid `1px solid ` -> currentcolor (cardInk)!
        val emptyView = buildAndLayout(
            """{
                "type": "energy-distribution",
                "title": "Energy today",
                "link_dashboard": true,
                "card_mod": { "style": "ha-card { --divider-color: ; }" }
            }""",
            ctx(dark = true),
        ) as EnergyDistributionCardView
        val bmpEmpty = renderBitmap(emptyView)
        var emptyBarTopY = 0
        var ebp: View = allViews(emptyView).filterIsInstance<HaButton>().single().parent as View
        while (ebp !== emptyView) { emptyBarTopY += ebp.top; ebp = ebp.parent as View }
        assertEquals(".card-actions top border is cardInk on --divider-color: empty", primaryInk, bmpEmpty.getPixel(emptyView.width / 2, emptyBarTopY))
    }

    @Test
    fun energyGaugeStrokesDrawNothingOnReset() {
        val c = ctx(dark = true)
        val view = buildAndLayout(
            """{
                "type": "energy-grid-neutrality-gauge",
                "card_mod": {
                    "style": "ha-card { --primary-background-color: initial; --energy-grid-return-color: var(--missing); --energy-grid-consumption-color: initial; }"
                }
            }""",
            c,
        ) as EnergyGaugeCardView
        val bmp = renderBitmap(view)
        // Upper-left quadrant of the gauge arc must show card background (no primaryInk arc or track!).
        val cardBg = c.theme.cardBackgroundColor
        val sampleX = (view.width * 0.34f).roundToInt()
        val sampleY = (view.height * 0.38f).roundToInt()
        assertEquals("gauge arc/track is transparent (not primaryInk) on reset", cardBg, bmp.getPixel(sampleX, sampleY))
    }

    @Test
    fun energyGridBalanceBarFillsDrawNothingWhileOutlineAndEquationStayInk() {
        val c = ctx(dark = true)
        val primaryInk = c.theme.primaryTextColor
        val cardBg = c.theme.cardBackgroundColor
        val view = buildAndLayout(
            """{
                "type": "energy-grid-balance",
                "card_mod": {
                    "style": "ha-card { --energy-grid-consumption-color: initial; --energy-grid-return-color: var(--missing); --state-inactive-color: initial; }"
                }
            }""",
            c,
        ) as EnergyGridBalanceCardView
        val bmp = renderBitmap(view)
        // Find the bar view (last child of column).
        val column = view.getChildAt(0) as ViewGroup
        val bar = column.getChildAt(column.childCount - 1)
        val barTop = bar.top + (column.top)
        val barLeft = bar.left + column.left
        // Interior of both left and right halves of the bar must be plain cardBg (no white fill!).
        val midY = barTop + bar.height / 2
        assertEquals("left bar interior fill is transparent on var(--missing)", cardBg, bmp.getPixel(barLeft + bar.width / 4, midY))
        assertEquals("right bar interior fill is transparent on initial", cardBg, bmp.getPixel(barLeft + (bar.width * 3) / 4, midY))
        // Outer 1px border of the bar (border-color: color-mix(...) -> IACVT -> currentcolor) stays primaryInk!
        val outlineTopY = barTop + 6 // OUT = 6 CSS px at 1x
        assertTrue(
            "bar outline stays primaryInk (currentcolor) on color-mix IACVT",
            hasPixelCloseTo(bmp, primaryInk, tol = 12, xRange = (barLeft + bar.width / 4 - 2)..(barLeft + bar.width / 4 + 2), yRange = (outlineTopY - 2)..(outlineTopY + 2)),
        )
        // Icon stays primaryInk.
        val icon = allViews(view).filterIsInstance<MdiIconView>().first()
        assertEquals("icon glyph inherits primaryInk", primaryInk, icon.tintColor)

        // .bar-center { background: var(--primary-text-color) }: transparent on --primary-text-color: initial.
        val noCenterView = buildAndLayout(
            """{
                "type": "energy-grid-balance",
                "card_mod": { "style": "ha-card { --primary-text-color: initial; }" }
            }""",
            ctx(dark = true),
        ) as EnergyGridBalanceCardView
        val noCenterBmp = renderBitmap(noCenterView)
        val ncCol = noCenterView.getChildAt(0) as ViewGroup
        val ncBar = ncCol.getChildAt(ncCol.childCount - 1)
        assertEquals(
            "balance center line is transparent on --primary-text-color: initial",
            cardBg,
            noCenterBmp.getPixel(ncBar.left + ncCol.left + ncBar.width / 2, ncBar.top + ncCol.top + 2),
        )
    }

    @Test
    fun energySourcesTableTotalTopBorderIsTransparentWhileRowBottomStaysInk() {
        val c = ctx(dark = true)
        val view = buildAndLayout(
            """{
                "type": "energy-sources-table",
                "title": "Sources",
                "card_mod": { "style": "ha-card { --divider-color: initial; }" }
            }""",
            c,
        ) as EnergySourcesTableCardView
        val bmp = renderBitmap(view)
        // Row bottom border (longhand border-bottom-color) draws primaryInk; total row top border (shorthand border-top) draws nothing.
        val rows = allViews(view).filter { it.javaClass.simpleName == "Row" }
        assertTrue("expected header + data + total rows", rows.size >= 4)
        // The last row ("Total costs" or "Battery total") is a total row (`over = true, under = false`): its own top pixel must be cardBg!
        val lastRow = rows.last()
        var topY = 0
        var p: View = lastRow
        while (p !== view) { topY += p.top; p = p.parent as View }
        assertEquals("total row top border (shorthand) is transparent on initial", c.theme.cardBackgroundColor, bmp.getPixel(view.width / 2, topY))
        // The header row (`under = true`) bottom pixel (longhand border-bottom-color) is primaryInk!
        val headerRow = rows.first()
        var headBottom = headerRow.height - 1
        var hp: View = headerRow
        while (hp !== view) { headBottom += hp.top; hp = hp.parent as View }
        assertEquals("header row bottom border (longhand) stays primaryInk on initial", c.theme.primaryTextColor, bmp.getPixel(view.width / 2, headBottom))
    }

    @Test
    fun alertDividerAndSwitchPaintResetsDoNotTurnIntoPrimaryInk() {
        val c = ctx(dark = true)
        val primaryInk = c.theme.primaryTextColor
        val view = buildAndLayout(
            """{
                "type": "entities",
                "title": "Paint resets",
                "entities": [
                    {"type": "divider"},
                    "input_number.brightness",
                    "input_boolean.lamp"
                ],
                "card_mod": {
                    "style": "ha-card { --divider-color: initial; --disabled-color: initial; --primary-color: initial; --ha-color-fill-disabled-quiet-resting: initial; --ha-color-border-neutral-normal: initial; }"
                }
            }""",
            c,
        )
        // hui-divider-row: background-color is transparent.
        val divider = allViews(view).first { it.height == 1 && it.background is ColorDrawable }
        assertEquals("divider background is transparent on --divider-color: initial", Color.TRANSPARENT, (divider.background as ColorDrawable).color)

        // ha-switch: track background is transparent, border stays primaryInk (verified by rendered pixels).
        val switches = allViews(view).filterIsInstance<HaSwitchView>()
        assertTrue("expected at least one switch", switches.isNotEmpty())
        for (sw in switches) {
            val swBmp = renderBitmap(sw)
            // Right side of the unchecked track (away from the thumb on the left) must be transparent (0).
            val trackSample = swBmp.getPixel((sw.width * 0.75f).roundToInt(), sw.height / 2)
            assertEquals("switch track is transparent on --ha-color-fill-disabled-quiet-resting: initial", Color.TRANSPARENT, trackSample)
        }

        // ha-slider: track/indicator/thumb are transparent on initial.
        val slider = allViews(view).filterIsInstance<HaRowSlider>().single()
        val sliderBmp = renderBitmap(slider)
        assertFalse("slider draws no primaryInk when primary/disabled are initial", hasPixelCloseTo(sliderBmp, primaryInk, tol = 8))

        // ha-alert (via markdown card): icon stays primaryInk (color:), foreground tint is transparent (background-color:).
        val alertCard = buildAndLayout(
            """{
                "type": "markdown",
                "content": "<ha-alert alert-type=\"warning\">Entity not found</ha-alert>",
                "card_mod": { "style": "ha-card { --warning-color: initial; }" }
            }""",
            ctx(dark = true),
        )
        val alert = allViews(alertCard).filterIsInstance<HaAlert>().single()
        val alertIcon = allViews(alert).filterIsInstance<MdiIconView>().single()
        assertEquals("alert icon keeps primaryInk", primaryInk, alertIcon.tintColor)
        val fg = alert.foreground as GradientDrawable
        assertEquals("alert ::after tint is transparent on --warning-color: initial", Color.TRANSPARENT, fg.color?.defaultColor)
    }

    // ---- Part 3: energy-distribution dashboard link pressed color ----

    @Test
    fun energyDistributionLinkPressedColorFollowsLocalVarAndTemplateAcrossDensities() {
        val activeGreen = 0xFF00CC88.toInt()
        val activePurple = 0xFFAA44FF.toInt()
        for (density in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
            val c = ctx(dark = true, density = density)
            val view = buildAndLayout(
                """{
                    "type": "energy-distribution",
                    "title": "Energy today",
                    "link_dashboard": true,
                    "card_mod": {
                        "style": "ha-card { --ha-color-fill-primary-quiet-active: #00cc88; }"
                    }
                }""",
                c,
            ) as EnergyDistributionCardView
            val button = allViews(view).filterIsInstance<HaButton>().single()
            // Resting: transparent background.
            val restBmp = renderBitmap(button)
            assertFalse("density=$density resting link has no active green", hasPixelCloseTo(restBmp, activeGreen, tol = 6))

            // Pressed: background pill uses --ha-color-fill-primary-quiet-active (#00cc88) behind the label!
            button.isPressed = true
            button.refreshDrawableState()
            val pressedBmp = renderBitmap(button)
            assertTrue("density=$density pressed link draws #00cc88 pill", hasPixelCloseTo(pressedBmp, activeGreen, tol = 6))
            assertTrue("density=$density pressed link keeps its height >= 32 CSS px", button.height >= (32f * density).roundToInt() - 1)

            // Release restores transparent background.
            button.isPressed = false
            button.refreshDrawableState()
            val afterBmp = renderBitmap(button)
            assertFalse("density=$density released link clears active green", hasPixelCloseTo(afterBmp, activeGreen, tol = 6))
        }

        // Live template updates and resets --ha-color-fill-primary-quiet-active.
        val tpl = "{{ 'ha-card { --ha-color-fill-primary-quiet-active: #aa44ff; }' }}"
        val liveView = buildAndLayout(
            """{
                "type": "energy-distribution",
                "title": "Energy today",
                "link_dashboard": true,
                "card_mod": { "style": "$tpl" }
            }""",
            ctx(dark = true),
        ) as EnergyDistributionCardView
        val liveBtn = allViews(liveView).filterIsInstance<HaButton>().single()
        val cb = templateCallbacks[tpl] ?: error("template not subscribed")
        cb("ha-card { --ha-color-fill-primary-quiet-active: #aa44ff; }")
        idle()
        liveBtn.isPressed = true
        liveBtn.refreshDrawableState()
        assertTrue("live template updates pressed link color to #aa44ff", hasPixelCloseTo(renderBitmap(liveBtn), activePurple, tol = 6))

        cb("ha-card { --ha-color-fill-primary-quiet-active: initial; }")
        idle()
        val resetBmp = renderBitmap(liveBtn)
        assertFalse("initial clears pressed link color", hasPixelCloseTo(resetBmp, activePurple, tol = 6))
        assertFalse("initial does not turn pressed link into primaryInk", hasPixelCloseTo(resetBmp, testTheme(true).primaryTextColor, tol = 6))
    }

    // ---- Second-review must-fix & also-fix tests ----

    @Test
    fun currentColorAndBrowserReadableColorsStayVisibleOnPaintTargets() {
        val green = 0xFF008000.toInt()
        // 1. Solar gauge with --primary-text-color: #008000 and --success-color: currentColor -> green arc!
        // Sample the upper-left arc region specifically (away from the green text and needle).
        val gauge = buildAndLayout(
            """{
                "type": "energy-solar-consumed-gauge",
                "card_mod": { "style": "ha-card { --primary-text-color: #008000; --success-color: currentColor; }" }
            }""",
            ctx(dark = true),
        ) as EnergyGaugeCardView
        val gaugeBmp = renderBitmap(gauge)
        assertTrue(
            "solar gauge draws green arc for --success-color: currentColor",
            hasPixelCloseTo(gaugeBmp, green, tol = 10, xRange = (gauge.width * 0.25f).roundToInt()..(gauge.width * 0.42f).roundToInt(), yRange = (gauge.height * 0.20f).roundToInt()..(gauge.height * 0.55f).roundToInt()),
        )

        // 2. Slider thumb & indicator with --primary-color: currentColor -> green!
        val sliderCard = buildAndLayout(
            """{
                "type": "entities",
                "entities": ["input_number.brightness"],
                "card_mod": { "style": "ha-card { --primary-text-color: #008000; --primary-color: currentColor; }" }
            }""",
            ctx(dark = true),
        )
        val slider = allViews(sliderCard).filterIsInstance<HaRowSlider>().single()
        assertTrue("slider draws green thumb/indicator for --primary-color: currentColor", hasPixelCloseTo(renderBitmap(slider), green, tol = 10))

        // 3. Grid balance fill with --energy-grid-consumption-color: currentColor -> green fill!
        val balance = buildAndLayout(
            """{
                "type": "energy-grid-balance",
                "card_mod": { "style": "ha-card { --primary-text-color: #008000; --energy-grid-consumption-color: currentColor; }" }
            }""",
            ctx(dark = true),
        ) as EnergyGridBalanceCardView
        val balBmp = renderBitmap(balance)
        val balCol = balance.getChildAt(0) as ViewGroup
        val balBar = balCol.getChildAt(balCol.childCount - 1)
        val rightFillPx = balBmp.getPixel(balBar.left + balCol.left + (balBar.width * 3) / 4, balBar.top + balCol.top + balBar.height / 2)
        assertTrue("grid balance right fill uses currentColor (#008000)", closeColor(rightFillPx, green, tol = 10))

        // 4. Browser-valid colors CssColors.parse cannot evaluate (system color, unsupported color-mix, oklch, relative)
        // must keep primaryInk (what main draws), NOT become transparent.
        val c = ctx(dark = true)
        for (browserValid in listOf("CanvasText", "color-mix(in lab, red 50%, blue)", "oklch(0.7 0.15 180)", "rgb(from red r g b)")) {
            val sub = VitroCardContext(c.session, c.scope.withLocalVars(mapOf("energy-solar-color" to browserValid)))
            assertEquals("browser-readable '$browserValid' keeps primaryInk", c.theme.primaryTextColor, sub.livePaint("energy-solar-color"))
        }
        // Truly browser-invalid values still become transparent.
        for (invalid in listOf("banana", "initial", "", "var(--missing)")) {
            val sub = VitroCardContext(c.session, c.scope.withLocalVars(mapOf("energy-solar-color" to invalid)))
            assertEquals("browser-invalid '$invalid' becomes transparent", Color.TRANSPARENT, sub.livePaint("energy-solar-color"))
        }
    }

    @Test
    fun disabledTileSelectAndNumberButtonsKeepLabelsAndIconsWhenDisabledColorInitial() {
        val c = ctx(dark = true)
        val primaryInk = c.theme.primaryTextColor
        // 1. Unavailable input_select with select-options buttons + --disabled-color: initial.
        val selectTile = buildAndLayout(
            """{
                "type": "tile",
                "entity": "input_select.mode",
                "features": [{"type": "select-options", "style": "buttons"}],
                "card_mod": { "style": "ha-card { --disabled-color: initial; }" }
            }""",
            c,
        )
        val ecoLabel = allViews(selectTile).filterIsInstance<TextView>().firstOrNull { it.text.toString() == "Eco" }
            ?: error("Eco option label not found")
        val comfortLabel = allViews(selectTile).filterIsInstance<TextView>().firstOrNull { it.text.toString() == "Comfort" }
            ?: error("Comfort option label not found")
        assertEquals("disabled select option 'Eco' keeps readable primaryInk", primaryInk, ecoLabel.currentTextColor)
        assertEquals("disabled select option 'Comfort' keeps readable primaryInk", primaryInk, comfortLabel.currentTextColor)

        // 2. Unavailable input_number with numeric-input buttons + --disabled-color: initial.
        val numberTile = buildAndLayout(
            """{
                "type": "tile",
                "entity": "input_number.unavail_level",
                "features": [{"type": "numeric-input", "style": "buttons"}],
                "card_mod": { "style": "ha-card { --disabled-color: initial; }" }
            }""",
            ctx(dark = true),
        )
        val minusPlusIcons = allViews(numberTile).filterIsInstance<MdiIconView>()
            .filter { it.icon == "mdi:minus" || it.icon == "mdi:plus" }
        assertEquals("expected minus and plus icons", 2, minusPlusIcons.size)
        for (ic in minusPlusIcons) {
            assertEquals("disabled numeric ${ic.icon} icon keeps primaryInk", primaryInk, ic.tintColor)
        }
    }

    @Test
    fun staticSurfaceResolvesHostVarBeforeHaCardOverride() {
        val orange = 0xFFFF8800.toInt()
        val magenta = 0xFFFF00CC.toInt()
        val view = buildAndLayout(
            """{
                "type": "markdown",
                "content": "Hello",
                "card_mod": {
                    "style": ":host { --saved: var(--highlight, #ff8800); } ha-card { --highlight: #ff00cc; background-color: var(--saved); }"
                }
            }""",
            ctx(dark = true),
        )
        val bmp = renderBitmap(view)
        val bgPx = bmp.getPixel(view.width / 2, view.height - 4)
        assertTrue("static surface background is #ff8800 (got ${String.format("#%08X", bgPx)})", closeColor(bgPx, orange, tol = 6))
        assertFalse("static surface background must not be magenta", closeColor(bgPx, magenta, tol = 6))
    }

    @Test
    fun pictureStateBadgeFallsBackToPrimaryColorWhenLabelBadgeRedIsInitial() {
        val green = 0xFF00FF00.toInt()
        val view = buildAndLayout(
            """{
                "type": "picture-elements",
                "image": "data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' width='200' height='120'/%3E",
                "elements": [{"type": "state-badge", "entity": "sensor.room_temp", "style": {"left": "50%", "top": "50%"}}],
                "card_mod": { "style": "ha-card { --label-badge-red: initial; --primary-color: #00ff00; }" }
            }""",
            ctx(dark = true),
        )
        val badge = allViews(view).filterIsInstance<PictureStateBadge>().single()
        assertTrue("state-badge ring falls back to --primary-color (#00ff00)", hasPixelCloseTo(renderBitmap(badge), green, tol = 8))
    }

    @Test
    fun energyDistributionLinkFadesOver150MsHonorsAnimatorScaleAndClearsOnCancel() {
        val activeGreen = 0xFF00CC88.toInt()
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        val view = buildAndLayout(
            """{
                "type": "energy-distribution",
                "title": "Energy today",
                "link_dashboard": true,
                "card_mod": { "style": "ha-card { --ha-color-fill-primary-quiet-active: #00cc88; }" }
            }""",
            ctx(dark = true),
        ) as EnergyDistributionCardView
        val button = allViews(view).filterIsInstance<HaButton>().single()
        val downTime = SystemClock.uptimeMillis()
        button.dispatchTouchEvent(MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, button.width / 2f, button.height / 2f, 0))
        // Immediately at t = 0 with animations enabled, the 150ms fade has not reached full opaque #00cc88 yet.
        val atStart = renderBitmap(button).getPixel(2, button.height / 2)
        assertNotEquals("with animations on, press fades over 150ms instead of jumping immediately", activeGreen, atStart)
        // After 160ms the fade completes to #00cc88.
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(160))
        assertTrue("after 150ms fade completes to #00cc88", hasPixelCloseTo(renderBitmap(button), activeGreen, tol = 6))
        // Cancelled touch clears the pressed fill back to transparent after the fade.
        button.dispatchTouchEvent(MotionEvent.obtain(downTime, downTime + 170, MotionEvent.ACTION_CANCEL, button.width / 2f, button.height / 2f, 0))
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(160))
        assertFalse("cancelled touch clears pressed fill", hasPixelCloseTo(renderBitmap(button), activeGreen, tol = 6))

        // With animations disabled (ANIMATOR_DURATION_SCALE = 0), press jumps immediately and cancel clears immediately.
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        val t2 = SystemClock.uptimeMillis()
        button.dispatchTouchEvent(MotionEvent.obtain(t2, t2, MotionEvent.ACTION_DOWN, button.width / 2f, button.height / 2f, 0))
        assertTrue("with animations off, press shows #00cc88 immediately", hasPixelCloseTo(renderBitmap(button), activeGreen, tol = 6))
        button.dispatchTouchEvent(MotionEvent.obtain(t2, t2 + 10, MotionEvent.ACTION_CANCEL, button.width / 2f, button.height / 2f, 0))
        assertFalse("with animations off, cancel clears immediately", hasPixelCloseTo(renderBitmap(button), activeGreen, tol = 6))
    }

    @Test
    fun inheritedBackgroundFromParentContainersSurvivesStaticSurfaceParse() {
        val orange = 0xFFFF8800.toInt()
        val magenta = 0xFFFF00CC.toInt()
        val childJson = """{
            "type": "markdown",
            "content": "Hello",
            "card_mod": { "style": "ha-card { background: var(--saved, #ff00cc); }" }
        }"""
        val cases = listOf(
            "stack->child" to """{
                "type": "vertical-stack",
                "card_mod": { "style": ":host { --saved: #ff8800; }" },
                "cards": [$childJson]
            }""",
            "stack->stack->child" to """{
                "type": "vertical-stack",
                "card_mod": { "style": ":host { --saved: #ff8800; }" },
                "cards": [{ "type": "vertical-stack", "cards": [$childJson] }]
            }""",
            "grid->child" to """{
                "type": "grid",
                "columns": 1,
                "square": false,
                "card_mod": { "style": ":host { --saved: #ff8800; }" },
                "cards": [$childJson]
            }""",
            "conditional->child" to """{
                "type": "vertical-stack",
                "card_mod": { "style": ":host { --saved: #ff8800; }" },
                "cards": [{
                    "type": "conditional",
                    "conditions": [{"condition": "state", "entity": "sensor.bat_soc", "state": "64"}],
                    "card": $childJson
                }]
            }""",
            "mod-card->child" to """{
                "type": "custom:mod-card",
                "card_mod": { "style": ":host { --saved: #ff8800; }" },
                "card": $childJson
            }""",
        )
        for ((name, json) in cases) {
            val view = buildAndLayout(json, ctx(dark = true))
            val leaf = allViews(view).filterIsInstance<CardSurface>().last()
            val bmp = renderBitmap(leaf)
            val px = bmp.getPixel(leaf.width / 2, leaf.height - 4)
            assertTrue("$name child background must inherit #ff8800 (got ${String.format("#%08X", px)})", closeColor(px, orange, tol = 6))
            assertFalse("$name child background must not fall back to #ff00cc", closeColor(px, magenta, tol = 6))
        }
    }

    @Test
    fun haButtonProgressLookAndDisabledStateCancelInFlightPressFade() {
        val activeGreen = 0xFF00CC88.toInt()
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        val store = storeWithEntities()
        val theme = testTheme(dark = true)
        val expectedAccentFill = theme.color("ha-color-fill-primary-loud-resting")
        val pendingCalls = mutableListOf<(Boolean) -> Unit>()
        val session = testSession(
            store,
            callWs = ::answerWs,
            callServiceThen = { _, _, _, _, done -> pendingCalls += done },
        )
        val c = testContext(activity, store, theme, session = session)
        val view = buildAndLayout(
            """{
                "type": "picture-elements",
                "image": "data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' width='240' height='120'/%3E",
                "elements": [{
                    "type": "service-button",
                    "title": "Run",
                    "action": "scene.turn_on",
                    "target": {"entity_id": "scene.party"},
                    "style": {"left": "50%", "top": "50%"}
                }],
                "card_mod": { "style": "ha-card { --ha-color-fill-primary-quiet-active: #00cc88; }" }
            }""",
            c,
        )
        val button = allViews(view).filterIsInstance<HaButton>().single()
        val t0 = SystemClock.uptimeMillis()
        // Tap: ACTION_DOWN starts press fade toward #00cc88; ACTION_UP + PerformClick switches the button
        // to its accent progress look while the press animator is still in flight.
        button.dispatchTouchEvent(MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, button.width / 2f, button.height / 2f, 0))
        button.dispatchTouchEvent(MotionEvent.obtain(t0, t0, MotionEvent.ACTION_UP, button.width / 2f, button.height / 2f, 0))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("tap started service call", 1, pendingCalls.size)
        // Advance through the 150ms fade window: the accent progress fill must never be overwritten.
        for (stepMs in listOf(20L, 60L, 100L)) {
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(stepMs))
            val px = renderBitmap(button).getPixel(4, button.height / 2)
            assertTrue(
                "progress fill stays accent (${String.format("#%08X", expectedAccentFill)}) after +${stepMs}ms, got ${String.format("#%08X", px)}",
                closeColor(px, expectedAccentFill, tol = 6),
            )
            assertFalse("press fade must not paint quiet active green over progress look", closeColor(px, activeGreen, tol = 12))
        }

        // Complete the service call and wait for result to clear, then test setState(enabled = false) mid-fade.
        pendingCalls.removeAt(0)(true)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(2100))
        val t1 = SystemClock.uptimeMillis()
        button.dispatchTouchEvent(MotionEvent.obtain(t1, t1, MotionEvent.ACTION_DOWN, button.width / 2f, button.height / 2f, 0))
        button.setState(enabled = false, loading = false)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(160))
        val disabledPx = renderBitmap(button).getPixel(4, button.height / 2)
        assertEquals("setState(enabled=false) cancels in-flight press fade to transparent", Color.TRANSPARENT, disabledPx)
    }

    @Test
    fun knownColorFunctionWithCalcOrUnparsedArgsKeepsMainFallback() {
        val c = ctx(dark = true)
        val green = 0xFF008000.toInt()
        for (expr in listOf(
            "rgb(calc(0) 128 0)",
            "hsl(calc(120deg) 100% 25%)",
            "hwb(from red h w b)",
            "oklch(banana)",
        )) {
            val sub = VitroCardContext(c.session, c.scope.withLocalVars(mapOf("success-color" to expr)))
            assertEquals("known color function '$expr' keeps primaryInk", c.theme.primaryTextColor, sub.livePaint("success-color"))
        }
        for (invalid in listOf("rgb()", "rgb(calc(0 128 0)", "rgb(0 128 0) extra", "banana(0, 128, 0)")) {
            val sub = VitroCardContext(c.session, c.scope.withLocalVars(mapOf("success-color" to invalid)))
            assertEquals("malformed/unknown '$invalid' becomes transparent", Color.TRANSPARENT, sub.livePaint("success-color"))
        }

        // Solar gauge with --success-color: rgb(calc(0) 128 0) keeps primaryInk (#008000) instead of vanishing.
        val gauge = buildAndLayout(
            """{
                "type": "energy-solar-consumed-gauge",
                "card_mod": { "style": "ha-card { --primary-text-color: #008000; --success-color: rgb(calc(0) 128 0); }" }
            }""",
            ctx(dark = true),
        ) as EnergyGaugeCardView
        val gaugeBmp = renderBitmap(gauge)
        assertTrue(
            "solar gauge arc stays visible in primaryInk (#008000) for rgb(calc(0) 128 0)",
            hasPixelCloseTo(
                gaugeBmp,
                green,
                tol = 10,
                xRange = (gauge.width * 0.25f).roundToInt()..(gauge.width * 0.42f).roundToInt(),
                yRange = (gauge.height * 0.20f).roundToInt()..(gauge.height * 0.55f).roundToInt(),
            ),
        )
    }

    @Test
    fun haButtonPressFadeUsesCssEaseOut() {
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        val view = buildAndLayout(
            """{
                "type": "energy-distribution",
                "title": "Energy today",
                "link_dashboard": true,
                "card_mod": { "style": "ha-card { --ha-color-fill-primary-quiet-active: #00cc88; }" }
            }""",
            ctx(dark = true),
        ) as EnergyDistributionCardView
        val button = allViews(view).filterIsInstance<HaButton>().single()
        val downTime = SystemClock.uptimeMillis()
        button.dispatchTouchEvent(MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, button.width / 2f, button.height / 2f, 0))
        val anim = HaButton::class.java.getDeclaredField("pressAnimator").apply { isAccessible = true }.get(button) as? android.animation.ValueAnimator
            ?: error("expected pressAnimator to be running")
        assertEquals("press fade duration is 150ms", 150L, anim.duration)
        // At 75ms (midpoint of 150ms): CSS ease-out cubic-bezier(0,0,0.58,1) is ~0.684 (alpha ~174),
        // whereas Material standard cubic-bezier(0.4,0,0.2,1) is ~0.775 (alpha ~198).
        val interpMid = anim.interpolator.getInterpolation(0.5f)
        anim.currentPlayTime = 75L
        val midPx = renderBitmap(button).getPixel(4, button.height / 2)
        val midAlpha = Color.alpha(midPx)
        assertTrue(
            "press fade must use CSS ease-out (interp(0.5)~0.684, alpha~174), got interp=$interpMid alpha=$midAlpha",
            interpMid in 0.67f..0.70f && midAlpha in 168..180,
        )
    }

    @Test
    fun plainBrandHaButtonHoverFillPrecedenceAndClearOnDisableLoadingDetach() {
        val hoverBlue = 0xFF2266CC.toInt()
        val activeGreen = 0xFF00CC88.toInt()
        val view = buildAndLayout(
            """{
                "type": "energy-distribution",
                "title": "Energy today",
                "link_dashboard": true,
                "card_mod": {
                    "style": "ha-card { --ha-color-fill-primary-quiet-hover: #2266cc; --ha-color-fill-primary-quiet-active: #00cc88; }"
                }
            }""",
            ctx(dark = true),
        ) as EnergyDistributionCardView
        val button = allViews(view).filterIsInstance<HaButton>().single()
        fun px() = renderBitmap(button).getPixel(4, button.height / 2)

        // Resting and focused: transparent, never tinted.
        assertEquals("resting is transparent", Color.TRANSPARENT, px())
        button.isFocusableInTouchMode = true
        assertTrue(button.requestFocus())
        assertEquals("focus never tints plain brand button", Color.TRANSPARENT, px())

        // Hover shows --ha-color-fill-primary-quiet-hover.
        button.isHovered = true
        assertEquals("hover shows quiet-hover", hoverBlue, px())

        // Pressed wins over hover.
        button.isPressed = true
        assertEquals("pressed wins over hover", activeGreen, px())

        // Releasing press while still hovered returns to hover.
        button.isPressed = false
        assertEquals("release while hovered returns to quiet-hover", hoverBlue, px())

        // Disabled clears hover fill; re-enabling while hovered restores it.
        button.setState(enabled = false, loading = false)
        assertEquals("disabled clears hover fill", Color.TRANSPARENT, px())
        button.setState(enabled = true, loading = true)
        assertEquals("loading clears hover fill", Color.TRANSPARENT, px())
        button.setState(enabled = true, loading = false)
        assertEquals("re-enabled while hovered restores quiet-hover", hoverBlue, px())

        // Detach clears hover fill.
        (button.parent as ViewGroup).removeView(button)
        assertEquals("detach clears hover fill", Color.TRANSPARENT, px())
    }

    @Test
    fun plainBrandHaButtonDrawsKeyboardFocusRingAcrossAllDensitiesAndNotInTouchMode() {
        val focusColor = 0xFF989898.toInt()
        val cardBg = 0xFF1C1C1C.toInt()
        for (density in listOf(1f, 1.33f, 1.5f, 2f, 2.625f)) {
            val c = ctx(dark = true, density = density)
            val card = buildAndLayout(
                """{"type":"energy-distribution","title":"Energy today","link_dashboard":true}""",
                c,
            ) as EnergyDistributionCardView
            val button = allViews(card).filterIsInstance<HaButton>().single()
            val dp = c.dp
            val beforeW = button.width
            val beforeH = button.height

            fun renderCard(): Bitmap = Bitmap.createBitmap(card.width, card.height, Bitmap.Config.ARGB_8888).apply {
                eraseColor(cardBg)
                card.draw(Canvas(this))
            }
            var bx = button.left
            var by = button.top
            var p = button.parent
            while (p is View && p !== card) {
                bx += p.left
                by += p.top
                p = p.parent
            }

            // Keyboard focus (not in touch mode): ring draws outside the pill at offset 2dp..4dp, fill stays untinted.
            button.setDropdownTouchMode(tap = false)
            assertTrue("density=$dp takes keyboard focus", button.requestFocus())
            assertTrue(button.isFocused && !button.isInTouchMode)
            assertEquals("density=$dp width unchanged", beforeW, button.width)
            assertEquals("density=$dp height unchanged", beforeH, button.height)

            val kbBmp = renderCard()
            val sampleX = bx + button.width / 2
            val innerY = by + button.height / 2
            assertEquals("density=$dp pill interior untinted on focus", cardBg, kbBmp.getPixel(bx + button.paddingLeft / 2, innerY))
            val ringMidY = by - Math.round(3f * dp)
            assertEquals("density=$dp ring painted at 3dp above pill", focusColor, kbBmp.getPixel(sampleX, ringMidY))
            val gapY = by - Math.round(1f * dp)
            assertEquals("density=$dp gap stays background at 1dp above pill", cardBg, kbBmp.getPixel(sampleX, gapY))
            kbBmp.recycle()

            // Touch mode: no ring draws even while focused.
            button.isFocusableInTouchMode = true
            button.setDropdownTouchMode(tap = true)
            org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(
                button.viewTreeObserver,
                "dispatchOnTouchModeChanged",
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, true),
            )
            assertTrue(button.isFocused && button.isInTouchMode)
            val touchBmp = renderCard()
            assertEquals("density=$dp touch mode draws no ring", cardBg, touchBmp.getPixel(sampleX, ringMidY))
            touchBmp.recycle()

            // Hover & press still work on the quiet button.
            button.isHovered = true
            val hoverBmp = renderCard()
            assertEquals(
                "density=$dp hover fill",
                c.theme.color("ha-color-fill-primary-quiet-hover"),
                hoverBmp.getPixel(bx + button.paddingLeft / 2, innerY),
            )
            hoverBmp.recycle()
            button.isPressed = true
            val pressBmp = renderCard()
            assertEquals(
                "density=$dp press fill",
                c.theme.color("ha-color-fill-primary-quiet-active"),
                pressBmp.getPixel(bx + button.paddingLeft / 2, innerY),
            )
            pressBmp.recycle()
            button.isPressed = false
            button.isHovered = false
            button.clearFocus()
        }
    }
}
