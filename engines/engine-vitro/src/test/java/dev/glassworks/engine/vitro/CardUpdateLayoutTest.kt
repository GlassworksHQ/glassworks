/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.GlanceCardView
import dev.glassworks.engine.vitro.cards.LayoutCardView
import dev.glassworks.engine.vitro.cards.MarkdownCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.parity.ParityViews
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.CardColumn
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.GridCardLayout
import dev.glassworks.engine.vitro.ui.LayerPool
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "hdpi")
class CardUpdateLayoutTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val store = EntityStore()
    private val ctx = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), false), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
    )
    private val host = object : FrameLayout(activity) {
        var requests = 0
        override fun requestLayout() {
            requests++
            super.requestLayout()
        }
    }
    private val id = "light.desk"
    private val tile = """{"type":"tile","entity":"$id"}"""
    private val glance = """{"type":"glance","entities":["$id"],"title":"A long title that wraps in this narrow column"}"""

    @After fun resetRegistries() = HaDisplay.reset()

    private fun update(state: String, name: String = "Desk") {
        store.putLocal(EntityState(id, state, mapOf("friendly_name" to name)))
        ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
    }

    private fun mount(json: String, height: Int = -2): CardSurface {
        update("on")
        val config = LovelaceParser.parseCard(JSONObject(json))
        val card = if (config.type == "tile") TileCardView(ctx, config) else GlanceCardView(ctx, config)
        host.addView(card, 310, height)
        activity.setContentView(host)
        ShadowLooper.idleMainLooper(250, TimeUnit.MILLISECONDS)
        assertTrue(card.isLaidOut)
        host.requests = 0
        return card
    }

    private fun checkLabel(json: String, height: Int = -2) {
        val card = mount(json, height)
        val before = card.height
        val title = "A very long name that no longer fits this column"
        update("off", title)
        val label = ParityViews.all(card).filterIsInstance<TextView>().single { it.text.toString() == title }
        assertEquals(before, card.height)
        assertEquals(0, host.requests)

        // A fixed TextView can accept the change above without asking for layout. Make the next
        // change request one, and check that the card actually handles it before it reaches the host.
        val measures = card.measures
        label.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = label.requestLayout()
        })
        update("on", "Office")
        assertEquals("Office", label.text.toString())
        assertTrue("the card measured the updated label", card.measures > measures)
        assertEquals("the parent did not need a layout pass", 0, host.requests)
    }

    @Test fun ordinaryTileChangesStayInTheCard() = checkLabel(tile)
    @Test fun fixedGridSlotKeepsItsSize() = checkLabel(tile, 126)
    @Test fun glanceKeepsItsWrappedHeader() = checkLabel(glance)

    @Test fun aStretchedVerticalTileGainsAndLosesItsAreaName() {
        update("on")
        HaDisplay.applyAreas(JSONArray("""[{"area_id":"study","name":"Study"}]"""))
        fun setArea(area: String?) {
            val entry = JSONObject().put("ei", id).put("ai", area ?: JSONObject.NULL)
            HaDisplay.applyRegistry(JSONObject().put("entities", JSONArray().put(entry)))
            store.renotifyAll()
            ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
        }
        setArea(null)
        fun vertical(name: Any, hideState: Boolean = false) = TileCardView(ctx, LovelaceParser.parseCard(
            JSONObject(tile).put("vertical", true).put("name", name).put("hide_state", hideState),
        ))
        val named = vertical(JSONObject().put("type", "area"))
        val taller = vertical("Lamp", hideState = true)
        val below = vertical("Below", hideState = true)
        val grid = GridCardLayout(activity, columns = 2, gap = 12, square = false)
        grid.addView(named)
        grid.addView(taller)
        grid.addView(below)
        host.addView(grid, 480, FrameLayout.LayoutParams.WRAP_CONTENT)
        activity.setContentView(host)
        ShadowLooper.idleMainLooper(250, TimeUnit.MILLISECONDS)
        val shortRow = named.height
        val initialTop = below.top
        val own = (named.layoutParams as GridCardLayout.CellParams).own
        assertEquals(View.GONE, named.titleView.visibility)
        assertTrue("the other tile stretches the unnamed one", own.px in 1 until shortRow)
        assertEquals(shortRow, taller.height)

        setArea("study")
        assertEquals("Study", named.titleView.text.toString())
        assertEquals(View.VISIBLE, named.titleView.visibility)
        assertTrue("the row grows for both lines", named.height > shortRow)
        assertEquals(named.height, taller.height)
        assertTrue("the next row moves down", below.top > initialTop)

        setArea(null)
        assertEquals(View.GONE, named.titleView.visibility)
        assertEquals(shortRow, named.height)
        assertEquals(shortRow, taller.height)
        assertEquals(initialTop, below.top)
    }

    @Test fun aGridUsingTheNaturalWidthGetsToMeasureAgain() {
        fun reading(state: String, name: String = "Desk") {
            store.putLocal(EntityState("sensor.desk", state, mapOf("friendly_name" to name)))
            ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
        }
        reading("OK")
        val config = LovelaceParser.parseCard(JSONObject(
            """{"type":"custom:layout-card","layout_type":"custom:grid-layout","layout":{"grid-template-columns":"1fr 1fr"},
                "cards":[{"type":"tile","entity":"sensor.desk"},{"type":"tile","entity":"light.other"}]}""",
        ))
        val tiles = ArrayList<TileCardView>()
        val grid = LayoutCardView(ctx, config, { TileCardView(ctx, it).also(tiles::add) }, widthDp = 240)
        host.addView(grid, 360, FrameLayout.LayoutParams.WRAP_CONTENT)
        activity.setContentView(host)
        ShadowLooper.idleMainLooper(250, TimeUnit.MILLISECONDS)
        val card = tiles.first()
        val before = card.width
        reading("A much longer reading for a wider column")
        assertTrue("the column grows with the state", card.width > before)
        reading("OK")
        assertEquals("the column shrinks with the state", before, card.width)
        host.requests = 0
        reading("OK", "A much longer name for a wider column")
        assertTrue("the grid remeasures the column", host.requests > 0)
        assertTrue("the column grows with its name", card.width > before)
    }

    @Test fun aMissingEntityAndItsReturnReachTheParent() {
        val card = mount(tile) as TileCardView
        store.clear()
        store.markSnapshot(emptySet())
        ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
        assertTrue(card.missingWarning != null && host.requests > 0)
        host.requests = 0
        update("on")
        assertTrue(card.missingWarning == null && host.requests > 0)
    }

    @Test fun aGlanceWarningChangesTheHeightAndMovesTheFollowingCards() {
        update("on")
        val card = GlanceCardView(ctx, LovelaceParser.parseCard(JSONObject(glance)))
        val following = MarkdownCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"markdown","content":"Below"}""")))
        val column = CardColumn(activity, 0, 0)
        column.addView(card, 310, FrameLayout.LayoutParams.WRAP_CONTENT)
        column.addView(following, 310, FrameLayout.LayoutParams.WRAP_CONTENT)
        host.addView(column, 310, FrameLayout.LayoutParams.WRAP_CONTENT)
        activity.setContentView(host)
        ShadowLooper.idleMainLooper(250, TimeUnit.MILLISECONDS)
        val original = card.height
        val originalTop = following.top
        assertTrue(originalTop > 0 && following.height > 0)
        host.requests = 0
        store.clear()
        store.markSnapshot(emptySet())
        ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
        assertTrue(card.height != original && host.requests > 0)
        assertTrue("the next card moves with the warning", following.top != originalTop)
        // CardColumn rounds the accumulated fractional heights to whole pixels.
        assertEquals((card.height - original).toDouble(), (following.top - originalTop).toDouble(), 1.0)
        host.requests = 0
        update("on")
        assertTrue(host.requests > 0)
        assertEquals(original, card.height)
        assertEquals(originalTop, following.top)
    }

    @Test fun fadingBadgeReleasesTheLayerUntilTheLastFadeEndsOrTheTileDetaches() {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
        update("on")
        val view = VitroView(activity, store, 0xFF000000.toInt()).apply { useTestSession() }
        val card = TileCardView(ctx, LovelaceParser.parseCard(JSONObject(tile)))
        view.addView(card, 320, 120)
        activity.setContentView(view)
        ShadowLooper.idleMainLooper(250, TimeUnit.MILLISECONDS)
        var restores = 0
        view.layerPool.watch(card, LayerPool.CardLayerBudget(1000000)) { _, _, _ ->
            restores++
            View.LAYER_TYPE_HARDWARE
        }
        card.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        update("off")
        assertEquals(View.LAYER_TYPE_NONE, card.layerType)
        update("on")
        assertEquals(View.LAYER_TYPE_NONE, card.layerType)
        // The animator takes its start time from its first frame. Give it the frames of a whole fade.
        repeat(20) { ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS) }
        assertEquals(View.LAYER_TYPE_HARDWARE, card.layerType)
        assertEquals(2, restores)
        update("off")
        assertEquals(View.LAYER_TYPE_NONE, card.layerType)
        view.removeView(card)
        assertEquals(View.LAYER_TYPE_HARDWARE, card.layerType)
        repeat(20) { ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS) }
        assertEquals(3, restores)
    }
}
