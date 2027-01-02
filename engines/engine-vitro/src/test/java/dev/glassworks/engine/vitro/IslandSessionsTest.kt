/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.cards.IframeCardView
import dev.glassworks.engine.vitro.cards.IslandLoad
import dev.glassworks.engine.vitro.cards.SwipeCardView
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaFrontend
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.island.VitroIslandServer
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.crossfade
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.net.HttpURLConnection
import java.net.URL

/**
 * One browser page per island card, open only while the card is built (the external review's claim 2 on #799): a
 * reconnect, an unchanged config or a theme change keeps the pages; a card that changes or goes closes its page;
 * a view that isn't on screen pauses its islands.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class IslandSessionsTest {
    /** VitroView's collaborators are changed on the main thread only ([MainThreadChecks]). */
    @get:Rule val mainThread = MainThreadChecks()
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()

    private val base = FakeHaServer.BASE
    private val settings = EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false, dashboard = "$base/wall-test/living")
    private lateinit var controller: ActivityController<Activity>
    private lateinit var activity: Activity
    private val host = RecordingHost()
    private var fallback = RecordingEngine()
    private val server = FakeHaServer()
    private val engines = ArrayList<VitroEngine>()
    private val opened = ArrayList<Page>()
    private val islandServers = ArrayList<VitroIslandServer>()

    @Before fun setUp() {
        controller = Robolectric.buildActivity(Activity::class.java).setup()
        activity = controller.get()
    }

    @After fun tearDown() {
        engines.forEach { runCatching { it.islandServer.stop() } }
        islandServers.forEach { runCatching { it.stop() } }
        opened.forEach { page ->
            runCatching {
                val f = page.javaClass.getDeclaredField("client"); f.isAccessible = true
                (f.get(page) as? HaDashboardClient)?.close()
            }
        }
        server.shutdown()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun awaitMain(message: String, cond: () -> Boolean) = awaitCondition(message, tick = { idle() }, cond = cond)

    private fun engine() = VitroEngine(
        fallback = fallback, settings = { settings }, enabled = { true },
        tokenProvider = { _, done -> done(HaToken.Ok(FakeHaServer.TOKEN)) }, socketFactory = server::connect,
    ).also { engines += it }

    private fun page(e: VitroEngine = engine()): Page = e.open(activity, host, Color.BLACK).also {
        opened += it
        activity.setContentView(it.view)
        idle()
    }

    private fun vitroView(page: Page): VitroView = (page.view as ViewGroup).getChildAt(0) as VitroView

    /** The pages opened for islands (transparent, over the card; the fallback page has the page's color), oldest first. */
    private fun islandPages(): List<RecordingPage> =
        fallback.opens.indices.filter { fallback.opens[it].background == Color.TRANSPARENT }.map { fallback.pages[it] }

    private fun openIslandPages() = islandPages().filterNot { it.closed }

    private fun hostOf(page: RecordingPage) = fallback.opens[fallback.pages.indexOf(page)].host

    private fun webPages(): List<RecordingPage> =
        fallback.opens.indices.filter { fallback.opens[it].background != Color.TRANSPARENT }.map { fallback.pages[it] }

    /** The island cards built in [page]'s views, shown or cached. */
    private fun islandCards(page: Page): List<WebIslandCardView> {
        val out = ArrayList<WebIslandCardView>()
        fun walk(v: View) {
            if (v is WebIslandCardView) out += v else if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(vitroView(page))
        return out
    }

    @Suppress("UNCHECKED_CAST")
    private fun slots(s: VitroIslandServer): Map<String, VitroIslandServer.SlotHandler> =
        s.javaClass.getDeclaredField("slots").apply { isAccessible = true }.get(s) as Map<String, VitroIslandServer.SlotHandler>

    private fun status(url: String): Int = (URL(url).openConnection() as HttpURLConnection).run {
        try { responseCode } finally { disconnect() }
    }

    private fun readyCount() = host.messages("ready").size

    private fun lovelaceUpdated() =
        server.pushEvent(server.eventSubscriptionId("lovelace_updated")!!, JSONObject().put("event_type", "lovelace_updated"))

    /** Every island page still open is one a built card holds, and on screen in the tree. */
    private fun assertOnePagePerIsland(page: Page) {
        val open = openIslandPages()
        assertEquals("one open page per island card", islandCards(page).size, open.size)
        assertTrue("every open page is in the view tree", open.all { it.view.isAttachedToWindow })
        assertTrue("every closed page left it", islandPages().filter { it.closed }.none { it.view.isAttachedToWindow })
    }

    @Test fun aReconnectALovelaceUpdatedAndAThemeChangeKeepTheIslandsPage() {
        val p = page()
        p.load("$base/wall-test/wall")
        awaitMain("ready") { readyCount() == 1 && islandPages().size == 1 }
        val first = islandPages().single()
        val card = islandCards(p).single()

        // HA restarts or Wi-Fi blips: the client reconnects and fetches the same config.
        server.dropConnection()
        server.awaitReconnect("refetched after reconnect", tick = { idle() }) { readyCount() >= 2 }
        idle()
        assertSame("the same config builds nothing", card, islandCards(p).single())

        // lovelace_updated for an edit that didn't change this dashboard.
        lovelaceUpdated()
        awaitMain("refetched after lovelace_updated") { readyCount() >= 3 }
        idle()
        assertSame(card, islandCards(p).single())

        // The island's document ran (its bridge connected), as on a panel.
        slots(engines.single().islandServer).values.single().onConnected {}
        // The user's theme changes: the native cards are built again, the island keeps its page.
        val slotsBefore = slots(engines.single().islandServer).toMap()
        vitroView(p).setUserTheme("night", true)
        idle()
        assertNotSame("the view was built again in the new theme", card, islandCards(p).single())
        assertEquals("one island card, four builds: one browser page", 1, islandPages().size)
        assertFalse(first.closed)
        assertTrue(first.view.isAttachedToWindow)
        assertEquals("only the page's first load", 1, first.loads.size)

        // Its slot now answers to the new card, which restyles the page to the new theme first thing on connect.
        val slotsAfter = slots(engines.single().islandServer)
        assertEquals(slotsBefore.keys, slotsAfter.keys)
        assertNotSame(slotsBefore.values.single(), slotsAfter.values.single())
        val sent = ArrayList<JSONObject>()
        slotsAfter.values.single().onConnected { sent += it }
        assertEquals("theme", sent.first().getString("type"))
        assertTrue(sent.first().getBoolean("dark"))
        assertTrue("night's primary color", sent.first().getString("css").contains("#123456"))
        // A handed-over page may hold the earlier card's cell's trim: it hears this one's, none here (#1443). The view's pop-up links come before the states (#3506).
        assertEquals(listOf("theme", "trim", "auth", "viewport", "conn", "config", "popUpHashes", "snapshot"), sent.take(8).map { it.getString("type") })
        assertEquals(0.0, sent[1].getDouble("trim"), 0.0)
        assertOnePagePerIsland(p)
    }

    /** New words came during a swipe, so the view waits with them. Edits in that time build it again, and it's still not done with the words. */
    @Test fun editsWhileNewWordsWaitLeaveThemForTheRebuildThatComes() {
        fun edit(title: String, ready: Int) {
            server.dashboardConfig = JSONObject(FakeHaServer.DASHBOARD_JSON.replace("\"title\": \"Living\"", "\"title\": \"$title\""))
            lovelaceUpdated()
            awaitMain("$title is built") { readyCount() >= ready }
            idle()
        }
        try {
            HaText.word("ui.card.cover.open_cover")
            val p = page()
            p.load("$base/wall-test/wall")
            awaitMain("ready") { readyCount() == 1 && islandPages().size == 1 }
            val first = islandPages().single()
            edit("Kitchen", 2)
            assertFalse("the same words: it keeps its page", first.closed)

            HaText.install("en", mapOf("ui.card.cover.open_cover" to "Another word"))
            edit("Garden", 3)
            edit("Attic", 4)
            var restyled = 0
            vitroView(p).onRestyled = { restyled++ }
            fun words() = vitroView(p).setLocale(HaLocale.current, HaLocale.timeZone().id, HaText.wording)
            words() // the swipe is over ([onceStill])
            idle()
            assertTrue("the page with the old words is closed", first.closed)
            assertEquals(2, islandPages().size)
            assertOnePagePerIsland(p)
            assertEquals("a view beside this one hears of them", 1, restyled)
            words()
            idle()
            assertEquals("and that's it", 1, restyled)
        } finally {
            HaText.reset()
        }
    }

    @Test fun anEditedIslandCardGetsANewPageAndTheOldOneClosesForGood() {
        val p = page()
        p.load("$base/wall-test/wall")
        awaitMain("ready") { readyCount() == 1 && islandPages().size == 1 }
        val first = islandPages().single()
        val firstUrl = first.loads.single()
        assertEquals(200, status(firstUrl))

        server.dashboardConfig = JSONObject(FakeHaServer.DASHBOARD_JSON.replace("\"Lounge\"", "\"Living room\""))
        lovelaceUpdated()
        awaitMain("the edit is built") { readyCount() >= 2 && islandPages().size == 2 }
        idle()

        assertTrue("the edited card's old page is closed", first.closed)
        assertFalse(islandPages()[1].closed)
        // Its slot is gone: the page's bridge (were it still running) gets a 404 and stops retrying.
        assertEquals(404, status(firstUrl))
        assertEquals(404, status(firstUrl.replace("/__vitro/island/", "/__vitro/ws/")))
        assertOnePagePerIsland(p)
    }

    @Test fun anEditToAnotherCardKeepsTheIslandsPage() {
        val p = page()
        p.load("$base/wall-test/wall")
        awaitMain("ready") { readyCount() == 1 && islandPages().size == 1 }
        val first = islandPages().single()

        server.dashboardConfig = JSONObject(FakeHaServer.DASHBOARD_JSON.replace("\"title\": \"Lights\"", "\"title\": \"Lamps\""))
        lovelaceUpdated()
        awaitMain("the edit is built") { readyCount() >= 2 }
        idle()

        assertEquals(1, islandPages().size)
        assertFalse(first.closed)
        assertOnePagePerIsland(p)
    }

    @Test fun anIslandCardThatFailsClosesItsPageAtOnce() {
        val p = page()
        p.load("$base/wall-test/wall")
        awaitMain("ready") { readyCount() == 1 && islandPages().size == 1 }
        val card = islandCards(p).single()
        val island = islandPages().single()
        assertFalse(island.closed)
        // Contained: the card becomes HA's error card while it stays in the view.
        card.fail("draw", IllegalStateException("island boom"))
        idle()
        assertNotNull(card.failure)
        assertTrue("still in the view", card.isAttachedToWindow)
        assertTrue("its page closed at once, not at detach", island.closed)
        assertEquals("nothing reopened", 1, islandPages().size)
    }

    @Test fun aCardRemovedFromTheDashboardClosesItsPage() {
        val p = page()
        p.load("$base/wall-test/wall")
        awaitMain("ready") { readyCount() == 1 && islandPages().size == 1 }
        val first = islandPages().single()

        server.dashboardConfig = JSONObject("""{"views": [{"path": "wall", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]}]}""")
        lovelaceUpdated()
        awaitMain("the edit is built") { readyCount() >= 2 }
        idle()

        assertTrue(first.closed)
        assertTrue(openIslandPages().isEmpty())
        assertTrue(slots(engines.single().islandServer).isEmpty())
    }

    @Test fun aReloadBuildsTheDashboardAgainAndTheIslandKeepsItsPage() {
        val p = page()
        p.load("$base/wall-test/wall")
        awaitMain("ready") { readyCount() == 1 && islandPages().size == 1 }
        val card = islandCards(p).single()

        p.reload()
        awaitMain("reloaded") { readyCount() >= 2 }
        idle()

        assertNotSame("a reload the user asked for builds again", card, islandCards(p).single())
        assertEquals(1, islandPages().size)
        assertOnePagePerIsland(p)
    }

    @Test fun aReloadDiscardsAnIslandWhoseBrowserContextHasJustRetired() {
        val p = page()
        p.load("$base/wall-test/wall")
        awaitMain("ready") { readyCount() == 1 && islandPages().size == 1 }
        val old = islandPages().single()
        old.canReuseDocument = false // still open until the queued release runs

        p.reload()
        awaitMain("reloaded") { readyCount() >= 2 }
        idle()

        assertTrue(old.closed)
        assertTrue(openIslandPages().single().loads.isNotEmpty())
        assertOnePagePerIsland(p)
    }

    @Test fun aThemeTheDashboardDoesNotUseBuildsNothing() {
        val p = page()
        p.load("$base/wall-test/wall")
        awaitMain("ready") { readyCount() == 1 && islandPages().size == 1 }
        val view = vitroView(p)
        val card = islandCards(p).single()
        val catalog = view.themeCatalog

        view.setThemes(catalog.copy(themes = catalog.themes + ("unused" to ThemeCatalog.ThemeDefinition(mapOf("primary-color" to "#00ff00")))))
        idle()
        assertSame(card, islandCards(p).single())

        // The theme in force changes: built again.
        val inForce = ThemeResolver.pickedName(view.themeCatalog, view.darkMode, view.userThemeName)
        view.setThemes(view.themeCatalog.copy(themes = view.themeCatalog.themes + (inForce to ThemeCatalog.ThemeDefinition(mapOf("primary-color" to "#0000ff")))))
        idle()
        assertNotSame(card, islandCards(p).single())
        assertEquals(1, islandPages().size)
    }

    private val twoViews = """{"views": [
        {"path": "a", "cards": [{"type": "custom:acme-a-card", "entity": "light.lounge_lamp"}]},
        {"path": "b", "cards": [{"type": "custom:acme-b-card", "entity": "sensor.kitchen_temp"}]}]}"""

    @Test
    @Config(sdk = [23, 27, 30, 34])
    fun backWorksWhileTheSecondCardStillHasItsColdFill() {
        showWindow(activity.window.decorView)
        fallback = RecordingEngine(paints = false)
        server.dashboardConfig = JSONObject(twoViews)
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("view a built") { readyCount() == 1 && islandPages().size == 1 }
        val first = islandPages().single()
        p.load("$base/wall-test/b")
        awaitMain("view b built") { islandPages().size == 2 }
        assertTrue(islandCards(p).any { it.isShown && it.getChildAt(0)?.let { page -> IslandLoad.of(page)?.fill } != null })
        assertTrue(p.canGoBack)
        p.goBack()
        idle()
        assertTrue(first.active)
        assertFalse(islandPages().last().active)
        assertEquals(0, islandPages().last().backs)
    }

    @Test fun blackoutPausesTheIslandEvenIfItsSurfaceReturnsAndWakeKeepsItsPage() {
        server.dashboardConfig = JSONObject(twoViews)
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("ready") { readyCount() == 1 && islandPages().size == 1 }
        val island = islandPages().single()
        island.actives.clear()
        p.setCovered(true)
        assertTrue(island.active)
        p.setDark(true)
        assertEquals(listOf(false), island.actives.toList())
        visibility(islandCards(p).single(), hidden = false)
        idle()
        assertEquals("new surface while asleep", listOf(false, false), island.actives.toList())
        p.setCovered(false)
        p.setDark(false)
        assertEquals(listOf(false, false, true), island.actives.toList())
        assertEquals(1, islandPages().size)
        assertFalse(island.closed)
    }

    @Test fun blackoutKeepsAnIslandPausedThroughAThemeChangeAndReconnect() {
        val p = page()
        p.load("$base/wall-test/wall")
        awaitMain("ready") { readyCount() == 1 && islandPages().size == 1 }
        val island = islandPages().single()
        val before = islandCards(p).single()
        val server = engines.single().islandServer
        slots(server).values.single().onConnected {}
        p.setDark(true)
        island.actives.clear()
        vitroView(p).setUserTheme("night", true)
        idle()
        assertNotSame(before, islandCards(p).single())
        slots(server).values.single().onConnected {}
        idle()
        assertSame(island, islandPages().single())
        assertFalse(island.active)
        assertFalse(true in island.actives)
        p.setDark(false)
        assertTrue(island.active)
        assertEquals(1, island.loads.size)
    }

    @Test fun aViewSwitchPausesTheHiddenViewsIslandsAndShowsThemAgain() {
        server.dashboardConfig = JSONObject(twoViews)
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("ready") { readyCount() == 1 && islandPages().size == 1 }
        val a = islandPages().single()
        assertTrue(a.active)

        p.load("$base/wall-test/b")
        awaitMain("view b built") { islandPages().size == 2 }
        val b = islandPages()[1]
        assertFalse("a's view is hidden: its island stops", a.active)
        assertTrue(b.active)
        assertFalse("a hidden view's island keeps its page", a.closed)

        p.load("$base/wall-test/a")
        idle()
        assertTrue(a.active)
        assertFalse(b.active)
        assertEquals("a cached view shows its islands again, with no new page", 2, islandPages().size)
        assertOnePagePerIsland(p)
    }

    @Test fun anIslandOnTheSidebarsTabRunsOnlyWhileItsTabIsShown() {
        // CodeRabbit on #1957: one column, a sidebar labelling both tabs, a custom card on the sidebar's. The content's
        // tab shows first, so the island waits paused; choosing the sidebar's tab runs it, and going back pauses it.
        server.dashboardConfig = JSONObject("""{"views": [{"path": "a", "type": "sections",
            "sections": [{"type": "grid", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]}],
            "sidebar": {"content_label": "Devices", "sidebar_label": "Activity",
                "sections": [{"type": "grid", "cards": [{"type": "custom:acme-a-card", "entity": "light.lounge_lamp"}]}]}}]}""")
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("ready") { readyCount() == 1 && islandPages().size == 1 }
        val a = islandPages().single()
        fun tab(label: String) {
            fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
            all(vitroView(p)).first { it.isClickable && it.contentDescription == label }.performClick()
            idle()
        }
        assertFalse("the content's tab: the sidebar's island waits", a.active)
        tab("Activity")
        assertTrue("its tab shown: it runs", a.active)
        tab("Devices")
        assertFalse(a.active)
    }

    @Test fun aCardThatTakesAPausedPageFromAHiddenViewRunsIt() {
        // The same card on two views: a theme change rebuilds the view on screen, which may take the hidden view's page.
        server.dashboardConfig = JSONObject("""{"views": [
            {"path": "a", "cards": [{"type": "custom:acme-a-card", "entity": "light.lounge_lamp"}]},
            {"path": "b", "cards": [{"type": "custom:acme-a-card", "entity": "light.lounge_lamp"}]}]}""")
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("view a built") { readyCount() == 1 && islandPages().size == 1 }
        p.load("$base/wall-test/b")
        awaitMain("view b built") { islandPages().size == 2 }
        val (a, b) = islandPages()
        assertFalse(a.active)
        slots(engines.single().islandServer).values.forEach { it.onConnected {} } // their documents ran

        vitroView(p).setUserTheme("night", true)
        idle()
        val open = openIslandPages()
        assertEquals("one view built, one page kept", 1, open.size)
        assertTrue("whichever page the shown card took runs", open.single().active)
        assertTrue(open.single().view.isAttachedToWindow)
        assertEquals("the other closes", 1, listOf(a, b).count { it.closed })
        assertOnePagePerIsland(p)
    }

    @Test
    @Config(sdk = [23, 27, 30, 34])
    fun handoffCoversIslandsAndIframesBeforeFallbackShowsAndUncoversAfterLeaveAndComposite() {
        showWindow(activity.window.decorView)
        fallback = RecordingEngine(surfaces = true, paints = false)
        server.dashboardConfig = JSONObject("""{"views": [{"path": "a", "cards": [
            {"type": "custom:acme-a-card", "entity": "light.lounge_lamp"},
            {"type": "iframe", "url": "https://example.org/", "title": "Frame"}]}]}""")
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("ready") { readyCount() == 1 && islandPages().size == 2 }
        val (island, iframe) = islandPages()
        hostOf(island).onFirstPaint()
        (island.view as ViewGroup).addView(object : View(activity), dev.glassworks.engine.ShowsPrivate {})
        val islandLoad = IslandLoad.of(island.view)!!
        val iframeLoad = IslandLoad.of(iframe.view)!!
        assertTrue("iframe starts covered until first paint", iframeLoad.covered)
        hostOf(iframe).onFirstPaint()
        assertFalse(islandLoad.covered)
        assertFalse(iframeLoad.covered)

        // Departure covers both slots before fallback shows; quick cancel uncovers immediately.
        val energy = "$base/todo"
        p.load(energy)
        idle()
        val ha = webPages().single()
        assertEquals(View.VISIBLE, ha.view.visibility)
        assertTrue(islandLoad.covered)
        assertTrue(iframeLoad.covered)
        assertEquals(null, island.view.foreground)
        assertEquals(null, iframe.view.foreground)
        p.load("$base/wall-test/a")
        idle()
        assertEquals(View.GONE, ha.view.visibility)
        assertFalse("quick cancel drops cover immediately", islandLoad.covered)
        assertFalse("quick cancel drops iframe cover immediately", iframeLoad.covered)

        // Full trip with async recorder.leave: surfaces show immediately on return, cover stays
        // until BOTH recorder.leave hides fp.view AND onFirstComposite arrives.
        p.load(energy)
        idleFor(HandoffCurtain.VEIL_DELAY_MS + HandoffCurtain.VEIL_FADE_IN_MS + 50)
        val haHost = hostOf(ha)
        haHost.readyPage(energy)
        settleHandoff()
        val seqs = mutableListOf<Int>()
        val recorderPort = object : dev.glassworks.engine.PagePort {
            override val url = energy
            override val topLevel = true
            override fun post(message: JSONObject) {
                if (message.optString("type") == "readRecorder") seqs += message.optInt("seq", -1)
            }
        }
        haHost.onConnect(recorderPort)
        // Acknowledge initial connect readback so recorder.leave issues its own refresh on Back.
        haHost.onPortMessage(recorderPort, JSONObject().put("type", "recorder").put("seq", seqs.last()))
        assertEquals(View.VISIBLE, ha.view.visibility)
        assertEquals(View.INVISIBLE, LoadWhenSized.surfaceIn(island.view)!!.visibility)

        val beforeLeave = seqs.size
        p.goBack()
        idleFor(HandoffCurtain.FADE_MS + 50)
        assertEquals("surface restores immediately, not postponed", View.VISIBLE, LoadWhenSized.surfaceIn(island.view)!!.visibility)
        assertEquals("fallback still visible during recorder.leave", View.VISIBLE, ha.view.visibility)
        assertTrue("covered while fallback is still visible", islandLoad.covered)
        assertTrue("iframe covered while fallback is still visible", iframeLoad.covered)
        assertTrue("recorder.leave requested", seqs.size > beforeLeave)

        // Composite alone does not uncover the JS-bridged island; frame + recorder.leave does.
        hostOf(island).onFirstComposite()
        hostOf(iframe).onFirstComposite()
        assertTrue("stays covered until fp.view hides", islandLoad.covered)
        assertTrue("iframe stays covered until fp.view hides", iframeLoad.covered)
        islandLoad.frame(islandLoad.surfaceGen)
        assertTrue("frame before fp.view hides stays covered", islandLoad.covered)

        // Second native navigation while recorder.leave is pending must NOT uncover before fp.view hides (Astra #1).
        p.load("$base/wall-test/a")
        idle()
        assertEquals("fallback still visible during pending recorder.leave", View.VISIBLE, ha.view.visibility)
        assertTrue("second nav must not drop cover while fp.view is visible", islandLoad.covered)
        assertTrue("second nav must not drop iframe cover while fp.view is visible", iframeLoad.covered)

        // recorder.leave completes -> fp.view hides -> both uncover immediately.
        haHost.onPortMessage(recorderPort, JSONObject().put("type", "recorder").put("seq", seqs.last()))
        idle()
        assertEquals(View.GONE, ha.view.visibility)
        assertFalse(islandLoad.covered)
        assertFalse(iframeLoad.covered)

        // Reverse order: recorder.leave finishes synchronously (no port), cover holds until frame / composite.
        p.load(energy)
        idleFor(HandoffCurtain.VEIL_DELAY_MS + HandoffCurtain.VEIL_FADE_IN_MS + 50)
        haHost.readyPage(energy)
        settleHandoff()
        // Interrupt the 250 ms return fade with a second native nav while recorder.leave is pending (Astra #1).
        haHost.onConnect(recorderPort)
        haHost.onPortMessage(recorderPort, JSONObject().put("type", "recorder").put("seq", seqs.last()))
        p.goBack()
        idleFor(HandoffCurtain.FADE_MS / 2)
        p.load("$base/wall-test/a")
        idle()
        assertEquals(View.VISIBLE, ha.view.visibility)
        assertTrue("mid-fade second nav keeps island covered until fp.view hides", islandLoad.covered)
        assertTrue("mid-fade second nav keeps iframe covered until fp.view hides", iframeLoad.covered)
        haHost.onPortMessage(recorderPort, JSONObject().put("type", "recorder").put("seq", seqs.last()))
        idle()
        assertEquals(View.GONE, ha.view.visibility)
        assertTrue("awaits frame after fp.view hides", islandLoad.covered)
        assertTrue("iframe awaits composite after fp.view hides", iframeLoad.covered)
        hostOf(island).onFirstComposite()
        assertTrue("onFirstComposite alone does not uncover JS island", islandLoad.covered)
        islandLoad.frame(islandLoad.surfaceGen)
        hostOf(iframe).onFirstComposite()
        assertFalse(islandLoad.covered)
        assertFalse(iframeLoad.covered)
        assertEquals(0, island.captures)
        assertEquals(0, iframe.captures)
        assertEquals(0, ha.captures)
    }

    @Test fun handoffCoversSidePathsOtherViewKillRebuildAndIndependentStalledIsland() {
        showWindow(activity.window.decorView)
        fallback = RecordingEngine(surfaces = true, paints = false)
        server.dashboardConfig = JSONObject("""{"views": [
            {"path": "a", "cards": [
                {"type": "custom:acme-a-card", "entity": "light.lounge_lamp"},
                {"type": "custom:acme-b-card", "entity": "light.lounge_lamp"}]},
            {"path": "b", "cards": [
                {"type": "iframe", "url": "https://example.org/", "title": "Other"}]}]}""")
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("ready") { readyCount() == 1 && islandPages().size == 2 }
        val (first, second) = islandPages()
        // Connect each island bridge separately by its own slot id so requests and replies are tracked independently.
        val allSlots = slots(engines.single().islandServer)
        fun slotOf(p: RecordingPage) = allSlots.getValue(p.loads.first().substringAfter("/__vitro/island/").substringBefore('?'))
        val firstSlot = slotOf(first)
        val secondSlot = slotOf(second)
        val firstFrames = mutableListOf<JSONObject>()
        val secondFrames = mutableListOf<JSONObject>()
        firstSlot.onConnected { msg -> if (msg.optString("type") == "frame") firstFrames += msg }
        secondSlot.onConnected { msg -> if (msg.optString("type") == "frame") secondFrames += msg }
        idle()
        hostOf(first).onFirstPaint()
        hostOf(second).onFirstPaint()
        val firstLoad = IslandLoad.of(first.view)!!
        val secondLoad = IslandLoad.of(second.view)!!
        assertFalse(firstLoad.covered)
        assertFalse(secondLoad.covered)

        // Two islands where only one replies through its bridge: first uncovers, second waits for its own 5 s timeout.
        val energy = "$base/todo"
        p.load(energy)
        idleFor(HandoffCurtain.VEIL_DELAY_MS + HandoffCurtain.VEIL_FADE_IN_MS + 50)
        val ha = webPages().single()
        hostOf(ha).readyPage(energy)
        settleHandoff()
        firstFrames.clear()
        secondFrames.clear()
        p.goBack()
        idleFor(HandoffCurtain.FADE_MS + 50)
        assertEquals(View.GONE, ha.view.visibility)
        assertTrue(firstLoad.covered)
        assertTrue(secondLoad.covered)
        assertEquals("first island asked for its own generation once", 1, firstFrames.size)
        assertEquals(firstLoad.surfaceGen, firstFrames.single().getInt("id"))
        assertEquals(first.view.height, firstFrames.single().getInt("height"))
        assertEquals("second island asked for its own generation once", 1, secondFrames.size)
        assertEquals(secondLoad.surfaceGen, secondFrames.single().getInt("id"))
        assertEquals(second.view.height, secondFrames.single().getInt("height"))
        firstSlot.onMessage(JSONObject().put("type", "frame").put("id", firstLoad.surfaceGen)) {}
        idle()
        assertFalse("island that answered through bridge uncovers independently", firstLoad.covered)
        assertTrue("second island stays covered until its own 5 s limit", secondLoad.covered)
        idleFor(IslandLoad.STALLED_MS + 50)
        assertFalse("stalled island uncovers at 5 s", secondLoad.covered)

        // Astra #4: theme rebuild (handOff) while awaiting restored frame preserves the wait on the adopting card.
        p.load(energy)
        idleFor(HandoffCurtain.VEIL_DELAY_MS + HandoffCurtain.VEIL_FADE_IN_MS + 50)
        hostOf(ha).readyPage(energy)
        settleHandoff()
        p.goBack()
        idleFor(HandoffCurtain.FADE_MS + 50)
        assertTrue(firstLoad.covered)
        val oldCard = islandCards(p).first()
        vitroView(p).setUserTheme("night", true)
        idle()
        assertNotSame(oldCard, islandCards(p).first())
        assertTrue("live island keeps the same IslandLoad across handOff", firstLoad === IslandLoad.of(first.view))
        assertTrue("adopted card keeps outstanding surface frame wait", firstLoad.covered)
        firstLoad.frame(firstLoad.surfaceGen)
        assertFalse(firstLoad.covered)
        secondLoad.frame(secondLoad.surfaceGen)

        // Astra #3: process killed while away behind HA -> replacement cold page needs BOTH onFirstPaint AND frame.
        p.load(energy)
        idleFor(HandoffCurtain.VEIL_DELAY_MS + HandoffCurtain.VEIL_FADE_IN_MS + 50)
        hostOf(ha).readyPage(energy)
        settleHandoff()
        hostOf(second).onContentGone(killed = true)
        idle()
        val rebuilt = islandPages().last { !it.closed && it !== first }
        val rebuiltLoad = IslandLoad.of(rebuilt.view)!!
        p.goBack()
        idleFor(HandoffCurtain.FADE_MS + 50)
        assertTrue("rebuilt cold page covered on return", rebuiltLoad.covered)
        hostOf(rebuilt).onFirstPaint()
        assertTrue("rebuilt cold page still waits for restored surface frame after FCP", rebuiltLoad.covered)
        rebuiltLoad.frame(rebuiltLoad.surfaceGen)
        assertFalse(rebuiltLoad.covered)
        firstLoad.frame(firstLoad.surfaceGen)

        // Astra #2: return from HA to a DIFFERENT native view (new iframe built during fade, then cached on next trip).
        p.load(energy)
        idleFor(HandoffCurtain.VEIL_DELAY_MS + HandoffCurtain.VEIL_FADE_IN_MS + 50)
        hostOf(ha).readyPage(energy)
        settleHandoff()
        p.load("$base/wall-test/b")
        idle()
        val otherIframe = islandPages().last { !it.closed && it !== first && it !== rebuilt }
        val otherLoad = IslandLoad.of(otherIframe.view)!!
        assertEquals("new iframe surface hidden during return fade", View.INVISIBLE, LoadWhenSized.surfaceIn(otherIframe.view)!!.visibility)
        idleFor(HandoffCurtain.FADE_MS + 50)
        assertEquals(View.VISIBLE, LoadWhenSized.surfaceIn(otherIframe.view)!!.visibility)
        assertTrue("new iframe on destination view awaits composite after restore", otherLoad.covered)
        hostOf(otherIframe).onFirstComposite()
        assertTrue("new cold iframe stays covered until first paint after composite", otherLoad.covered)
        hostOf(otherIframe).onFirstPaint()
        assertFalse(otherLoad.covered)

        // Cached destination view (view a is GONE while on b, then return from HA to cached view a).
        p.load(energy)
        idleFor(HandoffCurtain.VEIL_DELAY_MS + HandoffCurtain.VEIL_FADE_IN_MS + 50)
        hostOf(ha).readyPage(energy)
        settleHandoff()
        p.load("$base/wall-test/a")
        idleFor(HandoffCurtain.FADE_MS + 50)
        assertTrue("cached view island covered when selected after return", firstLoad.covered)
        firstLoad.frame(firstLoad.surfaceGen)
        assertFalse(firstLoad.covered)
    }

    @Test fun coldReloadDuringHandoverKeepsPendingFrameAfterFirstPaint() {
        showWindow(activity.window.decorView)
        fallback = RecordingEngine(surfaces = true, paints = false)
        server.dashboardConfig = JSONObject("""{"views": [{"path": "a", "cards": [
            {"type": "custom:acme-a-card", "entity": "light.lounge_lamp"}]}]}""")
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("ready") { readyCount() == 1 && islandPages().size == 1 }
        val island = islandPages().single()
        // Never connect the bridge so documentRan == false -> theme rebuild takes the reload=true path.
        hostOf(island).onFirstPaint()
        val energy = "$base/todo"
        p.load(energy)
        idleFor(HandoffCurtain.VEIL_DELAY_MS + HandoffCurtain.VEIL_FADE_IN_MS + 50)
        val ha = webPages().single()
        hostOf(ha).readyPage(energy)
        settleHandoff()
        p.goBack()
        idleFor(HandoffCurtain.FADE_MS + 50)
        val beforeReload = IslandLoad.of(island.view)!!
        assertTrue("returning island awaits frame", beforeReload.covered)

        vitroView(p).setUserTheme("night", true)
        idle()
        val afterReload = IslandLoad.of(island.view)!!
        assertNotSame("reload=true creates a replacement IslandLoad", beforeReload, afterReload)
        assertTrue("replacement IslandLoad keeps pending frame wait", afterReload.covered)
        hostOf(island).onLocationChange(island.loads.last())
        hostOf(island).onFirstPaint()
        assertTrue("FCP alone does not drop pending frame carried across reload handover", afterReload.covered)
        afterReload.frame(afterReload.surfaceGen)
        assertFalse(afterReload.covered)
    }

    @Test fun aPageInTheFallbackPausesEveryIsland() {
        server.dashboardConfig = JSONObject(twoViews)
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("ready") { readyCount() == 1 && islandPages().size == 1 }
        val a = islandPages().single()

        p.load("$base/todo")
        idle()
        assertFalse("under Home Assistant's own page the islands stop", a.active)
        assertFalse(a.closed)

        p.load("$base/wall-test/a")
        idle()
        assertTrue(a.active)

        // Behind another app no island runs, and the one on screen comes back with the panel.
        controller.pause().stop()
        idle()
        assertFalse(a.active)
        controller.restart().resume()
        idle()
        assertTrue(a.active)
    }

    @Test fun anIslandWhoseContentDiedGetsANewPageAndTheLiveOnesKeepTheirs() {
        server.dashboardConfig = JSONObject("""{"views": [
            {"path": "a", "cards": [{"type": "custom:acme-a-card", "entity": "light.lounge_lamp"},
                                    {"type": "custom:acme-c-card", "entity": "sensor.kitchen_temp"}]},
            {"path": "b", "cards": [{"type": "custom:acme-b-card", "entity": "sensor.kitchen_temp"}]}]}""")
        val p = page()
        p.load("$base/wall-test/b")
        awaitMain("view b built") { readyCount() == 1 && islandPages().size == 1 }
        val b = islandPages().single()
        p.load("$base/wall-test/a")
        awaitMain("view a built") { islandPages().size == 3 }
        val (a, c) = islandPages().drop(1)

        // One island's content process is killed (each island reports through its own host).
        hostOf(a).onContentGone(killed = true)
        idle()
        assertTrue("the dead page closes", a.closed)
        assertFalse("an island on the same view whose content lives keeps its page", c.closed)
        assertFalse("so does one on another view", b.closed)
        assertEquals("the dead island alone gets a new page", 4, islandPages().size)
        val a2 = islandPages()[3]
        assertTrue(a2.view.isAttachedToWindow)
        assertOnePagePerIsland(p)

        // A rebuild after the kill (the theme, or the dashboard coming back) never takes a dead page.
        vitroView(p).setUserTheme("night", true)
        idle()
        assertEquals(4, islandPages().size)
        assertFalse(a2.closed)
        assertFalse(c.closed)
        assertOnePagePerIsland(p)

        // A hidden view's dead island: its view is built again, with a new page, when it's shown.
        hostOf(b).onContentGone(killed = false)
        idle()
        assertTrue(b.closed)
        assertEquals("nothing opens for a view that isn't shown", 4, islandPages().size)
        p.load("$base/wall-test/b")
        awaitMain("view b rebuilt") { islandPages().size == 5 }
        assertOnePagePerIsland(p)
    }

    @Test fun anIslandWhosePageKeepsDyingGoesToHasFrontendInsteadOfReopening() {
        server.dashboardConfig = JSONObject("""{"views": [
            {"path": "a", "cards": [{"type": "custom:acme-a-card", "entity": "light.lounge_lamp"}]},
            {"path": "b", "cards": [{"type": "custom:acme-b-card", "entity": "sensor.kitchen_temp"}]}]}""")
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("view a built") { readyCount() == 1 && islandPages().size == 1 }

        // A first loss: the card gets a new page, as before.
        hostOf(islandPages().single()).onContentGone(killed = false)
        idle()
        assertEquals("a first loss reopens the card", 2, islandPages().size)
        val second = islandPages()[1]
        assertTrue(second.view.isAttachedToWindow)
        assertTrue("nothing went to HA's frontend yet", webPages().isEmpty())

        // A second loss within minutes: the card is given up, its view goes to HA's frontend, and no page reopens.
        hostOf(second).onContentGone(killed = false)
        idle()
        assertTrue(second.closed)
        assertEquals("no third page for it", 2, islandPages().size)
        assertTrue("its view is HA's frontend now", webPages().single().loads.any { it.endsWith("/wall-test/a") })
        assertTrue(openIslandPages().isEmpty())

        // Another view's island still draws natively.
        p.load("$base/wall-test/b")
        awaitMain("view b built") { islandPages().size == 3 }
        assertFalse(islandPages().last().closed)
    }

    /** #3362: a web card in an open pop-up stands over the view, not in it. */
    @Test fun aDeadIslandInAnOpenPopUpIsBuiltAgain() {
        server.dashboardConfig = JSONObject("""{"views": [{"path": "a", "cards": [{"type": "tile", "entity": "light.lounge_lamp"},
            {"type": "custom:bubble-card", "card_type": "pop-up", "hash": "#kitchen", "name": "Kitchen",
             "cards": [{"type": "custom:acme-a-card", "entity": "light.lounge_lamp"}, {"type": "custom:acme-b-card", "entity": "sensor.kitchen_temp"}]}]}]}""")
        val p = page()
        p.load("$base/wall-test/a#kitchen")
        awaitMain("the pop-up is open") { readyCount() == 1 && islandPages().size == 2 }
        val (first, other) = islandPages()
        hostOf(first).onContentGone(killed = false)
        idle()
        assertTrue(first.closed)
        assertEquals("the dead card has a new page, the other keeps its own", listOf(other, islandPages().last()), openIslandPages())
        assertTrue("the pop-up is still open", vitroView(p).popUps.sheet != null)
        assertOnePagePerIsland(p)
    }

    @Test fun repeatedContentProcessKillsStopReopeningAndHandOffToFrontend() {
        server.dashboardConfig = JSONObject("""{"views": [
            {"path": "a", "cards": [{"type": "custom:acme-a-card", "entity": "light.lounge_lamp"}]}]}""")
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("view a built") { readyCount() == 1 && islandPages().size == 1 }

        // First kill reopens the island.
        val first = islandPages().single()
        hostOf(first).onContentGone(killed = true)
        idle()
        assertTrue(first.closed)
        assertEquals("first kill reopens", 2, islandPages().size)
        assertTrue(webPages().isEmpty())

        // Second kill within the loss window stops reopening and hands the view to HA's frontend (no infinite loop; #1773).
        val second = islandPages().last()
        hostOf(second).onContentGone(killed = true)
        idle()
        assertTrue(second.closed)
        assertEquals("no third island opened on repeated kills", 2, islandPages().size)
        assertEquals("repeated kills hand off to HA's frontend", 1, webPages().size)
        assertTrue(openIslandPages().isEmpty())
    }

    @Test fun reloadClearsIslandGiveUpAndDrawsTheViewNativelyAgain() {
        server.dashboardConfig = JSONObject("""{"views": [
            {"path": "a", "cards": [{"type": "custom:acme-a-card", "entity": "light.lounge_lamp"}]}]}""")
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("view a built") { readyCount() == 1 && islandPages().size == 1 }

        // Two crashes give up on the island and hand the view to HA's frontend.
        hostOf(islandPages().last()).onContentGone(killed = false)
        idle()
        hostOf(islandPages().last()).onContentGone(killed = false)
        idle()
        assertEquals("two crashes hand the view to HA's frontend", 1, webPages().size)
        assertEquals(View.GONE, vitroView(p).visibility)
        assertTrue(openIslandPages().isEmpty())

        // Reload clears the give-up and brings the view back natively with a fresh island (#1549).
        p.reload()
        awaitMain("reloaded natively") { vitroView(p).visibility == View.VISIBLE && openIslandPages().size == 1 }
        idle()
        assertEquals("fresh island opened on reload", 3, islandPages().size)
        assertOnePagePerIsland(p)
    }

    /**
     * #1826: Reload tries a given-up card again once, whoever presses it (an automation can, on a schedule, through the
     * panel's button). One its page keeps dying after that retry too stays with HA's frontend on the next Reload: a
     * crashing island costs its crashes once more, not on every reload. Another island card still gets its own retry.
     */
    @Test fun anIslandGivenUpAgainAfterItsReloadStaysWithHasFrontend() {
        server.dashboardConfig = JSONObject("""{"views": [
            {"path": "a", "cards": [{"type": "custom:acme-a-card", "entity": "light.lounge_lamp"}]}]}""")
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("view a built") { readyCount() == 1 && islandPages().size == 1 }
        fun crashTwice() = repeat(2) {
            hostOf(islandPages().last()).onContentGone(killed = false)
            idle()
        }
        crashTwice()
        assertEquals("given up: HA's frontend", 1, webPages().size)
        p.reload()
        awaitMain("retried natively") { vitroView(p).visibility == View.VISIBLE && openIslandPages().size == 1 }

        // Its retry dies twice too: given up again.
        crashTwice()
        assertEquals(View.GONE, vitroView(p).visibility)
        assertTrue(openIslandPages().isEmpty())
        val pages = islandPages().size

        // The next Reload keeps it with HA's frontend: no new island page. Reload goes to the view on the main thread
        // (the dashboard is on screen: no fetch); a second of the main looper is far more than the retry above took.
        p.reload()
        repeat(20) { idle(); Thread.sleep(50) }
        assertEquals("no island page for it again", pages, islandPages().size)
        assertEquals(View.GONE, vitroView(p).visibility)
        assertTrue(webPages().single().loads.last().endsWith("/wall-test/a"))
    }

    /** #1826: another Home Assistant forgets every give-up, the retried ones too: its cards get their chances afresh. */
    @Test fun anotherHomeAssistantForgetsARetriedGiveUp() {
        val config = """{"views": [{"path": "a", "cards": [{"type": "custom:acme-a-card", "entity": "light.lounge_lamp"}]}]}"""
        server.dashboardConfig = JSONObject(config)
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("view a built") { readyCount() == 1 && islandPages().size == 1 }
        val islands = vitroView(p).islands
        val card = islandCards(p).single().islandConfig
        repeat(2) { islands.countIslandLoss(card, 0L) }
        islands.retryGiveUps()
        repeat(2) { islands.countIslandLoss(card, 0L) }
        islands.retryGiveUps()
        assertNotNull("given up again after its retry: kept", islands.gaveUpIslands[card.raw.toString()])
        islands.forgetServer()
        assertTrue(islands.gaveUpIslands.isEmpty())
        repeat(2) { islands.countIslandLoss(card, 0L) }
        islands.retryGiveUps()
        assertTrue("its first give-up on this one: retried", islands.gaveUpIslands.isEmpty())
    }

    /**
     * #1862 review: a retried card's losses count across Reloads, whatever their spacing: one loss before each of two
     * Reloads gives it up for good, not a fresh count each time (which let it crash on every Reload).
     */
    @Test fun aRetriedCardsLossesCountAcrossReloads() {
        server.dashboardConfig = JSONObject("""{"views": [{"path": "a", "cards": [{"type": "custom:acme-a-card", "entity": "light.lounge_lamp"}]}]}""")
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("view a built") { readyCount() == 1 && islandPages().size == 1 }
        val islands = vitroView(p).islands
        val card = islandCards(p).single().islandConfig
        repeat(2) { islands.countIslandLoss(card, 0L) }
        islands.retryGiveUps()
        assertNull("one loss after its retry: not yet", islands.countIslandLoss(card, 0L))
        islands.retryGiveUps()
        val hour = 60 * 60_000L // far outside the loss window
        assertNotNull("a second loss after its retry, a Reload and an hour between: given up", islands.countIslandLoss(card, hour))
        islands.retryGiveUps()
        assertNotNull("for good", islands.gaveUpIslands[card.raw.toString()])
    }

    /**
     * #1862 review: a view with several given-up cards comes back only once none of them stays given up; while one stays,
     * the view keeps that card's reason.
     */
    @Test fun aViewWithSeveralGivenUpCardsComesBackOnlyWhenNoneStays() {
        server.dashboardConfig = JSONObject("""{"views": [{"path": "a", "cards": [
            {"type": "custom:acme-a-card", "entity": "light.lounge_lamp"},
            {"type": "custom:acme-b-card", "entity": "light.lounge_lamp"},
            {"type": "custom:acme-c-card", "entity": "light.lounge_lamp"}]}]}""")
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("view a built") { readyCount() == 1 && islandPages().size == 3 }
        val vv = vitroView(p)
        val islands = vv.islands
        val view = vv.dashboard!!.views[0]
        val (a, b, c) = islandCards(p).map { it.islandConfig }.sortedBy { it.type }
        fun giveUp(card: dev.glassworks.engine.vitro.model.CardConfig) {
            val reason = (1..2).firstNotNullOf { islands.countIslandLoss(card, 0L) }
            islands.giveUpView(view, card, reason)
        }
        giveUp(a)
        giveUp(b)
        assertNotNull(islands.gaveUpReason(view))
        islands.retryGiveUps()
        assertNull("both retried: the view is back", islands.gaveUpReason(view))

        giveUp(a) // after its retry: stays
        giveUp(c) // a first give-up: retried
        islands.retryGiveUps()
        val reason = islands.gaveUpReason(view)
        assertNotNull("one card stays given up: so does the view", reason)
        assertTrue("with that card's reason: $reason", reason!!.contains(a.type))
        assertEquals(setOf(a.raw.toString()), islands.gaveUpIslands.keys.toSet())
    }

    @Test fun aHiddenViewsLiveIslandKeepsItsPageWhenASiblingDies() {
        server.dashboardConfig = JSONObject("""{"views": [
            {"path": "a", "cards": [{"type": "custom:acme-a-card", "entity": "light.lounge_lamp"},
                                    {"type": "custom:acme-c-card", "entity": "sensor.kitchen_temp"}]},
            {"path": "b", "cards": [{"type": "custom:acme-b-card", "entity": "sensor.kitchen_temp"}]}]}""")
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("view a built") { readyCount() == 1 && islandPages().size == 2 }
        val (a, c) = islandPages()
        p.load("$base/wall-test/b")
        awaitMain("view b built") { islandPages().size == 3 }

        // View a is hidden: its island a dies, its sibling c lives.
        hostOf(a).onContentGone(killed = true)
        idle()
        assertTrue(a.closed)
        assertFalse("the live sibling on the hidden view keeps its page", c.closed)
        assertEquals("nothing opens for a view that isn't shown", 3, islandPages().size)

        // Shown again: built anew, c handed over, a alone gets a new page.
        p.load("$base/wall-test/a")
        awaitMain("view a rebuilt") { islandPages().size == 4 }
        assertFalse(c.closed)
        assertTrue(c.view.isAttachedToWindow)
        assertTrue(c.active)
        assertOnePagePerIsland(p)
    }

    @Test fun aStaleViewWhoseEntitiesAreGoneStillBuildsWhenShown() {
        val config = """{"views": [
            {"path": "a", "cards": [{"type": "custom:acme-a-card", "entity": "light.lounge_lamp"},
                                    {"type": "custom:acme-c-card", "entity": "sensor.kitchen_temp"}]},
            {"path": "b", "title": "%s", "cards": [{"type": "custom:acme-b-card", "entity": "sensor.kitchen_temp"}]}]}"""
        server.dashboardConfig = JSONObject(config.format("B"))
        val p = page()
        p.load("$base/wall-test/b")
        awaitMain("view b built") { readyCount() == 1 && islandPages().size == 1 }
        // An edit: the dashboard is set again, and view a's first build after it doesn't wait (its states are there).
        server.dashboardConfig = JSONObject(config.format("Bee"))
        lovelaceUpdated()
        awaitMain("the edit is built") { readyCount() >= 2 }
        idle()
        p.load("$base/wall-test/a")
        awaitMain("view a built") { openIslandPages().size == 3 }
        p.load("$base/wall-test/b")
        idle()
        val (a, c) = islandPages().takeLast(2) // view a's, opened last
        fallback.opens[fallback.pages.indexOf(a)].host.onContentGone(killed = true)
        idle()
        assertTrue(a.closed)

        // Every entity view a names is gone from the store: the wait for a first build must not hide its tree.
        (p.javaClass.getDeclaredField("store").apply { isAccessible = true }.get(p) as EntityStore).clear()
        val before = islandPages().size
        p.load("$base/wall-test/a")
        idle()
        assertEquals("view a is built again now, a new page for the dead card", before + 1, islandPages().size)
        assertTrue(islandPages().last().view.isShown)
        assertFalse(c.closed)
        assertTrue("its live sibling is shown", c.view.isShown)
        assertOnePagePerIsland(p)
    }

    @Test fun islandsThatDieTogetherAreHandledOnce() {
        val p = page()
        p.load("$base/wall-test/wall")
        awaitMain("ready") { readyCount() == 1 && islandPages().size == 1 }
        val first = islandPages().single()
        val firstHost = fallback.opens[fallback.pages.indexOf(first)].host
        // The same report twice in one turn (a crash, then the kill): one new page.
        firstHost.onContentGone(killed = false)
        firstHost.onContentGone(killed = true)
        idle()
        assertTrue(first.closed)
        assertEquals(2, islandPages().size)
        assertOnePagePerIsland(p)
    }

    @Test fun aTokenRefreshedOnALiveConnectionReachesTheIslandsProxyAndPage() {
        // HA's access tokens last 30 minutes and the WebSocket never asks again: the page asks while it lives (A §1).
        var token = FakeHaServer.TOKEN
        val e = VitroEngine(
            fallback = fallback, settings = { settings }, enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(token)) }, socketFactory = server::connect,
        ).also { engines += it }
        e.keepAliveMs = 100
        val p = page(e)
        p.load("$base/wall-test/wall")
        awaitMain("ready") { readyCount() == 1 && islandPages().size == 1 }
        val sent = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
        slots(e.islandServer).values.single().onConnected { sent += it }
        sent.clear()
        fun session() = p.javaClass.getMethod("islandSession").invoke(p) as Pair<*, *>
        assertEquals(FakeHaServer.TOKEN, session().second)

        // The provider's cached token runs out and it hands out a refreshed one: the connection stays up.
        token = "refreshed-token"
        awaitMain("the island's page gets it") { sent.any { it.optString("type") == "auth" } }
        assertEquals("refreshed-token", sent.first { it.optString("type") == "auth" }.getString("token"))
        assertEquals("the island proxy sends it", "refreshed-token", session().second)
        val tokenFor = p.javaClass.getDeclaredMethod("tokenFor", String::class.java)
        assertEquals("images and streams use it", "refreshed-token", tokenFor.invoke(p, base))
        assertEquals("no reconnect needed", 1, server.connectUrls.size)
        // The same token on the next checks tells nobody again.
        val pings = server.commands("ping").size
        awaitMain("more checks") { server.commands("ping").size >= pings + 2 }
        assertEquals(1, sent.count { it.optString("type") == "auth" })

        // The proxy's way back from a 401: a forced refresh, handed to everyone the same way.
        token = "forced-token"
        val renewed = java.util.concurrent.CompletableFuture<Pair<String?, String?>>()
        e.renewIslandSession { renewed.complete(it) }
        assertEquals("forced-token", renewed.get(5, java.util.concurrent.TimeUnit.SECONDS).second)
    }

    @Test fun aReconnectWithNothingChangedBuildsNothingAgainAndKeepsTheIslandsPage() {
        // HA's frontend strings, served for this HA: each connection reads them again (A §3, G L1).
        val origin = base
        val files = mapOf(
            "$origin/" to """<script type="module" src="/frontend_latest/app.abc123.js"></script>""",
            "$origin/frontend_latest/app.abc123.js" to
                """JSON.parse('{"fragments":["lovelace"],"translations":{"en":{"nativeName":"English","hash":"e1"}}}')""",
            "$origin/static/translations/en-e1.json" to """{"state":{"default":{"unavailable":"Unavailable"}}}""",
            "$origin/static/translations/lovelace/en-e1.json" to "{}",
        )
        val indexReads = java.util.concurrent.atomic.AtomicInteger(0)
        HaFrontend.fetch = { url -> if (url == "$origin/") indexReads.incrementAndGet(); files[url]?.toByteArray() }
        try {
            val p = page()
            p.load("$base/wall-test/wall")
            try {
                awaitCondition("ready, strings in", timeoutMs = 30_000, tick = { idle() }) {
                    readyCount() == 1 && islandPages().isNotEmpty() && HaText.language != null && indexReads.get() >= 1
                }
            } catch (e: AssertionError) {
                throw AssertionError("${e.message}: ready ${readyCount()}, island pages ${islandPages().size}, " +
                    "language ${HaText.language}, index reads ${indexReads.get()}, fallback opens ${fallback.opens.size}", e)
            }
            Thread.sleep(100)
            idle()
            // The strings and the dashboard race on the first connection: strings that land after the view was built
            // build it again once, with a new island page (setLocale, the first words in place of none). That's the
            // first load, not the reconnect under test, so the baseline is taken once it has settled.
            val view = vitroView(p)
            val card = islandCards(p).single()
            val rebuilds = view.localeRebuilds
            val pages = islandPages().size

            // Counted before the drop: the reconnect's read can't land before the baseline.
            val reads = indexReads.get()
            server.dropConnection()
            server.awaitReconnect("reconnected, strings read again", tick = { idle() }) { readyCount() >= 2 && indexReads.get() > reads }
            Thread.sleep(200)
            idle()
            assertEquals("unchanged strings build nothing", rebuilds, view.localeRebuilds)
            assertSame("the view on screen is the same one", card, islandCards(p).single())
            assertEquals("the island's page wasn't reloaded", pages, islandPages().size)
            assertFalse(islandPages().last().closed)
        } finally {
            HaFrontend.reset()
            HaText.reset()
        }
    }

    @Test fun aRealLanguageChangeLoadsTheIslandsPageAgainInTheNewLocale() {
        // An island's hass.locale and <html lang> are written into its page when it loads: a kept page would keep the
        // old language while the native cards switch, so a real locale change loads the page again.
        val p = page()
        p.load("$base/wall-test/wall")
        awaitMain("ready") { readyCount() == 1 && islandPages().size == 1 }
        val first = islandPages().single()
        val view = vitroView(p)
        view.setLocale(dev.glassworks.engine.vitro.data.FrontendLocale(language = "de"), "UTC", HaText.wording)
        idle()
        assertEquals(1, view.localeRebuilds)
        assertTrue("the old page goes", first.closed)
        assertEquals("one new page for the island", 2, islandPages().size)
        assertOnePagePerIsland(p)
        // The same locale again (a reconnect, a repeated report) changes nothing.
        view.setLocale(dev.glassworks.engine.vitro.data.FrontendLocale(language = "de"), "UTC", HaText.wording)
        idle()
        assertEquals(1, view.localeRebuilds)
        assertEquals(2, islandPages().size)
    }

    @Test fun aReconnectWithANewTokenAndTheSameConfigSendsTheTokenToTheKeptIsland() {
        var token = FakeHaServer.TOKEN
        server.acceptedTokens = setOf(FakeHaServer.TOKEN, "refreshed-token")
        val e = VitroEngine(
            fallback = fallback, settings = { settings }, enabled = { true },
            tokenProvider = { _, done -> done(HaToken.Ok(token)) }, socketFactory = server::connect,
        ).also { engines += it }
        val p = page(e)
        p.load("$base/wall-test/wall")
        awaitMain("ready") { readyCount() == 1 && islandPages().size == 1 }
        val sent = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
        slots(e.islandServer).values.single().onConnected { sent += it }
        sent.clear()

        token = "refreshed-token"
        server.dropConnection()
        server.awaitReconnect("the token reaches the island", tick = { idle() }) { sent.any { it.optString("type") == "auth" } }
        server.awaitReconnect("refetched after reconnect", tick = { idle() }) { readyCount() >= 2 }
        assertEquals("refreshed-token", sent.first { it.optString("type") == "auth" }.getString("token"))
        assertEquals("the same page", 1, islandPages().size)
    }

    @Config(sdk = [30])
    @Test fun aWaitingIslandKeepsOnePixelAndRecoversBeforeTheErrorHasALayout() {
        fallback = RecordingEngine(surfaces = true)
        server.dashboardConfig = JSONObject(twoViews)
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("ready") { readyCount() == 1 && islandPages().size == 1 }
        val card = islandCards(p).single()
        val page = islandPages().single()
        val surface = (page.view as ViewGroup).getChildAt(0)
        val height = page.view.layoutParams.height
        card.showWaitingError("late")
        card.setShown(true)
        assertTrue(page.active)
        assertEquals(View.VISIBLE, surface.visibility)
        // Only one pixel shows, but the old buffer stays until the waiting tile has had a frame.
        assertEquals(height, page.view.layoutParams.height)
        assertEquals(1, page.view.clipBounds?.height())
        card.scriptArrived()
        idleFor(32)
        assertEquals(null, page.view.clipBounds)
        assertTrue(page.active)
        assertEquals(View.VISIBLE, surface.visibility)
        assertEquals(height, page.view.layoutParams.height)
        assertFalse(page.closed)

        card.showWaitingError("late")
        visibility(card, hidden = false)
        idleFor(48)
        assertTrue(page.active)
        assertEquals(1, page.view.layoutParams.height)
        val errorHeight = card.getChildAt(card.childCount - 1).height
        assertTrue(errorHeight > 0)
        card.scriptArrived()
        assertEquals(errorHeight, page.view.layoutParams.height)
        card.handleIslandMessage(JSONObject().put("type", "resize").put("height", 123)) {}
        idle()
        assertEquals(Math.round(123 * card.pageDp), page.view.layoutParams.height)
    }

    @Test fun anIslandHostsFirstContentPaintUncoversThePageItOwns() {
        showWindow(activity.window.decorView)
        fallback = RecordingEngine(paints = false)
        server.dashboardConfig = JSONObject(twoViews)
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("ready") { readyCount() == 1 && islandPages().size == 1 }
        val card = islandCards(p).single()
        val load = IslandLoad.of(islandPages().single().view)!!
        assertEquals(card.surfaceColor, load.fill!!.color)
        hostOf(islandPages().single()).onFirstPaint()
        assertEquals(null, load.fill)
    }

    @Test fun backCountsPaintAndTimeOnlyAfterTheSurfaceIsRestored() {
        showWindow(activity.window.decorView)
        fallback = RecordingEngine(paints = false, surfaces = true)
        server.dashboardConfig = JSONObject(twoViews)
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("ready") { readyCount() == 1 && islandPages().size == 1 }
        val card = islandCards(p).single()
        val page = islandPages().single()
        val load = IslandLoad.of(page.view)!!
        val surfaces = IslandSurfaces()
        assertTrue(load.fill != null)
        surfaces.hide(card)
        card.setShown(false)
        card.setShown(true)
        assertEquals(View.INVISIBLE, LoadWhenSized.surfaceIn(page.view)!!.visibility)
        assertEquals(null, load.fill)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(5200))
        surfaces.show()
        assertTrue(load.fill != null)
        surfaces.hide(card)
        hostOf(page).onFirstPaint()
        surfaces.show()
        assertTrue("restored surface stays covered until JS frame reply", load.fill != null)
        hostOf(page).onFirstComposite()
        assertTrue("onFirstComposite is only a hint for JS-bridged islands", load.fill != null)
        load.frame(load.surfaceGen)
        assertEquals(null, load.fill)
    }

    @Test fun aWaitingIslandLosesItsSurfaceOnlyWhileTheFallbackIsInFront() {
        fallback = RecordingEngine(surfaces = true)
        server.dashboardConfig = JSONObject(twoViews)
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("ready") { readyCount() == 1 && islandPages().size == 1 }
        val card = islandCards(p).single()
        val page = islandPages().single()
        val surface = (page.view as ViewGroup).getChildAt(0)
        fun visit(url: String) {
            p.load(url)
            idle()
            settleHandoff()
        }
        card.showWaitingError("late")
        visit("$base/todo")
        card.scriptArrived()
        assertFalse(page.active)
        assertEquals(View.INVISIBLE, surface.visibility)
        visit("$base/wall-test/a")
        assertTrue(page.active)
        assertEquals(View.VISIBLE, surface.visibility)

        visit("$base/todo")
        card.showWaitingError("late")
        visit("$base/wall-test/a")
        assertTrue(page.active)
        assertEquals(View.VISIBLE, surface.visibility)
        assertEquals(1, page.view.layoutParams.height)
        card.scriptArrived()
        assertTrue(page.active)
        assertEquals(View.VISIBLE, surface.visibility)
    }

    @Test fun islandsReopenedBehindTheFallbackPageStayHiddenUntilTheDashboardIsBack() {
        fallback = RecordingEngine(surfaces = true)
        server.dashboardConfig = JSONObject(twoViews)
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("ready") { readyCount() == 1 && islandPages().size == 1 }
        val a = islandPages().single()
        p.load("$base/todo")
        idle()

        // The island's content process dies while Home Assistant's page is in front: its view is built again behind it.
        fallback.opens[fallback.pages.indexOf(a)].host.onContentGone(killed = true)
        idle()
        assertEquals(2, islandPages().size)
        val a2 = islandPages()[1]
        fun surface(page: RecordingPage) = (page.view as ViewGroup).getChildAt(0) as android.view.SurfaceView
        assertEquals("the new island's surface stays hidden under the fallback page (Android 6 would show it)",
            View.INVISIBLE, surface(a2).visibility)
        assertFalse("and it doesn't run", a2.active)

        // Back to the dashboard: the island shows and runs.
        p.load("$base/wall-test/a")
        idle()
        // Once the native view has faded in over HA's page (#1892).
        settleHandoff()
        assertEquals(View.VISIBLE, surface(a2).visibility)
        assertTrue(a2.active)
        assertOnePagePerIsland(p)
    }

    @Test fun theActivityGoingClosesEveryIslandAndTheFallbackPage() {
        server.dashboardConfig = JSONObject(twoViews)
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("ready") { readyCount() == 1 && islandPages().size == 1 }
        p.load("$base/wall-test/b")
        awaitMain("view b built") { islandPages().size == 2 }
        p.load("$base/todo")
        idle()
        val fallbackPage = fallback.pages[fallback.opens.indexOfFirst { it.background != Color.TRANSPARENT }]

        controller.pause().stop().destroy()
        idle()

        assertTrue(islandPages().all { it.closed })
        assertTrue(fallbackPage.closed)
        assertTrue(slots(engines.single().islandServer).isEmpty())
    }

    // ---- The card on its own

    private fun context(
        store: EntityStore,
        server: VitroIslandServer,
        dark: Boolean,
        pages: MutableList<RecordingPage>,
        token: () -> String? = { null },
        calls: MutableList<String> = ArrayList(),
        tokenWatchers: MutableSet<() -> Unit> = HashSet(),
        onWatchAll: () -> Unit = {},
        watched: MutableList<String> = ArrayList(),
    ) = VitroCardContext(
        context = activity, haBase = base, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), dark),
        resources = emptyList(), accessToken = token, callService = { d, s, _, _ -> calls += "$d.$s" }, navigate = {},
        openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
        islandServer = server, openIslandPage = { RecordingPage(activity).also { pages += it } },
        watchAllEntities = { calls += "watchAll"; onWatchAll() },
        watchRegistries = { _ -> calls += "registries"; { calls += "registries released" } },
        watchToken = { onChange -> tokenWatchers += onChange; { tokenWatchers -= onChange } },
        watchEntity = { watched += it },
    )

    private fun lamp(state: String) = dev.glassworks.engine.vitro.data.EntityState("light.lounge_lamp", state, emptyMap())

    private val cardJson = """{"type": "custom:acme-card", "entity": "light.lounge_lamp"}"""

    private fun viewport(child: View, width: Int = 300, height: Int = 300): FrameLayout {
        val port = FrameLayout(activity).apply { addView(child) }
        activity.setContentView(FrameLayout(activity).apply { addView(port, width, height) })
        idle()
        return port
    }

    private fun FrameLayout.move(x: Int = 0, y: Int = 0) {
        scrollTo(x, y)
        org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(viewTreeObserver, "dispatchOnScrollChanged")
    }

    @Test @Config(qualifiers = "mdpi")
    fun scrollingPausesOnceAndResumesBeforeTheIslandReturnsWithCurrentState() {
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        val pages = ArrayList<RecordingPage>()
        val store = EntityStore().apply { putLocal(lamp("on")) }
        val card = WebIslandCardView(context(store, islands, false, pages), LovelaceParser.parseCard(JSONObject(cardJson)))
        val port = viewport(card)
        val sent = ArrayList<JSONObject>()
        slots(islands).values.single().onConnected { sent += it }
        idle()
        val calls = pages.single().actives
        calls.clear()
        val end = card.bottom
        assertTrue(end > 0)
        port.move(y = end + 80)
        assertTrue("keep a nearby page warm", calls.isEmpty())
        port.move(y = end + 240)
        assertEquals(listOf(false), calls.toList())
        visibility(card, hidden = true)
        idle()
        store.putLocal(lamp("off"))
        assertEquals("off", sent.last { it.getString("type") == "patch" }
            .getJSONObject("states").getJSONObject("light.lounge_lamp").getString("state"))
        repeat(12) { port.move(y = end + 160 + it % 2) }
        assertEquals("still asleep", listOf(false), calls.toList())
        port.move(y = end + 96)
        assertEquals("reactivate before the first pixel", listOf(false, true), calls.toList())
        repeat(12) { port.move(y = end + 160 + it % 2) }
        port.move()
        assertEquals("no chatter in the overlap", listOf(false, true), calls.toList())
        assertFalse(pages.single().closed)
    }

    @Test fun aScrolledAwayPageThatFinishesLoadingOrGetsANewSurfaceStaysPaused() {
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        val pages = ArrayList<RecordingPage>()
        val card = WebIslandCardView(context(EntityStore(), islands, false, pages), LovelaceParser.parseCard(JSONObject(cardJson)))
        val port = viewport(card)
        port.move(y = card.bottom + 2000)
        val calls = pages.single().actives
        assertEquals(listOf(false), calls.toList())
        // Gecko can drop the initial setActive while loading, and a fresh surface activates its session.
        slots(islands).values.single().onConnected {}
        idle()
        assertEquals(listOf(false, false), calls.toList())
        visibility(card, hidden = false)
        idle()
        assertEquals(listOf(false, false, false), calls.toList())
        visibility(card, hidden = true)
        idle()
        port.move()
        idleFor(WebIslandCardView.SHOW_RETRY_MS + 1)
        assertEquals("retry until Gecko confirms the page is visible", listOf(true, true), calls.takeLast(2))
    }

    @Test fun anOffscreenIframeStaysPausedWhenItsLoadFinishes() = checkIframePause("load")

    @Test fun anOffscreenIframeStaysPausedWhenGeckoRecreatesItsSurface() = checkIframePause("visibilitychange")

    private fun checkIframePause(event: String) {
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        val pages = ArrayList<RecordingPage>()
        val frame = IframeCardView(context(EntityStore(), islands, false, pages),
            LovelaceParser.parseCard(JSONObject("""{"type":"iframe","url":"https://example.com/"}""")))
        val port = viewport(frame)
        val page = pages.single()
        port.move(y = frame.bottom + 2000)
        assertFalse(page.active)

        // Run only the outer document's script. Its event goes through the real loopback slot.
        val script = frame.html.substringAfter("<script>", "").substringBefore("</script>")
        fun notifyPage() {
            val js = """
                const window = new EventTarget(), document = new EventTarget();
                const location = new URL(process.env.SLOT);
                document.hidden = false;
                $script
                const event = '$event';
                (event === 'load' ? window : document).dispatchEvent(new Event(event));
            """.trimIndent()
            val (exit, output) = IslandNode.run(IslandNode.require(), listOf("-e", js), mapOf("SLOT" to page.loads.single()))
            assertEquals(output, 0, exit)
        }
        page.setActive(true) // Gecko acted independently of the viewport.
        notifyPage()
        idle()
        assertFalse("Gecko's $event woke the off-screen iframe", page.active)

        // The main thread can scroll the page back before processing a notification.
        notifyPage()
        port.move()
        idle()
        assertTrue("a late $event paused a visible iframe", page.active)
    }

    @Test @Config(qualifiers = "hdpi")
    fun anIframeUsesDensityForBothScrollMargins() {
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        val pages = ArrayList<RecordingPage>()
        val frame = IframeCardView(context(EntityStore(), islands, false, pages),
            LovelaceParser.parseCard(JSONObject("""{"type":"iframe","url":"https://example.com/"}""")))
        val port = viewport(frame)
        val page = pages.single()
        port.move(y = frame.bottom + 287)
        assertTrue("less than 192 dp away", page.active)
        port.move(y = frame.bottom + 289)
        assertFalse(page.active)
        port.move(y = frame.bottom + 193)
        assertFalse(page.active)
        port.move(y = frame.bottom + 191)
        assertTrue("less than 128 dp away", page.active)
    }

    @Test fun anIframeRetriesADroppedResumeOnceUnlessHiddenAgain() {
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        val pages = ArrayList<RecordingPage>()
        val frame = IframeCardView(context(EntityStore(), islands, false, pages),
            LovelaceParser.parseCard(JSONObject("""{"type":"iframe","url":"https://example.com/"}""")))
        val port = viewport(frame)
        val page = pages.single()
        port.move(y = frame.bottom + 2000)
        port.move()
        assertTrue("wake immediately", page.active)
        page.setActive(false) // The first wake did not reach the browser during load.
        page.actives.clear()
        idleFor(WebIslandCardView.SHOW_RETRY_MS * 3)
        assertEquals("retry the dropped resume once", listOf(true), page.actives.toList())
        port.move(y = frame.bottom + 2000)
        port.move()
        frame.setShown(false)
        idleFor(WebIslandCardView.SHOW_RETRY_MS * 2)
        assertFalse("the retry cannot override a host pause", page.active)
    }

    @Test @Config(qualifiers = "mdpi")
    fun aNestedHorizontalClipPausesTheIframeAndScrollingCannotOverrideTheHost() {
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        val pages = ArrayList<RecordingPage>()
        val frame = IframeCardView(context(EntityStore(), islands, false, pages),
            LovelaceParser.parseCard(JSONObject("""{"type":"iframe","url":"https://example.com/"}""")))
        val row = FrameLayout(activity).apply {
            layoutParams = FrameLayout.LayoutParams(1000, 200)
            addView(frame, FrameLayout.LayoutParams(200, 150).apply { leftMargin = 600 })
        }
        val port = viewport(row)
        val calls = pages.single().actives
        assertEquals("off to the right on first layout", listOf(false), calls.toList())
        port.move(x = 240)
        port.move(x = 1100)
        assertEquals(listOf(false, true, false), calls.toList())
        frame.setShown(false)
        port.move(x = 600)
        assertEquals("backgrounded", listOf(false, true, false), calls.toList())
        frame.setShown(true)
        assertEquals(listOf(false, true, false, true), calls.toList())
    }

    @Test @Config(qualifiers = "mdpi")
    fun aSwipeCardMovesItsSlidesWithoutScrollingTheWindow() {
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        val pages = ArrayList<RecordingPage>()
        val ctx = context(EntityStore(), islands, false, pages)
        val config = LovelaceParser.parseCard(JSONObject("""{"type":"custom:swipe-card","cards":[$cardJson,$cardJson]}"""))
        val swipe = SwipeCardView(ctx, config) { FrameLayout(activity).apply { addView(WebIslandCardView(ctx, it)) } }
        val port = viewport(swipe)
        idleFor(300)
        assertEquals(listOf(false), pages[1].actives.toList())
        fun drag(action: Int, x: Float) {
            val event = android.view.MotionEvent.obtain(0, 0, action, x, 100f, 0)
            try { swipe.onTouchEvent(event) } finally { event.recycle() }
        }
        drag(android.view.MotionEvent.ACTION_DOWN, 290f)
        drag(android.view.MotionEvent.ACTION_MOVE, 180f)
        assertEquals(listOf(false, true), pages[1].actives.toList())
        assertTrue(pages[0].actives.isEmpty())
        // A finger wavering at the snap point clips the neighbouring page on alternate moves.
        repeat(6) { drag(android.view.MotionEvent.ACTION_MOVE, 290f - it % 2) }
        assertEquals("no flapping at the snap point", listOf(false, true), pages[1].actives.toList())
        // A layout or scroll elsewhere in the window must respect the same grace period.
        drag(android.view.MotionEvent.ACTION_MOVE, 290f)
        swipe.forceLayout()
        swipe.layout(0, 0, swipe.width, swipe.height)
        swipe.viewTreeObserver.dispatchOnGlobalLayout()
        port.move()
        idleFor(60)
        assertTrue("still warm after a global layout and scroll", pages[1].active)
        drag(android.view.MotionEvent.ACTION_MOVE, 289f)
        idleFor(120)
        assertEquals("the returning slide cancels the pause", listOf(false, true), pages[1].actives.toList())
        drag(android.view.MotionEvent.ACTION_MOVE, -10f)
        swipe.viewTreeObserver.dispatchOnGlobalLayout()
        assertTrue("no inline pause", pages[0].active)
        idleFor(300)
        assertEquals(listOf(false), pages[0].actives.toList())
    }

    /** Two web cards in a swipe-card, the second beside the first and paused (#4288). */
    private inner class Slides {
        val pages = ArrayList<RecordingPage>()
        private val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        private val ctx = context(EntityStore(), islands, false, pages)
        private val cards = ArrayList<WebIslandCardView>()
        val swipe = SwipeCardView(ctx, LovelaceParser.parseCard(JSONObject("""{"type":"custom:swipe-card","cards":[$cardJson,$cardJson]}"""))) {
            FrameLayout(activity).apply { addView(WebIslandCardView(ctx, it).also(cards::add)) }
        }
        val second get() = cards[1]
        val page get() = pages[1]

        init {
            viewport(swipe, height = 900)
            idleFor(300)
            assertEquals(listOf(false), page.actives.toList())
            page.actives.clear()
        }

        fun grow(height: Int) = second.grow(height)
        fun drag(action: Int, x: Float) {
            val event = android.view.MotionEvent.obtain(0, 0, action, x, 100f, 0)
            try { swipe.onTouchEvent(event) } finally { event.recycle() }
        }
    }

    private fun WebIslandCardView.grow(to: Int) {
        handleIslandMessage(JSONObject().put("type", "resize").put("height", to)) {}
        idle()
        assertEquals(to, height)
    }

    @Test @Config(qualifiers = "mdpi")
    fun aSlideThatGrowsOffScreenWakesToPaintAndSleepsAgain() {
        val s = Slides()
        s.grow(400)
        assertEquals("awake to paint", listOf(true), s.page.actives.toList())
        idleFor(900)
        assertEquals(listOf(true), s.page.actives.toList())
        idleFor(150)
        assertEquals("and asleep again", listOf(true, false), s.page.actives.toList())
        idleFor(30_000)
        assertEquals("once", listOf(true, false), s.page.actives.toList())
        assertTrue("the slide in view was never touched", s.pages[0].actives.isEmpty())
    }

    @Test @Config(qualifiers = "mdpi")
    fun aSlideThatKeepsChangingSizeSleepsMostOfTheTime() {
        val s = Slides()
        s.grow(400)
        idleFor(600)
        s.grow(410)
        idleFor(600)
        assertEquals("changes close together are one go", listOf(true), s.page.actives.toList())
        idleFor(600)
        assertEquals(listOf(true, false), s.page.actives.toList())

        s.page.actives.clear()
        var awake = 0
        for (i in 1..600) {
            if (i % 5 == 0) s.grow(400 + i % 7)
            idleFor(100)
            if (s.page.actives.lastOrNull() == true) awake++
        }
        assertTrue("awake for ${awake / 10.0} of 60 s", awake in 80..120)
        s.page.actives.clear()
        idleFor(15_000)
        assertFalse("the last change over, it sleeps", s.page.active)
        idleFor(60_000)
        assertTrue("for good", s.page.actives.size <= 2)
    }

    @Test @Config(qualifiers = "mdpi")
    fun aSlideThatGrowsInAHiddenDashboardPaintsOnceTheDashboardShows() {
        val s = Slides()
        s.second.setShown(false)
        s.page.actives.clear()
        s.grow(400)
        idleFor(5_000)
        assertTrue("paused stays paused", s.page.actives.none { it })
        s.second.setShown(true)
        assertTrue(s.page.active)
        // Hidden again before the second is over: it's still owed.
        idleFor(300)
        s.second.setShown(false)
        s.page.actives.clear()
        idleFor(5_000)
        assertTrue(s.page.actives.none { it })
        s.second.setShown(true)
        idleFor(900)
        assertTrue(s.page.active)
        idleFor(200)
        assertFalse(s.page.active)
    }

    @Test @Config(qualifiers = "mdpi")
    fun aSlideSwipedInWhileItPaintsStaysAwake() {
        val s = Slides()
        s.grow(400)
        idleFor(500)
        s.drag(android.view.MotionEvent.ACTION_DOWN, 290f)
        s.drag(android.view.MotionEvent.ACTION_MOVE, 100f)
        idleFor(5_000)
        assertEquals(listOf(true), s.page.actives.toList())
        // Out again, long painted: it sleeps after the usual moment.
        s.drag(android.view.MotionEvent.ACTION_MOVE, 290f)
        idleFor(150)
        assertEquals(listOf(true, false), s.page.actives.toList())
    }

    @Test @Config(qualifiers = "mdpi")
    fun aSlideThatLeavesTheWindowWhileItPaintsIsLeftAlone() {
        val s = Slides()
        s.grow(400)
        (s.swipe.parent as FrameLayout).removeView(s.swipe)
        s.page.actives.clear()
        idleFor(5_000)
        assertTrue(s.page.actives.isEmpty())
    }

    @Test @Config(qualifiers = "mdpi")
    fun aCardThatGrowsWhileScrolledAwayPaintsToo() {
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        val pages = ArrayList<RecordingPage>()
        val island = WebIslandCardView(context(EntityStore(), islands, false, pages), LovelaceParser.parseCard(JSONObject(cardJson)))
        val box = FrameLayout(activity).apply { addView(island, FrameLayout.LayoutParams(300, FrameLayout.LayoutParams.WRAP_CONTENT)) }
        val port = viewport(box, height = 900)
        val actives = pages.single().actives
        port.move(y = -3000)
        assertEquals(listOf(false), actives.toList())
        island.grow(400)
        assertEquals("awake to paint", listOf(false, true), actives.toList())
        idleFor(1_050)
        assertEquals(listOf(false, true, false), actives.toList())

        // Hidden by a condition or a closed pop-up, it paints as it shows.
        box.visibility = android.view.View.GONE
        island.setShown(false)
        actives.clear()
        island.handleIslandMessage(JSONObject().put("type", "resize").put("height", 500)) {}
        idleFor(30_000)
        assertTrue(actives.none { it })
    }

    /** The cards further down a view don't all paint as it opens and they learn their heights. */
    @Test @Config(qualifiers = "mdpi")
    fun aCardBelowTheWindowSleepsAsItLearnsItsHeightUntilItWasScrolledTo() {
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        val pages = ArrayList<RecordingPage>()
        val island = WebIslandCardView(context(EntityStore(), islands, false, pages), LovelaceParser.parseCard(JSONObject(cardJson)))
        val view = FrameLayout(activity).apply {
            layoutParams = FrameLayout.LayoutParams(300, 4000)
            addView(island, FrameLayout.LayoutParams(300, FrameLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = 3000 })
        }
        val port = viewport(view, height = 900)
        val actives = pages.single().actives
        assertEquals("below the window from the start", listOf(false), actives.toList())
        island.grow(400)
        idleFor(30_000)
        assertEquals("it learns its height asleep", listOf(false), actives.toList())

        port.move(y = 3000)
        idleFor(5_000)
        port.move()
        idleFor(5_000)
        assertEquals("nothing was owed", listOf(false, true, false), actives.toList())
        island.grow(500)
        assertEquals("now it paints", listOf(false, true, false, true), actives.toList())
        idleFor(1_050)
        assertEquals(listOf(false, true, false, true, false), actives.toList())
    }

    @Test fun aCardMovedWithinTheLayoutKeepsItsIslandAndOneThatLeavesClosesIt() {
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        val pages = ArrayList<RecordingPage>()
        val store = EntityStore()
        var token = "first-token"
        val watchers = HashSet<() -> Unit>()
        val island = WebIslandCardView(
            context(store, islands, dark = true, pages, token = { token }, tokenWatchers = watchers),
            LovelaceParser.parseCard(JSONObject(cardJson)),
        )
        val left = FrameLayout(activity)
        val right = FrameLayout(activity)
        activity.setContentView(FrameLayout(activity).apply { addView(left); addView(right) })
        left.addView(island)
        idle()

        val sent = ArrayList<JSONObject>()
        slots(islands).values.single().onConnected { sent += it }
        sent.clear()

        // A layout that moves its cards between columns detaches and attaches them at once.
        left.removeView(island)
        right.addView(island)
        idle()
        assertFalse(pages.single().closed)
        assertEquals(1, slots(islands).size)
        // Detach drops callbacks even on a kept page. The store did not change, so there is no reseed.
        assertEquals(listOf("discardActions"), sent.map { it.getString("type") })
        sent.clear()

        // A new token arrives while the card is off the tree, with no state change: its watcher was off, so the card
        // sends auth when it's back without re-sending an unchanged snapshot.
        right.removeView(island)
        assertTrue("no token watcher while detached", watchers.isEmpty())
        token = "second-token"
        left.addView(island)
        idle()
        assertEquals(listOf("discardActions", "auth"), sent.map { it.getString("type") })
        assertEquals("second-token", sent.last().getString("token"))
        sent.clear()

        // A state change while detached DOES reseed on re-attach so the page catches up.
        left.removeView(island)
        store.putLocal(lamp("off"))
        right.addView(island)
        idle()
        assertEquals(listOf("discardActions", "snapshot"), sent.map { it.getString("type") })
        assertEquals("off", sent.last().getJSONObject("states").getJSONObject("light.lounge_lamp").getString("state"))
        assertFalse(pages.single().closed)

        right.removeView(island)
        idle()
        assertTrue("a card that left the tree closes its page", pages.single().closed)
        assertTrue(slots(islands).isEmpty())
    }

    @Test fun aBubblePageBuiltForOneViewIsNeverHandedToAnother() {
        // Greptile on #799: an island's page carries the layout Bubble picks for its view (islandConfig), but pages were
        // pooled by the card's own config: after a sections view and then a masonry one, the sections page (large) was
        // handed to the masonry card. The key is now the config the page was built with.
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        val pages = ArrayList<RecordingPage>()
        val bubble = LovelaceParser.parseCard(JSONObject("""{"type": "custom:bubble-card", "card_type": "button", "button_type": "slider", "entity": "light.a"}"""))
        val ctx = context(EntityStore(), islands, dark = true, pages).also { it.viewType = "sections" }
        val handed = WebIslandCardView(ctx, bubble).handOff()!!
        assertEquals(WebIslandCardView.keyOf(bubble, false, "sections"), handed.key)
        assertTrue("built large", handed.key.contains("\"card_layout\":\"large\""))
        assertTrue("a masonry view's card looks it up under another key", WebIslandCardView.keyOf(bubble, false, "masonry") != handed.key)
        assertTrue(WebIslandCardView.keyOf(bubble, false, null) != handed.key)
        // A sections view again, or a panel (Bubble's large too): the same page.
        assertEquals(handed.key, WebIslandCardView.keyOf(bubble, false, "panel"))
        // A card that reads nothing from the view keeps one key in every view.
        val other = LovelaceParser.parseCard(JSONObject("""{"type": "custom:acme-card", "entity": "light.a"}"""))
        assertEquals(WebIslandCardView.keyOf(other, false, "masonry"), WebIslandCardView.keyOf(other, false, "sections"))
    }

    @Test fun aHandedOffIslandMovesToTheNextBuildOfTheCardInItsTheme() {
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        val pages = ArrayList<RecordingPage>()
        val calls = ArrayList<String>()
        val store = EntityStore()
        val config = LovelaceParser.parseCard(JSONObject(cardJson))
        val old = WebIslandCardView(context(store, islands, dark = true, pages, calls = calls), config)
        val page = pages.single()
        slots(islands).values.single().onConnected {} // its document ran
        // The page walks hass.states and reads the registries: it asks for both once.
        old.handleIslandMessage(JSONObject().put("type", "watchAll")) {}
        old.handleIslandMessage(JSONObject().put("type", "registries")) {}
        assertEquals(listOf("watchAll", "registries"), calls)
        calls.clear()

        val handed = old.handOff()!!
        assertEquals("the old card gives the registry feed back", listOf("registries released"), calls)
        calls.clear()
        // Until the next build takes it, what the page sends reaches no card.
        slots(islands).values.single().onMessage(JSONObject().put("type", "callService").put("domain", "light").put("service", "turn_off")) {}
        assertTrue(calls.isEmpty())
        assertEquals(WebIslandCardView.keyOf(config, false, null), handed.key)
        assertTrue("the page left the old card", page.view.parent == null)
        old.release() // the old card going does nothing to the page it handed off
        assertFalse(page.closed)

        val next = WebIslandCardView(context(store, islands, dark = false, pages, calls = calls), LovelaceParser.parseCard(JSONObject(cardJson)), adopted = handed)
        assertEquals("no new page", 1, pages.size)
        assertEquals("the new card keeps up what the page asked for", listOf("watchAll", "registries"), calls)
        assertSame(next, page.view.parent)
        assertEquals("loaded once, by the first card", 1, page.loads.size)
        val sent = ArrayList<JSONObject>()
        slots(islands).values.single().onConnected { sent += it }
        assertEquals("theme", sent.first().getString("type"))
        assertFalse("the new card's light theme", sent.first().getBoolean("dark"))

        next.release()
        assertTrue(page.closed)
        assertTrue(slots(islands).isEmpty())
    }

    @Test fun aHandedOffPageKeepsTheEntitiesItReadAtRuntime() {
        // The page asks for an entity once per bridge, as its card first reads it: the next build of the card seeds and
        // follows what the page read under the card before it, so the page never loses a state on a hand-over.
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        val pages = ArrayList<RecordingPage>()
        val store = EntityStore().apply {
            putLocal(lamp("on"))
            putLocal(dev.glassworks.engine.vitro.data.EntityState("sensor.hall", "21", emptyMap()))
            putLocal(dev.glassworks.engine.vitro.data.EntityState("light.kitchen", "off", emptyMap()))
        }
        val old = WebIslandCardView(context(store, islands, dark = true, pages), LovelaceParser.parseCard(JSONObject(cardJson)))
        val first = ArrayList<JSONObject>()
        val send: (JSONObject) -> Unit = { first += it }
        slots(islands).values.single().onConnected(send)
        assertEquals(setOf("light.lounge_lamp"), first.single { it.getString("type") == "snapshot" }.getJSONObject("states").keys().asSequence().toSet())
        old.handleIslandMessage(JSONObject().put("type", "watch").put("entity_id", "sensor.hall"), send)
        val handed = old.handOff()!!
        assertEquals(setOf("light.lounge_lamp", "sensor.hall"), handed.watchedEntities)
        // While it waits for the next build, the page reads another: its parked slot keeps the id.
        slots(islands).values.single().onMessage(JSONObject().put("type", "watch").put("entity_id", "light.kitchen")) {}
        slots(islands).values.single().onMessage(JSONObject().put("type", "watch").put("entity_id", "Not an id")) {}
        assertEquals(setOf("light.lounge_lamp", "sensor.hall", "light.kitchen"), handed.watchedEntities)

        val watched = ArrayList<String>()
        val next = WebIslandCardView(context(store, islands, dark = true, pages, watched = watched), LovelaceParser.parseCard(JSONObject(cardJson)), adopted = handed)
        idle()
        assertEquals("the read entities join the new build's subscription, once each", setOf("sensor.hall", "light.kitchen"), watched.toSet())
        assertEquals(2, watched.size)
        val sent = ArrayList<JSONObject>()
        slots(islands).values.single().onConnected { sent += it }
        assertEquals(setOf("light.lounge_lamp", "sensor.hall", "light.kitchen"), sent.single { it.getString("type") == "snapshot" }.getJSONObject("states").keys().asSequence().toSet())
        assertNotNull(next.patchFor(setOf("sensor.hall")))
        assertNotNull(next.patchFor(setOf("light.kitchen")))
        next.release()
    }

    @Test fun aPageThatConnectsBeforeTheParkedReadsAreCarriedStillGetsThem() {
        // The swap to the next build's slot ends the parked page's socket, and the page connects again at once: its
        // socket can be seeded before the build carries the ids the page read while parked (the second carryWatched).
        // The socket gets their states then; its own `watch` for them would find them added already.
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        val pages = ArrayList<RecordingPage>()
        val store = EntityStore().apply {
            putLocal(lamp("on"))
            putLocal(dev.glassworks.engine.vitro.data.EntityState("sensor.hall", "21", emptyMap()))
        }
        val old = WebIslandCardView(context(store, islands, dark = true, pages), LovelaceParser.parseCard(JSONObject(cardJson)))
        val handed = old.handOff()!!
        val next = WebIslandCardView(context(store, islands, dark = true, pages), LovelaceParser.parseCard(JSONObject(cardJson)), adopted = handed)
        val sent = ArrayList<JSONObject>()
        val send: (JSONObject) -> Unit = { sent += it }
        slots(islands).values.single().onConnected(send)
        assertFalse(sent.single { it.getString("type") == "snapshot" }.getJSONObject("states").has("sensor.hall"))
        sent.clear()
        // The parked page's read lands in the build's carry after that seed.
        next.carryWatched(setOf("sensor.hall"))
        assertEquals("21", sent.single { it.getString("type") == "patch" }.getJSONObject("states").getJSONObject("sensor.hall").getString("state"))
        next.handleIslandMessage(JSONObject().put("type", "watch").put("entity_id", "sensor.hall"), send)
        assertEquals("sent once", 1, sent.count { it.getString("type") == "patch" })
        next.release()
    }

    @Test fun cardModClassIslandKeepsThemePropertiesWithoutALocalRule() {
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        val parent = context(EntityStore(), islands, dark = true, ArrayList())
        val vars = parent.theme.vars + ("card-mod-card" to ":host(.hero) { --hero-color: red }")
        val ctx = VitroCardContext(parent.session, parent.scope.withTheme(parent.theme.copy(vars = vars)))
        ctx.cardVars = mapOf("hero-color" to "red")
        val card = LovelaceParser.parseCard(JSONObject("""{"type":"custom:mushroom-media-player-card",
            "entity":"media_player.study","card_mod":{"class":"hero"}}"""))
        WebIslandCardView(ctx, card)
        val sent = ArrayList<JSONObject>()
        slots(islands).values.single().onConnected { sent += it }
        assertTrue(sent.first().getString("css").contains("--hero-color: red;"))
    }

    @Test fun anIslandInAStackInCardGetsTheStacksLookAndTheVariablesAroundIt() {
        // 2026-11-28, a real dashboard: a Mushroom media player in a stack-in-card, an island, drew its own card where
        // HA draws it transparent. stack-in-card styles the ha-card of every card it holds, and the variables the cards
        // around it set reach it through HA's shadow roots: the island's page hears both in its theme message.
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        val pages = ArrayList<RecordingPage>()
        val ctx = context(EntityStore(), islands, dark = true, pages)
        // The stack's card_mod set these; the card's own card_mod sets --mush-icon-size, which card-mod applies itself.
        ctx.cardVars = mapOf("primary-text-color" to "#abcdef", "mush-icon-size" to "30px")
        val card = LovelaceParser.parseCard(JSONObject("""{"type": "custom:mushroom-media-player-card", "entity": "media_player.study",
            "card_mod": {"style": "ha-card { --mush-icon-size: 30px; background: none; border: none; }"}}"""))
        val island = WebIslandCardView(ctx, card)
        ctx.cardVars = emptyMap() // the view restores the scope after the build: the island keeps what it was built in
        island.makeSeamless(keepBackground = false, keepRadius = false)

        val sent = ArrayList<JSONObject>()
        slots(islands).values.single().onConnected { sent += it }
        val theme = sent.first()
        assertEquals("theme", theme.getString("type"))
        val stack = theme.getJSONObject("stack")
        assertFalse(stack.getBoolean("background"))
        assertFalse(stack.getBoolean("border_radius"))
        val css = theme.getString("css")
        assertTrue("the stack's variable reaches the card", css.contains("--primary-text-color: #abcdef;"))
        assertFalse("the card's own is card-mod's to set, on its ha-card", css.contains("--mush-icon-size"))
        assertTrue("HA's own dark variables are there", css.contains("--rgb-disabled-color: 70,70,70;"))

        // A page already connected hears it when the stack takes the card's surface after it.
        val before = slots(islands).keys.toSet()
        val other = WebIslandCardView(context(EntityStore(), islands, dark = true, pages), LovelaceParser.parseCard(JSONObject(cardJson)))
        val otherSent = ArrayList<JSONObject>()
        slots(islands).entries.single { it.key !in before }.value.onConnected { otherSent += it }
        assertTrue("a card in no stack", otherSent.first().isNull("stack"))
        otherSent.clear()
        other.makeSeamless(keepBackground = true, keepRadius = false)
        val restyled = otherSent.single { it.getString("type") == "theme" }
        assertTrue(restyled.getJSONObject("stack").getBoolean("background"))
        island.release()
        other.release()
    }

    @Test fun aHandedOffPageWhoseBridgeConnectsWhileTheNextCardIsBuiltIsSeeded() {
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        val pages = ArrayList<RecordingPage>()
        // HA hasn't answered yet: the seed is incomplete, so the socket is remembered for a second one.
        val store = EntityStore()
        val config = LovelaceParser.parseCard(JSONObject(cardJson))
        val old = WebIslandCardView(context(store, islands, dark = true, pages), config)
        slots(islands).values.single().onConnected {}
        old.handleIslandMessage(JSONObject().put("type", "watchAll")) {}
        val handed = old.handOff()!!

        // The kept page's bridge comes back on its own thread as soon as the slot answers to the next card, which may
        // be before that card's constructor is done: here, from inside it (the walk-all-states hand-over step).
        val sent = ArrayList<JSONObject>()
        var connected: Throwable? = null
        val ctx = context(store, islands, dark = true, pages, onWatchAll = {
            connected = runCatching { slots(islands).values.single().onConnected { sent += it } }.exceptionOrNull()
        })
        val next = WebIslandCardView(ctx, LovelaceParser.parseCard(JSONObject(cardJson)), adopted = handed)
        assertNull("the early bridge is seeded: $connected", connected)
        assertTrue(sent.any { it.getString("type") == "snapshot" && !it.getBoolean("complete") })
        // HA's answer lands: that early socket gets the complete snapshot too.
        activity.setContentView(next)
        idle()
        sent.clear()
        store.putLocal(lamp("on"))
        store.markSnapshot(setOf("light.lounge_lamp"))
        idle()
        assertTrue(sent.toString(), sent.any { it.getString("type") == "snapshot" && it.getBoolean("complete") })
        next.release()
    }

    @Test fun aHandedOffPageKeepsTheMinContentItReported() {
        // A layout-card grid's `1fr` column sizes by the island's min-content, which its page reports only on a
        // change: a new build of the card (a theme switch) that adopts the page starts from the last one.
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        val pages = ArrayList<RecordingPage>()
        val store = EntityStore()
        val old = WebIslandCardView(context(store, islands, dark = true, pages), LovelaceParser.parseCard(JSONObject(cardJson)))
        val first = ArrayList<JSONObject>()
        slots(islands).values.single().onConnected { first += it }
        old.wantMinContent()
        assertTrue("the page is asked", first.any { it.getString("type") == "minContent" })
        old.handleIslandMessage(JSONObject().put("type", "resize").put("height", 56).put("minWidth", 230.5)) {}
        idle()
        val wide = old.minContentWidthPx()
        assertTrue("reported: $wide", wide >= 230)
        val handed = old.handOff()!!

        val next = WebIslandCardView(context(store, islands, dark = false, pages), LovelaceParser.parseCard(JSONObject(cardJson)), adopted = handed)
        assertEquals("the next build starts from it", wide, next.minContentWidthPx())
        // It asks the page too, which answers every request (island-hass.test.mjs).
        val sent = ArrayList<JSONObject>()
        slots(islands).values.single().onConnected { sent += it }
        next.wantMinContent()
        assertTrue(sent.toString(), sent.any { it.getString("type") == "minContent" })
        next.release()
    }

    @Test fun aSnapshotThatCompletesBeforeTheNextCardListensStillSeedsItsEarlyBridge() {
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        val pages = ArrayList<RecordingPage>()
        val store = EntityStore()
        val old = WebIslandCardView(context(store, islands, dark = true, pages), LovelaceParser.parseCard(JSONObject(cardJson)))
        slots(islands).values.single().onConnected {}
        old.handleIslandMessage(JSONObject().put("type", "watchAll")) {}
        val handed = old.handOff()!!

        // The kept page's bridge connects while HA hasn't answered, and HA's answer lands before the new card has
        // registered its snapshot listener (both inside its constructor here).
        val sent = ArrayList<JSONObject>()
        val ctx = context(store, islands, dark = true, pages, onWatchAll = {
            slots(islands).values.single().onConnected { sent += it }
            store.putLocal(lamp("on"))
            store.markSnapshot(setOf("light.lounge_lamp"))
        })
        val next = WebIslandCardView(ctx, LovelaceParser.parseCard(JSONObject(cardJson)), adopted = handed)
        idle()
        assertTrue(sent.toString(), sent.any { it.getString("type") == "snapshot" && it.getBoolean("complete") })
        next.release()
    }

    @Test fun anIframesFirstRequestStillGetsItsFrameDuringHandoff() {
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        val pages = ArrayList<RecordingPage>()
        val store = EntityStore()
        val config = LovelaceParser.parseCard(JSONObject("""{"type":"iframe","url":"https://example.com/plan","allow":"fullscreen; camera"}"""))
        val old = IframeCardView(context(store, islands, dark = true, pages), config)
        val page = pages.single()
        val request = URL(page.loads.single())
        val wrapper = old.html

        // The server worker handles the first load after the old card leaves, before the new one takes the page.
        val handed = old.handOff()!!
        val response = request.readText()
        val next = IframeCardView(context(store, islands, dark = false, pages), config, adopted = handed)
        assertEquals("the original load must contain the frame", wrapper, response)
        assertSame(page.view, next.islandPageView)
        assertEquals("no second navigation", 1, page.loads.size)
        next.release()
    }

    @Test fun anIframesPageHandedOffPausedResumesWhenItsNextCardShows() {
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        val pages = ArrayList<RecordingPage>()
        val store = EntityStore()
        val config = LovelaceParser.parseCard(JSONObject("""{"type": "iframe", "url": "https://example.com/"}"""))
        val old = dev.glassworks.engine.vitro.cards.IframeCardView(context(store, islands, dark = true, pages), config)
        val page = pages.single()
        old.setShown(false)
        assertFalse(page.active)
        val handed = old.handOff()!!

        val next = dev.glassworks.engine.vitro.cards.IframeCardView(context(store, islands, dark = true, pages), config, adopted = handed)
        assertEquals("no new page", 1, pages.size)
        assertEquals("loaded once", 1, page.loads.size)
        assertFalse("still paused until its view shows", page.active)
        next.setShown(true)
        assertTrue("shown: the adopted page runs again", page.active)
        next.release()
        assertTrue(page.closed)
        assertTrue(slots(islands).isEmpty())
    }

    @Test fun aPageHandedOffBeforeItsDocumentRanLoadsTheIslandAgain() {
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        val pages = ArrayList<RecordingPage>()
        val store = EntityStore()
        val old = WebIslandCardView(context(store, islands, dark = true, pages), LovelaceParser.parseCard(JSONObject(cardJson)))
        val page = pages.single()
        val url = page.loads.single()
        // Handed off before its bridge ever connected: its first document may have come from the parked slot.
        val handed = old.handOff()!!
        WebIslandCardView(context(store, islands, dark = true, pages), LovelaceParser.parseCard(JSONObject(cardJson)), adopted = handed)
        assertEquals("the same page", 1, pages.size)
        assertEquals(2, page.loads.size)
        val replacement = page.loads.last()
        assertTrue(replacement.startsWith("$url?"))
        assertEquals(200, status(replacement))
        val load = IslandLoad.of(page.view)!!
        showWindow(activity.window.decorView)
        activity.setContentView(page.view.parent as View)
        load.locationChanged(url)
        load.painted()
        assertTrue("the previous document cannot uncover the new load", load.fill != null)
        load.locationChanged(replacement)
        load.painted()
        assertEquals(null, load.fill)
    }

    @Test fun aHandedOffIslandWhoseSlotIsGoneClosesAndTheCardOpensANewPage() {
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        val pages = ArrayList<RecordingPage>()
        val store = EntityStore()
        val old = WebIslandCardView(context(store, islands, dark = true, pages), LovelaceParser.parseCard(JSONObject(cardJson)))
        val handed = old.handOff()!!
        handed.close()

        WebIslandCardView(context(store, islands, dark = true, pages), LovelaceParser.parseCard(JSONObject(cardJson)), adopted = handed)
        assertEquals(2, pages.size)
        assertTrue(pages[0].closed)
        assertFalse(pages[1].closed)
        assertEquals(1, slots(islands).size)
    }

    @Test fun aRefreshedSignInReachesAPageThatStays() {
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        val store = EntityStore().apply { putLocal(lamp("on")) }
        var token = "first-token"
        val watchers = HashSet<() -> Unit>()
        WebIslandCardView(context(store, islands, dark = true, ArrayList(), token = { token }, tokenWatchers = watchers), LovelaceParser.parseCard(JSONObject(cardJson)))
        val sent = ArrayList<JSONObject>()
        slots(islands).values.single().onConnected { sent += it }
        assertEquals(listOf("theme", "auth", "viewport", "conn", "snapshot"), sent.map { it.getString("type") })
        assertEquals("first-token", sent[1].getString("token"))
        assertTrue("no user known yet", sent[1].isNull("user"))
        sent.clear()

        // A reconnect refreshed the token, and the dashboard (and this page) stayed.
        token = "second-token"
        store.putLocal(lamp("off"))
        assertEquals(listOf("auth", "patch"), sent.map { it.getString("type") })
        assertEquals("second-token", sent[0].getString("token"))
        sent.clear()
        store.putLocal(lamp("on"))
        assertEquals("sent once", listOf("patch"), sent.map { it.getString("type") })
        sent.clear()

        // A reconnect that refreshed the token but changed no state (an empty snapshot): no patch carries it, and the
        // token watcher sends it as it arrives.
        token = "third-token"
        watchers.toList().forEach { it() }
        assertEquals(listOf("auth"), sent.map { it.getString("type") })
        assertEquals("third-token", sent.single().getString("token"))
        watchers.toList().forEach { it() }
        assertEquals("the same token isn't sent again", 1, sent.size)
    }

    @Test fun anotherAccountSigningInReachesAPageThatStays() {
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        var token = "first-token"
        var user = JSONObject().put("id", "user-1").put("name", "Wall").put("is_admin", false)
        val watchers = HashSet<() -> Unit>()
        val ctx = VitroCardContext(
            context = activity, haBase = base, store = EntityStore(), theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(), accessToken = { token }, haUser = { user }, callService = { _, _, _, _ -> },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            islandServer = islands, openIslandPage = { RecordingPage(activity) },
            watchToken = { onChange -> watchers += onChange; { watchers -= onChange } },
        )
        WebIslandCardView(ctx, LovelaceParser.parseCard(JSONObject(cardJson)))
        val sent = ArrayList<JSONObject>()
        slots(islands).values.single().onConnected { sent += it }
        assertEquals("user-1", sent.first { it.getString("type") == "auth" }.getJSONObject("user").getString("id"))
        sent.clear()

        // Another account signs in: a new token, and hass.user follows it.
        token = "second-token"
        user = JSONObject().put("id", "user-2").put("name", "Hallway").put("is_admin", true)
        watchers.toList().forEach { it() }
        val auth = sent.single()
        assertEquals("second-token", auth.getString("token"))
        assertEquals("user-2", auth.getJSONObject("user").getString("id"))
        assertTrue(auth.getJSONObject("user").getBoolean("is_admin"))

        // The user alone changing (current_user answered after the token) goes too.
        sent.clear()
        user = JSONObject().put("id", "user-2").put("name", "Hall").put("is_admin", true)
        watchers.toList().forEach { it() }
        assertEquals("Hall", sent.single().getJSONObject("user").getString("name"))
        sent.clear()
        watchers.toList().forEach { it() }
        assertTrue("nothing changed, nothing sent", sent.isEmpty())

        // A sign-in whose user isn't known yet (current_user hasn't answered): the user goes as null, and the page
        // falls back to the anonymous panel, not the previous account; then the new user when it's known.
        token = "third-token"
        user = JSONObject()
        watchers.toList().forEach { it() }
        assertTrue(sent.single().isNull("user"))
        sent.clear()
        user = JSONObject().put("id", "user-3").put("name", "Kitchen")
        watchers.toList().forEach { it() }
        assertEquals("user-3", sent.single().getJSONObject("user").getString("id"))
        // The page applies it to hass.user.
        val html = WebIslandCardView.buildIslandHtml(ctx, LovelaceParser.parseCard(JSONObject(cardJson)))
        assertTrue(html.contains("const user = (m.user && typeof m.user === 'object') ? m.user : ANON_USER;"))
        assertTrue(html.contains("hassBase.user = user;"))
    }

    @Test fun anIslandPageStopsRetryingItsBridgeOnceItsSlotIsGone() {
        val html = WebIslandCardView.buildIslandHtml(
            context(EntityStore(), VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }, true, ArrayList()),
            LovelaceParser.parseCard(JSONObject(cardJson)),
        )
        // The retry asks the slot first, and a 404 (the card closed it) ends the loop.
        assertTrue(html.contains("function retryBridge()"))
        assertTrue(html.contains("if (r.status !== 404) connectBridge();"))
        assertTrue(html.contains("<style id=\"vitro-theme\">"))
    }

    // ---- The iframe card's page lives as an island's does ----

    /** The texts the native views of [page] show (a rebuild with an edited name shows the new one). */
    private fun vitroTexts(page: Page): Set<String> {
        val out = HashSet<String>()
        fun walk(v: View) {
            if (v is android.widget.TextView && v.isShown) out += v.text.toString()
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(vitroView(page))
        return out
    }

    private val iframeViews = """{"views": [
        {"path": "a", "title": "A", "cards": [{"type": "iframe", "url": "https://example.com/"}, {"type": "tile", "entity": "light.lounge_lamp", "name": "Lounge"}]},
        {"path": "b", "title": "B", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]}]}"""

    @Test fun blackoutKeepsTheSamePausedWebpageThroughARebuildAndWakesUnderPhotos() {
        server.dashboardConfig = JSONObject(iframeViews)
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("ready") { readyCount() == 1 && islandPages().size == 1 }
        val frame = islandPages().single()
        val parent = frame.view.parent
        p.setDark(true)
        p.setCovered(true)
        assertFalse(frame.active)
        frame.actives.clear()
        server.dashboardConfig = JSONObject(iframeViews.replace("Lounge", "Living room"))
        lovelaceUpdated()
        awaitMain("the new card adopted the frame") { frame.view.isAttachedToWindow && frame.view.parent !== parent }
        assertSame(frame, islandPages().single())
        assertFalse(frame.closed)
        assertFalse("no transient resume on adoption", true in frame.actives)
        p.setDark(false)
        assertTrue("photos keep playing", frame.active)
        p.setCovered(false)
        assertEquals(1, frame.actives.count { it })
        assertEquals(1, frame.loads.size)
    }

    @Test fun anIframesPageIsKeptAcrossARebuildPausedWhileHiddenAndClosedWithItsCard() {
        server.dashboardConfig = JSONObject(iframeViews)
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("ready") { readyCount() == 1 && islandPages().size == 1 }
        val frame = islandPages().single()
        assertTrue(frame.loads.single().contains("/__vitro/island/"))

        // Another card changes: the iframe's own build takes its page, with no new load.
        var fetches = server.commands("lovelace/config").size
        server.dashboardConfig = JSONObject(iframeViews.replace("\"Lounge\"", "\"Living room\""))
        lovelaceUpdated()
        awaitMain("the edit is fetched") { server.commands("lovelace/config").size > fetches }
        awaitMain("the edit is built") { vitroTexts(p).contains("Living room") }
        assertEquals(1, islandPages().size)
        assertFalse(frame.closed)
        assertEquals(1, frame.loads.size)

        // Its view hidden: the page pauses; shown again: it runs.
        p.load("$base/wall-test/b")
        awaitMain("hidden: paused") { !frame.active }
        p.load("$base/wall-test/a")
        awaitMain("shown: running") { frame.active }

        // An edit while its view is hidden: only the view on screen is built again, so the hidden view's island
        // closes (#866), and the view opens a new page when it shows again.
        p.load("$base/wall-test/b")
        awaitMain("hidden again: paused") { !frame.active }
        server.dashboardConfig = JSONObject(iframeViews.replace("\"Lounge\"", "\"Den\""))
        lovelaceUpdated()
        awaitMain("the hidden view's island closed") { frame.closed }
        p.load("$base/wall-test/a")
        awaitMain("view a is built with the edit") { vitroTexts(p).contains("Den") }
        val reopened = openIslandPages().single()
        assertTrue(reopened.active)
        assertEquals(1, reopened.loads.size)
        val frame2 = reopened

        // The card goes: its page closes and its slot with it.
        server.dashboardConfig = JSONObject(iframeViews.replace("""{"type": "iframe", "url": "https://example.com/"}, """, ""))
        lovelaceUpdated()
        awaitMain("the removal is built and the iframe's page closed") { frame2.closed }
        idle()
        assertTrue(openIslandPages().isEmpty())
        assertTrue(slots(engines.single().islandServer).isEmpty())
    }

    // ---- An island page that went hidden while its card shows it (WebIslandCardView.showPageAgain) ----

    /** What the island's page says when its document goes hidden or visible (island-bridge.js, vitroReportVisibility). */
    private fun visibility(card: WebIslandCardView, hidden: Boolean) =
        card.handleIslandMessage(JSONObject().put("type", "visibility").put("hidden", hidden)) {}

    private fun idleFor(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))

    /** An island card on screen, its page's activity calls so far cleared. */
    private fun shownIsland(islands: VitroIslandServer, pages: ArrayList<RecordingPage>): WebIslandCardView {
        val card = WebIslandCardView(context(EntityStore(), islands, dark = false, pages), LovelaceParser.parseCard(JSONObject(cardJson)))
        activity.setContentView(card)
        idle()
        assertTrue("the island is on screen", card.isShown)
        pages.single().actives.clear()
        return card
    }

    @Test fun aPageHiddenWhileItsIslandIsOnScreenIsAskedToShowAgainAFewTimesAtMost() {
        // GeckoView keeps an inactive page's last frame: device parity run 47380116517 captured a Mushroom lock card's
        // island with its first frame, no icons, while its page had both icons' paths.
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        val pages = ArrayList<RecordingPage>()
        val card = shownIsland(islands, pages)
        val page = pages.single()

        visibility(card, hidden = true)
        idle()
        assertEquals("asked to show at once", listOf(true), page.actives.toList())
        // Still hidden (the browser dropped that request too): asked again, a few times at most.
        idleFor(WebIslandCardView.SHOW_RETRY_MS * (WebIslandCardView.MAX_SHOW_TRIES + 3))
        assertEquals("asked ${WebIslandCardView.MAX_SHOW_TRIES} times in all", List(WebIslandCardView.MAX_SHOW_TRIES) { true }, page.actives.toList())
        // However often it says so (a page's script can): no more asks until it shows.
        repeat(20) { visibility(card, hidden = true) }
        idleFor(WebIslandCardView.SHOW_RETRY_MS * 3)
        assertEquals("still ${WebIslandCardView.MAX_SHOW_TRIES}", WebIslandCardView.MAX_SHOW_TRIES, page.actives.size)

        // It shows: no more asking, and a later hide is asked about again.
        visibility(card, hidden = false)
        idle()
        page.actives.clear()
        visibility(card, hidden = true)
        idle()
        visibility(card, hidden = false)
        idleFor(WebIslandCardView.SHOW_RETRY_MS * 3)
        assertEquals("asked once: it showed", listOf(true), page.actives.toList())

        // Handed to the next build while it's still hidden: this card asks no more.
        page.actives.clear()
        visibility(card, hidden = true)
        idle()
        assertNotNull(card.handOff())
        idleFor(WebIslandCardView.SHOW_RETRY_MS * 3)
        assertEquals("asked once, before the hand-off", listOf(true), page.actives.toList())
    }

    @Test fun aPageHiddenOnPurposeOrOffScreenIsNotAskedToShow() {
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        val pages = ArrayList<RecordingPage>()
        // Not on screen (never attached): a hidden page is left as it is.
        val loose = WebIslandCardView(context(EntityStore(), islands, dark = false, pages), LovelaceParser.parseCard(JSONObject(cardJson)))
        visibility(loose, hidden = true)
        idleFor(WebIslandCardView.SHOW_RETRY_MS * 3)
        assertTrue(pages.single().actives.toString(), pages.single().actives.isEmpty())
        loose.release()

        // On screen, but its view paused it (a hidden view or card): hidden on purpose.
        pages.clear()
        val card = shownIsland(islands, pages)
        val page = pages.single()
        card.setShown(false)
        visibility(card, hidden = true)
        idleFor(WebIslandCardView.SHOW_RETRY_MS * 3)
        assertEquals("paused, and nothing else", listOf(false), page.actives.toList())
        // Shown again: it's the view's call that shows it, and a page still hidden then is asked again.
        card.setShown(true)
        visibility(card, hidden = true)
        idle()
        assertEquals(listOf(false, true, true), page.actives.toList())
        card.release()
    }

    @Test fun aPageIsAskedToShowOnceItsDocumentRunsWhileItsIslandIsOnScreen() {
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        val pages = ArrayList<RecordingPage>()
        val card = shownIsland(islands, pages)
        val page = pages.single()
        // The load is over once the bridge connects: a request the browser dropped while it loaded is made again.
        slots(islands).values.single().onConnected {}
        idle()
        assertEquals(listOf(true), page.actives.toList())
        // One its view paused stays paused when its bridge connects again.
        card.setShown(false)
        page.actives.clear()
        slots(islands).values.single().onConnected {}
        idle()
        assertTrue(page.actives.toString(), page.actives.isEmpty())
        card.release()
    }

    @Test
    @Config(sdk = [23, 28])
    fun cachedViewsHideTheirIslandSurfacesBeforeAndroid10() {
        fallback = RecordingEngine(surfaces = true)
        server.dashboardConfig = JSONObject("""{"views": [
            {"path": "a", "cards": [
                {"type": "custom:acme-a-card", "entity": "light.lounge_lamp"},
                {"type": "iframe", "url": "https://192.0.2.20/frame"}]},
            {"path": "b", "cards": [{"type": "custom:acme-b-card", "entity": "sensor.kitchen_temp"}]}]}""")
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("view a built") { readyCount() == 1 && islandPages().size == 2 }
        val (aWeb, aFrame) = islandPages()
        fun surface(page: RecordingPage) = LoadWhenSized.surfaceIn(page.view)!!
        assertEquals(View.VISIBLE, surface(aWeb).visibility)
        assertEquals(View.VISIBLE, surface(aFrame).visibility)

        p.load("$base/wall-test/b")
        awaitMain("view b built") { islandPages().size == 3 }
        val b = islandPages()[2]
        assertEquals("cached view a's web island surface is hidden", View.INVISIBLE, surface(aWeb).visibility)
        assertEquals("cached view a's iframe surface is hidden", View.INVISIBLE, surface(aFrame).visibility)
        assertEquals(View.VISIBLE, surface(b).visibility)

        p.load("$base/wall-test/a")
        idle()
        assertEquals(View.VISIBLE, surface(aWeb).visibility)
        assertEquals(View.VISIBLE, surface(aFrame).visibility)
        assertEquals("cached view b's surface is hidden", View.INVISIBLE, surface(b).visibility)
    }

    @Test
    @Config(sdk = [29, 34])
    fun cachedViewSwitchLeavesIslandSurfacesUntouchedFromAndroid10() {
        fallback = RecordingEngine(surfaces = true)
        server.dashboardConfig = JSONObject("""{"views": [
            {"path": "a", "cards": [
                {"type": "custom:acme-a-card", "entity": "light.lounge_lamp"},
                {"type": "iframe", "url": "https://192.0.2.20/frame"}]},
            {"path": "b", "cards": [{"type": "custom:acme-b-card", "entity": "sensor.kitchen_temp"}]}]}""")
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("view a built") { readyCount() == 1 && islandPages().size == 2 }
        val (aWeb, aFrame) = islandPages()
        fun surface(page: RecordingPage) = LoadWhenSized.surfaceIn(page.view)!!
        p.load("$base/wall-test/b")
        awaitMain("view b built") { islandPages().size == 3 }
        val b = islandPages()[2]
        assertEquals("Android 10+ hides SurfaceControl with parent: no surface teardown", View.VISIBLE, surface(aWeb).visibility)
        assertEquals(View.VISIBLE, surface(aFrame).visibility)
        assertEquals(View.VISIBLE, surface(b).visibility)

        p.load("$base/wall-test/a")
        idle()
        assertEquals(View.VISIBLE, surface(aWeb).visibility)
        assertEquals(View.VISIBLE, surface(aFrame).visibility)
        assertEquals(View.VISIBLE, surface(b).visibility)
    }

    @Test
    @Config(sdk = [23, 28])
    fun haReturnAndDecorWakeUpRestoreOnlyShownCardsBeforeAndroid10() {
        fallback = RecordingEngine(surfaces = true)
        server.dashboardConfig = JSONObject(twoViews)
        val p = page()
        fun surface(page: RecordingPage) = LoadWhenSized.surfaceIn(page.view)!!
        p.load("$base/wall-test/a")
        awaitMain("view a built") { readyCount() == 1 && islandPages().size == 1 }
        val a = islandPages().single()

        // Leave view a to HA, then return to a new view b: cached view a stays hidden after curtain opens.
        p.load("$base/todo")
        idle()
        settleHandoff()
        assertEquals(View.INVISIBLE, surface(a).visibility)
        p.load("$base/wall-test/b")
        awaitMain("view b built") { islandPages().size == 2 }
        val b = islandPages()[1]
        settleHandoff()
        assertEquals("cached view a stays hidden after HA return to view b", View.INVISIBLE, surface(a).visibility)
        assertEquals(View.VISIBLE, surface(b).visibility)

        // Leave view b to HA, then return to cached view a: both wait during return fade, then only a restores.
        p.load("$base/todo")
        idle()
        settleHandoff()
        assertEquals(View.INVISIBLE, surface(a).visibility)
        assertEquals(View.INVISIBLE, surface(b).visibility)
        p.load("$base/wall-test/a")
        idle()
        assertEquals("view a waits for the return fade", View.INVISIBLE, surface(a).visibility)
        assertEquals("view b stays hidden during the fade", View.INVISIBLE, surface(b).visibility)
        settleHandoff()
        assertEquals(View.VISIBLE, surface(a).visibility)
        assertEquals("cached view b stays hidden after HA return to view a", View.INVISIBLE, surface(b).visibility)

        // Finding 1: curtain opens while the decor is still invisible; waking the decor restores the surface.
        p.load("$base/todo")
        idle()
        settleHandoff()
        activity.window.decorView.visibility = View.INVISIBLE
        p.load("$base/wall-test/a")
        idle()
        settleHandoff()
        assertEquals("decor is still invisible: surface stays hidden", View.INVISIBLE, surface(a).visibility)
        activity.window.decorView.visibility = View.VISIBLE
        idle()
        assertEquals("waking the decor restores the card's surface", View.VISIBLE, surface(a).visibility)
        assertEquals("cached view b stays hidden after wake-up", View.INVISIBLE, surface(b).visibility)
    }

    @Test
    @Config(sdk = [23, 28])
    fun aConditionalWebCardHidesItsSurfaceAfterASlowCrossfade() {
        fallback = RecordingEngine(surfaces = true)
        server.dashboardConfig = JSONObject("""{"views": [{"path": "a", "cards": [
            {"type": "custom:acme-a-card", "entity": "light.lounge_lamp",
             "visibility": [{"condition": "state", "entity": "light.lounge_lamp", "state": "on"}]}]}]}""")
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("view a built") { readyCount() == 1 && islandPages().size == 1 }
        val card = islandCards(p).single()
        val sv = LoadWhenSized.surfaceIn(islandPages().single().view)!!
        assertEquals(View.VISIBLE, card.visibility)
        assertEquals(View.VISIBLE, sv.visibility)

        fun setLamp(state: String) {
            vitroView(p).store.putLocal(dev.glassworks.engine.vitro.data.EntityState("light.lounge_lamp", state, emptyMap()))
            idle()
        }

        fun step(ms: Long) = repeat(((ms + 19) / 20).toInt()) { idleFor(20) }

        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
        try {
            // Conditional state hides the card and its surface, then restores both.
            setLamp("off")
            step(600)
            assertEquals(View.GONE, card.visibility)
            assertEquals("conditional card went GONE: surface must be hidden", View.INVISIBLE, sv.visibility)
            setLamp("on")
            step(600)
            assertEquals(View.VISIBLE, card.visibility)
            assertEquals(View.VISIBLE, sv.visibility)

            // Finding 2: a crossfade longer than updateIslandsShown's delay (e.g. slower animator scale) sets the card
            // GONE later with no extra updateIslandsShown call; the card still hides its surface via onVisibilityChanged.
            vitroView(p).crossfade(card, show = false, durationMs = 1_200L)
            idle()
            step(360) // 360 ms: past updateIslandsShown's fadeMs + 16 while the fade still runs
            assertEquals("still fading before end action", View.VISIBLE, card.visibility)
            assertEquals(View.VISIBLE, sv.visibility)
            step(1_200) // past 1,200 ms: crossfade end action sets GONE without updateIslandsShown
            assertEquals(View.GONE, card.visibility)
            assertEquals("card went GONE after slow fade: surface must be hidden", View.INVISIBLE, sv.visibility)
        } finally {
            org.robolectric.shadows.ShadowChoreographer.reset()
        }

        vitroView(p).crossfade(card, show = true, durationMs = 0L)
        idle()
        assertEquals(View.VISIBLE, card.visibility)
        assertEquals(View.VISIBLE, sv.visibility)
    }

    @Test
    @Config(sdk = [23, 28])
    fun scriptTimeoutAdoptionAndOffScreenAttachKeepSurfaceStateAndCallbacksClean() {
        fallback = RecordingEngine(surfaces = true)
        server.dashboardConfig = JSONObject("""{"views": [
            {"path": "a", "cards": [{"type": "custom:acme-a-card", "entity": "light.lounge_lamp"}]},
            {"path": "b", "cards": [{"type": "custom:acme-b-card", "entity": "sensor.kitchen_temp"}]}]}""")
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("view a built") { readyCount() == 1 && islandPages().size == 1 }
        val a = islandPages().single()
        val cardA = islandCards(p).single()
        val svA = LoadWhenSized.surfaceIn(a.view)!!
        val originalA = shadowOf(svA).fakeSurfaceHolder.callbacks.filter { it.javaClass.name.startsWith("android.") }.toSet()

        // Finding 3: cached hidden card times out waiting for its script and closes on its own without leaking callbacks.
        p.load("$base/wall-test/b")
        awaitMain("view b built") { islandPages().size == 2 }
        assertEquals(View.INVISIBLE, svA.visibility)
        cardA.showWaitingError("late")
        idleFor(WebIslandCardView.SCRIPT_WAIT_MS + 100)
        assertNotNull(cardA.failure)
        assertTrue(a.closed)
        assertEquals("no leftover surface callbacks after script timeout", originalA, shadowOf(svA).fakeSurfaceHolder.callbacks.toSet())

        // Adoption: cached hidden view's page adopted into an active view restores its surface on attach.
        server.dashboardConfig = JSONObject("""{"views": [
            {"path": "c", "cards": [{"type": "custom:acme-c-card", "entity": "light.lounge_lamp"}]},
            {"path": "d", "cards": [{"type": "custom:acme-c-card", "entity": "light.lounge_lamp"}]}]}""")
        lovelaceUpdated()
        awaitMain("rebuilt c") { openIslandPages().size == 1 }
        p.load("$base/wall-test/c")
        idle()
        val cPage = openIslandPages().single()
        val svC = LoadWhenSized.surfaceIn(cPage.view)!!
        p.load("$base/wall-test/d")
        awaitMain("d built") { openIslandPages().size == 2 }
        assertEquals(View.INVISIBLE, svC.visibility)
        slots(engines.single().islandServer).values.forEach { it.onConnected {} }
        vitroView(p).setUserTheme("night", true)
        idle()
        val kept = openIslandPages().single()
        assertEquals("adopted page restores its surface on attach", View.VISIBLE, LoadWhenSized.surfaceIn(kept.view)!!.visibility)

        // Off-screen build (#4825): attaching a card into an already-GONE parent hides its surface immediately.
        val hiddenParent = FrameLayout(activity).apply { visibility = View.GONE }
        (activity.window.decorView as ViewGroup).addView(hiddenParent)
        val pages = ArrayList<RecordingPage>()
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        val offscreen = WebIslandCardView(
            VitroCardContext(
                context = activity, haBase = base, store = EntityStore(), theme = ThemeResolver.resolve(ThemeCatalog(), false),
                resources = emptyList(), accessToken = { null }, callService = { _, _, _, _ -> }, navigate = {},
                openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
                islandServer = islands, openIslandPage = {
                    RecordingPage(activity).also {
                        (it.view as ViewGroup).addView(android.view.SurfaceView(activity))
                        pages += it
                    }
                },
            ),
            LovelaceParser.parseCard(JSONObject("""{"type": "custom:acme-off-card", "entity": "light.lounge_lamp"}""")),
        )
        val svOff = LoadWhenSized.surfaceIn(pages.single().view)!!
        hiddenParent.addView(offscreen)
        assertEquals("attaching inside a GONE parent hides surface immediately", View.INVISIBLE, svOff.visibility)
        hiddenParent.visibility = View.VISIBLE
        assertEquals("showing the parent restores the surface", View.VISIBLE, svOff.visibility)
        offscreen.release()
    }

    @Test
    @Config(sdk = [23, 28])
    fun curtainReleaseAfterGeckoMadeSurfaceVisibleRequestsFrame() {
        showWindow(activity.window.decorView)
        fallback = RecordingEngine(surfaces = true)
        server.dashboardConfig = JSONObject(twoViews)
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("view a built") { readyCount() == 1 && islandPages().size == 1 }
        val page = islandPages().single()
        val card = islandCards(p).single()
        val sv = LoadWhenSized.surfaceIn(page.view)!!
        val load = IslandLoad.of(page.view)!!
        val frames = mutableListOf<JSONObject>()
        slots(engines.single().islandServer).values.single().onConnected { msg ->
            if (msg.optString("type") == "frame") frames += msg
        }
        idle()
        val surfaces = IslandSurfaces()
        surfaces.hide(card)
        assertEquals(View.INVISIBLE, sv.visibility)
        assertFalse(load.surfaceShown)
        val genBefore = load.surfaceGen
        frames.clear()

        // GeckoView.requestNewSurface toggles visibility back to VISIBLE while held, and the curtain releases
        // before the watcher's posted hide runnable runs.
        sv.visibility = View.VISIBLE
        shadowOf(sv).fakeSurfaceHolder.callbacks.toList().forEach { it.surfaceCreated(sv.holder) }
        surfaces.show()
        idle()

        assertEquals(View.VISIBLE, sv.visibility)
        assertTrue("surface must be marked shown on release", load.surfaceShown)
        assertEquals("exactly one new surface generation", genBefore + 1, load.surfaceGen)
        assertEquals("a frame must be requested for the new generation", 1, frames.size)
        assertEquals(load.surfaceGen, frames.single().getInt("id"))
        assertTrue("card stays covered until the frame arrives", load.covered)
        load.frame(load.surfaceGen)
        assertFalse("frame reply lifts cover", load.covered)
    }

    @Test
    @Config(sdk = [23, 28])
    fun curtainReleaseOnAlreadyShownVisibleSurfaceKeepsGenerationAndFrameCount() {
        showWindow(activity.window.decorView)
        fallback = RecordingEngine(surfaces = true)
        server.dashboardConfig = JSONObject(twoViews)
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("view a built") { readyCount() == 1 && islandPages().size == 1 }
        val page = islandPages().single()
        val card = islandCards(p).single()
        val sv = LoadWhenSized.surfaceIn(page.view)!!
        val load = IslandLoad.of(page.view)!!
        val frames = mutableListOf<JSONObject>()
        slots(engines.single().islandServer).values.single().onConnected { msg ->
            if (msg.optString("type") == "frame") frames += msg
        }
        idle()
        val surfaces = IslandSurfaces()
        surfaces.hide(card)
        sv.visibility = View.VISIBLE
        IslandLoad.surfaceShown(sv, true)
        assertTrue(load.surfaceShown)
        val genBefore = load.surfaceGen
        val framesBefore = frames.size
        assertEquals("initial show requested one frame", 1, framesBefore)

        surfaces.show()
        idle()

        assertEquals(View.VISIBLE, sv.visibility)
        assertTrue(load.surfaceShown)
        assertEquals("no new generation when already shown and VISIBLE", genBefore, load.surfaceGen)
        assertEquals("no second frame request when already shown and VISIBLE", framesBefore, frames.size)
    }

    @Test
    @Config(sdk = [23, 28])
    fun curtainReleaseLeavesGoneSurfaceNotShown() {
        showWindow(activity.window.decorView)
        fallback = RecordingEngine(surfaces = true)
        server.dashboardConfig = JSONObject(twoViews)
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("view a built") { readyCount() == 1 && islandPages().size == 1 }
        val page = islandPages().single()
        val card = islandCards(p).single()
        val sv = LoadWhenSized.surfaceIn(page.view)!!
        val load = IslandLoad.of(page.view)!!
        val frames = mutableListOf<JSONObject>()
        slots(engines.single().islandServer).values.single().onConnected { msg ->
            if (msg.optString("type") == "frame") frames += msg
        }
        idle()
        val surfaces = IslandSurfaces()
        surfaces.hide(card)
        assertFalse(load.surfaceShown)
        val genBefore = load.surfaceGen
        frames.clear()

        sv.visibility = View.GONE
        surfaces.show()
        idle()

        assertEquals(View.GONE, sv.visibility)
        assertFalse("a GONE surface must stay not shown", load.surfaceShown)
        assertEquals("a GONE surface must not bump generation", genBefore, load.surfaceGen)
        assertTrue("a GONE surface must not request a frame", frames.isEmpty())
    }

    @Test
    @Config(sdk = [27, 34])
    fun iframeViewSwitchWhileLoadingCoversAndRecoversAcrossApi27And34() {
        showWindow(activity.window.decorView)
        fallback = RecordingEngine(surfaces = true, paints = false)
        server.dashboardConfig = JSONObject("""{"views": [
            {"path": "a", "cards": [{"type": "iframe", "url": "http://192.0.2.20/slow", "title": "Slow"}]},
            {"path": "b", "cards": [{"type": "markdown", "content": "Native"}]}]}""")
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("view a built") { readyCount() == 1 && islandPages().size == 1 }
        val iframe = islandPages().single()
        val sv = LoadWhenSized.surfaceIn(iframe.view)!!
        val load = IslandLoad.of(iframe.view)!!
        assertTrue("cold iframe starts covered", load.covered)

        // Switch away to view b while still loading; staying hidden past STALLED_MS must not burn the timeout.
        p.load("$base/wall-test/b")
        idle()
        val hidesWithParent = dev.glassworks.platform.Platform.surfaceViewHidesWithParent
        if (!hidesWithParent) {
            assertEquals("API 27 hides SurfaceView on view switch", View.INVISIBLE, sv.visibility)
            shadowOf(sv).fakeSurfaceHolder.callbacks.toList().forEach { it.surfaceDestroyed(sv.holder) }
        }
        idleFor(IslandLoad.STALLED_MS + 1_000)

        // Switch back while still loading: stays covered even after surface restore + composite until first paint arrives.
        p.load("$base/wall-test/a")
        idle()
        if (!hidesWithParent) {
            assertEquals(View.VISIBLE, sv.visibility)
            shadowOf(sv).fakeSurfaceHolder.callbacks.toList()
                .forEach { it.surfaceChanged(sv.holder, android.graphics.PixelFormat.RGBA_8888, 300, 180) }
            hostOf(iframe).onFirstComposite()
        }
        assertTrue("still loading after view switch back: stays covered", load.covered)
        hostOf(iframe).onFirstPaint()
        assertFalse("first paint lifts cover after view switch back", load.covered)
    }

    @Test @Config(qualifiers = "w1000dp-h400dp-mdpi")
    fun swipeCardPausesOffScreenWebSlidesInNarrowPagerRtlLoopAndMultiPerView() {
        fun buildAndCheck(
            label: String,
            paramsJson: String,
            count: Int,
            rtl: Boolean = false,
            activeIndices: Set<Int>,
            extra: ((SwipeCardView, List<RecordingPage>) -> Unit)? = null,
        ) {
            val saved = dev.glassworks.engine.vitro.data.HaLocale.current
            if (rtl) dev.glassworks.engine.vitro.data.HaLocale.set(saved.copy(language = "he"), notify = false)
            try {
                val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
                val pages = ArrayList<RecordingPage>()
                val ctx = context(EntityStore(), islands, false, pages)
                val cardsJson = (0 until count).joinToString(",") { cardJson }
                val cfg = LovelaceParser.parseCard(JSONObject("""{"type":"custom:swipe-card","parameters":$paramsJson,"cards":[$cardsJson]}"""))
                val swipe = SwipeCardView(ctx, cfg) { FrameLayout(activity).apply { addView(WebIslandCardView(ctx, it)) } }
                // Pager is 300 px wide centered inside a 1000 px unclipped container so off-screen slides still lie inside the window.
                val host = FrameLayout(activity).apply {
                    clipChildren = false
                    addView(swipe, FrameLayout.LayoutParams(300, 300).apply { leftMargin = 350 })
                }
                activity.setContentView(host, ViewGroup.LayoutParams(1000, 400))
                idle()
                idleFor(300)
                for (i in 0 until count) {
                    if (i in activeIndices) {
                        assertTrue("$label slide $i active", pages[i].active)
                    } else {
                        assertEquals("$label slide $i paused", listOf(false), pages[i].actives.toList())
                    }
                }
                extra?.invoke(swipe, pages)
            } finally {
                dev.glassworks.engine.vitro.data.HaLocale.set(saved, notify = false)
            }
        }

        buildAndCheck("narrow LTR", "{}", count = 2, activeIndices = setOf(0))
        buildAndCheck("narrow RTL", "{}", count = 2, rtl = true, activeIndices = setOf(0))
        buildAndCheck("loop", """{"loop":true}""", count = 3, activeIndices = setOf(0)) { swipe, pages ->
            fun drag(action: Int, x: Float) {
                val ev = android.view.MotionEvent.obtain(0, 0, action, x, 100f, 0)
                try { swipe.onTouchEvent(ev) } finally { ev.recycle() }
            }
            drag(android.view.MotionEvent.ACTION_DOWN, 50f)
            drag(android.view.MotionEvent.ACTION_MOVE, 120f)
            assertTrue("loop drag right wakes wrapped slide 2", pages[2].active)
        }
        buildAndCheck("slidesPerView=2", """{"slidesPerView":2}""", count = 3, activeIndices = setOf(0, 1))
        buildAndCheck("slidesPerView=1.5", """{"slidesPerView":1.5}""", count = 3, activeIndices = setOf(0, 1))
    }

    @Test
    fun themeRebuildOnNativeOnlyDashboardIsSynchronousWithZeroFrameDelay() {
        showWindow(activity.window.decorView)
        server.dashboardConfig = JSONObject("""{"views": [{"path": "a", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]}]}""")
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("native view built") { readyCount() == 1 }
        val vv = vitroView(p)
        val before = vv.viewCache[0]
        assertNotNull(before)

        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
        try {
            vv.setUserTheme("night", true)
            assertNotSame("native-only view rebuilds synchronously without waiting for a frame", before, vv.viewCache[0])
            assertTrue("native-only view is immediately built", vv.currentViewBuilt)
            // Let the rebuild's layout pass run: until then its sync barrier holds back what other threads post, font jobs too.
            idleFor(16)
        } finally {
            org.robolectric.shadows.ShadowChoreographer.reset()
        }
    }

    @Test
    fun themeRebuildCoversLiveIslandForOneFrameThenAdoptsCoveredAndOrdersThemeBeforeFrame() {
        showWindow(activity.window.decorView)
        fallback = RecordingEngine(surfaces = true, paints = false)
        server.dashboardConfig = JSONObject("""{"views": [{"path": "a", "cards": [
            {"type": "custom:acme-a-card", "entity": "light.lounge_lamp"}]}]}""")
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("view a built") { readyCount() == 1 && islandPages().size == 1 }
        val vv = vitroView(p)
        val oldCard = islandCards(p).single()
        val island = islandPages().single()
        val sv = LoadWhenSized.surfaceIn(island.view)!!
        val load = IslandLoad.of(island.view)!!
        val oldSent = mutableListOf<JSONObject>()
        slots(engines.single().islandServer).values.single().onConnected { oldSent += it }
        idle()
        hostOf(island).onFirstPaint()
        assertFalse("island starts live and uncovered", load.covered)
        oldSent.clear()

        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
        try {
            vv.setThemes(
                vv.themeCatalog.copy(
                    themes = vv.themeCatalog.themes + (
                        "grad" to ThemeCatalog.ThemeDefinition(
                            mapOf(
                                "lovelace-background" to "linear-gradient(to right, #263452, #4c5870)",
                                "card-background-color" to "#1c1c1c",
                                "primary-background-color" to "#111111",
                            ),
                        )
                    ),
                ),
            )
            vv.setUserTheme("grad", true)

            // Frame 0 (call frame): old card is STILL attached and IMMEDIATELY covered; no frame requested on old bridge.
            assertSame("old card stays attached on the cover frame", oldCard, islandCards(p).single())
            assertTrue("old card covers immediately before detach", load.covered)
            assertTrue("old card hides its page view while covered", load.hides(island.view))
            assertFalse("currentViewBuilt is false while deferred rebuild waits", vv.currentViewBuilt)
            assertEquals("no premature frame request on old bridge before detach", 0, oldSent.count { it.optString("type") == "frame" })

            // Advance 1 vsync (VSync #1 draws the cover frame): rebuild must wait until after that frame.
            idleFor(16)
            assertSame("old card stays through VSync #1 so the cover draws", oldCard, islandCards(p).single())
            assertTrue(load.covered)

            // Advance 2nd vsync (afterAFrame): rebuild runs, hands off page, adopts already covered.
            idleFor(16)
            val newCard = islandCards(p).single()
            assertNotSame("new card built after the cover frame", oldCard, newCard)
            assertEquals("single browser page reused across theme rebuild", 1, islandPages().size)
            assertSame("IslandLoad stays attached to the handed-off page", load, IslandLoad.of(island.view))
            assertTrue("adopting card attaches already covered", load.covered)
            assertEquals("adopting card sets null compositor clear for gradient theme", null, island.surfaceFill)

            // Simulate Android SurfaceView lifecycle during reparent (surfaceDestroyed -> surfaceChanged).
            shadowOf(sv).fakeSurfaceHolder.callbacks.toList().forEach { it.surfaceDestroyed(sv.holder) }
            shadowOf(sv).fakeSurfaceHolder.callbacks.toList().forEach { it.surfaceChanged(sv.holder, 0, 320, 160) }

            // Page reconnects its bridge to the adopting card: theme + backdrop MUST precede frame (frames=2).
            val newSent = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
            slots(engines.single().islandServer).values.single().onConnected { newSent += it }
            idle()
            val types = newSent.map { it.optString("type") }
            val themeIdx = types.indexOf("theme")
            val frameIdx = types.indexOf("frame")
            assertTrue("theme must be sent on adopting bridge: $types", themeIdx >= 0)
            assertTrue("frame must be requested on adopting bridge: $types", frameIdx >= 0)
            assertTrue("theme must precede frame ($types)", themeIdx < frameIdx)
            val frameMsg = newSent[frameIdx]
            assertEquals(load.surfaceGen, frameMsg.getInt("id"))
            assertEquals("rebuild handoff must request 2 visible frames, not 1", 2, frameMsg.getInt("frames"))

            // Early onFirstComposite alone does not uncover; JS frame + composite uncovers cleanly.
            hostOf(island).onFirstComposite()
            assertTrue("onFirstComposite alone must not uncover adopted web island", load.covered)
            load.frame(load.surfaceGen)
            assertFalse("JS frame reply lifts cover", load.covered)
        } finally {
            org.robolectric.shadows.ShadowChoreographer.reset()
        }
    }

    @Test
    fun doubleThemeRebuildBeforeDeferredFrameCoalescesIntoOne() {
        showWindow(activity.window.decorView)
        fallback = RecordingEngine(surfaces = true, paints = false)
        server.dashboardConfig = JSONObject("""{"views": [{"path": "a", "cards": [
            {"type": "custom:acme-a-card", "entity": "light.lounge_lamp"}]}]}""")
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("view a built") { readyCount() == 1 && islandPages().size == 1 }
        val vv = vitroView(p)
        val oldCard = islandCards(p).single()
        val island = islandPages().single()
        slots(engines.single().islandServer).values.single().onConnected {}
        idle()
        hostOf(island).onFirstPaint()
        var builds = 0
        val prevMetrics = vv.onMetrics
        vv.onMetrics = { m -> builds++; prevMetrics?.invoke(m) }

        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
        try {
            vv.setUserTheme("night", true)
            vv.setUserTheme("default", false)
            assertSame("both theme changes stay coalesced before the frame", oldCard, islandCards(p).single())
            assertEquals(0, builds)

            idleFor(16)
            assertSame("still waiting through VSync #1", oldCard, islandCards(p).single())
            idleFor(16)
            assertEquals("two theme changes before the frame run exactly one rebuild", 1, builds)
            assertNotSame(oldCard, islandCards(p).single())
            assertFalse("final theme (light) won", vv.darkMode)
            assertEquals(1, islandPages().size)
        } finally {
            org.robolectric.shadows.ShadowChoreographer.reset()
        }
    }

    @Test
    fun detachingDuringDeferredThemeRebuildCancelsFrameAndFlushesOnReattach() {
        showWindow(activity.window.decorView)
        fallback = RecordingEngine(surfaces = true, paints = false)
        server.dashboardConfig = JSONObject("""{"views": [{"path": "a", "cards": [
            {"type": "custom:acme-a-card", "entity": "light.lounge_lamp"}]}]}""")
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("view a built") { readyCount() == 1 && islandPages().size == 1 }
        val vv = vitroView(p)
        val oldCard = islandCards(p).single()
        val island = islandPages().single()
        slots(engines.single().islandServer).values.single().onConnected {}
        idle()
        hostOf(island).onFirstPaint()
        var builds = 0
        val prevMetrics = vv.onMetrics
        vv.onMetrics = { m -> builds++; prevMetrics?.invoke(m) }

        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
        try {
            vv.setUserTheme("night", true)
            assertSame(oldCard, islandCards(p).single())
            val parent = vv.parent as ViewGroup
            parent.removeView(vv)

            // Advancing frames while detached must not rebuild, crash, or leak.
            idleFor(16)
            idleFor(16)
            idleFor(16)
            assertEquals("no rebuild runs while detached", 0, builds)
            assertFalse("old card is still detached inside vv", oldCard.isAttachedToWindow)

            // Re-attaching flushes the deferred rebuild in the new theme immediately.
            parent.addView(vv)
            assertEquals("re-attaching flushes the deferred rebuild once", 1, builds)
            assertNotSame(oldCard, islandCards(p).single())
            assertTrue(vv.darkMode)

            // closeIslands() during a deferred rebuild cancels it so advancing frames runs nothing.
            val live = islandPages().last { !it.closed }
            slots(engines.single().islandServer).values.last().onConnected {}
            idle()
            hostOf(live).onFirstPaint()
            vv.setUserTheme("default", false)
            vv.closeIslands()
            idleFor(16)
            idleFor(16)
            assertEquals("closeIslands cancels deferred rebuild", 1, builds)
            assertTrue("all islands closed", openIslandPages().isEmpty())
        } finally {
            org.robolectric.shadows.ShadowChoreographer.reset()
        }
    }

    @Test
    fun dashboardEditWithLiveIslandCoversForOneFrameAndAdoptsCovered() {
        showWindow(activity.window.decorView)
        fallback = RecordingEngine(surfaces = true, paints = false)
        server.dashboardConfig = JSONObject("""{"views": [{"path": "a", "cards": [
            {"type": "tile", "entity": "light.lounge_lamp", "name": "Before"},
            {"type": "custom:acme-a-card", "entity": "light.lounge_lamp"}]}]}""")
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("view a built") { readyCount() == 1 && islandPages().size == 1 }
        val vv = vitroView(p)
        val oldCard = islandCards(p).single()
        val island = islandPages().single()
        val load = IslandLoad.of(island.view)!!
        slots(engines.single().islandServer).values.single().onConnected {}
        idle()
        hostOf(island).onFirstPaint()
        assertFalse(load.covered)

        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
        try {
            val edited = LovelaceParser.parseDashboard(
                JSONObject("""{"views": [{"path": "a", "cards": [
                    {"type": "tile", "entity": "light.lounge_lamp", "name": "After"},
                    {"type": "custom:acme-a-card", "entity": "light.lounge_lamp"}]}]}"""),
            )
            vv.setDashboard(edited, "a")
            assertSame("live island stays attached on the cover frame during dashboard edit", oldCard, islandCards(p).single())
            assertTrue("live island covers immediately before detach", load.covered)
            assertFalse("currentViewBuilt stays false until deferred dashboard rebuild runs", vv.currentViewBuilt)

            idleFor(16)
            assertSame("stays attached through VSync #1", oldCard, islandCards(p).single())
            idleFor(16)
            assertNotSame("edited dashboard builds after the cover frame", oldCard, islandCards(p).single())
            assertEquals("unchanged island keeps its single page", 1, islandPages().size)
            assertTrue("adopted island stays covered until JS frame or 5s cap", load.covered)
            idleFor(IslandLoad.STALLED_MS + 50)
            assertFalse("5s cap lifts cover if page never replies", load.covered)
        } finally {
            org.robolectric.shadows.ShadowChoreographer.reset()
        }
    }

    @Test
    fun setDashboardDroppingCoveredIslandAndSwitchingViewLeavesNoStaleCoverOrRebuildingFlag() {
        showWindow(activity.window.decorView)
        fallback = RecordingEngine(surfaces = true, paints = false)
        server.dashboardConfig = JSONObject("""{"views": [
            {"path": "a", "cards": [{"type": "custom:acme-a-card", "entity": "light.lounge_lamp"}]},
            {"path": "b", "cards": [{"type": "custom:acme-b-card", "entity": "sensor.kitchen_temp"}]}]}""")
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("view a built") { readyCount() == 1 && islandPages().size == 1 }
        val pageA = islandPages().single()
        slots(engines.single().islandServer).values.single().onConnected {}
        idle()
        hostOf(pageA).onFirstPaint()
        // Also populate view b in viewCache so its island B is cached and painted.
        p.load("$base/wall-test/b")
        awaitMain("view b built") { islandPages().size == 2 }
        val pageB = islandPages()[1]
        slots(engines.single().islandServer).values.forEach { it.onConnected {} }
        idle()
        hostOf(pageB).onFirstPaint()
        // Return to view a so island A is live and uncovered on screen.
        p.load("$base/wall-test/a")
        idle()
        val loadA = IslandLoad.of(pageA.view)!!
        val loadB = IslandLoad.of(pageB.view)!!
        assertFalse(loadA.covered)

        val vv = vitroView(p)
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
        try {
            // 1. setDashboard drops island A and opens view b (different view index) keeping island B.
            val next = LovelaceParser.parseDashboard(
                JSONObject("""{"views": [
                    {"path": "a", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]},
                    {"path": "b", "cards": [{"type": "custom:acme-b-card", "entity": "sensor.kitchen_temp"}]}]}"""),
            )
            vv.setDashboard(next, "b")
            assertTrue("island A covers immediately before detach", loadA.covered)
            idleFor(16)
            idleFor(16)
            assertEquals("switched to view index 1", 1, vv.currentViewIndex)
            assertTrue("dropped island A's page closed cleanly", pageA.closed)
            assertFalse("kept island B stays open", pageB.closed)
            assertTrue("kept island B attaches covered until its frame arrives", loadB.covered)

            // Kept island B must not have a stuck rebuilding flag: connecting its bridge sends frame and uncovers.
            val sentB = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
            slots(engines.single().islandServer).values.single().onConnected { sentB += it }
            idle()
            val frameReqs = sentB.filter { it.optString("type") == "frame" }
            assertEquals("kept island B requests its frame cleanly (rebuilding not stuck)", 1, frameReqs.size)
            loadB.frame(loadB.surfaceGen)
            assertFalse("kept island B uncovers cleanly on frame reply", loadB.covered)

            // 2. setDashboard dropping island B completely to a native-only view leaves zero open pages.
            val nativeOnly = LovelaceParser.parseDashboard(
                JSONObject("""{"views": [{"path": "only", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]}]}"""),
            )
            vv.setDashboard(nativeOnly, "only")
            assertTrue("island B covers on frame 0 before being dropped", loadB.covered)
            idleFor(16)
            idleFor(16)
            assertEquals(0, vv.currentViewIndex)
            assertTrue("island B closed when removed by setDashboard", pageB.closed)
            assertTrue("no open island pages remain", openIslandPages().isEmpty())
            assertTrue(vv.currentViewBuilt)
        } finally {
            org.robolectric.shadows.ShadowChoreographer.reset()
        }
    }

    @Test
    fun stateRebuildBetweenSetDashboardOrThemeAndDeferredFrameDoesNotLeakOldTreeOrStuckCover() {
        showWindow(activity.window.decorView)
        fallback = RecordingEngine(surfaces = true, paints = false)
        // View 0 includes a tile whose entity is not yet in EntityStore, so BuildScheduler registers a stateRebuild for it.
        server.dashboardConfig = JSONObject("""{"views": [{"path": "a", "cards": [
            {"type": "tile", "entity": "sensor.late_state"},
            {"type": "custom:acme-a-card", "entity": "light.lounge_lamp"}]}]}""")
        val p = page()
        p.load("$base/wall-test/a")
        awaitMain("view a built") { readyCount() == 1 && islandPages().size == 1 }
        val vv = vitroView(p)
        val island = islandPages().single()
        val load = IslandLoad.of(island.view)!!
        slots(engines.single().islandServer).values.single().onConnected {}
        idle()
        hostOf(island).onFirstPaint()
        assertFalse(load.covered)

        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16))
        try {
            // Case A: a stateRebuild registered on the old dashboard (even one already posted before setDashboard)
            // must not rebuild the old config's tree between setDashboard and the deferred frame.
            vv.scheduler.rebuildWhenStatesLand(0, setOf("sensor.late_state"))
            val edited = LovelaceParser.parseDashboard(
                JSONObject("""{"views": [
                    {"path": "a", "cards": [{"type": "tile", "entity": "light.lounge_lamp"}]},
                    {"path": "b", "cards": [{"type": "custom:acme-a-card", "entity": "light.lounge_lamp"}]}]}"""),
            )
            var builds = 0
            val prevMetrics = vv.onMetrics
            vv.onMetrics = { m -> builds++; prevMetrics?.invoke(m) }
            // Queue the old config's stateRebuild onto main before setDashboard, and also deliver a state after it.
            vv.store.putLocal(dev.glassworks.engine.vitro.data.EntityState("sensor.late_state", "41", emptyMap()))
            vv.setDashboard(edited, "b")
            assertTrue(load.covered)
            vv.store.putLocal(dev.glassworks.engine.vitro.data.EntityState("sensor.late_state", "42", emptyMap()))
            idle()
            assertEquals("forgotten stateRebuild must not rebuild old config before deferred frame", 0, builds)
            idleFor(16)
            idleFor(16)
            assertEquals("deferred setDashboard runs once for view b", 1, builds)
            assertEquals(1, vv.currentViewIndex)
            val sent1 = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
            slots(engines.single().islandServer).values.single().onConnected { sent1 += it }
            idle()
            assertEquals("adopted island on view b requests frame", 1, sent1.count { it.optString("type") == "frame" })
            load.frame(load.surfaceGen)
            assertFalse("adopted island on view b uncovers cleanly", load.covered)

            // Case B: stateRebuild fires during a deferred rebuildForTheme -> renderView flushes deferred rebuild
            // once in the new theme, clears rebuilding, and advancing frames does not rebuild a second time.
            vv.scheduler.rebuildWhenStatesLand(1, setOf("sensor.late_state_2"))
            builds = 0
            vv.setUserTheme("night", true)
            assertTrue("theme rebuild covers live island", load.covered)
            vv.store.putLocal(dev.glassworks.engine.vitro.data.EntityState("sensor.late_state_2", "99", emptyMap()))
            idle()
            assertEquals("stateRebuild flushes deferred theme rebuild immediately once", 1, builds)
            assertTrue("flushed build uses the new dark theme", vv.darkMode)
            val sent3 = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
            slots(engines.single().islandServer).values.single().onConnected { sent3 += it }
            // Advance one Choreographer frame to clear ViewRootImpl's traversal sync barrier while Choreographer is paused.
            idleFor(16)
            assertEquals("rebuilding flag cleared so flushed island requests frame", 1, sent3.count { it.optString("type") == "frame" })
            load.frame(load.surfaceGen)
            assertFalse("flushed island uncovers cleanly", load.covered)
            idleFor(16)
            idleFor(16)
            assertEquals("no second rebuild after deferred callback was flushed", 1, builds)
        } finally {
            org.robolectric.shadows.ShadowChoreographer.reset()
        }
    }

    @Test fun reattachRestoresOrderEvenWhenANewerSocketHasTheCurrentSnapshot() {
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        val store = EntityStore()
        fun snapshot(first: String, second: String) = store.applyCompressedEvent(
            JSONObject().put("a", JSONObject().put(first, JSONObject().put("s", "on")).put(second, JSONObject().put("s", "on"))),
            snapshotScope = emptySet(),
        )
        val a = "light.a"
        val b = "light.b"
        snapshot(a, b)
        val card = WebIslandCardView(context(store, islands, true, ArrayList()),
            LovelaceParser.parseCard(JSONObject("""{"type":"custom:auto-entities","filter":{}}""")))
        val root = viewport(card)
        val slot = slots(islands).values.single()
        val first = ArrayList<JSONObject>()
        val second = ArrayList<JSONObject>()
        fun order(messages: List<JSONObject>) = messages.single { it.getString("type") == "snapshot" }
            .getJSONObject("states").keys().asSequence().toList()
        slot.onConnected { first += it }
        assertEquals(listOf(a, b), order(first))
        first.clear()
        assertTrue("only the order changed", snapshot(b, a).isEmpty())
        slot.onConnected { second += it }
        assertEquals(listOf(b, a), order(second))
        assertTrue(first.none { it.optString("type") == "snapshot" })
        root.removeView(card)
        root.addView(card)
        assertEquals(listOf(b, a), order(first))
        first.clear()
        root.removeView(card)
        root.addView(card)
        assertTrue("both sockets are up to date", first.none { it.optString("type") == "snapshot" })
    }

    @Test fun reattachFollowsGroupMembersThatBecameAvailableWhileAttached() {
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        val store = EntityStore().apply {
            putLocal(lamp("on"))
            applyCompressedEvent(JSONObject("""{"a":{"group.downstairs":{"s":"on"}}}"""))
        }
        val watched = ArrayList<String>()
        val card = WebIslandCardView(context(store, islands, true, ArrayList(), watched = watched),
            LovelaceParser.parseCard(JSONObject("""{"type":"custom:group-card","entity":"group.downstairs"}""")))
        val root = viewport(card)
        val sent = ArrayList<JSONObject>()
        slots(islands).values.single().onConnected { sent += it }
        store.applyCompressedEvent(JSONObject("""{"c":{"group.downstairs":{"+":{"a":{"entity_id":["light.lounge_lamp","light.hall"]}}}}}"""))
        fun moveAndCheck(id: String) {
            sent.clear()
            root.removeView(card)
            root.addView(card)
            assertTrue("the new member is followed", id in watched)
            val snapshot = sent.single { it.optString("type") == "snapshot" }
            assertEquals("on", snapshot.getJSONObject("states").getJSONObject(id).getString("state"))
            sent.clear()
            store.applyCompressedEvent(JSONObject("""{"c":{"$id":{"+":{"s":"off"}}}}"""))
            val patch = sent.single { it.optString("type") == "patch" }
            assertEquals("off", patch.getJSONObject("states").getJSONObject(id).getString("state"))
        }
        moveAndCheck("light.lounge_lamp")
        store.applyCompressedEvent(JSONObject("""{"a":{"light.hall":{"s":"on"}}}"""))
        moveAndCheck("light.hall")
    }

    @Test fun steadyStatePatchesSkipUserJsonSerializationWhenUserReferenceIsUnchanged() {
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        val store = EntityStore().apply { putLocal(lamp("on")) }
        var reads = 0
        fun trackedUser(id: String, name: String): JSONObject = object : JSONObject() {
            override fun optString(nameKey: String?, fallback: String?): String {
                if (nameKey == "id") reads++
                return super.optString(nameKey, fallback)
            }
        }.put("id", id).put("name", name).put("is_admin", false)

        var user = trackedUser("user-1", "Wall")
        val ctx = VitroCardContext(
            context = activity, haBase = base, store = store, theme = ThemeResolver.resolve(ThemeCatalog(), true),
            resources = emptyList(), accessToken = { "tok-1" }, haUser = { user }, callService = { _, _, _, _ -> },
            navigate = {}, openMoreInfo = {}, fetchHistory = { _, _, _ -> }, subscribeTemplate = { _, _ -> {} },
            islandServer = islands, openIslandPage = { RecordingPage(activity) },
        )
        val island = WebIslandCardView(ctx, LovelaceParser.parseCard(JSONObject(cardJson)))
        val root = FrameLayout(activity)
        activity.setContentView(root)
        root.addView(island)
        idle()
        val sent = ArrayList<JSONObject>()
        slots(islands).values.single().onConnected { sent += it }
        sent.clear()
        reads = 0

        // 20 state patches with the same user reference must not call islandUser()/toString() under seedLock.
        repeat(20) { i -> store.putLocal(lamp(if (i % 2 == 0) "off" else "on")) }
        assertEquals("20 patches delivered", 20, sent.count { it.getString("type") == "patch" })
        assertEquals("zero auth messages on unchanged sign-in", 0, sent.count { it.getString("type") == "auth" })
        assertEquals("unchanged user reference must skip islandUser/JSON serialization on patches", 0, reads)

        // A new JSONObject with identical content compares once, sends no duplicate auth, and caches the new ref.
        sent.clear()
        user = trackedUser("user-1", "Wall")
        store.putLocal(lamp("on"))
        assertEquals(0, sent.count { it.getString("type") == "auth" })
        assertEquals(1, reads)
        store.putLocal(lamp("off"))
        assertEquals("new equal reference cached for subsequent patches", 1, reads)

        // A new JSONObject with changed content sends auth once.
        user = trackedUser("user-2", "Hall")
        store.putLocal(lamp("on"))
        assertEquals(1, sent.count { it.getString("type") == "auth" })
        assertEquals("user-2", sent.first { it.getString("type") == "auth" }.getJSONObject("user").getString("id"))
        island.release()
    }

    @Test fun displayOnlyChangeWhileDetachedCatchesUpWithoutFullSnapshotReseed() {
        val islands = VitroIslandServer(haBase = { base }, accessToken = { null }).also { islandServers += it }
        val store = EntityStore().apply { putLocal(lamp("on")) }
        val pages = ArrayList<RecordingPage>()
        val island = WebIslandCardView(
            context(store, islands, dark = true, pages),
            LovelaceParser.parseCard(JSONObject(cardJson)),
        )
        val root = FrameLayout(activity)
        activity.setContentView(root)
        root.addView(island)
        idle()
        val sent = ArrayList<JSONObject>()
        val slot = slots(islands).values.single()
        slot.onConnected { sent += it }
        slot.onMessage(JSONObject().put("type", "caps").put("icons", true)) {}
        sent.clear()

        // Display-only renotifyAll while detached: re-attach must NOT send a full snapshot.
        root.removeView(island)
        store.renotifyAll()
        root.addView(island)
        idle()
        assertEquals("display-only change while detached skips full snapshot", 0, sent.count { it.getString("type") == "snapshot" })
        island.release()
    }
}
