/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.content.res.Configuration
import android.view.View
import dev.glassworks.engine.vitro.PreparedStackTest.Page
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.CssBackgroundDrawable
import dev.glassworks.engine.vitro.ui.LayerPool
import dev.glassworks.engine.vitro.ui.PanelScrollView
import dev.glassworks.engine.vitro.ui.buildView
import dev.glassworks.engine.vitro.ui.canPrepare
import dev.glassworks.engine.vitro.ui.resolveViewTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "w1024dp-h600dp-land-mdpi")
class PreparedPanelTest {
    private val button = """{"type":"button","entity":"light.test"}"""
    private val list = """{"type":"entities","entities":[${List(32) { "\"sensor.row_$it\"" }.joinToString()}]}"""
    private val pair = """{"type":"horizontal-stack","cards":[$button,$button]}"""
    private val grid = """{"type":"grid","square":false,"columns":3,"cards":[${List(18) { button }.joinToString()}]}"""
    private val stack = """{"type":"vertical-stack","cards":[$grid,$list]}"""
    private fun page(card: String, subview: Boolean = false) = Page(card, panel = true, subview = subview)

    @Test fun aPreparedPanelHasTheSameFirstFrameAndToolbar() {
        val fixed = """{"type":"button","entity":"light.test","card_mod":{"style":"ha-card { height: 70% !important; }"}}"""
        for (card in listOf(button, pair, fixed, grid, list, stack, "$button,$button")) {
            val subview = card == stack
            val warm = page(card, subview)
            warm.idle()
            warm.drain()
            assertTrue(card, 1 in warm.owner.viewCache.preparedViews)
            assertFalse(1 in warm.owner.viewCache.unfinished)
            assertTrue(warm.requests.isEmpty())
            val root = warm.owner.viewCache.getValue(1)
            assertEquals(View.GONE, root.visibility)
            assertTrue(root.height > 0)
            assertEquals(page(card, subview).open(), warm.open())
            assertSame(root, warm.owner.viewCache[1])
        }
    }

    @Test fun changingDensityAtTheSamePixelSizeReplacesAFinishedPanel() {
        val page = page(list)
        page.idle()
        page.drain()
        val owner = page.owner
        assertTrue(1 in owner.viewCache.preparedViews)
        assertFalse(1 in owner.viewCache.unfinished)
        val next = Configuration(owner.resources.configuration).apply { densityDpi += 40 }
        owner.dispatchConfigurationChanged(next)
        assertFalse(1 in owner.viewCache)
        assertEquals(0, page.store.listenerCount("sensor.row_31"))
        page.idle()
        page.drain()
        val rebuilt = owner.viewCache.getValue(1)
        owner.dispatchConfigurationChanged(next)
        assertSame(rebuilt, owner.viewCache[1])
        assertEquals(1, page.store.listenerCount("sensor.row_31"))
    }

    @Test fun aTapDuringAStackFinishesItBeforeTheFirstDraw() {
        val visible = """{"type":"vertical-stack","cards":[$grid,$list],"visibility":[{"condition":"state","entity":"light.test","state":"on"}]}"""
        val cold = page(visible)
        val warm = page(visible)
        warm.idle()
        while (warm.store.listenerCount("sensor.row_3") == 0 && warm.frames.isNotEmpty()) warm.frames.removeFirst().run()
        assertEquals(1, warm.store.listenerCount("sensor.row_3"))
        assertEquals(0, warm.store.listenerCount("sensor.row_31"))
        val root = warm.owner.viewCache.getValue(1) as PanelScrollView
        assertEquals(0, root.childCount)
        warm.owner.idlePreparer.onUserActivity()
        assertTrue(warm.frames.isEmpty())
        for (p in listOf(cold, warm)) {
            p.flip(true)
            p.store.putLocal(EntityState("sensor.row_1", "57", mapOf("friendly_name" to "Updated")))
        }
        assertEquals(cold.open(), warm.open())
        assertSame(root, warm.owner.viewCache[1])
        assertTrue(root.canScrollVertically(1))
        assertEquals(1, warm.store.listenerCount("sensor.row_3"))
        assertEquals(1, warm.store.listenerCount("sensor.row_31"))
    }

