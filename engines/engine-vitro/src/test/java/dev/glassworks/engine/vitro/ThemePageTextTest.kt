/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.text.Spanned
import android.text.TextPaint
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.ButtonCardView
import dev.glassworks.engine.vitro.cards.CalendarListDay
import dev.glassworks.engine.vitro.cards.CalendarListView
import dev.glassworks.engine.vitro.cards.ClockCardView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.EntityCardView
import dev.glassworks.engine.vitro.cards.HaLogbook
import dev.glassworks.engine.vitro.cards.HeadingCardView
import dev.glassworks.engine.vitro.cards.LogbookDetails
import dev.glassworks.engine.vitro.cards.LogbookRows
import dev.glassworks.engine.vitro.cards.MarkdownCardView
import dev.glassworks.engine.vitro.cards.MdTypefaceSpan
import dev.glassworks.engine.vitro.cards.MoreInfoStateHeader
import dev.glassworks.engine.vitro.cards.PageWeight
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.cards.PlantStatusCardView
import dev.glassworks.engine.vitro.cards.StatisticCardView
import dev.glassworks.engine.vitro.cards.ThermostatCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.cards.pageWeight
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The text size and weights a theme sets for the whole page (`--ha-font-size-l`, `--ha-font-weight-medium` and `-bold`) reach the texts Home Assistant gives them to. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ThemePageTextTest {
    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }
    private val store = EntityStore().apply {
        putLocal(EntityState("sensor.a", "21.5", mapOf("friendly_name" to "Attic", "unit_of_measurement" to "\u00b0C", "state_class" to "measurement")))
        putLocal(EntityState("climate.a", "heat", mapOf("friendly_name" to "Hall", "temperature" to 21, "current_temperature" to 19.5, "hvac_modes" to listOf("off", "heat"))))
        putLocal(EntityState("light.a", "on", mapOf("friendly_name" to "Attic")))
        putLocal(EntityState("plant.a", "problem", mapOf("friendly_name" to "Fern", "problem" to "moisture low", "moisture" to 4, "unit_of_measurement_dict" to JSONObject("""{"moisture":"%"}"""))))
    }

    private fun ctx(vars: Map<String, String>, own: Map<String, String> = emptyMap()) = testContext(
        activity, store = store, cardVars = own,
        theme = ThemeResolver.resolve(ThemeCatalog.parse(JSONObject().put("themes", JSONObject().put("T", JSONObject(vars + ("a" to "b")))).put("default_theme", "T")), true, "T"),
    )

    private fun texts(v: View): List<TextView> = if (v is TextView) listOf(v) else if (v is ViewGroup) (0 until v.childCount).flatMap { texts(v.getChildAt(it)) } else emptyList()

    private class Place(val text: String, val weight: Int, val json: String, val make: (VitroCardContext, CardConfig) -> View)

    private val places = listOf(
        Place("Attic", 500, """{"type":"tile","entity":"light.a"}""") { c, config -> TileCardView(c, config) },
        Place("Attic", 500, """{"type":"heading","heading":"Attic","heading_style":"subtitle"}""") { c, config -> HeadingCardView(c, config) },
        Place("Go", 500, """{"type":"heading","heading":"Attic","badges":[{"type":"button","text":"Go"}]}""") { c, config -> HeadingCardView(c, config) },
        Place("Attic", 400, """{"type":"heading","heading":"Attic"}""") { c, config -> HeadingCardView(c, config) },
        Place("Attic", 500, """{"type":"entity","entity":"sensor.a"}""") { c, config -> EntityCardView(c, config) },
        Place("Attic", 500, """{"type":"statistic","entity":"sensor.a","stat_type":"mean","period":{"calendar":{"period":"day"}}}""") { c, config -> StatisticCardView(c, config) },
        Place("Attic", 500, """{"type":"picture-glance","title":"Attic","image":"/local/a.png","entities":[]}""") { c, config -> PictureCardView(c, config) },
        Place("Open", 500, """{"type":"entities","entities":[{"type":"button","name":"Attic","action_name":"Open","tap_action":{"action":"toggle"}}]}""") { c, config -> EntitiesCardView(c, config) },
        Place("Upstairs", 500, """{"type":"entities","entities":["sensor.a",{"type":"section","label":"Upstairs"},"light.a"]}""") { c, config -> EntitiesCardView(c, config) },
        Place("4", 700, """{"type":"plant-status","entity":"plant.a"}""") { c, config -> PlantStatusCardView(c, config) },
    )

    private fun check(vars: Map<String, String>, want: (Int) -> Int) {
        for (p in places) {
            val all = texts(p.make(ctx(vars), LovelaceParser.parseCard(JSONObject(p.json))))
            val t = all.firstOrNull { it.text.toString().trim() == p.text } ?: throw AssertionError("${p.json}: ${all.map { it.text }}")
            assertSame("${p.json} with $vars", VitroFonts.system(want(p.weight)), t.typeface)
        }
    }

    @Test fun withoutOneTheyAreHomeAssistants() = check(emptyMap()) { it }

    /** A page has no Roboto at 600: it's drawn in the bold one. */
    @Test fun aThemesWeightsAreTaken() {
        check(mapOf("ha-font-weight-medium" to "600", "ha-font-weight-bold" to "900")) { mapOf(500 to 700, 700 to 900)[it] ?: it }
        check(mapOf("token" to "400", "ha-font-weight-medium" to "var(--token)", "ha-font-weight-bold" to "var(--none, 500)")) { mapOf(500 to 400, 700 to 500)[it] ?: it }
    }

    /** Its state, a run in the row's line: "Heat 21 °C". */
    @Test fun aClimateRowsStateToo() {
        for ((vars, want) in listOf(emptyMap<String, String>() to 700, mapOf("ha-font-weight-bold" to "500") to 500)) {
            val card = EntitiesCardView(ctx(vars), LovelaceParser.parseCard(JSONObject("""{"type":"entities","entities":["climate.a"]}""")))
            val runs = texts(card).mapNotNull { it.text as? Spanned }.flatMap { it.getSpans(0, it.length, MdTypefaceSpan::class.java).toList() }
            val paint = TextPaint().also(runs.single()::updateMeasureState)
            assertSame("$vars", VitroFonts.system(want), paint.typeface)
        }
    }

    private class Sized(val text: String, val json: String, val make: (VitroCardContext, CardConfig) -> View)

    /** The texts in `--ha-font-size-l`. */
    private val large = listOf(
        Sized("Attic", """{"type":"heading","heading":"Attic"}""") { c, config -> HeadingCardView(c, config) },
        Sized("Attic", """{"type":"entity","entity":"sensor.a"}""") { c, config -> EntityCardView(c, config) },
        Sized("\u00b0C", """{"type":"entity","entity":"sensor.a"}""") { c, config -> EntityCardView(c, config) },
        Sized("Attic", """{"type":"statistic","entity":"sensor.a","stat_type":"mean","period":{"calendar":{"period":"day"}}}""") { c, config -> StatisticCardView(c, config) },
        Sized("Attic", """{"type":"picture-glance","title":"Attic","image":"/local/a.png","entities":[]}""") { c, config -> PictureCardView(c, config) },
        Sized("Attic", """{"type":"picture-entity","entity":"light.a","image":"/local/a.png"}""") { c, config -> PictureCardView(c, config) },
        Sized("Hall", """{"type":"thermostat","entity":"climate.a"}""") { c, config -> ThermostatCardView(c, config) },
        Sized("Attic", """{"type":"button","entity":"light.a"}""") { c, config -> ButtonCardView(c, config) },
    )

    /** Home Assistant's page has a root font of 14 px. */
    @Test fun aThemesSizeIsTaken() {
        for ((set, want) in listOf(null to 16f, "15px" to 15f, "1.125rem" to 15.75f, "calc(15px * var(--ha-font-size-scale))" to 15f, "big" to 16f)) for (p in large) {
            val vars = mapOf("ha-font-size-scale" to "1") + (if (set == null) emptyMap() else mapOf("ha-font-size-l" to set))
            val all = texts(p.make(ctx(vars), LovelaceParser.parseCard(JSONObject(p.json))))
            val t = all.firstOrNull { it.text.toString().trim() == p.text } ?: throw AssertionError("${p.json}: ${all.map { it.text }}")
            assertEquals("${p.json} with $set", want * activity.resources.displayMetrics.density, t.textSize, 0.01f)
        }
    }

    /** The thermostat's title is on a line twice its size: what's under it follows. The button's name is on one of 1.2. */
    @Test fun whatsBelowFollows() {
        fun height(json: String, size: String?, make: (VitroCardContext, CardConfig) -> View): Int {
            val card = make(ctx(if (size == null) emptyMap() else mapOf("ha-font-size-l" to size)), LovelaceParser.parseCard(JSONObject(json)))
            card.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            return card.measuredHeight
        }
        val thermostat = { size: String? -> height("""{"type":"thermostat","entity":"climate.a"}""", size) { c, config -> ThermostatCardView(c, config) } }
        assertEquals(thermostat(null), thermostat("16px"))
        assertEquals(thermostat(null) + 8, thermostat("20px"))
        val button = { size: String? -> height("""{"type":"button","entity":"light.a","show_icon":false}""", size) { c, config -> ButtonCardView(c, config) } }
        assertEquals(button(null), button("16px"))
        assertEquals(button(null) + 12f, button("26px").toFloat(), 1f)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun aPlantNameOnAPictureKeepsItsSixteenPixelLinesWhenItWraps() {
        store.putLocal(EntityState("plant.fern", "ok", mapOf("entity_picture" to "/local/fern.png")))
        val ctx = ctx(mapOf("ha-font-size-l" to "15px"))
        fun height(name: String): Int {
            val config = LovelaceParser.parseCard(JSONObject("""{"type":"plant-status","entity":"plant.fern","name":"$name"}"""))
            val card = PlantStatusCardView(ctx, config)
            card.measure(View.MeasureSpec.makeMeasureSpec(ctx.px(140f), View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            val header = texts(card).single { it.text.toString() == name }
            assertEquals(15f * ctx.dp, header.textSize, 0.01f)
            assertEquals(if (name == "Fern") 1 else 2, header.lineCount)
            assertEquals(ctx.px(16f * header.lineCount), header.measuredHeight - header.paddingTop - header.paddingBottom)
            return card.measuredHeight
        }
        assertEquals(height("Fern") + ctx.px(16f), height("Greenhouse Fern"))
    }

    /** These read the variables in Home Assistant's own style sheets: `.time-parts` and Markdown's `h2`. */
    @Test fun theClocksDigitsAndAMarkdownHeadingToo() {
        fun check(ctx: VitroCardContext, digits: Int, heading: Int) {
            val clock = ClockCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"clock"}""")))
            assertTrue("digits at $digits", texts(clock).any { it.typeface === VitroFonts.system(digits) })
            val markdown = MarkdownCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"markdown","content":"## Bins"}""")))
            val faces = texts(markdown).flatMap { t -> listOf(t.typeface) + ((t.text as? Spanned)?.getSpans(0, t.text.length, MdTypefaceSpan::class.java)?.map { it.face }.orEmpty()) }
            assertTrue("heading at $heading", faces.any { it === VitroFonts.system(heading) })
        }
        val theme = mapOf("ha-font-weight-medium" to "300", "ha-font-weight-bold" to "900")
        check(ctx(emptyMap()), 500, 700)
        check(ctx(theme), 300, 900)
        check(ctx(theme, mapOf("ha-font-weight-medium" to "900", "ha-font-weight-bold" to "300")), 900, 300)
    }

    @Test fun theLogbooksDatesAndTheCalendarListsDaysToo() {
        for ((vars, weight, size) in listOf(Triple(emptyMap(), 500, 16f), Triple(mapOf("ha-font-weight-medium" to "300", "ha-font-size-l" to "20px"), 300, 20f))) {
            val ctx = ctx(vars)
            val date = LogbookRows(ctx, { HaLogbook.Users.NONE }, LogbookRows.Layout.LIST, details = LogbookDetails(ctx)).dateView("Today")
            assertSame("$vars", VitroFonts.system(weight), date.typeface)
            val list = CalendarListView(ctx, listOf(CalendarListDay("Monday", "5 January", emptyList())), narrow = true) { 0f }
            assertEquals("$vars", size * ctx.dp, texts(list).first { it.text.toString() == "Monday" }.textSize, 0.01f)
        }
    }

    @Test fun theCardsOwnComesFirstAndNonsenseIsNone() {
        val own = ctx(mapOf("ha-font-weight-medium" to "600"), mapOf("ha-font-weight-medium" to "300"))
        assertEquals(300, own.pageWeight(PageWeight.MEDIUM))
        for (bad in listOf("heavy", "", "inherit", "var(--none)", "12px", "0", "-5", "1001")) assertEquals(bad, 500, ctx(mapOf("ha-font-weight-medium" to bad)).pageWeight(PageWeight.MEDIUM))
        assertEquals(700, ctx(mapOf("ha-font-weight-bold" to "bold")).pageWeight(PageWeight.BOLD))
    }

    @Test fun tileLinesUsePageDefaultsUnlessTheTileSetsItsOwn() {
        val theme = mapOf(
            "ha-font-size-s" to "13px", "ha-font-weight-normal" to "600",
            "ha-line-height-normal" to "1.5", "ha-line-height-condensed" to "1.25",
        )
        val config = LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"light.a"}"""))
        val page = TileCardView(ctx(theme), config)
        assertEquals(21f, page.infoStyle.primary.line, 0.001f)
        assertEquals(16.25f, page.infoStyle.secondary.line, 0.001f)
        assertSame(VitroFonts.system(600), page.stateView.typeface)
        val own = mapOf("ha-tile-info-secondary-font-size" to "16px", "ha-tile-info-primary-line-height" to "20px")
        val tile = TileCardView(ctx(theme, own), config)
        assertEquals(20f, tile.infoStyle.primary.line, 0.001f)
        assertEquals(20f, tile.infoStyle.secondary.line, 0.001f)
    }

    /** A line of the card's own keeps its say. */
    @Test fun aTilesOwnVariableComesBeforeThePages() {
        val tile = TileCardView(ctx(mapOf("ha-font-weight-medium" to "600", "ha-tile-info-primary-font-weight" to "400")), LovelaceParser.parseCard(JSONObject("""{"type":"tile","entity":"light.a"}""")))
        assertSame(VitroFonts.system(400), texts(tile).first { it.text.toString() == "Attic" }.typeface)
    }

    /** #4738: More Info state header's time row follows `--ha-font-size-l` (15 px in Frosted Glass Dark) and page weights. */
    @Test fun moreInfoStateHeaderUsesHaFontSizeLAndWeights() {
        fun header(vars: Map<String, String>): MoreInfoStateHeader {
            val c = ctx(vars)
            return MoreInfoStateHeader(c).apply {
                bind(null, "On", changedOverrideMs = c.now() - 25 * 60_000L)
            }
        }
        val plain = header(emptyMap())
        val plainTexts = texts(plain)
        val plainState = plainTexts.first { it.text.toString() == "On" }
        val plainTime = plainTexts.first { it !== plainState }
        val dp = plain.resources.displayMetrics.density
        assertEquals(16f * dp, plainTime.textSize, 0.01f)
        assertEquals(0.1f / 16f, plainTime.letterSpacing, 0.0005f)
        assertEquals(Math.round(16f * 1.6f * dp) + Math.round(8f * dp), plainTime.layoutParams.height)
        assertEquals(36f * dp * 1.2f + 16f * dp * 1.6f + 28f * dp, plain.naturalHeightPx, 0.01f)

        val frosted = header(mapOf("ha-font-size-l" to "15px", "ha-font-weight-medium" to "300", "ha-font-weight-normal" to "600"))
        val frostedTexts = texts(frosted)
        val frostedState = frostedTexts.first { it.text.toString() == "On" }
        val frostedTime = frostedTexts.first { it !== frostedState }
        assertEquals(15f * dp, frostedTime.textSize, 0.01f)
        assertEquals(0.1f / 15f, frostedTime.letterSpacing, 0.0005f)
        assertEquals(Math.round(15f * 1.6f * dp) + Math.round(8f * dp), frostedTime.layoutParams.height)
        assertEquals(36f * dp * 1.2f + 15f * dp * 1.6f + 28f * dp, frosted.naturalHeightPx, 0.01f)
        assertSame(VitroFonts.system(600), frostedState.typeface)
        assertSame(VitroFonts.system(300), frostedTime.typeface)
    }
}
