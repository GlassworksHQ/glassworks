/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.FrameLayout
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.CardTier
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.IdleViewPreparer
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.islandsIn
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/** Pages with web cards among native ones: the native cards are built ahead, and nothing of a web card is there until its page opens. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class, qualifiers = "w1024dp-h600dp-land-mdpi")
class PreparedWebPagesTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val servers = ArrayList<VitroIslandServer>()

    @After fun stop() = servers.forEach { it.stop() }

    private inner class WebPage : Page {
        var closed = false
        override val view = View(activity)
        override fun load(url: String) = Unit
        override fun reload() = Unit
        override fun goBack() = Unit
        override fun restart() = Unit
        override fun post(message: JSONObject) = Unit
        override fun setActive(active: Boolean) = Unit
        override fun close() { closed = true }
    }

    private inner class Host(
        views: List<String>, totalMb: Long = 4_096, width: Int = 1024, height: Int = 600, stepped: Boolean = false,
        config: JSONObject = JSONObject(), setUp: VitroView.() -> Unit = {},
    ) {
        val store = EntityStore().also { it.putLocal(EntityState("light.a", "on", emptyMap())) }
        val pages = ArrayList<WebPage>()
        val asked = ArrayList<String>()
        val built = ArrayList<Int>()
        var plans = 0
        val frames = ArrayDeque<Runnable>()
        private var clock = 0L
        private val server = VitroIslandServer(haBase = { FakeHaServer.BASE }, accessToken = { null }).also { it.ensureStarted(); servers += it }
        val slots: Int
            get() = (VitroIslandServer::class.java.getDeclaredField("slots").apply { isAccessible = true }.get(server) as Map<*, *>).size
        val owner = VitroView(activity, store, Color.BLACK)
        val open get() = pages.count { !it.closed }

        init {
            fun ended(what: String): () -> Unit { asked += what; return {} }
            owner.useTestSession(
                testSession(
                    store = store,
                    haConfig = { config },
                    islandServer = server,
                    openIslandPage = { WebPage().also { pages += it } },
                    callWs = { _, _ -> asked += "ws" },
                    callService = { _, _, _, _ -> asked += "service" },
                    fetchHistory = { _, _, _ -> asked += "history" },
                    subscribeTemplate = { _, _ -> ended("template") },
                    subscribeWs = { _, _, _ -> ended("subscribe") },
                    subscribeForecast = { _, _, _ -> ended("forecast") },
                ),
            )
            owner.resourcesList = listOf(LovelaceResource("/hacsfiles/button-card/button-card.js", "module"), LovelaceResource("/local/acme-card.js", "module"),
                LovelaceResource("/hacsfiles/Bubble-Card/bubble-card.js", "module"), LovelaceResource("/hacsfiles/lovelace-horizon-card/lovelace-horizon-card.js", "module"))
            owner.onWebView = { _, _ -> asked += "frontend" }
            owner.idlePreparer.runWarmup = { it() }
            owner.idlePreparer.memoryInfo = { IdleViewPreparer.MemorySnapshot(1_152L shl 20, 128L shl 20, totalMb shl 20, false) }
            owner.idlePreparer.onTiming = { phase, index, _ ->
                if (phase == "buildView") built += index
                if (phase == "plan") plans++
            }
            activity.setContentView(owner, FrameLayout.LayoutParams(width, height))
            owner.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            owner.layout(0, 0, width, height)
            if (stepped) {
                owner.scheduler.sliceClock = { clock += 20L; clock }
                owner.scheduler.postSlice = { task, _ ->
                    frames.addLast(task)
                    val cancel = { frames.remove(task); Unit }
                    cancel
                }
            }
            owner.setUp()
            owner.setDashboard(LovelaceParser.parseDashboard(JSONObject("""{"views":[${views.joinToString()}]}""")), "home")
        }

        val waiting get() = owner.viewCache.preparedViews.toSortedSet().toList()

        /** Every web card there is now, on any page. */
        fun webCards() = owner.viewCache.values.sumOf { owner.islandsIn(it).size }

        fun holdsNothing(what: String) {
            assertEquals("$what: pages opened", 0, pages.size)
            assertEquals("$what: slots on the island server", 0, slots)
            assertEquals("$what: web cards", 0, webCards())
            assertEquals("$what: asked", emptyList<String>(), asked)
        }

        /** Home opens again and is left alone. */
        fun nextVisit() {
            owner.idlePreparer.onNavigate(0, inPlace = false)
            owner.idlePreparer.onViewFinished(0)
            idle(10_000)
        }

        fun drain() {
            while (frames.isNotEmpty()) frames.removeFirst().run()
        }
    }

    private fun idle(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)
    private fun note(text: String) = """{"type":"markdown","content":"$text"}"""
    private val web = """{"type":"custom:acme-card","entity":"light.a"}"""
    private val frame = """{"type":"iframe","url":"https://example.com"}"""
    private val script = """{"type":"custom:button-card","entity":"light.a","name":"[[[ return entity.state; ]]]","styles":{"card":[{"color":"[[[ return document.title; ]]]"}]}}"""

    private fun masonry(path: String, cards: List<String>) = """{"path":"$path","cards":[${cards.joinToString()}]}"""
    private fun sections(path: String, cards: List<String>) = """{"path":"$path","type":"sections","sections":[{"cards":[${cards.joinToString()}]}]}"""
    private fun home(vararg links: String) = masonry("home", links.map { """{"type":"button","tap_action":{"action":"navigate","navigation_path":"/lovelace/$it"}}""" })

    /** A web card, an iframe, a web card of a type Vitro also draws, and one inside a stack: four pages in all. */
    private fun mixed() = listOf(
        note("one"), web, note("two"), frame, """{"type":"tile","entity":"light.a"}""", script,
        """{"type":"vertical-stack","cards":[${note("in")},$web]}""", note("three"), note("four"), note("five"),
    )

    @Test fun theButtonCardIsAWebCardOfANativeType() {
        val card = LovelaceParser.parseDashboard(JSONObject("""{"views":[${masonry("home", listOf(script))}]}""")).views[0].cards[0]
        assertEquals(CardTier.WEB_ISLAND, CardRouter.tier(card, IslandScripts.of(listOf(LovelaceResource("/hacsfiles/button-card/button-card.js", "module")))))
    }

    private fun staysEmptyUntilOpened(room: String) {
        val host = Host(listOf(home("room"), room))
        idle(10_000)
        assertEquals(listOf(1), host.waiting)
        host.holdsNothing("prepared")
        assertTrue("its native cards are there", host.owner.idlePreparer.estimateTreeBytes(1) > 0 && 1 !in host.owner.viewCache.unfinished)
        val first = host.owner.viewCache.getValue(1)

        host.owner.setUserTheme(null, dark = !host.owner.darkMode)
        idle(10_000)
        assertEquals("again after a theme change", listOf(1), host.waiting)
        assertNotSame(first, host.owner.viewCache[1])
        host.holdsNothing("another theme")

        host.owner.keptViews.drop(1)
        assertNull(host.owner.viewCache[1])
        host.holdsNothing("dropped")
        idle(10_000)
        host.owner.idlePreparer.onNavigate(0, inPlace = false)
        host.owner.idlePreparer.onViewFinished(0)
        idle(10_000)
        assertEquals(listOf(1), host.waiting)
        host.holdsNothing("prepared once more")

        val tree = host.owner.viewCache.getValue(1)
        host.owner.navigateToView("room")
        idle(3_000)
        assertSame("the tap opens what was prepared", tree, host.owner.viewCache[1])
        assertEquals("one page for each web card", 4, host.pages.size)
        assertEquals(4, host.open)
        assertEquals(4, host.slots)
        assertFalse("frontend" in host.asked)
    }

    @Test fun aMasonryPageHoldsNothingOfItsWebCards() = staysEmptyUntilOpened(masonry("room", mixed()))
    @Test fun aSectionsPageHoldsNothingOfItsWebCards() = staysEmptyUntilOpened(sections("room", mixed()))

    /** Beside a page with the same native cards and no web card: the same listeners, and no message in a minute of changes. */
    @Test fun itRestsLikeAPageWithoutWebCards() {
        val native = listOf(note("one"), note("two"), """{"type":"tile","entity":"light.a"}""", note("three"), note("four"), note("five"))
        fun observed(cards: List<String>): List<Int> {
            val host = Host(listOf(home("room"), masonry("room", cards)))
            idle(10_000)
            assertEquals(listOf(1), host.waiting)
            val main = Shadows.shadowOf(Looper.getMainLooper())
            var messages = 0
            repeat(60) { second ->
                host.store.putLocal(EntityState("light.a", if (second % 2 == 0) "off" else "on", emptyMap()))
                if (!main.isIdle) messages++
                val next = main.nextScheduledTaskTime
                if (!next.isZero && next.toMillis() <= SystemClock.uptimeMillis() + 1_000L) messages++
                idle(1_000)
            }
            fun listeners() = listOf(host.store.listenerCount("light.a"), host.store.anyListenerCount(), host.store.snapshotListenerCount())
            val resting = listeners() + messages
            host.owner.keptViews.drop(1)
            idle(500)
            val after = listeners()
            activity.setContentView(View(activity))
            idle(100)
            return resting + after
        }
        val plain = observed(native)
        assertEquals("no message", 0, plain[3])
        assertEquals(plain, observed(mixed()))
    }

    private fun page(path: String, web: Boolean) = if (web) masonry(path, listOf(note(path), this.web, note("$path 2"))) else masonry(path, listOf(note(path), note("$path 2")))

    /** Eleven pages, six places. Every other one has a web card, the first one linked too. */
    @Test fun pagesWithoutWebCardsHaveThePlacesFirst() {
        val views = (1..10).map { page("p$it", web = it % 2 == 1) }
        val host = Host(listOf(home("p1", "p2", "p3")) + views)
        idle(20_000)
        assertEquals("all five without, then the first one people reach", listOf(1, 2, 4, 6, 8, 10), host.waiting)
        assertEquals("in that order", listOf(2, 4, 6, 8, 10, 1), host.built)
        host.holdsNothing("six wait")
    }

    @Test fun withTwoPlacesNoMixedPageGetsOne() {
        val host = Host(listOf(home("p1", "p2")) + (1..6).map { page("p$it", web = it % 2 == 1) }, totalMb = 1_024)
        idle(20_000)
        assertEquals(listOf(2, 4), host.waiting)
        assertEquals(listOf(2, 4), host.built)
    }

    @Test fun mixedPagesComeInTheOrderPeopleReachThem() {
        val host = Host(listOf(home("p5")) + (1..5).map { page("p$it", web = true) }, totalMb = 1_024)
        idle(20_000)
        assertEquals("the linked one, then the nearest tab", listOf(5, 1), host.built)
    }

    /** A page without web cards that had to wait for its states takes a mixed page's place when they come. */
    @Test fun aMixedPageLeavesForOneWithout() {
        val late = masonry("late", listOf("""{"type":"tile","entity":"light.late"}""", note("late")))
        val host = Host(listOf(home("p1"), page("p1", web = true), page("p2", web = true), late), totalMb = 1_024)
        host.owner.holdFirstBuildForStatesMs = 5_000
        idle(20_000)
        assertEquals(listOf(1, 2), host.waiting)
        host.store.putLocal(EntityState("light.late", "on", emptyMap()))
        idle(20_000)
        assertEquals("the farther mixed page went", listOf(1, 3), host.waiting)
        host.holdsNothing("after the change")
        host.built.clear()
        repeat(3) {
            host.owner.idlePreparer.onUserActivity()
            idle(10_000)
        }
        assertEquals("and nobody takes turns", emptyList<Int>(), host.built)
    }

    /** A small square screen that shows only a web card at first: the page keeps no place, and isn't tried again and again. */
    @Test fun aFirstScreenOfWebCardsAloneIsLeftOut() {
        val tall = """{"type":"entities","entities":[${(1..30).joinToString { "\"light.a\"" }}]}"""
        val stack = """{"type":"vertical-stack","cards":[$tall,$web]}"""
        val host = Host(listOf(home("late", "good"), masonry("late", listOf(stack, note("below"))), masonry("good", listOf(web, note("beside")))), width = 480, height = 480)
        idle(20_000)
        assertEquals("a web card first and a ready one after it still counts", listOf(2), host.waiting)
        assertEquals(listOf(1, 2), host.built.sorted())
        host.built.clear()
        repeat(3) {
            host.owner.idlePreparer.onUserActivity()
            idle(10_000)
        }
        assertEquals(emptyList<Int>(), host.built)
        host.nextVisit()
        assertEquals("one look after a navigation", listOf(1), host.built)
        host.owner.navigateToView("late")
        idle(3_000)
        assertEquals("it opens as before", 1, host.pages.size)
    }

    /** What fills the first screen can hide later: the next navigation looks again. */
    @Test fun aLateFirstScreenIsLookedAtAgainAfterANavigation() {
        val tall = """{"type":"entities","entities":[${(1..30).joinToString { "\"light.a\"" }}]}"""
        val stack = """{"type":"vertical-stack","visibility":[{"condition":"state","entity":"light.a","state":"on"}],"cards":[$tall,$web]}"""
        val host = Host(listOf(home("late"), masonry("late", listOf(stack, note("below")))), width = 480, height = 480)
        idle(20_000)
        assertEquals(emptyList<Int>(), host.waiting)
        host.store.putLocal(EntityState("light.a", "off", emptyMap()))
        host.nextVisit()
        assertEquals(listOf(1), host.waiting)
        host.holdsNothing("prepared")
    }

    private val horizon = """{"type":"custom:horizon-card"}"""

    /** Whether it's a web card is known only as it's built: without the home's place it is one, and with it here it isn't. */
    @Test fun aHorizonCardWaitsForItsPage() {
        val place = JSONObject("""{"latitude":52.0,"longitude":5.0,"elevation":0,"time_zone":"UTC"}""")
        for ((config, pages) in listOf(JSONObject() to 2, place to 0)) {
            val cards = listOf(note("one"), horizon, """{"type":"vertical-stack","cards":[${note("in")},$horizon]}""", note("two"))
            for (room in listOf(masonry("room", cards), sections("room", cards))) {
                val host = Host(listOf(home("room"), room), config = config)
                idle(10_000)
                assertEquals(listOf(1), host.waiting)
                assertEquals("built once", listOf(1), host.built)
                host.holdsNothing("prepared")
                val tree = host.owner.viewCache.getValue(1)
                host.owner.navigateToView("room")
                idle(3_000)
                assertSame(tree, host.owner.viewCache[1])
                assertEquals(pages, host.pages.size)
            }
        }
    }

    private fun framed(card: String) = """{"path":"room","type":"sections","header":{"card":$card},"sections":[{"cards":[${note("one")},${note("two")}]}]}"""

    @Test fun aHorizonCardInTheFrameKeepsThePageCold() {
        val host = Host(listOf(home("room"), framed(horizon)))
        idle(10_000)
        assertEquals(emptyList<Int>(), host.waiting)
        host.holdsNothing("not prepared")
    }

    /** A card Vitro takes for a native one, which opens a page as it's built. */
    private val liar = note("liar")
    private val lies: VitroView.() -> Unit = {
        testCards = { card, ctx -> if (card.raw.optString("content") == "liar") WebIslandCardView(ctx, card) else null }
    }

    @Test fun aCardThatOpensAPageAgainstItsRouteGetsNoneUntilItsPageOpens() {
        val many = (1..12).joinToString { note("n$it") }
        for (where in listOf(liar, """{"type":"vertical-stack","cards":[${note("in")},$liar]}""", """{"type":"vertical-stack","cards":[$many,$liar]}""")) {
            val cards = listOf(note("one"), where, note("two"))
            for (room in listOf(masonry("room", cards), sections("room", cards))) {
                val host = Host(listOf(home("room"), room), setUp = lies)
                idle(10_000)
                assertEquals(where, listOf(1), host.waiting)
                assertEquals("once with it, once without", listOf(1, 1), host.built)
                host.holdsNothing("prepared")
                host.nextVisit()
                assertEquals("it's known now", 2, host.built.size)
                val tree = host.owner.viewCache.getValue(1)
                host.owner.navigateToView("room")
                idle(3_000)
                assertSame(tree, host.owner.viewCache[1])
                assertEquals(1, host.pages.size)
                assertEquals(1, host.slots)
                assertEquals(1, host.webCards())
            }
        }
    }

    @Test fun suchACardInTheFrameKeepsThePageCold() {
        val host = Host(listOf(home("room"), framed(liar)), setUp = lies)
        idle(10_000)
        assertEquals(emptyList<Int>(), host.waiting)
        assertEquals("tried once", listOf(1), host.built)
        host.holdsNothing("not prepared")
        host.nextVisit()
        assertEquals(listOf(1), host.built)
        host.owner.navigateToView("room")
        idle(3_000)
        assertEquals(1, host.pages.size)
    }

    /** The Bubble card auto-entities makes is a web card in this theme: its page comes after the ones without. */
    @Test fun aWebCardAutoEntitiesMakesCountsForItsPage() {
        val rule = """{"type":"custom:bubble-card","card_type":"button","styles":"ha-card { --bubble-accent-color: var(--my-glow) }"}"""
        val auto = """{"type":"custom:auto-entities","card_param":"cards","card":{"type":"vertical-stack"},"filter":{"include":[{"domain":"light","options":$rule}]}}"""
        for ((glow, expected) in listOf("linear-gradient(90deg, red, blue)" to listOf(2, 3), "#123456" to listOf(1, 2))) {
            val themes = ThemeCatalog("t", themes = mapOf("t" to ThemeCatalog.ThemeDefinition(mapOf("my-glow" to glow))))
            val views = listOf(home("p1", "p2"), masonry("p1", listOf(note("one"), auto)), page("p2", web = false), page("p3", web = false))
            val host = Host(views, totalMb = 1_024) { setThemes(themes) }
            idle(20_000)
            assertEquals(glow, expected, host.waiting)
            host.holdsNothing(glow)
        }
    }

    /** Ten pages that wait for a state: finding their routes, and then what their ready cards read, is one page's walk a frame. */
    @Test fun aLookThroughManyPagesTakesOneAFrame() {
        val views = (1..10).map { masonry("p$it", listOf("""{"type":"tile","entity":"light.late"}""", web)) }
        val host = Host(listOf(home("p1")) + views) { holdFirstBuildForStatesMs = 5_000 }
        idle(20_000)
        assertEquals(emptyList<Int>(), host.built)
        assertTrue("${host.plans} frames", host.plans >= 20)
    }

    /** A tap between any two steps finishes the page, and leaving at any point after it leaves no page open for good. */
    @Test fun aTapAtAnyStepOpensEachPageOnce() {
        for (room in listOf(masonry("room", mixed()), sections("room", mixed()))) for (steps in 0..14) {
            val host = Host(listOf(home("room"), room), stepped = true)
            host.drain()
            idle(IdleViewPreparer.IDLE_DELAY_MS + 300)
            repeat(steps) { host.frames.removeFirstOrNull()?.run() }
            host.holdsNothing("after $steps steps")
            host.owner.navigateToView("room")
            repeat(steps % 4) { host.frames.removeFirstOrNull()?.run() }
            if (steps % 2 == 0) {
                host.drain()
                assertEquals("$steps steps", 4, host.pages.size)
                assertEquals(4, host.open)
            } else {
                host.owner.navigateToView("home")
                host.drain()
                assertEquals("$steps steps: every open page has its card", host.webCards(), host.open)
                assertEquals(host.open, host.slots)
            }
            activity.setContentView(View(activity))
            idle(100)
        }
    }
}