    @Test fun anEarlyTapPutsTheScrollingBackgroundOnTheFinishedCard() {
        val theme = ThemeCatalog.parse(JSONObject("""{"default_theme":"G","default_dark_theme":"G",
            "themes":{"G":{"lovelace-background":"linear-gradient(180deg, #ff0000, #0000ff)"}}}"""))
        for (placed in listOf(false, true)) {
            val p = page("$grid,$button")
            p.owner.setThemes(theme)
            p.idle()
            while (1 !in p.owner.viewCache && p.frames.isNotEmpty()) p.frames.removeFirst().run()
            val scroll = p.owner.viewCache.getValue(1) as PanelScrollView
            if (placed) while (scroll.childCount == 0) p.frames.removeFirst().run()
            assertTrue(1 in p.owner.viewCache.unfinished)
            p.open()
            assertSame(scroll, p.owner.currentScroll())
            assertTrue("already placed = $placed", scroll.getChildAt(0).background is CssBackgroundDrawable)
        }
    }

    @Test fun aWaitingPanelHoldsNoLayersAndRestoresScroll() {
        val p = page(list)
        p.owner.layerPool.cardLayers = LayerPool.CardLayers.ALL
        p.open()
        p.owner.currentScroll()!!.scrollTo(0, 180)
        p.owner.navigateToView("home")
        p.owner.keptViews.drop(1)
        p.idle()
        p.drain()
        val root = p.owner.viewCache.getValue(1) as PanelScrollView
        val card = root.getChildAt(0)
        val budget = checkNotNull(p.owner.layerPool.budgetOf(card))
        assertTrue(root in budget.roots)
        assertEquals(0L, budget.used)
        assertEquals(View.LAYER_TYPE_NONE, card.layerType)
        p.open()
        assertSame(root, p.owner.currentScroll())
        assertEquals(180, root.scrollY)
        assertTrue(budget.used > 0)
        p.owner.navigateToView("home")
        assertEquals(0L, budget.used)
    }

    @Test fun anImmediateTapBuildsOnceAndUnsafePanelsStayCold() {
        val p = page(stack)
        val made = mutableListOf<String>()
        p.owner.testCards = { card, _ -> made += card.type; null }
        p.open()
        assertEquals(listOf("vertical-stack", "grid") + List(18) { "button" } + "entities", made)
        assertTrue(p.frames.isEmpty())
        for (late in listOf(
            """{"type":"iframe","url":"/"}""",
            """{"type":"picture-entity","entity":"camera.door"}""",
            """{"type":"history-graph","entities":["sensor.row_2"]}""",
            """{"type":"custom:unknown"}""",
        )) {
            val cold = page("$late,$button")
            cold.idle()
            cold.drain()
            assertTrue(cold.requests.isEmpty())
            assertFalse(1 in cold.owner.viewCache)
        }
    }

    /** The old builder made the whole panel in buildView. Measure that phase as well as the slices. */
    @Test fun aPanelYieldsUntilItsOnlyLayout() {
        val counts = mutableListOf<Int>()
        for ((name, card) in listOf("stack" to stack, "list" to list, "grid" to grid)) {
            val p = page(card)
            val owner = p.owner
            owner.scheduler.sliceClock = { System.nanoTime() / 1_000_000L }
            val theme = owner.resolveViewTheme(p.target)
            val native = owner.canPrepare(p.target)
            repeat(7) { round ->
                val steps = mutableListOf<Long>()
                val layouts = mutableListOf<Long>()
                owner.idlePreparer.onTiming = { phase, _, ns ->
                    if (phase == "slice") steps += ns
                    if (phase == "preLayout") layouts += ns
                }
                val start = System.nanoTime()
                owner.buildView(1, p.target, theme, sliceAll = true, nativeOnly = native)
                steps += System.nanoTime() - start
                val work = owner.viewCache.unfinished[1]
                if (work == null) owner.idlePreparer.onPreparedFinished(1)
                else owner.scheduler.startOffscreenSliced(1, p.target, work)
                p.drain()
                assertEquals(1, layouts.size)
                counts += steps.size
                println("MEASURE $name $round ${steps.size} ${steps.maxOrNull()} ${layouts.single()}")
            }
        }
        assertTrue(counts.all { it > 2 })
    }
}
