/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.Engine
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.PageHost
import dev.glassworks.engine.PagePort
import dev.glassworks.engine.vitro.cards.EmptyStateCardView
import dev.glassworks.engine.vitro.cards.HaButton
import dev.glassworks.engine.vitro.cards.HeadingCardView
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.data.WarmDashboardCache
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.HaToast
import dev.glassworks.engine.vitro.ui.HeaderAction
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.HeaderActions
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroMetrics
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.web.HaPageData
import dev.glassworks.web.HaPageStorage
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The warm start over a scripted Home Assistant ([FakeHaServer]): a restart draws the kept themes at once and the kept
 * dashboard once HA has said the user may open it and the view's live states are in; HA's answer of the same config
 * builds nothing again, a changed one builds once, and nothing on disk is a state, a token or who the user is.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WarmStartTest {
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()
    @get:Rule val lockOrder = LockOrderChecks()

    private val base = FakeHaServer.BASE
    private var dashboardUrl = "$base/wall-test/living"
    private val server = FakeHaServer().apply { acceptedTokens = setOf(TOKEN, OTHER_TOKEN) }
    private val host = RecordingHost()
    private lateinit var activity: Activity
    private val engines = ArrayList<VitroEngine>()
    private val opened = ArrayList<Page>()

    @Before
    fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    }

    @After
    fun tearDown() {
        HaPageStorage.closed = false // a reset's clear() closes it until the process ends: the next test starts open
        engines.forEach { runCatching { it.islandServer.stop() } }
        opened.forEach(::closeClient)
        server.shutdown()
    }

    private val warmDir: File get() = File(activity.applicationContext.cacheDir, HaPageData.WARM_CACHE)

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun awaitMain(message: String, timeoutMs: Long = 10_000, cond: () -> Boolean) =
        awaitCondition(message, timeoutMs, tick = { idle() }, cond = cond)

    /** Lets the reader thread and the main thread work through what's in flight. */
    private fun settle(ms: Long = 300) {
        val until = System.nanoTime() + ms * 1_000_000
        while (System.nanoTime() < until) {
            idle()
            Thread.sleep(10)
        }
        idle()
    }

    /** Every write asked of the cache so far is on disk. */
    private fun flushCache() {
        val done = CountDownLatch(1)
        WarmDashboardCache.of(warmDir).flush { done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
    }

    private fun engine(warm: Boolean = true, token: String = TOKEN, fallback: Engine = RecordingEngine(), tokenNow: () -> String? = { token }) = VitroEngine(
        fallback = fallback,
        settings = {
            EngineSettings(secureHosts = listOf("192.0.2.10", "192.0.2.11"), zoom = 1f, remoteDebugging = false, dashboard = dashboardUrl)
        },
        // #1572's HaToken: a token, or signed out when there is none.
        tokenProvider = { _, done -> done(tokenNow()?.let { HaToken.Ok(it) } ?: HaToken.SignedOut("signed out")) },
        socketFactory = server::connect,
        testDashboard = { null },
    ).also {
        it.warmStart = warm
        engines += it
    }

    private fun vitroView(page: Page): VitroView = (page.view as ViewGroup).getChildAt(0) as VitroView

    private fun closeClient(page: Page) {
        runCatching {
            val f = page.javaClass.getDeclaredField("client")
            f.isAccessible = true
            (f.get(page) as? HaDashboardClient)?.close()
        }
    }

    /** A page of [engine] (a new start of the app), with every view build it makes recorded in [builds]. */
    private fun open(engine: VitroEngine, builds: MutableList<VitroMetrics>? = null): Page {
        val page = engine.open(activity, host, Color.BLACK).also { opened += it }
        idle()
        if (builds != null) {
            val vv = vitroView(page)
            val inner = vv.onMetrics
            vv.onMetrics = { m ->
                builds += m
                inner?.invoke(m)
            }
        }
        return page
    }

    /** A start that draws the dashboard from Home Assistant and keeps it, then goes (the app stops). */
    private fun firstStart(warm: Boolean = true, token: String = TOKEN) {
        val page = open(engine(warm, token))
        val before = host.messages("ready").size
        page.load(dashboardUrl)
        awaitMain("first start ready") { host.messages("ready").size > before }
        settle(100)
        flushCache()
        page.close()
        closeClient(page)
        idle()
    }

    private fun liveThemes() = ThemeCatalog.parse(server.themes, server.haVersion)

    /** [welcomed]: somebody dismissed Home's welcome, as on most homes. One that hasn't asks for one setting more. */
    private fun saveHome(welcomed: Boolean = true) {
        dashboardUrl = "$base/home"
        server.haConfig.put("state", "RUNNING")
        server.otherPanels = mapOf("home" to "home", "energy" to "energy")
        server.systemData["home"] = JSONObject().put("favorite_entities", JSONArray().put("light.lounge_lamp")).put("welcome_banner_dismissed", welcomed)
        firstStart()
        server.holdTypes += "frontend/get_system_data"
    }

    private fun welcomes(vv: VitroView): Int {
        fun all(v: View): List<View> = listOf(v) + ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
        return all(vv).count { it is dev.glassworks.engine.vitro.ui.HomeWelcomeBanner && it.visibility == View.VISIBLE }
    }

    /** The saved page comes with it. The version is read once, with Home's other settings, and kept with the warm start. */
    @Test fun aSavedHomeHasItsWelcomeAtOnce() {
        for (dismissed in listOf(false, true)) {
            server.systemData.remove("core")
            saveHome(welcomed = false)
            val asked = server.commands("frontend/get_system_data").count { it.optString("key") == "core" }
            val page = open(engine())
            val vv = vitroView(page)
            page.load(dashboardUrl)
            awaitMain("saved Home") { vv.dashboard?.source?.contains("light.lounge_lamp") == true && vv.currentViewOnScreen }
            settle()
            assertEquals("with the saved cards", 1, welcomes(vv))
            server.systemData["home"] = JSONObject(server.systemData["home"].toString()).put("welcome_banner_dismissed", dismissed)
            val saved = vv.dashboard
            server.release("frontend/get_system_data")
            awaitMain("live Home") { vv.dashboard !== saved || server.commands("frontend/get_system_data").count { it.optString("key") == "home" } >= 2 }
            settle(200)
            assertEquals("dismissed while the panel was off: $dismissed", if (dismissed) 0 else 1, welcomes(vv))
            assertEquals("not asked again", asked, server.commands("frontend/get_system_data").count { it.optString("key") == "core" })
            page.close(); closeClient(page); idle()
        }
    }

    @Test fun januaryShowsTheSavedRoomButWaitsForFreshSettingsBeforeSendingRoomPower() {
        server.haVersion = "2027.1.0"
        server.haConfig.put("version", server.haVersion).put("state", "RUNNING")
        server.otherPanels = mapOf("home" to "home", "light" to "light")
        server.deviceRegistry = JSONArray()
        server.areaRegistry = JSONArray("""[{"area_id":"lounge","name":"Lounge"}]""")
        server.entityRegistryDisplay = JSONObject("""{"entity_categories":{},"entities":[
            {"ei":"light.lounge_lamp","ai":"lounge"},{"ei":"light.hidden","ai":"lounge"}]}""")
        server.initialEntities.put("light.hidden", JSONObject("""{"s":"on","a":{}}"""))
        dashboardUrl = "$base/home/areas-lounge"
        firstStart()
        server.systemData["light"] = JSONObject("""{"hidden":["light.hidden"]}""")
        server.holdTypes += "frontend/subscribe_system_data"
        val page = open(engine())
        val view = vitroView(page)
        page.load(dashboardUrl)
        fun button() = descendants(view.contentHost).filterIsInstance<HeadingCardView>().flatMap(::descendants)
            .filterIsInstance<MdiIconView>().filter { it.icon == "mdi:power" }.map { it.parent as View }
            .firstOrNull { it.visibility == View.VISIBLE && it.isClickable }
        awaitMain("saved room while January settings are pending") { button() != null }
        val saved = view.dashboard
        button()!!.performClick()
        awaitMain("the old command was refused") { HaToast.serviceUnavailable("light", "turn_off").message in view.toastMessages }
        assertTrue(server.commands("call_service").isEmpty())
        server.release("frontend/subscribe_system_data")
        awaitMain("live room") { view.dashboard !== saved && button() != null }
        button()!!.performClick()
        awaitMain("only the visible lamp") { server.commands("call_service").isNotEmpty() }
        val call = server.commands("call_service").single()
        assertEquals("turn_off", call.getString("service"))
        assertEquals("""{"entity_id":["light.lounge_lamp"]}""", call.getJSONObject("target").toString())
    }

    @Test fun savedAdminRoomIsExpandedWhileLiveHomeIsPending() {
        server.areaRegistry = JSONArray("""[{"area_id":"empty","name":"Empty"}]""")
        saveHome()
        val page = open(engine())
        val vv = vitroView(page)
        server.holdTypes += "auth/current_user"
        page.load("$base/home/areas-empty")
        awaitMain("user pending") { server.commands("auth/current_user").size >= 2 }
        flushCache()
        idle()
        assertNull(roomButtons(vv))
        server.release("auth/current_user")
        awaitMain("saved room") { roomButtons(vv) == 2 }
        val room = vv.dashboard!!.views[vv.currentViewIndex]
        assertFalse(room.strategy)
        assertEquals(2, room.cards.single().raw.getJSONArray("buttons").length())
        server.release("frontend/get_system_data")
    }

    private fun descendants(v: View): List<View> = listOf(v) +
        if (v is ViewGroup) (0 until v.childCount).flatMap { descendants(v.getChildAt(it)) } else emptyList()

    private fun roomButtons(view: VitroView): Int? = descendants(view.contentHost).filterIsInstance<EmptyStateCardView>()
        .singleOrNull()?.let { descendants(it).filterIsInstance<HaButton>().size }

    private fun homeClient(page: Page) =
        page.javaClass.getDeclaredField("client").apply { isAccessible = true }.get(page) as HaDashboardClient

    @Test fun shortDisconnectWithSameRoleKeepsViewsAndHeaderWithoutRebuild() {
        server.areaRegistry = JSONArray("""[{"area_id":"empty","name":"Empty"}]""")
        server.haConfig.put("state", "RUNNING")
        server.otherPanels = mapOf("home" to "home")
        dashboardUrl = "$base/home/overview"
        val page = open(engine())
        val view = vitroView(page)
        view.hideHeader = false
        page.load(dashboardUrl)
        awaitMain("overview built") { view.viewCache[0] != null }
        val overviewView = view.viewCache[0]!!
        page.load("$base/home/areas-empty")
        awaitMain("admin room built") { roomButtons(view) == 2 && view.viewCache[1] != null }
        val roomView = view.viewCache[1]!!
        val shownChild = view.contentHost.getChildAt(0)
        val client = homeClient(page)
        server.holdTypes += "auth/current_user"
        server.dropConnection()
        awaitMain("reconnecting") { server.commands("auth/current_user").size == 2 }
        assertEquals("room stays on screen during short drop", 2, roomButtons(view))
        assertFalse("no loading screen on short drop", view.statusShowing)
        assertTrue(HeaderAction.EDIT_AREA in HeaderActions.forView(view, false).buttons)
        assertTrue(HeaderAction.ADD in HeaderActions.forView(view, false).buttons)
        assertTrue(overviewView === view.viewCache[0])
        assertTrue(roomView === view.viewCache[1])
        assertTrue(shownChild === view.contentHost.getChildAt(0))
        assertNull(client.knownUserId)
        assertFalse(client.accessKnown())
        server.release("auth/current_user")
        awaitMain("reconnected and regenerated") { server.answered.count { it == "get_states" } == 2 && client.accessKnown() }
        settle()
        assertTrue("same overview view object stays", overviewView === view.viewCache[0])
        assertTrue("same room view object stays", roomView === view.viewCache[1])
        assertTrue("same attached view stays", shownChild === view.contentHost.getChildAt(0))
        assertEquals(2, roomButtons(view))
        assertFalse(view.statusShowing)
        assertTrue(HeaderAction.EDIT_AREA in HeaderActions.forView(view, false).buttons)
    }

    @Test fun adminBecomesMemberOnReconnect() = reconnectRoom(true, false)
    @Test fun memberBecomesAdminOnReconnect() = reconnectRoom(false, true)
    @Test fun sameUserOnANewConnectionCannotOverwriteTheNewSavedRoom() = reconnectRoom(true, true)
    @Test fun differentUserOnReconnect() = reconnectRoom(true, true, "second-user")

    private fun reconnectRoom(before: Boolean, after: Boolean, nextId: String = "wall-user") {
        val first = server.currentUser!!.put("is_admin", before)
        server.areaRegistry = JSONArray("""[{"area_id":"empty","name":"Empty"}]""")
        server.haConfig.put("state", "RUNNING")
        server.otherPanels = mapOf("home" to "home")
        dashboardUrl = "$base/home/areas-empty"
        val fallback = RecordingEngine()
        val page = open(engine(fallback = fallback))
        val view = vitroView(page)
        view.hideHeader = false
        page.load(dashboardUrl)
        awaitMain("first room") { roomButtons(view) == if (before) 2 else 0 }
        val previous = view.dashboard!!
        val client = homeClient(page)
        val receiver = HaDashboardClient::class.java.getDeclaredField("listener").apply { isAccessible = true }.get(client)
        val roleChanged = before != after || nextId != "wall-user"
        server.holdTypes += "auth/current_user"
        if (roleChanged) server.holdTypes += "get_states"
        server.currentUser = JSONObject(first.toString()).put("id", nextId).put("is_admin", after)
        server.areaRegistry = JSONArray("""[{"area_id":"empty","name":"New name"}]""")
        server.dropConnection()
        awaitMain("reconnecting") { server.commands("auth/current_user").size == 2 }
        assertTrue("last confirmed user stays on screen until reconnect answers", view.session!!.haUser().has("id"))
        assertNull(client.knownUserId)
        assertFalse(client.accessKnown())
        assertFalse(client.mayOpen("not-in-panels"))
        assertEquals("previous room stays until new role answers", if (before) 2 else 0, roomButtons(view))
        assertFalse(view.statusShowing)
        server.release("auth/current_user")
        if (roleChanged) {
            awaitMain("role changed: old room cleared at once") { roomButtons(view) == null && client.accessKnown() }
            assertTrue(view.statusShowing)
            if (!after) {
                for (narrow in listOf(false, true)) {
                    val actions = HeaderActions.forView(view, narrow)
                    assertFalse((actions.buttons + actions.overflow).any { it == HeaderAction.ADD || it == HeaderAction.EDIT_AREA })
                }
                view.header.invokeAction(HeaderAction.EDIT_AREA)
                view.header.invokeAction(HeaderAction.DEVICE)
                idle()
                assertTrue("the demoted user cannot run old actions", fallback.opens.isEmpty())
            }
            server.release("get_states")
        }
        awaitMain("new room") {
            roomButtons(view) == (if (after) 2 else 0) &&
                view.dashboard?.views?.singleOrNull { it.path == "areas-empty" }?.title == "New name"
        }
        assertFalse(view.statusShowing)
        val newRoom = view.contentHost.getChildAt(0)
        assertEquals(after, HeaderAction.EDIT_AREA in HeaderActions.forView(view, false).buttons)
        if (!after) {
            view.header.invokeAction(HeaderAction.EDIT_AREA)
            view.header.invokeAction(HeaderAction.DEVICE)
            idle()
            assertTrue("the member cannot run old actions", fallback.opens.isEmpty())
        }
        (receiver as HaDashboardClient.Listener).onDashboardConfig("home", previous)
        idle()
        val key = WarmDashboardCache.Key.of(base, VitroCardContext.tokenSignIn(TOKEN))!!.home(nextId, after, false, server.haVersion)!!
        var title: String? = null
        WarmDashboardCache.of(warmDir).loadHome(key) { cfg -> title = cfg?.views?.singleOrNull { it.path == "areas-empty" }?.title }
        flushCache()
        assertEquals("the last connection must not overwrite the file", "New name", title)
        assertTrue("the old room must not replace the new view", newRoom === view.contentHost.getChildAt(0))
        assertEquals(2, server.commands("get_states").size)
        assertNull(server.eventSubscriptionId("user_updated"))
    }

    @Test fun restartWithAnAdminRoomOpenClearsViewsBeforeEarlyThemeUpdate() {
        server.areaRegistry = JSONArray("""[{"area_id":"empty","name":"Empty"}]""")
        server.haConfig.put("state", "RUNNING")
        server.otherPanels = mapOf("home" to "home")
        dashboardUrl = "$base/home/areas-empty"
        val fallback = RecordingEngine()
        val page = open(engine(fallback = fallback))
        val view = vitroView(page)
        view.hideHeader = false
        page.load(dashboardUrl)
        awaitMain("admin room") { roomButtons(view) == 2 }
        server.holdTypes += "auth/current_user"
        server.currentUser = JSONObject(server.currentUser.toString()).put("is_admin", false)
        page.restart()
        awaitMain("restarted connection waiting for user") { server.commands("auth/current_user").size == 2 }
        assertNull("admin room cleared on restart", roomButtons(view))
        assertNull(view.dashboard)
        assertTrue(view.statusShowing)
        for (narrow in listOf(false, true)) {
            val actions = HeaderActions.forView(view, narrow)
            assertFalse((actions.buttons + actions.overflow).any { it == HeaderAction.ADD || it == HeaderAction.EDIT_AREA })
        }
        view.header.invokeAction(HeaderAction.EDIT_AREA)
        view.header.invokeAction(HeaderAction.DEVICE)
        idle()
        assertTrue(fallback.opens.isEmpty())
        // An early theme update arriving before auth/current_user must not redraw the old admin room.
        view.setThemes(ThemeCatalog(themes = mapOf("Night" to ThemeCatalog.ThemeDefinition(mapOf("primary-color" to "#112233")))))
        view.setUserTheme("Night", true)
        view.applyThemeConfig(JSONObject())
        idle()
        assertNull("theme update cannot redraw cleared admin room", roomButtons(view))
        assertNull(view.dashboard)
        assertTrue(view.statusShowing)
        server.release("auth/current_user")
        awaitMain("member room after restart") { roomButtons(view) == 0 }
        assertFalse(view.statusShowing)
    }

    @Test fun serverSwitchAfterRestartClearsAdminRoomBeforeEarlyThemeUpdate() {
        server.areaRegistry = JSONArray("""[{"area_id":"empty","name":"Empty"}]""")
        server.haConfig.put("state", "RUNNING")
        server.otherPanels = mapOf("home" to "home")
        dashboardUrl = "$base/home/areas-empty"
        val page = open(engine())
        val view = vitroView(page)
        view.hideHeader = false
        page.load(dashboardUrl)
        awaitMain("admin room on first server") { roomButtons(view) == 2 }
        val former = homeClient(page)
        server.holdTypes += "auth/current_user"
        server.currentUser = JSONObject(server.currentUser.toString()).put("is_admin", false)
        // MainActivity.leaveOldAddress calls restart() before loading the new server URL.
        dashboardUrl = "http://192.0.2.11:8123/home/areas-empty"
        page.restart()
        page.load(dashboardUrl)
        awaitMain("new server waiting for user") { homeClient(page) !== former && server.commands("auth/current_user").size >= 2 }
        assertEquals(0, former.currentUser.length())
        assertNull("old admin room cleared on server switch", roomButtons(view))
        assertNull(view.dashboard)
        view.setThemes(ThemeCatalog(themes = mapOf("Other" to ThemeCatalog.ThemeDefinition(mapOf("primary-color" to "#334455")))))
        view.setUserTheme("Other", false)
        idle()
        assertNull("theme update on new server cannot redraw old admin room", roomButtons(view))
        server.release("auth/current_user")
        awaitMain("member room on new server") { roomButtons(view) == 0 }
    }

    @Test fun refusedCurrentUserClearsAdminRoomBeforePanelsAnswer() {
        server.areaRegistry = JSONArray("""[{"area_id":"empty","name":"Empty"}]""")
        server.haConfig.put("state", "RUNNING")
        server.otherPanels = mapOf("home" to "home")
        dashboardUrl = "$base/home/areas-empty"
        val fallback = RecordingEngine()
        val page = open(engine(fallback = fallback))
        val view = vitroView(page)
        view.hideHeader = false
        page.load(dashboardUrl)
        awaitMain("admin room") { roomButtons(view) == 2 }
        val client = homeClient(page)
        server.holdPanels = true
        server.currentUser = null
        server.dropConnection()
        awaitMain("refused auth/current_user answered while get_panels is still held") {
            server.answered.count { it == "auth/current_user" } == 2 && view.dashboard == null
        }
        assertFalse("get_panels is still held", client.accessKnown())
        assertNull("admin room cleared before get_panels", roomButtons(view))
        assertTrue(view.statusShowing)
        for (narrow in listOf(false, true)) {
            val actions = HeaderActions.forView(view, narrow)
            assertFalse((actions.buttons + actions.overflow).any { it == HeaderAction.ADD || it == HeaderAction.EDIT_AREA })
        }
        view.setThemes(ThemeCatalog(themes = mapOf("Night" to ThemeCatalog.ThemeDefinition(mapOf("primary-color" to "#112233")))))
        view.setUserTheme("Night", true)
        idle()
        assertNull("theme update cannot redraw cleared admin room", roomButtons(view))
        server.releasePanels()
    }

    @Test fun refusedAreaListAfterRoleChangeDoesNotReuseOrSavePreviousUsersRooms() {
        server.areaRegistry = JSONArray("""[{"area_id":"empty","name":"Secret room"}]""")
        server.haConfig.put("state", "RUNNING")
        server.otherPanels = mapOf("home" to "home")
        dashboardUrl = "$base/home/areas-empty"
        val fallback = RecordingEngine()
        val page = open(engine(fallback = fallback))
        val view = vitroView(page)
        page.load(dashboardUrl)
        awaitMain("admin room") { roomButtons(view) == 2 }
        server.currentUser = JSONObject(server.currentUser.toString()).put("id", "second-user").put("is_admin", false)
        server.failAreaRegistry = true
        server.dropConnection()
        awaitMain("refused area list sends Home to HA's frontend instead of reusing the previous user's areas") {
            fallback.pages.any { it.loads.isNotEmpty() }
        }
        assertNull(roomButtons(view))
        assertNull(view.dashboard)
        flushCache()
        val key = WarmDashboardCache.Key.of(base, VitroCardContext.tokenSignIn(TOKEN))!!.home("second-user", false, false, server.haVersion)!!
        var saved: dev.glassworks.engine.vitro.model.DashboardConfig? = null
        WarmDashboardCache.of(warmDir).loadHome(key) { saved = it }
        flushCache()
        assertNull("nothing from the previous user's areas is saved for the new user", saved)
    }

    @Test fun originalStatesClearsAdminEmptyStateOnDemotionAndNeverCachesItRoleFree() {
        server.initialEntities = JSONObject()
        server.entityRegistryDisplay = JSONObject().put("entities", JSONArray()).put("entity_categories", JSONObject())
        server.deviceRegistry = JSONArray()
        server.dashboardConfig = JSONObject().put("strategy", JSONObject().put("type", "original-states"))
        dashboardUrl = "$base/wall-test"
        val page = open(engine())
        val view = vitroView(page)
        page.load(dashboardUrl)
        awaitMain("admin original-states empty state") { roomButtons(view) == 1 }
        assertEquals(true, view.dashboard?.homeAccess?.admin)
        flushCache()
        var kept: WarmDashboardCache.Bundle? = null
        WarmDashboardCache(warmDir, io = { it.run() }).load(WarmDashboardCache.Key.of(base, SIGN_IN)!!, "wall-test") { kept = it }
        assertNull("original-states is never written to the role-free warm slot", kept?.config)

        server.currentUser = JSONObject(server.currentUser.toString()).put("is_admin", false)
        server.holdTypes += "get_states"
        server.dropConnection()
        awaitMain("demotion clears admin original-states before get_states answers") {
            server.answered.count { it == "auth/current_user" } == 2 && view.dashboard == null
        }
        assertNull(roomButtons(view))
        assertTrue(view.statusShowing)
        server.release("get_states")
        awaitMain("member original-states empty state") { roomButtons(view) == 0 }
        assertEquals(false, view.dashboard?.homeAccess?.admin)
    }

    @Test fun restartClosesOldClientBeforeClearingTheEntityStore() {
        val page = open(engine())
        val view = vitroView(page)
        page.load(dashboardUrl)
        awaitMain("initial states loaded") { view.store["light.lounge_lamp"] != null }
        val oldClient = homeClient(page)
        var closedBeforeClear: Boolean? = null
        view.store.subscribe("light.lounge_lamp") { state ->
            if (state == null && closedBeforeClear == null) {
                closedBeforeClear = oldClient.currentUser.length() == 0 && !oldClient.accessKnown()
            }
        }
        server.refuseConnections = true
        page.restart()
        assertEquals("old client must close before store.clear() runs", true, closedBeforeClear)
        assertNull(view.store["light.lounge_lamp"])
    }

    @Test fun clearHomeViewsDropsPendingStateWaitListeners() {
        server.haConfig.put("state", "RUNNING")
        server.otherPanels = mapOf("home" to "home")
        server.systemData["home"] = JSONObject().put("favorite_entities", JSONArray().put("light.lounge_lamp"))
        server.holdTypes += "subscribe_entities"
        dashboardUrl = "$base/home/overview"
        val page = open(engine(warm = false))
        val view = vitroView(page)
        view.holdFirstBuildForStatesMs = 60_000
        page.load(dashboardUrl)
        awaitMain("Home overview waiting on initial entity states") {
            view.dashboard != null && view.store.listenerCount("light.lounge_lamp") > 0
        }
        server.currentUser = JSONObject(server.currentUser.toString()).put("is_admin", false)
        server.holdTypes += "get_states"
        server.dropConnection()
        awaitMain("demotion clears Home and drops pending state waits") {
            server.answered.count { it == "auth/current_user" } == 2 && view.dashboard == null
        }
        assertEquals("clearHomeViews must cancel BuildScheduler waits", 0, view.store.listenerCount("light.lounge_lamp"))
        server.release("subscribe_entities")
        server.release("get_states")
    }

    @Test fun anotherServerWithTheSameUserAndConnectionNumberCannotReuseAnAdminRoom() {
        server.areaRegistry = JSONArray("""[{"area_id":"empty","name":"Empty"}]""")
        saveHome()
        val page = open(engine())
        val view = vitroView(page)
        page.load("$base/home/areas-empty")
        awaitMain("saved room") { roomButtons(view) == 2 }
        val old = view.dashboard!!
        val former = homeClient(page)
        dashboardUrl = "http://192.0.2.11:8123/home/areas-empty"
        page.load(dashboardUrl)
        awaitMain("another server") { homeClient(page) !== former && homeClient(page).accessKnown() }
        assertEquals(0, former.currentUser.length())
        val receiver = HaDashboardClient::class.java.getDeclaredField("listener").apply { isAccessible = true }.get(homeClient(page))
        (receiver as HaDashboardClient.Listener).onDashboardConfig("home", old)
        idle()
        assertNull(roomButtons(view))
        server.release("frontend/get_system_data")
        awaitMain("other server's room") { roomButtons(view) == 2 }
    }

    @Test fun savedHomeWaitsForUserAndPanelAndBuildsOnceWhenLiveMatches() {
        saveHome()
        server.holdTypes += "auth/current_user"
        server.holdPanels = true
        val builds = CopyOnWriteArrayList<VitroMetrics>()
        val page = open(engine(), builds)
        val vv = vitroView(page)
        page.load(dashboardUrl)
        awaitMain("the new sign-in") { server.commands("auth/current_user").size == 2 }
        flushCache()
        idle()
        assertNull(vv.dashboard)
        server.release("auth/current_user")
        awaitMain("user answered") { server.answered.count { it == "auth/current_user" } == 2 }
        flushCache()
        idle()
        assertNull(vv.dashboard)
        server.releasePanels()
        awaitMain("saved Home before system data") { builds.isNotEmpty() }
        assertTrue(vv.dashboard!!.source!!.contains("light.lounge_lamp"))
        assertEquals(1, builds.size)
        server.release("frontend/get_system_data")
        awaitMain("live Home") { server.answered.count { it == "frontend/get_system_data" } == 4 }
        settle()
        assertEquals(1, builds.size)
    }

    @Test fun savedHomeMatchesTheWholeLiveDashboardWithCachingOff() {
        server.areaRegistry = JSONArray().apply {
            repeat(24) { put(JSONObject().put("area_id", "room_$it").put("name", "Room $it")) }
        }
        saveHome()
        val warm = open(engine())
        warm.load(dashboardUrl)
        awaitMain("saved overview and areas") { vitroView(warm).dashboard?.views?.count { it.path?.startsWith("areas-") == true } == 24 }
        val saved = vitroView(warm).dashboard!!.source
        assertNotNull(saved)
        warm.close()
        closeClient(warm)
        server.release("frontend/get_system_data")
        val cold = open(engine(warm = false))
        cold.load(dashboardUrl)
        awaitMain("freshly generated dashboard") { vitroView(cold).dashboard != null }
        assertEquals(saved, vitroView(cold).dashboard!!.source)
    }

    @Test fun aFailedLiveHomeReplacesTheSavedLayoutWithTheSamePageAsAColdStart() {
        saveHome()
        server.failAreaRegistry = true
        fun failedHome(warm: Boolean): String {
            val engine = engine(warm)
            val fallback = engine.fallback as RecordingEngine
            val page = open(engine)
            val vv = vitroView(page)
            page.load(dashboardUrl)
            if (warm) {
                awaitMain("saved Home visible before the live failure") {
                    vv.visibility == View.VISIBLE && vv.dashboard?.source?.contains("light.lounge_lamp") == true
                }
                server.release("frontend/get_system_data")
            }
            awaitMain("the frontend owns Home after the area read fails") {
                vv.visibility == View.GONE && fallback.pages.any { it.loads.isNotEmpty() }
            }
            val url = fallback.pages.first { it.loads.isNotEmpty() }.loads.first()
            page.close()
            closeClient(page)
            return url
        }
        val afterFailure = failedHome(warm = true)
        flushCache()
        assertFalse(warmDir.walkTopDown().any { it.isFile && it.extension == "cfg" })
        assertEquals(dashboardUrl, afterFailure)
        assertEquals(failedHome(warm = false), afterFailure)
    }

    @Test fun savedHomeAlsoOpensAfterTheDefaultDashboardSendsTheUserHome() {
        saveHome()
        val answered = server.answered.count { it == "frontend/get_system_data" }
        server.missingDashboards = setOf("lovelace")
        server.dashboards = JSONArray()
        dashboardUrl = "$base/lovelace"
        val page = open(engine())
        page.load(dashboardUrl)
        awaitMain("redirect to Home") { server.commands("frontend/get_system_data").size == 4 }
        awaitMain("saved Home after redirect") { vitroView(page).dashboard?.source?.contains("light.lounge_lamp") == true }
        assertEquals("no live options answered after redirect", answered, server.answered.count { it == "frontend/get_system_data" })
        server.release("frontend/get_system_data")
    }

    @Test fun savedHomeRetriesWhenPanelsChangeDuringTheDiskRead() {
        saveHome()
        val gate = CountDownLatch(1)
        WarmDashboardCache.of(warmDir).flush { gate.await(20, TimeUnit.SECONDS) }
        val page = open(engine())
        val vv = vitroView(page)
        try {
            page.load(dashboardUrl)
            awaitMain("first access check") {
                server.commands("frontend/get_system_data").size == 4 && server.eventSubscriptionId("panels_updated") != null
            }
            server.holdPanels = true
            server.pushPanelsUpdated()
            awaitMain("panels pending again") { server.commands("get_panels").size == 3 }
        } finally {
            gate.countDown()
        }
        flushCache()
        idle()
        assertNull("cannot use the first access check", vv.dashboard)
        server.releasePanels()
        awaitMain("saved Home after renewed access") { vv.dashboard?.source?.contains("light.lounge_lamp") == true }
    }

    @Test fun reconnectToStartingReplacesSavedHomeBeforeLiveOptionsArrive() {
        homeWhileWaitingForOptions("starting") {
            server.haConfig = JSONObject(server.haConfig.toString()).put("state", "NOT_RUNNING")
            server.dropConnection()
        }
    }

    @Test fun recoveryReplacesSavedHomeBeforeLiveOptionsArrive() {
        homeWhileWaitingForOptions("recovery-mode") {
            server.haConfig = JSONObject(server.haConfig.toString()).put("recovery_mode", true)
            server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        }
    }

    private fun homeWhileWaitingForOptions(expected: String, change: () -> Unit) {
        saveHome()
        val engine = engine()
        val page = open(engine)
        val fallback = engine.fallback as RecordingEngine
        val vv = vitroView(page)
        page.load(dashboardUrl)
        awaitMain("saved Home with live options pending") {
            vv.dashboard?.source?.contains("light.lounge_lamp") == true && server.commands("frontend/get_system_data").size == 4
        }
        change()
        fun card() = vv.dashboard?.views?.singleOrNull()?.sections?.singleOrNull()?.cards?.singleOrNull()?.type
        fun replaced() = if (expected == "starting") {
            card() == expected && vv.visibility == View.VISIBLE
        } else {
            vv.visibility == View.GONE && fallback.pages.any { "$dashboardUrl/0" in it.loads }
        }
        awaitMain("Home shows $expected without the old answers", 15_000) { replaced() }
        server.release("frontend/get_system_data")
        settle()
        assertTrue("the old options cannot restore the saved layout", replaced())
        flushCache()
        assertFalse(warmDir.walkTopDown().any { it.isFile && it.extension == "cfg" })
    }

    @Test fun savedHomeKeepsTheTouchedCardAndScrollWhenAnAreaWasAdded() {
        server.areaRegistry = JSONArray().apply {
            repeat(24) { put(JSONObject().put("area_id", "room_$it").put("name", "Room $it")) }
        }
        saveHome()
        server.areaRegistry.put(JSONObject().put("area_id", "studio").put("name", "Studio"))
        val builds = CopyOnWriteArrayList<VitroMetrics>()
        val page = open(engine(), builds)
        val vv = vitroView(page)
        fun layout() {
            repeat(3) {
                idle()
                vv.measure(View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY))
                vv.layout(0, 0, 720, 400)
            }
        }
        page.load(dashboardUrl)
        awaitMain("saved overview") { builds.isNotEmpty() }
        layout()
        assertFalse(vv.dashboard!!.views.any { it.path == "areas-studio" })
        val before = vv.currentScroll()!!
        before.scrollTo(0, 160)
        assertEquals(160, before.scrollY)
        val draws = vv.session!!.stateDraws
        draws.touched(true)
        server.release("frontend/get_system_data")
        awaitMain("live settings") { server.answered.count { it == "frontend/get_system_data" } == 4 }
        settle()
        assertTrue(before === vv.currentScroll())
        draws.touched(false)
        awaitMain("live studio") { builds.size == 2 && vv.dashboard!!.views.any { it.path == "areas-studio" } }
        layout()
        assertEquals(160, vv.currentScroll()!!.scrollY)
    }

    @Test fun savedHomeIsBoundToTheUserRoleReleaseAndHomePanelEvenForTheSameSignIn() {
        saveHome()
        val user = server.currentUser!!
        val version = server.haVersion
        fun denied(reason: String) {
            val before = server.answered.count { it == "auth/current_user" }
            val page = open(engine())
            page.load(dashboardUrl)
            awaitMain(reason) { server.answered.count { it == "auth/current_user" } > before && server.answered.count { it == "get_panels" } > before }
            settle()
            flushCache()
            idle()
            assertNull(reason, vitroView(page).dashboard)
            page.close()
            closeClient(page)
        }
        server.currentUser = JSONObject(user.toString()).put("id", "another-user")
        denied("another user")
        server.currentUser = JSONObject(user.toString()).put("is_admin", false)
        denied("admin rights lost")
        server.currentUser = user
        release("2026.12.0")
        denied("another release")
        release(version)
        server.otherPanels = emptyMap()
        denied("Home missing from the panel list")
        server.otherPanels = mapOf("home" to "home", "energy" to "energy")
        val allowed = open(engine())
        allowed.load(dashboardUrl)
        awaitMain("the original user can still reopen the same saved Home") {
            vitroView(allowed).dashboard?.source?.contains("light.lounge_lamp") == true
        }
    }

    @Test fun openingElectricityLeavesOnlyTheOriginalSavedHomeOnDisk() {
        server.haConfig.put("version", "2026.12.2").put("components", JSONArray().put("energy"))
        server.energyPrefs = JSONObject("""{"energy_sources":[{"type":"grid","stat_energy_from":"sensor.import"}],"device_consumption":[]}""")
        saveHome()
        fun saved() = warmDir.walkTopDown().filter { it.isFile && it.extension == "cfg" }.single()
        val home = saved()
        val before = home.readBytes()
        assertTrue(home.readText().contains("light.lounge_lamp"))
        server.release("frontend/get_system_data")
        dashboardUrl = "$base/energy?historyBack=1&backPath=/home"
        val page = open(engine())
        page.load(dashboardUrl)
        awaitMain("native Electricity") { vitroView(page).dashboard?.views?.singleOrNull()?.path == "electricity" }
        flushCache()
        assertEquals(home, saved())
        assertTrue("Energy must not replace the saved Home", before.contentEquals(home.readBytes()))
    }

    @Test fun savedHomeKeepsOnlyDisplayConfigAndGoesOnSignOutAndReset() {
        server.initialEntities.put("person.reader", JSONObject("""{"s":"Private place","a":{"latitude":12.34567,"friendly_name":"Private name"}}"""))
        server.haConfig.put("components", JSONArray().put("usage_prediction").put("energy"))
        server.commonControls = listOf("person.reader")
        server.energyPrefs = JSONObject("""{"energy_sources":[{"type":"grid","stat_energy_from":"sensor.private_import"}]}""")
        saveHome()
        fun saved() = warmDir.walkTopDown().filter { it.isFile && it.extension == "cfg" }.joinToString { it.readText() }
        val text = saved()
        assertTrue(text.contains("person.reader"))
        assertTrue(text.contains("/energy?"))
        listOf("Private place", "12.34567", "Private name", "sensor.private_import", "wall-user", SIGN_IN, TOKEN, "rgb_color").forEach {
            assertFalse("private input in saved Home", text.contains(it))
        }
        val app = activity.applicationContext
        assertTrue(HaPageData.signInReplaced(app.cacheDir, SIGN_IN, null))
        assertTrue(saved().isEmpty())
        server.release("frontend/get_system_data")
        firstStart()
        assertTrue(saved().contains("person.reader"))
        assertTrue(HaPageData.forget(app))
        assertTrue(saved().isEmpty())
    }

    @Test fun lateEnergyWaitsForTheFingerToLiftAndBuildsHomeOnlyOnceMore() {
        dashboardUrl = "$base/home"
        val lamp = "light.lounge_lamp"
        server.systemData["home"] = JSONObject().put("favorite_entities", org.json.JSONArray().put(lamp))
        // No registry name overrides the state's friendly name, even after another test on this origin.
        server.entityRegistryDisplay = JSONObject().put("entities", org.json.JSONArray())
        server.haConfig.put("state", "RUNNING").put("components", org.json.JSONArray().put("energy"))
        server.otherPanels = mapOf("home" to "home", "energy" to "energy")
        server.energyPrefs = JSONObject("""{"energy_sources":[{"type":"grid","stat_energy_from":"sensor.grid"}]}""")
        server.holdTypes += "energy/get_prefs"
        val builds = CopyOnWriteArrayList<VitroMetrics>()
        val page = open(engine(warm = false), builds)
        val vv = vitroView(page)
        page.load(dashboardUrl)
        awaitMain("Home without the late summary") { builds.isNotEmpty() }
        val shown = vv.dashboard
        vv.openMoreInfo(lamp)
        awaitMain("More Info over Home") { vv.moreInfoOpen }
        val sheet = vv.openSheet!!
        fun title(view: View, name: String): Boolean = when (view) {
            is TextView -> view.text.contains(name)
            is ViewGroup -> (0 until view.childCount).any { title(view.getChildAt(it), name) }
            else -> false
        }
        awaitMain("lamp name before replacement") { title(sheet, "Lounge Lamp") }
        val draws = vv.session!!.stateDraws
        draws.touched(true)
        server.release("energy/get_prefs")
        awaitMain("HA answered") { "energy/get_prefs" in server.answered }
        settle()
        assertTrue(shown === vv.dashboard)
        assertEquals(1, builds.size)
        draws.touched(false)
        awaitMain("Home updated after release") { builds.size >= 2 }
        assertTrue(vv.dashboard!!.source!!.contains("/energy?"))
        assertTrue("More Info stays over the new Home", vv.moreInfoOpen)
        assertTrue(vv.openSheet === sheet && sheet.parent === vv && !sheet.isDismissed)
        settle()
        val changed = server.initialEntities.getJSONObject(lamp)
        changed.getJSONObject("a").put("friendly_name", "Reading lamp")
        vv.store.applyCompressedEvent(JSONObject().put("a", JSONObject().put(lamp, changed)))
        assertTrue("lamp has a listener", vv.store.listenerCount(lamp) > 0)
        assertEquals("Reading lamp", vv.store[lamp]?.friendlyName)
        awaitMain("same sheet still follows the lamp") { title(sheet, "Reading lamp") }
        assertTrue(vv.closeMoreInfo())
        assertEquals(2, builds.size)
        assertEquals(1, server.commands("get_states").size)
    }

    @Test
    fun aRestartDrawsTheKeptDashboardBeforeHomeAssistantAnswersAndItsSameAnswerBuildsNothing() {
        firstStart()
        // Home Assistant is slow to send the config, the themes and the resources this time.
        server.holdTypes += listOf("lovelace/config", "frontend/get_themes", "lovelace/resources")
        val builds = CopyOnWriteArrayList<VitroMetrics>()
        val page = open(engine(), builds)
        val vv = vitroView(page)
        val answeredBefore = server.answered.size
        page.load(dashboardUrl)

        awaitMain("the kept dashboard built once its live states landed") { builds.isNotEmpty() }
        val answered = server.answered.drop(answeredBefore)
        assertFalse("HA hasn't sent the config yet", "lovelace/config" in answered)
        assertTrue("but it has said who the user is", "get_panels" in answered && "auth/current_user" in answered)
        assertEquals("the kept config is the one HA sent last time", LovelaceParser.parseDashboard(JSONObject(FakeHaServer.DASHBOARD_JSON)).source, vv.dashboard?.source)
        assertEquals("in the kept themes", liveThemes(), vv.themeCatalog)
        assertTrue("with the kept resources: the build didn't wait for HA's", vv.resourcesKnown)
        assertEquals("Living", builds.single().viewTitle)

        server.release("frontend/get_themes")
        server.release("lovelace/resources")
        server.release("lovelace/config")
        awaitMain("HA answered") { server.answered.count { it == "lovelace/config" } >= 2 }
        settle()
        assertEquals("HA's answer is the kept config: no view is built again", 1, builds.size)
        assertEquals(liveThemes(), vv.themeCatalog)
    }

    private fun release(version: String) {
        server.haVersion = version
        server.haConfig = JSONObject(server.haConfig.toString()).put("version", version)
    }

    private fun known(page: Page): JSONObject? =
        (page.javaClass.getDeclaredField("client").apply { isAccessible = true }.get(page) as? HaDashboardClient)?.haConfig

    /**
     * What a card draws by its Home Assistant's release ([dev.glassworks.engine.vitro.data.HaRelease]) is right from the first
     * build: the config is asked for before who the user is, and the kept dashboard waits for that. After an update the view is
     * built again, as its themes are another release's.
     */
    @Test
    fun theKeptDashboardIsBuiltForTheReleaseThatAnswers() {
        release("2026.10.3")
        firstStart()
        server.holdTypes += "lovelace/config"
        val said = CopyOnWriteArrayList<String?>()
        val page = open(engine())
        val vv = vitroView(page)
        val inner = vv.onMetrics
        vv.onMetrics = { m -> said += known(page)?.optString("version"); inner?.invoke(m) }
        page.load(dashboardUrl)
        awaitMain("the kept dashboard built") { said.isNotEmpty() }
        assertEquals("2026.10.3", said.first())

        // Home Assistant is updated under the panel.
        val before = said.size
        release("2026.12.1")
        server.dropConnection()
        awaitMain("built again after the update", 30_000) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(200)); said.size > before }
        assertEquals("2026.12.1", said.last())
    }

    private val januaryTile = """{"views":[{"title":"Living","path":"living","cards":[
        {"type":"tile","entity":"light.lounge_lamp","name":"Old","primary":"New"},
        {"type":"entities","entities":["sensor.run_time"]}]}]}"""

    private fun words(v: View): List<String> =
        (if (v is TextView) listOf(v.text.toString()) else drawnWords(v)) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { words(g.getChildAt(it)) } } ?: emptyList())

    /**
     * Starts and lets everything answer, `get_config` last when it's [late] (else in the order it's asked, before who the user
     * is). What the first build drew of the release: the tile's line and the duration; and how many builds there were in all.
     */
    private fun start(late: Boolean, warm: Boolean = true, token: String = TOKEN, themesLast: Boolean = false): Pair<Pair<Boolean, Boolean>, Int> {
        if (late) server.holdTypes += "get_config"
        if (themesLast) server.holdTypes += "frontend/get_themes"
        val builds = CopyOnWriteArrayList<VitroMetrics>()
        val page = open(engine(warm, token), builds)
        val vv = vitroView(page)
        page.load(dashboardUrl)
        awaitMain("the dashboard built") { builds.isNotEmpty() }
        val texts = words(vv)
        assertTrue("$texts", ("Old" in texts) != ("New" in texts) && ("1h 8m" in texts) != ("1h 9m" in texts))
        settle()
        server.release("get_config")
        awaitMain("get_config answered") { known(page)?.has("version") == true }
        settle()
        server.release("frontend/get_themes")
        awaitMain("the live themes") { vv.themeCatalog.haVersion == server.haVersion }
        settle()
        val last = words(vv)
        assertEquals("the end is right however it began", listOf(server.haVersion >= "2027", server.haVersion >= "2027"), listOf("New" in last, "1h 9m" in last))
        page.close()
        closeClient(page)
        idle()
        return Pair(Pair("New" in texts, "1h 9m" in texts), builds.size)
    }

    private fun keptBy(version: String, token: String = TOKEN) {
        server.initialEntities.put("sensor.run_time", JSONObject("""{"s":"1.15","a":{"device_class":"duration","unit_of_measurement":"h","friendly_name":"Run time"}}"""))
        server.dashboardConfig = JSONObject(januaryTile)
        release(version)
        firstStart(token = token)
    }

    /** `auth_ok` says the release before anything is drawn: a late `get_config` finds the view as it should be. */
    @Test
    fun aKeptDashboardIsDrawnForItsReleaseOnceHoweverLateTheConfigIs() {
        for (version in listOf("2026.10.3", "2026.12.4", "2027.1.0")) {
            keptBy(version)
            val january = version == "2027.1.0"
            for (late in listOf(false, true)) assertEquals("$version late $late", (january to january) to 1, start(late))
        }
    }

    /** Home Assistant was updated since: right from the first build, and once more for the themes, which are the new release's. */
    @Test
    fun afterAnUpdateTheKeptDashboardIsDrawnForTheNewRelease() {
        keptBy("2026.12.4")
        release("2027.1.0")
        assertEquals((true to true) to 2, start(late = true, themesLast = true))
        release("2026.12.4")
        assertEquals("and back", (false to false) to 2, start(late = true, themesLast = true))
    }

    /**
     * Home Assistant's dashboard can be here before the disk has given the kept look. Built at once, the view was built again
     * for that look, and after an update a third time for the live themes.
     */
    @Test
    fun aDashboardThatComesBeforeTheDiskAnswersIsFirstBuiltWithTheKeptLook() = beforeTheDisk { builds, vv, disk ->
        assertEquals("not built yet", 0, builds.size)
        disk.countDown()
        awaitMain("the dashboard built") { builds.isNotEmpty() }
        settle()
        assertEquals("with the kept themes", "2026.12.4", vv.themeCatalog.haVersion)
        assertEquals(1, builds.size)
        server.release("frontend/get_themes")
        awaitMain("the live themes") { vv.themeCatalog.haVersion == "2027.1.0" }
        settle()
        assertEquals("and once more for the new release's themes", 2, builds.size)
    }

    @Test
    fun aDiskThatNeverAnswersHoldsTheDashboardOnlyShortly() = beforeTheDisk { builds, _, _ ->
        assertEquals(0, builds.size)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(350))
        awaitMain("the dashboard built") { builds.isNotEmpty() }
    }

    /** The dashboard's answer waits for the disk, and it's made admin only meanwhile: keeping it must not come after forgetting it. */
    @Test
    fun aDashboardRefusedWhileItsAnswerWaitsForTheDiskIsNotKept() {
        server.currentUser = JSONObject("""{"id": "wall-user", "name": "Wall Panel", "is_owner": false, "is_admin": false}""")
        goneWhileItsAnswerWaits("wall-test", gone = ::webPageOpened) {
            val panels = server.answered.count { it == "get_panels" }
            server.panelRequireAdmin["wall-test"] = true
            server.pushPanelsUpdated()
            awaitMain("the panels read again") { server.answered.count { it == "get_panels" } > panels }
        }
    }

    /** The same for one Home Assistant can't give the config of any more. */
    @Test
    fun aDashboardThatFailsWhileItsAnswerWaitsForTheDiskIsNotKept() = goneWhileItsAnswerWaits("wall-test", gone = ::webPageOpened) {
        server.dashboards = JSONArray()
        server.pushPanelsUpdated()
        settle()
        server.configError = "config_not_found"
        edited("wall-test")
    }

    /** The same for Overview, which Home Assistant replaces with Home once it has no config. */
    @Test
    fun anOverviewReplacedByHomeWhileItsAnswerWaitsForTheDiskIsNotKept() {
        server.otherPanels = mapOf("home" to "home")
        server.haConfig.put("state", "RUNNING")
        dashboardUrl = "$base/lovelace"
        val home = server.commands("frontend/get_system_data").size
        goneWhileItsAnswerWaits(null, gone = { server.commands("frontend/get_system_data").size > home }) {
            server.missingDashboards = setOf("lovelace")
            server.dashboards = JSONArray()
            edited(null)
        }
    }

    private fun webPageOpened() = engines.any { e -> (e.fallback as RecordingEngine).pages.any { it.loads.isNotEmpty() } }

    private fun kept(path: String?): WarmDashboardCache.Bundle {
        flushCache()
        var kept: WarmDashboardCache.Bundle? = null
        WarmDashboardCache(warmDir, io = { it.run() }).load(WarmDashboardCache.Key.of(base, SIGN_IN)!!, path) { kept = it }
        return kept!!
    }

    /** A second start whose live answer for [path] waits for the disk while [change] takes the dashboard away. [gone]: the page saw that. */
    private fun goneWhileItsAnswerWaits(path: String?, gone: () -> Boolean, change: () -> Unit) {
        firstStart()
        assertNotNull("the first start keeps it", kept(path).config)
        val disk = CountDownLatch(1)
        WarmDashboardCache.of(warmDir).flush { disk.await(20, TimeUnit.SECONDS) }
        try {
            val asked = server.answered.count { it == "lovelace/config" }
            val page = open(engine())
            page.load(dashboardUrl)
            awaitMain("the live dashboard") { server.answered.count { it == "lovelace/config" } > asked }
            settle()
            assertNull("it waits for the disk", vitroView(page).dashboard)
            change()
            settle()
            disk.countDown()
            awaitMain("the page leaves it after the reload grace period") {
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500))
                gone()
            }
        } finally {
            disk.countDown()
        }
        assertNull("not kept", kept(path).config)
    }

    /** Home Assistant says the dashboard at [path] was edited, and the client reads it again. */
    private fun edited(path: String?) {
        val asked = server.answered.count { it == "lovelace/config" }
        server.pushEvent(server.eventSubscriptionId("lovelace_updated")!!, JSONObject().put("event_type", "lovelace_updated")
            .put("data", JSONObject().put("url_path", path ?: JSONObject.NULL)))
        awaitMain("read again") { server.answered.count { it == "lovelace/config" } > asked }
        settle()
    }

    private val strategy get() = JSONObject("""{"strategy": {"type": "areas"}}""")

    /** Someone saves the dashboard on screen as [config]: Home Assistant says so, and the client reads it again. */
    private fun save(config: JSONObject) {
        server.dashboardConfig = config
        edited("wall-test")
    }

    /** Runs [check] with the first live answer (a dashboard Vitro leaves to Home Assistant) held for the disk; it lets the disk go. */
    private fun heldStrategy(fallback: Engine, check: (Page, CountDownLatch) -> Unit) {
        firstStart()
        val drawable = server.dashboardConfig
        server.dashboardConfig = strategy
        val disk = CountDownLatch(1)
        WarmDashboardCache.of(warmDir).flush { disk.await(20, TimeUnit.SECONDS) }
        try {
            val asked = server.answered.count { it == "lovelace/config" }
            val page = open(engine(fallback = fallback))
            page.load(dashboardUrl)
            awaitMain("the live dashboard") { server.answered.count { it == "lovelace/config" } > asked }
            settle()
            save(drawable)
            check(page, disk)
        } finally {
            disk.countDown()
        }
    }

    /** Both answers wait for the disk. The first opens Home Assistant's page, and the user is on another Home Assistant by the second. */
    @Test
    fun aHeldAnswerIsNotForTheClientThatReplacedItsOwn() {
        val web = RecordingEngine()
        var page: Page? = null
        var left = false
        val leaves = object : Engine by web {
            override fun open(activity: Activity, host: PageHost, background: Int): Page {
                if (!left) {
                    left = true
                    dashboardUrl = "http://192.0.2.11:8123/wall-test/living"
                    server.holdTypes += "lovelace/config"
                    page!!.load(dashboardUrl)
                }
                return web.open(activity, host, background)
            }
        }
        heldStrategy(leaves) { p, disk ->
            page = p
            assertFalse(left)
            disk.countDown()
            awaitMain("on the other Home Assistant") { left }
            settle()
            assertNull("nothing of the old one is drawn there", vitroView(p).dashboard)
        }
    }

    /** The edit waits its turn: heard before the answer that opens Home Assistant's page, nobody would look at it again. */
    @Test
    fun anEditMadeWhileTheDashboardWaitsForTheDiskStillBringsItBack() {
        val web = RecordingEngine()
        heldStrategy(web) { page, disk ->
            disk.countDown()
            awaitMain("Home Assistant's page") { web.opens.any { it.background == Color.BLACK } }
            val asked = CopyOnWriteArrayList<String>()
            val shown = web.opens.last { it.background == Color.BLACK }.host
            val document = object : PagePort {
                override val url = dashboardUrl
                override val topLevel = true
                override fun post(message: JSONObject) {
                    asked += message.optString("type")
                }
            }
            shown.onPageStart(dashboardUrl)
            shown.onConnect(document)
            shown.onPortMessage(document, JSONObject().put("type", "ready"))
            awaitCondition("the page is asked whether it can go", tick = { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50)) }) {
                "whenIdle" in asked
            }
            assertNull(vitroView(page).dashboard)
        }
    }

    /** A start after an update whose live dashboard is in while the disk's thread is busy, the live themes held. */
    private fun beforeTheDisk(check: (List<VitroMetrics>, VitroView, CountDownLatch) -> Unit) {
        keptBy("2026.12.4")
        release("2027.1.0")
        server.holdTypes += "frontend/get_themes"
        val disk = CountDownLatch(1)
        WarmDashboardCache.of(warmDir).flush { disk.await(20, TimeUnit.SECONDS) }
        try {
            val asked = server.answered.count { it == "lovelace/config" }
            val builds = CopyOnWriteArrayList<VitroMetrics>()
            val page = open(engine(), builds)
            page.load(dashboardUrl)
            awaitMain("the live dashboard") { server.answered.count { it == "lovelace/config" } > asked }
            settle()
            check(builds, vitroView(page), disk)
        } finally {
            disk.countDown()
        }
    }

    /** Signed out while the disk is busy: the old account's dashboard isn't kept for another client to come. */
    @Test
    fun whatWaitsForTheDiskIsLetGoWhenItsClientIsGone() {
        val view = vitroView(open(engine(warm = false)))
        var mine = true
        val disk = ArrayList<Runnable>()
        val warm = WarmStart(
            cache = WarmDashboardCache(warmDir, io = { disk += it }), origin = base, firstPath = "wall-test", view = view,
            current = { mine }, client = { null }, post = { block -> view.mainHandler.post { if (mine) block() } },
            viewPath = { null }, follow = { _, _ -> }, show = { _, _ -> },
        )
        var ran = 0
        warm.token(TOKEN)
        warm.afterLook { if (mine) ran++ }
        assertEquals(1, warm.held)
        mine = false
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(350))
        assertEquals("nothing is held", 0, warm.held)
        disk.forEach(Runnable::run)
        idle()
        assertEquals("and nothing ran", 0, ran)
    }

    /** The disk answers a client that's gone: that says nothing about what the page's client still has to ask. */
    @Test
    fun aClientThatsGoneLeavesTheWelcomesQuestionToTheNextOne() {
        val view = vitroView(open(engine(warm = false)))
        val disk = ArrayList<Runnable>()
        val cache = WarmDashboardCache(warmDir, io = { disk += it })
        cache.putHomeWelcome(WarmDashboardCache.Key.of(base, dev.glassworks.engine.vitro.ui.VitroCardContext.tokenSignIn(TOKEN))!!,
            JSONObject().put("home", JSONObject().put("welcome_banner_dismissed", false)).put("core", JSONObject().put("onboarded_version", "2025.12.1")))
        val gone = WarmStart(
            cache = cache, origin = base, firstPath = "home", view = view, current = { false }, client = { null }, post = { },
            viewPath = { null }, follow = { _, _ -> }, show = { _, _ -> },
        )
        gone.token(TOKEN)
        while (disk.isNotEmpty()) disk.removeAt(0).run()
        idle()
        assertTrue(view.header.welcome.versionWanted)
    }

    /** The panel signed out, and the page hasn't let go of its client yet: an answer whose wait ends now isn't shown. */
    @Test
    fun aHeldAnswerIsNotShownAfterASignOut() {
        firstStart()
        var signIn = 1L
        val engine = VitroEngine(
            fallback = RecordingEngine(),
            settings = { EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false, dashboard = dashboardUrl) },
            tokenProvider = { _, done -> done(HaToken.Ok(TOKEN, signIn = signIn)) },
            socketFactory = server::connect,
            testDashboard = { null },
            signInNumber = { signIn },
        ).also { it.warmStart = true; engines += it }
        val disk = CountDownLatch(1)
        WarmDashboardCache.of(warmDir).flush { disk.await(20, TimeUnit.SECONDS) }
        try {
            fun held(signOut: Boolean): Boolean {
                val asked = server.answered.count { it == "lovelace/config" }
                val page = open(engine)
                page.load(dashboardUrl)
                awaitMain("the live dashboard") { server.answered.count { it == "lovelace/config" } > asked }
                settle()
                assertNull("it waits for the disk", vitroView(page).dashboard)
                if (signOut) signIn++
                shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(350))
                return vitroView(page).dashboard != null
            }
            assertTrue("signed in, it's shown once the wait is over", held(signOut = false))
            assertFalse("signed out, it isn't", held(signOut = true))
        } finally {
            disk.countDown()
        }
    }

    /** What another sign-in's start, or none, left on disk says nothing about this Home Assistant's release. */
    @Test
    fun theReleaseIsNeverAnotherSignInsNorNeedsAKeptStart() {
        keptBy("2027.1.0", token = OTHER_TOKEN)
        release("2026.12.4")
        assertEquals((false to false) to 1, start(late = true))
        assertEquals("a cold start", (false to false) to 1, start(late = true, warm = false))
    }

    /** A card type Vitro doesn't know goes to Home Assistant's page only where that release can have it: decided for the server's own. */
    @Test
    fun aViewIsSentToHomeAssistantByTheReleaseThatAnswersNotTheKeptOne() {
        for ((kept, now) in listOf("2026.12.4" to "2027.1.0", "2027.1.0" to "2026.12.4")) for (late in listOf(false, true)) {
            server.dashboardConfig = JSONObject("""{"views":[{"title":"Living","path":"living","cards":[{"type":"markdown","content":"Hi"}]},
                {"title":"Heat","path":"heat","cards":[{"type":"energy-tomorrow-graph"}]}]}""")
            release(kept)
            dashboardUrl = "$base/wall-test/living"
            firstStart()
            dashboardUrl = "$base/wall-test/heat"
            release(now)
            if (late) server.holdTypes += "get_config"
            val web = RecordingEngine()
            val page = open(engine(fallback = web))
            page.load(dashboardUrl)
            awaitMain("$now shown") { vitroView(page).dashboard != null }
            settle()
            assertEquals("$kept then $now, late $late", now == "2027.1.0", web.opens.any { it.background == Color.BLACK })
            server.release("get_config")
            settle()
            assertEquals("$kept then $now, late $late, config in", now == "2027.1.0", web.opens.any { it.background == Color.BLACK })
            page.close()
            closeClient(page)
            idle()
        }
    }

    @Test
    fun aChangedDashboardBuildsOnceMoreWhenHomeAssistantAnswers() {
        firstStart()
        server.dashboardConfig = JSONObject(FakeHaServer.DASHBOARD_JSON.replace("\"Living\"", "\"Lounge\""))
        server.holdTypes += "lovelace/config"
        val builds = CopyOnWriteArrayList<VitroMetrics>()
        val page = open(engine(), builds)
        val vv = vitroView(page)
        page.load(dashboardUrl)
        awaitMain("the kept dashboard built") { builds.isNotEmpty() }
        assertEquals("Living", builds.single().viewTitle)

        server.release("lovelace/config")
        awaitMain("the changed dashboard built") { builds.size >= 2 }
        settle()
        assertEquals("one build for HA's changed config, as a dashboard edit builds", 2, builds.size)
        assertEquals("Lounge", builds.last().viewTitle)
        assertEquals(server.dashboardConfig.toString(), vv.dashboard?.sentText)

        // Kept for the next start.
        flushCache()
        var kept: WarmDashboardCache.Bundle? = null
        WarmDashboardCache(warmDir, io = { it.run() }).load(WarmDashboardCache.Key.of(base, SIGN_IN)!!, "wall-test") { kept = it }
        assertEquals("Lounge", kept!!.config!!.views.first().title)
    }

    @Test
    fun theKeptLookIsPaintedBeforeAnyAnswer() {
        firstStart()
        // Nothing of what an early frame needs comes from HA this time, not even who the user is.
        server.holdTypes += listOf("lovelace/config", "frontend/get_themes", "lovelace/resources", "auth/current_user", "get_panels")
        val page = open(engine())
        val vv = vitroView(page)
        page.load(dashboardUrl)
        awaitMain("the kept themes applied") { vv.themeCatalog == liveThemes() }
        val painted = (vv.background as? ColorDrawable)?.color
        assertNotNull("the theme's backdrop is painted", painted)
        assertNotEquals("not the page's neutral color", Color.BLACK, painted)
        assertTrue(vv.resourcesKnown)
        assertNull("no dashboard before HA says who the user is", vv.dashboard)
    }

    @Test
    fun withoutAKeptStartThePageWaitsForHomeAssistantAsBefore() {
        firstStart(warm = false)
        assertFalse("nothing is kept with the warm start off", warmDir.exists() && warmDir.listFiles().orEmpty().isNotEmpty())
        server.holdTypes += listOf("lovelace/config", "frontend/get_themes", "lovelace/resources")
        val page = open(engine(warm = false))
        val vv = vitroView(page)
        page.load(dashboardUrl)
        settle()
        assertEquals("the page's neutral color until HA answers", Color.BLACK, (vv.background as? ColorDrawable)?.color)
        assertNull(vv.dashboard)
    }

    @Test
    fun anAdminOnlyDashboardIsNeverDrawnFromDiskForANonAdmin() {
        dashboardUrl = "$base/admin-only/living"
        firstStart()
        var kept: WarmDashboardCache.Bundle? = null
        WarmDashboardCache(warmDir, io = { it.run() }).load(WarmDashboardCache.Key.of(base, SIGN_IN)!!, "admin-only") { kept = it }
        assertNotNull("an administrator's start kept it", kept!!.config)

        // The same sign-in is no longer an administrator. HA takes its time to say so, and longer to send the config:
        // between the two, only the access check stands between the kept config and the screen.
        server.currentUser = JSONObject("""{"id": "wall-user", "name": "Wall Panel", "is_owner": false, "is_admin": false}""")
        server.holdTypes += listOf("auth/current_user", "lovelace/config")
        val builds = CopyOnWriteArrayList<VitroMetrics>()
        val engine = engine()
        val page = open(engine, builds)
        val vv = vitroView(page)
        var painted = false
        fun watch(ms: Long = 300) {
            val until = System.nanoTime() + ms * 1_000_000
            while (System.nanoTime() < until) {
                idle()
                if (vv.dashboard != null) painted = true
                Thread.sleep(10)
            }
        }
        val answeredBefore = server.answered.size
        page.load(dashboardUrl)
        awaitMain("the kept look applied") {
            if (vv.dashboard != null) painted = true
            vv.themeCatalog == liveThemes()
        }
        watch()
        assertFalse("the kept dashboard waits for HA to say who the user is", painted)

        server.release("auth/current_user")
        awaitMain("HA said who the user is and which panels they have") {
            if (vv.dashboard != null) painted = true
            server.answered.drop(answeredBefore).let { "auth/current_user" in it && "get_panels" in it }
        }
        watch(500)
        assertTrue("HA's config is still on its way", "lovelace/config" !in server.answered.drop(answeredBefore))
        assertFalse("access is known and this user may not open it: the kept config stays off screen", painted)

        server.release("lovelace/config")
        val fallback = engine.fallback as RecordingEngine
        awaitMain("HA's frontend takes the refused dashboard") {
            if (vv.dashboard != null) painted = true
            fallback.pages.any { p -> p.loads.isNotEmpty() }
        }
        watch()
        assertFalse("never drawn, before or after the check", painted || vv.dashboard != null)
        assertTrue(builds.isEmpty())

        // Not this user's to see: no start draws it from disk again.
        flushCache()
        kept = null
        WarmDashboardCache(warmDir, io = { it.run() }).load(WarmDashboardCache.Key.of(base, SIGN_IN)!!, "admin-only") { kept = it }
        assertNull(kept!!.config)
    }

    /** Watches [vv] for [ms]: true if a dashboard was on it at any point. */
    private fun paintedWithin(vv: VitroView, ms: Long): Boolean {
        var painted = false
        val until = System.nanoTime() + ms * 1_000_000
        while (System.nanoTime() < until) {
            idle()
            if (vv.dashboard != null) painted = true
            Thread.sleep(10)
        }
        return painted
    }

    @Test
    fun aDashboardDeletedSinceIsNotDrawnFromDiskEvenForAnAdmin() {
        firstStart()
        // An administrator deleted the dashboard since: HA lists it no more, and has no config for it.
        server.dashboards = org.json.JSONArray("""[{"url_path": "admin-only", "require_admin": true}]""")
        server.configError = "config_not_found"
        server.holdTypes += "lovelace/config"
        val builds = CopyOnWriteArrayList<VitroMetrics>()
        val engine = engine()
        val page = open(engine, builds)
        val vv = vitroView(page)
        var painted = false
        val answeredBefore = server.answered.size
        page.load(dashboardUrl)
        awaitMain("HA said who the user is and which panels they have") {
            if (vv.dashboard != null) painted = true
            server.answered.drop(answeredBefore).let { "auth/current_user" in it && "get_panels" in it }
        }
        painted = painted || paintedWithin(vv, 500)
        assertFalse("an administrator may open any path, but this one is no panel now: not drawn from disk", painted)

        server.release("lovelace/config")
        val fallback = engine.fallback as RecordingEngine
        awaitMain("HA's frontend takes the dashboard with no config") {
            if (vv.dashboard != null) painted = true
            fallback.pages.any { p -> p.loads.isNotEmpty() }
        }
        assertFalse(painted || paintedWithin(vv, 200))
        assertTrue(builds.isEmpty())
        flushCache()
        var kept: WarmDashboardCache.Bundle? = null
        WarmDashboardCache(warmDir, io = { it.run() }).load(WarmDashboardCache.Key.of(base, SIGN_IN)!!, "wall-test") { kept = it }
        assertNull("HA has no config for it: it's gone from disk too", kept!!.config)
    }

    @Test
    fun afterASignOutNoQueuedAnswerPutsTheFilesBack() {
        var token: String? = TOKEN
        val engine = engine(tokenNow = { token }).apply { keepAliveMs = 100 }
        val page = open(engine)
        page.load(dashboardUrl)
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        flushCache()
        val server1 = warmDir.listFiles().orEmpty().single { it.name.startsWith("s-") }

        fun themesChange(primary: String) {
            server.themes = JSONObject(server.themes.toString()).apply {
                getJSONObject("themes").getJSONObject("glass_night").put("primary-color", primary)
            }
            val asked = server.answered.count { it == "frontend/get_themes" }
            server.pushEvent(server.eventSubscriptionId("themes_updated")!!, JSONObject().put("event_type", "themes_updated"))
            awaitMain("the themes asked for again") { server.answered.count { it == "frontend/get_themes" } > asked }
            settle(200)
            flushCache()
        }
        // While signed in, a theme change is written through.
        themesChange("#00ff00")
        assertTrue("written through while signed in", server1.readText().contains("#00ff00"))

        // Signed out: a theme answer already in flight cannot restore the warm cache, and the client retires.
        server.holdTypes += "frontend/get_themes"
        server.themes = JSONObject(server.themes.toString()).apply {
            getJSONObject("themes").getJSONObject("glass_night").put("primary-color", "#0000ff")
        }
        server.pushEvent(server.eventSubscriptionId("themes_updated")!!, JSONObject().put("event_type", "themes_updated"))
        awaitMain("theme request in flight") { server.commands("frontend/get_themes").size == 3 }
        token = null
        assertTrue(HaPageData.forgetWarmStart(activity.applicationContext.cacheDir))
        server.release("frontend/get_themes")
        awaitMain("signed-out client retired") { vitroView(page).dashboard == null }
        settle(200)
        flushCache()
        assertFalse("nothing of the old sign-in comes back", warmDir.exists() && warmDir.walkTopDown().any { it.isFile })
    }

    @Test
    fun replacementTokenOnOldClientCannotWriteOldAnswersUnderNewUsersWarmKey() {
        var signInGen = 1L
        var token: String = TOKEN
        val engine = VitroEngine(
            fallback = RecordingEngine(),
            settings = { EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false, dashboard = dashboardUrl) },
            tokenProvider = { _, done -> done(HaToken.Ok(token, signIn = signInGen)) },
            socketFactory = server::connect,
            testDashboard = { null },
            signInNumber = { signInGen },
        ).also {
            it.warmStart = true
            engines += it
        }
        val page = open(engine)
        page.load(dashboardUrl)
        awaitMain("ready") { host.messages("ready").isNotEmpty() }
        flushCache()

        // Hold an in-flight theme refresh for user A with a distinct marker color.
        server.holdTypes += "frontend/get_themes"
        server.themes = JSONObject(server.themes.toString()).apply {
            getJSONObject("themes").getJSONObject("glass_night").put("primary-color", "#aa1122")
        }
        server.pushEvent(server.eventSubscriptionId("themes_updated")!!, JSONObject().put("event_type", "themes_updated"))
        awaitMain("theme request in flight for user A") { server.commands("frontend/get_themes").size >= 2 }

        // User B replaces user A while main-thread signInChanged() has NOT run yet; a token check on A's client sees B's token.
        val tokenB = jwt("user-b")
        val keyB = WarmDashboardCache.Key.of(base, dev.glassworks.engine.vitro.ui.VitroCardContext.tokenSignIn(tokenB))!!
        signInGen = 2L
        token = tokenB
        val clientA = page.javaClass.getDeclaredField("client").apply { isAccessible = true }.get(page) as HaDashboardClient
        val got = CountDownLatch(1)
        clientA.refreshToken(force = false) { got.countDown() }
        assertTrue(got.await(5, TimeUnit.SECONDS))

        // Release user A's held theme answer BEFORE idling the main looper (signInChanged() still queued).
        server.release("frontend/get_themes")
        val waitUntil = System.nanoTime() + 250 * 1_000_000L
        while (server.answered.count { it == "frontend/get_themes" } < 2 && System.nanoTime() < waitUntil) Thread.sleep(10)
        flushCache()
        var keptB: WarmDashboardCache.Bundle? = null
        WarmDashboardCache(warmDir, io = { it.run() }).load(keyB, "wall-test") { keptB = it }
        assertNull("user A's theme answer must never be written under user B's warm key", keptB?.themes)
        val bFiles = warmDir.listFiles().orEmpty().filter { it.readText().contains("#aa1122") }
        assertTrue("no warm file may contain A's stale theme under B's key: $bFiles", bFiles.isEmpty())
    }

    @Test
    fun aKeptDashboardMadeAdminOnlyBeforeHomeAssistantsAnswerLeavesTheScreen() {
        // A user who isn't an administrator keeps a dashboard they may open.
        server.currentUser = JSONObject("""{"id": "wall-user", "name": "Wall Panel", "is_owner": false, "is_admin": false}""")
        firstStart()
        server.holdTypes += "lovelace/config"
        val engine = engine()
        val page = open(engine)
        val vv = vitroView(page)
        val configsBefore = server.answered.count { it == "lovelace/config" }
        page.load(dashboardUrl)
        awaitMain("the kept dashboard on screen, HA's own answer still on its way") { vv.dashboard != null }

        // An administrator makes it admin only meanwhile: HA's panels change, and its config still hasn't come.
        server.panelRequireAdmin["wall-test"] = true
        server.pushPanelsUpdated()
        val fallback = engine.fallback as RecordingEngine
        awaitMain("HA's frontend takes the dashboard this user may no longer open", 5_000) {
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500))
            fallback.pages.any { p -> p.loads.isNotEmpty() }
        }
        assertEquals("HA's config never came: the panels' change alone took it off", configsBefore, server.answered.count { it == "lovelace/config" })
        flushCache()
        var kept: WarmDashboardCache.Bundle? = null
        WarmDashboardCache(warmDir, io = { it.run() }).load(WarmDashboardCache.Key.of(base, SIGN_IN)!!, "wall-test") { kept = it }
        assertNull("nor does a later start draw it from disk", kept!!.config)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun theStockProfileThemeRemovesTheServerGradientOnASectionsView() {
        server.themes = JSONObject("""{"default_theme":"Ocean","themes":{"Ocean":{
            "lovelace-background":"linear-gradient(120deg, #037eb6, #073969)",
            "primary-text-color":"#ffffff","secondary-text-color":"#ccedfa",
            "card-background-color":"rgba(8, 46, 74, 0.42)","primary-color":"#efcf84"
        }}}""")
        server.dashboardConfig = JSONObject("""{"views":[{"title":"Living","path":"living","type":"sections","sections":[
            {"type":"grid","cards":[{"type":"heading","heading":"Living room"},
             {"type":"tile","entity":"light.lounge_lamp","grid_options":{"columns":12}},
             {"type":"tile","entity":"sensor.kitchen_temp","grid_options":{"columns":12}}]}
        ]}]}""")
        val page = open(engine())
        val vv = vitroView(page)
        page.load(dashboardUrl)
        fun hasGradientBackdrop(): Boolean =
            vv.backdrop.visibility == View.VISIBLE ||
                (vv.viewCache[0] as? android.widget.ScrollView)?.getChildAt(0)?.background is dev.glassworks.engine.vitro.ui.CssBackgroundDrawable
        awaitMain("server theme before a selection") { vv.dashboard != null && hasGradientBackdrop() &&
            vv.headerTheme().name == "Ocean" }
        fun capture(name: String) {
            val dir = System.getProperty("vitro.mockupDir") ?: return
            fun exact(n: Int) = View.MeasureSpec.makeMeasureSpec(n, View.MeasureSpec.EXACTLY)
            vv.measure(exact(498), exact(244))
            vv.layout(0, 0, 498, 244)
            val image = Bitmap.createBitmap(498, 244, Bitmap.Config.ARGB_8888)
            vv.draw(Canvas(image))
            File(dir, "profile-$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        capture("before")
        val sub = server.commands("frontend/subscribe_user_data").single { it.optString("key") == "theme" }
        server.pushEvent(sub.getInt("id"), JSONObject("""{"value":{"theme":"default","dark":false}}"""))
        awaitMain("the stock profile theme replaces the server gradient") {
            vv.headerTheme().name == "default" && !hasGradientBackdrop()
        }
        capture("after")
    }

    @Test
    fun profileColorsReachTheDashboardAndAColorOnlyChangeRepaintsIt() {
        server.themes.put("default_theme", "glass_night")
        server.themeUserData = JSONObject("""{"theme":"default","dark":true,"primaryColor":"#123456","accentColor":"#ffee55"}""")
        val page = open(engine())
        val vv = vitroView(page)
        page.load(dashboardUrl)
        awaitMain("dashboard and themes") { vv.dashboard != null && vv.themeCatalog.defaultTheme == "glass_night" &&
            server.answered.contains("frontend/get_user_data") }
        awaitMain("profile beats both server defaults") { vv.headerTheme().name == "default" && vv.darkMode }
        // Computed on HA 20261125.1 with this theme user-data payload (apply_themes_on_element.ts).
        val theme = vv.headerTheme()
        assertEquals(Color.parseColor("#123456"), theme.primaryColor)
        assertEquals(Color.parseColor("#ffee55"), theme.accentColor)
        val expected = mapOf(
            "light-primary-color" to "#425d83", "dark-primary-color" to "#000d2d", "darker-primary-color" to "#000004",
            "text-primary-color" to "#fff", "text-light-primary-color" to "#fff", "text-accent-color" to "#212121",
            "state-icon-color" to "#000d2d", "app-header-background-color" to "#121417",
            "ha-color-primary-50" to "#123456", "ha-color-text-link" to "#415d7c", "rgb-primary-color" to "18,52,86",
        )
        for ((key, value) in expected) assertEquals(key, value, theme.vars[key])
        val id = server.commands("frontend/subscribe_user_data").single { it.optString("key") == "theme" }.getInt("id")
        server.pushEvent(id, JSONObject("""{"value":{"theme":"default","dark":true,"primaryColor":"#ffaa00"}}"""))
        awaitMain("host received the new colors") { host.messages("haTheme").any { it.optString("primary") == "#ffaa00" } }
        assertNotEquals(theme.accentColor, vv.headerTheme().accentColor)
        server.pushEvent(id, JSONObject("""{"value":{"theme":"glass_night","dark":false,"primaryColor":"#ff0000","accentColor":"#ffee55"}}"""))
        awaitMain("later profile choice") { vv.headerTheme().name == "glass_night" && !vv.darkMode }
        assertEquals(Color.parseColor("#ff5722"), vv.headerTheme().primaryColor)
        assertEquals(theme.accentColor, vv.headerTheme().accentColor)
        vv.resetForServer()
        assertEquals("default", vv.headerTheme().name)
        assertNotEquals(theme.accentColor, vv.headerTheme().accentColor)
    }

    @Test
    fun aNullProfileOnRestartPreservesTheKeptThemeAndBothColors() {
        server.themeUserData = JSONObject("""{"theme":"default","dark":true,"primaryColor":"#123456","accentColor":"#ffee55"}""")
        firstStart()
        server.themeUserData = null
        val before = server.answered.count { it == "frontend/get_user_data" }
        val page = open(engine())
        val vv = vitroView(page)
        page.load(dashboardUrl)
        awaitMain("warm dashboard and live null preference") { vv.dashboard != null &&
            server.answered.count { it == "frontend/get_user_data" } > before }
        val theme = vv.headerTheme()
        assertTrue(theme.dark)
        assertEquals("default", theme.name)
        assertEquals(Color.parseColor("#123456"), theme.primaryColor)
        assertEquals(Color.parseColor("#ffee55"), theme.accentColor)
    }

    @Test
    fun autoAfterAKeptDarkChoiceFollowsAndroid() {
        server.themes.getJSONObject("themes").getJSONObject("night").getJSONObject("modes").put("light", JSONObject())
        server.themeUserData = JSONObject("""{"theme": "night", "dark": true}""")
        firstStart()
        // Since then the user picked auto for the mode (no `dark`), and Android is light here.
        server.themeUserData = JSONObject("""{"theme": "night"}""")
        server.holdTypes += "frontend/get_user_data"
        val page = open(engine())
        val vv = vitroView(page)
        page.load(dashboardUrl)
        awaitMain("the kept choice applied: dark") { vv.darkMode && vv.userThemeName == "night" }

        server.release("frontend/get_user_data")
        awaitMain("auto follows Android's light mode, not the kept dark one", 5_000) { !vv.darkMode }
        assertEquals("night", vv.userThemeName)
    }

    @Test
    fun noProfilePicksTheServerDefaultBeforeRestrictingItsMode() {
        val vv = VitroView(activity, EntityStore(), Color.BLACK)
        vv.darkMode = true
        vv.setThemes(liveThemes())
        assertEquals("glass_night", vv.headerTheme().name)
        assertFalse("a theme with no modes forces light", vv.darkMode)
        vv.setThemes(liveThemes().copy(defaultDarkTheme = "night"))
        assertEquals("the system still prefers dark", "night", vv.headerTheme().name)
        assertTrue(vv.darkMode)
        vv.darkMode = false
        vv.setThemes(liveThemes().copy(defaultTheme = "night"))
        assertEquals("night", vv.headerTheme().name)
        assertTrue("a dark-only default forces dark", vv.darkMode)
    }

    @Test
    fun warningModesTemporarilyOverrideTheThemeWithoutReplacingTheProfile() {
        server.themeUserData = JSONObject("""{"theme":"night","dark":true,"accentColor":"#ffee55"}""")
        val page = open(engine())
        val vv = vitroView(page)
        page.load(dashboardUrl)
        awaitMain("profile selected") { vv.headerTheme().name == "night" && vv.darkMode && vv.dashboard != null }
        fun mode(safe: Boolean, recovery: Boolean, name: String, primary: String, accent: String) {
            server.haConfig.put("safe_mode", safe).put("recovery_mode", recovery)
            server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
            awaitMain("theme for safe=$safe recovery=$recovery") {
                val style = vv.headerTheme()
                style.name == name && style.primaryColor == Color.parseColor(primary) && style.accentColor == Color.parseColor(accent)
            }
            assertTrue("warning mode respects the dark setting", vv.darkMode)
        }
        mode(true, false, "default", "#e48629", "#db4437")
        mode(true, true, "default", "#db4437", "#ffca28")
        mode(false, false, "night", "#123456", "#ffee55")
    }

    @Test
    fun aProfileThemeWithOnlyOneModeUsesItEvenWhenTheCatalogArrivesLast() {
        val vv = VitroView(activity, EntityStore(), Color.BLACK)
        vv.setUserTheme("night", false)
        vv.setThemes(liveThemes())
        assertTrue("night only offers dark", vv.darkMode)
        vv.setUserTheme("glass_night", true)
        assertFalse("no modes means light base variables", vv.darkMode)
    }

    @Test
    fun aChoiceWithoutDarkFollowsAndroidsModeEvenAfterAForcedOne() {
        // No cache involved: the user forces a mode in HA, then goes back to auto.
        val light = VitroView(activity, EntityStore(), Color.BLACK)
        light.setUserTheme("night", true)
        assertTrue(light.darkMode)
        light.setUserTheme("night", null)
        assertFalse("auto on a light Android is light", light.darkMode)

        RuntimeEnvironment.setQualifiers("+night")
        val night = VitroView(Robolectric.buildActivity(Activity::class.java).setup().get(), EntityStore(), Color.BLACK)
        night.setUserTheme("night", false)
        assertFalse(night.darkMode)
        night.setUserTheme("night", null)
        assertTrue("auto on a dark Android is dark", night.darkMode)
    }

    @Test
    fun anotherSignInDoesNotStartFromThisOnesDashboard() {
        firstStart()
        server.holdTypes += listOf("lovelace/config", "frontend/get_themes")
        val page = open(engine(token = OTHER_TOKEN))
        val vv = vitroView(page)
        page.load(dashboardUrl)
        settle()
        assertNull("another account's start has nothing kept", vv.dashboard)
        assertEquals("nor its themes: only the release this one's server says", ThemeCatalog(haVersion = server.haVersion), vv.themeCatalog)
    }

    @Test
    fun nothingOnDiskIsAStateATokenOrTheUser() {
        // States, display registries and the user all came in on this start.
        server.entityRegistryDisplay = JSONObject("""{"entities": [{"ei": "light.lounge_lamp", "en": "Registry Lamp Name"}]}""")
        server.deviceRegistry = org.json.JSONArray("""[{"id": "dev-1", "name": "Device Name From Registry"}]""")
        firstStart()
        val text = warmDir.walkTopDown().filter { it.isFile }.joinToString("\n") { it.readText() }
        assertTrue("something was kept", text.contains("Test Home"))
        val never = listOf(
            TOKEN, SIGN_IN, // the token and its sign-in
            "Lounge Lamp", "Kitchen Temperature", "1700000000", "\"lc\"", "rgb_color", // entity states and attributes
            "wall-user", "Wall Panel", "is_admin", "is_owner", // the user
            "require_admin", "component_name", // the panels
            "Registry Lamp Name", "Device Name From Registry", "area_id", // registries
            "192.0.2.10", "time_zone", "unit_system", // the origin, HA's config
        )
        never.forEach { assertFalse("\"$it\" is on disk", text.contains(it)) }
    }

    companion object {
        const val SIGN_IN = "warm-signin-1"

        /** A token as Home Assistant issues them: a JWT whose issuer is the sign-in (its refresh token's id). */
        fun jwt(iss: String): String {
            val enc = java.util.Base64.getUrlEncoder().withoutPadding()
            fun part(json: String) = enc.encodeToString(json.toByteArray(Charsets.UTF_8))
            return part("""{"alg":"HS256","typ":"JWT"}""") + "." + part("""{"iss":"$iss","iat":1700000000,"exp":1700001800}""") + "." + part("signature")
        }

        val TOKEN = jwt(SIGN_IN)
        val OTHER_TOKEN = jwt("warm-signin-2")
    }
}
