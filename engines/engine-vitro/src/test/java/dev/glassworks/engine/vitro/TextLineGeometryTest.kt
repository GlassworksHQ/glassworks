/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CalendarCardView
import dev.glassworks.engine.vitro.cards.CalendarHeader
import dev.glassworks.engine.vitro.cards.Chips
import dev.glassworks.engine.vitro.cards.EnergyDistributionCardView
import dev.glassworks.engine.vitro.cards.EnergyFlowStill
import dev.glassworks.engine.vitro.cards.EnergyGaugeCardView
import dev.glassworks.engine.vitro.cards.EnergySourcesTableCardView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.FeatureTextButton
import dev.glassworks.engine.vitro.cards.ForecastLabelsRow
import dev.glassworks.engine.vitro.cards.LightWhiteSliders
import dev.glassworks.engine.vitro.cards.MediaControlCardView
import dev.glassworks.engine.vitro.cards.MoreInfoStateRow
import dev.glassworks.engine.vitro.cards.MoreInfoUpdateView
import dev.glassworks.engine.vitro.cards.PlantStatusCardView
import dev.glassworks.engine.vitro.cards.TextButton
import dev.glassworks.engine.vitro.cards.ThermostatCardView
import dev.glassworks.engine.vitro.cards.WeatherCardView
import dev.glassworks.engine.vitro.cards.WeatherRow
import dev.glassworks.engine.vitro.cards.buildSelectMenuControl
import dev.glassworks.engine.vitro.cards.energyChip
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.ForecastDay
import dev.glassworks.engine.vitro.energy.EnergyData
import dev.glassworks.engine.vitro.energy.EnergyInfo
import dev.glassworks.engine.vitro.energy.EnergyPrefs
import dev.glassworks.engine.vitro.energy.StatisticValue
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.panels.TargetPickerItems
import dev.glassworks.engine.vitro.panels.TargetPickerView
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * A text's line, and what's laid out from it, follows the same variable as the text (#4804): with the page's scale, and with
 * `--ha-font-size-m` alone, which only its own texts follow while [dev.glassworks.engine.vitro.theme.ResolvedTheme.fontScale]
 * still multiplies whatever is counted from a number.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TextLineGeometryTest {
    private val store = EntityStore().apply {
        putLocal(EntityState("weather.home", "sunny", mapOf("friendly_name" to "Home", "temperature" to 12, "temperature_unit" to "°C", "humidity" to 76, "supported_features" to 1)))
        putLocal(EntityState("calendar.family", "off", mapOf("friendly_name" to "Family")))
        putLocal(EntityState("plant.fern", "ok", mapOf("friendly_name" to "Fern", "moisture" to 40, "problem" to "none", "unit_of_measurement_dict" to mapOf("moisture" to "%"))))
        putLocal(EntityState("update.device", "on", mapOf("friendly_name" to "Firmware", "installed_version" to "1.0", "latest_version" to "1.1"), lastChanged = NOW / 1000.0 - 7200))
        putLocal(EntityState("media_player.den", "playing", mapOf("friendly_name" to "Den", "media_title" to "Solo", "supported_features" to 8321599, "group_members" to listOf("media_player.den", "media_player.hall"))))
        putLocal(EntityState("climate.den", "heat", mapOf("friendly_name" to "Den", "temperature" to 21.5, "current_temperature" to 20.5, "min_temp" to 7, "max_temp" to 35, "supported_features" to 1, "hvac_modes" to listOf("heat", "off"))))
    }

    /** A home with solar panels and a grid that nothing goes back to: a solar gauge has only its message then. */
    private fun home() = EnergyData(
        0, null,
        EnergyPrefs.parse(JSONObject().put("energy_sources", JSONArray().put(JSONObject().put("type", "grid").put("stat_energy_from", "s.in").put("stat_energy_to", JSONObject.NULL)).put(JSONObject().put("type", "solar").put("stat_energy_from", "s.sun")))),
        EnergyInfo.EMPTY, mapOf("s.in" to 1.95, "s.sun" to 8.5).mapValues { listOf(StatisticValue(0, 3_600_000L, it.value)) }, emptyMap(),
    )

    /** `--ha-font-size-*` as one setting makes them, CSS px. */
    private class Sizes(val name: String, val vars: Map<String, String>, val s: Float, val m: Float, val l: Float, val xxl: Float)

    private val settings = listOf(
        Sizes("default", emptyMap(), 12f, 14f, 16f, 24f),
        Sizes("scale 1.25", mapOf("ha-font-size-scale" to "1.25"), 15f, 17.5f, 20f, 30f),
        Sizes("m 20px", mapOf("ha-font-size-m" to "20px"), 12f, 20f, 16f, 24f),
    )

    private fun each(of: List<Sizes> = settings, check: (VitroCardContext, Sizes, String) -> Unit) {
        for (dpi in listOf(160, 213, 240, 320, 420)) for (sizes in of) {
            RuntimeEnvironment.setQualifiers("+w1000dp-h1200dp-${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val theme = ThemeResolver.resolve(
                    ThemeCatalog.parse(JSONObject().put("themes", JSONObject().put("T", JSONObject(sizes.vars + ("a" to "b")))).put("default_theme", "T").put("default_dark_theme", "T")),
                    dark = true, overrideTheme = "T",
                )
                val session = testSession(
                    store = store, haConfig = { JSONObject().put("version", "2026.12.0").put("location_name", "Home") }, now = { NOW },
                    subscribeWs = { msg, onEvent, _ ->
                        if (msg.optString("type").startsWith("calendar")) onEvent(JSONObject().put("events", JSONArray()));
                        {}
                    },
                    subscribeForecast = { _, kind, onForecast ->
                        onForecast(if (kind == "twice_daily") (24..25).flatMap { day ->
                            listOf(ForecastDay("2026-11-${day}T12:00:00+00:00", "sunny", 20.0, null, null, null, isDaytime = true), ForecastDay("2026-11-${day}T23:00:00+00:00", "sunny", 11.0, 8.0, null, null, isDaytime = false))
                        } else (24..28).map { ForecastDay("2026-11-${it}T12:00:00+00:00", "sunny", it - 4.0, it - 14.0, null, null) });
                        {}
                    },
                )
                check(testContext(controller.get(), store = store, theme = theme, session = session), sizes, "$dpi dpi, ${sizes.name}")
            }
        }
    }

    private fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } }.orEmpty())
    private fun texts(v: View) = all(v).filterIsInstance<TextView>()

    /** [v] on screen, [width] and, where it's given, [height] CSS px. */
    private fun <T : View> VitroCardContext.show(v: T, width: Float, height: Float? = null): T {
        (context.let { generateSequence(it) { c -> (c as? android.content.ContextWrapper)?.baseContext } }.filterIsInstance<Activity>().first()).setContentView(v)
        repeat(3) {
            ShadowLooper.idleMainLooper()
            v.measure(MeasureSpec.makeMeasureSpec(px(width), MeasureSpec.EXACTLY), height?.let { MeasureSpec.makeMeasureSpec(px(it), MeasureSpec.EXACTLY) } ?: MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        }
        return v
    }

    /** The h1's lines are 1.2 times its size and its margins 0.67 times; under it one row of 37 px, or two. */
    @Test fun theCalendarsHeaderIsAsTallAsItsTitle() = each { ctx, sizes, at ->
        val lines = mutableSetOf<Int>()
        for (width in listOf(400f, 190f, 980f)) {
            val header = all(ctx.show(CalendarCardView(ctx, card("""{"type":"calendar","entities":["calendar.family"]}""")), width, 700f)).filterIsInstance<CalendarHeader>().single()
            val title = texts(header).first { "2026" in it.text }
            assertEquals("$at, $width", sizes.xxl * ctx.dp, title.textSize, 0.05f)
            lines += title.lineCount
            val h1 = (title.lineCount * 1.2f + 2 * 965f / 60f / 24f) * sizes.xxl
            val under = header.heightCss - 8f - h1
            assertEquals("$at, $width: ${title.lineCount} lines", if (width > 870f) 0f else if (under > 50f) 74f else 37f, under, 0.1f)
        }
        assertEquals("$at: one line and two", setOf(1, 2), lines)
    }

    /** A column: the day on a line of its own size, 4 px, the icon, 4 px, the high on its own, 4 px, the low on 1.6 of its. */
    @Test fun aForecastColumnStacksItsLines() = each { ctx, sizes, at ->
        val weather = ctx.show(WeatherCardView(ctx, card("""{"type":"weather-forecast","entity":"weather.home","forecast_type":"daily"}""")), 480f)
        val high = texts(weather).first { it.text.toString() == "20°" }
        val cell = high.parent as ViewGroup
        val (day, low) = cell.getChildAt(0) as TextView to cell.getChildAt(cell.childCount - 1) as TextView
        assertEquals(at, "10°", low.text.toString())
        for ((text, size, line) in listOf(Triple(day, sizes.s, 1f), Triple(high, sizes.l, 1f), Triple(low, sizes.m, 1.6f))) {
            assertEquals("$at: ${text.text}", size * ctx.dp, text.textSize, 0.05f)
            assertEquals("$at: ${text.text}'s line", size * line * ctx.dp, text.height.toFloat(), 1f)
        }
        for (i in 1 until cell.childCount) assertTrue("$at: ${i}'s place", cell.getChildAt(i).top - cell.getChildAt(i - 1).bottom >= ctx.px(4f) - 1)
        assertTrue("$at: all in the column", low.bottom <= cell.height)
    }

    @Test fun aChipIsAsTallAsItsWords() = each { ctx, sizes, at ->
        val chips = Chips(ctx)
        for (words in listOf("8.45 kWh", "$0.67")) chips.addView(energyChip(ctx, words, words))
        for (width in listOf(300f, 52f)) {
            ctx.show(chips, width)
            for (chip in texts(chips)) {
                assertEquals(at, sizes.m * ctx.dp, chip.textSize, 0.05f)
                val border = maxOf(1f, kotlin.math.floor(ctx.dp))
                assertEquals("$at, $width: ${chip.text}", chip.lineCount * 1.2f * sizes.m * ctx.dp + 8f * ctx.dp + 2 * border, chip.height.toFloat(), 1.01f)
                assertTrue("$at, $width: its lines fit", chip.layout.height + chip.totalPaddingTop <= chip.height + 1)
            }
        }
    }

    @Test fun aPickersRowIsAsTallAsItsTwoTexts() {
        val inputs = TargetPickerItems.Inputs(
            states = emptyMap(), entities = JSONObject(),
            devices = JSONObject().put("dev1", JSONObject().put("id", "dev1").put("name", "Porch").put("area_id", "hall")),
            areas = JSONObject().put("hall", JSONObject().put("area_id", "hall").put("name", "Hall")),
            floors = JSONObject(), labels = JSONArray(), configEntryDomains = emptyMap(), localize = { k, _ -> k },
        )
        each { ctx, sizes, at ->
            val picker = ctx.show(TargetPickerView(ctx, sheet = true, anchor = null, inputs = { inputs }, onPick = { _, _ -> }, onClose = {}), 600f, 600f)
            val row = all(picker).single { it.contentDescription == "Porch" } as ViewGroup
            val (name, area) = texts(row).single { it.text.toString() == "Porch" } to texts(row).single { it.text.toString() == "Hall" }
            assertEquals(at, sizes.m * ctx.dp, name.textSize, 0.05f)
            assertEquals(at, sizes.s * ctx.dp, area.textSize, 0.05f)
            assertEquals("$at: the name's line", 1.6f * sizes.m * ctx.dp, name.height.toFloat(), 1f)
            assertEquals("$at: both lines", 1.6f * (sizes.m + sizes.s) * ctx.dp, (name.parent as View).height.toFloat(), 1.01f)
            assertTrue("$at: in the row", (name.parent as View).bottom <= row.height)
        }
    }

    @Test fun aPlantCardIsAsTallAsItsTexts() = each { ctx, sizes, at ->
        val plant = ctx.show(PlantStatusCardView(ctx, card("""{"type":"plant-status","entity":"plant.fern"}""")), 400f)
        val name = texts(plant).single { it.text.toString() == "Fern" }
        assertEquals(at, sizes.xxl * ctx.dp, name.textSize, 0.05f)
        assertEquals("$at: the name", (1.6f * sizes.xxl + 16f) * ctx.dp, name.height.toFloat(), 1.5f)
        val readings = texts(plant).filter { it !== name && it.isShown }
        assertEquals(at, listOf("40", "%"), readings.map { it.text.toString() })
        for (text in readings) {
            assertEquals(at, sizes.m * ctx.dp, text.textSize, 0.05f)
            assertEquals("$at: ${text.text}'s line", 1.6f * sizes.m * ctx.dp, text.height.toFloat(), 1f)
        }
        val cell = readings[1].parent as ViewGroup
        val icon = cell.getChildAt(0)
        // 14 px text's line is as tall as the icon. A larger one's is taller, and the icon stands in it.
        val iconLine = maxOf(24f, 1.6f * sizes.m) * ctx.dp
        assertEquals("$at: the value starts under the icon's line and 8 px", iconLine + 8f * ctx.dp, readings[0].top.toFloat(), 0.06f * sizes.m * ctx.dp + 1f)
        if (sizes.m == 14f) assertEquals("$at: as before", 0 to ctx.px(24f) + ctx.px(8f), icon.top to readings[0].top)
        val row = cell.parent as View
        assertEquals("$at: the row ends under its last line", (cell.top + readings[1].bottom + row.paddingBottom).toFloat(), row.height.toFloat(), 1.5f)
    }

    @Test fun aWeatherRowsTextsShareALine() = each { ctx, sizes, at ->
        val row = all(ctx.show(EntitiesCardView(ctx, card("""{"type":"entities","entities":["weather.home"]}""")), 460f)).filterIsInstance<WeatherRow>().single()
        for (text in listOf(row.name, row.temperature)) assertEquals(at, sizes.m * ctx.dp, text.textSize, 0.05f)
        assertEquals("$at: the temperature's line", 1.6f * sizes.m * ctx.dp, row.temperature.lineHeight.toFloat(), 1.01f)
        assertTrue("$at: one over the other", row.extra.top >= row.temperature.bottom - 1)
    }

    @Test fun aButtonsWordsAreOnTheirOwnLine() = each { ctx, sizes, at ->
        val button = FeatureTextButton(ctx).apply { bind(TextButton("Open", "Open", false) {}) }
        ctx.show(button, 200f, 60f)
        val label = texts(button).single()
        assertEquals(at, sizes.m * ctx.dp, label.textSize, 0.05f)
        assertEquals(at, 1.6f * sizes.m * ctx.dp, label.height.toFloat(), 1.01f)
    }

    /** The update dialog's state row: the badge's 40 px, or the name's line and the time's under it. */
    @Test fun anUpdatesRowHoldsBothItsLines() = each { ctx, sizes, at ->
        val row = all(ctx.show(MoreInfoUpdateView(ctx, "update.device", wide = false) {}, 400f)).filterIsInstance<MoreInfoStateRow>().single()
        row.bind(ctx.store["update.device"], "On")
        val (name, time) = texts(row)
        assertEquals(at, "Firmware", name.text.toString())
        assertTrue("$at: a time", time.text.isNotEmpty())
        for ((text, line) in listOf(name to 1.2f, time to 1.6f)) {
            assertEquals(at, sizes.m * ctx.dp, text.textSize, 0.05f)
            assertEquals("$at: ${text.text}'s line", line * sizes.m * ctx.dp, text.height.toFloat(), 1f)
        }
        val labels = name.parent as View
        assertTrue("$at: the first line is in the row", labels.top >= 0)
        assertTrue("$at: the second line is in the row: ${labels.top + time.bottom} of ${row.height}", labels.top + time.bottom <= row.height)
        if (sizes.m == 14f) assertEquals("$at: as before", ctx.px(40f), row.height)
        else assertEquals("$at: its lines", 2.8f * sizes.m * ctx.dp, row.height.toFloat(), 1f)
    }

    /** The picker's chips are a fixed size: no variable of HA's moves them. */
    @Test fun aPickersChipsStayAsTheyAre() = each { ctx, _, at ->
        val picker = ctx.show(TargetPickerView(ctx, sheet = true, anchor = null, inputs = { NOTHING }, onPick = { _, _ -> }, onClose = {}), 600f, 600f)
        val chips = texts(picker).filter { it.isClickable && it.height == ctx.px(32f) }
        assertEquals("$at: a chip for each kind", 4, chips.size)
        for (chip in chips) assertEquals("$at: ${chip.text}", 12.25f * ctx.dp, chip.textSize, 0.05f)
    }

    /** The count of a group's speakers follows `--ha-font-size-xs`, and its 16 px badge grows with its line of 1.6. */
    @Test fun aGroupsCountIsInItsBadge() = each { ctx, sizes, at ->
        val xs = if (sizes.name == "scale 1.25") 12.5f else 10f
        val count = texts(ctx.show(MediaControlCardView(ctx, card("""{"type":"media-control","entity":"media_player.den"}""")), 400f)).single { it.text.toString() == "2" }
        assertEquals("$at: the speakers", xs * ctx.dp, count.textSize, 0.05f)
        assertEquals("$at: their badge", ctx.px(maxOf(16f, 1.6f * xs)), count.height)
        assertTrue("$at: the count is in it", count.paint.fontMetrics.let { it.descent - it.ascent } <= count.height + 1)
    }

    @Test fun aDropdownsValueIsOnOneWholeLine() = each { ctx, sizes, at ->
        val menu = buildSelectMenuControl(ctx, hasLeadingIcon = false, label = "Mode") {}
        menu.bind(ctx, "Quiet night", unavailable = false)
        ctx.show(menu.box, 220f, 42f)
        val value = menu.valueView
        assertEquals(at, sizes.m * ctx.dp, value.textSize, 0.05f)
        assertTrue("$at: the whole line", value.layout.height <= value.height)
        assertTrue("$at: in the box", value.top >= 0 && value.bottom <= menu.box.height)
        assertEquals("$at: in its middle", menu.box.height / 2f, (value.top + value.bottom) / 2f, 1f)
    }

    /** A circle's label is on a line of 1.6 times its size: 20 px over the circle from its top, or right under it. */
    @Test fun aCirclesTextsAreOnTheirLines() = each { ctx, sizes, at ->
        val still = all(EnergyDistributionCardView(ctx, card("""{"type":"energy-distribution"}""")).apply { show(home()); ctx.show(this, 480f) }).filterIsInstance<EnergyFlowStill>().single()
        val words = texts(still).filter { it.text.isNotEmpty() }
        for (text in words) assertEquals("$at: ${text.text}", sizes.s * ctx.dp, text.textSize, 0.05f)
        val circles = all(still).filter { it.contentDescription != null }
        assertEquals("$at: the grid, the sun and the home", 3, circles.size)
        for (circle in circles) {
            val name = circle.contentDescription.toString().substringBefore(", ")
            val label = words.single { it.text.toString() == name }
            val fm = label.paint.fontMetrics
            val line = 1.6f * sizes.s * ctx.dp
            val top = if (label.top < circle.top) circle.top - 20f * ctx.dp else circle.bottom.toFloat()
            assertEquals("$at: $name", top + (line - fm.ascent - fm.descent) / 2f, (label.top + label.baseline).toFloat(), 1.6f)
        }
    }

    @Test fun aForecastTilesLabelsStayInTheirRow() = each { ctx, _, at ->
        val row = ctx.show(ForecastLabelsRow(ctx).apply { setEqual(listOf("Mon", "Tue", "Wed")) }, 200f)
        assertEquals("$at: the row", ctx.px(10f), row.height)
        assertEquals(at, listOf("Mon", "Tue", "Wed"), texts(row).map { it.text.toString() })
        for (label in texts(row)) {
            assertEquals("$at: ${label.text}", 9f * ctx.dp, label.textSize, 0.05f)
            assertEquals("$at: ${label.text}'s line", 9f * ctx.dp, label.height.toFloat(), 1f)
        }
    }

    @Test fun aGaugesMessageIsAsTallAsItsLines() = each { ctx, sizes, at ->
        val lines = mutableSetOf<Boolean>()
        for (width in listOf(900f, 160f)) {
            val gauge = EnergyGaugeCardView(ctx, card("""{"type":"energy-solar-consumed-gauge"}"""), EnergyGaugeCardView.Kind.SOLAR)
            gauge.show(home())
            val message = texts(ctx.show(gauge, width)).single { it.visibility == View.VISIBLE && it.text.isNotEmpty() }
            assertEquals("$at, $width", sizes.m * ctx.dp, message.textSize, 0.05f)
            assertEquals("$at, $width: ${message.lineCount} lines", message.lineCount * 1.6f * sizes.m * ctx.dp, message.height.toFloat(), 1.01f)
            lines += message.lineCount > 1
        }
        assertEquals("$at: one line and more", setOf(true, false), lines)
    }

    /** A day's name over its two halves: a slot of the text's size and 4 px, then the half's own name 4 px under it. */
    @Test fun aDaysNameIsOverItsTwoHalves() = each { ctx, sizes, at ->
        val weather = ctx.show(WeatherCardView(ctx, card("""{"type":"weather-forecast","entity":"weather.home","forecast_type":"twice_daily"}""")), 500f, 330f)
        val headers = texts(weather).filter { it.typeface?.weight == 700 && it.text.isNotEmpty() }
        assertEquals("$at: a name for each day", 2, headers.size)
        for (header in headers) {
            assertEquals("$at: ${header.text}", sizes.s * ctx.dp, header.textSize, 0.05f)
            val slot = header.parent as View
            assertEquals("$at: ${header.text}'s slot", (sizes.s + 4f) * ctx.dp, slot.height.toFloat(), 1.01f)
            assertTrue("$at: ${header.text} is in it", header.top >= 0 && header.bottom <= slot.height)
            val half = (slot.parent as ViewGroup).getChildAt(1) as TextView
            assertEquals("$at: ${half.text}", sizes.s * ctx.dp, half.textSize, 0.05f)
            assertEquals("$at: ${half.text}'s place", 4f * ctx.dp, (half.top - slot.bottom).toFloat(), 1f)
        }
    }

    /** `0px` is a size too: a text without any height, and nothing divided by it. */
    @Test fun aSizeOfZeroDrawsNoTextAndDoesNotThrow() {
        val names = listOf("xs", "s", "m", "l", "xl", "2xl", "3xl", "4xl", "5xl")
        val none = listOf(
            Sizes("m 0px", mapOf("ha-font-size-m" to "0px"), 12f, 0f, 16f, 24f),
            Sizes("all 0px", names.associate { "ha-font-size-$it" to "0px" }, 0f, 0f, 0f, 0f),
        )
        each(none) { ctx, _, at ->
            val shown = listOf<Pair<Float, () -> View>>(
                200f to { Chips(ctx).apply { addView(energyChip(ctx, "8.45 kWh", "8.45 kWh")) } },
                480f to { EnergyDistributionCardView(ctx, card("""{"type":"energy-distribution","title":"Home"}""")).apply { show(home()) } },
                480f to { EnergySourcesTableCardView(ctx, card("""{"type":"energy-sources-table","title":"Totals"}""")).apply { show(home()) } },
                240f to { EnergyGaugeCardView(ctx, card("""{"type":"energy-solar-consumed-gauge"}"""), EnergyGaugeCardView.Kind.SOLAR).apply { show(home()) } },
                400f to { MoreInfoUpdateView(ctx, "update.device", wide = false) {} },
                400f to { LightWhiteSliders(ctx, 2) { _, _ -> } },
                140f to { ThermostatCardView(ctx, card("""{"type":"thermostat","entity":"climate.den"}""")) },
                480f to { WeatherCardView(ctx, card("""{"type":"weather-forecast","entity":"weather.home","forecast_type":"daily"}""")) },
                400f to { PlantStatusCardView(ctx, card("""{"type":"plant-status","entity":"plant.fern"}""")) },
                460f to { EntitiesCardView(ctx, card("""{"type":"entities","title":"Home","entities":["weather.home","climate.den"]}""")) },
            )
            for ((width, build) in shown) {
                val v = try {
                    ctx.show(build(), width).also { it.draw(Canvas(Bitmap.createBitmap(it.width.coerceAtLeast(1), it.height.coerceIn(1, 2000), Bitmap.Config.ARGB_8888))) }
                } catch (e: RuntimeException) {
                    throw AssertionError("$at, $width px wide", e)
                }
                for (text in texts(v)) assertTrue("$at: ${text.text} in ${v.javaClass.simpleName}", text.letterSpacing.isFinite())
            }
            val chip = texts(ctx.show(Chips(ctx).apply { addView(energyChip(ctx, "8.45 kWh", "8.45 kWh")) }, 200f)).single()
            assertEquals("$at: a chip's border and padding alone", 8f * ctx.dp + 2 * maxOf(1f, kotlin.math.floor(ctx.dp)), chip.height.toFloat(), 1.01f)
        }
    }

    private companion object {
        /** 24 November 2026. */
        const val NOW = 1_795_543_680_000L

        /** A home without anything to pick. */
        val NOTHING = TargetPickerItems.Inputs(
            states = emptyMap(), entities = JSONObject(), devices = JSONObject(), areas = JSONObject(), floors = JSONObject(), labels = JSONArray(),
            configEntryDomains = emptyMap(), localize = { k, _ -> k },
        )
    }
}
