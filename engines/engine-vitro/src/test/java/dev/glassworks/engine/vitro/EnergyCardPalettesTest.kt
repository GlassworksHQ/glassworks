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
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EnergyDistributionCardView
import dev.glassworks.engine.vitro.cards.EnergyFlowDots
import dev.glassworks.engine.vitro.cards.EnergyFlowStill
import dev.glassworks.engine.vitro.cards.EnergyGaugeCardView
import dev.glassworks.engine.vitro.cards.EnergyGridBalanceCardView
import dev.glassworks.engine.vitro.cards.EnergySourcesTableCardView
import dev.glassworks.engine.vitro.cards.EnergyTip
import dev.glassworks.engine.vitro.cards.GaugeCanvasView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.FrontendLocale
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.energy.CompareMode
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ExactHeight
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
import java.io.File
import java.time.Instant
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Verifies that the four remaining Energy cards (`energy-sources-table`, `energy-distribution`,
 * the four `energy-*-gauge` cards, and `energy-grid-balance`) resolve their CSS variables from
 * the enclosing stack and card scopes matching Home Assistant's upstream frontend, update on
 * live card_mod template changes and withdrawals, and do no extra work per animated frame (#5443).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1000dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EnergyCardPalettesTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val now = Instant.parse("2026-11-12T16:08:00Z").toEpochMilli()
    private val six = Instant.parse("2026-11-12T12:00:00Z").toEpochMilli()
    private val zone = java.util.TimeZone.getDefault()
    private val kept get() = RuntimeEnvironment.getApplication().getSharedPreferences("vitro_energy", Context.MODE_PRIVATE)
    private val left = graphWorkLeft()

    private val fullSources = JSONArray(
        """[
            {"type":"home","stat_energy_to":"sensor.home_in","name":"Main House"},
            {"type":"grid","stat_energy_from":"sensor.grid_in","stat_energy_to":"sensor.grid_out","stat_cost":"sensor.grid_cost","stat_compensation":"sensor.grid_comp"},
            {"type":"solar","stat_energy_from":"sensor.solar"},
            {"type":"battery","stat_energy_from":"sensor.bat_out","stat_energy_to":"sensor.bat_in","stat_soc":"sensor.bat_soc"},
            {"type":"gas","stat_energy_from":"sensor.gas","stat_cost":"sensor.gas_cost"},
            {"type":"water","stat_energy_from":"sensor.water"}
        ]""",
    )

    private var sources: JSONArray = fullSources
    private var fossilShares: Map<Long, Double> = mapOf(six to 0.70, six + 3_600_000L to 0.70)
    private var includeCompare = false
    private val defaultGrowth = mapOf(
        "sensor.home_in" to listOf(4.2, 3.8),
        "sensor.grid_in" to listOf(3.0, 2.0),
        "sensor.grid_out" to listOf(0.8, 0.4),
        "sensor.grid_cost" to listOf(0.9, 0.6),
        "sensor.grid_comp" to listOf(0.15, 0.08),
        "sensor.solar" to listOf(2.4, 3.1),
        "sensor.bat_in" to listOf(1.1, 0.5),
        "sensor.bat_out" to listOf(0.9, 1.2),
        "sensor.gas" to listOf(1.6, 1.2),
        "sensor.gas_cost" to listOf(0.5, 0.4),
        "sensor.water" to listOf(45.0, 35.0),
    )
    private var growth = defaultGrowth

    private var answerEnergyPrefs = true
    private val templateCallbacks = LinkedHashMap<String, (String) -> Unit>()

    private fun answerWs(msg: JSONObject, done: (Boolean, Any?, JSONObject?) -> Unit) {
        when (msg.getString("type")) {
            "energy/get_prefs" -> if (answerEnergyPrefs) done(
                true,
                JSONObject()
                    .put("energy_sources", sources)
                    .put("device_consumption", JSONArray())
                    .put("device_consumption_water", JSONArray())
                    .put("device_consumption_gas", JSONArray()),
                null,
            )
            "energy/info" -> done(
                true,
                JSONObject().put("cost_sensors", JSONObject()).put("solar_forecast_domains", JSONArray()),
                null,
            )
            "energy/fossil_energy_consumption" -> {
                val out = JSONObject()
                for ((t, frac) in fossilShares) {
                    val gridVal = growth["sensor.grid_in"]?.firstOrNull() ?: 3.0
                    out.put(Instant.ofEpochMilli(t).toString(), gridVal * frac)
                }
                done(true, out, null)
            }
            "get_panels" -> done(true, JSONObject().put("energy", JSONObject().put("url_path", "energy")), null)
            "recorder/get_statistics_metadata" -> {
                val ids = msg.getJSONArray("statistic_ids").let { a -> (0 until a.length()).map(a::getString) }
                done(
                    true,
                    JSONArray(
                        ids.map { id ->
                            val unit = when (id) {
                                "sensor.gas" -> "m³"
                                "sensor.water" -> "L"
                                "sensor.grid_cost", "sensor.grid_comp", "sensor.gas_cost" -> "USD"
                                else -> "kWh"
                            }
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
                val startTime = msg.optString("start_time")
                val isCompare = includeCompare && startTime.startsWith("2026-11-11")
                val out = JSONObject()
                for (id in ids) {
                    growth[id]?.let { values ->
                        out.put(
                            id,
                            JSONArray(
                                values.mapIndexed { i, v ->
                                    val scaled = if (isCompare) v * 0.8 else v
                                    JSONObject()
                                        .put("start", six + i * 3_600_000L)
                                        .put("end", six + (i + 1) * 3_600_000L)
                                        .put("change", scaled)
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
        Settings.Global.putFloat(activity.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        kept.edit().clear().commit()
        sources = fullSources
        growth = defaultGrowth
        fossilShares = mapOf(six to 0.70, six + 3_600_000L to 0.70)
        includeCompare = false
        answerEnergyPrefs = true
        templateCallbacks.clear()
        setCo2Signal(true)
    }

    private fun setCo2Signal(enabled: Boolean) {
        HaDisplay.reset()
        if (enabled) {
            HaDisplay.applyRegistry(
                JSONObject().put(
                    "entities",
                    JSONArray().put(
                        JSONObject()
                            .put("ei", "sensor.co2_signal_grid_fossil_fuel_percentage")
                            .put("pl", "co2signal"),
                    ),
                ),
            )
        }
    }

    @After
    fun tearDown() {
        drain()
        EnergyTip.close()
        HaDisplay.reset()
        kept.edit().clear().commit()
        HaLocale.set(FrontendLocale(), notify = false)
        java.util.TimeZone.setDefault(zone)
        HaLocale.deviceZoneChanged(null)
    }

    private fun storeWithEntities(): EntityStore = EntityStore().apply {
        for (s in listOf(
            EntityState("sensor.bat_soc", "78", mapOf("friendly_name" to "Battery SoC", "unit_of_measurement" to "%")),
            EntityState(
                "sensor.co2_signal_grid_fossil_fuel_percentage",
                "42",
                mapOf("friendly_name" to "CO2 Signal", "country_code" to "US", "unit_of_measurement" to "%"),
            ),
            EntityState("sensor.solar", "5.5", mapOf("friendly_name" to "Roof Solar", "unit_of_measurement" to "kWh")),
            EntityState("sensor.grid_in", "5.0", mapOf("friendly_name" to "Grid Import", "unit_of_measurement" to "kWh")),
            EntityState("sensor.grid_out", "1.2", mapOf("friendly_name" to "Grid Export", "unit_of_measurement" to "kWh")),
            EntityState("sensor.gas", "2.8", mapOf("friendly_name" to "Gas Meter", "unit_of_measurement" to "m³")),
            EntityState("sensor.water", "80", mapOf("friendly_name" to "Water Meter", "unit_of_measurement" to "L")),
        )) putLocal(s)
        markSnapshot(emptySet())
    }

    private fun mountStack(
        stackJson: String,
        theme: ResolvedTheme = ThemeResolver.resolve(ThemeCatalog(), false),
        widthPx: Int = 520,
        context: Context = activity,
    ): Pair<VitroView, View> {
        val store = storeWithEntities()
        val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val container = activity.findViewById<ViewGroup>(android.R.id.content)
        container.removeAllViews()
        container.addView(root, ViewGroup.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        val ctx = VitroCardContext(
            context = context,
            haBase = "http://192.0.2.10:8123",
            store = store,
            theme = theme,
            resources = emptyList(),
            accessToken = { "tok" },
            haConfig = {
                JSONObject()
                    .put("time_zone", "UTC")
                    .put("location_name", "Maple House")
                    .put("currency", "USD")
                    .put("version", "2026.12.4")
            },
            callService = { _, _, _, _ -> },
            callWs = ::answerWs,
            navigate = {},
            openMoreInfo = {},
            fetchHistory = { _, _, done -> done(emptyMap()) },
            subscribeTemplate = { tpl, onRendered ->
                templateCallbacks[tpl] = onRendered
                { templateCallbacks.remove(tpl) }
            },
            now = { now },
        )
        val vitro = VitroView(context, store, Color.WHITE).apply { useTestSession(ctx.session) }
        val card = LovelaceParser.parseCard(JSONObject(stackJson))
        val built = vitro.buildCard(card, ctx, false)
        root.addView(built, LinearLayout.LayoutParams(widthPx, ViewGroup.LayoutParams.WRAP_CONTENT))
        drain()
        layoutAt(root, widthPx)
        drain()
        layoutAt(root, widthPx)
        return vitro to built
    }

    private fun layoutAt(view: View, widthPx: Int) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private fun drain() {
        awaitGraphWork(left)
        repeat(6) { shadowOf(Looper.getMainLooper()).idle() }
    }

    private fun renderBitmap(v: View): Bitmap {
        val w = v.width.coerceAtLeast(1)
        val h = v.height.coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)
        v.draw(canvas)
        return bmp
    }

    private fun Bitmap.containsColor(target: Int, tolerance: Int = 8): Boolean {
        val tr = Color.red(target)
        val tg = Color.green(target)
        val tb = Color.blue(target)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val p = getPixel(x, y)
                if (Color.alpha(p) >= 200 &&
                    abs(Color.red(p) - tr) <= tolerance &&
                    abs(Color.green(p) - tg) <= tolerance &&
                    abs(Color.blue(p) - tb) <= tolerance
                ) return true
            }
        }
        return false
    }

    private fun View.allDescendants(): List<View> = buildList {
        add(this@allDescendants)
        if (this@allDescendants is ViewGroup) {
            for (i in 0 until childCount) addAll(getChildAt(i).allDescendants())
        }
    }

    private inline fun <reified T : View> View.findAll(): List<T> = allDescendants().filterIsInstance<T>()

    // -------------------------------------------------------------------------
    // 1. energy-sources-table
    // -------------------------------------------------------------------------

    @Test
    fun sourcesTableReadsStackAndCardHostSwatchesIgnoringInnerHaCardAndUpdatesLive() {
        includeCompare = true
        kept.edit().putBoolean("energy_lovelace:compare", true).commit()

        val stackSolar = 0xFFE91E63.toInt()
        val stackGridIn = 0xFF00BFA5.toInt()
        val stackGridOut = 0xFF6A1B9A.toInt()
        val stackBatIn = 0xFF3949AB.toInt()
        val stackBatOut = 0xFF00897B.toInt()
        val stackGas = 0xFFD84315.toInt()
        val stackWater = 0xFF0277BD.toInt()
        val stackHome = 0xFF558B2F.toInt()
        val innerSolarIgnored = 0xFF111111.toInt()
        val innerPrimaryText = 0xFF1A237E.toInt()
        val innerSecondaryText = 0xFF4A148C.toInt()
        val innerDivider = 0xFFC2185B.toInt()
        val liveSolar = 0xFF00C853.toInt()

        val stackTpl = ":host { {{ 'x' }} }"
        val (_, built) = mountStack(
            """{
                "type": "vertical-stack",
                "card_mod": { "style": "$stackTpl" },
                "cards": [
                    {
                        "type": "energy-sources-table",
                        "title": "Sources",
                        "card_mod": {
                            "style": "ha-card { --energy-solar-color: #111111; --primary-text-color: #1a237e; --secondary-text-color: #4a148c; --divider-color: #c2185b; }"
                        }
                    }
                ]
            }""",
            widthPx = 560,
        )
        val table = built.findAll<EnergySourcesTableCardView>().single()
        table.collection?.let {
            it.setCompare(CompareMode.PREVIOUS)
            it.refresh()
        }
        drain()
        val cb = templateCallbacks.getValue(stackTpl)

        // Deliver stack palette: swatches come from getComputedStyle(this) (= host), NOT inner ha-card.
        cb(
            """
            :host {
                --energy-solar-color: #e91e63;
                --energy-grid-consumption-color: #00bfa5;
                --energy-grid-return-color: #6a1b9a;
                --energy-battery-in-color: #3949ab;
                --energy-battery-out-color: #00897b;
                --energy-gas-color: #d84315;
                --energy-water-color: #0277bd;
                --primary-color: #558b2f;
            }
            """.trimIndent(),
        )
        drain()
        layoutAt(built, 560)

        val bmp = renderBitmap(table)
        assertTrue("solar swatch uses stack :host color", bmp.containsColor(stackSolar))
        assertFalse("inner ha-card --energy-solar-color must NOT change swatch (getComputedStyle(this))", bmp.containsColor(innerSolarIgnored))
        assertTrue("grid consumption swatch uses stack :host color", bmp.containsColor(stackGridIn))
        assertTrue("grid return swatch uses stack :host color", bmp.containsColor(stackGridOut))
        assertTrue("battery in swatch uses stack :host color", bmp.containsColor(stackBatIn))
        assertTrue("battery out swatch uses stack :host color", bmp.containsColor(stackBatOut))
        assertTrue("gas swatch uses stack :host color", bmp.containsColor(stackGas))
        assertTrue("water swatch uses stack :host color", bmp.containsColor(stackWater))
        assertTrue("home swatch uses stack :host --primary-color", bmp.containsColor(stackHome))
        assertTrue("row divider uses inner ha-card --divider-color", bmp.containsColor(innerDivider))

        val texts = table.findAll<TextView>().filter { it.visibility == View.VISIBLE && it.text.isNotEmpty() }
        assertTrue("table primary text uses inner ha-card --primary-text-color", texts.any { it.currentTextColor == innerPrimaryText })
        assertTrue("table compared secondary text uses inner ha-card --secondary-text-color", texts.any { it.currentTextColor == innerSecondaryText })

        // Live template update + withdrawal on the attached first stack.
        cb(":host { --energy-solar-color: #00c853; }")
        drain()
        val updatedBmp = renderBitmap(table)
        assertTrue("live template updates solar swatch", updatedBmp.containsColor(liveSolar))
        assertFalse("old stack solar gone after live update", updatedBmp.containsColor(stackSolar))

        cb(":host { }")
        drain()
        val withdrawnBmp = renderBitmap(table)
        val stockSolar = ThemeResolver.resolve(ThemeCatalog(), false).color("energy-solar-color")
        assertTrue("withdrawn solar returns to theme default", withdrawnBmp.containsColor(stockSolar))
        assertFalse("live solar gone after withdrawal", withdrawnBmp.containsColor(liveSolar))

        // Card's own :host rule overrides stack's :host rule.
        val (_, cardHostBuilt) = mountStack(
            """{
                "type": "vertical-stack",
                "card_mod": { "style": ":host { --energy-solar-color: #e91e63; }" },
                "cards": [
                    {
                        "type": "energy-sources-table",
                        "card_mod": { "style": ":host { --energy-solar-color: #00c853; }" }
                    }
                ]
            }""",
            widthPx = 560,
        )
        val cardHostTable = cardHostBuilt.findAll<EnergySourcesTableCardView>().single()
        val cardHostBmp = renderBitmap(cardHostTable)
        assertTrue("card :host overrides stack :host for solar swatch", cardHostBmp.containsColor(liveSolar))
        assertFalse("stack solar replaced by card :host", cardHostBmp.containsColor(stackSolar))
        assertEquals("card :host parsed once", 1, cardHostTable.hostPalette.hostParseCount)
    }

    // -------------------------------------------------------------------------
    // 2. energy-distribution
    // -------------------------------------------------------------------------

    @Test
    fun distributionReadsEveryColorFromStackAndHaCardAndUpdatesLive() {
        val stackTpl = ":host { {{ 'd' }} }"
        val (_, built) = mountStack(
            """{
                "type": "vertical-stack",
                "card_mod": { "style": "$stackTpl" },
                "cards": [
                    {
                        "type": "energy-distribution",
                        "title": "Energy Flow",
                        "link_dashboard": true,
                        "card_mod": {
                            "style": "ha-card { --energy-gas-color: #b71c1c; --divider-color: #ad1457; }"
                        }
                    }
                ]
            }""",
            widthPx = 540,
        )
        val card = built.findAll<EnergyDistributionCardView>().single()
        val still = card.findAll<EnergyFlowStill>().single()
        val dots = card.findAll<EnergyFlowDots>().single()
        val cb = templateCallbacks.getValue(stackTpl)

        val cLowCarbon = 0xFF1B5E20.toInt()
        val cSolar = 0xFFE91E63.toInt()
        val cGas = 0xFFB71C1C.toInt() // from inner ha-card
        val cWater = 0xFF006064.toInt()
        val cGridIn = 0xFF311B92.toInt()
        val cGridOut = 0xFF880E4F.toInt()
        val cBatIn = 0xFF004D40.toInt()
        val cBatOut = 0xFFE65100.toInt()
        val cPrimaryText = 0xFF263238.toInt()
        val cSecondaryText = 0xFF5D4037.toInt()
        val cDivider = 0xFFAD1457.toInt()

        cb(
            """
            :host {
                --energy-non-fossil-color: #1b5e20;
                --energy-solar-color: #e91e63;
                --energy-water-color: #006064;
                --energy-grid-consumption-color: #311b92;
                --energy-grid-return-color: #880e4f;
                --energy-battery-in-color: #004d40;
                --energy-battery-out-color: #e65100;
                --primary-text-color: #263238;
                --secondary-text-color: #5d4037;
            }
            """.trimIndent(),
        )
        drain()
        layoutAt(built, 540)

        val byName = still.lines.associateBy { it.name }
        assertEquals("lowCarbon line", cLowCarbon, byName.getValue("lowCarbon").color)
        assertEquals("solar line", cSolar, byName.getValue("solar").color)
        assertEquals("gas line from inner ha-card", cGas, byName.getValue("gas").color)
        assertEquals("water line", cWater, byName.getValue("water").color)
        assertEquals("grid consumption line", cGridIn, byName.getValue("grid").color)
        assertEquals("grid return line", cGridOut, byName.getValue("return").color)
        assertEquals("battery in line", cBatIn, byName.getValue("battery-solar").color)
        assertEquals("battery out line", cBatOut, byName.getValue("battery-house").color)

        val icons = still.findAll<MdiIconView>()
        val texts = still.findAll<TextView>()
        assertTrue("low-carbon icon tinted with --energy-non-fossil-color", icons.any { it.tintColor == cLowCarbon })
        assertTrue("default circle icon tinted with --primary-text-color", icons.any { it.tintColor == cPrimaryText })
        assertTrue("grid return arrow/text colored", texts.any { it.currentTextColor == cGridOut })
        assertTrue("grid consumption text colored", texts.any { it.currentTextColor == cGridIn })
        assertTrue("battery in text colored", texts.any { it.currentTextColor == cBatIn })
        assertTrue("battery out text colored", texts.any { it.currentTextColor == cBatOut })
        assertTrue("circle label colored with --secondary-text-color", texts.any { it.currentTextColor == cSecondaryText })

        val bmp = renderBitmap(card)
        assertTrue("low-carbon rendered", bmp.containsColor(cLowCarbon))
        assertTrue("solar rendered", bmp.containsColor(cSolar))
        assertTrue("gas from ha-card rendered", bmp.containsColor(cGas))
        assertTrue("water rendered", bmp.containsColor(cWater))
        assertTrue("grid-in rendered", bmp.containsColor(cGridIn))
        assertTrue("grid-out rendered", bmp.containsColor(cGridOut))
        assertTrue("battery-in rendered", bmp.containsColor(cBatIn))
        assertTrue("battery-out rendered", bmp.containsColor(cBatOut))
        assertTrue("link_dashboard divider uses ha-card --divider-color", bmp.containsColor(cDivider))

        // Draw animated dots over 20 frames (advancing the clock so dots travel across flowBox) with zero per-frame resolves.
        val resolvesBeforeDots = still.paletteResolves
        val dotBmp = Bitmap.createBitmap(dots.width.coerceAtLeast(1), dots.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val dotCanvas = Canvas(dotBmp)
        var sawSolarDot = false
        var sawGasDot = false
        for (f in 0 until 20) {
            dotCanvas.drawColor(Color.WHITE)
            dots.draw(dotCanvas)
            if (dotBmp.containsColor(cSolar)) sawSolarDot = true
            if (dotBmp.containsColor(cGas)) sawGasDot = true
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(120))
        }
        assertEquals("moving dots do zero palette resolves per frame", resolvesBeforeDots, still.paletteResolves)
        assertTrue("moving dots draw overridden solar color", sawSolarDot)
        assertTrue("moving dots draw overridden gas color from ha-card", sawGasDot)

        // Battery SoC live update changes the battery icon itself and keeps its overridden --primary-text-color without extra palette resolves.
        val batIconBefore = still.findAll<MdiIconView>().single { it.icon.startsWith("mdi:battery") }
        val iconNameBefore = batIconBefore.icon
        assertEquals(cPrimaryText, batIconBefore.tintColor)
        card.surfaceContext.store.putLocal(
            EntityState("sensor.bat_soc", "30", mapOf("friendly_name" to "Battery SoC", "unit_of_measurement" to "%")),
        )
        drain()
        val batIconAfter = still.findAll<MdiIconView>().single { it.icon.startsWith("mdi:battery") }
        assertNotEquals("showCharge updated the battery icon for 30%", iconNameBefore, batIconAfter.icon)
        assertEquals("showCharge keeps overridden primary text tint on the battery icon", cPrimaryText, batIconAfter.tintColor)
        assertEquals("showCharge does zero extra palette resolves", resolvesBeforeDots, still.paletteResolves)

        // Live template change + withdrawal while the first stack is still attached.
        val cSolarLive = 0xFF00C853.toInt()
        cb(":host { --energy-solar-color: #00c853; }")
        drain()
        assertEquals("live solar line updated", cSolarLive, still.lines.single { it.name == "solar" }.color)
        assertTrue("live solar circle updated", renderBitmap(still).containsColor(cSolarLive))

        cb(":host { }")
        drain()
        val stockSolar = ThemeResolver.resolve(ThemeCatalog(), false).color("energy-solar-color")
        assertEquals("withdrawn solar line returns to theme default", stockSolar, still.lines.single { it.name == "solar" }.color)
        val withdrawnStillBmp = renderBitmap(still)
        assertTrue("withdrawn solar circle returns to theme default", withdrawnStillBmp.containsColor(stockSolar))
        assertFalse("live solar circle color gone after withdrawal", withdrawnStillBmp.containsColor(cSolarLive))

        // Home border without ring uses --primary-color; inactive battery-grid line uses --primary-text-color.
        sources = JSONArray(
            """[
                {"type":"grid","stat_energy_from":"sensor.grid_in"},
                {"type":"battery","stat_energy_from":"sensor.bat_out","stat_energy_to":"sensor.bat_in"}
            ]""",
        )
        fossilShares = emptyMap()
        setCo2Signal(false)
        growth = defaultGrowth + ("sensor.bat_in" to listOf(0.0, 0.0))
        val (_, homeOnlyBuilt) = mountStack(
            """{
                "type": "vertical-stack",
                "card_mod": { "style": ":host { --primary-color: #d500f9; --primary-text-color: #3e2723; }" },
                "cards": [{ "type": "energy-distribution" }]
            }""",
            widthPx = 540,
        )
        val homeOnlyStill = homeOnlyBuilt.findAll<EnergyFlowStill>().single()
        assertEquals(
            "inactive battery-grid line uses --primary-text-color",
            0xFF3E2723.toInt(),
            homeOnlyStill.lines.single { it.name == "battery-grid" }.color,
        )
        assertTrue("home circle border without ring uses --primary-color", renderBitmap(homeOnlyStill).containsColor(0xFFD500F9.toInt()))
    }

    // -------------------------------------------------------------------------
    // 3. Energy gauges (all 4 kinds)
    // -------------------------------------------------------------------------

    @Test
    fun energyGaugesReadSeverityLevelsNeedleTrackAndInfoFromStackAndHaCardAndUpdateLive() {
        val stackTpl = ":host { {{ 'g' }} }"
        val (_, built) = mountStack(
            """{
                "type": "vertical-stack",
                "card_mod": { "style": "$stackTpl" },
                "cards": [
                    {
                        "type": "energy-grid-neutrality-gauge",
                        "card_mod": { "style": "ha-card { --card-background-color: #00e5ff; }" }
                    },
                    { "type": "energy-self-sufficiency-gauge" },
                    { "type": "energy-solar-consumed-gauge" },
                    { "type": "energy-carbon-consumed-gauge" }
                ]
            }""",
            widthPx = 360,
        )
        val gauges = built.findAll<EnergyGaugeCardView>()
        assertEquals(4, gauges.size)
        val (neutrality, sufficiency, solar, carbon) = gauges
        val cb = templateCallbacks.getValue(stackTpl)

        val cReturn = 0xFF6A1B9A.toInt()
        val cConsumption = 0xFFE91E63.toInt()
        val cTrack = 0xFFC5E1A5.toInt()
        val cInk = 0xFF1A237E.toInt()
        val cInfoIcon = 0xFFBF360C.toInt()
        val cNeedleStroke = 0xFF00E5FF.toInt() // from neutrality's ha-card
        val cInfo = 0xFF00BFA5.toInt()
        val cWarning = 0xFFD50000.toInt()
        val cSuccess = 0xFF2962FF.toInt()
        val cError = 0xFF4A148C.toInt()

        cb(
            """
            :host {
                --energy-grid-return-color: #6a1b9a;
                --energy-grid-consumption-color: #e91e63;
                --primary-background-color: #c5e1a5;
                --primary-text-color: #1a237e;
                --secondary-text-color: #bf360c;
                --info-color: #00bfa5;
                --warning-color: #d50000;
                --success-color: #2962ff;
                --error-color: #4a148c;
            }
            """.trimIndent(),
        )
        drain()
        layoutAt(built, 360)

        // Neutrality gauge: return & consumption levels, needle fill & stroke, track, name, info icon.
        val neutDial = neutrality.findAll<GaugeCanvasView>().single()
        assertEquals("neutrality needle stroke from inner ha-card --card-background-color", cNeedleStroke, neutDial.needleStroke)
        val neutBmp = renderBitmap(neutrality)
        assertTrue("neutrality return level uses stack --energy-grid-return-color", neutBmp.containsColor(cReturn))
        assertTrue("neutrality consumption level uses stack --energy-grid-consumption-color", neutBmp.containsColor(cConsumption))
        assertTrue("neutrality needle/text uses stack --primary-text-color", neutBmp.containsColor(cInk))
        assertTrue("neutrality needle stroke rendered", neutBmp.containsColor(cNeedleStroke))
        assertEquals("neutrality info icon uses stack --secondary-text-color", cInfoIcon, neutrality.findAll<MdiIconView>().single().tintColor)
        assertTrue("neutrality label uses stack --primary-text-color", neutrality.findAll<TextView>().any { it.visibility == View.VISIBLE && it.currentTextColor == cInk })

        // Self-sufficiency (~49% < 50% -> --warning-color), Solar consumed (>75% -> --success-color), Carbon (~59% -> --info-color).
        val suffBmp = renderBitmap(sufficiency)
        assertTrue("self-sufficiency track uses stack --primary-background-color", suffBmp.containsColor(cTrack))
        assertTrue("self-sufficiency (<50%) arc uses stack --warning-color", suffBmp.containsColor(cWarning))

        val solarBmp = renderBitmap(solar)
        assertTrue("solar-consumed (>75%) arc uses stack --success-color", solarBmp.containsColor(cSuccess))
        assertTrue("solar-consumed track uses stack --primary-background-color", solarBmp.containsColor(cTrack))

        val carbonBmp = renderBitmap(carbon)
        assertTrue("carbon-consumed arc uses stack --info-color", carbonBmp.containsColor(cInfo))

        // Live template change + withdrawal while the first stack is still attached.
        val cLiveSuccess = 0xFFFF1744.toInt()
        cb(":host { --success-color: #ff1744; --energy-grid-consumption-color: #ff1744; }")
        drain()
        assertTrue("live solar gauge updates to new --success-color", renderBitmap(solar).containsColor(cLiveSuccess))
        assertTrue("live neutrality gauge updates to new --energy-grid-consumption-color", renderBitmap(neutrality).containsColor(cLiveSuccess))

        cb(":host { }")
        drain()
        val stockTheme = ThemeResolver.resolve(ThemeCatalog(), false)
        assertTrue("withdrawn solar gauge restores theme --success-color", renderBitmap(solar).containsColor(stockTheme.color("success-color")))
        assertFalse("live color gone after withdrawal", renderBitmap(solar).containsColor(cLiveSuccess))

        // Check --error-color (<10%, >0% so the arc draws visibly) on carbon gauge too.
        fossilShares = mapOf(six to 0.78, six + 3_600_000L to 0.78)
        sources = JSONArray("""[{"type":"grid","stat_energy_from":"sensor.grid_in"}]""")
        val (_, redCarbonBuilt) = mountStack(
            """{
                "type": "vertical-stack",
                "card_mod": { "style": ":host { --error-color: #4a148c; --warning-color: #d50000; }" },
                "cards": [{ "type": "energy-carbon-consumed-gauge" }]
            }""",
            widthPx = 360,
        )
        assertTrue("carbon (<10%) uses stack --error-color", renderBitmap(redCarbonBuilt.findAll<EnergyGaugeCardView>().single()).containsColor(cError))
    }

    // -------------------------------------------------------------------------
    // 4. energy-grid-balance
    // -------------------------------------------------------------------------

    @Test
    fun gridBalanceReadsEveryColorFromStackAndHaCardAndUpdatesLive() {
        val stackTpl = ":host { {{ 'b' }} }"
        val (_, built) = mountStack(
            """{
                "type": "vertical-stack",
                "card_mod": { "style": "$stackTpl" },
                "cards": [
                    {
                        "type": "energy-grid-balance",
                        "card_mod": {
                            "style": "ha-card { --state-inactive-color: #004d40; }"
                        }
                    }
                ]
            }""",
            widthPx = 460,
        )
        val balance = built.findAll<EnergyGridBalanceCardView>().single()
        val cb = templateCallbacks.getValue(stackTpl)

        val cBought = 0xFFE91E63.toInt()
        val cSold = 0xFF00BFA5.toInt()
        val cPrimary = 0xFF1A237E.toInt()
        val cSecondary = 0xFF4A148C.toInt()
        val cIcon = 0xFF004D40.toInt() // from inner ha-card

        cb(
            """
            :host {
                --energy-grid-consumption-color: #e91e63;
                --energy-grid-return-color: #00bfa5;
                --primary-text-color: #1a237e;
                --secondary-text-color: #4a148c;
            }
            """.trimIndent(),
        )
        drain()
        layoutAt(built, 460)

        assertEquals("tower icon uses inner ha-card --state-inactive-color", cIcon, balance.findAll<MdiIconView>().single().tintColor)
        val texts = balance.findAll<TextView>().filter { it.visibility == View.VISIBLE && it.text.isNotEmpty() }
        assertTrue("title uses stack --primary-text-color", texts.any { it.currentTextColor == cPrimary })
        assertTrue("operators use stack --secondary-text-color", texts.any { it.text.toString() == "-" && it.currentTextColor == cSecondary })
        assertTrue("imported equation uses stack --energy-grid-consumption-color", texts.any { it.currentTextColor == cBought })
        assertTrue("exported equation uses stack --energy-grid-return-color", texts.any { it.currentTextColor == cSold })

        val barView = balance.findAll<View>().single { it.javaClass.simpleName == "Bar" }
        val barBmp = renderBitmap(barView)
        assertTrue("bar net import fill uses stack --energy-grid-consumption-color", barBmp.containsColor(cBought))
        assertTrue("bar center line uses stack --primary-text-color", barBmp.containsColor(cPrimary))

        // Repeated draws do zero extra palette resolves.
        val resolvesBeforeDraw = balance.paletteResolves
        repeat(5) { renderBitmap(barView) }
        assertEquals("bar redraws do zero palette resolves", resolvesBeforeDraw, balance.paletteResolves)

        // Live update + withdrawal on both equation and bar itself.
        val cLiveBought = 0xFF6200EA.toInt()
        cb(":host { --energy-grid-consumption-color: #6200ea; }")
        drain()
        assertTrue("live equation updates imported color", balance.findAll<TextView>().any { it.currentTextColor == cLiveBought })
        val liveBarBmp = renderBitmap(barView)
        assertTrue("live bar updates net fill color", liveBarBmp.containsColor(cLiveBought))
        assertFalse("old bar fill gone after live update", liveBarBmp.containsColor(cBought))

        cb(":host { }")
        drain()
        val stockBought = ThemeResolver.resolve(ThemeCatalog(), false).color("energy-grid-consumption-color")
        assertTrue("withdrawn equation restores stock consumption color", balance.findAll<TextView>().any { it.currentTextColor == stockBought })
        val withdrawnBarBmp = renderBitmap(barView)
        assertTrue("withdrawn bar restores stock consumption color", withdrawnBarBmp.containsColor(stockBought))
        assertFalse("live bar fill gone after withdrawal", withdrawnBarBmp.containsColor(cLiveBought))
    }

    @Test
    fun gridBalanceTitleUsesTileInfoPrimaryColorDistinctFromCenterLine() {
        val stackTpl = ":host { {{ 't' }} }"
        val (_, built) = mountStack(
            """{
                "type": "vertical-stack",
                "card_mod": { "style": "$stackTpl" },
                "cards": [{ "type": "energy-grid-balance", "title": "Grid Balance" }]
            }""",
            widthPx = 460,
        )
        val balance = built.findAll<EnergyGridBalanceCardView>().single()
        val barView = balance.findAll<View>().single { it.javaClass.simpleName == "Bar" }
        val cb = templateCallbacks.getValue(stackTpl)

        val cTitle = 0xFFD84315.toInt()
        val cPrimary = 0xFF1A237E.toInt()
        val cLiveTitle = 0xFF00C853.toInt()

        cb(":host { --ha-tile-info-primary-color: #d84315; --primary-text-color: #1a237e; }")
        drain()
        val titleView = balance.findAll<TextView>().single { it.text.toString() == "Grid Balance" }
        assertEquals("grid balance title follows --ha-tile-info-primary-color", cTitle, titleView.currentTextColor)
        val barBmp = renderBitmap(barView)
        assertTrue("center line stays on --primary-text-color", barBmp.containsColor(cPrimary))
        assertFalse("center line does not take --ha-tile-info-primary-color", barBmp.containsColor(cTitle))

        cb(":host { --ha-tile-info-primary-color: #00c853; --primary-text-color: #1a237e; }")
        drain()
        assertEquals("live --ha-tile-info-primary-color updates title", cLiveTitle, titleView.currentTextColor)

        cb(":host { --primary-text-color: #1a237e; }")
        drain()
        assertEquals("withdrawn --ha-tile-info-primary-color falls back to --primary-text-color", cPrimary, titleView.currentTextColor)
    }

    @Test
    fun energyTipUsesTooltipAndCardVariablesOnOpen() {
        val stackTpl = ":host { {{ 'tip' }} }"
        val (_, built) = mountStack(
            """{
                "type": "vertical-stack",
                "card_mod": { "style": "$stackTpl" },
                "cards": [{ "type": "energy-grid-neutrality-gauge" }]
            }""",
            widthPx = 360,
        )
        val gauge = built.findAll<EnergyGaugeCardView>().single()
        val infoBtn = gauge.findAll<MdiIconView>().single().parent as View
        val cb = templateCallbacks.getValue(stackTpl)

        val cTipText = 0xFFFFEB3B.toInt()
        val cTipBg = 0xFF1B5E20.toInt()
        cb(":host { --ha-tooltip-text-color: #ffeb3b; --ha-tooltip-background-color: #1b5e20; }")
        drain()
        infoBtn.performClick()
        val firstTip = requireNotNull(shadowOf(activity.application).latestPopupWindow?.contentView as? TextView)
        firstTip.layout(0, 0, firstTip.measuredWidth, firstTip.measuredHeight)
        assertEquals("tooltip text uses --ha-tooltip-text-color", cTipText, firstTip.currentTextColor)
        assertTrue("tooltip background uses --ha-tooltip-background-color", renderBitmap(firstTip).containsColor(cTipBg))

        // Reopen after template withdraws --ha-tooltip-* and overrides fallback vars (--primary-text-color / --ha-color-surface-default).
        EnergyTip.close()
        val cFallbackText = 0xFFE91E63.toInt()
        val cFallbackBg = 0xFF311B92.toInt()
        cb(":host { --primary-text-color: #e91e63; --ha-color-surface-default: #311b92; }")
        drain()
        infoBtn.performClick()
        val secondTip = requireNotNull(shadowOf(activity.application).latestPopupWindow?.contentView as? TextView)
        secondTip.layout(0, 0, secondTip.measuredWidth, secondTip.measuredHeight)
        assertEquals("tooltip text falls back to --primary-text-color", cFallbackText, secondTip.currentTextColor)
        assertTrue("tooltip background falls back to --ha-color-surface-default", renderBitmap(secondTip).containsColor(cFallbackBg))
    }

    @Test
    fun energyMessagesFollowPerUseScopeAndColor() {
        val stockTheme = ThemeResolver.resolve(ThemeCatalog(), false)
        // 1. Plain loading text stays unaffected by inner ha-card { --primary-text-color }.
        answerEnergyPrefs = false
        val (_, loadingBuilt) = mountStack(
            """{
                "type": "vertical-stack",
                "cards": [
                    {
                        "type": "energy-distribution",
                        "card_mod": { "style": "ha-card { --primary-text-color: #e91e63; color: #ad1457; }" }
                    },
                    {
                        "type": "energy-grid-neutrality-gauge",
                        "card_mod": { "style": "ha-card { --primary-text-color: #e91e63; color: #ad1457; }" }
                    }
                ]
            }""",
            widthPx = 420,
        )
        val distLoading = loadingBuilt.findAll<EnergyDistributionCardView>().single()
            .findAll<TextView>().first { it.visibility == View.VISIBLE && it.text.isNotEmpty() }
        val gaugeLoading = loadingBuilt.findAll<EnergyGaugeCardView>().single()
            .findAll<TextView>().first { it.visibility == View.VISIBLE && it.text.isNotEmpty() }
        assertEquals("distribution loading keeps stock text color", stockTheme.primaryTextColor, distLoading.currentTextColor)
        assertEquals("gauge loading keeps stock text color", stockTheme.primaryTextColor, gaugeLoading.currentTextColor)

        // 2. Gauge .name uses explicit --primary-text-color, while "couldn't be calculated" inherits ha-card color.
        answerEnergyPrefs = true
        sources = JSONArray("""[{"type":"solar","stat_energy_from":"sensor.solar"}]""") // no to_grid -> solar gauge shows message
        val (_, msgBuilt) = mountStack(
            """{
                "type": "vertical-stack",
                "cards": [
                    {
                        "type": "energy-solar-consumed-gauge",
                        "card_mod": { "style": "ha-card { --primary-text-color: #1a237e; color: #ad1457; }" }
                    },
                    {
                        "type": "energy-self-sufficiency-gauge",
                        "card_mod": { "style": "ha-card { --primary-text-color: #1a237e; color: #ad1457; }" }
                    }
                ]
            }""",
            widthPx = 360,
        )
        val (solarMsgGauge, suffGauge) = msgBuilt.findAll<EnergyGaugeCardView>()
        val solarMessage = solarMsgGauge.findAll<TextView>().single { it.visibility == View.VISIBLE && it.text.isNotEmpty() }
        assertEquals("gauge cannot-calculate message inherits ha-card color", 0xFFAD1457.toInt(), solarMessage.currentTextColor)
        val suffName = suffGauge.findAll<TextView>().single { it.visibility == View.VISIBLE }
        assertEquals("gauge .name uses explicit --primary-text-color, not ha-card color", 0xFF1A237E.toInt(), suffName.currentTextColor)
    }

    // -------------------------------------------------------------------------
    // 5. Unstyled defaults & 5 densities
    // -------------------------------------------------------------------------

    @Test
    fun plainCardsWithoutCardModKeepStockThemeColorsAndDoZeroExtraWork() {
        val stock = ThemeResolver.resolve(ThemeCatalog(), false)
        val stack = """{
            "type": "vertical-stack",
            "cards": [
                { "type": "energy-sources-table", "title": "Sources" },
                { "type": "energy-distribution", "title": "Distribution" },
                { "type": "energy-grid-neutrality-gauge" },
                { "type": "energy-solar-consumed-gauge" },
                { "type": "energy-grid-balance", "title": "Grid Balance" }
            ]
        }"""
        val (_, a) = mountStack(stack, widthPx = 480)
        val tableA = a.findAll<EnergySourcesTableCardView>().single()
        val stillA = a.findAll<EnergyFlowStill>().single()
        val gaugesA = a.findAll<EnergyGaugeCardView>()
        val balanceA = a.findAll<EnergyGridBalanceCardView>().single()
        assertEquals("plain table parses no :host CSS", 0, tableA.hostPalette.hostParseCount)
        assertEquals("plain table does zero scoped lookups", 0, tableA.hostPalette.colorLookups)
        assertEquals("plain flow resolves palette once at build", 1, stillA.paletteResolves)
        assertEquals("plain gauge resolves palette once at build", 1, gaugesA[0].paletteResolves)
        assertEquals("plain balance resolves palette once at build", 1, balanceA.paletteResolves)

        // Check concrete stock theme colors recorded from main.
        assertEquals(stock.color("energy-solar-color"), stillA.lines.single { it.name == "solar" }.color)
        assertEquals(stock.color("energy-grid-consumption-color"), stillA.lines.single { it.name == "grid" }.color)
        assertEquals(stock.color("energy-grid-return-color"), stillA.lines.single { it.name == "return" }.color)
        assertEquals(stock.color("energy-non-fossil-color"), stillA.lines.single { it.name == "lowCarbon" }.color)
        assertEquals(stock.primaryTextColor, balanceA.findAll<TextView>().single { it.text.toString() == "Grid Balance" }.currentTextColor)
        assertEquals(stock.color("state-inactive-color"), balanceA.findAll<MdiIconView>().single().tintColor)
        assertEquals(stock.secondaryTextColor, gaugesA[0].findAll<MdiIconView>().single().tintColor)
        assertTrue("plain table draws stock solar swatch", renderBitmap(tableA).containsColor(stock.color("energy-solar-color")))
        assertTrue("plain solar gauge draws stock success arc", renderBitmap(gaugesA[1]).containsColor(stock.color("success-color")))
        val plainBar = balanceA.findAll<View>().single { it.javaClass.simpleName == "Bar" }
        assertTrue("plain balance bar draws stock consumption fill", renderBitmap(plainBar).containsColor(stock.color("energy-grid-consumption-color")))
    }

    @Test
    fun allFourCardsMeasureAndColorCleanlyAtAllFiveDensities() {
        val densities = listOf(1f, 4f / 3f, 1.5f, 2f, 2.625f)
        val cSolar = 0xFFE91E63.toInt()
        val cBought = 0xFF311B92.toInt()
        val cSuccess = 0xFF00BFA5.toInt()
        val stackJson = """{
            "type": "vertical-stack",
            "card_mod": {
                "style": ":host { --energy-solar-color: #e91e63; --energy-grid-consumption-color: #311b92; --success-color: #00bfa5; }"
            },
            "cards": [
                { "type": "energy-sources-table", "title": "Sources" },
                { "type": "energy-distribution", "title": "Distribution" },
                { "type": "energy-solar-consumed-gauge" },
                { "type": "energy-grid-balance" }
            ]
        }"""
        for (dp in densities) {
            val cfg = Configuration(activity.resources.configuration).apply { densityDpi = (dp * 160).roundToInt() }
            val ctx = activity.createConfigurationContext(cfg)
            ctx.resources.displayMetrics.density = dp
            val widthPx = (440 * dp).roundToInt()
            val (_, built) = mountStack(stackJson, widthPx = widthPx, context = ctx)
            val table = built.findAll<EnergySourcesTableCardView>().single()
            val dist = built.findAll<EnergyDistributionCardView>().single()
            val gauge = built.findAll<EnergyGaugeCardView>().single()
            val balance = built.findAll<EnergyGridBalanceCardView>().single()
            for (c in listOf(table, dist, gauge, balance)) {
                assertTrue("dp=$dp ${c.javaClass.simpleName} measured", c.measuredWidth > 0 && c.measuredHeight > 0)
                val exact = (c as ExactHeight).exactHeightPx
                assertTrue("dp=$dp ${c.javaClass.simpleName} finite exactHeightPx=$exact", exact.isFinite() && exact > 0f)
                assertEquals("dp=$dp ${c.javaClass.simpleName} height matches exact", exact.roundToInt(), c.measuredHeight)
            }
            assertTrue("dp=$dp table swatch colored", renderBitmap(table).containsColor(cSolar))
            assertTrue("dp=$dp distribution colored", renderBitmap(dist).containsColor(cSolar))
            assertTrue("dp=$dp gauge severity colored", renderBitmap(gauge).containsColor(cSuccess))
            assertTrue("dp=$dp balance colored", renderBitmap(balance).containsColor(cBought))
        }
    }

    @Test
    fun dumpMockupsWhenRequested() {
        val dir = System.getProperty("vitro.mockupDir")?.takeIf { it.isNotBlank() }?.let(::File) ?: return
        dir.mkdirs()
        val paletteCss = ":host { --energy-solar-color: #e91e63; --energy-grid-consumption-color: #3949ab; --energy-grid-return-color: #00897b; --energy-battery-in-color: #8e24aa; --energy-battery-out-color: #f4511e; --energy-gas-color: #c62828; --energy-water-color: #0277bd; --energy-non-fossil-color: #2e7d32; --success-color: #00bfa5; --primary-background-color: #e8eaf6; --primary-color: #558b2f; }"
        fun dumpPair(fileName: String, cardsJson: String) {
            val beforeJson = """{ "type": "vertical-stack", "cards": $cardsJson }"""
            val afterJson = """{ "type": "vertical-stack", "card_mod": { "style": "$paletteCss" }, "cards": $cardsJson }"""
            val (_, before) = mountStack(beforeJson, widthPx = 460)
            val (_, after) = mountStack(afterJson, widthPx = 460)
            val bmpBefore = renderBitmap(before)
            val bmpAfter = renderBitmap(after)
            val pad = 16
            val side = Bitmap.createBitmap(
                bmpBefore.width + bmpAfter.width + pad * 3,
                maxOf(bmpBefore.height, bmpAfter.height) + pad * 2,
                Bitmap.Config.ARGB_8888,
            )
            Canvas(side).apply {
                drawColor(0xFFF5F5F5.toInt())
                drawBitmap(bmpBefore, pad.toFloat(), pad.toFloat(), null)
                drawBitmap(bmpAfter, (pad * 2 + bmpBefore.width).toFloat(), pad.toFloat(), null)
            }
            File(dir, fileName).outputStream().use { side.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        dumpPair(
            "energy-distribution-balance-before-after.png",
            """[
                { "type": "energy-distribution", "title": "Energy Distribution" },
                { "type": "energy-grid-balance" }
            ]""",
        )
        dumpPair(
            "energy-table-gauges-before-after.png",
            """[
                { "type": "energy-sources-table", "title": "Sources" },
                {
                    "type": "horizontal-stack",
                    "cards": [
                        { "type": "energy-grid-neutrality-gauge" },
                        { "type": "energy-solar-consumed-gauge" }
                    ]
                }
            ]""",
        )

        // Tooltip + grid balance title (--ha-tile-info-primary-color distinct from center line --primary-text-color).
        val titleTipCss = ":host { --ha-tile-info-primary-color: #d84315; --primary-text-color: #1a237e; --energy-grid-consumption-color: #3949ab; --energy-grid-return-color: #00897b; --ha-tooltip-background-color: #1b5e20; --ha-tooltip-text-color: #ffeb3b; }"
        fun renderTitleAndTip(style: String?): Bitmap {
            val mod = if (style == null) "" else """, "card_mod": { "style": "$style" }"""
            val (_, built) = mountStack(
                """{ "type": "vertical-stack"$mod, "cards": [{ "type": "energy-grid-balance", "title": "Grid Balance" }] }""",
                widthPx = 440,
            )
            val cardBmp = renderBitmap(built)
            val importedBtn = built.findAll<TextView>().first { it.text.toString().contains("kWh") }
            EnergyTip.close()
            importedBtn.performClick()
            val tipView = requireNotNull(shadowOf(activity.application).latestPopupWindow?.contentView)
            tipView.layout(0, 0, tipView.measuredWidth, tipView.measuredHeight)
            val tipBmp = renderBitmap(tipView)
            EnergyTip.close()
            val gap = 10
            return Bitmap.createBitmap(maxOf(cardBmp.width, tipBmp.width), tipBmp.height + gap + cardBmp.height, Bitmap.Config.ARGB_8888).apply {
                Canvas(this).apply {
                    drawColor(0xFFF5F5F5.toInt())
                    drawBitmap(tipBmp, 12f, 0f, null)
                    drawBitmap(cardBmp, 0f, (tipBmp.height + gap).toFloat(), null)
                }
            }
        }
        val beforeTitleTip = renderTitleAndTip(null)
        val afterTitleTip = renderTitleAndTip(titleTipCss)
        val pad = 16
        val combined = Bitmap.createBitmap(
            beforeTitleTip.width + afterTitleTip.width + pad * 3,
            maxOf(beforeTitleTip.height, afterTitleTip.height) + pad * 2,
            Bitmap.Config.ARGB_8888,
        )
        Canvas(combined).apply {
            drawColor(0xFFF5F5F5.toInt())
            drawBitmap(beforeTitleTip, pad.toFloat(), pad.toFloat(), null)
            drawBitmap(afterTitleTip, (pad * 2 + beforeTitleTip.width).toFloat(), pad.toFloat(), null)
        }
        File(dir, "energy-tooltip-and-balance-title-before-after.png").outputStream().use { combined.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
