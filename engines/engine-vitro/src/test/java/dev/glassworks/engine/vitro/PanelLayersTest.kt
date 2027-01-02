/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.View.LAYER_TYPE_HARDWARE
import android.view.View.LAYER_TYPE_NONE
import android.view.View.MeasureSpec
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.ExactStackColumn
import dev.glassworks.engine.vitro.ui.LayerPool
import dev.glassworks.engine.vitro.ui.PanelLayers
import dev.glassworks.engine.vitro.ui.PanelScrollView
import dev.glassworks.engine.vitro.ui.TitledColumn
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.cacheCardAsLayer
import dev.glassworks.engine.vitro.ui.renderView
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** Which cards of a panel view are drawn through a hardware layer (#4063), on a 2 GB panel of the S1's size. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1440dp-h720dp-mdpi")
class PanelLayersTest {
    private val tile = """{"type": "tile", "entity": "light.lounge"}"""

    /** A card of about [lines] x 40 px. */
    private fun text(lines: Int) = """{"type": "markdown", "content": "${List(lines) { "Line $it" }.joinToString("\\n\\n")}"}"""
    private fun stack(vararg cards: String, title: String = "") = """{"type": "vertical-stack", "title": "$title", "cards": [${cards.joinToString()}]}"""

    private fun panel(card: String, more: String? = null, theme: Map<String, String> = emptyMap(), check: (VitroView) -> Unit) {
        val store = EntityStore()
        store.putLocal(EntityState("light.lounge", "on", mapOf()))
        store.putLocal(EntityState("camera.porch", "streaming", mapOf("supported_features" to 2)))
        Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
            val view = VitroView(activity.get(), store, 0xFF000000.toInt()).apply {
                holdFirstBuildForStatesMs = 0
                useTestSession(accessToken = { FakeHaServer.TOKEN })
                layerPool.cardLayers = LayerPool.CardLayers.BIG
                if (theme.isNotEmpty()) setThemes(ThemeCatalog(defaultTheme = "Page", themes = mapOf("Page" to ThemeCatalog.ThemeDefinition(theme))))
                setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"type": "panel", "cards": [$card]}${more?.let { ", $it" }.orEmpty()}]}""")), null)
            }
            activity.get().setContentView(view)
            lay(view)
            check(view)
        }
    }

    private fun lay(view: VitroView, height: Int = 720) {
        ShadowLooper.idleMainLooper()
        view.measure(MeasureSpec.makeMeasureSpec(1440, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
        view.layout(0, 0, 1440, height)
    }

    private fun column(view: VitroView) = ParityViews.all(view).filterIsInstance<ExactStackColumn>().first { it !is TitledColumn }
    private fun layers(view: VitroView) = column(view).let { c -> (0 until c.childCount).map { c.getChildAt(it).layerType == LAYER_TYPE_HARDWARE } }
    private fun parents(v: View, top: View) = generateSequence(v.parent as? View) { it.parent as? View }.takeWhile { it !== top }

    @Test fun eachOfTheStacksCardsGetsItsOwnLayerButTiles() {
        for (title in listOf("", "Upstairs")) panel(stack(text(10), tile, text(14), title = title)) { view ->
            assertEquals(listOf(true, false, true), layers(view))
            assertTrue("nothing around them has one", (parents(column(view), view) + column(view)).all { it.layerType == LAYER_TYPE_NONE })
        }
    }

    private fun only(view: VitroView) = ParityViews.all(view).filterIsInstance<PanelScrollView>().single().getChildAt(0)

    @Test fun aPanelsOnlyCardGetsALayerWhenItScrolls() {
        panel(text(30)) { view -> assertEquals("${only(view).height} px", LAYER_TYPE_HARDWARE, only(view).layerType) }
        panel(text(10)) { view -> assertEquals("${only(view).height} px", LAYER_TYPE_NONE, only(view).layerType) }
    }

    /** A card that fills the view (#3904) is as tall as the screen and doesn't scroll: no layer, until its content is taller than that. */
    @Test fun aCardThatFillsTheViewExactlyHasNoLayer() {
        fun entities(rows: Int) = """{"type": "entities", "entities": [${List(rows) { "\"light.lounge\"" }.joinToString()}]}"""
        for ((fits, scrolls) in listOf(entities(10) to entities(30), text(10) to text(30))) {
            panel(fits) { view ->
                assertEquals(720, only(view).height)
                assertEquals(LAYER_TYPE_NONE, only(view).layerType)
                for ((height, layer) in listOf(300 to LAYER_TYPE_HARDWARE, 720 to LAYER_TYPE_NONE)) {
                    lay(view, height)
                    assertEquals("$height px", layer, only(view).layerType)
                }
            }
            panel(scrolls) { view ->
                assertTrue("${only(view).height} px", only(view).height > 720)
                assertEquals(LAYER_TYPE_HARDWARE, only(view).layerType)
            }
        }
    }

    /** A chart goes first among the big cards ([PanelLayers.rank]). One too short to be big takes only what those leave, as any small card. */
    @Test fun aShortChartTakesNoBigCardsLayer() = panel(stack(text(10), text(14))) { view ->
        val pool = view.layerPool
        val chart = LovelaceParser.parseCard(JSONObject("""{"type": "custom:mini-graph-card", "entities": ["sensor.a"]}"""))
        fun fill(budget: LayerPool.CardLayerBudget) = generateSequence { View(view.context).takeIf { budget.claim(it, 512, 512, rank = 1) }?.apply { setLayerType(LAYER_TYPE_HARDWARE, null) } }.toList()
        val page = pool.createBudget()
        val short = View(view.context)
        view.cacheCardAsLayer(short, chart, testContext(view.context, view.store), checkNotNull(PanelLayers.rank(chart)), layers = page)
        short.layout(0, 0, 1440, 40)
        assertEquals("with room it has one", LAYER_TYPE_HARDWARE, short.layerType)
        val big = fill(page)
        assertEquals("the big cards take it", LAYER_TYPE_NONE, short.layerType)
        pool.again(short)
        assertEquals("and keep it", big.size, big.count { it.layerType == LAYER_TYPE_HARDWARE })
        assertEquals(LAYER_TYPE_NONE, short.layerType)
        big.forEach(page::release)
        val other = pool.createBudget(allowSmall = false, kept = true)
        fill(other)
        pool.again(short)
        assertEquals("another kept page's count too", LAYER_TYPE_NONE, short.layerType)
        pool.dropBudget(other)
        pool.again(short)
        assertEquals("until that page is gone", LAYER_TYPE_HARDWARE, short.layerType)
    }

    @Test fun aStackThatFitsOnTheScreenHasNoneUntilItScrolls() = panel(stack(text(6), text(6))) { view ->
        assertTrue("${column(view).height} px", column(view).height < 720)
        assertEquals(listOf(false, false), layers(view))
        for ((height, layered) in listOf(300 to true, 720 to false)) {
            lay(view, height)
            assertEquals("$height px", listOf(layered, layered), layers(view))
        }
    }

    @Test fun aCardOverTheLimitIsDrawnAsBeforeAndTheOthersKeepTheirs() = panel(stack(text(6), text(120), text(6))) { view ->
        val tall = column(view).getChildAt(1)
        assertTrue("${tall.height} px", LayerPool.layerBytes(tall.width, tall.height) > LayerPool.BIG_LAYER_BUDGET_BYTES)
        assertEquals(listOf(true, false, true), layers(view))
    }

    /** A glow round a card doesn't cost it its layer: what the card stands on draws it. */
    @Test fun aLiveCameraGetsNoneAndACardWithAShadowDoes() = panel(
        stack(text(20), """{"type": "picture-entity", "entity": "camera.porch", "camera_view": "live"}""", """{"type": "markdown", "content": "Hi", "card_mod": {"style": "ha-card { box-shadow: 0 0 20px red; height: 200px; }"}}"""),
    ) { view -> assertEquals(listOf(true, false, true), layers(view)) }

    /** Another view shown, the screensaver over the page and the screen off: no layer then, and the same ones after. */
    @Test fun aHiddenPanelViewHasNoLayers() {
        val other = """{"title": "Other", "path": "other", "type": "masonry", "cards": [${text(10)}, ${text(10)}]}"""
        panel(stack(text(10), text(120), text(14)), more = other) { view ->
            fun all(root: View) = ParityViews.all(root).count { it.layerType == LAYER_TYPE_HARDWARE }
            val had = layers(view)
            assertEquals(listOf(true, false, true), had)
            fun hidden(how: String, hide: () -> Unit, show: () -> Unit) {
                hide()
                assertEquals(how, 0, all(view.viewCache[0]!!))
                view.requestLayout()
                lay(view)
                assertEquals("$how, laid out meanwhile", 0, all(view.viewCache[0]!!))
                show()
                lay(view)
                assertEquals("after $how", had, layers(view))
            }
            hidden("the screensaver", { view.cover.set(true) }, { view.cover.set(false) })
            hidden("the screen off", { view.activityShown = false }, { view.activityShown = true })
            hidden("another view", { view.renderView(1, forceRebuild = false); lay(view); assertTrue("the other view has its own", all(view.viewCache[1]!!) > 0) }, { view.renderView(0, forceRebuild = false) })
            assertTrue("a masonry view keeps its own", all(view.viewCache[1]!!) > 0)
        }
    }

    @Test fun aPanelsOnlyCardGetsItsLayerUnderAThemeWithAShadow() =
        panel(text(30), theme = mapOf("ha-card-box-shadow" to "0 2px 8px rgba(0,0,0,0.3)")) { view ->
            assertEquals("the panel's card casts none", LAYER_TYPE_HARDWARE, only(view).layerType)
        }

    /** The conditions hide the first card while nobody sees the view: its room is the second's then. */
    @Test fun aCardItsConditionsHidHoldsNoLayer() {
        val hides = text(45).dropLast(1) + """, "visibility": [{"condition": "state", "entity": "light.lounge", "state": "on"}]}"""
        panel(stack(hides, text(43), text(6))) { view ->
            val bytes = column(view).let { c -> (0..1).map { LayerPool.layerBytes(c.getChildAt(it).width, c.getChildAt(it).height) } }
            assertTrue("only one of them fits: $bytes", bytes.max() <= LayerPool.BIG_LAYER_BUDGET_BYTES && bytes.sum() > LayerPool.BIG_LAYER_BUDGET_BYTES)
            assertEquals(listOf(true, false), layers(view).take(2))
            fun light(state: String) {
                view.store.putLocal(EntityState("light.lounge", state, mapOf()))
                ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
            }
            view.cover.set(true)
            light("off")
            view.cover.set(false)
            lay(view)
            assertEquals(View.GONE, column(view).getChildAt(0).visibility)
            assertEquals("the visible one has it", listOf(false, true), layers(view).take(2))
            light("on")
            lay(view)
            assertEquals("both are shown: whoever has it keeps it", 1, layers(view).take(2).count { it })
            light("off")
            lay(view)
            assertEquals("hidden in plain sight", listOf(false, true), layers(view).take(2))
        }
    }

    @Test fun chartsComeFirstAndPlainCardsTakeNone() {
        fun rank(json: String) = PanelLayers.rank(LovelaceParser.parseCard(JSONObject(json)))
        assertEquals(1, rank("""{"type": "statistics-graph"}"""))
        assertEquals(1, rank("""{"type": "custom:mini-graph-card"}"""))
        assertEquals(1, rank("""{"type": "horizontal-stack", "cards": [$tile, {"type": "history-graph"}]}"""))
        assertEquals(0, rank("""{"type": "entities"}"""))
        assertEquals(0, rank(stack(tile)))
        assertEquals(null, rank(tile))
    }

    @Test fun aHigherRankTakesOnlyWhatItNeedsFromTheLowest() = Robolectric.buildActivity(Activity::class.java).setup().use { activity ->
        val root = FrameLayout(activity.get())
        val cards = List(4) { View(activity.get()).also(root::addView) }
        val one = LayerPool.layerBytes(16, 16)
        val budget = LayerPool.CardLayerBudget(limit = 3 * one).apply { roots += root }
        fun claim(i: Int, w: Int, rank: Int) = budget.claim(cards[i], w, 16, rank).also { if (it) cards[i].setLayerType(LAYER_TYPE_HARDWARE, null) }
        assertTrue(claim(0, 16, 0))
        assertTrue(claim(1, 16, 0))
        assertTrue(claim(2, 16, 1))
        assertFalse("the same rank takes nothing", claim(3, 16, 0))
        assertTrue(claim(3, 16, 2))
        assertEquals("the last of the plain ones went", listOf(true, false, true, true), cards.map { it.layerType == LAYER_TYPE_HARDWARE })
        assertFalse("too big whoever leaves", claim(3, 64, 2))
        assertEquals("so nobody left for it", listOf(true, true), listOf(cards[0], cards[2]).map { it.layerType == LAYER_TYPE_HARDWARE })
        assertEquals(2 * one, budget.used)
    }
}
