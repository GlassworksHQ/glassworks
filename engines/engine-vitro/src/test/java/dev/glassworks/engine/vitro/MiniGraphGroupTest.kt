/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.MiniGraphCardView
import dev.glassworks.engine.vitro.cards.MiniGraphConfig
import dev.glassworks.engine.vitro.cards.MiniGraphLayout
import dev.glassworks.engine.vitro.cards.OwnHeightSlot
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HistoryPoint
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ExactStackColumn
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.buildCard
import dev.glassworks.engine.vitro.ui.shadowReachPx
import dev.glassworks.engine.vitro.ui.shadowSurface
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
import kotlin.math.roundToInt

/** mini-graph-card 0.13.0, style.js:49-61. Positions measured in HA's frontend from the edge of ha-card. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MiniGraphGroupTest {
    private val now = 1_794_499_680_000L

    private fun draw(
        width: Int, css: String = "", legend: Boolean = false, rows: Int? = null, group: Boolean = true,
        wrap: (JSONObject) -> JSONObject = { it },
    ): MiniGraphCardView {
        val left = graphWorkLeft()
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        val id = "binary_sensor.front_door"
        store.putLocal(EntityState(id, "on", emptyMap()))
        val theme = ThemeResolver.resolve(ThemeCatalog(), true).copy(
            cardBorderWidthDp = 3f, cardShadowCss = "0 3px 5px #470099", cardElevationDp = 3f,
        )
        val ctx = VitroCardContext(
            context = activity, haBase = "http://192.0.2.1", store = store, theme = theme,
            resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
            fetchHistory = { _, _, _ -> error("Mapped states need the original history") },
            fetchStateHistory = { _, _, _, value, done ->
                val minutes = listOf(1560, 840, 720, 540, 480, 360, 300, 40)
                val states = listOf("off", "on", "off", "unavailable", "off", "on", "off", "on")
                done(minutes.zip(states).mapNotNull { (m, s) -> value(s)?.let { HistoryPoint(now / 1000.0 - m * 60, it) } })
            },
            subscribeTemplate = { _, _ -> {} }, now = { now },
        )
        val raw = JSONObject("""{"type":"custom:mini-graph-card", "name":"Front door", "group":$group,
            "entities":[{"entity":"$id", "id":"unused"}], "state_map":["off",{"value":"on","label":true}],
            "line_color":"#47bbee", "show":{"icon":false,"points":true}}""")
        if (legend) {
            raw.getJSONArray("entities").getJSONObject(0).put("name", "Front")
            raw.getJSONArray("entities").put(JSONObject().put("entity", id).put("name", "Back"))
            raw.getJSONObject("show").put("extrema", true).put("legend", true)
        }
        if (css.isNotEmpty()) raw.put("card_mod", JSONObject().put("style", css))
        ctx.viewType = "sections"
        val outer = wrap(raw)
        if (rows != null) outer.put("grid_options", JSONObject().put("columns", 12).put("rows", rows))
        val view = VitroView(activity, store, 0).buildCard(LovelaceParser.parseCard(outer), ctx, false, layout = "grid")
        awaitGraphWork(left)
        val height = if (rows == null) View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            else View.MeasureSpec.makeMeasureSpec(((rows * 64 - 8) * ctx.dp).roundToInt(), View.MeasureSpec.EXACTLY)
        view.measure(View.MeasureSpec.makeMeasureSpec((width * ctx.dp).roundToInt(), View.MeasureSpec.EXACTLY), height)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        fun graph(v: View): MiniGraphCardView? = when (v) {
            is MiniGraphCardView -> v
            is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { graph(v.getChildAt(it)) }
            else -> null
        }
        return checkNotNull(graph(view)) { outer.getString("type") }
    }

    @Test fun groupKeepsTheGapsAndDropsOnlyTheOutsidePadding() {
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("${dpi}dpi")
            // A 432 px sections page, alone and in a vertical-stack (416). Also exercise the narrower
            // 378 px slot measured in an Entities card, where the whole view still runs in HA.
            for (width in listOf(416, 378)) {
                val card = draw(width)
                val l = card.getChildAt(0) as MiniGraphLayout
                val dp = card.resources.displayMetrics.density
                fun edge(what: String, css: Double, actual: Int) {
                    val px = (css * dp).roundToInt()
                    assertTrue("$what at $dpi dpi, $width wide: $actual, expected $px", kotlin.math.abs(px - actual) <= 1)
                }
                assertEquals(0, card.contentInsetPx)
                assertEquals(0, card.shadowReachPx)
                assertEquals("true", l.primary!!.value.text.toString())
                edge("header left", 0.0, l.header!!.name!!.left)
                edge("header top", 0.0, l.header!!.name!!.top)
                edge("state left", 0.0, l.primary!!.value.left)
                // Android positions this TextView by its baseline. Compare the CSS line box and the ink separately.
                val state = l.primary!!.value
                edge("state line box", 39.515625, (l.cssBox(state)!!.top * dp).roundToInt())
                edge("state baseline", 70.515625, state.top + state.baseline)
                edge("graph top", 95.828125, l.chart.top)
                edge("graph width", width.toDouble(), l.chart.width)
                edge("bottom", 95.828125 + width / 5.0, card.height)

                // The same child inside a vertical-stack still fills its column and starts at its top.
                val stack = ExactStackColumn(card.context)
                stack.addView(card, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                stack.measure(View.MeasureSpec.makeMeasureSpec(card.width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
                stack.layout(0, 0, stack.measuredWidth, stack.measuredHeight)
                edge("stack header", 0.0, card.top + l.header!!.name!!.top)
                edge("stack graph width", width.toDouble(), l.chart.width)
                edge("stack bottom", 95.828125 + width / 5.0, stack.height)
            }
        }
    }

    @Test fun fixedSectionRowsSizeTheSlotAndLeaveTheWholeGraphVisible() {
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("${dpi}dpi")
            for (group in listOf(true, false)) for (rows in 1..4) {
                val card = draw(416, rows = rows, group = group)
                val dp = card.resources.displayMetrics.density
                fun edge(css: Double, actual: Int) {
                    val expected = (css * dp).roundToInt()
                    assertTrue("group=$group, rows=$rows, dpi=$dpi: $actual, expected $expected", kotlin.math.abs(expected - actual) <= 1)
                }
                // Gecko lays out the 3px theme border in whole device pixels before sizing the SVG.
                // At 420 dpi that is 7px per side (NS_ROUND_BORDER_TO_PIXELS), at 240 dpi it is 4px.
                val border = if (group) 0.0 else when (dpi) {
                    420 -> 7.0 / dp
                    240 -> 4.0 / dp
                    else -> 3.0
                }
                val graphTop = 95.828125 + (if (group) 0 else 16) + border
                val graphBottom = graphTop + (416 - 2 * border) / 5
                edge(graphBottom + border, card.height)
                val slot = card.parent as OwnHeightSlot
                edge(rows * 64.0 - 8, slot.height)
                assertEquals((card.height - slot.height).coerceAtLeast(0), slot.runsPastSlotPx)
                val l = card.getChildAt(0) as MiniGraphLayout
                edge(graphTop, l.top + l.chart.top)
                // The row and SVG round separately. Compare their visible bottom with HA's measured edge.
                edge(graphBottom, minOf(l.top + l.chart.bottom, card.height))
            }
        }
    }

    @Test fun anEmptyGraphStillTakesItsConfiguredAspectRatio() {
        val card = draw(416) {
            it.getJSONArray("entities").getJSONObject(0).put("show_graph", false)
            it.put("height", 300)
        }
        val chart = (card.getChildAt(0) as MiniGraphLayout).chart
        assertEquals(250, chart.height)
        assertTrue(!chart.drawn)
    }

    @Test fun fixedRowsApplyThroughWrappers() {
        val visible = JSONArray("""[{"condition":"state","entity":"binary_sensor.front_door","state":"on"}]""")
        val wrappers = listOf("conditional", "inner visibility", "visibility", "margin", "custom:mod-card",
            "entity-filter", "vertical-stack", "horizontal-stack")
        for (type in wrappers) {
            val card = draw(416, rows = 1) { inner ->
                when (type) {
                    "visibility" -> inner.put("visibility", visible)
                    "margin" -> inner.put("card_mod", JSONObject().put("style", "ha-card { margin-top: 4px; }"))
                    "inner visibility", "conditional" -> JSONObject("""{"type":"conditional","conditions":[]}""")
                        .put("card", if (type == "inner visibility") inner.put("visibility", visible) else inner)
                    "entity-filter" -> JSONObject("""{"type":"entity-filter","entities":["binary_sensor.front_door"],"state_filter":["on"]}""").put("card", inner)
                    "custom:mod-card" -> JSONObject().put("type", type).put("card", inner)
                    else -> JSONObject().put("type", type).put("cards", JSONArray().put(inner))
                }
            }
            // In HA's horizontal flex row the host stretches to 56 px and ha-card clips at that height.
            assertEquals(type, if (type == "horizontal-stack") 56 else 179, card.height)
            checkClipping(type, card)
        }
    }

    private fun checkClipping(type: String, card: MiniGraphCardView) {
        // A correctly sized SVG still disappears if a wrapper clips at the slot's edge.
        var bottom = card.height
        var child: View = card
        while (true) {
            val parent = child.parent as? ViewGroup ?: break
            bottom += child.top
            assertTrue("$type clipped by ${parent.javaClass.simpleName}", !parent.clipChildren || bottom <= parent.height)
            child = parent
        }
    }

    @Test fun onlyTheDirectChildOfAHorizontalStackStretches() {
        val visible = JSONArray("""[{"condition":"state","entity":"binary_sensor.front_door","state":"on"}]""")
        fun conditional(inner: JSONObject) = JSONObject("""{"type":"conditional","conditions":[]}""").put("card", inner)
        fun stack(type: String, child: JSONObject) = JSONObject().put("type", type).put("cards", JSONArray().put(child))
        for (type in listOf("direct", "visibility", "conditional", "inner visibility", "nested conditional",
            "entity-filter", "vertical-stack", "custom:mod-card")) {
            val card = draw(416, rows = 1) { inner ->
                val child = when (type) {
                    "direct" -> inner
                    "visibility" -> inner.put("visibility", visible)
                    "conditional" -> conditional(inner)
                    "inner visibility" -> conditional(inner.put("visibility", visible))
                    "nested conditional" -> conditional(conditional(inner))
                    "entity-filter" -> JSONObject("""{"type":"entity-filter","entities":["binary_sensor.front_door"],"state_filter":["on"]}""").put("card", inner)
                    "vertical-stack" -> stack(type, inner)
                    else -> JSONObject().put("type", type).put("card", inner)
                }
                stack("horizontal-stack", child)
            }
            assertEquals(type, if (type == "direct" || type == "visibility") 56 else 179, card.height)
            checkClipping(type, card)
        }
    }

    @Test fun aVerticalStackPlacesTheNextGraphBelowTheFirstOne() {
        val card = draw(416, rows = 1) { inner ->
            JSONObject().put("type", "vertical-stack").put("cards", JSONArray().put(inner).put(inner))
        }
        val stack = generateSequence<View>(card) { it.parent as? View }.filterIsInstance<ExactStackColumn>().first()
        assertEquals(56, stack.height)
        assertEquals(179 + 8, stack.getChildAt(1).top)
    }

    @Test fun groupedPaddingLonghandsCompeteWithTheShorthand() {
        for (side in listOf("top", "right", "bottom", "left")) for (important in listOf(false, true)) {
            val rule = "padding-$side: 12px" + if (important) " !important" else ""
            val card = draw(416, "ha-card { $rule; }")
            val padding = listOf(card.paddingTop, card.paddingRight, card.paddingBottom, card.paddingLeft)
            assertEquals(rule, listOf("top", "right", "bottom", "left").map { if (important && it == side) 12 else 0 }, padding)
        }
        assertEquals(6, draw(416, "ha-card { padding-left: 12px; padding: 6px !important; }").paddingLeft)
    }

    @Test fun groupedBorderNeedsAStyleAsWellAsAWidth() {
        val rules = mapOf("border-width:5px" to 0, "border-style:solid" to 3, "border-color:red" to 0, "border:5px solid red" to 5)
        for ((rule, width) in rules) for (important in listOf(false, true)) {
            val css = rule + if (important) " !important" else ""
            val card = draw(416, "ha-card { $css; }")
            assertEquals(css, List(4) { if (important) width else 0 }, card.drawnBorderSides.toList())
        }
    }

    @Test fun onlyImportantPaddingAndShadowsBeatTheGroupRule() {
        val mixed = draw(416, "ha-card { padding: 12px; box-shadow: 0 3px 5px #470099 !important; }")
        assertEquals(0, mixed.paddingTop)
        assertTrue(mixed.shadowSurface?.boxShadows != null)
        val reversed = draw(416, "ha-card { padding: 12px !important; box-shadow: 0 3px 5px #470099; }")
        assertEquals(12, reversed.paddingTop)
        assertEquals(198, reversed.height)
        assertEquals(null, reversed.shadowSurface?.boxShadows)
    }

    @Test fun groupedInfoAndLegendRunToTheEdges() {
        val card = draw(416, legend = true)
        val l = card.getChildAt(0) as MiniGraphLayout
        assertEquals(0, l.info.first().type.left)
        assertEquals(416, l.info.last().type.right)
        assertEquals(2, l.legend.size)
        assertEquals(205, l.chart.top)
    }

    @Test fun onlyAnImportantBorderBeatsTheGroupRule() {
        val normal = draw(416, "ha-card { border: 5px solid red; background: #224466; }")
        assertEquals(0, normal.contentInsetPx)
        val pixels = Bitmap.createBitmap(normal.width, normal.height, Bitmap.Config.ARGB_8888)
        normal.draw(Canvas(pixels))
        assertEquals(0xff224466.toInt(), pixels.getPixel(1, normal.height / 2))
        val important = draw(416, "ha-card { border: 5px solid red !important; background: #224466; }")
        assertEquals(5, important.contentInsetPx)
    }

    @Test fun labelsUseTheValueWhenFalsyAndPrintOtherScalarsAsWritten() {
        val map = MiniGraphConfig(JSONObject("""{"state_map":[{"value":"a","label":""},{"value":"b","label":false},
            {"value":"c","label":0},{"value":"d","label":true},{"value":"e","label":2.0},{"value":"f","label":1.25},
            {"value":"g","label":"0"},{"value":"h"},{"value":"i","label":1e-7}]}"""))
        assertEquals(listOf("a", "b", "c", "true", "2", "1.25", "0", "h", "1e-7"), map.stateMap.map { it.label })
    }
}
