/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.camera.CameraPlayers
import dev.glassworks.engine.vitro.camera.CameraStream
import dev.glassworks.engine.vitro.camera.CameraStreamFactory
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.cards.TileTimerProgress
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.ui.CardColumn
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.IdleViewPreparer
import dev.glassworks.engine.vitro.ui.ImageLoads
import dev.glassworks.engine.vitro.ui.PreparedViewMemory
import dev.glassworks.engine.vitro.ui.ViewportCull
import dev.glassworks.engine.vitro.ui.VitroSession
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.fallbackReason
import dev.glassworks.engine.vitro.ui.readyAhead
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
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
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "w1024dp-h600dp-land-mdpi")
class MasonryPreparationTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private var admin = true
    private var user = "first"
    private val simple = """{"type":"markdown","content":"Hello"}"""
    private val heavy = """{"type":"history-graph","entities":["sensor.value"]}"""

    private fun dashboard(cards: String): DashboardConfig {
        val link = """{"type":"button","tap_action":{"action":"navigate","navigation_path":"/lovelace/next"}}"""
        val page = """{"views":[{"path":"home","cards":[$link]},{"path":"next","cards":[$cards]}]}"""
        return LovelaceParser.parseDashboard(JSONObject(page))
    }

    /** Home links to `room` and `hall`. Two tabs follow, and a subview nothing links to. */
    private fun severalPages(pages: List<String>): DashboardConfig {
        val links = listOf("room", "hall").joinToString { """{"type":"button","tap_action":{"action":"navigate","navigation_path":"/lovelace/$it"}}""" }
        val paths = listOf("tab-a", "tab-b", "room", "hall", "attic")
        val views = paths.mapIndexed { i, path -> """{"path":"$path","subview":${i > 1},"cards":[${pages[i % pages.size]}]}""" }
        return LovelaceParser.parseDashboard(JSONObject("""{"views":[{"path":"home","cards":[$links]},${views.joinToString()}]}"""))
    }

    private fun idle(ms: Long = 3_000) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    @After fun resetProbe() {
        ImageLoads.onStartForTests = null
    }

    private class Opening : View.OnAttachStateChangeListener {
        var attaches = 0
        var detaches = 0
        var subscriptions = 0

        override fun onViewAttachedToWindow(v: View) { attaches++ }
        override fun onViewDetachedFromWindow(v: View) { detaches++ }

        fun reset() {
            attaches = 0
            detaches = 0
            subscriptions = 0
        }
    }

    private inner class Run(val dash: DashboardConfig, val store: EntityStore = EntityStore(), config: JSONObject = JSONObject(), islandBudget: Int? = null) {
        val owner = VitroView(activity, store, Color.BLACK)
        val calls = mutableListOf<String>()
        val work = Opening()
        val frames = ArrayDeque<Runnable>()
        private var clock = 0L
        private val density = activity.resources.displayMetrics.density
        private val width = (1024 * density).roundToInt()
        private val height = (600 * density).roundToInt()
        private val canvas by lazy { Canvas(Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)) }
        private val player = object : CameraStreamFactory {
            override fun create(entityId: String, kind: CameraStreamKind): CameraStream {
                calls += "player"
                error("Unexpected camera player")
            }
        }

        private fun count(name: String): () -> Unit {
            calls += name
            return {}
        }

        init {
            if (islandBudget != null) owner.islands.islandBudget = islandBudget
            owner.currentUserId = { user }
            owner.haOrigin = { FakeHaServer.BASE }
            owner.resourcesList = emptyList()
            owner.idlePreparer.runWarmup = { it() }
            owner.idlePreparer.memoryInfo = {
                IdleViewPreparer.MemorySnapshot(1_024L shl 20, 128L shl 20, 2_048L shl 20, false)
            }
            owner.onWebView = { _, _ -> calls += "web" }
            owner.useTestSession(VitroSession(
                haBase = FakeHaServer.BASE,
                store = store,
                accessToken = { FakeHaServer.TOKEN },
                knownUserId = { user },
                haUser = { JSONObject().put("id", user).put("is_admin", admin) },
                haConfig = { config },
                callService = { _, _, _, _ -> calls += "service" },
                callWs = { _, _ -> calls += "ws" },
                navigate = {},
                openMoreInfo = {},
                fetchHistory = { _, _, _ -> calls += "history" },
                fetchStateHistory = { _, _, _, _, _ -> calls += "state history" },
                subscribeTemplate = { _, _ -> count("template") },
                subscribeWs = { _, _, _ -> count("subscribe") },
                subscribeForecast = { _, _, _ -> count("forecast") },
                watchPage = { count("page") },
                watchEntity = { calls += "entity" },
                watchAllEntities = { calls += "all" },
                watchConnection = { count("connection") },
                watchConfig = { count("config") },
                watchToken = { count("token") },
                watchRegistries = { count("registries") },
                loadDisplay = { calls += "display"; false },
                cameraPlayers = CameraPlayers(CameraStreamKind.values().associateWith { player }),
                openIslandPage = { calls += "island"; null },
                needsFrontend = { _, _, _, _ -> calls += "frontend" },
            ))
            activity.setContentView(owner, FrameLayout.LayoutParams(width, height))
            layout()
            owner.scheduler.sliceClock = { clock += 20L; clock }
            owner.scheduler.postSlice = { task, _ ->
                frames.addLast(task)
                val cancel = { frames.remove(task); Unit }
                cancel
            }
            owner.setDashboard(dash, "home")
            drain()
            calls.clear()
            owner.viewCache.masonryListenerForTests = work
            store.onSubscribeForTests = { work.subscriptions++ }
            ImageLoads.onStartForTests = { calls += "image" }
        }

        fun layout() {
            owner.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
            )
            owner.layout(0, 0, width, height)
        }

        fun draw() {
            layout()
            owner.draw(canvas)
        }

        /** The test window doesn't tell its views by itself that it's visible and laid out. */
        fun seen() {
            val root = activity.window.decorView
            root.dispatchWindowVisibilityChanged(View.VISIBLE)
            root.viewTreeObserver.dispatchOnGlobalLayout()
        }

        fun drain() {
            while (frames.isNotEmpty()) frames.removeFirst().run()
        }

        fun prepare(views: Int = 1) {
            idle()
            repeat(views) {
                drain()
                idle(200)
            }
            assertTrue(
                "prepared views ${owner.viewCache.preparedViews}, route ${owner.fallbackReason(dash.views[1])}, calls $calls",
                1 in owner.viewCache.preparedViews,
            )
            assertFalse(owner.idlePreparer.isScheduled)
            assertNull(owner.scheduler.building)
            for (index in owner.viewCache.preparedViews) {
                assertEquals(PreparedViewMemory(owner).estimateTreeBytes(index), owner.viewCache.preparedBytes[index])
            }
        }

        fun open() {
            owner.navigateToView("next")
            draw()
        }
    }

    private fun fixture(name: String) =
        JSONObject(javaClass.classLoader!!.getResource("clarity/clarity-$name.json")!!.readText())

    @Test fun sevenSamplesDoNoMoreWorkThanTheirSimpleCardsUntilOpening() {
        val views = fixture("lovelace").getJSONArray("views")
        val counts = listOf(22, 20, 48, 48, 112, 48, 112)
        assertEquals(counts.size, views.length())
        for ((i, expected) in counts.withIndex()) {
            val dash = dashboard(views.getJSONObject(i).getJSONArray("cards").join(","))
            val target = dash.views[1]
            val light = target.cards.filter { it.readyAhead() }
            assertEquals("sample $i", expected, light.size)
            val control = dash.copy(views = listOf(dash.views.first(), target.copy(cards = light)))
            fun run(config: DashboardConfig): Run {
                val store = EntityStore()
                store.applyCompressedEvent(JSONObject().put("a", fixture("states")), snapshotScope = emptySet())
                return Run(config, store)
            }
            fun List<CardConfig>.builtTypes(): List<String> = flatMap {
                listOf(it.type) + if (it.readyAhead()) it.childCards.builtTypes() else emptyList()
            }
            fun observed(config: DashboardConfig): Pair<List<String>, List<Int>> {
                val run = run(config)
                val built = mutableListOf<String>()
                run.owner.testCards = { card, _ -> built += card.type; null }
                run.prepare()
                assertEquals("sample $i", light.builtTypes(), built)
                val listeners = CardRouter.referencedEntities(target).map(run.store::listenerCount) +
                    listOf(run.store.anyListenerCount(), run.store.snapshotListenerCount())
                val result = run.calls.sorted() to (listeners + run.work.subscriptions)
                if (config === dash) {
                    val tree = run.owner.viewCache[1]
                    val before = built.size
                    // Count the real constructor entry without starting network or playback in the test.
                    run.owner.testCards = { card, _ -> built += card.type; View(activity) }
                    run.work.reset()
                    run.open()
                    assertSame(tree, run.owner.viewCache[1])
                    val first = built.size - before
                    val attaches = run.work.attaches
                    val detaches = run.work.detaches
                    val subscriptions = run.work.subscriptions
                    run.drain()
                    assertEquals(target.cards.builtTypes().sorted(), built.sorted())
                    val tailDetaches = run.work.detaches
                    val cold = run(dash)
                    var count = 0
                    cold.owner.testCards = { card, _ ->
                        count++
                        if (card.readyAhead()) null else View(activity)
                    }
                    cold.open()
                    val work = cold.work
                    val message = "sample $i, warm/cold builds $first/$count, attaches $attaches/${work.attaches}, " +
                        "detaches $detaches/${work.detaches}, subscriptions $subscriptions/${work.subscriptions}"
                    assertTrue(message, first <= count)
                    assertEquals(message, 0, tailDetaches)
                    assertEquals(message, first, attaches)
                    assertTrue(message, attaches <= work.attaches && detaches <= work.detaches)
                    assertTrue(message, subscriptions <= work.subscriptions)
                    cold.drain()
                }
                // An open page loads its pictures, which mustn't count for the next one.
                ImageLoads.onStartForTests = null
                activity.setContentView(View(activity))
                idle(100)
                return result
            }
            assertEquals("extra requests or subscriptions in sample $i", observed(control), observed(dash))
        }
    }

    private inner class ProbeCard(val key: Int, override val exactHeightPx: Float) : View(activity), ExactHeight {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), exactHeightPx.toInt())
        }

        fun bounds(): Rect {
            val xy = IntArray(2)
            getLocationInWindow(xy)
            return Rect(xy[0], xy[1], xy[0] + width, xy[1] + height)
        }
    }

    private fun rows(late: String = heavy) = (0 until 60).joinToString { i ->
        if (i % 4 == 1) late else simple
    }

    /** Vitro has no renderer for this type: a web card. */
    private val web = """{"type":"custom:acme-card"}"""

    private fun Run.track(): MutableList<ProbeCard> {
        val made = mutableListOf<ProbeCard>()
        owner.testCards = { card, _ ->
            val key = dash.views[1].cards.indexOfFirst { it === card }
            check(key >= 0)
            val dp = if (card.type != "markdown") 239.25f else 147.6f
            ProbeCard(key, dp * activity.resources.displayMetrics.density).also { made += it }
        }
        return made
    }

    private fun compareLayouts(midBuild: Boolean = false, late: String = heavy) {
        val dash = dashboard(rows(late))
        val cold = Run(dash, islandBudget = 60)
        val expected = cold.track()
        cold.open()
        assertTrue("cold open: ${cold.calls}", expected.isNotEmpty())
        val first = expected.map { it.key }
        cold.drain()
        cold.draw()
        val bounds = expected.associate { it.key to it.bounds() }
        val run = Run(dash, islandBudget = 60)
        val made = run.track()
        if (midBuild) {
            idle()
            while (made.size < 3) run.frames.removeFirst().run()
            assertNotNull(run.owner.viewCache.unfinished[1])
        } else {
            run.prepare()
        }
        val root = run.owner.viewCache.getValue(1) as ViewportCull.Scroller
        val before = made.size
        run.open()
        assertSame(root, run.owner.viewCache[1])
        assertTrue(made.size - before <= first.size)
        assertTrue(made.map { it.key }.containsAll(first))
        val visible = made.filter { it.isShown && it.bounds().top < run.owner.height }
        assertTrue(visible.isNotEmpty())
        for (card in visible) assertEquals("first screen " + card.key, bounds[card.key], card.bounds())
        assertTrue(run.frames.isNotEmpty())
        root.scrollTo(0, root.getChildAt(0).height)
        run.draw()
        assertTrue(root.scrollY in 1..root.getChildAt(0).height)
        while (run.frames.isNotEmpty()) {
            run.frames.removeFirst().run()
            run.layout()
            val exposed = made.filter { it.isShown && it.parent is CardColumn }
            for (card in exposed) {
                val rect = card.bounds().apply { offset(0, root.scrollY) }
                assertEquals("scrolling past slot " + card.key, bounds[card.key], rect)
            }
        }
        root.scrollTo(0, 0)
        run.draw()
        assertEquals((0 until 60).toList(), made.map { it.key }.sorted())
        assertEquals(bounds, made.associate { it.key to it.bounds() })
        assertNull(run.owner.viewCache.unfinished[1])
    }

    @Test fun firstDrawAndScrollingAtOne() = compareLayouts()
    @Test fun openingDuringAnIdleSliceSequence() = compareLayouts(midBuild = true)

    @Test @Config(qualifiers = "w1024dp-h600dp-land-213dpi")
    fun firstDrawAndScrollingAtOneAndAThird() = compareLayouts()

    @Test @Config(qualifiers = "w1024dp-h600dp-land-hdpi")
    fun firstDrawAndScrollingAtOneAndAHalf() = compareLayouts()

    @Test @Config(qualifiers = "w1024dp-h600dp-land-xhdpi")
    fun firstDrawAndScrollingAtTwo() = compareLayouts()

    @Test @Config(qualifiers = "w1024dp-h600dp-land-420dpi")
    fun firstDrawAndScrollingAtTwoAndFiveEighths() = compareLayouts()

    @Test fun webCardsAtOne() = compareLayouts(late = web)
    @Test fun webCardsAsAnIdleSliceSequenceRuns() = compareLayouts(midBuild = true, late = web)

    @Test @Config(qualifiers = "w1024dp-h600dp-land-213dpi")
    fun webCardsAtOneAndAThird() = compareLayouts(late = web)

    @Test @Config(qualifiers = "w1024dp-h600dp-land-hdpi")
    fun webCardsAtOneAndAHalf() = compareLayouts(late = web)

    @Test @Config(qualifiers = "w1024dp-h600dp-land-xhdpi")
    fun webCardsAtTwo() = compareLayouts(late = web)

    @Test @Config(qualifiers = "w1024dp-h600dp-land-420dpi")
    fun webCardsAtTwoAndFiveEighths() = compareLayouts(late = web)

    private fun timerBar(view: View): TileTimerProgress? = when (view) {
        is TileTimerProgress -> view
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { timerBar(view.getChildAt(it)) }
        else -> null
    }

    /** The cards an idle build makes, with what January's Home Assistant added to them: no request, clock, focus or way back. */
    @Test fun januaryCardsStayQuietUntilOpening() {
        val store = EntityStore()
        val finishes = java.time.Instant.ofEpochMilli(VitroClock.now() + 600_000L).toString()
        fun put(id: String, state: String, attributes: Map<String, Any> = emptyMap()) = store.putLocal(EntityState(id, state, attributes))
        put("timer.oven", "active", mapOf("duration" to "0:10:00", "remaining" to "0:10:00", "finishes_at" to finishes))
        put("datetime.alarm", "2027-01-04T07:30:00+00:00")
        put("person.sam", "home", mapOf("entity_picture" to "/api/image/serve/sam/512x512"))
        put("media_player.den", "playing", mapOf("entity_picture" to "/api/media_player_proxy/den", "media_title" to "Song"))
        put("sensor.temp", "21", mapOf("unit_of_measurement" to "°C"))
        put("light.shelf", "on", mapOf("supported_color_modes" to listOf("brightness"), "brightness" to 128))
        val cards = """
            {"type":"tile","entity":"timer.oven","features":[{"type":"timer-progress"}]},
            {"type":"tile","entity":"datetime.alarm","features":[{"type":"time-set"}]},
            {"type":"tile","entity":"person.sam","show_entity_picture":true},
            {"type":"tile","entity":"sensor.temp","features":[{"type":"trend-graph"}]},
            {"type":"custom:mini-media-player","entity":"media_player.den","artwork":"cover"},
            {"type":"markdown","content":"{{ states('sensor.temp') }}"},
            {"type":"entities","entities":["timer.oven","light.shelf"]},
            {"type":"clock","show_seconds":true}
        """
        val run = Run(severalPages(listOf(cards)), store, JSONObject("""{"version":"2027.1.0","components":["history"]}"""))
        val owner = run.owner
        val asks = setOf("web", "service", "ws", "history", "state history", "template", "subscribe", "forecast", "entity", "all", "island", "frontend", "player", "image")
        val focus = activity.currentFocus
        run.prepare(views = 6)
        run.seen()
        idle(5_000)
        assertEquals("both links and the tabs", (1..5).toSet(), owner.viewCache.preparedViews)
        val bars = owner.viewCache.preparedViews.associateWith { checkNotNull(timerBar(owner.viewCache.getValue(it))) }
        assertEquals(emptyList<String>(), run.calls.filter(asks::contains))
        assertTrue(bars.values.none { it.ticking })
        assertTrue(owner.viewBackStack.isEmpty())
        assertSame(focus, activity.currentFocus)

        for ((n, path) in listOf("hall", "room", "tab-a").withIndex()) {
            val index = owner.dashboard!!.views.indexOfFirst { it.path == path }
            val tree = owner.viewCache.getValue(index)
            run.calls.clear()
            owner.navigateToView(path)
            run.draw()
            run.seen()
            idle(500)
            assertSame(path, tree, owner.viewCache[index])
            assertEquals("only $path runs its clock", setOf(index), bars.filterValues { it.ticking }.keys)
            assertTrue("$path asked ${run.calls}", run.calls.containsAll(listOf("template", "subscribe")))
            assertEquals(n + 1, owner.viewBackStack.size)
        }
    }

    /** Real mixed pages: how many wait, in which order they were built, and what they take after their last layout. */
    @Test fun severalMixedPagesStayWithinEachMemoryTier() {
        val views = fixture("lovelace").getJSONArray("views")
        val pages = listOf(2, 4, 3, 6, 5).map { views.getJSONObject(it).getJSONArray("cards").join(",") }
        val order = listOf(3, 4, 1, 2, 5)
        for ((total, most, limit) in listOf(Triple(1_024L, 2, 32L), Triple(2_048L, 6, 64L), Triple(4_096L, 6, 90L))) {
            val store = EntityStore()
            store.applyCompressedEvent(JSONObject().put("a", fixture("states")), snapshotScope = emptySet())
            val run = Run(severalPages(pages), store)
            val planner = run.owner.idlePreparer
            planner.memoryInfo = { IdleViewPreparer.MemorySnapshot(1_024L shl 20, 128L shl 20, total shl 20, false) }
            val built = mutableListOf<Int>()
            planner.onTiming = { phase, index, _ -> if (phase == "buildView") built += index }
            run.prepare(views = 6)
            val waiting = run.owner.viewCache.preparedViews
            val used = waiting.sumOf { PreparedViewMemory(run.owner).estimateTreeBytes(it) }
            assertEquals("$total MB: the sizes kept", used, waiting.sumOf { run.owner.viewCache.preparedBytes.getValue(it) })
            assertTrue("$total MB: ${waiting.size} views", waiting.size in 1..most)
            assertTrue("$total MB: $used bytes", used <= limit shl 20)
            assertEquals("$total MB: built $built", order.filter { it in built }, built.distinct())
            assertNull("$total MB: nothing is being built any more", run.owner.scheduler.building)
            assertFalse("$total MB", planner.isScheduled)

            // Android has little left: the views go, the least likely first, and none comes back.
            val visible = run.owner.viewCache[0]
            planner.memoryInfo = { IdleViewPreparer.MemorySnapshot(136L shl 20, 128L shl 20, total shl 20, false) }
            planner.onNavigate(0, inPlace = false)
            planner.onViewFinished(0)
            repeat(6) { idle(200); run.drain() }
            idle()
            assertTrue("$total MB", run.owner.viewCache.preparedViews.isEmpty())
            assertSame(visible, run.owner.viewCache[0])
        }
    }

    @Test fun visitedPagesStayWhilePreparedOnesComeAndGo() {
        val run = Run(severalPages(listOf("$simple,$heavy,$simple")))
        val owner = run.owner
        run.prepare(views = 6)
        for (path in listOf("room", "hall")) {
            owner.navigateToView(path)
            run.draw()
            idle(500)
            run.drain()
        }
        val visited = listOf(0, 3, 4).associateWith { owner.viewCache.getValue(it) }
        idle()
        repeat(6) { run.drain(); idle(200) }
        assertTrue("prepared ${owner.viewCache.preparedViews}", owner.viewCache.preparedViews.isNotEmpty())
        for ((index, tree) in visited) assertSame("view $index", tree, owner.viewCache[index])
        assertTrue(visited.keys.none { it in owner.viewCache.preparedViews })
    }

    @Test fun nothingRunsWhileTheMixedTreeWaits() {
        val run = Run(dashboard("$simple,$heavy,$simple"))
        val owner = run.owner
        var layouts = 0
        owner.idlePreparer.onTiming = { phase, _, _ -> if (phase == "preLayout") layouts++ }
        run.prepare()
        assertTrue(layouts > 0)
        val counts = listOf(owner.idlePreparer.ticksRun, owner.scheduler.chunksRun, layouts)
        val tree = owner.viewCache.getValue(1)
        idle(2 * 3_600_000L)
        assertSame(tree, owner.viewCache[1])
        assertTrue(run.frames.isEmpty())
        assertEquals(counts, listOf(owner.idlePreparer.ticksRun, owner.scheduler.chunksRun, layouts))
    }

    @Test fun replanningChecksFinishedTreesAgainstTheNewBudget() {
        val run = Run(dashboard("$simple,$heavy,$simple"))
        run.prepare()
        val planner = run.owner.idlePreparer
        planner.memoryInfo = {
            IdleViewPreparer.MemorySnapshot(72L shl 20, 64L shl 20, 2_048L shl 20, false)
        }
        planner.onNavigate(0, inPlace = false)
        planner.onViewFinished(0)
        idle()
        assertNull(run.owner.viewCache[1])
        assertNull(run.owner.viewCache.preparedBytes[1])
    }

    @Test fun aNewUserOrRoleDropsDeferredWorkToo() {
        val run = Run(dashboard("$simple,$heavy"))
        run.prepare()
        admin = false
        run.owner.userChanged()
        assertNull(run.owner.viewCache.preparedNative[1])
        run.prepare()
        user = "second"
        run.owner.userChanged()
        assertNull(run.owner.viewCache[1])
        assertNull(run.owner.viewCache.preparedNative[1])
    }

    @Test fun onlyOpeningWaitsForADeferredState() {
        val run = Run(dashboard("$simple,$heavy"))
        run.owner.holdFirstBuildForStatesMs = 5_000
        run.prepare()
        assertEquals(0, run.store.listenerCount("sensor.value"))
        run.owner.navigateToView("next")
        assertTrue(run.owner.scheduler.isHoldingForStates)
        run.store.putLocal(EntityState("sensor.value", "3", emptyMap()))
        idle(100)
        run.drain()
        assertFalse(run.owner.scheduler.isHoldingForStates)
        assertTrue(run.owner.viewCache.getValue(1).isShown)
    }

    @Test fun visibilityAtOpeningDeterminesTheFirstScreen() {
        val condition = """[{"condition":"state","entity":"sensor.visible","state":"on"}]"""
        val cards = (0 until 30).joinToString { i ->
            val config = JSONObject(if (i % 2 == 0) heavy else simple)
            if (i < 15) config.put("visibility", JSONArray(condition))
            config.toString()
        }
        val dash = dashboard(cards)
        fun visible(state: String) = EntityState("sensor.visible", state, emptyMap())
        val cold = Run(dash, EntityStore().apply { putLocal(visible("off")) })
        val expected = cold.track()
        cold.open()
        assertTrue("cold open: ${cold.calls}", expected.isNotEmpty())
        val first = expected.map { it.key }.toSet()
        cold.drain()
        val run = Run(dash, EntityStore().apply { putLocal(visible("on")) })
        val made = run.track()
        run.prepare()
        run.store.putLocal(visible("off"))
        idle(200)
        made.clear()
        run.open()
        assertEquals(first.filter { it % 2 == 0 }.toSet(), made.map { it.key }.filter { it % 2 == 0 }.toSet())
        assertTrue(made.size <= first.size)
    }

    @Test fun excludedCardsAlsoKeepAMixedPageCold() {
        val excluded = listOf(
            // One of Home Assistant's own pages: the whole view opens there.
            """{"type":"iframe","url":"/local/example"}""",
            """{"type":"markdown","content":"Fixed","card_mod":{"style":":host { position: fixed; bottom: 16px; right: 16px; }"}}""",
        )
        for (card in excluded) {
            val run = Run(dashboard("$simple,$card"))
            assertTrue(card, run.owner.idlePreparer.rankedCandidates(run.dash).isEmpty())
        }
    }

    @Test fun aWebCardOrAnIframeAloneKeepsAPageCold() {
        for (card in listOf("""{"type":"iframe","url":"https://example.com"}""", web)) {
            for ((cards, expected) in listOf(card to emptyList(), "$simple,$card" to listOf(1))) {
                val run = Run(dashboard(cards))
                assertEquals(cards, expected, run.owner.idlePreparer.rankedCandidates(run.dash))
            }
        }
    }
}
