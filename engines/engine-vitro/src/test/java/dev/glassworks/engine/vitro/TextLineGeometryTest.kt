/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CalendarCardView
import dev.glassworks.engine.vitro.cards.CalendarHeader
import dev.glassworks.engine.vitro.cards.Chips
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.FeatureTextButton
import dev.glassworks.engine.vitro.cards.PlantStatusCardView
import dev.glassworks.engine.vitro.cards.TextButton
import dev.glassworks.engine.vitro.cards.WeatherCardView
import dev.glassworks.engine.vitro.cards.WeatherRow
import dev.glassworks.engine.vitro.cards.energyChip
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.ForecastDay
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
    }

    /** `--ha-font-size-*` as one setting makes them, CSS px. */
    private class Sizes(val name: String, val vars: Map<String, String>, val s: Float, val m: Float, val l: Float, val xxl: Float)

    private val settings = listOf(
        Sizes("default", emptyMap(), 12f, 14f, 16f, 24f),
        Sizes("scale 1.25", mapOf("ha-font-size-scale" to "1.25"), 15f, 17.5f, 20f, 30f),
        Sizes("m 20px", mapOf("ha-font-size-m" to "20px"), 12f, 20f, 16f, 24f),
    )

    private fun each(check: (VitroCardContext, Sizes, String) -> Unit) {
        for (dpi in listOf(160, 213, 240, 320, 420)) for (sizes in settings) {
            RuntimeEnvironment.setQualifiers("+w1000dp-h1200dp-${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
                val theme = ThemeResolver.resolve(
                    ThemeCatalog.parse(JSONObject().put("themes", JSONObject().put("T", JSONObject(sizes.vars + ("a" to "b")))).put("default_theme", "T").put("default_dark_theme", "T")),
                    dark = true, overrideTheme = "T",
                )
                val session = testSession(
                    store = store, haConfig = { JSONObject().put("version", "2026.12.0") }, now = { NOW },
                    subscribeWs = { msg, onEvent, _ ->
                        if (msg.optString("type").startsWith("calendar")) onEvent(JSONObject().put("events", JSONArray()));
                        {}
                    },
                    subscribeForecast = { _, _, onForecast ->
                        onForecast((24..28).map { ForecastDay("2026-11-${it}T12:00:00+00:00", "sunny", it - 4.0, it - 14.0, null, null) });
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

    private companion object {
        /** 24 November 2026. */
        const val NOW = 1_795_543_680_000L
    }
}
