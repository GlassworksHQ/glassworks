/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.EntitiesCardView
import dev.glassworks.engine.vitro.cards.EntityRowView
import dev.glassworks.engine.vitro.cards.IframeCardView
import dev.glassworks.engine.vitro.cards.MarkdownCardView
import dev.glassworks.engine.vitro.clarity.ClarityHttp
import dev.glassworks.engine.vitro.clarity.VitroClarity
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.BuildScheduler
import dev.glassworks.engine.vitro.ui.MasonryColumnsLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroMetrics
import dev.glassworks.engine.vitro.ui.LayerPool
import dev.glassworks.engine.vitro.ui.VitroView
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowLooper
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A masonry view builds its first screen in one pass, so its first frame shows that screen whole, then adds the cards
 * below it in chunks that don't wait for frames ([BuildScheduler.postSlice]); the finished view is the one a build in one go
 * makes. Chunks are counted on a clock the test moves ([BuildScheduler.sliceClock]): 5 ms per look.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w1440dp-h720dp-mdpi")
class MasonrySlicesTest {
    /** VitroView's collaborators are changed on the main thread only ([MainThreadChecks]). */
    @get:Rule val mainThread = MainThreadChecks()

    private val activity: Activity by lazy { Robolectric.buildActivity(Activity::class.java).setup().get() }

    private fun cards(prefix: String, n: Int) = JSONArray().apply {
        // Contents of different lengths, so the columns are of different heights and the placement isn't trivial.
        for (i in 0 until n) put(JSONObject().put("type", "markdown").put("content", "$prefix $i" + "\n\nline".repeat(i % 4)))
    }

    private fun dashboard(vararg views: Pair<String, Int>) = JSONObject().put(
        "views",
        JSONArray().apply {
            for ((path, n) in views) put(JSONObject().put("path", path).put("title", path.uppercase()).put("cards", cards(path, n)))
        },
    ).toString()

    /** The chunks waiting for the main thread ([BuildScheduler.postSlice]), oldest first. */
    private val queued = ArrayDeque<Runnable>()
    private lateinit var harness: VitroClarity

    /** For each chunk posted, whether it waits for the next frame. */
    private val firstAfterFrame = ArrayList<Boolean>()

