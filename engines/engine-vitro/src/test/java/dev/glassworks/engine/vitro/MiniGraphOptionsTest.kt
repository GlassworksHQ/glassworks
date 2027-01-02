/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.MiniGraphCardView
import dev.glassworks.engine.vitro.cards.MiniGraphColors
import dev.glassworks.engine.vitro.cards.MiniGraphConfig
import dev.glassworks.engine.vitro.cards.MiniGraphLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HistoryPoint
import dev.glassworks.engine.vitro.model.HaConfigErrors
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * mini-graph-card 0.13.0 with several states, theme colors and configs it refuses. The boxes and colors are what the card
 * itself drew in Home Assistant's frontend at the same width (docs/research/vitro-mini-graph.md).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1080dp-h720dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MiniGraphOptionsTest {
    private val left = graphWorkLeft()
    private val now = 1_794_499_680_000L
    private val opened = ArrayList<String>()
    private val theme by lazy { ThemeResolver.resolve(ThemeCatalog(), true) }

    @After fun language() = HaLocale.reset()

    private fun card(options: String, width: Int, vars: Map<String, String> = emptyMap()): MiniGraphCardView {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        for (i in 0..5) store.putLocal(EntityState("sensor.s$i", "${18.4 + i}", mapOf("friendly_name" to "Room $i", "unit_of_measurement" to "°C")))
        val points = (0..24).map { HistoryPoint((now - (24 - it) * 3_600_000L) / 1000.0, 18.0 + it % 5) }
        val ctx = VitroCardContext(
            context = activity, haBase = "http://192.0.2.1", store = store, theme = theme.copy(vars = theme.vars + vars),
            resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = { opened += it },
            fetchHistory = { ids, _, done -> done(ids.associateWith { points }) }, subscribeTemplate = { _, _ -> {} }, now = { now },
        )
        val card = MiniGraphCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type": "custom:mini-graph-card", "name": "Home", $options}""")))
        awaitGraphWork(left)
        if (HaLocale.current.language == "he") card.layoutDirection = View.LAYOUT_DIRECTION_RTL
        card.measure(View.MeasureSpec.makeMeasureSpec((width * 1.5).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, card.measuredWidth, card.measuredHeight)
        return card
    }

    private fun entities(n: Int, each: String = "") = (0 until n).joinToString(prefix = "\"entities\": [", postfix = "]") { """{"entity": "sensor.s$it", "show_state": true$each}""" }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun layout(card: View) = all(card).filterIsInstance<MiniGraphLayout>().single()

    /** [v]'s box as the page gave it: x, y, width and height, CSS px from inside the card's border. A text's width is the fonts'. */
    private fun assertBox(what: String, l: MiniGraphLayout, v: View?, x: Float, y: Float, w: Float, h: Float) {
        val b = l.cssBox(v!!) ?: RectF()
        val got = "$what: ${b.left}, ${b.top}, ${b.width()} x ${b.height()}, the page's $x, $y, $w x $h"
        assertEquals(got, x, b.left, 1.1f)
        assertEquals(got, y, b.top, 0.4f)
        assertEquals(got, w, b.width(), 1.1f)
        assertEquals(got, h, b.height(), 0.7f)
    }

    @Test fun severalStatesAreSmallAndUnderEachOther() {
        val l = layout(card(entities(3, """, "show_indicator": true, "state_adaptive_color": true"""), 324))
        val (a, b) = l.secondary
        assertBox("the first's value", l, l.primary!!.value, 26f, 56.3f, 65f, 40.31f)
        assertBox("a value", l, a.value, 252.5f, 56.3f, 38f, 24.19f)
        assertBox("its unit", l, a.uom, 294f, 61.67f, 12f, 18.81f)
        assertBox("its dot", l, a.indicator, 239.06f, 64.19f, 8.39f, 8.39f)
        assertBox("the next value", l, b.value, 252.5f, 88.88f, 38f, 24.19f)
        assertBox("its dot", l, b.indicator, 239.06f, 96.77f, 8.39f, 8.39f)
        assertEquals("2.4em of .6em", 2.4f * 0.6f * 14f * 1.5f, a.value.textSize, 0.01f)
    }

    @Test fun theRowIsAsTallAsTheSmallStates() {
        val l = layout(card(entities(6) + """, "show": {"legend": false}""", 498))
        assertEquals(5, l.secondary.size)
        assertBox("the last value", l, l.secondary.last().value, 426.5f, 186.61f, 38f, 24.19f)
        assertEquals("the graph after a 1em gap", 226.8f, l.cssBox(l.chart)!!.top, 0.7f)
    }

    @Test fun aNarrowCardSqueezesTheStatesAndTheFirstsDot() {
        val l = layout(card(entities(3, """, "show_indicator": true"""), 150))
        assertBox("the first's dot", l, l.primary!!.indicator, 16f, 71.45f, 7.86f, 10f)
        assertBox("the first's value", l, l.primary!!.value, 23.86f, 56.3f, 51.11f, 40.31f)
        assertBox("a value", l, l.secondary[0].value, 98.06f, 56.3f, 30.44f, 24.19f)
        assertBox("its dot", l, l.secondary[0].indicator, 84.63f, 64.19f, 8.39f, 8.39f)
    }

    @Test fun aRightToLeftPageHasThemOnTheLeft() {
        HaLocale.set(HaLocale.current.copy(language = "he"), notify = false)
        val l = layout(card(entities(3, """, "show_indicator": true"""), 324))
        assertBox("a value", l, l.secondary[0].value, 47.59f, 56.3f, 38f, 24.19f)
        assertBox("its unit", l, l.secondary[0].uom, 35.59f, 61.67f, 12f, 18.81f)
        assertBox("its dot, still on the left", l, l.secondary[0].indicator, 22.16f, 64.19f, 8.39f, 8.39f)
    }

    @Test fun oneOtherStateIsAsLargeAsTheFirstWithoutADot() {
        val l = layout(card(entities(2, """, "show_indicator": true"""), 324))
        assertBox("its value", l, l.secondary.single().value, 217.5f, 56.3f, 65f, 40.31f)
        assertNull(l.secondary.single().indicator)
    }

    /** #4059: TalkBack read the card, then "21.4", then "°C", all three the same sensor's button. */
    @Test fun theMainStateIsReadWithTheCardAndNotAgainInPieces() {
        val card = card(entities(3), 324)
        VitroAccess.applyDefaults(card)
        val main = layout(card).primary!!
        for (tv in listOf(main.value, main.uom)) {
            assertFalse(tv.text.toString(), VitroAccess.isControl(tv))
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, tv.importantForAccessibility)
            assertTrue("a finger still opens it", tv.performClick())
        }
        assertEquals(listOf("sensor.s0", "sensor.s0"), opened)
        assertTrue(card.contentDescription.toString(), "°C" in card.contentDescription)
    }

    @Test fun eachStateOpensItsOwnEntity() {
        val card = card(entities(3), 324)
        val hits = layout(card).secondary.map { it.hit!! }
        assertEquals(listOf("Room 1, 19.4 °C", "Room 2, 20.4 °C"), hits.map { it.contentDescription.toString() })
        hits.forEach { it.performClick() }
        // Between two of them the page's tap is the card's.
        assertTrue(hits[0].bottom < hits[1].top)
        card.performClick()
        assertEquals(listOf("sensor.s1", "sensor.s2", "sensor.s0"), opened)
    }

    private fun value(card: View, s: String) = all(card).filterIsInstance<TextView>().single { it.text.toString() == s }

    @Test fun invalidPaintLeavesTheIconRuleAndTextAloneAndFillsBlack() {
        fun withPaint(paint: String) = layout(card(""""entities": [{"entity":"sensor.s0","state_adaptive_color":true,"show_indicator":true}],
            "show":{"icon_adaptive_color":true,"name_adaptive_color":true},"line_color":"$paint"""", 416))
        for (paint in listOf("", "amber", "#ggg", "rgb(., 2, 3)", "rgb(1., 2, 3)", "hsl(180., 50.%, 50.%)", "rgb(1, 2)", "var(accent, #f00)")) {
            val l = withPaint(paint)
            assertEquals(paint, theme.stateIconColor, l.header!!.icon!!.tintColor)
            assertEquals(paint, theme.primaryTextColor, l.header!!.name!!.currentTextColor)
            assertEquals(paint, theme.primaryTextColor, l.primary!!.value.currentTextColor)
            assertEquals(paint, Color.BLACK, l.primary!!.indicator!!.color)
        }
        assertEquals(theme.primaryTextColor, withPaint("var(--missing)").header!!.icon!!.tintColor)
    }

    @Test fun aColorThePageCantMakeOutLeavesTheTextAndFillsBlack() {
        val card = card("""${entities(4, """, "state_adaptive_color": true, "show_indicator": true""")}, "line_color": ["var(--nope)", "var(--nope, red)", "var(--primary-text-color)", "currentColor"]""", 498)
        val l = layout(card)
        val text = value(card, "Room 0").currentTextColor or Color.BLACK
        assertEquals("the state", text, l.primary!!.value.currentTextColor or Color.BLACK)
        assertEquals("its dot", Color.BLACK, l.primary!!.indicator!!.color)
        assertEquals("a fallback", Color.RED, l.secondary[0].value.currentTextColor)
        assertEquals("a theme's variable", text, l.secondary[1].indicator!!.color)
        assertEquals("currentColor", text, l.secondary[2].indicator!!.color)
    }

    /** The page draws the color; Vitro can't read it, and black could vanish on a dark card. */
    @Test fun aThemeColorVitroCantReadIsTheAccentColor() {
        val vars = mapOf("mix" to "light-dark(red, blue)", "via" to "var(--mix)", "from" to "rgb(from red r g b / 50%)", "ok" to "oklch(0.7 0.1 200)", "size" to "12px")
        val card = card("""${entities(5, """, "show_indicator": true, "state_adaptive_color": true""")}, "line_color": ["var(--mix)", "var(--via)", "var(--from)", "var(--ok)", "var(--size)"]""", 498, vars)
        val l = layout(card)
        assertEquals(List(4) { theme.accentColor } + Color.BLACK, (listOf(l.primary!!) + l.secondary).map { it.indicator!!.color })
        assertEquals(theme.accentColor, l.primary!!.value.currentTextColor)
    }

    @Test fun aLineTakesTheFirstColorOnlyWhereItHasNone() {
        fun colors(json: String) = MiniGraphColors(MiniGraphConfig(JSONObject("""{"entities": ["sensor.a", "sensor.b", "sensor.c"], $json}"""))) { mapOf("red" to Color.RED, "blue" to Color.BLUE)[it] }
        val c = colors(""""line_color": ["red", "var(--nope)"]""")
        assertEquals(listOf(Color.RED, Color.BLACK, Color.RED), (0..2).map { c.of(1.0, it) })
        assertEquals(listOf(true, false, true), (0..2).map(c::known))
        for (list in listOf("""["red", null]""", """["red", ""]""", """["red"]""")) {
            val lines = colors(""""line_color": $list""")
            assertEquals(list, List(3) { Color.RED }, (0..2).map { lines.of(1.0, it) })
        }
        // With thresholds the line's color isn't read.
        val t = colors(""""line_color": ["var(--nope)"], "color_thresholds": [{"value": 0, "color": "red"}, {"value": 10, "color": "blue"}]""")
        assertTrue(t.known(0))
    }

    private fun error(json: String) = HaConfigErrors.of("custom:mini-graph-card", JSONObject(json))

    @Test fun aConfigTheCardRefusesIsAnErrorInItsWords() {
        val docs = "\n See https://github.com/kalkih/mini-graph-card/blob/master/README.md"
        val list = "Please provide the \"entities\" option as a list.$docs"
        for (json in listOf("""{"entity": "sensor.a"}""", """{"entities": "sensor.a"}""", """{"entities": null}""")) assertEquals(json, list, error(json))
        assertEquals("\"line_color_above/line_color_below\" was removed, please use \"color_thresholds\".$docs", error("""{"entities": ["sensor.a"], "line_color_below": [{"value": 1, "color": "red"}]}"""))
        val ends = "The first and last thresholds must have a set \"value\".$docs"
        assertEquals(ends, error("""{"entities": ["sensor.a"], "color_thresholds": [{"color": "red"}, {"value": 3, "color": "blue"}]}"""))
        assertEquals(ends, error("""{"entities": ["sensor.a"], "color_thresholds": ["red", "blue"]}"""))
        for (json in listOf(
            """{"entities": []}""", """{"entities": ["sensor.a"], "line_color_above": ""}""", """{"entities": ["sensor.a"], "color_thresholds": []}""",
            """{"entities": ["sensor.a"], "color_thresholds": [{"value": 0, "color": "red"}, "blue", {"value": 3, "color": "blue"}]}""",
        )) assertNull(json, error(json))
        assertFalse(LovelaceParser.parseCard(JSONObject("""{"type": "custom:mini-graph-card", "entity": "sensor.a"}""")).inIsland())
    }

    @Test fun nullEntityColorAndAggregateFuncAreTreatedAsUnset() {
        val raw = JSONObject("""{"type": "custom:mini-graph-card", "aggregate_func": "max",
            "color_thresholds": [{"value": 10, "color": "#0000ff"}, {"value": 30, "color": "#ff0000"}],
            "entities": [{"entity": "sensor.s0", "color": null, "aggregate_func": null}]}""")
        assertFalse("null entity color stays native", LovelaceParser.parseCard(raw).inIsland())
        val mg = MiniGraphConfig(raw)
        assertNull(mg.entities[0].color)
        assertNull(mg.entities[0].aggregate)
        assertEquals("max", dev.glassworks.engine.vitro.cards.MiniGraphData.graphs(mg)[0].aggregate)
        val colors = MiniGraphColors(mg) { dev.glassworks.engine.vitro.cards.ButtonCardCss.color(it) }
        assertEquals(0xFFFF0000.toInt(), colors.of(35.0, 0))
        val topNull = MiniGraphConfig(JSONObject("""{"entities": ["sensor.s0"], "aggregate_func": null}"""))
        assertEquals("avg", topNull.aggregate)
    }
}
