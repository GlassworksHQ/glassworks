/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.CardColumn
import dev.glassworks.engine.vitro.ui.CullableContainer
import dev.glassworks.engine.vitro.ui.IdleViewPreparer
import dev.glassworks.engine.vitro.ui.LayerPool
import dev.glassworks.engine.vitro.ui.VitroSession
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/**
 * A page prepared in advance draws its cards through the same hardware layers as one opened cold (#4802). On the Shelly
 * XL a prepared page of 120 cards scrolled with a p95 of 49.4 ms instead of 28.3: its simple cards, built first, had
 * taken the whole budget for cards far down the page, and the tall ones near the top drew anew in every frame.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "w1280dp-h800dp-land-mdpi")
class WarmedLayersTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    private fun idle(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    private inner class Page(pages: List<JSONArray>, mode: LayerPool.CardLayers = LayerPool.CardLayers.BIG, real: Boolean = false, sections: Boolean = false) {
        /** Its own window: a page taken out of one culls nothing. */
        private val window = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = EntityStore()
        val owner = VitroView(window, store, Color.BLACK)
        private val frames = ArrayDeque<Runnable>()
        private val canvas = Canvas(Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888))
        private var clock = 0L

        /** How much of its budget each card a slice makes takes: more makes smaller slices. */
        var cardMs = 20L

        init {
            if (real) store.applyCompressedEvent(JSONObject().put("a", fixture("states")), snapshotScope = emptySet())
            else owner.testCards = { card, _ -> heightOf(card.raw)?.let(::Tall) }
            owner.haOrigin = { FakeHaServer.BASE }
            owner.resourcesList = emptyList()
            owner.layerPool.cardLayers = mode
            owner.idlePreparer.runWarmup = { it() }
            owner.idlePreparer.memoryInfo = {
                IdleViewPreparer.MemorySnapshot(1_024L shl 20, 128L shl 20, 2_048L shl 20, false)
            }
            owner.onWebView = { _, _ -> error("no page here goes to Home Assistant's frontend") }
            owner.useTestSession(VitroSession(
                haBase = FakeHaServer.BASE,
                store = store,
                accessToken = { FakeHaServer.TOKEN },
                callService = { _, _, _, _ -> },
                navigate = {},
                openMoreInfo = {},
                fetchHistory = { _, _, _ -> },
                subscribeTemplate = { _, _ -> {} },
            ))
            window.setContentView(owner, FrameLayout.LayoutParams(W, H))
            layout()
            owner.scheduler.sliceClock = { clock += cardMs; clock }
            owner.scheduler.postSlice = { task, _ ->
                frames.addLast(task)
                val cancel = { frames.remove(task); Unit }
                cancel
            }
            val links = pages.indices.joinToString { """{"type":"button","tap_action":{"action":"navigate","navigation_path":"/lovelace/p$it"}}""" }
            val home = JSONObject("""{"path":"home","cards":[$links]}""")
            for (card in cards("home", 14)) home.getJSONArray("cards").put(card)
            val views = JSONArray().put(home)
            pages.forEachIndexed { i, cards ->
                val page = JSONObject().put("path", "p$i")
                if (sections) page.put("type", "sections").put("max_columns", 3).put("sections", inSections(cards)) else page.put("cards", cards)
                views.put(page)
            }
            owner.setDashboard(LovelaceParser.parseDashboard(JSONObject().put("views", views)), "home")
            settle()
        }

        fun layout() {
            owner.measure(View.MeasureSpec.makeMeasureSpec(W, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(H, View.MeasureSpec.EXACTLY))
            owner.layout(0, 0, W, H)
        }

        fun frame() {
            layout()
            owner.draw(canvas)
        }

        /** Every chunk with its frame, until nothing is left. */
        fun settle() {
            frame()
            while (frames.isNotEmpty()) {
                frames.removeFirst().run()
                frame()
            }
        }

        fun prepare() {
            idle(3_000)
            settle()
            // Each page of several starts a little after the one before.
            repeat(8) {
                idle(200)
                settle()
            }
        }

        /** Leaves the page after [slices] of its cards' slices. */
        fun prepareOnly(slices: Int) {
            idle(3_000)
            while (1 !in owner.viewCache) frames.removeFirst().run()
            repeat(slices) { frames.removeFirst().run() }
        }

        fun open(page: Int) {
            owner.navigateToView("p$page")
            settle()
            // The culling's own look, posted after the last layout.
            idle(100)
            frame()
        }

        /** Each card of view [index] by its column and its place there: whether it has a layer, and whether it's drawn. */
        fun cards(index: Int): Map<String, Pair<Boolean, Boolean>> {
            val out = LinkedHashMap<String, Pair<Boolean, Boolean>>()
            var holders = 0
            fun walk(v: View) {
                if (v is CullableContainer && v.cullsChildren && v is ViewGroup) {
                    val holder = holders++
                    for (i in 0 until v.childCount) {
                        val card = v.getChildAt(i)
                        out["$holder/$i"] = (card.layerType == View.LAYER_TYPE_HARDWARE) to (v.cull?.owner?.skips(card) != true)
                    }
                } else if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
            walk(owner.viewCache.getValue(index))
            return out
        }

        fun layers(index: Int) = cards(index).filterValues { it.first }.keys.toList()

        fun scrollBy(px: Int) {
            owner.currentScroll()!!.scrollBy(0, px)
            frame()
            idle(100)
            frame()
        }
    }

    private inner class Tall(private val px: Int) : View(activity) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), px)
    }

    private fun fixture(name: String) = JSONObject(javaClass.classLoader!!.getResource("clarity/clarity-$name.json")!!.readText())

    /** Cards of about 310 px across: 450 px tall ones take 1 MB, 1,000 px 2 MB and 1,500 px 3 MB; 90 px ones are too small. */
    private fun cards(seed: String, count: Int): List<JSONObject> {
        val random = java.util.Random(seed.hashCode().toLong())
        return List(count) { i ->
            val deferred = i % 5 == 2
            val tall = if (deferred) listOf(1_000, 1_500, 450)[random.nextInt(3)] else if (random.nextInt(3) == 0) 90 else 450
            if (deferred) JSONObject().put("type", "history-graph").put("entities", JSONArray().put("sensor.tall_$tall")) else text(tall)
        }
    }

    private fun text(tall: Int) = JSONObject().put("type", "markdown").put("content", "tall_$tall")

    /** The height a card asks for in an option it supports: an unknown one sends the page to the web view. */
    private fun heightOf(card: JSONObject): Int? =
        (card.optJSONArray("entities")?.optString(0).orEmpty() + card.optString("content")).substringAfter("tall_", "").toIntOrNull()

    /** One section after another down three columns, so a section's cards are far down the page while the next one starts at its top. */
    private fun inSections(cards: JSONArray): JSONArray {
        val sections = List(6) { JSONArray() }
        for (i in 0 until cards.length()) sections[i * sections.size / cards.length()].put(cards[i])
        return JSONArray(sections.map { JSONObject().put("type", "grid").put("cards", it) })
    }

    private fun page(seed: String, count: Int = 60) = JSONArray(cards(seed, count))

    private fun assertSamePage(message: String, cold: Page, warm: Page, index: Int = 1) {
        assertTrue("$message: some cards have layers, not all", cold.layers(index).isNotEmpty() && cold.layers(index).size < cold.cards(index).size)
        for (step in 0..6) {
            assertEquals("$message, after $step steps", cold.cards(index), warm.cards(index))
            cold.scrollBy(500)
            warm.scrollBy(500)
        }
    }

    @Test fun aPreparedPageHasTheLayersOfAColdOne() {
        for (mode in LayerPool.CardLayers.values()) for (seed in listOf("a", "b", "c", "d")) {
            val cold = Page(listOf(page(seed)), mode).apply { open(0) }
            val warm = Page(listOf(page(seed)), mode).apply { prepare() }
            assertTrue(1 in warm.owner.viewCache.preparedViews)
            val tree = warm.owner.viewCache[1]
            warm.open(0)
            assertSame("the prepared tree is the one shown", tree, warm.owner.viewCache[1])
            assertSamePage("$mode, page $seed", cold, warm)
        }
    }

    @Test fun aMixedSectionsPageHasThemToo() {
        for (mode in LayerPool.CardLayers.values()) for (seed in listOf("a", "b", "c")) {
            val cold = Page(listOf(page(seed)), mode, sections = true).apply { open(0) }
            val warm = Page(listOf(page(seed)), mode, sections = true).apply { prepare() }
            val tree = warm.owner.viewCache.getValue(1)
            assertTrue("prepared in part", 1 in warm.owner.viewCache.preparedViews && warm.owner.viewCache.preparedNative[1]?.partial != null)
            warm.open(0)
            assertSame(tree, warm.owner.viewCache[1])
            assertSamePage("sections, $mode, page $seed", cold, warm)
            // The top of every column comes before the end of the first one.
            val top = Page(listOf(page(seed)), mode, sections = true).apply { open(0) }
            val onScreen = top.cards(1).filterValues { it.second }.keys
            assertTrue(onScreen.map { it.substringBefore('/') }.distinct().size >= 3)
        }
        val half = Page(listOf(page("a")), sections = true).apply { prepareOnly(5) }
        half.open(0)
        assertSamePage("half prepared", Page(listOf(page("a")), sections = true).apply { open(0) }, half)
    }

    @Test fun soDoesOneOpenedWhileItIsPrepared() {
        for (slices in listOf(1, 4, 9)) {
            val cold = Page(listOf(page("a"))).apply { open(0) }
            val warm = Page(listOf(page("a"))).apply { prepareOnly(slices) }
            assertNotNull(warm.owner.viewCache.unfinished[1])
            warm.open(0)
            assertSamePage("after $slices slices", cold, warm)
        }
    }

    @Test fun theRealHeavyPageToo() {
        val heavy = fixture("lovelace").getJSONArray("views").getJSONObject(4).getJSONArray("cards")
        assertEquals(120, heavy.length())
        val cold = Page(listOf(heavy), real = true).apply { open(0) }
        val warm = Page(listOf(heavy), real = true).apply { prepare() }
        assertTrue(1 in warm.owner.viewCache.preparedViews)
        warm.open(0)
        assertSamePage("heavy", cold, warm)
    }

    /** Which cards a chunk happens to hold together doesn't decide it either. */
    @Test fun aSlowerBuildEndsWithTheSameLayers() {
        val slow = Page(listOf(page("a"))).apply { cardMs = 30; open(0) }
        val fast = Page(listOf(page("a"))).apply { cardMs = 1; open(0) }
        assertSamePage("chunks", slow, fast)
    }

    @Test fun preparedPagesTakeNothingFromTheOneOnScreenOrEachOther() {
        val pages = listOf("a", "b", "c").map(::page)
        val warm = Page(pages)
        val home = warm.layers(0)
        assertTrue(home.isNotEmpty())
        warm.prepare()
        val views = minOf(pages.size, warm.owner.idlePreparer.currentBudget().maxViews)
        assertEquals(views, warm.owner.viewCache.preparedViews.size)
        assertEquals("the page on screen keeps its layers", home, warm.layers(0))
        for (i in pages.indices) {
            val cold = Page(pages).apply { owner.idlePreparer.stop(); open(i) }
            warm.open(i)
            assertSamePage("page $i of three", cold, warm, i + 1)
        }
    }

    @Test fun aPageLeftAndOpenedAgainKeepsItsLayers() {
        for (prepare in listOf(false, true)) {
            val page = Page(listOf(page("a")))
            if (prepare) page.prepare()
            page.open(0)
            val before = page.layers(1)
            val home = page.layers(0)
            page.owner.navigateToView("home")
            page.settle()
            assertEquals(home, page.layers(0))
            page.open(0)
            assertEquals(before, page.layers(1))
        }
    }

    @Test fun aPageBuiltAgainAfterLowMemoryHasThemToo() {
        val cold = Page(listOf(page("a"))).apply { open(0) }
        val warm = Page(listOf(page("a"))).apply { prepare() }
        @Suppress("DEPRECATION")
        warm.owner.mainHandler.post { warm.owner.keptViews.lowMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) }
        idle(1_000)
        assertNull("the prepared page went", warm.owner.viewCache[1])
        warm.open(0)
        assertFalse(1 in warm.owner.viewCache.preparedViews)
        assertSamePage("after low memory", cold, warm)
    }

    /** The rule by itself: whatever order the cards come in, and come again in, the first ones that fit have the layers. */
    @Test fun anyOrderOfClaimsEndsAsTheOrderOfTheConfig() {
        val one = LayerPool.layerBytes(16, 16)
        repeat(300) { seed ->
            val random = java.util.Random(seed.toLong())
            val root = FrameLayout(activity)
            val pool = LayerPool(activity)
            val sizes = List(30) { 1 shl random.nextInt(4) }
            val budget = LayerPool.CardLayerBudget((8 + random.nextInt(40)) * one).apply { roots += root }
            val cards = sizes.mapIndexed { place, size ->
                View(activity).also { card ->
                    root.addView(card)
                    card.layout(0, 0, 16 * size, 16)
                    pool.watch(card, budget) { v, w, h ->
                        if (budget.claim(v, w, h, place = place)) View.LAYER_TYPE_HARDWARE else View.LAYER_TYPE_NONE
                    }
                }
            }
            val order = cards.shuffled(random)
            for (card in order + order.take(10)) assertTrue(pool.again(card))
            var room = budget.limit
            val expected = sizes.map { size -> (size * one <= room).also { if (it) room -= size * one } }
            assertEquals("seed $seed", expected, cards.map { it.layerType == View.LAYER_TYPE_HARDWARE })
            assertEquals("seed $seed", expected, cards.map(budget::holds))
            assertEquals("seed $seed", budget.limit - room, budget.used)
        }
    }

    private companion object {
        const val W = 1280
        const val H = 800
    }
}
