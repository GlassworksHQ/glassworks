/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.MeasureSpec
import dev.glassworks.engine.vitro.cards.AlertCardView
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.CardModStyle
import dev.glassworks.engine.vitro.theme.EdgeInsetsDp
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.LayerPool
import dev.glassworks.engine.vitro.ui.MarginCardFrame
import dev.glassworks.engine.vitro.ui.PanelScrollView
import dev.glassworks.engine.vitro.ui.SlotHeightFrame
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.marginFrame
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
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CardMarginTest {
    private fun densities(check: (Activity) -> Unit) {
        for (dpi in listOf(160, 213, 240, 320, 420)) {
            RuntimeEnvironment.setQualifiers("w960dp-h480dp-land-${dpi}dpi")
            Robolectric.buildActivity(Activity::class.java).setup().use { check(it.get()) }
        }
    }

    private fun dashboard(activity: Activity, view: String, version: String = "2026.12.4", store: EntityStore = EntityStore()): VitroView {
        store.apply {
            putLocal(EntityState("light.desk", "on", mapOf("friendly_name" to "Desk")))
            putLocal(EntityState("binary_sensor.door", "off", emptyMap()))
            putLocal(EntityState("todo.shopping", "0", emptyMap()))
            putLocal(EntityState("sensor.hall", "21.4", mapOf("friendly_name" to "Hall")))
        }
        val page = VitroView(activity, store, 0xFF000000.toInt()).apply {
            holdFirstBuildForStatesMs = 0
            useTestSession(haConfig = { JSONObject().put("version", version) })
            setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[$view]}""")), null)
        }
        activity.setContentView(page)
        ShadowLooper.idleMainLooper()
        val m = activity.resources.displayMetrics
        page.measure(MeasureSpec.makeMeasureSpec(m.widthPixels, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(m.heightPixels, MeasureSpec.EXACTLY))
        page.layout(0, 0, page.measuredWidth, page.measuredHeight)
        return page
    }

    private val tile = """{"type":"tile","entity":"light.desk"}"""
    private val clock = """{"type":"clock","clock_size":"medium"}"""
    private val shown = """[{"condition":"state","entity":"light.desk","state":"on"}]"""

    private fun mod(card: String, margin: String = "24px 0 0", border: Int = 1) =
        JSONObject(card).put("card_mod", JSONObject().put("style", "ha-card { margin: $margin; border-width: ${border}px; }")).toString()

    private fun section(cards: String) = """{"type":"sections","sections":[{"type":"grid","cards":[$cards]}]}"""
    private fun cell(card: String, rows: Any) = JSONObject(card).put("grid_options", JSONObject().put("columns", 12).put("rows", rows)).toString()
    private fun frames(v: View) = ParityViews.all(v).filterIsInstance<MarginCardFrame>().toList()

    @Test
    fun sideMarginsNeedOnlyTheNaturalMeasure() = densities { activity ->
        for (card in listOf(clock, tile)) {
            val page = dashboard(activity, section(cell(mod(card, "0 8px"), "auto")))
            val frame = frames(page).single()
            val surface = frame.inner as CardSurface
            val before = surface.measures
            frame.forceLayout()
            surface.forceLayout()
            frame.measure(MeasureSpec.makeMeasureSpec(frame.width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            assertEquals(card, 1, surface.measures - before)
            assertEquals(frame.measuredWidth - 2 * (8 * activity.resources.displayMetrics.density).roundToInt(), surface.measuredWidth)
        }
    }

    @Test
    fun theCardStaysAwakeWhileItsOverhangIsOnScreen() = densities { activity ->
        val pushed = mod(clock, "620px 0 0")
        val group = """{"type":"horizontal-stack","cards":[$pushed]}"""
        for (first in listOf(pushed, group)) {
            val cards = cell(first, 2) + "," + List(12) { cell(tile, 2) }.joinToString()
            val page = dashboard(activity, section(cards))
            val scroll = requireNotNull(page.currentScroll())
            val cull = requireNotNull(page.currentCull())
            val frame = frames(page).single()
            val root = generateSequence<View>(frame) { it.parent as? View }.first { it.parent is HaGridLayout }
            assertTrue(LayerPool.spillsPastCard(root))
            scroll.scrollTo(0, frame.paddingTop)
            cull.update()
            assertTrue("visible past the slot", !cull.skips(root))
            scroll.scrollTo(0, scroll.getChildAt(0).height)
            cull.update()
            assertTrue("off screen", cull.skips(root))
        }
    }

    /** Frontends 20260930.5, 20261028.8, 20261125.7, 20261223.0 and 20261230.0, each drawn at 960 x 480 CSS px. */
    @Test
    fun aTileCountsTheMarginOnceForAnAutoRowThenFillsTheResultingRow() = densities { activity ->
        val dp = activity.resources.displayMetrics.density
        val cards = listOf(cell(mod(tile), "auto"), cell(mod(tile), 2), cell(tile, "auto"))
        val page = dashboard(activity, section(cards.joinToString()))
        val tiles = ParityViews.all(page).filterIsInstance<CardSurface>().filter { it.cardType == "tile" }.toList()
        assertEquals(3, tiles.size)
        for ((i, css) in listOf(80, 120, 56).withIndex()) {
            assertEquals("$dp x, tile $i", (css * dp).toDouble(), tiles[i].height.toDouble(), 1.5)
        }
        for (slot in frames(page)) assertEquals(slot.height, slot.inner.height)
    }

    @Test
    fun theBorderBoxFillsBothFixedAndAutoRows() = densities { activity ->
        val dp = activity.resources.displayMetrics.density
        val types = listOf(
            tile, clock, """{"type":"date"}""", """{"type":"button","entity":"light.desk"}""",
            """{"type":"gauge","entity":"sensor.hall"}""", """{"type":"entity","entity":"sensor.hall"}""",
            """{"type":"glance","entities":["light.desk"]}""", """{"type":"markdown","content":"Hello"}""",
            """{"type":"entities","entities":["light.desk"]}""",
            """{"type":"energy-sankey","title":"Energy flow"}""",
            """{"type":"custom:mushroom-entity-card","entity":"light.desk"}""",
            """{"type":"custom:mushroom-template-card","primary":"Desk"}""",
            """{"type":"custom:button-card","entity":"light.desk","section_mode":true}""",
            """{"type":"custom:bar-card","entity":"sensor.hall"}""",
            """{"type":"custom:modern-circular-gauge","entity":"sensor.hall"}""",
        )
        for (border in listOf(0, 1, 4)) for (row in listOf("auto", 2)) {
            val cards = types.joinToString { cell(mod(it, "24px 8px 6px", border), row) }
            val slots = frames(dashboard(activity, section(cards)))
            assertEquals(types.size, slots.size)
            for ((i, slot) in slots.withIndex()) {
                val what = "${types[i]}, $dp x, $border px border, rows $row"
                assertEquals(what, (24 * dp).roundToInt(), slot.inner.top)
                assertEquals(what, slot.width - 2 * (8 * dp).roundToInt(), slot.inner.width)
                assertEquals(what, slot.height, slot.inner.height)
            }
        }
    }

    @Test
    fun onlyGridCellsAndRowsStretchTheirCardsInMasonry() = densities { activity ->
        val m = mod(tile)
        val conditional = """{"type":"conditional","conditions":$shown,"card":$m}"""
        val tall = """{"type":"clock","clock_size":"large"}"""
        for (type in listOf("horizontal-stack", "vertical-stack", "grid")) {
            val group = """{"type":"$type","columns":2,"square":false,"cards":[$conditional,$tall]}"""
            for (inSection in listOf(false, true)) {
                val page = dashboard(activity, if (inSection) section(group) else """{"cards":[$group]}""")
                val slot = frames(page).single()
                val full = inSection || type != "vertical-stack"
                assertEquals("$type, section $inSection", if (full) slot.height else slot.height - slot.paddingTop, slot.inner.height)
                // 20261125.7 at 1.5x: beside the large clock the tile stretches to 85.2px. Above it the tile stays 56px.
                val dp = activity.resources.displayMetrics.density
                if (!inSection && dp == 1.5f && type != "grid") {
                    assertEquals(if (full) 85.2 else 56.0, slot.inner.height / dp.toDouble(), 1.0)
                }
            }
        }
    }

    @Test
    fun versionLayoutAndOptionsDetermineWhichCardsFill() = densities { activity ->
        val ctx = testContext(activity)
        val style = CardModStyle(marginInsets = EdgeInsetsDp(0f, 24f, 0f, 0f))
        fun check(type: String, fills: Boolean, layout: String? = "grid", option: String? = null, version: String = "2026.12") {
            val raw = JSONObject().put("type", type)
            if (option != null) raw.put(option, true)
            val config = LovelaceParser.parseCard(raw)
            val session = testSession(haConfig = { JSONObject().put("version", version) })
            val context = testContext(activity, cardLayout = layout, session = session)
            val frame = marginFrame(activity, config, CardSurface(ctx), style, context)
            assertEquals("$type $version $layout $option", fills, frame is SlotHeightFrame)
        }
        for (release in listOf("2026.10", "2026.11", "2026.12", "2027.1.0b0")) {
            check("alert", release == "2027.1.0b0", version = release)
        }
        for (type in listOf("energy-sankey", "power-sankey", "water-sankey", "water-flow-sankey", "gas-sankey", "gas-flow-sankey",
            "heat-sankey", "energy-resource-sankey", "energy-resource-flow-sankey")) {
            check(type, true)
            check(type, true, "panel")
            check(type, false, null)
        }
        for (resource in listOf("energy", "gas", "water", "heat")) {
            check("$resource-devices-graph", false)
            check("$resource-devices-detail-graph", false)
        }
        for (type in listOf("energy-distribution", "energy-sources-table", "energy-compare", "custom:mini-graph-card")) check(type, false)
        for (type in listOf("shopping-list", "energy-gas-graph", "energy-heat-graph", "custom:bar-card", "custom:modern-circular-gauge", "custom:mushroom-template-card")) check(type, true, null)
        check("custom:mushroom-entity-card", true)
        check("custom:mushroom-entity-card", false, null)
        check("custom:mushroom-light-card", true, null, "fill_container")
        check("custom:button-card", false)
        check("custom:button-card", true, option = "section_mode")
    }

    @Test
    fun alertsHostAndTheShoppingListForwardTheHeightToTheVisibleSurface() = densities { activity ->
        val alert = mod("""{"type":"alert","entity":"binary_sensor.door"}""")
        val shopping = mod("""{"type":"shopping-list","entity":"todo.shopping"}""")
        for (rows in listOf("auto", 4)) {
            val config = section(cell(alert, rows) + "," + cell(shopping, rows))
            val page = dashboard(activity, config, "2027.1.0b0")
            val slots = frames(page)
            assertEquals(slots[0].height, ParityViews.all(page).filterIsInstance<AlertCardView>().single().cardBoxHeight)
            val list = ParityViews.all(slots[1]).filterIsInstance<CardSurface>().first()
            assertEquals(slots[1].height, list.height)
            val old = dashboard(activity, section(cell(alert, rows)))
            assertTrue(ParityViews.all(old).filterIsInstance<AlertCardView>().single().cardBoxHeight < frames(old).single().height)
        }
    }

    @Test
    fun shoppingListUsesTheSlotsMarginWhileItsBackgroundTemplateIsPending() = densities { activity ->
        val card = """{"type":"shopping-list","entity":"todo.shopping","card_mod":{"style":"ha-card { margin-top: 24px; background: {{ 'red' }}; }"}}"""
        val slot = frames(dashboard(activity, section(cell(card, 4)))).single()
        val list = ParityViews.all(slot).filterIsInstance<CardSurface>().first()
        assertEquals((24 * activity.resources.displayMetrics.density).roundToInt(), slot.paddingTop)
        assertEquals(slot.height, list.height)
    }

    @Test
    fun noSurfaceMeansNoMarginEvenAsTheAlertAppearsAndDisappears() = densities { activity ->
        val store = EntityStore()
        val alert = mod("""{"type":"alert","entity":"binary_sensor.gate"}""")
        val page = dashboard(activity, section(cell(alert, 2)), "2027.1.0b0", store)
        fun check(top: Int) {
            ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)
            val slot = frames(page).single() as SlotHeightFrame
            assertEquals(top, slot.paddingTop)
            assertEquals(top, slot.runsPastSlotPx)
        }
        check(0)
        store.putLocal(EntityState("binary_sensor.gate", "on", emptyMap()))
        check((24 * activity.resources.displayMetrics.density).roundToInt())
        store.applyCompressedEvent(JSONObject("""{"r":["binary_sensor.gate"]}"""))
        check(0)
        val mushroom = mod("""{"type":"custom:mushroom-entity-card"}""")
        assertTrue(frames(dashboard(activity, section(cell(mushroom, 2)))).isEmpty())
    }

    @Test
    fun anIslandAppliesTheMarginInThePageOnly() = densities { activity ->
        for (type in listOf("map", "distribution", "timer-list")) {
            val card = mod("""{"type":"$type","entities":["sensor.hall"],"entity":"timer_list.kitchen"}""")
            val page = dashboard(activity, section(cell(card, 2)))
            val island = ParityViews.all(page).filterIsInstance<WebIslandCardView>().single()
            assertTrue(type, WebIslandCardView.cardModFallback(testContext(activity), island.config)?.contains("24px") == true)
            assertTrue(type, frames(page).isEmpty())
            assertEquals(type, 120.0, island.height / activity.resources.displayMetrics.density.toDouble(), 1.0)
        }
    }

    @Test
    fun panelKeepsItsHeightThroughTheConditionalAndTheCardsOwnVisibility() = densities { activity ->
        for (card in listOf(clock, tile)) {
            val child = JSONObject(mod(card)).put("visibility", JSONArray(shown))
            val conditional = """{"type":"conditional","conditions":$shown,"card":$child}"""
            for (root in listOf(child.toString(), conditional)) {
                val page = dashboard(activity, """{"type":"panel","cards":[$root]}""")
                val scroll = ParityViews.all(page).filterIsInstance<PanelScrollView>().single()
                val slot = frames(page).single()
                assertEquals(root, scroll.height, slot.inner.height)
                assertEquals(root, scroll.height + slot.paddingTop, scroll.getChildAt(0).height)
            }
        }
    }

    @Test
    fun anInitiallyHiddenPanelCardGetsItsMarginWhenShown() = densities { activity ->
        val store = EntityStore()
        val visibility = JSONArray(shown.replace("light.desk", "binary_sensor.door"))
        val button = """{"type":"custom:button-card","entity":"light.desk","section_mode":true,"show_icon":false}"""
        val card = JSONObject(mod(button)).put("visibility", visibility)
        val root = """{"type":"conditional","conditions":$shown,"card":$card}"""
        val page = dashboard(activity, """{"type":"panel","cards":[$root]}""", store = store)
        val scroll = ParityViews.all(page).filterIsInstance<PanelScrollView>().single()
        val slot = frames(page).single()
        for (state in listOf("off", "on", "off")) {
            store.putLocal(EntityState("binary_sensor.door", state, emptyMap()))
            ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)
            assertEquals(state == "on", slot.isShown)
            if (slot.isShown) {
                assertEquals(scroll.height, slot.inner.height)
                assertEquals(scroll.height + slot.paddingTop, scroll.getChildAt(0).height)
            } else {
                assertTrue(scroll.getChildAt(0).height <= scroll.height)
            }
        }
    }

    @Test
    fun firstShownMasonryCardSharesTheColumnsTopMargin() = densities { activity ->
        val dp = activity.resources.displayMetrics.density
        val hidden = JSONObject(tile).put("visibility", JSONArray(shown.replace("\"on\"", "\"off\"")))
        for (top in listOf(0, 2, 24)) for (first in listOf("", "$hidden,")) {
            val page = dashboard(activity, """{"type":"masonry","cards":[$first${mod(clock, "${top}px 0 0")}]}""")
            val slot = frames(page).single()
            // HA: view padding 4px plus the larger of 4px and the card's top margin (28px for the clock in #5489).
            assertEquals("$dp x, $top", maxOf((4 * dp).toInt(), (top * dp).roundToInt()), slot.top + slot.inner.top)
            assertEquals(slot.height - slot.paddingTop, slot.inner.height)
        }
    }

    @Test
    fun masonrySharesTheGapWithTheNextCardsTopMargin() = densities { activity ->
        val dp = activity.resources.displayMetrics.density
        val hidden = JSONObject(tile).put("visibility", JSONArray(shown.replace("\"on\"", "\"off\"")))
        val empty = """{"type":"conditional","conditions":$shown,"card":$hidden}"""
        val twice = "$empty,$empty"
        for (before in listOf(tile, empty, "$tile,$empty", twice, "$tile,$twice")) for (top in listOf(0, 2, 6, 12, 24)) {
            val next = if (top == 0) clock else mod(clock, "${top}px 0 0")
            val page = dashboard(activity, """{"type":"masonry","cards":[$before,$next]}""")
            val frame = frames(page).singleOrNull()
            val slot = frame ?: ParityViews.all(page).filterIsInstance<CardSurface>().single { it.cardType == "clock" }
            val column = slot.parent as android.view.ViewGroup
            val above = column.getChildAt(0)
            // HA 20261125.7: one or two empty conditionals leave the same gap. The clock starts
            // at 12, 12, 12, 16 or 28 px from the page top, or 72, 72, 72, 76 or 88 after a tile.
            val bottom = if (before.startsWith(tile)) above.bottom else 0
            assertEquals("$before $top", maxOf(8, top) * dp.toDouble(), (slot.top + (frame?.paddingTop ?: 0) - bottom).toDouble(), 1.0)
        }
    }

    @Test
    fun masonryDoesNotCollapseThroughAStack() = densities { activity ->
        val stack = """{"type":"vertical-stack","card_mod":{"style":":host { padding-top: 12px; border: 2px solid red; }"},"cards":[${mod(clock)}]}"""
        val page = dashboard(activity, """{"type":"masonry","cards":[$stack]}""")
        val frame = frames(page).single()
        val column = generateSequence<View>(frame) { it.parent as? View }.first { it.parent is dev.glassworks.engine.vitro.ui.CardColumn }
        assertEquals((4 * activity.resources.displayMetrics.density).toInt(), column.top)
        assertEquals(0, frame.top - (frame.parent as View).paddingTop)
    }
}
