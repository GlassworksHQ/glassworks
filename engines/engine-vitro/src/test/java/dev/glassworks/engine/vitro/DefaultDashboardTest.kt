/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.PagePort
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.data.WarmDashboardCache
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.web.HaPageData
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A panel set to Default opens the dashboard Home Assistant's own page opens there: the user's default, else the system's,
 * else Home ([RootPanel], #5594). [FakeHaServer] has Overview, Home, Energy, Map and two dashboards.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DefaultDashboardTest {
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()
    @get:Rule val lockOrder = LockOrderChecks()

    private val base = FakeHaServer.BASE
    private val server = FakeHaServer().apply {
        acceptedTokens = setOf(WarmStartTest.TOKEN, WarmStartTest.OTHER_TOKEN) // one that names its sign-in, which answers are kept under
        haConfig.put("state", "RUNNING")
        otherPanels = mapOf("home" to "home", "energy" to "energy", "map" to "map")
        dashboards = org.json.JSONArray("""[{"url_path": "wall-test", "title": "Wall"}, {"url_path": "other-dash", "title": "Other"},
            {"url_path": "admin-only", "title": "Admin", "require_admin": true}]""")
        dashboardConfigs = mapOf(
            "wall-test" to JSONObject("""{"title": "Wall", "views": [{"path": "living", "cards": [{"type": "markdown", "content": "wall"}]},
                {"path": "kitchen", "cards": [{"type": "markdown", "content": "kitchen"}]}]}"""),
            "other-dash" to JSONObject("""{"title": "Other", "views": [{"path": "first", "cards": [{"type": "markdown", "content": "other"}]}]}"""),
            "lovelace" to JSONObject("""{"title": "Overview", "views": [{"path": "old", "cards": [{"type": "markdown", "content": "overview"}]}]}"""),
        )
        systemData["home"] = JSONObject().put("welcome_banner_dismissed", true)
    }
    private val host = RecordingHost()
    private var start = "$base/"
    private var signIn = 1L
    private var token: HaToken = HaToken.Ok(WarmStartTest.TOKEN, signIn = 1L)
    private lateinit var activity: Activity
    private val engines = ArrayList<VitroEngine>()
    private val opened = ArrayList<Page>()

    @Before fun setUp() {
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    }

    @After fun tearDown() {
        opened.forEach(::stop)
        engines.forEach { runCatching { it.islandServer.stop() } }
        server.shutdown()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun after(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun awaitMain(message: String, cond: () -> Boolean) = awaitCondition(message, tick = { idle() }, cond = cond)

    /** Lets the reader thread and the main thread work through what's in flight. */
    private fun settle(ms: Long = 300) {
        val until = System.nanoTime() + ms * 1_000_000
        while (System.nanoTime() < until) { idle(); Thread.sleep(10) }
        idle()
    }

    private fun stop(page: Page) {
        page.close()
        runCatching { page.javaClass.getDeclaredField("client").apply { isAccessible = true }.let { (it.get(page) as? HaDashboardClient)?.close() } }
        idle()
    }

    /** The app starts: a page of a new engine, nothing loaded yet. */
    private fun newPage(fb: RecordingEngine = RecordingEngine()): Page {
        val engine = VitroEngine(
            fallback = fb, settings = { EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false, dashboard = start) },
            enabled = { true }, testDashboard = { null }, tokenProvider = { _, done -> done(token) }, socketFactory = server::connect,
            signedInBase = { base }, signInNumber = { signIn },
        ).also { engines += it }
        return engine.open(activity, host, Color.BLACK).also { opened += it; activity.setContentView(it.view); idle() }
    }

    private fun Page.at(location: String) = awaitMain(location) { host.locations.lastOrNull() == "$base/$location" && vitroView(this).currentViewBuilt }

    private fun vitroView(page: Page): VitroView = (page.view as ViewGroup).getChildAt(0) as VitroView

    /** A start whose answers are kept, as the last one before a restart. */
    private fun startedBefore(location: String) {
        val page = newPage()
        page.load(start)
        page.at(location)
        settle(100)
        flush()
        stop(page)
        host.locations.clear()
        server.received.clear()
    }

    /** What the app keeps for the next start is on disk: written on a thread of its own, it can take longer than any set time. */
    private fun flush() {
        val done = CountDownLatch(1)
        WarmDashboardCache.of(warmDir).flush { done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
    }

    private val warmDir get() = File(activity.applicationContext.cacheDir, HaPageData.WARM_CACHE)

    /** The dashboards asked for, in order, once each time in a row. */
    private fun asked(): List<String> = server.commands("lovelace/config").map { it.optString("url_path").ifEmpty { "lovelace" } }
        .fold(emptyList()) { list, path -> if (list.lastOrNull() == path) list else list + path }

    private fun neverOverview() {
        assertFalse("Overview was asked for: ${asked()}", "lovelace" in asked())
        assertFalse("Overview was on screen: ${host.locations}", host.locations.any { it.orEmpty().startsWith("$base/lovelace") })
    }

    @Test fun theFirstStartOpensTheUsersDefaultAndNeverOverview() {
        server.userData["core"] = JSONObject().put("default_panel", "wall-test")
        server.systemData["core"] = JSONObject().put("default_panel", "other-dash")
        val page = newPage()
        page.load(start)
        page.at("wall-test/living")
        settle()
        assertEquals(listOf("wall-test"), asked())
        neverOverview()
        assertFalse("nothing behind it", page.canGoBack)
    }

    @Test fun theSystemsDefaultIsForAUserWithoutOneAndTheQueryStays() {
        server.systemData["core"] = JSONObject().put("default_panel", "other-dash")
        val page = newPage()
        page.load("$base/?external_auth=1")
        page.at("other-dash/first")
        assertTrue(host.pageStarts.toString(), "$base/other-dash?external_auth=1" in host.pageStarts)
        neverOverview()
    }

    @Test fun aDefaultNobodyPickedIsHome() {
        for (value in listOf(JSONObject(), JSONObject().put("default_panel", JSONObject.NULL), JSONObject().put("showAdvanced", true))) {
            server.userData["core"] = value // the subscription is fine, there's just no default in it
            val page = newPage()
            page.load(start)
            page.at("home/overview")
            neverOverview()
            stop(page)
            HaPageData.forgetWarmStart(activity.applicationContext.cacheDir)
            host.locations.clear()
        }
    }

    @Test fun aPageThatWaitsForTheAnswerSurvivesALostConnection() {
        server.userData["core"] = JSONObject().put("default_panel", "wall-test")
        server.holdTypes += "frontend/subscribe_user_data"
        val page = newPage()
        page.load(start)
        awaitMain("asked") { server.commands("frontend/subscribe_system_data").isNotEmpty() }
        settle(150)
        assertEquals("nothing is opened before the answer", emptyList<String>(), asked())
        val before = server.commands("frontend/subscribe_system_data").size
        server.dropConnection()
        awaitCondition("connected again", 20_000, tick = { after(100) }) { server.commands("frontend/subscribe_system_data").size > before }
        settle(150)
        assertEquals(emptyList<String>(), asked())
        server.release("frontend/subscribe_user_data")
        page.at("wall-test/living")
        assertEquals(listOf("wall-test"), asked())
        neverOverview()
    }

    @Test fun aPageThatWaitsForTheAnswerSurvivesASignIn() {
        server.userData["core"] = JSONObject().put("default_panel", "wall-test")
        val good = server.acceptedTokens
        server.acceptedTokens = emptySet()
        val page = newPage()
        page.load(start)
        awaitMain("sent to the sign-in") { after(50); host.locations.lastOrNull().orEmpty().startsWith("$base/auth/authorize") }
        assertEquals(emptyList<String>(), asked())
        server.acceptedTokens = good
        page.load(start) // signed in: the app opens its page again
        page.at("wall-test/living")
        neverOverview()
    }

    /** Another user signs in: the page goes to their default, not to the last user's dashboard. */
    @Test fun anotherSignInOpensTheRootAgain() {
        val page = standing()
        server.userData["core"] = JSONObject().put("default_panel", "other-dash")
        HaPageData.forgetWarmStart(activity.applicationContext.cacheDir) // as HaAuth does when a sign-in replaces another
        signIn = 2L
        token = HaToken.Ok(WarmStartTest.OTHER_TOKEN, signIn = 2L)
        host.pageStarts.clear()
        page.javaClass.getDeclaredMethod("signInChanged").apply { isAccessible = true }.invoke(page)
        page.at("other-dash/first")
        assertEquals("$base/", host.pageStarts.first())
        assertFalse(host.pageStarts.toString(), host.pageStarts.any { "wall-test" in it })
        neverOverview()
    }

    @Test fun aRestartOpensItBeforeHomeAssistantSaysItAgain() {
        server.userData["core"] = JSONObject().put("default_panel", "wall-test")
        startedBefore("wall-test/living")
        server.holdTypes += "frontend/subscribe_user_data"
        val page = newPage()
        page.load(start)
        assertEquals("known before anything is asked", "$base/wall-test", host.pageStarts.last())
        page.at("wall-test/living")
        assertEquals(listOf("wall-test"), asked())
        neverOverview()
    }

    @Test fun aRestartFollowsADefaultThatChangedMeanwhile() {
        server.userData["core"] = JSONObject().put("default_panel", "wall-test")
        startedBefore("wall-test/living")
        server.userData["core"] = JSONObject().put("default_panel", "other-dash")
        val page = newPage()
        page.load(start)
        page.awaitOther()
        neverOverview()
        assertFalse("the old one is no step back", page.canGoBack)
        stop(page)
        host.pageStarts.clear()
        flush()
        newPage().load(start)
        assertEquals("the new one is kept", "$base/other-dash", host.pageStarts.first())
    }

    /** Drawn already when the answer came, it waits a moment first. */
    private fun Page.awaitOther() = awaitMain("the other dashboard") {
        after(100)
        host.locations.lastOrNull() == "$base/other-dash/first" && vitroView(this).currentViewBuilt
    }

    private fun Page.touch(action: Int) {
        val now = SystemClock.uptimeMillis()
        view.dispatchTouchEvent(MotionEvent.obtain(now, now, action, 5f, 5f, 0))
    }

    private fun Page.tap() { touch(MotionEvent.ACTION_DOWN); touch(MotionEvent.ACTION_UP) }

    /** A panel that has stood on its default for a while, untouched. */
    private fun standing(default: String = "wall-test", location: String = "wall-test/living"): Page {
        server.userData["core"] = JSONObject().put("default_panel", default)
        val page = newPage()
        page.load(start)
        page.at(location)
        settle(150)
        return page
    }

    /** Long enough for anything that would still move the page. */
    private fun assertStays(location: String) {
        settle(150)
        after(5 * RootPanel.ALONE_MS)
        settle(150)
        assertEquals("$base/$location", host.locations.last())
    }

    @Test fun aDefaultChangedWhileThePanelStandsIdleIsFollowedAtOnce() {
        val page = standing()
        page.tap()
        after(RootPanel.ALONE_MS)
        server.pushDefaultPanel("user", "other-dash")
        page.at("other-dash/first")
        assertFalse(page.canGoBack)
        neverOverview()
    }

    /** Between two gestures too. It's for the next time then, not for the moment they stop. */
    @Test fun aPageSomebodyUsesStaysAndOpensTheNewDefaultNextTime() {
        val page = standing()
        page.touch(MotionEvent.ACTION_DOWN)
        server.pushDefaultPanel("user", "other-dash")
        assertStays("wall-test/living")
        page.touch(MotionEvent.ACTION_UP)
        after(RootPanel.ALONE_MS / 2)
        server.pushDefaultPanel("user", "wall-test")
        settle(150)
        server.pushDefaultPanel("user", "other-dash")
        assertStays("wall-test/living")
        page.loadHome(start)
        page.at("other-dash/first")
    }

    /** The one that goes back to the old default's first view after the change isn't thrown out of it. */
    @Test fun goingBackToTheOldDefaultAfterTheChangeStaysThere() {
        val page = standing()
        page.load("$base/wall-test/kitchen")
        page.at("wall-test/kitchen")
        server.pushDefaultPanel("user", "other-dash")
        assertStays("wall-test/kitchen")
        page.tap()
        page.goBack()
        page.at("wall-test/living")
        assertStays("wall-test/living")
    }

    private fun without(path: String): org.json.JSONArray =
        org.json.JSONArray().also { left -> for (i in 0 until server.dashboards.length()) server.dashboards.getJSONObject(i).let { if (it.getString("url_path") != path) left.put(it) } }

    private fun removeWall() {
        server.dashboards = without("wall-test")
        server.deletedDashboards = setOf("wall-test")
    }

    private fun wallUpdated() = server.pushEvent(server.eventSubscriptionId("lovelace_updated")!!,
        JSONObject().put("event_type", "lovelace_updated").put("data", JSONObject().put("url_path", "wall-test")))

    private fun wallDisappears() {
        val before = server.commands("get_panels").size
        removeWall()
        server.pushPanelsUpdated()
        awaitMain("panel list without Wall") { server.commands("get_panels").size > before }
        settle()
    }

    private fun Page.navigate(path: String) {
        val view = vitroView(this)
        val context = view.cardContext(ThemeResolver.resolve(view.themeCatalog, true), view.currentViewIndex)!!
        context.performAction(ActionConfig("navigate", navigationPath = path), null)
        idle()
    }

    @Test fun aPopUpHoldsTheAdminOnlyDashboardOnlyUntilClosed() {
        start = "$base/wall-test/living"
        server.currentUser!!.put("is_admin", false)
        server.dashboardConfigs.getValue("wall-test").getJSONArray("views").getJSONObject(0).getJSONArray("cards").put(
            JSONObject("""{"type":"custom:bubble-card","card_type":"pop-up","hash":"#lights","name":"Lights",
                "cards":[{"type":"tile","entity":"light.lounge_lamp"}]}"""),
        )
        val page = standing("other-dash")
        server.panelRequireAdmin["wall-test"] = true
        server.pushPanelsUpdated()
        awaitMain("Wall is admin only") { server.commands("get_panels").size >= 2 }
        settle()
        after(6_000)
        page.navigate("#lights")
        val popUps = vitroView(page).popUps
        assertTrue(popUps.showing)
        after(5_000)
        settle()
        assertEquals("$base/wall-test/living#lights", host.locations.last())
        assertTrue(popUps.close())
        after(1_000)
        page.at("other-dash/first")
    }

    @Test fun anAdminChangingViewsDoesNotRestartTheDeletionGracePeriod() {
        start = "$base/wall-test/living"
        val page = standing("other-dash")
        wallDisappears()
        after(7_000)
        page.navigate("/wall-test/kitchen?external_auth=1")
        assertEquals(1, vitroView(page).currentViewIndex)
        after(2_000)
        settle()
        assertEquals("Wall", vitroView(page).dashboard?.title)
        after(2_000)
        page.at("other-dash/first")
    }

    @Test fun theRootThatStillLeadsToWallKeepsItsRemovalCheck() {
        server.userData["core"] = JSONObject().put("default_panel", "wall-test")
        startedBefore("wall-test/living")
        server.holdTypes += "frontend/subscribe_user_data"
        val page = standing()
        wallDisappears()
        after(7_000)
        page.load(start)
        page.at("wall-test/living")
        val reads = server.commands("get_panels").size
        after(4_000)
        awaitMain("the original recheck") { server.commands("get_panels").size > reads }
    }

    private fun reloadIntegration(admin: Boolean) {
        server.currentUser!!.put("is_admin", admin)
        val all = server.dashboards
        val page = standing()
        val starts = host.pageStarts.size
        wallDisappears()
        after(8_000)
        assertEquals("$base/wall-test/living", host.locations.last())
        assertEquals(View.VISIBLE, vitroView(page).visibility)
        server.dashboards = all
        server.deletedDashboards = emptySet()
        server.pushPanelsUpdated()
        settle()
        val reads = server.commands("get_panels").size
        assertStays("wall-test/living")
        assertEquals("no pending check", reads, server.commands("get_panels").size)
        assertEquals("no loading screen", starts, host.pageStarts.size)
    }

    @Test fun anAdminStaysThroughAnIntegrationReload() = reloadIntegration(admin = true)
    @Test fun aMemberStaysThroughAnIntegrationReload() = reloadIntegration(admin = false)

    @Test fun leavingThePageCancelsTheRemovalCheck() {
        val page = standing()
        wallDisappears()
        assertEquals("$base/wall-test/living", host.locations.last())
        page.load("/other-dash")
        page.at("other-dash/first")
        val reads = server.commands("get_panels").size
        assertStays("other-dash/first")
        assertEquals(reads, server.commands("get_panels").size)
    }

    @Test fun aTemporaryConfigErrorAtTheSecondCheckIsNotConfirmation() {
        val page = newPage()
        engines.single().configRetryMs = longArrayOf()
        page.load("$base/wall-test")
        page.at("wall-test/living")
        wallDisappears()
        val reads = server.commands("lovelace/config").size
        server.deletedDashboards = emptySet()
        server.configError = "home_assistant_error"
        after(11_000)
        awaitMain("the confirmation read") { server.commands("lovelace/config").size > reads }
        assertStays("wall-test/living")
        assertEquals(View.VISIBLE, vitroView(page).visibility)
    }

    @Test fun detachingTheViewCancelsTheRemovalCheck() {
        val page = standing()
        wallDisappears()
        val reads = server.commands("get_panels").size
        (page.view.parent as ViewGroup).removeView(page.view)
        assertStays("wall-test/living")
        assertEquals(reads, server.commands("get_panels").size)
    }

    @Test fun aDisconnectCancelsTheOldConnectionsGracePeriod() {
        val all = server.dashboards
        val page = standing()
        wallDisappears()
        after(6_000)
        server.dashboards = all
        server.deletedDashboards = emptySet()
        server.holdPanels = true
        val reads = server.commands("get_panels").size
        server.dropConnection()
        server.awaitReconnect("new connection", tick = { after(100) }) { server.commands("get_panels").size > reads }
        assertStays("wall-test/living")
        assertEquals("only the new connection asked", reads + 1, server.commands("get_panels").size)
        server.releasePanels()
        page.at("wall-test/living")
    }

    @Test fun beforeLeavingAskForBothPanelsAndConfigEvenIfNoEventSaysTheDashboardIsBack() {
        val all = server.dashboards
        val page = standing()
        wallDisappears()
        val reads = server.commands("lovelace/config").size
        val lists = server.commands("get_panels").size
        server.dashboards = all
        server.deletedDashboards = emptySet()
        server.dashboardConfigs.getValue("wall-test").put("title", "Restored")
        after(11_000)
        settle()
        assertTrue(server.commands("get_panels").size > lists)
        assertTrue(server.commands("lovelace/config").size > reads)
        assertEquals("Restored", vitroView(page).dashboard?.title)
        assertEquals("$base/wall-test/living", host.locations.last())
    }

    private fun recoveryStart(admin: Boolean, fb: RecordingEngine, url: String = start): Page {
        server.currentUser!!.put("is_admin", admin)
        server.haConfig.put("recovery_mode", true)
        removeWall()
        val page = newPage(fb)
        page.load(url)
        awaitMain("the missing dashboard") { server.commands("lovelace/config").isNotEmpty() && server.commands("get_panels").isNotEmpty() }
        awaitCondition("the recovery card", 3_000, tick = { idle() }) { fb.fallbackLoads().isNotEmpty() }
        assertEquals(listOf("$base/"), fb.fallbackLoads())
        fb.fallbackHost().onLocationChange("$base/")
        fb.fallbackHost().onLocationChange("$base/home/0")
        idle()
        return page
    }

    @Test fun anAdminStartingInRecoveryModeSeesHomeAssistantsPage() {
        start = "$base/wall-test/kitchen"
        recoveryStart(true, RecordingEngine())
    }

    @Test fun aMemberStartingInRecoveryModeSeesHomeAssistantsPage() {
        start = "$base/wall-test/kitchen"
        recoveryStart(false, RecordingEngine())
    }

    @Test fun aRefusedListInRecoveryModeStillOpensTheRoot() {
        start = "$base/wall-test/kitchen"
        server.failPanels = true
        recoveryStart(false, RecordingEngine())
    }

    @Test fun aLateCoreConfigReleasesAColdStartIntoRecoveryMode() {
        start = "$base/wall-test"
        server.haConfig.put("recovery_mode", true)
        server.holdTypes += "get_config"
        removeWall()
        val fb = RecordingEngine()
        newPage(fb).load(start)
        awaitMain("the missing config before the server state") { "lovelace/config" in server.answered && "get_panels" in server.answered }
        settle()
        assertTrue(fb.fallbackLoads().isEmpty())
        server.release("get_config")
        awaitMain("the recovery card") { fb.fallbackLoads().isNotEmpty() }
        assertEquals(listOf("$base/"), fb.fallbackLoads())
    }

    @Test fun aRepairDoesNotTakeSomeoneAwayFromSettings() {
        start = "$base/wall-test"
        val fb = RecordingEngine()
        recoveryStart(true, fb)
        fb.fallbackHost().onLocationChange("$base/config/dashboard")
        server.haConfig.put("recovery_mode", false)
        server.dropConnection()
        server.awaitReconnect("repaired", tick = { after(100) }) { server.commands("get_panels").size > 1 }
        assertStays("config/dashboard")
        assertEquals(1, server.commands("lovelace/config").size)
    }

    @Test fun repairAndRestartReopensTheSavedDashboardWithoutAnIdleReturn() {
        val all = server.dashboards
        start = "$base/wall-test/kitchen"
        val fb = RecordingEngine()
        val page = recoveryStart(false, fb)
        server.haConfig.put("recovery_mode", false).put("state", "STARTING")
        server.dropConnection()
        server.awaitReconnect("repaired HA starting", tick = { after(100) }) { server.commands("get_panels").size > 1 }
        settle()
        assertEquals("$base/home/0", host.locations.last())
        assertEquals("no retry of Wall during startup", 1, server.commands("lovelace/config").count { it.optString("url_path") == "wall-test" })
        // The YAML panel was still missing from the list at reconnect. No panels_updated reaches us.
        server.dashboards = all
        server.deletedDashboards = emptySet()
        server.haConfig.put("state", "RUNNING")
        server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        page.at("wall-test/kitchen")
        assertEquals(listOf("$base/"), fb.fallbackLoads())
        assertFalse(page.canGoBack)
    }

    @Test fun aLinkInRecoveryModeReturnsToThePanelsOwnStartAfterRepair() {
        val all = server.dashboards
        start = "$base/other-dash/first"
        val page = recoveryStart(false, RecordingEngine(), "$base/wall-test/kitchen")
        server.dashboards = all
        server.deletedDashboards = emptySet()
        server.haConfig.put("recovery_mode", false)
        server.dropConnection()
        server.awaitReconnect("saved start", tick = { after(100) }) { host.locations.lastOrNull() == start }
        page.at("other-dash/first")
    }

    @Test fun inRecoveryModeEvenRunningHasNoNamedDashboards() {
        val page = standing()
        server.haConfig.put("recovery_mode", true)
        removeWall()
        server.dropConnection()
        server.awaitReconnect("recovery mode", tick = { after(100) }) { server.commands("get_panels").size > 1 }
        assertStays("wall-test/living")
        assertEquals(View.VISIBLE, vitroView(page).visibility)
        server.haConfig.put("recovery_mode", false)
        server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        awaitMain("Home after recovery") { after(500); host.locations.lastOrNull() == "$base/home/overview" }
    }

    @Test fun aMissingConfigReceivedDuringStartupIsStaleEvenIfAccessIsKnownOnlyAfterStartup() {
        val page = standing()
        server.haConfig.put("state", "STARTING")
        server.deletedDashboards = setOf("wall-test")
        server.holdPanels = true
        server.dropConnection()
        server.awaitReconnect("the held answer", tick = { after(100) }) {
            server.commands("get_panels").size > 1 && server.answered.count { it == "lovelace/config" } > 1
        }
        settle()
        server.deletedDashboards = emptySet()
        server.dashboardConfigs.getValue("wall-test").put("title", "After startup")
        server.haConfig.put("state", "RUNNING")
        server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        awaitMain("running") { server.answered.count { it == "get_config" } >= 3 }
        settle()
        server.releasePanels()
        settle()
        assertEquals("After startup", vitroView(page).dashboard?.title)
        assertEquals("$base/wall-test/living", host.locations.last())
    }

    @Test fun aRefusedPanelListIsNoEvidenceThatTheDashboardIsGone() {
        server.currentUser!!.put("is_admin", false)
        server.failPanels = true
        val fb = RecordingEngine()
        newPage(fb).load("$base/wall-test/kitchen")
        awaitMain("HA decides") { fb.fallbackLoads().isNotEmpty() }
        assertEquals(listOf("$base/wall-test/kitchen"), fb.fallbackLoads())
    }

    private fun Page.afterRemoval(location: String) = awaitMain(location) {
        after(500)
        host.locations.lastOrNull() == "$base/$location" && vitroView(this).currentViewBuilt
    }

    @Test fun deletingTheDefaultItselfOpensHomeEvenWithOnlyAPanelsUpdate() {
        val page = standing()
        val view = vitroView(page)
        view.applyKiosk(JSONObject().put("hideHeader", false).put("hideSidebar", false))
        removeWall()
        server.pushPanelsUpdated()
        page.afterRemoval("home/overview")
        assertEquals("home", kept())
        assertFalse(page.canGoBack)
        view.sidebar.toggle()
        assertTrue("the sidebar is available", view.sidebar.open || view.sidebar.inset > 0)
    }

    @Test fun aDeletedStartPageAndLaterVisitsToItNeverLoadTheMissingAddressInTheBrowser() {
        start = "$base/wall-test/kitchen"
        server.userData["core"] = JSONObject().put("default_panel", "other-dash")
        val fb = RecordingEngine()
        val page = newPage(fb)
        page.load(start)
        page.at("wall-test/kitchen")
        removeWall()
        server.pushPanelsUpdated()
        wallUpdated()
        page.afterRemoval("other-dash/first")
        page.loadHome(start)
        page.at("other-dash/first")
        page.load("/wall-test/living")
        page.at("other-dash/first")
        assertTrue(fb.fallbackLoads().toString(), fb.fallbackLoads().isEmpty())
    }

    @Test fun aColdLinkToADeletedDashboardCanLeadToABrowserDefault() {
        server.userData["core"] = JSONObject().put("default_panel", "map")
        removeWall()
        val fb = RecordingEngine()
        newPage(fb).load("$base/wall-test/living?external_auth=1")
        awaitMain("Map") { fb.fallbackLoads().isNotEmpty() }
        assertEquals(listOf("$base/map?external_auth=1"), fb.fallbackLoads())
    }

    @Test fun backToACachedDashboardChecksItsRemovalForAnAdminToo() {
        val page = standing()
        page.load("/config/dashboard")
        removeWall()
        server.pushPanelsUpdated()
        awaitMain("the new panels") { server.answered.count { it == "get_panels" } >= 2 }
        settle()
        assertEquals("nothing to fetch while away", 1, server.commands("lovelace/config").size)
        page.goBack()
        page.afterRemoval("home/overview")
        assertFalse(page.canGoBack)
    }

    @Test fun deletionWaitsForMoreInfoEvenWhenTheConfigAnswerComesFirst() {
        val page = standing()
        val view = vitroView(page)
        view.openMoreInfo("light.lounge_lamp")
        awaitMain("More Info") { view.openSheet != null }
        removeWall()
        wallUpdated()
        settle()
        server.pushPanelsUpdated()
        assertStays("wall-test/living")
        assertTrue(view.openSheet != null)
        view.closeMoreInfo()
        awaitMain("Home after dismissal") { after(100); host.locations.lastOrNull() == "$base/home/overview" }
    }

    @Test fun losingAdminAccessDropsTheDashboardBeforeItsConfigArrives() {
        loseAdminAccess(configFirst = false)
    }

    @Test fun losingAdminAccessDropsTheDashboardEvenWhenConfigComesFirst() {
        loseAdminAccess(configFirst = true)
    }

    private fun loseAdminAccess(configFirst: Boolean) {
        start = "$base/wall-test"
        server.panelRequireAdmin["wall-test"] = true
        val page = standing("other-dash")
        val view = vitroView(page)
        view.openMoreInfo("light.lounge_lamp")
        awaitMain("More Info") { view.openSheet != null }
        val held = listOf("auth/current_user", "get_panels", "lovelace/config")
        server.holdTypes.addAll(held)
        server.currentUser = JSONObject(server.currentUser.toString()).put("is_admin", false)
        server.dropConnection()
        server.awaitReconnect("access and config requests", tick = { after(100) }) {
            held.all { server.commands(it).size >= 2 }
        }
        if (configFirst) server.release("lovelace/config")
        server.release("get_panels")
        server.release("auth/current_user")
        // No grace period for lost privileges, even with a dialog open.
        awaitMain("the admin's controls are gone") { view.openSheet == null && view.dashboard?.title != "Wall" }
        if (!configFirst) server.release("lovelace/config")
        page.at("other-dash/first")
    }

    @Test fun makingTheOpenDashboardAdminOnlyOpensTheUsersDefault() {
        server.currentUser!!.put("is_admin", false)
        start = "$base/wall-test"
        val page = standing("other-dash")
        server.panelRequireAdmin["wall-test"] = true
        server.pushPanelsUpdated()
        page.afterRemoval("other-dash/first")
    }

    @Test fun deletingADashboardDuringATouchWaitsForTheFingerToLift() {
        val page = standing()
        page.touch(MotionEvent.ACTION_DOWN)
        removeWall()
        server.pushPanelsUpdated()
        settle()
        after(12_000)
        settle()
        assertEquals("$base/wall-test/living", host.locations.last())
        page.touch(MotionEvent.ACTION_UP)
        awaitMain("Home after release") { after(100); host.locations.lastOrNull() == "$base/home/overview" }
    }

    @Test fun aTemporaryReadFailureLeavesTheOpenDashboardAndItsNextEditAlone() {
        val page = newPage()
        engines.single().configRetryMs = longArrayOf()
        page.load("$base/wall-test")
        page.at("wall-test/living")
        server.configError = "home_assistant_error"
        wallUpdated()
        awaitMain("read again") { server.commands("lovelace/config").size > 1 }
        assertStays("wall-test/living")
        assertEquals(View.VISIBLE, vitroView(page).visibility)
        server.configError = null
        server.dashboardConfigs.getValue("wall-test").put("title", "Updated")
        wallUpdated()
        awaitMain("an edit still reaches the dashboard") { vitroView(page).dashboard?.title == "Updated" }
    }

    @Test fun aYamlDashboardRemovedDuringARestartIsLeftOnlyOnceHomeAssistantRuns() {
        server.yamlPanels = setOf("wall-test")
        val page = standing()
        server.haConfig.put("state", "NOT_RUNNING")
        removeWall()
        server.dropConnection()
        awaitCondition("connected again", 20_000, tick = { after(100) }) { server.commands("get_panels").size > 1 }
        assertStays("wall-test/living")
        assertEquals(View.VISIBLE, vitroView(page).visibility)
        server.haConfig.put("state", "RUNNING")
        server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        page.afterRemoval("home/overview")
    }

    @Test fun aDashboardThatReturnsAtStartupIsReadAgainAndNeverLeft() {
        val page = standing()
        val all = server.dashboards
        val before = host.locations.size
        server.haConfig.put("state", "STARTING")
        removeWall()
        server.dropConnection()
        server.awaitReconnect("the incomplete list", tick = { after(100) }) { server.commands("get_panels").size > 1 }
        settle()
        server.dashboards = all
        server.deletedDashboards = emptySet()
        server.dashboardConfigs.getValue("wall-test").put("title", "Restored")
        server.haConfig.put("state", "RUNNING")
        server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        awaitMain("the dashboard as it is now") { vitroView(page).dashboard?.title == "Restored" }
        assertTrue(host.locations.drop(before).all { it == "$base/wall-test/living" })
        assertEquals(View.VISIBLE, vitroView(page).visibility)
    }

    /** An integration whose server is away, or that takes its time to reload: Home Assistant itself runs. */
    @Test fun aDefaultThatIsGoneMovesNoOpenPageAndStaysTheOneThatIsKept() {
        val page = standing()
        val all = server.dashboards
        server.dashboards = without("wall-test")
        server.pushPanelsUpdated()
        assertStays("wall-test/living")
        assertEquals("wall-test", kept())
        server.dashboards = all
        server.pushPanelsUpdated()
        assertStays("wall-test/living")
        assertFalse("Home wasn't opened", host.locations.any { it.orEmpty().startsWith("$base/home") })
    }

    @Test fun aRootOpenedWhileTheDefaultIsGoneIsHomeUntilItIsBack() {
        val page = standing()
        val all = server.dashboards
        server.dashboards = without("wall-test")
        server.pushPanelsUpdated()
        settle(150)
        page.loadHome(start)
        page.at("home/overview")
        assertEquals("home", kept())
        server.dashboards = all
        server.pushPanelsUpdated()
        page.at("wall-test/living")
        assertEquals("wall-test", kept())
        neverOverview()
    }

    private fun kept(): String? {
        flush()
        return WarmDashboardCache.of(warmDir).root(RootPanel.name(base))
    }

    @Test fun aPageSomebodyMovedOnFromGoesThereWithTheReturnToTheDashboard() {
        server.userData["core"] = JSONObject().put("default_panel", "wall-test")
        val page = newPage()
        page.load(start)
        page.at("wall-test/living")
        page.load("$base/wall-test/kitchen")
        page.at("wall-test/kitchen")
        server.pushDefaultPanel("user", "other-dash")
        assertStays("wall-test/kitchen")
        page.loadHome(start) // the Home key, the return when idle
        page.at("other-dash/first")
        assertFalse(page.canGoBack)
        neverOverview()
    }

    @Test fun aDefaultTheUserDoesNotHaveIsHome() {
        for ((path, admin) in listOf("gone-dash" to true, "admin-only" to false)) {
            server.currentUser = JSONObject().put("id", "wall-user-$admin").put("name", "Wall").put("is_admin", admin)
            server.userData["core"] = JSONObject().put("default_panel", path)
            val page = newPage()
            page.load(start)
            page.at("home/overview")
            assertFalse("$path isn't asked for", path in asked())
            neverOverview()
            stop(page)
            HaPageData.forgetWarmStart(activity.applicationContext.cacheDir)
            host.locations.clear()
        }
    }

    @Test fun overviewOpensOnlyWhereItIsTheDefault() {
        server.yamlPanels = setOf("lovelace")
        val yaml = newPage()
        yaml.load(start)
        yaml.at("home/overview") // nobody picked a default: Home Assistant opens Home, YAML Overview or not
        neverOverview()
        stop(yaml)
        HaPageData.forgetWarmStart(activity.applicationContext.cacheDir)
        server.yamlPanels = emptySet()
        server.overviewDashboard = true
        server.systemData["core"] = JSONObject().put("default_panel", "lovelace") // as Home Assistant moved an old Overview
        val moved = newPage()
        moved.load(start)
        moved.at("lovelace/old")
    }

    @Test fun energyIsDrawnAsTheDefaultToo() {
        server.userData["core"] = JSONObject().put("default_panel", "energy")
        val fb = RecordingEngine()
        val page = newPage(fb)
        page.load(start)
        awaitMain("Energy") { host.locations.lastOrNull().orEmpty().startsWith("$base/energy") || fb.pages.any { p -> p.loads.any { it.startsWith("$base/energy") } } }
        neverOverview()
    }

    private fun RecordingEngine.fallbackHost() = opens.single { it.background == Color.BLACK }.host
    private fun RecordingEngine.fallbackLoads() = opens.indexOfFirst { it.background == Color.BLACK }.let { if (it < 0) emptyList() else pages[it].loads.toList() }

    /** Map is Home Assistant's own page. From the next start Vitro has no connection there, so that page opens the root itself. */
    @Test fun aPanelVitroDoesNotDrawIsHomeAssistantsToOpen() {
        server.userData["core"] = JSONObject().put("default_panel", "map")
        val first = RecordingEngine()
        val page = newPage(first)
        page.load(start)
        awaitMain("Map") { first.fallbackLoads().isNotEmpty() }
        assertEquals(listOf("$base/map"), first.fallbackLoads())
        neverOverview()
        flush()
        stop(page)

        val fb = RecordingEngine()
        val again = newPage(fb)
        again.load(start)
        awaitMain("Home Assistant's page") { fb.fallbackLoads().isNotEmpty() }
        assertEquals(listOf("$base/"), fb.fallbackLoads())
        fb.fallbackHost().onLocationChange("$base/")
        after(1_000)
        fb.fallbackHost().onLocationChange("$base/map")
        after(1_000)
        assertEquals("$base/map", host.locations.last())
        assertEquals("opened once", 1, fb.fallbackLoads().size)
        assertEquals(View.GONE, vitroView(again).visibility)
        // From there on it's a page like any other: a dashboard somebody opens in it is Vitro's.
        fb.fallbackHost().onLocationChange("$base/other-dash/first")
        again.at("other-dash/first")
    }

    /** A notification or a link that names the page gets that page, whatever the default is by now. */
    @Test fun aLinkToThatPanelOpensThatPanel() {
        server.userData["core"] = JSONObject().put("default_panel", "map")
        val first = RecordingEngine()
        val page = newPage(first)
        page.load(start)
        awaitMain("Map") { first.fallbackLoads().isNotEmpty() }
        flush()
        stop(page)
        val fb = RecordingEngine()
        newPage(fb).load("$base/map")
        awaitMain("Home Assistant's page") { fb.fallbackLoads().isNotEmpty() }
        assertEquals(listOf("$base/map"), fb.fallbackLoads())
    }

    private class Document(override val url: String) : PagePort {
        val asked = ArrayList<String>()
        override val topLevel = true
        override fun post(message: JSONObject) { asked += message.optString("type") }
    }

    /** Home Assistant's own page in front, with Vitro connected behind it: it says itself whether something is open in it. */
    @Test fun homeAssistantsPageFollowsOnlyWhenNobodyIsAtIt() {
        for (touched in listOf(false, true)) {
            HaPageData.forgetWarmStart(activity.applicationContext.cacheDir)
            server.userData["core"] = JSONObject().put("default_panel", "map")
            val fb = RecordingEngine()
            val page = newPage(fb)
            page.load(start)
            awaitMain("Map") { fb.fallbackLoads().isNotEmpty() }
            val document = Document("$base/map")
            fb.fallbackHost().onPageStart("$base/map")
            fb.fallbackHost().onConnect(document)
            settle(150)
            if (touched) page.tap()
            server.pushDefaultPanel("user", "other-dash")
            settle(150)
            assertEquals("asked, unless somebody just touched it", !touched, "whenIdle" in document.asked)
            if (touched) after(RootPanel.ANSWER_MS) // and an answer to somebody else's question
            fb.fallbackHost().onPortMessage(document, JSONObject().put("type", "frontendIdle"))
            settle(150)
            if (touched) assertEquals(View.GONE, vitroView(page).visibility) else page.at("other-dash/first")
            stop(page)
            host.locations.clear()
        }
    }

    /** Home Assistant's page at [location], standing there untouched and connected to the app. */
    private fun RecordingEngine.standsAt(location: String): Document {
        awaitMain(location) { fallbackLoads().isNotEmpty() }
        return Document("$base/$location").also {
            fallbackHost().onPageStart(it.url)
            fallbackHost().onLocationChange(it.url)
            fallbackHost().onConnect(it)
            settle(150)
            after(RootPanel.ALONE_MS)
        }
    }

    private fun RecordingEngine.saysIdle(document: Document) =
        fallbackHost().onPortMessage(document, JSONObject().put("type", "frontendIdle"))

    /** Somebody comes while Home Assistant's page is still asked: they keep it, whatever it answers. */
    @Test fun aTouchWhileHomeAssistantsPageIsAskedKeepsThePage() {
        server.userData["core"] = JSONObject().put("default_panel", "map")
        val fb = RecordingEngine()
        val page = newPage(fb)
        page.load(start)
        val document = fb.standsAt("map")
        server.pushDefaultPanel("user", "other-dash")
        awaitMain("asked") { "whenIdle" in document.asked }
        after(RootPanel.ANSWER_MS / 4)
        page.tap()
        fb.saysIdle(document)
        settle(150)
        assertEquals("Home Assistant's page stays", View.GONE, vitroView(page).visibility)
        assertEquals("$base/map", host.locations.last())
        page.loadHome(start)
        page.at("other-dash/first")
    }

    /** The default changes twice before Home Assistant's page has answered: the page goes to the last one, or stays if it's that one's. */
    @Test fun aSecondChangeWhileHomeAssistantsPageIsAskedCounts() {
        for ((second, location) in listOf("wall-test" to "wall-test/living", "map" to null)) {
            HaPageData.forgetWarmStart(activity.applicationContext.cacheDir)
            server.userData["core"] = JSONObject().put("default_panel", "map")
            val fb = RecordingEngine()
            val page = newPage(fb)
            page.load(start)
            val document = fb.standsAt("map")
            server.pushDefaultPanel("user", "other-dash")
            awaitMain("asked") { "whenIdle" in document.asked }
            server.pushDefaultPanel("user", second)
            settle(150)
            fb.saysIdle(document)
            if (location != null) page.at(location) else {
                settle(150)
                assertEquals("Home Assistant's page stays", View.GONE, vitroView(page).visibility)
                assertEquals("and isn't loaded again", 1, fb.fallbackLoads().size)
            }
            assertFalse("not the first change's", host.locations.any { it.orEmpty().startsWith("$base/other-dash") })
            stop(page)
            host.locations.clear()
        }
    }

    /** An address that opens Home Assistant's editor: where the page goes from there is somebody's doing, not the default. */
    @Test fun whereAnEditorLeadsIsNoDefault() {
        server.userData["core"] = JSONObject().put("default_panel", "map")
        val first = RecordingEngine()
        newPage(first).also { it.load(start); first.standsAt("map"); flush(); stop(it) }
        val fb = RecordingEngine()
        val page = newPage(fb)
        page.load("$base/?edit=1")
        awaitMain("Home Assistant's page") { fb.fallbackLoads().isNotEmpty() }
        for (location in listOf("?edit=1", "map?edit=1", "config/zone?historyBack=1")) fb.fallbackHost().onLocationChange("$base/$location")
        assertEquals("$base/map", page.startOf(start))
    }

    /** The new default goes too while Home Assistant's page is asked: Home in its place moves no open page, however late the answer. */
    @Test fun aNewerAnswerEndsTheQuestion() {
        server.userData["core"] = JSONObject().put("default_panel", "map")
        val fb = RecordingEngine()
        val page = newPage(fb)
        page.load(start)
        val document = fb.standsAt("map")
        server.pushDefaultPanel("user", "other-dash")
        awaitMain("asked") { "whenIdle" in document.asked }
        server.dashboards = without("other-dash")
        server.pushPanelsUpdated()
        settle(150)
        fb.saysIdle(document)
        settle(150)
        assertEquals("Home Assistant's page stays", View.GONE, vitroView(page).visibility)
        assertEquals("$base/map", host.locations.last())
    }

    /**
     * The default changed while the app was stopped, and Vitro has no connection behind Home Assistant's page: its router
     * says which one it is now, whatever kind of panel.
     */
    @Test fun whereHomeAssistantsPageLandsIsTheStartFromThenOn() {
        for (panel in listOf("calendar", "history", "logbook", "todo", "media-browser", "config")) {
            HaPageData.forgetWarmStart(activity.applicationContext.cacheDir)
            server.userData["core"] = JSONObject().put("default_panel", "map")
            val first = RecordingEngine()
            newPage(first).also { it.load(start); first.standsAt("map"); flush(); stop(it) }
            val fb = RecordingEngine()
            val again = newPage(fb)
            again.load(start)
            awaitMain("Home Assistant's page") { fb.fallbackLoads().isNotEmpty() }
            assertEquals("the kept one", "$base/map", again.startOf(start))
            fb.fallbackHost().onLocationChange("$base/")
            fb.fallbackHost().onLocationChange("$base/$panel")
            after(1_000)
            assertEquals("$base/$panel", again.startOf(start))
            assertEquals("and it stays Home Assistant's", 1, fb.fallbackLoads().size)
            stop(again)
            host.locations.clear()
        }
    }

    /** A sign-in or a page to set Home Assistant up on the way is no default panel. */
    @Test fun aSignInOnTheWayIsNoDefault() {
        server.userData["core"] = JSONObject().put("default_panel", "map")
        val first = RecordingEngine()
        newPage(first).also { it.load(start); first.standsAt("map"); flush(); stop(it) }
        val fb = RecordingEngine()
        val again = newPage(fb)
        again.load(start)
        awaitMain("Home Assistant's page") { fb.fallbackLoads().isNotEmpty() }
        fb.fallbackHost().onLocationChange("$base/auth/authorize?client_id=x")
        assertEquals("$base/map", again.startOf(start))
        fb.fallbackHost().onLocationChange("$base/")
        fb.fallbackHost().onLocationChange("$base/calendar")
        assertEquals("$base/calendar", again.startOf(start))
    }

    /** A view only Home Assistant draws keeps its own name in the address: it's the default's first one all the same. */
    @Test fun aFirstViewHomeAssistantDrawsFollowsToo() {
        server.dashboardConfigs = server.dashboardConfigs + ("wall-test" to JSONObject("""{"title": "Wall", "views": [
            {"path": "town", "cards": [{"type": "map", "entities": ["zone.home"]}]},
            {"path": "hills", "cards": [{"type": "map", "entities": ["zone.home"]}]}]}"""))
        for (view in listOf("hills", "town")) {
            HaPageData.forgetWarmStart(activity.applicationContext.cacheDir)
            server.userData["core"] = JSONObject().put("default_panel", "wall-test")
            val fb = RecordingEngine()
            val page = newPage(fb)
            page.load(start)
            val document = fb.standsAt("wall-test/$view")
            server.pushDefaultPanel("user", "other-dash")
            settle(150)
            assertEquals("asked on the first view only: $view", view == "town", "whenIdle" in document.asked)
            fb.saysIdle(document)
            settle(150)
            if (view == "town") page.at("other-dash/first") else assertEquals(View.GONE, vitroView(page).visibility)
            stop(page)
            host.locations.clear()
        }
    }

    @Test fun homeAssistantsPageLeadsBackToVitroWhenTheDefaultChangedMeanwhile() {
        for ((default, location) in listOf("home" to "home/overview", "wall-test" to "wall-test/living")) {
            WarmDashboardCache.forgetShared()
            HaPageData.forgetWarmStart(activity.applicationContext.cacheDir)
            server.userData["core"] = JSONObject().put("default_panel", "map")
            val first = RecordingEngine()
            newPage(first).also { page ->
                page.load(start)
                awaitMain("Map") { first.fallbackLoads().isNotEmpty() }
                flush()
                stop(page)
            }
            server.userData["core"] = JSONObject().put("default_panel", default)
            val fb = RecordingEngine()
            val page = newPage(fb)
            page.load(start)
            awaitMain("Home Assistant's page") { fb.fallbackLoads().isNotEmpty() }
            assertEquals(listOf("$base/"), fb.fallbackLoads())
            fb.fallbackHost().onLocationChange("$base/")
            fb.fallbackHost().onLocationChange("$base/$default")
            page.at(location)
            assertEquals("Vitro draws it", View.VISIBLE, vitroView(page).visibility)
            stop(page)
        }
    }

    @Test fun backFromADashboardThatStartsWithASubviewOpensTheDefault() {
        server.dashboardConfigs = server.dashboardConfigs + ("sub-dash" to JSONObject("""{"title": "Sub", "views": [
            {"path": "entry", "subview": true, "cards": [{"type": "markdown", "content": "entry"}]}]}"""))
        server.dashboards.put(JSONObject().put("url_path", "sub-dash").put("title", "Sub"))
        for ((default, location) in listOf("wall-test" to "wall-test/living", "sub-dash" to "home/overview")) {
            server.userData["core"] = JSONObject().put("default_panel", default)
            val page = newPage()
            page.load("$base/sub-dash/entry")
            page.at("sub-dash/entry")
            settle(150)
            page.goBack()
            page.at(location) // Home when the default is the same subview, or Back would never leave it
            stop(page)
        }
        neverOverview()
    }

    @Test fun aLinkToTheRootOpensTheDefault() {
        server.userData["core"] = JSONObject().put("default_panel", "other-dash")
        val page = newPage()
        page.load("$base/wall-test/kitchen")
        page.at("wall-test/kitchen")
        settle(150)
        vitroView(page).session!!.navigate("/")
        page.at("other-dash/first")
        page.goBack()
        page.at("wall-test/kitchen")
        neverOverview()
    }

    @Test fun aPanelSetToADashboardOfItsOwnNeverFollowsTheDefault() {
        start = "$base/wall-test"
        server.userData["core"] = JSONObject().put("default_panel", "wall-test")
        val page = newPage()
        page.load(start)
        page.at("wall-test/living")
        server.pushDefaultPanel("user", "other-dash")
        assertStays("wall-test/living")
        page.loadHome(start)
        settle(150)
        assertEquals("$base/wall-test/living", host.locations.last())
        assertEquals(listOf("wall-test"), asked())
    }

    /** Home Assistant starts: a panel an integration adds isn't there yet. */
    @Test fun aStartingHomeAssistantDoesNotTakeTheKeptDefaultAway() {
        server.userData["core"] = JSONObject().put("default_panel", "wall-test")
        startedBefore("wall-test/living")
        server.haConfig.put("state", "NOT_RUNNING")
        val all = server.dashboards
        server.dashboards = org.json.JSONArray()
        server.missingDashboards = emptySet()
        val page = newPage()
        page.load(start)
        settle(400)
        after(RootPanel.ALONE_MS)
        settle(150)
        assertFalse(host.locations.toString(), host.locations.any { it.orEmpty().startsWith("$base/home") })
        server.dashboards = all
        server.haConfig.put("state", "RUNNING")
        stop(page)
        host.pageStarts.clear()
        newPage().load(start)
        assertEquals("$base/wall-test", host.pageStarts.first())
    }

    /** Home Assistant starts, with a default that's gone for good: Home at first for now, then for good. Both times it's the same. */
    @Test fun anAnswerThatOnlySettlesIsKept() {
        server.haConfig.put("state", "NOT_RUNNING")
        server.userData["core"] = JSONObject().put("default_panel", "gone-dash")
        val page = newPage()
        page.load(start)
        awaitMain("Home for now") { "$base/home" in host.pageStarts }
        settle(150)
        assertNull("not while it may still come", kept())
        server.haConfig.put("state", "RUNNING")
        server.pushEvent(server.eventSubscriptionId("core_config_updated")!!, JSONObject().put("event_type", "core_config_updated"))
        awaitMain("kept for the next start") { kept() == "home" }
    }

    @Test fun aSignOutForgetsIt() {
        server.userData["core"] = JSONObject().put("default_panel", "wall-test")
        startedBefore("wall-test/living")
        val cache = WarmDashboardCache.of(warmDir)
        assertEquals("wall-test", cache.root(RootPanel.name(base)))
        assertNull("another Home Assistant's", cache.root(RootPanel.name("http://192.0.2.11:8123")))
        HaPageData.forgetWarmStart(activity.applicationContext.cacheDir)
        assertNull(cache.root(RootPanel.name(base)))
    }
}
