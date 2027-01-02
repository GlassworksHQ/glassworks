/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.EntityRowView
import dev.glassworks.engine.vitro.cards.IframeCardView
import dev.glassworks.engine.vitro.cards.MarkdownCardView
import dev.glassworks.engine.vitro.cards.MoreInfoSheet
import dev.glassworks.engine.vitro.cards.PictureCardView
import dev.glassworks.engine.vitro.cards.TileCardView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroMetrics
import dev.glassworks.engine.vitro.ui.LayerPool
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.ViewCache
import dev.glassworks.engine.vitro.ui.buildBadge
import dev.glassworks.engine.vitro.ui.cacheCardAsLayer
import dev.glassworks.engine.vitro.ui.cardMoves
import dev.glassworks.engine.vitro.ui.LayerPool.Companion.cardLayerBudgetBytes
import dev.glassworks.engine.vitro.ui.wrapVisibility
import dev.glassworks.engine.vitro.ui.playsLiveVideo
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/**
 * The performance levers of the #799 review (G-performance.md L3, L8, L10, L11, L12), each counted rather than timed:
 * renders, text sets, builds and layers. Timing is the Clarity run's job, on a panel.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VitroPerfLeversTest {
    @get:Rule val graphWork = GraphWorkDrainRule()
    /** VitroView's collaborators are changed on the main thread only ([MainThreadChecks]). */
    @get:Rule val mainThread = MainThreadChecks()

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun ctx(store: EntityStore, version: String? = null) = VitroCardContext(
        context = activity, haBase = FakeHaServer.BASE, store = store,
        theme = ThemeResolver.resolve(ThemeCatalog(), true), resources = emptyList(),
        accessToken = { FakeHaServer.TOKEN }, callService = { _, _, _, _ -> }, navigate = {}, openMoreInfo = {},
        fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        haConfig = { JSONObject().put("version", version) },
    )

    private fun vitroView(
        store: EntityStore,
        dashboard: String,
        holdMs: Long = 0,
        builds: MutableList<Boolean>? = null,
        metrics: MutableList<VitroMetrics>? = null,
    ): VitroView {
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        vv.holdFirstBuildForStatesMs = holdMs
        vv.onMetrics = { m ->
            builds?.add(m.cacheHit)
            metrics?.add(m)
        }
        vv.useTestSession(
            accessToken = { FakeHaServer.TOKEN },
        )
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject(dashboard)), null)
        return vv
    }

    private fun idle() = ShadowLooper.idleMainLooper()
    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun put(store: EntityStore, id: String, state: String, vararg attrs: Pair<String, Any?>) =
        store.putLocal(EntityState(id, state, mapOf("friendly_name" to "Kitchen", *attrs)))

    /**
     * Counts every text set on [v]'s TextViews (a TextWatcher hears each setText, the same words included) and on its
     * entities rows that draw their own ([EntityRowView.textSets]), from now.
     */
    private fun countTextSets(v: View): IntArray {
        val n = IntArray(1)
        val rows = all(v).filterIsInstance<EntityRowView>()
        val before = rows.sumOf { it.textSets }
        textSetRows[n] = { rows.sumOf { it.textSets } - before }
        all(v).filterIsInstance<TextView>().forEach { tv ->
            tv.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { n[0]++ }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        return n
    }

    private fun texts(v: View) = all(v).flatMap(::drawnWords)

    private val textSetRows = java.util.IdentityHashMap<IntArray, () -> Int>()

    /** The text sets [countTextSets] has counted so far. */
    private val IntArray.sets: Int get() = this[0] + (textSetRows[this]?.invoke() ?: 0)

    // ---- L10: one render per card per pass, and setText only for a new text

    @Test
    fun aBurstOfChangesRendersTheCardOnceWithTheLastState() {
        val store = EntityStore()
        put(store, "sensor.kitchen", "20.0")
        val card = EntitiesCardView(ctx(store), LovelaceParser.parseCard(JSONObject("""{"type": "entities", "entities": ["sensor.kitchen"]}""")))
        val sets = countTextSets(card)
        // Five changes before the main thread runs (a snapshot, a busy second): one render, from the newest state.
        for (v in listOf("20.1", "20.2", "20.3", "20.4", "20.5")) put(store, "sensor.kitchen", v)
        idle()
        assertTrue(texts(card).toString(), "20.5" in texts(card))
        assertEquals("one text set for five changes", 1, sets.sets)
    }

    // The two values, and the secondary line: with no last_changed to show it shows the state, as HA's state-display does
    // (#926), so it changes with it. Since 2027.1 a missing time leaves the line empty (`resolveEntityContentParts`).
    @Test
    fun aChangeThatLeavesTheRowsWordsSetsNoText() {
        for ((version, sets) in listOf("2026.12.0" to 3, "2027.1.0" to 2)) onlyChangedWordsAreSet(version, sets)
    }

    private fun onlyChangedWordsAreSet(version: String, changed: Int) {
        val store = EntityStore()
        put(store, "sensor.kitchen", "20.0")
        put(store, "switch.fan", "off")
        val card = EntitiesCardView(ctx(store, version), LovelaceParser.parseCard(JSONObject(
            """{"type": "entities", "entities": ["sensor.kitchen", {"entity": "sensor.kitchen", "secondary_info": "last-changed"}, "switch.fan"]}""",
        )))
        val sets = countTextSets(card)
        // An attribute no row shows: the names, values and secondary lines are the same words.
        put(store, "sensor.kitchen", "20.0", "icon_color" to "red")
        put(store, "switch.fan", "off", "icon_color" to "red")
        idle()
        assertEquals("no text set when the words are the same", 0, sets.sets)
        put(store, "sensor.kitchen", "21.0")
        idle()
        assertTrue("21.0" in texts(card))
        assertEquals("$version: only the words that changed", changed, sets.sets)
    }

    // ---- L8: a hidden cached view stops rendering, and is current the moment it shows

    @Test
    fun aHiddenCachedViewRendersNothingAndShowsTheCurrentStateAtOnce() {
        val store = EntityStore()
        put(store, "sensor.kitchen", "20.0")
        val vv = vitroView(store, """{"views": [
            {"title": "One", "path": "one", "cards": [{"type": "entities", "entities": ["sensor.kitchen"]}]},
            {"title": "Two", "path": "two", "cards": [{"type": "entities", "entities": ["sensor.kitchen"]}]}]}""")
        activity.setContentView(vv)
        idle()
        val first = all(vv).filterIsInstance<EntitiesCardView>().single()
        vv.navigateToView("two")
        idle()
        val second = all(vv).filterIsInstance<EntitiesCardView>().single { it !== first }
        assertFalse(first.isShown)
        val hiddenSets = countTextSets(first)
        val hiddenRenders = first.rendersRun
        val shownRenders = second.rendersRun
        for (v in listOf("20.1", "20.2", "20.3")) {
            put(store, "sensor.kitchen", v)
            idle()
        }
        assertEquals("the hidden view renders nothing", 0, hiddenSets[0])
        assertEquals(hiddenRenders, first.rendersRun)
        assertEquals("the view on screen renders each change", shownRenders + 3, second.rendersRun)
        assertTrue("20.3" in texts(second))
        assertFalse("20.3" in texts(first))
        // Shown again: the current state before anything else runs (no idle), with one render.
        vv.navigateToView("one")
        assertTrue(first.isShown)
        assertTrue(texts(first).toString(), "20.3" in texts(first))
        assertEquals(hiddenRenders + 1, first.rendersRun)
        // And it follows live changes again; the view now hidden stops.
        val secondRenders = second.rendersRun
        put(store, "sensor.kitchen", "20.4")
        idle()
        assertTrue("20.4" in texts(first))
        assertEquals(secondRenders, second.rendersRun)
    }

    /**
     * L3 fix B: the whole dashboard's entities are subscribed, so changes to another view's entities arrive too. On a
     * hidden cached view they cost the parse alone: no card anywhere renders.
     */
    @Test
    fun aChangeToAnEntityOfAHiddenViewRendersNothing() {
        val store = EntityStore()
        put(store, "sensor.kitchen", "20.0")
        put(store, "sensor.hall", "15.0")
        val vv = vitroView(store, """{"views": [
            {"title": "One", "path": "one", "cards": [{"type": "entities", "entities": ["sensor.kitchen"]}]},
            {"title": "Two", "path": "two", "cards": [{"type": "entities", "entities": ["sensor.hall"]}]}]}""")
        activity.setContentView(vv)
        idle()
        val hidden = all(vv).filterIsInstance<EntitiesCardView>().single()
        vv.navigateToView("two")
        idle()
        val shown = all(vv).filterIsInstance<EntitiesCardView>().single { it !== hidden }
        val hiddenRenders = hidden.rendersRun
        val shownRenders = shown.rendersRun
        val sets = countTextSets(vv)
        for (v in listOf("20.1", "20.2", "20.3")) {
            put(store, "sensor.kitchen", v)
            idle()
        }
        assertEquals("the hidden view renders nothing", hiddenRenders, hidden.rendersRun)
        assertEquals("the view on screen doesn't name it", shownRenders, shown.rendersRun)
        assertEquals("no text set anywhere", 0, sets.sets)
        // Shown again, it has the newest state at once.
        vv.navigateToView("one")
        assertTrue(texts(hidden).toString(), "20.3" in texts(hidden))
    }

    @Test
    fun aHiddenViewsCardThatLeftTheWindowCatchesUpOnAttachAsBefore() {
        val store = EntityStore()
        put(store, "sensor.kitchen", "20.0")
        val card = EntitiesCardView(ctx(store), LovelaceParser.parseCard(JSONObject("""{"type": "entities", "entities": ["sensor.kitchen"]}""")))
        val host = FrameLayout(activity)
        host.addView(card)
        activity.setContentView(host)
        idle()
        // Hidden, then taken out of the window and put back while hidden: the attach catches up, the show adds nothing stale.
        card.setViewHidden(true)
        put(store, "sensor.kitchen", "20.1")
        idle()
        host.removeView(card)
        put(store, "sensor.kitchen", "20.2")
        host.addView(card)
        assertTrue("20.2" in texts(card))
        val renders = card.rendersRun
        card.setViewHidden(false)
        assertEquals("nothing left to catch up", renders, card.rendersRun)
    }

    // ---- L3: the first build waits until every entity of the view is known

    @Test
    fun aFirstBuildWaitsForItsOwnStatesNotOnlyTheSharedOnes() {
        val store = EntityStore()
        // The head every view shares is in the store; the view's own entity isn't yet.
        put(store, "sensor.head", "1")
        val builds = ArrayList<Boolean>()
        val vv = vitroView(store, """{"views": [{"title": "Heavy", "cards": [
            {"type": "entities", "entities": ["sensor.head", "sensor.own"]}]}]}""", holdMs = 1_000, builds = builds)
        activity.setContentView(vv)
        idle()
        assertTrue("not built with one of its two states", builds.isEmpty())
        put(store, "sensor.own", "2")
        idle()
        assertEquals("built once its states are in", listOf(false), builds)
        assertTrue(texts(vv).toString(), "2" in texts(vv))
    }

    @Test
    fun anEntityHaSaysDoesntExistEndsTheWaitBeforeItsTimeout() {
        val store = EntityStore()
        put(store, "sensor.head", "1")
        store.resetSnapshot()
        val builds = ArrayList<Boolean>()
        val vv = vitroView(store, """{"views": [{"title": "Heavy", "cards": [
            {"type": "entities", "entities": ["sensor.head", "sensor.gone"]}]}]}""", holdMs = 1_000, builds = builds)
        activity.setContentView(vv)
        idle()
        assertTrue(builds.isEmpty())
        // HA's first event for the view's subscription: sensor.gone isn't in it.
        assertTrue(store.markSnapshot(setOf("sensor.head", "sensor.gone")))
        idle()
        assertEquals("built at HA's answer, not after the wait", listOf(false), builds)
    }

    @Test
    fun aViewWithNoKnownStatesStillBuildsAfterTheWait() {
        val store = EntityStore()
        val builds = ArrayList<Boolean>()
        val vv = vitroView(store, """{"views": [{"title": "Heavy", "cards": [
            {"type": "entities", "entities": ["sensor.own"]}]}]}""", holdMs = 1_000, builds = builds)
        activity.setContentView(vv)
        idle()
        assertTrue(builds.isEmpty())
        ShadowLooper.idleMainLooper(1_100, TimeUnit.MILLISECONDS)
        assertEquals(listOf(false), builds)
    }

    // ---- L11: More Info's entrance runs on a hardware layer

    @Test
    fun theSheetsEntranceRunsOnAHardwareLayerThatGoesAfter() {
        val store = EntityStore()
        put(store, "sensor.kitchen", "20.0")
        val sheet = MoreInfoSheet(ctx(store)) {}
        activity.setContentView(sheet)
        sheet.show("sensor.kitchen")
        sheet.measure(View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        sheet.layout(0, 0, 1440, 720)
        sheet.viewTreeObserver.dispatchOnPreDraw()
        assertEquals("on a layer while it runs", View.LAYER_TYPE_HARDWARE, sheet.surface.layerType)
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        assertEquals("the layer goes when it ends", View.LAYER_TYPE_NONE, sheet.surface.layerType)
    }

    // ---- L12: masonry and sidebar views get the big-card layer rule; a live camera never gets a layer

    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun masonryAndSidebarCardsFollowTheBigCardRuleAndCamerasStayOff() {
        val store = EntityStore()
        put(store, "light.lounge", "on")
        put(store, "camera.porch", "streaming", "supported_features" to 2)
        val cards = """{"type": "tile", "entity": "light.lounge"},
            {"type": "markdown", "content": "# Big\n\nA\n\nB\n\nC\n\nD\n\nE\n\nF\n\nG\n\nH\n\nI"},
            {"type": "picture-entity", "entity": "camera.porch", "camera_view": "live", "aspect_ratio": "4:3"},
            {"type": "vertical-stack", "cards": [{"type": "picture-entity", "entity": "camera.porch", "camera_view": "live", "aspect_ratio": "4:3"}]}"""
        for (type in listOf("masonry", "sidebar")) {
            val vv = vitroView(store, """{"views": []}""")
            vv.layerPool.cardLayers = LayerPool.CardLayers.BIG
            vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"title": "Home", "type": "$type", "cards": [$cards]}]}""")), null)
            vv.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            vv.layout(0, 0, 1280, 800)
            val tile = all(vv).filterIsInstance<TileCardView>().single()
            val markdown = all(vv).filterIsInstance<MarkdownCardView>().single()
            // Each card as its column holds it (a stack's camera inside the stack's view).
            fun inColumn(v: View) = generateSequence(v) { it.parent as? View }.first { it.parent?.javaClass?.simpleName == "CardColumn" }
            val (camera, stacked) = all(vv).filterIsInstance<PictureCardView>().partition { inColumn(it) === it }
            assertEquals(1, camera.size)
            assertEquals(1, stacked.size)
            assertFalse("$type: the tile is small", LayerPool.isBigCard(tile.width, tile.height, 1280, 800))
            assertEquals("$type: a small card uses leftover BIG budget", View.LAYER_TYPE_HARDWARE, inColumn(tile).layerType)
            assertEquals("$type: a big card has its layer", View.LAYER_TYPE_HARDWARE, inColumn(markdown).layerType)
            assertTrue("$type: the camera is big", LayerPool.isBigCard(camera[0].width, camera[0].height, 1280, 800))
            assertEquals("$type: a live camera has none", View.LAYER_TYPE_NONE, camera[0].layerType)
            val stack = inColumn(stacked[0])
            assertTrue("$type: the stack is big", LayerPool.isBigCard(stack.width, stack.height, 1280, 800))
            assertEquals("$type: nor a stack around one", View.LAYER_TYPE_NONE, stack.layerType)
        }
    }

    // A view's card layers stay within its budget: on the S1, heavy's masonry made 39 entities cards big, and their 36 MB
    // of layers filled HWUI's GPU cache, so Skia purged its path masks and issued every scrolling frame three times slower.
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun aViewsCardLayersStayWithinItsBudgetFirstLaidOutFirst() {
        val store = EntityStore()
        val big = """{"type": "markdown", "content": "# Big\n\nA\n\nB\n\nC\n\nD\n\nE\n\nF\n\nG\n\nH\n\nI"}"""
        for (mode in LayerPool.CardLayers.values()) for (type in listOf("masonry", "sections")) {
            val vv = vitroView(store, """{"views": []}""")
            vv.layerPool.cardLayers = mode
            val cards = List(80) { big }.joinToString()
            val body = if (type == "sections") """"sections": [{"type": "grid", "cards": [$cards]}]""" else """"cards": [$cards]"""
            vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"title": "Home", "type": "$type", $body}]}""")), null)
            vv.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            vv.layout(0, 0, 1280, 800)
            // Each card as its column or grid holds it: the view that gets the layer.
            val held = all(vv).filterIsInstance<MarkdownCardView>().map { md ->
                generateSequence(md as View) { it.parent as? View }.first { it.parent?.javaClass?.simpleName in setOf("CardColumn", "HaGridLayout") }
            }
            assertEquals("$mode $type", 80, held.size)
            assertTrue("$mode $type: every card is big", held.all { LayerPool.isBigCard(it.width, it.height, 1280, 800) })
            val layered = held.filter { it.layerType == View.LAYER_TYPE_HARDWARE }
            val limit = if (mode == LayerPool.CardLayers.BIG) LayerPool.BIG_LAYER_BUDGET_BYTES else 1280L * 800 * LayerPool.HWUI_CACHE_BYTES_PER_PIXEL / 2
            val used = layered.sumOf { LayerPool.layerBytes(it.width, it.height) }
            assertTrue("$mode $type: some cards have their layer", layered.size >= 4)
            assertTrue("$mode $type: not all of them (${held.sumOf { LayerPool.layerBytes(it.width, it.height) }} bytes wanted)", layered.size < held.size)
            assertTrue("$mode $type: $used bytes of layers within $limit", used <= limit)
            assertTrue("$mode $type: the next card wouldn't have fit", used + LayerPool.layerBytes(held[0].width, held[0].height) > limit)
        }
    }

    // The big-card tier's budget stays under half of HWUI's GPU cache, as the every-card tier's does: at 36 MB of layers
    // (#960) the S1's cache filled and Skia purged its path masks. 16 MB on the S1 and the Shelly XL, less on a small screen.
    @Test
    fun theBigCardBudgetIs16MbButNeverOverHalfTheGpuCache() {
        val big = LayerPool.CardLayers.BIG
        for ((w, h) in listOf(1440L to 720L, 1280L to 800L, 1024L to 600L, 800L to 480L)) {
            val half = w * h * LayerPool.HWUI_CACHE_BYTES_PER_PIXEL / 2
            val budget = cardLayerBudgetBytes(big, w * h)
            assertTrue("$w x $h: $budget within half the cache ($half)", budget <= half)
            assertTrue("$w x $h: no more than 16 MB", budget <= 16L * 1024 * 1024)
            assertTrue("$w x $h: never more than the every-card tier", budget <= cardLayerBudgetBytes(LayerPool.CardLayers.ALL, w * h))
        }
        assertEquals("the S1", 16L * 1024 * 1024, cardLayerBudgetBytes(big, 1440L * 720))
        assertEquals("the Shelly XL", 16L * 1024 * 1024, cardLayerBudgetBytes(big, 1280L * 800))
        assertEquals("800 x 480", 800L * 480 * LayerPool.HWUI_CACHE_BYTES_PER_PIXEL / 2, cardLayerBudgetBytes(big, 800L * 480))
    }

    @Test
    fun aLayerCountsAtTheSizeSkiaAllocatesIt() {
        assertEquals(512L * 512 * 4, LayerPool.layerBytes(348, 314))
        assertEquals(16L * 64 * 4, LayerPool.layerBytes(3, 64))
        assertEquals(listOf(16, 256, 256, 512, 1024, 1536, 1536, 2048), listOf(1, 129, 256, 257, 1000, 1025, 1536, 1537).map(LayerPool::approxSide))
    }

    @Test
    fun aCardThatLeavesTheViewOrLosesItsLayerGivesItsShareBack() {
        val root = android.widget.FrameLayout(activity)
        val cards = List(3) { View(activity).also(root::addView) }
        // Sides of 16 and 32 px, which Skia allocates as they are.
        val budget = LayerPool.CardLayerBudget(limit = LayerPool.layerBytes(32, 32))
        budget.roots += root
        fun claim(i: Int, w: Int, h: Int) = budget.claim(cards[i], w, h).also { if (it) cards[i].setLayerType(View.LAYER_TYPE_HARDWARE, null) }
        assertTrue(claim(0, 32, 16))
        assertTrue(claim(1, 32, 16))
        assertFalse("full", claim(2, 16, 16))
        assertTrue("a card's new size replaces its old share", claim(1, 16, 16))
        assertTrue(claim(2, 16, 16))
        assertEquals(LayerPool.layerBytes(32, 32), budget.used)

        root.removeView(cards[0])
        assertTrue("a card that left the view freed its share", claim(2, 32, 16))
        cards[1].setLayerType(View.LAYER_TYPE_NONE, null)   // an island lifted it (liftLayersAbove)
        assertEquals("a lifted card holds nothing", LayerPool.layerBytes(32, 16), budget.run { claim(cards[2], 32, 16); used })
        budget.release(cards[2])
        assertEquals(0L, budget.used)
    }

    // An island is a browser's SurfaceView: under a layer its picture never shows (every masonry island was blank on the
    // S1 at 2bdca2e31, its page drawing and sizing the card behind the layer's pixels).
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun aCardHoldingAnIslandNeverGetsALayer() {
        val store = EntityStore()
        val cards = """{"type": "iframe", "url": "https://example.com/", "aspect_ratio": "60%"},
            {"type": "vertical-stack", "cards": [{"type": "iframe", "url": "https://example.com/", "aspect_ratio": "60%"}]},
            {"type": "markdown", "content": "# Big\n\nA\n\nB\n\nC\n\nD\n\nE\n\nF\n\nG\n\nH\n\nI"}"""
        for (mode in LayerPool.CardLayers.values()) for (type in listOf("masonry", "sidebar", "sections")) {
            val vv = vitroView(store, """{"views": []}""")
            vv.layerPool.cardLayers = mode
            val body = if (type == "sections") """"sections": [{"type": "grid", "cards": [$cards]}]""" else """"cards": [$cards]"""
            vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"title": "Home", "type": "$type", $body}]}""")), null)
            vv.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            vv.layout(0, 0, 1280, 800)
            val islands = all(vv).filterIsInstance<IframeCardView>()
            assertEquals("$mode $type", 2, islands.size)
            for (island in islands) {
                // The card as its column or grid holds it (the stack's iframe inside the stack's view).
                val held = generateSequence(island as View) { it.parent as? View }.takeWhile { it !== vv }.toList()
                assertTrue("$mode $type: the iframe is big", LayerPool.isBigCard(island.width, island.height, 1280, 800))
                held.forEach { assertEquals("$mode $type: no layer on ${it.javaClass.simpleName} around an island", View.LAYER_TYPE_NONE, it.layerType) }
            }
            val markdown = generateSequence(all(vv).filterIsInstance<MarkdownCardView>().single() as View) { it.parent as? View }
                .takeWhile { it !== vv }.toList()
            assertTrue("$mode $type: the big card next to them keeps its layer", markdown.any { it.layerType == View.LAYER_TYPE_HARDWARE })
        }
    }

    // An island a card makes later (an auto-entities match, a conditional's child) inside a card whose size can't change
    // (sections, fixed grid_options.rows): the card's layer came first and no resize takes it off (Greptile on #947).
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun anIslandAddedLaterLiftsTheLayerOfACardOfFixedSize() {
        val store = EntityStore()
        val vv = vitroView(store, """{"views": []}""")
        vv.layerPool.cardLayers = LayerPool.CardLayers.ALL
        activity.setContentView(vv)
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"title": "Home", "type": "sections",
            "sections": [{"type": "grid", "cards": [{"type": "vertical-stack", "grid_options": {"rows": 4},
                "cards": [{"type": "markdown", "content": "Nothing matches yet"}]}]}]}]}""")), null)
        fun lay() {
            vv.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            vv.layout(0, 0, 1280, 800)
            idle()
        }
        lay()
        val markdown = all(vv).filterIsInstance<MarkdownCardView>().single()
        val above = generateSequence(markdown.parent as View) { it.parent as? View }.takeWhile { it !== vv }.toList()
        assertTrue("the stack starts on a layer", above.any { it.layerType == View.LAYER_TYPE_HARDWARE })
        val sizes = above.map { it.width to it.height }

        // A match lands: the stack gains an iframe beside its markdown.
        val island = IframeCardView(ctx(store), LovelaceParser.parseDashboard(JSONObject(
            """{"views": [{"cards": [{"type": "iframe", "url": "https://example.com/", "aspect_ratio": "60%"}]}]}""",
        )).views.single().cards.single())
        (markdown.parent as ViewGroup).addView(island)
        lay()

        assertEquals("the stack kept its size (no resize to hear)", sizes, above.map { it.width to it.height })
        val held = generateSequence(island as View) { it.parent as? View }.takeWhile { it !== vv }.toList()
        held.forEach { assertEquals("no layer on ${it.javaClass.simpleName} over the island", View.LAYER_TYPE_NONE, it.layerType) }
    }

    // Mushroom's icon_animation (#5510): the card, and the stack that holds it, are off their layers while the icon moves, and on
    // them again once it stands still, waits with its card or animations are turned off. The card beside it keeps its own.
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun aMushroomCardIsOffItsLayerOnlyWhileItsIconMoves() {
        android.provider.Settings.Global.putFloat(activity.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        val store = EntityStore()
        // A frame the window waits for holds what's posted back until it's drawn.
        fun pass() = ShadowLooper.idleMainLooper(50, java.util.concurrent.TimeUnit.MILLISECONDS)
        fun put(id: String, state: String, percentage: Int = 50) {
            store.putLocal(EntityState(id, state, mapOf("percentage" to percentage, "supported_features" to 8213)))
            pass()
        }
        put("fan.attic", "off")
        put("vacuum.dusty", "docked")
        put("light.lamp", "on")
        val vv = vitroView(store, """{"views": []}""")
        vv.layerPool.cardLayers = LayerPool.CardLayers.ALL
        activity.setContentView(vv)
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"title": "Home", "cards": [
            {"type": "vertical-stack", "cards": [{"type": "custom:mushroom-fan-card", "entity": "fan.attic", "icon_animation": true}]},
            {"type": "custom:mushroom-vacuum-card", "entity": "vacuum.dusty", "icon_animation": true, "commands": ["start_pause"]},
            {"type": "tile", "entity": "light.lamp"}]}]}""")), null)
        idle()
        showWindow(vv)
        vv.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 1280, 800)
        idle()
        // Frames come with the time a test lets pass: Robolectric plays an animation that ends to its end at once.
        framesWithTime()
        val (fan, tile) = all(vv).filterIsInstance<TileCardView>().let { c -> c.single { it.config.entity == "fan.attic" } to c.single { it.config.entity == "light.lamp" } }
        val vacuum = all(vv).filterIsInstance<dev.glassworks.engine.vitro.cards.MushroomVacuumCardView>().single()
        fun layered(card: View) = generateSequence(card) { it.parent as? View }.takeWhile { it !== vv }.any { it.layerType == View.LAYER_TYPE_HARDWARE }
        fun check(what: String, fanLayer: Boolean, vacuumLayer: Boolean) {
            assertEquals("$what: the fan's layer", fanLayer, layered(fan))
            assertEquals("$what: the vacuum's layer", vacuumLayer, layered(vacuum))
            assertTrue("$what: the tile keeps its layer", layered(tile))
        }
        check("still", fanLayer = true, vacuumLayer = true)
        put("fan.attic", "on")
        check("the fan spins", fanLayer = false, vacuumLayer = true)
        put("vacuum.dusty", "cleaning")
        check("both move", fanLayer = false, vacuumLayer = false)
        put("vacuum.dusty", "returning")
        check("another motion", fanLayer = false, vacuumLayer = false)
        fan.setCulled(true)
        vacuum.setCulled(true)
        check("scrolled away", fanLayer = true, vacuumLayer = true)
        // A new speed while it waits marks nothing.
        put("fan.attic", "on", percentage = 100)
        check("still away", fanLayer = true, vacuumLayer = true)
        fan.setCulled(false)
        vacuum.setCulled(false)
        check("back", fanLayer = false, vacuumLayer = false)
        // Turned off between two speeds: the spin that ends for the new speed takes its mark with it.
        android.provider.Settings.Global.putFloat(activity.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        put("fan.attic", "on", percentage = 25)
        vacuum.setCulled(true)
        vacuum.setCulled(false)
        check("animations off", fanLayer = true, vacuumLayer = true)
        android.provider.Settings.Global.putFloat(activity.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        put("fan.attic", "off")
        put("vacuum.dusty", "docked")
        check("still again", fanLayer = true, vacuumLayer = true)
    }

    // Android ends every animator, one that repeats for good too, as its animations are turned off, and tells the app the
    // new scale a moment after the setting. Nothing else happens to the card: no state, no scrolling.
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun aMovingMushroomIconFollowsAndroidsAnimationsAndItsStackEveryIconInIt() {
        val global = android.provider.Settings.Global.ANIMATOR_DURATION_SCALE
        fun pass(ms: Long = 50) = ShadowLooper.idleMainLooper(ms, java.util.concurrent.TimeUnit.MILLISECONDS)
        fun animators(scale: Float) = org.robolectric.util.ReflectionHelpers.callStaticMethod<Any?>(
            android.animation.ValueAnimator::class.java, "setDurationScale", org.robolectric.util.ReflectionHelpers.ClassParameter.from(Float::class.javaPrimitiveType, scale),
        )
        fun setting(scale: Float) = android.provider.Settings.Global.putFloat(activity.contentResolver, global, scale)
        fun told() = activity.contentResolver.notifyChange(android.provider.Settings.Global.getUriFor(global), null)
        setting(1f)
        val store = EntityStore()
        fun put(id: String, state: String) {
            store.putLocal(EntityState(id, state, mapOf("percentage" to 50, "supported_features" to 8213)))
            pass()
        }
        put("fan.attic", "off")
        put("vacuum.dusty", "docked")
        put("alarm_control_panel.shed", "disarmed")
        put("alarm_control_panel.porch", "disarmed")
        val vv = vitroView(store, """{"views": []}""")
        vv.layerPool.cardLayers = LayerPool.CardLayers.ALL
        activity.setContentView(vv)
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"title": "Home", "cards": [{"type": "vertical-stack", "cards": [
            {"type": "custom:mushroom-fan-card", "entity": "fan.attic", "icon_animation": true, "show_percentage_control": true},
            {"type": "custom:mushroom-vacuum-card", "entity": "vacuum.dusty", "icon_animation": true},
            {"type": "custom:mushroom-alarm-control-panel-card", "entity": "alarm_control_panel.shed"}]},
            {"type": "custom:mushroom-chips-card", "chips": [{"type": "alarm-control-panel", "entity": "alarm_control_panel.porch"}]}]}]}""")), null)
        idle()
        showWindow(vv)
        idle()
        framesWithTime()
        val fan = all(vv).filterIsInstance<dev.glassworks.engine.vitro.cards.MushroomFanCardView>().single()
        val vacuum = all(vv).filterIsInstance<dev.glassworks.engine.vitro.cards.MushroomVacuumCardView>().single()
        val alarm = all(vv).filterIsInstance<dev.glassworks.engine.vitro.cards.MushroomAlarmControlPanelCardView>().single()
        val chips = all(vv).filterIsInstance<dev.glassworks.engine.vitro.cards.MushroomChipsCardView>().single()
        fun motions() = listOf(fan.spin?.animator, vacuum.spin?.animator, alarm.pulse?.animator, chips.pulseForTests(chips.getChildAt(0))?.animator)
        fun layered() = generateSequence(fan as View) { it.parent as? View }.takeWhile { it !== vv }.any { it.layerType == View.LAYER_TYPE_HARDWARE }
        try {
            assertTrue("both still: the stack's layer", layered())
            put("fan.attic", "on")
            put("vacuum.dusty", "returning")
            assertFalse("both move", layered())
            put("fan.attic", "off")
            assertFalse("the vacuum still moves", layered())
            put("vacuum.dusty", "docked")
            assertTrue("neither moves", layered())
            // (A chips card draws past its edges: it has no layer, moving or not.)
            put("alarm_control_panel.shed", "triggered")
            assertFalse("the alarm pulses", layered())
            put("alarm_control_panel.shed", "disarmed")
            assertTrue("the alarm is still", layered())
            for (state in listOf("returning", "cleaning")) {
                put("fan.attic", "on")
                put("vacuum.dusty", state)
                put("alarm_control_panel.shed", "triggered")
                put("alarm_control_panel.porch", "pending")
                assertTrue("$state: all move", motions().none { it == null })
                assertFalse("$state: all move", layered())
                setting(0f)
                animators(0f)
                pass()
                assertEquals("$state: Android ended them", listOf(null, null, null, null), motions())
                assertEquals("$state: at full opacity", 1f, alarm.iconView.alpha, 0f)
                assertTrue("$state: the stack has its layer again", layered())
                pass(10_000)
                assertTrue("$state: for good", layered())
                // The setting first, the app's animators a moment later.
                setting(1f)
                told()
                pass(100)
                animators(1f)
                pass(600)
                assertTrue("$state: all move again", motions().none { it == null })
                assertFalse("$state: off its layer again", layered())
                put("fan.attic", "off")
                put("vacuum.dusty", "docked")
                put("alarm_control_panel.shed", "disarmed")
                put("alarm_control_panel.porch", "disarmed")
                assertTrue("$state: still", layered())
            }
        } finally {
            animators(1f)
        }
    }

    // Drawn anew in every frame while a finger moves its slider, a tile is off its layer, and on it again as the finger lifts.
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun aTileIsOffItsLayerOnlyWhileItsSliderMoves() {
        val store = EntityStore()
        put(store, "light.kitchen", "on", "brightness" to 128, "supported_color_modes" to listOf("brightness"), "color_mode" to "brightness")
        val vv = vitroView(store, """{"views": []}""")
        vv.layerPool.cardLayers = LayerPool.CardLayers.ALL
        activity.setContentView(vv)
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"title": "Home", "cards": [
            {"type": "tile", "entity": "light.kitchen", "features": [{"type": "light-brightness"}]}]}]}""")), null)
        vv.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 1280, 800)
        idle()
        val slider = all(vv).filterIsInstance<dev.glassworks.engine.vitro.cards.HaHorizontalSliderView>().single()
        fun layered() = generateSequence(slider as View) { it.parent as? View }.takeWhile { it !== vv }.any { it.layerType == View.LAYER_TYPE_HARDWARE }
        fun finger(action: Int, at: Float) = android.view.MotionEvent.obtain(0, 16, action, slider.width * at, slider.height / 2f, 0).let { slider.dispatchTouchEvent(it); it.recycle() }
        assertTrue("at rest", layered())
        finger(android.view.MotionEvent.ACTION_DOWN, 0.2f)
        finger(android.view.MotionEvent.ACTION_MOVE, 0.6f)
        assertFalse("moving", layered())
        finger(android.view.MotionEvent.ACTION_UP, 0.6f)
        assertTrue("let go", layered())
    }

    // Two sliders in one card, a finger on each: the first one let go doesn't bring the layer back under the other.
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun aTileStaysOffItsLayerUntilNoneOfItsSlidersMoves() {
        val store = EntityStore()
        put(store, "light.kitchen", "on", "brightness" to 128, "supported_color_modes" to listOf("brightness"), "color_mode" to "brightness")
        val vv = vitroView(store, """{"views": []}""")
        vv.layerPool.cardLayers = LayerPool.CardLayers.ALL
        activity.setContentView(vv)
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"title": "Home", "cards": [
            {"type": "tile", "entity": "light.kitchen", "features": [{"type": "light-brightness"}, {"type": "light-brightness"}]}]}]}""")), null)
        vv.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 1280, 800)
        idle()
        val (first, second) = all(vv).filterIsInstance<dev.glassworks.engine.vitro.cards.HaHorizontalSliderView>()
        fun layered() = generateSequence(first as View) { it.parent as? View }.takeWhile { it !== vv }.any { it.layerType == View.LAYER_TYPE_HARDWARE }
        fun View.finger(action: Int, at: Float) = android.view.MotionEvent.obtain(0, 16, action, width * at, height / 2f, 0).let { dispatchTouchEvent(it); it.recycle() }
        assertTrue("at rest", layered())
        for (slider in listOf(first, second)) {
            slider.finger(android.view.MotionEvent.ACTION_DOWN, 0.2f)
            slider.finger(android.view.MotionEvent.ACTION_MOVE, 0.6f)
        }
        assertFalse("both move", layered())
        first.finger(android.view.MotionEvent.ACTION_UP, 0.6f)
        assertFalse("one still moves", layered())
        second.finger(android.view.MotionEvent.ACTION_UP, 0.6f)
        assertTrue("both let go", layered())
    }

    // A history graph's title wider than a narrow card spills past it as the card lays out (CardHeaderRow): the card
    // comes off its layer and gives its share of the budget back, and once the title fits again (a wider view) it clips
    // and takes its layer as a card built at that width would.
    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(qualifiers = "w590dp-h800dp-mdpi")
    fun aCardWhoseTitleSpillsGivesItsLayerBackAndTakesItAgainOnceItFits() {
        val store = EntityStore()
        put(store, "sensor.attic", "21", "unit_of_measurement" to "°C")
        val vv = vitroView(store, """{"views": []}""")
        vv.layerPool.cardLayers = LayerPool.CardLayers.ALL
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"title": "Home", "type": "masonry", "cards": [
            {"type": "history-graph", "title": "Temperatures", "entities": ["sensor.attic"]},
            {"type": "history-graph", "title": "Attic", "entities": ["sensor.attic"]}]}]}""")), null)
        fun lay(w: Int) {
            vv.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            vv.layout(0, 0, w, 800)
            idle()
        }
        lay(150) // one column, as at 590: the view isn't built again
        val (graph, attic) = all(vv).filterIsInstance<dev.glassworks.engine.vitro.cards.HistoryGraphCardView>()
        fun held(card: View) = generateSequence(card) { it.parent as? View }.first { vv.layerPool.budgetOf(it) != null }
        val layered = held(graph)
        val budget = vv.layerPool.budgetOf(layered)!!
        fun clips(card: dev.glassworks.engine.vitro.cards.HistoryGraphCardView): List<Boolean> {
            val title = all(card).filterIsInstance<TextView>().first { it.text.toString() in setOf("Temperatures", "Attic") }
            return generateSequence(title.parent as ViewGroup) { it.parent as? ViewGroup }.takeWhile { it !== card.parent }
                .flatMap { sequenceOf(it.clipChildren, it.clipToPadding) }.toList()
        }
        assertTrue("the title spills past the 150 px card", graph.contentSpills)
        assertEquals("off its layer", View.LAYER_TYPE_NONE, layered.layerType)
        assertFalse("its share given back", budget.holds(layered))

        lay(590)
        assertFalse("the title fits", graph.contentSpills)
        assertFalse(LayerPool.spillsPastCard(layered))
        assertEquals("clipped again as a card that never spilled", clips(attic), clips(graph))
        assertEquals(attic.clipToOutline, graph.clipToOutline)
        assertEquals("on its layer again", View.LAYER_TYPE_HARDWARE, layered.layerType)
        assertTrue(budget.holds(layered))

        lay(150)
        assertTrue(graph.contentSpills)
        assertEquals(View.LAYER_TYPE_NONE, layered.layerType)
        assertFalse(budget.holds(layered))

        // A card whose header row leaves the window (the card was rebuilt) isn't left spilling for a row nobody holds.
        activity.setContentView(vv)
        idle()
        lay(150)
        assertTrue("spilling in a window", graph.contentSpills)
        val row = all(graph).filterIsInstance<dev.glassworks.engine.vitro.cards.CardHeaderRow>().single()
        assertTrue(row.isAttachedToWindow)
        (row.parent as ViewGroup).removeView(row)
        assertFalse("the detached row no longer spills its card", graph.contentSpills)
    }

    // ---- The keep-alive cache keeps the views shown last

    @Test
    fun theViewCacheEvictsTheViewShownLongestAgoNotTheOneBuiltFirst() {
        val store = EntityStore()
        fun view(path: String) = """{"title": "$path", "path": "$path", "cards": [{"type": "markdown", "content": "$path"}]}"""
        val vv = vitroView(store, """{"views": [${listOf("home", "a", "b", "c").joinToString(",", transform = ::view)}]}""")
        activity.setContentView(vv)
        idle()
        assertEquals(3, ViewCache.MAX_CACHED_VIEWS)
        // Home, A, B, back to Home (from the cache), then C: a fourth view, so one goes. A was shown longest ago.
        for (path in listOf("a", "b", "home", "c")) {
            assertTrue(vv.navigateToView(path))
            idle()
        }
        assertEquals("home, revisited, stays; A goes", setOf(0, 2, 3), vv.viewCache.keys)
        val builds = ArrayList<Boolean>()
        vv.onMetrics = { m -> builds += m.cacheHit }
        assertTrue(vv.navigateToView("home"))
        idle()
        assertEquals("home is shown from the cache", listOf(true), builds)
    }

    // ---- A view's config is walked once, and a tab shown again from the cache reports what its build worked out

    @Test
    fun aViewsEntitiesAreWorkedOutOnceAndACachedTabReusesItsReport() {
        val store = EntityStore()
        put(store, "sensor.kitchen", "20.0")
        put(store, "sensor.hall", "15.0")
        val metrics = ArrayList<VitroMetrics>()
        // Waiting for states (they're all in): the first build of each view asks which entities it names, and whether
        // it follows them all, before it builds; the build's report asks again.
        val vv = vitroView(store, """{"views": [
            {"title": "One", "path": "one", "cards": [{"type": "entities", "entities": ["sensor.kitchen"]}]},
            {"title": "Two", "path": "two", "cards": [{"type": "entities", "entities": ["sensor.hall"]}]}]}""",
            holdMs = 1_000, metrics = metrics)
        activity.setContentView(vv)
        idle()
        for (path in listOf("two", "one", "two", "one")) {
            assertTrue(vv.navigateToView(path))
            idle()
        }
        assertEquals(listOf(false, false, true, true, true), metrics.map { it.cacheHit })
        // Counted on each view's own config, so nothing else walking other configs meanwhile counts.
        assertEquals("one walk for each answer (its entities, whether it follows all) per view", listOf(2, 2), vv.dashboard!!.views.map { it.scans.get() })
        val (built, shownAgain) = metrics.filter { it.viewIndex == 0 }.let { it.first() to it.last() }
        assertTrue(shownAgain.cacheHit)
        assertEquals(1, shownAgain.subscribedEntities)
        assertEquals(built.nativeCoreCards, shownAgain.nativeCoreCards)
        assertSame("the cached tab's report is its build's", built.islandCards, shownAgain.islandCards)
        assertSame(built.islands, shownAgain.islands)
    }

    // ---- What a view's build listens to ends when the view is dropped, attached or not

    /**
     * A view built while the page is out of the window follows its conditions, badges, Mushroom rows and cards from
     * its build (it's never attached, so never detached): dropping it ends those listeners, as a detach would.
     */
    @Test
    fun aViewDroppedWithoutEverBeingAttachedKeepsNoListener() {
        val store = EntityStore()
        put(store, "input_boolean.guest", "on")
        put(store, "sensor.hall", "15.0")
        put(store, "light.porch", "on")
        put(store, "light.desk", "on")
        val vv = vitroView(store, """{"views": [{"title": "Home", "type": "sections",
            "badges": [{"type": "entity", "entity": "sensor.hall"}],
            "sections": [{"type": "grid", "cards": [
              {"type": "tile", "entity": "light.desk", "visibility": [{"condition": "state", "entity": "input_boolean.guest", "state": "on"}]},
              {"type": "custom:mushroom-light-card", "entity": "light.porch", "collapsible_controls": true}]}]}]}""")
        idle()
        assertFalse("built out of the window", vv.isAttachedToWindow)
        assertTrue("the conditional follows its condition", store.listenerCount("input_boolean.guest") > 0)
        assertTrue("the badge follows its entity", store.listenerCount("sensor.hall") > 0)
        assertTrue("the Mushroom slot follows its entity", store.listenerCount("light.porch") > 0)

        // Another dashboard: the view goes without a detach.
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"title": "Other", "cards": []}]}""")), null)
        idle()
        assertEquals("nothing follows the condition", 0, store.listenerCount("input_boolean.guest"))
        assertEquals("nor the badge's entity", 0, store.listenerCount("sensor.hall"))
        assertEquals("nor the Mushroom card's and its slot's", 0, store.listenerCount("light.porch"))
        assertEquals("nor the tile's own, from its setup", 0, store.listenerCount("light.desk"))
    }

    @Test
    fun homeAreaSensorBadgesFollowTheReadingAndItsAvailability() {
        val store = EntityStore()
        val view = vitroView(store, """{"views":[{"cards":[]}]}""")
        val context = ctx(store)
        for (color in listOf("red", "indigo")) {
            put(store, "sensor.room", "0")
            val raw = JSONObject("""{"type":"entity","entity":"sensor.room","color":"$color"}""")
            val badge = view.buildBadge(LovelaceParser.parseCard(raw, strip = false), context)!!
            activity.setContentView(badge)
            idle()
            val icon = all(badge).filterIsInstance<dev.glassworks.engine.vitro.ui.MdiIconView>().single()
            val active = dev.glassworks.engine.vitro.cards.HaStateColor.cssColor(context, color)!!
            assertEquals("zero is a reading", active, icon.tintColor)
            for (state in listOf("unknown", "off", "unavailable", "21")) {
                put(store, "sensor.room", state)
                idle()
                assertEquals(state, if (state == "21") active else context.theme.stateInactiveColor, icon.tintColor)
            }
        }
    }

    /**
     * HA's names and icons landing ([EntityStore.renotifyAll]) re-send the same state objects: a badge detached then
     * heard nothing, and draws them once it's attached again.
     */
    @Test
    fun aBadgeDetachedWhenHasNamesLandDrawsThemOnAttach() {
        val store = EntityStore()
        put(store, "sensor.hall", "15.0")
        val vv = vitroView(store, """{"views": [{"title": "One", "cards": []}]}""")
        activity.setContentView(vv)
        idle()
        val badge = vv.buildBadge(LovelaceParser.parseCard(JSONObject("""{"type": "entity", "entity": "sensor.hall", "show_name": true}"""), strip = false), ctx(store))!!
        val host = FrameLayout(activity).apply { addView(badge) }
        activity.setContentView(host)
        idle()
        assertTrue(texts(badge).toString(), "Kitchen" in texts(badge))
        host.removeView(badge)
        try {
            HaDisplay.applyDevices(JSONArray("""[{"id": "d1", "name": "Hallway"}]"""))
            HaDisplay.applyRegistry(JSONObject("""{"entities": [{"ei": "sensor.hall", "di": "d1"}]}"""))
            store.renotifyAll()
            idle()
            host.addView(badge)
            assertTrue(texts(badge).toString(), "Hallway" in texts(badge))
        } finally {
            HaDisplay.reset()
        }
    }

    /**
     * A conditional whose condition stopped holding between its build and its first attach takes no room from the
     * attach on: the catch-up snaps it, with no fade that would hold its room and then move the cards under it.
     */
    @Test
    fun aConditionalHiddenBeforeItsFirstAttachTakesNoRoomAtOnce() {
        val store = EntityStore()
        put(store, "sensor.kitchen", "20.0")
        val vv = vitroView(store, """{"views": [{"title": "One", "cards": []}]}""")
        activity.setContentView(vv)
        idle()
        val conditional = vv.wrapVisibility(
            LovelaceParser.parseCard(JSONObject("""{"type": "markdown", "content": "x", "visibility": [{"condition": "state", "entity": "sensor.kitchen", "state": "20.0"}]}""")),
            TextView(activity).apply { text = "shown" }, ctx(store),
        )
        assertEquals(View.VISIBLE, conditional.visibility)
        put(store, "sensor.kitchen", "21.0")
        activity.setContentView(FrameLayout(activity).apply { addView(conditional) })
        assertEquals("gone at the attach, not after a fade", View.GONE, conditional.visibility)
        // Once on screen, a change fades as before.
        put(store, "sensor.kitchen", "20.0")
        idle()
        assertEquals(View.VISIBLE, conditional.visibility)
    }

    @Test
    fun playsLiveVideoLooksInsideStacks() {
        fun card(json: String) = LovelaceParser.parseCard(JSONObject(json))
        assertTrue(playsLiveVideo(card("""{"type": "picture-glance", "camera_image": "camera.porch", "camera_view": "live"}""")))
        assertTrue(playsLiveVideo(card("""{"type": "grid", "cards": [{"type": "vertical-stack", "cards": [
            {"type": "picture-entity", "entity": "camera.porch", "camera_view": "live"}]}]}""")))
        assertFalse(playsLiveVideo(card("""{"type": "picture-entity", "entity": "camera.porch"}""")))
        assertFalse(playsLiveVideo(card("""{"type": "markdown", "content": "camera_view: live"}""")))
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun openingModalSettlesActiveRipples() {
        val store = EntityStore()
        put(store, "light.b1", "on", "friendly_name" to "Light 1")
        val vv = vitroView(store, """{"views": [{"title": "Home", "cards": [
            {"type": "tile", "entity": "light.b1"}
        ]}]}""")
        activity.setContentView(vv)
        vv.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 1280, 800)
        idle()

        val button = all(vv).first { it.foreground is dev.glassworks.engine.vitro.cards.HaRipple }
        val ripple = button.foreground as dev.glassworks.engine.vitro.cards.HaRipple
        button.isPressed = true
        ripple.ripple()
        assertTrue("ripple created on press", ripple.drawable != null)
        vv.openMoreInfo("light.b1")
        assertFalse("pressed state cleared behind modal overlay", button.isPressed)
        assertEquals("active ripple dropped behind modal overlay", null, ripple.drawable)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun aRippleRunsOutBehindADialogWhereThePageHasNoLayer() {
        val store = EntityStore()
        put(store, "light.b1", "on")
        val vv = vitroView(store, """{"views": [{"title": "Home", "cards": [{"type": "tile", "entity": "light.b1"}]}]}""")
        activity.setContentView(vv)
        vv.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 1280, 800)
        idle()
        vv.shell.addView(android.view.SurfaceView(activity)) // live video keeps the page off a layer
        val button = all(vv).first { it.foreground is dev.glassworks.engine.vitro.cards.HaRipple }
        button.isPressed = true
        vv.openMoreInfo("light.b1")
        assertEquals(View.LAYER_TYPE_NONE, vv.shell.layerType)
        assertTrue("it runs out", (button.foreground as dev.glassworks.engine.vitro.cards.HaRipple).drawable != null)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun moreInfoClimateAndLightDeferUnusedOptionalControls() {
        val store = EntityStore()
        put(
            store, "climate.hall", "heat",
            "friendly_name" to "Hall thermostat",
            "hvac_modes" to listOf("off", "heat", "cool", "auto"),
            "min_temp" to 7, "max_temp" to 35, "target_temp_step" to 0.5,
            "current_temperature" to 20.5, "temperature" to 21,
            "hvac_action" to "heating", "supported_features" to 385,
        )
        put(
            store, "light.dim", "on",
            "friendly_name" to "Dimmer",
            "supported_color_modes" to listOf("brightness"),
            "color_mode" to "brightness", "brightness" to 180, "supported_features" to 0,
        )
        val climateSheet = MoreInfoSheet(ctx(store)) {}
        climateSheet.show("climate.hall")
        assertEquals(1, all(climateSheet).filterIsInstance<dev.glassworks.engine.vitro.cards.ThermostatDialView>().size)
        assertEquals(1, all(climateSheet).filterIsInstance<dev.glassworks.engine.vitro.cards.HaControlSelectMenu>().size)

        val lightSheet = MoreInfoSheet(ctx(store)) {}
        lightSheet.show("light.dim")
        assertEquals(0, all(lightSheet).filterIsInstance<dev.glassworks.engine.vitro.cards.RgbColorWheelView>().size)
        assertEquals(0, all(lightSheet).filterIsInstance<dev.glassworks.engine.vitro.cards.HaControlSelectMenu>().size)
        assertEquals(0, all(lightSheet).filterIsInstance<dev.glassworks.engine.vitro.cards.FavoriteColorsView>().size)
    }

    @Test
    fun twoMoversInOneCardKeepCardAndCoveringLayerLiftedUntilBothStop() {
        val vv = vitroView(EntityStore(), """{"views": [{"title": "Home", "cards": []}]}""")
        activity.setContentView(vv)
        idle()
        val budget = LayerPool.CardLayerBudget(LayerPool.BIG_LAYER_BUDGET_BYTES)
        val container = FrameLayout(activity)
        val card = FrameLayout(activity)
        val moverA = View(activity)
        val moverB = View(activity)
        card.addView(moverA, FrameLayout.LayoutParams(100, 40))
        card.addView(moverB, FrameLayout.LayoutParams(100, 40))
        container.addView(card, FrameLayout.LayoutParams(300, 300))
        vv.addView(container, FrameLayout.LayoutParams(300, 300))
        container.layout(0, 0, 300, 300)
        card.layout(0, 0, 300, 300)

        vv.layerPool.watch(container, budget) { v, w, h ->
            if (!vv.layerPool.hasActiveMover(v) && budget.claim(v, w, h)) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_NONE
        }
        vv.layerPool.watch(card, budget) { v, w, h ->
            if (!vv.layerPool.hasActiveMover(v) && budget.claim(v, w, h)) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_NONE
        }
        vv.layerPool.again(container)
        vv.layerPool.again(card)
        assertEquals(View.LAYER_TYPE_HARDWARE, container.layerType)
        assertEquals(View.LAYER_TYPE_HARDWARE, card.layerType)

        cardMoves(moverA, true)
        cardMoves(moverB, true)
        assertEquals(View.LAYER_TYPE_NONE, container.layerType)
        assertEquals(View.LAYER_TYPE_NONE, card.layerType)

        // First mover stops: second mover still holds both card and covering ancestor off their layers.
        cardMoves(moverA, false)
        assertEquals(View.LAYER_TYPE_NONE, container.layerType)
        assertEquals(View.LAYER_TYPE_NONE, card.layerType)

        // Second mover stops: covering ancestor and card restore cleanly.
        cardMoves(moverB, false)
        assertEquals(View.LAYER_TYPE_HARDWARE, container.layerType)
        assertEquals(View.LAYER_TYPE_HARDWARE, card.layerType)
    }

    @Test
    fun hidingOnePageOnlyClearsMovesForThatPage() {
        val vv = vitroView(EntityStore(), """{"views": [{"title": "Home", "cards": []}]}""")
        activity.setContentView(vv)
        idle()
        val budgetA = LayerPool.CardLayerBudget(LayerPool.BIG_LAYER_BUDGET_BYTES)
        val budgetB = LayerPool.CardLayerBudget(LayerPool.BIG_LAYER_BUDGET_BYTES)

        fun buildPage(budget: LayerPool.CardLayerBudget): Triple<FrameLayout, FrameLayout, View> {
            val page = FrameLayout(activity)
            val container = FrameLayout(activity)
            val card = FrameLayout(activity)
            val mover = View(activity)
            card.addView(mover, FrameLayout.LayoutParams(100, 40))
            container.addView(card, FrameLayout.LayoutParams(300, 300))
            page.addView(container, FrameLayout.LayoutParams(300, 300))
            vv.addView(page, FrameLayout.LayoutParams(300, 300))
            page.layout(0, 0, 300, 300)
            container.layout(0, 0, 300, 300)
            card.layout(0, 0, 300, 300)
            vv.layerPool.watch(container, budget) { v, w, h ->
                if (!vv.layerPool.hasActiveMover(v) && budget.claim(v, w, h)) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_NONE
            }
            vv.layerPool.watch(card, budget) { v, w, h ->
                if (!vv.layerPool.hasActiveMover(v) && budget.claim(v, w, h)) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_NONE
            }
            vv.layerPool.again(container)
            vv.layerPool.again(card)
            return Triple(page, container, mover)
        }

        val (pageA, containerA, moverA) = buildPage(budgetA)
        val (pageB, containerB, moverB) = buildPage(budgetB)

        cardMoves(moverA, true)
        cardMoves(moverB, true)
        assertEquals(View.LAYER_TYPE_NONE, containerA.layerType)
        assertEquals(View.LAYER_TYPE_NONE, containerB.layerType)

        // Hiding pageA clears pageA's move state without interrupting pageB's active move.
        vv.layerPool.follow(pageA, hidden = true)
        assertFalse(vv.layerPool.hasActiveMover(containerA))
        assertTrue(vv.layerPool.hasActiveMover(containerB))
        assertEquals(View.LAYER_TYPE_NONE, containerB.layerType)

        // A layout check on pageB while moverB is still active must not put containerB's layer back.
        vv.layerPool.again(containerB)
        assertEquals(View.LAYER_TYPE_NONE, containerB.layerType)

        // Stopping moverB restores containerB, and showing pageA restores containerA.
        cardMoves(moverB, false)
        assertEquals(View.LAYER_TYPE_HARDWARE, containerB.layerType)
        vv.layerPool.follow(pageA, hidden = false)
        assertEquals(View.LAYER_TYPE_HARDWARE, containerA.layerType)
    }

    @Test
    fun layoutPassDuringDragDoesNotRestoreCardOrAncestorLayer() {
        val store = EntityStore()
        val vv = vitroView(store, """{"views": [{"title": "Home", "cards": []}]}""")
        vv.layerPool.cardLayers = LayerPool.CardLayers.ALL
        activity.setContentView(vv)
        idle()
        vv.measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 800, 600)

        val budget = LayerPool.CardLayerBudget(LayerPool.BIG_LAYER_BUDGET_BYTES)
        vv.layerPool.buildingLayers = budget
        val container = FrameLayout(activity)
        val nestedCard = FrameLayout(activity)
        val nestedControl = View(activity)
        nestedCard.addView(nestedControl, FrameLayout.LayoutParams(120, 40))
        container.addView(nestedCard, FrameLayout.LayoutParams(300, 200))
        val standaloneCard = FrameLayout(activity)
        val standaloneControl = View(activity)
        standaloneCard.addView(standaloneControl, FrameLayout.LayoutParams(120, 40))
        vv.addView(container, FrameLayout.LayoutParams(300, 200))
        vv.addView(standaloneCard, FrameLayout.LayoutParams(300, 200))
        val dummyCfg = LovelaceParser.parseCard(JSONObject("""{"type": "markdown", "content": "x"}"""))
        vv.cacheCardAsLayer(container, dummyCfg, ctx(store))
        vv.cacheCardAsLayer(nestedCard, dummyCfg, ctx(store))
        vv.cacheCardAsLayer(standaloneCard, dummyCfg, ctx(store))
        vv.layerPool.buildingLayers = null
        container.layout(0, 0, 300, 200)
        nestedCard.layout(0, 0, 300, 200)
        standaloneCard.layout(0, 0, 300, 200)
        assertEquals(View.LAYER_TYPE_HARDWARE, container.layerType)
        assertEquals("nested card avoids duplicate hardware layer under layered container", View.LAYER_TYPE_NONE, nestedCard.layerType)
        assertEquals(View.LAYER_TYPE_HARDWARE, standaloneCard.layerType)

        // Start drags, then resize mid-drag (triggering OnLayoutChangeListener).
        cardMoves(nestedControl, true)
        cardMoves(standaloneControl, true)
        assertEquals(View.LAYER_TYPE_NONE, container.layerType)
        assertEquals(View.LAYER_TYPE_NONE, standaloneCard.layerType)
        container.layout(0, 0, 320, 220)
        nestedCard.layout(0, 0, 320, 220)
        standaloneCard.layout(0, 0, 320, 220)
        assertEquals("mid-drag layout must not restore covering ancestor layer", View.LAYER_TYPE_NONE, container.layerType)
        assertEquals("mid-drag layout must not restore moving card layer", View.LAYER_TYPE_NONE, standaloneCard.layerType)

        // Ending the drags restores layers cleanly at the new dimensions without nesting.
        cardMoves(nestedControl, false)
        cardMoves(standaloneControl, false)
        assertEquals(View.LAYER_TYPE_HARDWARE, container.layerType)
        assertEquals(View.LAYER_TYPE_NONE, nestedCard.layerType)
        assertEquals(View.LAYER_TYPE_HARDWARE, standaloneCard.layerType)
    }

    @Test
    fun lateCameraSurfaceLiftsCoveringLayersWithoutResize() {
        val store = EntityStore()
        val vv = vitroView(store, """{"views": [{"title": "Home", "cards": []}]}""")
        vv.layerPool.cardLayers = LayerPool.CardLayers.ALL
        activity.setContentView(vv)
        idle()
        vv.measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 800, 600)

        val budget = LayerPool.CardLayerBudget(LayerPool.BIG_LAYER_BUDGET_BYTES)
        vv.layerPool.buildingLayers = budget
        val container = FrameLayout(activity)
        val card = FrameLayout(activity)
        container.addView(card, FrameLayout.LayoutParams(300, 200))
        vv.addView(container, FrameLayout.LayoutParams(300, 200))
        val dummyCfg = LovelaceParser.parseCard(JSONObject("""{"type": "markdown", "content": "x"}"""))
        vv.cacheCardAsLayer(container, dummyCfg, ctx(store))
        vv.cacheCardAsLayer(card, dummyCfg, ctx(store))
        vv.layerPool.buildingLayers = null
        container.layout(0, 0, 300, 200)
        card.layout(0, 0, 300, 200)
        assertEquals(View.LAYER_TYPE_HARDWARE, container.layerType)
        assertEquals(View.LAYER_TYPE_NONE, card.layerType)
        assertTrue(budget.used > 0L)

        // Attach a late-arriving CameraFitFrame + TextureView inside the fixed-size card without resizing anything.
        val camFrame = dev.glassworks.engine.vitro.camera.CameraFitFrame(activity, dev.glassworks.engine.vitro.camera.CameraFitFrame.CONTAIN)
        camFrame.addView(android.view.TextureView(activity), ViewGroup.LayoutParams(300, 200))
        card.addView(camFrame, FrameLayout.LayoutParams(300, 200))
        assertEquals("late camera must lift covering ancestor layer", View.LAYER_TYPE_NONE, container.layerType)
        assertEquals("late camera must keep card off hardware layer", View.LAYER_TYPE_NONE, card.layerType)
        assertEquals("lifted layers must release their budget share", 0L, budget.used)

        // Re-checking layers later must keep both off hardware while the camera surface is present.
        vv.layerPool.again(container)
        vv.layerPool.again(card)
        assertEquals(View.LAYER_TYPE_NONE, container.layerType)
        assertEquals(View.LAYER_TYPE_NONE, card.layerType)
    }

    @Test
    fun aColumnWithoutAPageBudgetDoesNotGetItsOwnAllowance() {
        val store = EntityStore()
        val vv = vitroView(store, """{"views": []}""")
        vv.layerPool.cardLayers = LayerPool.CardLayers.BIG
        vv.layout(0, 0, 800, 600)
        val tile = View(activity)
        val config = LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "light.kitchen"}"""))
        vv.cacheCardAsLayer(tile, config, ctx(store), preferLayer = true)
        tile.layout(0, 0, 200, 60)
        assertEquals(View.LAYER_TYPE_NONE, tile.layerType)
        val column = FrameLayout(activity)
        vv.layerPool.cacheStaticColumn(vv, column)
        column.layout(0, 0, 400, 600)
        assertEquals(View.LAYER_TYPE_NONE, column.layerType)
    }

    @Test
    fun aFixedSlotFilledByASpillingCardLiftsTheSectionLayer() {
        val vv = vitroView(EntityStore(), """{"views": []}""")
        vv.layerPool.cardLayers = LayerPool.CardLayers.BIG
        val budget = LayerPool.CardLayerBudget(LayerPool.BIG_LAYER_BUDGET_BYTES)
        val section = FrameLayout(activity)
        vv.layerPool.buildingLayers = budget
        vv.layerPool.cacheStaticColumn(vv, section)
        vv.layerPool.buildingLayers = null
        fun layout() {
            section.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY))
            section.layout(0, 0, 300, 200)
        }
        section.addView(View(activity))
        layout()
        assertEquals(View.LAYER_TYPE_HARDWARE, section.layerType)
        section.removeAllViews()
        section.addView(object : View(activity), dev.glassworks.engine.vitro.ui.SpillsPastEdges {})
        layout()
        assertEquals(View.LAYER_TYPE_NONE, section.layerType)
        assertEquals(0L, budget.used)
    }

    @Test
    fun growingPastTheBudgetRestoresTheChildLayersThatFit() {
        val store = EntityStore()
        val vv = vitroView(store, """{"views": []}""")
        vv.layerPool.cardLayers = LayerPool.CardLayers.BIG
        vv.layout(0, 0, 800, 600)
        val budget = LayerPool.CardLayerBudget(LayerPool.layerBytes(300, 200))
        val column = FrameLayout(activity)
        val card = View(activity)
        column.addView(card, FrameLayout.LayoutParams(300, 200))
        vv.layerPool.buildingLayers = budget
        vv.layerPool.cacheStaticColumn(vv, column)
        vv.cacheCardAsLayer(card, LovelaceParser.parseCard(JSONObject("""{"type": "markdown", "content": "x"}""")), ctx(store))
        vv.layerPool.buildingLayers = null
        column.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY))
        column.layout(0, 0, 300, 200)
        assertEquals(View.LAYER_TYPE_HARDWARE, column.layerType)
        assertEquals(View.LAYER_TYPE_NONE, card.layerType)
        column.layout(0, 0, 300, 600)
        assertEquals(View.LAYER_TYPE_NONE, column.layerType)
        assertEquals(View.LAYER_TYPE_HARDWARE, card.layerType)
        assertEquals(budget.limit, budget.used)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun movingCardCachesStaticSiblingColumnsWithinBudgetAndLiftsOnDragOrLateCamera() {
        val prevScale = dev.glassworks.engine.vitro.cards.AnimatorScale.reader
        dev.glassworks.engine.vitro.cards.AnimatorScale.reader = { 1f }
        try {
            val store = EntityStore()
            put(store, "weather.home", "rainy", "temperature" to 14.0, "temperature_unit" to "°C", "supported_features" to 3)
            for (i in 1..10) put(store, "light.t$i", "on")
            val tiles = (1..10).joinToString(",") { """{"type": "tile", "entity": "light.t$it"}""" }
            val vv = vitroView(store, """{"views": []}""")
            vv.layerPool.cardLayers = LayerPool.CardLayers.BIG
            activity.setContentView(vv)
            idle()
            vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"title": "Home", "type": "masonry", "cards": [
                {"type": "custom:clock-weather-card", "entity": "weather.home", "sections": {"header": {"animated_icons": true}}},
                $tiles
            ]}]}""")), null)
            vv.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            vv.layout(0, 0, 1280, 800)

            val columns = all(vv).filter { it.javaClass.simpleName == "CardColumn" }
            assertTrue("multiple masonry columns (${columns.size})", columns.size >= 3)
            val movingCol = columns.single { c -> all(c).any { it.javaClass.simpleName == "ClockWeatherCardView" } }
            val staticCols = columns.filter { it !== movingCol }
            assertEquals("moving column is not layered as a whole", View.LAYER_TYPE_NONE, movingCol.layerType)
            assertTrue("static sibling columns are hardware layered", staticCols.all { it.layerType == View.LAYER_TYPE_HARDWARE })
            // No nested hardware layers inside a layered static column.
            for (col in staticCols) {
                val g = col as ViewGroup
                for (i in 0 until g.childCount) {
                    assertEquals("no nested child layer inside cached column", View.LAYER_TYPE_NONE, g.getChildAt(i).layerType)
                }
            }
            // Dragging a tile inside a cached static column lifts its column layer, then restores it when done.
            val draggedTile = all(staticCols[0]).filterIsInstance<TileCardView>().first()
            cardMoves(draggedTile, true)
            assertEquals("drag lifts covering column layer", View.LAYER_TYPE_NONE, staticCols[0].layerType)
            cardMoves(draggedTile, false)
            assertEquals("column layer restores after drag ends", View.LAYER_TYPE_HARDWARE, staticCols[0].layerType)

            // A late-arriving camera surface inside a static column lifts the column layer without any resize.
            val camFrame = dev.glassworks.engine.vitro.camera.CameraFitFrame(activity, dev.glassworks.engine.vitro.camera.CameraFitFrame.CONTAIN)
            camFrame.addView(android.view.TextureView(activity), ViewGroup.LayoutParams(100, 100))
            (draggedTile as ViewGroup).addView(camFrame, ViewGroup.LayoutParams(100, 100))
            assertEquals("late camera lifts covering static column layer", View.LAYER_TYPE_NONE, staticCols[0].layerType)
        } finally {
            dev.glassworks.engine.vitro.cards.AnimatorScale.reader = prevScale
        }
    }

    // Beside an animated card a still column is one layer. A finger on a slider in it takes that off, and the big cards beside
    // the slider's go on their own: without, each frame of the drag drew them all anew.
    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun aDragInAStillColumnRedrawsOnlyItsOwnBigCard() {
        val prevScale = dev.glassworks.engine.vitro.cards.AnimatorScale.reader
        dev.glassworks.engine.vitro.cards.AnimatorScale.reader = { 1f }
        try {
            val store = EntityStore()
            put(store, "weather.home", "rainy", "temperature" to 14.0, "temperature_unit" to "°C", "supported_features" to 3)
            put(store, "light.kitchen", "on", "brightness" to 128, "supported_color_modes" to listOf("brightness"), "color_mode" to "brightness")
            for (i in 1..8) put(store, "sensor.s$i", "$i")
            val rows = (1..8).joinToString(",") { "\"sensor.s$it\"" }
            val vv = vitroView(store, """{"views": []}""")
            vv.layerPool.cardLayers = LayerPool.CardLayers.BIG
            activity.setContentView(vv)
            idle()
            vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [{"title": "Home", "type": "sections", "sections": [
                {"type": "grid", "cards": [{"type": "custom:clock-weather-card", "entity": "weather.home"}]},
                {"type": "grid", "cards": [{"type": "tile", "entity": "light.kitchen", "features": [{"type": "light-brightness"}]},
                    {"type": "entities", "entities": [$rows]}, {"type": "entities", "entities": [$rows]}]}]}]}""")), null)
            vv.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            vv.layout(0, 0, 1280, 800)
            val slider = all(vv).filterIsInstance<dev.glassworks.engine.vitro.cards.HaHorizontalSliderView>().single()
            val lists = all(vv).filterIsInstance<EntitiesCardView>()
            val column = generateSequence(slider as View) { it.parent as? View }.first { it.layerType == View.LAYER_TYPE_HARDWARE }
            fun layersOf(v: View) = generateSequence(v) { it.parent as? View }.takeWhile { it !== vv }.count { it.layerType == View.LAYER_TYPE_HARDWARE }
            fun finger(action: Int, at: Float) = android.view.MotionEvent.obtain(0, 16, action, slider.width * at, slider.height / 2f, 0).let { slider.dispatchTouchEvent(it); it.recycle() }
            assertEquals("at rest each is in the column's layer only", listOf(1, 1), lists.map(::layersOf))
            finger(android.view.MotionEvent.ACTION_DOWN, 0.2f)
            finger(android.view.MotionEvent.ACTION_MOVE, 0.6f)
            assertEquals("the column moves", View.LAYER_TYPE_NONE, column.layerType)
            assertEquals("the slider's card is drawn straight to the screen", 0, layersOf(slider))
            assertEquals("the still cards drawn anew in each frame", 0, lists.count { layersOf(it) == 0 })
            finger(android.view.MotionEvent.ACTION_UP, 0.6f)
            assertEquals("the column again", View.LAYER_TYPE_HARDWARE, column.layerType)
            assertEquals("and no layer in a layer", listOf(1, 1), lists.map(::layersOf))
        } finally {
            dev.glassworks.engine.vitro.cards.AnimatorScale.reader = prevScale
        }
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun bigCardsOutrankAndEvictSmallCardLayersWhenBigBudgetFills() {
        assertEquals(1, LayerPool.cardLayerRank(LayerPool.CardLayers.BIG, baseRank = 0, big = true, preferLayer = false))
        assertEquals(0, LayerPool.cardLayerRank(LayerPool.CardLayers.BIG, baseRank = 0, big = false, preferLayer = false))
        assertEquals(1, LayerPool.cardLayerRank(LayerPool.CardLayers.BIG, baseRank = 0, big = false, preferLayer = true))
        assertEquals(3, LayerPool.cardLayerRank(LayerPool.CardLayers.BIG, baseRank = 1, big = true, preferLayer = false))
        assertEquals(0, LayerPool.cardLayerRank(LayerPool.CardLayers.ALL, baseRank = 0, big = true, preferLayer = false))

        val store = EntityStore()
        val vv = vitroView(store, """{"views": []}""")
        vv.layerPool.cardLayers = LayerPool.CardLayers.BIG
        vv.layout(0, 0, 1280, 800)
        // Budget fits one big card (350x350 -> 512x512 = 1 MB) and nothing else once the big card arrives.
        val budget = LayerPool.CardLayerBudget(LayerPool.layerBytes(350, 350))
        val small = View(activity)
        val big = View(activity)
        val tileCfg = LovelaceParser.parseCard(JSONObject("""{"type": "tile", "entity": "light.kitchen"}"""))
        val mdCfg = LovelaceParser.parseCard(JSONObject("""{"type": "markdown", "content": "Big"}"""))
        vv.cacheCardAsLayer(small, tileCfg, ctx(store), place = 0, layers = budget)
        vv.cacheCardAsLayer(big, mdCfg, ctx(store), place = 1, layers = budget)

        // Small card lays out first and claims spare budget.
        small.layout(0, 0, 200, 60)
        assertFalse(LayerPool.isBigCard(small.width, small.height, 1280, 800))
        assertEquals("small card uses spare budget", View.LAYER_TYPE_HARDWARE, small.layerType)

        // Big card lays out second (even with a later place) and evicts the lower-ranked small card.
        big.layout(0, 0, 350, 350)
        assertTrue(LayerPool.isBigCard(big.width, big.height, 1280, 800))
        assertEquals("big card claims its layer", View.LAYER_TYPE_HARDWARE, big.layerType)
        assertEquals("small card is evicted for the big card", View.LAYER_TYPE_NONE, small.layerType)
    }

    @Test
    @Config(qualifiers = "w1440dp-h720dp-mdpi")
    fun s1FiveTilePagesShareOne16MbBudgetAndUnopenedPreparedPagesHoldNoSmallLayers() {
        val store = EntityStore()
        for (i in 1..50) put(store, "light.t$i", "on")
        val tiles = (1..50).joinToString(",") { """{"type": "tile", "entity": "light.t$it"}""" }
        val views = (0 until 7).joinToString(",") { i -> """{"title": "P$i", "path": "p$i", "cards": [$tiles]}""" }
        val vv = vitroView(store, """{"views": []}""")
        vv.layerPool.cardLayers = LayerPool.CardLayers.BIG
        vv.resourcesList = emptyList()
        vv.idlePreparer.runWarmup = { it() }
        vv.idlePreparer.memoryInfo = {
            dev.glassworks.engine.vitro.ui.IdleViewPreparer.MemorySnapshot(384L shl 20, 128L shl 20, 2_048L shl 20, false)
        }
        activity.setContentView(vv, FrameLayout.LayoutParams(1440, 720))
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [$views]}""")), "p0")
        fun lay() {
            vv.measure(View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
            vv.layout(0, 0, 1440, 720)
            idle()
        }
        fun totalLayerBytes(): Long = vv.viewCache.values.sumOf { root ->
            all(root).filter { it.layerType == View.LAYER_TYPE_HARDWARE && it.width > 0 && it.height > 0 }
                .sumOf { LayerPool.layerBytes(it.width, it.height) }
        }
        lay()
        // Open five tile pages one after another; three stay kept, yet only the active page holds small layers.
        for (path in listOf("p1", "p2", "p3", "p4", "p2")) {
            assertTrue(vv.navigateToView(path))
            lay()
            val total = totalLayerBytes()
            val activeIdx = vv.currentViewIndex
            val activeUsed = vv.viewCache.layerBudgets[activeIdx]?.used ?: 0L
            assertTrue("$path: active view uses spare budget ($activeUsed)", activeUsed > 0L)
            assertTrue("$path: total across all kept views ($total) stays within 16 MB", total <= LayerPool.BIG_LAYER_BUDGET_BYTES)
            for ((idx, budget) in vv.viewCache.layerBudgets) {
                if (idx != activeIdx) assertEquals("$path: hidden page $idx holds no small layers", 0L, budget.used)
            }
        }
        // Unopened prepared pages hold no small layers, leaving room to prepare the remaining pages ahead.
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [$views]}""")), "p0")
        lay()
        repeat(24) {
            vv.idlePreparer.onUserActivity()
            ShadowLooper.idleMainLooper(5_000, TimeUnit.MILLISECONDS)
            lay()
        }
        assertEquals("all 6 unopened pages fit without small layers", setOf(1, 2, 3, 4, 5, 6), vv.viewCache.preparedViews.toSet())
        for (idx in vv.viewCache.preparedViews) {
            assertEquals("unopened prepared page $idx holds no small layers", 0L, vv.viewCache.layerBudgets[idx]?.used ?: 0L)
        }
        assertTrue("total across active + prepared stays within 16 MB", totalLayerBytes() <= LayerPool.BIG_LAYER_BUDGET_BYTES)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun smallLayersRespectSharedCapBesideKeptBigLayersAndTrimWhenBigClaims() {
        val store = EntityStore()
        for (i in 1..40) put(store, "light.t$i", "on")
        val bigCard = """{"type": "markdown", "content": "# Big\n\nA\n\nB\n\nC\n\nD\n\nE\n\nF\n\nG\n\nH\n\nI"}"""
        val bigPage = List(10) { bigCard }.joinToString(",")
        val smallPage = (1..40).joinToString(",") { """{"type": "tile", "entity": "light.t$it"}""" }
        val vv = vitroView(store, """{"views": []}""")
        vv.layerPool.cardLayers = LayerPool.CardLayers.BIG
        activity.setContentView(vv, FrameLayout.LayoutParams(1280, 800))
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views": [
            {"title": "Big", "path": "big", "cards": [$bigPage]},
            {"title": "Tiles", "path": "tiles", "cards": [$smallPage]}]}""")), "big")
        fun lay() {
            vv.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            vv.layout(0, 0, 1280, 800)
            idle()
        }
        lay()
        val bigUsed = vv.viewCache.layerBudgets.getValue(0).used
        assertTrue("big page uses big layers ($bigUsed)", bigUsed in (4L shl 20)..(14L shl 20))

        assertTrue(vv.navigateToView("tiles"))
        lay()
        val tilesUsed = vv.viewCache.layerBudgets.getValue(1).used
        assertTrue("tiles use leftover headroom ($tilesUsed)", tilesUsed > 0L)
        assertTrue(
            "kept big ($bigUsed) + active small ($tilesUsed) stays within 16 MB",
            bigUsed + tilesUsed <= LayerPool.BIG_LAYER_BUDGET_BYTES,
        )

        // A big layer claiming on another kept budget trims active small layers so the combined total stays within 16 MB.
        val extra = View(activity)
        val extraBudget = vv.layerPool.createBudget(allowSmall = false, kept = true)
        assertTrue(extraBudget.claim(extra, 1024, 1024, rank = 1, place = 0))
        extra.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        val combined = vv.viewCache.layerBudgets.getValue(0).used + vv.viewCache.layerBudgets.getValue(1).used + extraBudget.used
        assertTrue("combined layers ($combined) trimmed back within 16 MB", combined <= LayerPool.BIG_LAYER_BUDGET_BYTES)
        vv.layerPool.dropBudget(extraBudget)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-mdpi")
    fun bigCardsDoNotEvictStaticColumnAndHigherRankEvictionRestoresChildLayers() {
        val store = EntityStore()
        val vv = vitroView(store, """{"views": []}""")
        vv.layerPool.cardLayers = LayerPool.CardLayers.BIG
        vv.layout(0, 0, 1280, 800)
        // Budget fits the static column (300x500 -> 512x512 = 1 MB) plus a 256x256 child (256 KB), or a 1 MB big card.
        val colBytes = LayerPool.layerBytes(300, 500)
        val childBytes = LayerPool.layerBytes(200, 200)
        val budget = LayerPool.CardLayerBudget(colBytes + childBytes)
        val column = FrameLayout(activity)
        val child = View(activity)
        column.addView(child, FrameLayout.LayoutParams(200, 200))
        val bigCard = View(activity)
        val mdCfg = LovelaceParser.parseCard(JSONObject("""{"type": "markdown", "content": "Big"}"""))
        vv.layerPool.buildingLayers = budget
        vv.layerPool.cacheStaticColumn(vv, column)
        vv.cacheCardAsLayer(child, mdCfg, ctx(store), place = 0, preferLayer = true, layers = budget)
        vv.cacheCardAsLayer(bigCard, mdCfg, ctx(store), place = 1, layers = budget)
        vv.layerPool.buildingLayers = null

        column.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY))
        column.layout(0, 0, 300, 500)
        assertEquals("static column holds its layer", View.LAYER_TYPE_HARDWARE, column.layerType)
        assertEquals("no nested child layer inside static column", View.LAYER_TYPE_NONE, child.layerType)

        // A regular big card (rank 1) arriving when the budget is full must NOT evict the still column (rank 1).
        bigCard.layout(0, 0, 350, 350)
        assertEquals("still column keeps its layer against a big card", View.LAYER_TYPE_HARDWARE, column.layerType)
        assertEquals("big card does not evict the still column", View.LAYER_TYPE_NONE, bigCard.layerType)

        // A higher-ranked card (e.g. panel chart, rank 3) evicting the column must restore the child card's layer.
        val panelChart = View(activity)
        assertTrue(budget.claim(panelChart, 350, 350, rank = 3, place = 0))
        assertEquals("panel chart takes its layer", View.LAYER_TYPE_HARDWARE, panelChart.layerType)
        assertEquals("static column was evicted", View.LAYER_TYPE_NONE, column.layerType)
        assertEquals("evicted column's child restores its own layer in remaining headroom", View.LAYER_TYPE_HARDWARE, child.layerType)
    }

    @Test
    fun inFlightHaMotionSnapsWhenShellLayersOnModalOpen() {
        val store = EntityStore()
        put(store, "light.lounge", "on")
        val vv = vitroView(store, """{"views": [{"title": "Home", "cards": [{"type": "tile", "entity": "light.lounge"}]}]}""")
        activity.setContentView(vv)
        vv.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 1280, 800)
        val tile = all(vv).filterIsInstance<TileCardView>().single()
        var lastT = 0f
        val anim = checkNotNull(dev.glassworks.engine.vitro.cards.HaMotion.run(tile, 180L) { lastT = it })
        assertTrue(anim.isStarted)
        vv.shell.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        dev.glassworks.engine.vitro.cards.HaMotion.settleUnder(vv.shell)
        assertEquals("in-flight transition snaps to end value", 1f, lastT, 0.001f)
        assertFalse("animator cancelled on settle", anim.isRunning)
    }
}