    /** A view of [dashboard]; [sliced]: on a clock that moves 5 ms per look, else on Robolectric's (one pass). */
    private fun vitroView(
        dashboard: String,
        sliced: Boolean,
        metrics: MutableList<VitroMetrics> = ArrayList(),
        layers: LayerPool.CardLayers? = null,
        store: EntityStore = EntityStore(),
        islands: Pair<dev.glassworks.engine.vitro.island.VitroIslandServer, (String) -> dev.glassworks.engine.Page?>? = null,
        realScheduler: Boolean = false,
        haUser: () -> JSONObject = { JSONObject() },
        beforeLoad: (VitroView) -> Unit = {},
    ): VitroView {
        val vv = VitroView(activity, store, 0xFF000000.toInt())
        layers?.let { vv.layerPool.cardLayers = it }
        if (sliced) {
            var t = 0L
            vv.scheduler.sliceClock = { t += 5; t }
            if (!realScheduler) vv.scheduler.postSlice = { task, afterFrame ->
                firstAfterFrame += afterFrame
                queued += task
                val cancel = { queued.remove(task); Unit }
                cancel
            }
        }
        vv.onMetrics = { metrics += it }
        vv.useTestSession(
            accessToken = { FakeHaServer.TOKEN },
            islandServer = islands?.first,
            openIslandPage = islands?.second,
            haUser = haUser,
        )
        activity.setContentView(vv)
        beforeLoad(vv)
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject(dashboard)), null)
        return vv
    }

    /**
     * Runs the chunks until the build ends, [each] after every one. A build still in progress with no chunk waiting, or
     * one that runs past [max] chunks, fails rather than hangs.
     */
    private fun drain(vv: VitroView, max: Int = 300, each: () -> Unit = {}) {
        var n = 0
        while (vv.buildInProgress) {
            assertTrue("a build in progress has its next chunk waiting", queued.isNotEmpty())
            assertTrue("the build ends within $max chunks", n++ < max)
            chunk()
            each()
        }
    }

    /** The next chunk runs, and whatever else the main thread has queued. */
    private fun chunk() {
        queued.removeFirstOrNull()?.run()
        ShadowLooper.idleMainLooper()
    }

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())

    /** The masonry columns of the view on screen. */
    private fun columns(vv: VitroView): MasonryColumnsLayout = all(vv.currentScroll()!!).filterIsInstance<MasonryColumnsLayout>().single()

    /** An empty slot holding a card's place in its column until its chunk builds it. */
    private fun isSlot(v: View) = v.javaClass == View::class.java && v.visibility == View.GONE

    /** The card views in [row]'s columns (not the slots still waiting for theirs). */
    private fun cardViews(row: MasonryColumnsLayout): List<View> =
        columnsOf(row).flatMap { col -> (0 until col.childCount).map { col.getChildAt(it) } }.filterNot(::isSlot)

    /** [row]'s columns. */
    private fun columnsOf(row: MasonryColumnsLayout): List<ViewGroup> = (0 until row.childCount).map { row.getChildAt(it) as ViewGroup }

    /** The cards attached to [row]'s columns, by column. */
    private fun attached(row: MasonryColumnsLayout): List<Int> = columnsOf(row).map { col ->
        (0 until col.childCount).count { !isSlot(col.getChildAt(it)) }
    }

    /** The name a test card shows (`heavy 12`). */
    private fun nameOf(card: View): String =
        all(card).filterIsInstance<TextView>().firstNotNullOf { Regex("""\w+ \d+""").find(it.text)?.value }

    private fun layOut(vv: VitroView) {
        vv.measure(View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 1440, 720)
    }

    /** Every view under the masonry columns: its depth, class, place and size, and whether it shows. */
    private fun layoutDump(vv: VitroView): List<String> {
        layOut(vv)
        val out = ArrayList<String>()
        fun walk(v: View, depth: Int) {
            val text = (v as? TextView)?.text?.toString().orEmpty()
            out += "$depth ${v.javaClass.simpleName} ${v.left},${v.top} ${v.width}x${v.height} ${v.visibility} $text"
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i), depth + 1)
        }
        walk(columns(vv), 0)
        return out
    }

    @Test fun sixRowCardsShareTheStartOfASliceAndEachArrivesWhole() {
        val store = EntityStore()
        val ids = List(10) { "sensor.desk_$it" }
        ids.forEach { store.putLocal(EntityState(it, "21", emptyMap())) }
        fun entities(count: Int) = JSONObject().put("type", "entities").put("entities", JSONArray(ids.take(count)))
        fun heavy(rows: Int, twoThirdsSpent: Boolean) = BuildScheduler.isHeavyCard(LovelaceParser.parseCard(entities(rows)), twoThirdsSpent)
        assertFalse(heavy(5, true))
        assertFalse(heavy(6, false))
        assertTrue(heavy(6, true))
        assertFalse(heavy(9, false))
        assertTrue(heavy(9, true))
        assertTrue(heavy(10, false))
        val cards = JSONArray().apply { repeat(24) { put(entities(6)) } }
        val view = JSONObject().put("cards", cards)
        val dashboard = JSONObject().put("views", JSONArray().put(view)).toString()
        val vv = vitroView(dashboard, sliced = true, store = store)
        fun completeCards(): Int {
            val built = all(columns(vv)).filterIsInstance<EntitiesCardView>()
            for (card in built) assertEquals(6, all(card).filterIsInstance<EntityRowView>().size)
            return built.size
        }
        var seen = completeCards()
        assertTrue(seen in 1..20)
        // With 24 ms available the next six-row card fits at 15 ms, but waits at 16 and 17 ms.
        var time = vv.scheduler.sliceClock()
        fun checkChunk(elapsed: Long, expected: Int) {
            vv.scheduler.sliceClock = { time += elapsed; time }
            chunk()
            seen += expected
            assertEquals("after $elapsed ms of a 24 ms slice", seen, completeCards())
        }
        checkChunk(15, 2)
        checkChunk(16, 1)
        checkChunk(17, 1)
        vv.scheduler.sliceClock = { time += 5L; time }
        drain(vv) {
            // At 5 ms per clock read, the fourth card takes the slice past two thirds of its 24 ms budget.
            seen = minOf(24, seen + 4)
            assertEquals(seen, completeCards())
        }
        assertEquals(24, seen)
    }

    @Test
    fun theFirstPassBuildsTheWholeFirstScreenAndLeavesTheRestPending() {
        val config = dashboard("heavy" to 80)
        // The cards a build in one go puts on the first screen (their top above the panel's 720 px).
        val once = vitroView(config, sliced = false)
        layOut(once)
        val onFirstScreen = cardViews(columns(once)).filter { (it.parent as View).top + it.top < 720 }.map(::nameOf).toSet()
        assertTrue(onFirstScreen.size in 10..60)

        val metrics = ArrayList<VitroMetrics>()
        val vv = vitroView(config, sliced = true, metrics = metrics)
        val row = columns(vv)
        val first = cardViews(row).map(::nameOf).toSet()
        assertTrue("every card of the first screen, at once: missing ${onFirstScreen - first}", first.containsAll(onFirstScreen))
        assertTrue("the rest waits: ${first.size} of 80", first.size < 80)
        assertTrue("every column has its first card, so none changes width later", attached(row).all { it > 0 })
        assertTrue(vv.buildInProgress)
        assertTrue("the view's tree is on screen (Clarity's launch screen is over)", vv.currentViewOnScreen)
        assertFalse("not built yet: the page isn't ready until its last card", vv.currentViewBuilt)
        assertTrue("no metrics until the view is built", metrics.isEmpty())
        assertEquals("one chunk waits", 1, queued.size)
        assertEquals("the first chunk waits for the first screen to be drawn (twice)", listOf(true), firstAfterFrame)

        // A chunk: up to 24 ms of cards, at 5 ms a look, then the next one queued. It puts its cards in their columns.
        val before = attached(row).sum()
        chunk()
        val added = attached(row).sum() - before
        assertTrue("a chunk places several cards: $added", added in 2..6)
        assertEquals("the chunks after it are posted the same way", listOf(true, false), firstAfterFrame)
        var placed = attached(row).sum()
        drain(vv) {
            assertTrue("each chunk places its own cards", attached(row).sum() > placed)
            placed = attached(row).sum()
        }
        assertFalse(vv.buildInProgress)
        assertEquals(80, attached(row).sum())
        assertTrue(vv.currentViewBuilt)
        assertEquals("one report, once the last card is in", 1, metrics.size)
        assertFalse(metrics.single().cacheHit)
    }

    @Test
    fun theFirstScreenIsReportedOnceItHasBeenDrawnLongBeforeTheBuildEnds() {
        val metrics = ArrayList<VitroMetrics>()
        val drawn = ArrayList<Int>()
        val vv = vitroView(dashboard("heavy" to 80), sliced = true, metrics = metrics, beforeLoad = { it.onFirstScreenDrawn = { i -> drawn += i } })
        assertTrue(vv.buildInProgress)
        assertEquals("not before its frames have been drawn", emptyList<Int>(), drawn)
        // The first chunk runs once the first screen has been drawn twice ([BuildScheduler.postSlice]).
        chunk()
        assertEquals(listOf(0), drawn)
        assertTrue("the build goes on", vv.buildInProgress)
        assertTrue("and has reported nothing yet", metrics.isEmpty())
        drain(vv)
        assertEquals("once per build", listOf(0), drawn)
        assertEquals(1, metrics.size)
        // A view built in one pass (a short one) is ready at once: its metrics say so, nothing else.
        drawn.clear()
        vitroView(dashboard("light" to 2), sliced = true, beforeLoad = { it.onFirstScreenDrawn = { i -> drawn += i } })
        assertEquals(emptyList<Int>(), drawn)
    }

    @Test
    fun whileClarityOpensAViewItsBuildIsSplit() {
        // Clarity's split ([BuildSplit]) on a clock that moves 1 ms per look: the first pass, each chunk's make and
        // place, each card type's own time, and the view's measure and layout passes.
        var t = 0L
        val split = dev.glassworks.engine.vitro.clarity.BuildSplit { t += 1_000_000; t }
        val vv = vitroView(dashboard("heavy" to 80), sliced = true, beforeLoad = { it.buildSplit = split })
        drain(vv)
        vv.measure(View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 1440, 720)
        val j = split.toJson()
        assertTrue(j.getDouble("first_pass_ms") > 0)
        assertTrue("below the first screen, in chunks", j.getInt("chunks") > 1)
        assertTrue(j.getDouble("chunk_make_ms") > j.getDouble("chunk_place_ms"))
        assertEquals("every card is a markdown card, and counts once", 80, j.getJSONObject("cards").getJSONObject("markdown").getInt("n"))
        assertTrue(j.getJSONObject("measure").getInt("passes") >= 1)
        assertTrue(j.getJSONObject("layout").getInt("passes") >= 1)
    }

    @Test
    fun onceClarityLetsGoNothingIsTimed() {
        // A split held for one view's build, then let go (VitroClarity, once the view has settled): the next view's
        // build, its chunks, cards and measure and layout passes run without a look at its clock.
        var looks = 0
        val split = dev.glassworks.engine.vitro.clarity.BuildSplit { looks++; looks * 1_000_000L }
        val vv = vitroView(dashboard("heavy" to 80, "light" to 80), sliced = true, beforeLoad = { it.buildSplit = split })
        drain(vv)
        assertTrue("timed while held", looks > 0)
        val chunks = split.chunks
        vv.buildSplit = null
        val before = looks
        assertTrue(vv.openViewAsTab("light"))
        drain(vv)
        vv.measure(View.MeasureSpec.makeMeasureSpec(1440, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY))
        vv.layout(0, 0, 1440, 720)
        assertTrue("the second view was built in chunks", vv.scheduler.chunksRun > chunks)
        assertEquals("not one look at the clock once let go", before, looks)
        assertEquals(chunks, split.chunks)
    }

    @Test
    fun theFinishedViewIsTheOneABuildInOneGoMakes() {
        val config = dashboard("heavy" to 80)
        val once = vitroView(config, sliced = false)
        assertFalse("Robolectric's clock stands still: one pass", once.buildInProgress)
        val oneShot = layoutDump(once)
        assertTrue("every card and its insides, laid out", oneShot.size > 160)
        assertTrue("cards stacked down the columns", oneShot.map { it.split(' ')[2] }.distinct().size > 10)

        val sliced = vitroView(config, sliced = true)
        assertTrue(sliced.buildInProgress)
        repeat(30) { chunk() }
        assertFalse(sliced.buildInProgress)
        assertEquals(oneShot, layoutDump(sliced))
        assertEquals(80, attached(columns(sliced)).sum())
    }

    @Test
    fun aViewSwitchStopsTheBuildAndAddsNoCardToTheViewLeft() {
        val metrics = ArrayList<VitroMetrics>()
        val vv = vitroView(dashboard("heavy" to 80, "light" to 2), sliced = true, metrics = metrics)
        val heavyRow = columns(vv)
        val heavyTree = vv.currentScroll()!!
        val firstPass = attached(heavyRow).sum()
        assertTrue(firstPass < 80)

        assertTrue(vv.navigateToView("light"))
        assertFalse("the light view is built in one pass, and the heavy build stopped", vv.buildInProgress)
        assertTrue("no chunk waits", queued.isEmpty())
        repeat(10) { chunk() }
        assertEquals("no card added to the view left", firstPass, attached(heavyRow).sum())
        assertNull("its half-built tree is gone", heavyTree.parent)
        assertEquals(listOf("LIGHT"), metrics.map { it.viewTitle })

        // Back to it: built again from the start, all of it.
        assertTrue(vv.navigateToView("heavy"))
        assertTrue(vv.buildInProgress)
        repeat(30) { chunk() }
        assertFalse(vv.buildInProgress)
        assertEquals(80, attached(columns(vv)).sum())
        assertEquals(listOf("LIGHT", "HEAVY"), metrics.map { it.viewTitle })
    }

    @Test
    fun aRebuildOfTheSameViewStartsAgainAndTheTabShownAgainKeepsBuilding() {
        val metrics = ArrayList<VitroMetrics>()
        val vv = vitroView(dashboard("heavy" to 80), sliced = true, metrics = metrics)
        chunk()
        assertTrue("still building after a chunk", vv.buildInProgress)
        // The same tab again, not a rebuild: the build goes on.
        assertTrue(vv.navigateToView("heavy"))
        assertTrue("the same tab again keeps building", vv.buildInProgress)
        assertTrue("nothing reported for a view still adding its cards", metrics.isEmpty())
        // A new config (a lovelace_updated): the build starts over, and only the new one finishes.
        vv.setDashboard(LovelaceParser.parseDashboard(JSONObject(dashboard("heavy" to 60))), null)
        repeat(30) { chunk() }
        assertFalse("the new build finished", vv.buildInProgress)
        assertEquals(60, attached(columns(vv)).sum())
        assertEquals(1, metrics.size)
    }

    @Test
    fun aPageThatGoesStopsTheBuild() {
        val vv = vitroView(dashboard("heavy" to 80), sliced = true)
        val row = columns(vv)
        val firstPass = attached(row).sum()
        vv.closeIslands()
        assertFalse(vv.buildInProgress)
        assertTrue("no chunk waits", queued.isEmpty())
        repeat(10) { chunk() }
        assertEquals(firstPass, attached(row).sum())
    }

    // #947's rules hold for cards a later chunk adds: a card holding an island (a browser's SurfaceView, blank under a
    // layer) never gets a layer, and an island attaches into a tree already on screen, where it lifts any layer above it.
    @Test
    fun cardsALaterChunkAddsKeepTheIslandLayerRules() {
        val cards = cards("heavy", 60).apply {
            put(JSONObject("""{"type": "iframe", "url": "https://example.com/", "aspect_ratio": "60%"}"""))
            put(JSONObject("""{"type": "vertical-stack", "cards": [{"type": "iframe", "url": "https://example.com/", "aspect_ratio": "60%"}]}"""))
            put(JSONObject().put("type", "markdown").put("content", "Last"))
        }
        val config = JSONObject().put("views", JSONArray().put(JSONObject().put("path", "heavy").put("cards", cards))).toString()
        val vv = vitroView(config, sliced = true, layers = LayerPool.CardLayers.ALL)
        assertTrue("no island in the first pass: they're below the first screen", all(vv).filterIsInstance<IframeCardView>().isEmpty())
        repeat(20) { chunk() }
        assertFalse(vv.buildInProgress)
        val islands = all(vv).filterIsInstance<IframeCardView>()
        assertEquals(2, islands.size)
        for (island in islands) {
            assertTrue("added to a tree on screen", island.isAttachedToWindow)
            generateSequence(island as View) { it.parent as? View }.takeWhile { it !== vv }.forEach {
                assertEquals("no layer on ${it.javaClass.simpleName} around an island", View.LAYER_TYPE_NONE, it.layerType)
            }
        }
        val last = all(vv).filterIsInstance<MarkdownCardView>()
            .single { card -> all(card).filterIsInstance<TextView>().any { it.text.toString() == "Last" } }
        assertTrue(
            "the last chunk's own card keeps its layer",
            generateSequence(last as View) { it.parent as? View }.takeWhile { it !== vv }.any { it.layerType == View.LAYER_TYPE_HARDWARE },
        )
    }

    // #960's budget holds across chunks: the cards a later chunk adds claim their layers from the view's one budget, as
    // they're laid out, after the first screen's (laid out first), and the view's layers never pass the limit.
    @Test
    fun cardsALaterChunkAddsCountAgainstTheViewsLayerBudget() {
        val big = JSONObject().put("type", "markdown").put("content", "# Big\n\nA\n\nB\n\nC\n\nD\n\nE\n\nF\n\nG\n\nH\n\nI")
        val config = JSONObject().put("views", JSONArray().put(JSONObject().put("path", "heavy").put("cards", JSONArray().apply { repeat(80) { put(big) } }))).toString()
        for (mode in LayerPool.CardLayers.values()) {
            val vv = vitroView(config, sliced = true, layers = mode)
            layOut(vv)
            val firstScreen = cardViews(columns(vv)).toSet()
            assertTrue("$mode: a first screen, then chunks", vv.buildInProgress && firstScreen.size < 80)
            drain(vv) { layOut(vv) }
            val cards = cardViews(columns(vv))
            assertEquals(80, cards.size)
            assertTrue("$mode: every card is big", cards.all { LayerPool.isBigCard(it.width, it.height, 1440, 720) })
            val layered = cards.filter { it.layerType == View.LAYER_TYPE_HARDWARE }
            val limit = if (mode == LayerPool.CardLayers.BIG) LayerPool.BIG_LAYER_BUDGET_BYTES else 1440L * 720 * LayerPool.HWUI_CACHE_BYTES_PER_PIXEL / 2
            val used = layered.sumOf { LayerPool.layerBytes(it.width, it.height) }
            assertTrue("$mode: $used bytes of layers within $limit", used <= limit)
            assertTrue("$mode: not every card has one", layered.size < cards.size)
            assertTrue("$mode: the next card wouldn't have fit", used + LayerPool.layerBytes(cards[0].width, cards[0].height) > limit)
            // Laid out first, the first screen's cards claimed first: every one of them that the budget allows has its
            // layer before any card a chunk added.
            val firstLayered = firstScreen.count { it.layerType == View.LAYER_TYPE_HARDWARE }
            val firstFit = (limit / LayerPool.layerBytes(cards[0].width, cards[0].height)).toInt().coerceAtMost(firstScreen.size)
            assertEquals("$mode: the first screen's cards hold the first layers", firstFit, firstLayered)
        }
    }

    // A card below the first screen is never built apart from its view (Greptile on #950): a live camera there is made
    // and attached in the first pass, in its place, so a build dropped before its chunks takes everything that card
    // opened with the view. Here a stack holding the camera and an iframe island, dropped by a view switch: the
    // island's page closes and nothing follows the camera's entity any more, as for any card of a dropped view.
    @Test
    fun aBuildDroppedBeforeItsChunksReleasesWhatItsCardsOpened() {
        val camera = JSONObject().put("type", "picture-entity").put("entity", "camera.porch").put("camera_view", "live")
        val iframe = JSONObject().put("type", "iframe").put("url", "https://example.com/").put("aspect_ratio", "60%")
        val stack = JSONObject().put("type", "vertical-stack").put("cards", JSONArray().put(camera).put(iframe))
        val heavy = cards("heavy", 60).put(stack).apply { for (i in 0 until 10) put(JSONObject().put("type", "markdown").put("content", "after $i")) }
        val config = JSONObject().put("views", JSONArray()
            .put(JSONObject().put("path", "heavy").put("title", "HEAVY").put("cards", heavy))
            .put(JSONObject().put("path", "light").put("title", "LIGHT").put("cards", cards("light", 2)))).toString()
        val store = EntityStore()
        val server = dev.glassworks.engine.vitro.island.VitroIslandServer(session = { FakeHaServer.BASE to FakeHaServer.TOKEN })
        val pages = ArrayList<RecordingPage>()
        try {
            val vv = vitroView(config, sliced = true, store = store, islands = server to { _ -> RecordingPage(activity).also { pages += it } })
            assertTrue("the rest of the view waits for its chunks", vv.buildInProgress && queued.isNotEmpty())
            assertEquals("the iframe's page is open, with the view's first pass", 1, pages.size)
            assertTrue("the camera follows its entity", store.listenerCount("camera.porch") > 0)

            assertTrue(vv.navigateToView("light"))
            ShadowLooper.idleMainLooper()
            assertFalse(vv.buildInProgress)
            assertTrue("no island page is left open", pages.all { it.closed })
            assertEquals("nothing follows the camera any more", 0, store.listenerCount("camera.porch"))
        } finally {
            server.stop()
        }
    }

    // A card whose own build ends the build (a re-entrant render) leaves the cards its chunk made unplaced: never
    // attached, so never detached. What they listen to from their build (a conditional's condition) ends with them.
    @Test
    fun aChunkACardsBuildCutShortLeavesNoListenerBehind() {
        val store = EntityStore()
        store.putLocal(dev.glassworks.engine.vitro.data.EntityState("input_boolean.guest", "on", emptyMap()))
        val conditional = JSONObject().put("type", "markdown").put("content", "guests")
            .put("visibility", JSONArray().put(JSONObject().put("condition", "state").put("entity", "input_boolean.guest").put("state", "on")))
        val heavy = cards("heavy", 60).put(conditional).apply { for (i in 0 until 10) put(JSONObject().put("type", "markdown").put("content", "after $i")) }
        val config = JSONObject().put("views", JSONArray()
            .put(JSONObject().put("path", "heavy").put("title", "HEAVY").put("cards", heavy))
            .put(JSONObject().put("path", "light").put("title", "LIGHT").put("cards", cards("light", 2)))).toString()
        var page: VitroView? = null
        var cut = false
        // The conditional's first check asks for HA's user: there, the build is ended by a switch to another view.
        val vv = vitroView(config, sliced = true, store = store, beforeLoad = { page = it }, haUser = {
            val v = page
            if (!cut && v != null && v.buildInProgress) {
                cut = true
                v.navigateToView("light")
            }
            JSONObject()
        })
        assertTrue("the conditional waits for a chunk", vv.buildInProgress && !cut)
        assertEquals("not made yet", 0, store.listenerCount("input_boolean.guest"))
        while (!cut && queued.isNotEmpty()) chunk()
        assertTrue("the conditional's build ended the build", cut)
        ShadowLooper.idleMainLooper()
        assertFalse(vv.buildInProgress)
        assertEquals("nothing follows the condition of the card never placed", 0, store.listenerCount("input_boolean.guest"))
    }

    // A card hidden now takes no room on the first screen (Greptile on #950): conditionals whose conditions don't hold,
    // at the top of every column, mustn't push the visible cards under them out of the first pass. Their columns stay
    // where HA's placement puts them.
    @Test
    fun cardsHiddenNowDontPushTheVisibleOnesOutOfTheFirstScreen() {
        val rows = JSONArray().apply { for (i in 0 until 10) put("sensor.row_$i") }
        val hidden = JSONObject().put("type", "conditional")
            .put("conditions", JSONArray().put(JSONObject().put("condition", "state").put("entity", "switch.away").put("state", "on")))
            .put("card", JSONObject().put("type", "entities").put("entities", rows))
        val cards = JSONArray().apply {
            repeat(20) { put(hidden) }
            for (i in 0 until 40) put(JSONObject().put("type", "markdown").put("content", "visible $i" + "\n\nline".repeat(i % 3)))
        }
        val config = JSONObject().put("views", JSONArray().put(JSONObject().put("path", "home").put("cards", cards))).toString()
        fun store() = EntityStore().apply { putLocal(dev.glassworks.engine.vitro.data.EntityState("switch.away", "off", emptyMap())) }

        // The visible cards a build in one go puts on the first screen.
        val once = vitroView(config, sliced = false, store = store())
        layOut(once)
        val onFirstScreen = cardViews(columns(once)).filter { it.visibility == View.VISIBLE && (it.parent as View).top + it.top < 720 }
            .map(::nameOf).toSet()
        assertTrue("visible cards on the first screen: $onFirstScreen", onFirstScreen.size >= 8)

        val vv = vitroView(config, sliced = true, store = store())
        assertTrue("the rest waits for its chunks", vv.buildInProgress)
        val first = cardViews(columns(vv)).filter { it.visibility == View.VISIBLE }.map(::nameOf).toSet()
        assertTrue("every visible card of the first screen, at once: missing ${onFirstScreen - first}", first.containsAll(onFirstScreen))
        repeat(30) { chunk() }
        assertFalse(vv.buildInProgress)
        assertEquals("the columns are HA's, hidden cards and all", layoutDump(once), layoutDump(vv))
    }

    // A chunk's budget is what's left of FRAME_TARGET_MS after the frame before it: a long frame (30 ms) leaves a
    // chunk 14 ms, fewer cards than a short one (2 ms: the whole 24 ms), and a very long one (60 ms) still leaves 8.
    @Test
    fun aChunkTakesWhatTheFrameBeforeItLeft() {
        val vv = vitroView(dashboard("heavy" to 120), sliced = true)
        layOut(vv)
        chunk()
        val sizes = ArrayList<Int>()
        vv.scheduler.onChunk = { sizes += it.size }
        var now = 0L
        val clock = vv.scheduler.sliceClock
        vv.scheduler.sliceClock = { clock().also { now = it } }
        fun after(frameMs: Long) {
            vv.scheduler.sliceClock()
            vv.scheduler.frameWorkStartedAt = now - frameMs
            chunk()
        }
        after(2)
        after(30)
        after(60)
        vv.scheduler.frameWorkStartedAt = -1L
        chunk()
        assertEquals(4, sizes.size)
        val (short, long, veryLong, unknown) = sizes
        assertTrue("a long frame leaves fewer cards: $sizes", long < short)
        assertTrue("a very long one still makes some: $sizes", veryLong in 1..long)
        assertEquals("no frame known: the whole budget, as a short one", short, unknown)
    }

    @Test
    fun repeatedSlowTraversalsDoNotForceOneLayoutPerCard() {
        val config = dashboard("heavy" to 100)
        val expected = layoutDump(vitroView(config, sliced = false))
        val vv = vitroView(config, sliced = true)
        layOut(vv)
        val remaining = vv.scheduler.building!!.steps.size
        val sizes = ArrayList<Int>()
        vv.scheduler.onChunk = { sizes += it.size }
        // Each card costs 10 ms on this clock. Layout and draw alone take 60 ms, so shaving a
        // chunk down to 8 ms buys no on-time frame and makes every card pay for a traversal.
        var now = 100L
        vv.scheduler.sliceClock = { now += 10; now }
        while (vv.buildInProgress && sizes.size <= remaining) {
            assertTrue("a build in progress has its next chunk waiting", queued.isNotEmpty())
            vv.scheduler.frameWorkStartedAt = now - 50
            chunk()
            layOut(vv)
        }
        assertFalse(vv.buildInProgress)
        assertEquals(remaining, sizes.sum())
        assertEquals("an isolated slow frame keeps the short budget", 1, sizes.first())
        assertTrue("bounded chunks: $sizes", sizes.all { it in 1..2 })
        assertTrue("$remaining cards needed ${sizes.size} attachment passes", sizes.size <= 1 + remaining / 2)
        assertEquals(expected, layoutDump(vv))
    }

    @Test
    fun aCancelledChunkCannotSpendTheNewBuildsFrameBudget() {
        val view = vitroView(dashboard("heavy" to 80, "next" to 80), sliced = true)
        val scheduler = view.scheduler
        val old = queued.first()
        assertTrue(view.navigateToView("next"))
        val next = checkNotNull(scheduler.building)
        scheduler.sliceClock = { 100L }
        scheduler.frameWorkStartedAt = 40L
        // Simulate a late delivery after cancellation. The new build still gets its first slow frame.
        old.run()
        assertEquals(8L, scheduler.restBudget(next))
        scheduler.frameWorkStartedAt = 40L
        assertEquals(16L, scheduler.restBudget(next))
    }

    @Test
    fun aFastFrameEndsTheRunOfSlowTraversals() {
        val view = vitroView(dashboard("heavy" to 80), sliced = true)
        val scheduler = view.scheduler
        val build = checkNotNull(scheduler.building)
        scheduler.sliceClock = { 100L }
        fun budget(frameMs: Long): Long {
            scheduler.frameWorkStartedAt = 100L - frameMs
            return scheduler.restBudget(build)
        }
        assertEquals(listOf(8L, 16L, 24L, 8L), listOf(60L, 60L, 2L, 60L).map(::budget))
    }

    // A chunk's cards fill their empty slots, and the next frame measures and lays out those alone: the cards already
    // in the columns keep their place and size, and nothing measures or lays them out again (on the S1 a frame had laid
    // the whole dashboard out). Their columns are the ones that grow.
    @Test
    fun aChunkLaysOutOnlyTheCardsItPlaced() = eachChunkLaysOutOnlyItsCards()

    // With the fonts' own metrics two paragraphs are 92.8 px, so in a column of them every card from the third is drawn off
    // the whole px the column's own layout puts it at, and moved there (#3244). Only its wrapper is: the card in it stays.
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test
    fun aChunkLaysOutOnlyTheCardsItPlacedUnderCardsAFractionOfAPxTall() {
        val same = JSONArray().apply { repeat(80) { put(JSONObject().put("type", "markdown").put("content", "same $it\n\nline")) } }
        val heavy = JSONObject().put("views", JSONArray().put(JSONObject().put("path", "heavy").put("title", "HEAVY").put("cards", same))).toString()
        eachChunkLaysOutOnlyItsCards(heavy) { row ->
            val column = (row.getChildAt(0) as ViewGroup).let { c -> (0 until c.childCount).map(c::getChildAt).filter { !isSlot(it) } }
            val exact = column.map { dev.glassworks.engine.vitro.ui.ExactHeight.of(it, it.measuredHeight) }
            assertEquals("each card's height", List(column.size) { 92.8 }, exact.map { Math.round(it * 1000) / 1000.0 })
            val gap = column[1].top - column[0].bottom
            assertEquals("the last one's top", Math.floor(column[0].top + (column.size - 1) * (92.8 + gap) + 0.5).toInt(), column.last().top)
        }
    }

    private fun eachChunkLaysOutOnlyItsCards(dashboard: String = dashboard("heavy" to 80), atTheEnd: (MasonryColumnsLayout) -> Unit = {}) {
        val vv = vitroView(dashboard, sliced = true)
        val row = columns(vv)
        layOut(vv)
        chunk()
        layOut(vv)
        var counts = emptyMap<dev.glassworks.engine.vitro.ui.CardSurface, Pair<Int, Int>>()
        fun count() { counts = cardViews(row).filterIsInstance<dev.glassworks.engine.vitro.ui.CardSurface>().associateWith { it.measures to it.layouts } }
        count()
        drain(vv) {
            layOut(vv)
            val again = counts.keys.filter { (it.measures to it.layouts) != counts.getValue(it) }
            assertTrue("measured or laid out again: ${again.map(::nameOf)}", again.isEmpty())
            count()
        }
        assertFalse(vv.buildInProgress)
        assertEquals(80, attached(row).sum())
        atTheEnd(row)
    }

    // A card a chunk made is in its column at once, inside the view's tree: a build dropped then (a view switch)
    // releases its island's page and its subscriptions with the rest of the view.
    @Test
    fun aDroppedBuildReleasesWhatItsChunksCardsOpened() {
        val iframe = JSONObject().put("type", "iframe").put("url", "https://example.com/").put("aspect_ratio", "60%")
        val tile = JSONObject().put("type", "tile").put("entity", "light.porch")
        val heavy = cards("heavy", 60).put(iframe).put(tile).apply { for (i in 0 until 10) put(JSONObject().put("type", "markdown").put("content", "after $i")) }
        val config = JSONObject().put("views", JSONArray()
            .put(JSONObject().put("path", "heavy").put("title", "HEAVY").put("cards", heavy))
            .put(JSONObject().put("path", "light").put("title", "LIGHT").put("cards", cards("light", 2)))).toString()
        val store = EntityStore()
        val server = dev.glassworks.engine.vitro.island.VitroIslandServer(session = { FakeHaServer.BASE to FakeHaServer.TOKEN })
        val pages = ArrayList<RecordingPage>()
        try {
            val vv = vitroView(config, sliced = true, store = store, islands = server to { _ -> RecordingPage(activity).also { pages += it } })
            while (vv.buildInProgress && pages.isEmpty() && queued.isNotEmpty()) chunk()
            assertEquals("the iframe was made in a chunk", 1, pages.size)
            assertTrue(vv.buildInProgress)
            assertTrue("in its column", all(vv).filterIsInstance<IframeCardView>().single().isAttachedToWindow)
            while (vv.buildInProgress && store.listenerCount("light.porch") == 0 && queued.isNotEmpty()) chunk()
            assertTrue("the tile, made in a chunk too, follows its entity", vv.buildInProgress && store.listenerCount("light.porch") > 0)

            assertTrue(vv.navigateToView("light"))
            ShadowLooper.idleMainLooper()
            assertTrue("no island page is left open", pages.all { it.closed })
            assertEquals("nothing follows the tile's entity any more", 0, store.listenerCount("light.porch"))
        } finally {
            server.stop()
        }
    }

    @Test
    fun clarityRestartBeforeVsyncDoesNotLeaveTwoCallbacks() {
        val store = EntityStore()
        val view = vitroView(dashboard("light" to 2), sliced = false, store = store)
        val probe = VitroClarity("http://homeassistant.local", view, store, "light")
        ShadowChoreographer.setPaused(true)
        try {
            ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
            // Do all three on the same turn. A queued callback can otherwise fire and clear its flag
            // while the worker is getting to clock sync, even if stopTicks forgot to cancel it.
            ReflectionHelpers.callInstanceMethod<Unit>(probe, "startTicks")
            ReflectionHelpers.callInstanceMethod<Unit>(probe, "stopTicks")
            assertFalse(ReflectionHelpers.getField<Boolean>(probe, "frameCallbackPosted"))
            ReflectionHelpers.callInstanceMethod<Unit>(probe, "startTicks")
            ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
            val frames = ReflectionHelpers.getField<List<Double>>(probe, "frames")
            assertTrue("sampling resumed", frames.isNotEmpty())
            assertEquals("one sample per vsync", frames.distinct().size, frames.size)
        } finally {
            ShadowChoreographer.setPaused(false)
            probe.stop()
            ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
        }
    }

    @Test
    fun clarityStopsSamplingFramesWhileWaitingForTheNextMeasurement() {
        val store = EntityStore()
        val waiting = CountDownLatch(1)
        val release = CountDownLatch(1)
        val updating = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val lines = CopyOnWriteArrayList<String>()
        val config = """{"VIEWS":["start","light","heavy"],"HEAD_CARDS":1,"PROTOCOL":1,"CLARITY":1,
            "HEAD_ENTITIES":{},"LIVE":{"updatesPerS":5,"flipEveryMs":1000},
            "DIALOG":{"entities":[],"beforeMs":100},"PHASES":{"freeWindowMs":16,"stillAfterUsableMs":0,"scrollRoomScreens":1}}"""
        val command = """{"nonce":"open","view":"heavy","swipes":0,"dialogs":0}"""
        val http = ClarityHttp { url, _ ->
            when {
                url.endsWith("/config.json") -> 200 to config
                "/next?" in url -> 200 to command
                url.endsWith("/time") -> {
                    waiting.countDown()
                    release.await(10, TimeUnit.SECONDS)
                    204 to null
                }
                "/live?" in url -> {
                    updating.countDown()
                    finish.await(10, TimeUnit.SECONDS)
                    200 to """{"gen":1}"""
                }
                else -> 204 to null
            }
        }
        ShadowChoreographer.setPaused(true)
        try {
            ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
            val view = vitroView(dashboard("light" to 2, "heavy" to 80), sliced = true, store = store) { v ->
                harness = VitroClarity("http://homeassistant.local", v, store, "light", transport = http, log = { lines += it })
                v.attachClarity(harness)
            }
            harness.start()
            // The clock sync waits for the fake after the open's blocking span, before the update window.
            // Keep the next chunk queued, so the view is still building with a stable first screen.
            fun advanceTo(stage: CountDownLatch) {
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
                while (!stage.await(2, TimeUnit.MILLISECONDS) && System.nanoTime() < deadline && harness.workerAlive) {
                    ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
                }
                assertEquals(lines.toString(), 0L, stage.count)
            }
            advanceTo(waiting)
            assertTrue(view.buildInProgress)
            val frames = ReflectionHelpers.getField<List<Double>>(harness, "frames")
            assertTrue("the open was sampled", frames.size >= 2)
            assertFalse("no callback pending during clock sync", ReflectionHelpers.getField<Boolean>(harness, "frameCallbackPosted"))
            val atRest = frames.size
            repeat(60) { ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS) }
            assertEquals("no frame samples between measurements", 0, frames.size - atRest)

            release.countDown()
            advanceTo(updating)
            val resumed = frames.size
            repeat(3) { ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS) }
            assertEquals("one sample per update frame", 3, frames.size - resumed)
        } finally {
            ShadowChoreographer.setPaused(false)
            if (::harness.isInitialized) harness.stop()
            release.countDown()
            finish.countDown()
            ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
        }
    }

    // One chunk a frame, each after its frame has drawn: a chunk is an ordinary message, which a pending frame's
    // barrier holds back, posted from a frame callback. Sent asynchronously, chunks passed the barrier and starved the
    // frames (on the S1, only 39 of 106 chunks back to back had a frame between them).
    @Test
    fun everyChunkWaitsForAFrame() {
        // The real scheduler, watched: each chunk notes that it ran, and asks to hear of the next frame; the next chunk
        // must find that a frame came between.
        var framed = true
        var chunks = 0
        var withoutFrame = 0
        val vv = vitroView(dashboard("heavy" to 80), sliced = true, realScheduler = true) { v ->
            val real = v.scheduler.postSlice
            v.scheduler.postSlice = { task, afterFrames ->
                real(Runnable {
                    chunks++
                    if (!framed) withoutFrame++
                    framed = false
                    android.view.Choreographer.getInstance().postFrameCallback { framed = true }
                    task.run()
                }, afterFrames)
            }
        }
        assertFalse("a chunk is an ordinary message", vv.scheduler.chunkMessage(Runnable {}).isAsynchronous)
        assertTrue(vv.buildInProgress)
        var guard = 0
        while (vv.buildInProgress && guard++ < 500) ShadowLooper.idleMainLooper(16, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertFalse(vv.buildInProgress)
        assertTrue("several chunks: $chunks", chunks >= 4)
        assertEquals("every chunk came after a frame", 0, withoutFrame)
        assertEquals(80, attached(columns(vv)).sum())
    }

    /** [test] with a frame that takes its 16 ms: else each one that's asked for comes at once, and many of them in one step. */
    private fun withFrames(test: ((Int) -> Unit) -> Unit) {
        activity.window
        ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
        ShadowChoreographer.setPaused(true)
        try {
            test { n -> repeat(n) { ShadowLooper.idleMainLooper(16, java.util.concurrent.TimeUnit.MILLISECONDS) } }
        } finally {
            ShadowChoreographer.setPaused(false)
        }
    }

    private fun built(vv: VitroView, frames: (Int) -> Unit, each: () -> Unit = {}) {
        var guard = 0
        while (vv.buildInProgress && guard++ < 500) { frames(1); each() }
        assertFalse("the build ends", vv.buildInProgress)
    }

    /** A graph's turn ([dev.glassworks.engine.vitro.ui.GraphTurns]) and a build share the frames: the build first, never two asked for at once. */
    @Test
    fun aGraphsTurnWaitsForTheBuildAndTheyAskForOneFrameAtATime() = withFrames { frames ->
        var asked = 0
        var most = 0
        val log = ArrayList<String>()
        val vv = vitroView(dashboard("heavy" to 80), sliced = true, realScheduler = true) { v ->
            val real = v.scheduler.postFrame
            v.scheduler.postFrame = { asked++; real(it) }
            v.scheduler.onChunk = { log += "chunk" }
        }
        assertTrue(vv.buildInProgress)
        asked = 0
        vv.scheduler.afterFrame { log += "graph" }
        assertEquals("the build has asked already", 0, asked)
        built(vv, frames) {
            most = maxOf(most, asked)
            asked = 0
        }
        assertEquals("one a frame, for the last chunk's too", 1, most)
        assertTrue("chunks: $log", log.size > 3 && log.all { it == "chunk" })
        frames(3)
        assertEquals("after the last chunk, once", listOf("graph"), log.filter { it != "chunk" })
        asked = 0
        frames(3)
        assertEquals("nothing at rest", 0, asked)
    }

    /** A graph's frame is asked for as a view starts to be built: the build goes first. And a graph that goes has no turn any more. */
    @Test
    fun aBuildThatStartsGoesBeforeAWaitingGraphAndOneThatsGoneIsntDrawn() = withFrames { frames ->
        val vv = vitroView(dashboard("small" to 2, "heavy" to 80), sliced = true, realScheduler = true)
        built(vv, frames)
        frames(3)
        val turns = vv.session!!.graphTurns
        val (a, b) = List(2) { View(activity).also(turns::join) }
        val drawn = ArrayList<String>()
        turns.ask(a) { drawn += "a" }
        assertEquals("at rest at once", listOf("a"), drawn)
        turns.ask(a) { drawn += "a again" }
        turns.ask(b) { drawn += "b" }
        vv.navigateToView("heavy")
        assertTrue(vv.buildInProgress)
        assertTrue(turns.leave(b))
        built(vv, frames) { if (vv.buildInProgress) assertEquals("not while a view is built", 1, drawn.size) }
        frames(4)
        assertEquals("the one that's still there", listOf("a", "a again"), drawn)
        turns.ask(a) { drawn += "a" }
        turns.ask(a) { drawn += "gone" }
        turns.leave(a)
        frames(4)
        assertEquals(listOf("a", "a again", "a"), drawn)
    }

    /** The graph's frame has come, and its message is on its way behind it, as a view starts to be built: the build goes first all the same. */
    @Test
    fun aBuildThatStartsInAGraphsFrameGoesFirstToo() = withFrames { frames ->
        val vv = vitroView(dashboard("small" to 2, "heavy" to 80), sliced = true, realScheduler = true)
        built(vv, frames)
        frames(3)
        val real = vv.scheduler.postFrame
        vv.scheduler.postFrame = { frame ->
            vv.scheduler.postFrame = real
            real(android.view.Choreographer.FrameCallback { at ->
                frame.doFrame(at)
                vv.navigateToView("heavy")
            })
        }
        val whileBuilt = ArrayList<Boolean>()
        vv.scheduler.afterFrame { whileBuilt += vv.buildInProgress }
        frames(1)
        assertTrue("the view is being built", vv.buildInProgress)
        built(vv, frames)
        frames(3)
        assertEquals("once, after the last chunk", listOf(false), whileBuilt)
    }

    // A card that takes long to make starts a chunk: after other cards it would run their budget over.
    @Test
    fun aHeavyCardStartsAChunk() {
        val rows = JSONArray().apply { for (i in 0 until 12) put("sensor.row_$i") }
        val heavy = cards("heavy", 70).apply {
            for (i in 0 until 6) put(JSONObject().put("type", "entities").put("title", "Rows $i").put("entities", rows))
            for (i in 0 until 6) put(JSONObject().put("type", "markdown").put("content", "after $i"))
        }
        val config = JSONObject().put("views", JSONArray().put(JSONObject().put("path", "heavy").put("cards", heavy))).toString()
        val vv = vitroView(config, sliced = true)
        var checked = 0
        vv.scheduler.onChunk = { made ->
            val heavyAt = made.indices.filter { made[it] is dev.glassworks.engine.vitro.cards.EntitiesCardView }
            // A big entities card is the first card of its chunk, and the only big one in it.
            assertTrue("chunk ${made.map { it.javaClass.simpleName }}", heavyAt.isEmpty() || heavyAt == listOf(0))
            checked += heavyAt.size
        }
        drain(vv)
        assertTrue("several big entities cards were made in chunks: $checked", checked >= 3)
        assertFalse(vv.buildInProgress)
    }

    // A card a chunk made is shown as below the fold of a view built in one go, and what it decides from being shown
    // holds (Greptile on #950: a GONE stage the cards once waited in told a clock it was hidden, and their move, which
    // dispatches no visibility change, left it stopped). Below the band culling draws, its timer waits, and it catches
    // up as it comes back: never left stopped.
    @Test
    fun aDeferredClockKeepsTickingOnceItsInItsColumn() {
        // Drive the clock from VitroClock rather than wall time: comparing against a hardcoded 13:37 UTC instant
        // collides twice a day at 01:37 / 13:37 UTC (#2224).
        val t0 = 978_356_220_000L
        VitroClock.freeze(t0)
        try {
            val heavy = cards("heavy", 60).put(JSONObject().put("type", "clock").put("clock_size", "small"))
                .apply { for (i in 0 until 10) put(JSONObject().put("type", "markdown").put("content", "after $i")) }
            val config = JSONObject().put("views", JSONArray().put(JSONObject().put("path", "heavy").put("cards", heavy))).toString()
            val vv = vitroView(config, sliced = true)
            assertTrue("the clock is below the first screen", all(vv).none { it is dev.glassworks.engine.vitro.cards.ClockCardView })
            drain(vv)
            assertFalse(vv.buildInProgress)
            val clock = all(vv).filterIsInstance<dev.glassworks.engine.vitro.cards.ClockCardView>().single()
            assertTrue("in its column, shown", clock.isShown && clock.parent?.parent is MasonryColumnsLayout)
            layOut(vv)
            val scroll = vv.currentScroll()!!
            val cull = requireNotNull(vv.currentCull())
            cull.update()
            // Far below the first screen, the column doesn't draw it (ViewportCull): its timer waits meanwhile.
            assertTrue("left out below the band", clock.culled)
            val stale = clock.renderedTime
            VitroClock.freeze(t0 + 61 * 60_000L)
            ShadowLooper.idleMainLooper(6, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals("no tick while it's culled", stale, clock.renderedTime)
            // Scrolled to: drawn again, catches up to the new VitroClock time at once, then ticks on.
            val r = android.graphics.Rect(0, 0, clock.width, clock.height)
            scroll.offsetDescendantRectToMyCoords(clock, r)
            scroll.scrollTo(0, r.top)
            cull.update()
            assertFalse("drawn again", clock.culled)
            assertTrue("caught up at once: still $stale", clock.renderedTime != stale)
            val woke = clock.renderedTime
            // Its next tick (5 s apart without seconds).
            VitroClock.freeze(t0 + 122 * 60_000L)
            ShadowLooper.idleMainLooper(6, java.util.concurrent.TimeUnit.SECONDS)
            assertTrue("it ticked: still $woke", clock.renderedTime != woke)
        } finally {
            VitroClock.reset()
        }
    }

    // A camera card of HA's default `auto` view (snapshots) below the first screen: placed, it runs and is shown, off
    // screen there, and on screen once scrolled to, as a card below the fold of a view built in one go.
    @Test
    fun aDeferredCameraCardFollowsBeingShownAndOnScreen() {
        val camera = JSONObject().put("type", "picture-entity").put("entity", "camera.porch")
        val heavy = cards("heavy", 60).put(camera).apply { for (i in 0 until 10) put(JSONObject().put("type", "markdown").put("content", "after $i")) }
        val config = JSONObject().put("views", JSONArray().put(JSONObject().put("path", "heavy").put("cards", heavy))).toString()
        // The panel's window shows, as on the panel: a camera in a hidden window starts nothing.
        val vv = vitroView(config, sliced = true) { showWindow(activity.window.decorView) }
        assertTrue("the camera is below the first screen", all(vv).none { it is dev.glassworks.engine.vitro.cards.PictureCardView })
        drain(vv)
        assertFalse(vv.buildInProgress)
        ShadowLooper.idleMainLooper(100, java.util.concurrent.TimeUnit.MILLISECONDS)
        val card = all(vv).filterIsInstance<dev.glassworks.engine.vitro.cards.PictureCardView>().single()
        val feed = card.feedForTests!!
        val (running, shown, _) = feed.stateForTests
        assertTrue("its snapshots run", running)
        assertTrue("it plays as shown", shown)
        assertFalse("below the fold, off screen", feed.stateForTests.third)
        // Scrolled to it: on screen.
        val scroll = vv.currentScroll()!!
        val r = android.graphics.Rect(0, 0, card.width, card.height)
        scroll.offsetDescendantRectToMyCoords(card, r)
        scroll.scrollTo(0, r.top)
        ShadowLooper.idleMainLooper(100, java.util.concurrent.TimeUnit.MILLISECONDS)
        // What a frame after the scroll dispatches, which Robolectric's window doesn't: the card looks again.
        vv.viewTreeObserver.dispatchOnGlobalLayout()
        assertTrue("scrolled to, on screen", feed.stateForTests.third)
    }

    // A locale change builds the view again where it was scrolled: the scroll follows the content as the chunks add it,
    // however long they take, until it reaches where it was (CodeRabbit on #950: it gave up 5 s after the rebuild).
    @Test
    fun aRebuildInAnotherLanguageScrollsBackAsItsChunksArrive() {
        // Laid out by the window alone, as on a panel (a second layout at another height would move the scroll).
        fun frame() = ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS)
        val vv = vitroView(dashboard("heavy" to 80), sliced = true)
        drain(vv)
        frame()
        val scroll = vv.currentScroll()!!
        scroll.scrollTo(0, 1200)
        assertEquals("scrolled down", 1200, scroll.scrollY)

        vv.setLocale(dev.glassworks.engine.vitro.data.FrontendLocale(language = "de"), "UTC", HaText.version)
        assertTrue("built again, in chunks", vv.buildInProgress)
        val rebuilt = vv.currentScroll()!!
        frame()
        assertTrue("the first screen alone doesn't reach it: ${rebuilt.scrollY}", rebuilt.scrollY < 1200)
        // Two seconds between chunks: the whole build takes longer than the restore's old 5 s.
        drain(vv) {
            frame()
            ShadowLooper.idleMainLooper(2, java.util.concurrent.TimeUnit.SECONDS)
        }
        frame()
        assertEquals("back where it was", 1200, rebuilt.scrollY)
    }

    @Test
    fun negativeCardMarginsCollapseInMasonryColumn() {
        fun gapFor(marginCss: String): Int {
            val catalog = dev.glassworks.engine.vitro.theme.ThemeCatalog(
                defaultTheme = "neg",
                themes = mapOf(
                    "neg" to dev.glassworks.engine.vitro.theme.ThemeCatalog.ThemeDefinition(
                        base = mapOf("masonry-view-card-margin" to marginCss),
                    ),
                ),
            )
            val vv = vitroView(dashboard("home" to 2), sliced = false) { it.setThemes(catalog) }
            ShadowLooper.idleMainLooper()
            val col = all(vv).filterIsInstance<dev.glassworks.engine.vitro.ui.CardColumn>().first { it.childCount >= 2 }
            val first = col.getChildAt(0)
            val second = col.getChildAt(1)
            return second.top - first.bottom
        }
        // CSS 2.2 §8.3.1: bottom 4px + top -8px -> -4px overlap (not +4px gap).
        assertEquals(-4, gapFor("-8px 0 4px"))
        // Both negative: bottom -4px, top -8px -> min(-4, -8) = -8px overlap.
        assertEquals(-8, gapFor("-8px 0 -4px"))
    }
}
