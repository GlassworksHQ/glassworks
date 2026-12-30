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
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.data.WarmDashboardCache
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
        acceptedTokens = setOf(WarmStartTest.TOKEN) // one that names its sign-in, which answers are kept under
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
            enabled = { true }, testDashboard = { null }, tokenProvider = { _, done -> done(HaToken.Ok(WarmStartTest.TOKEN)) }, socketFactory = server::connect,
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
        val done = CountDownLatch(1)
        WarmDashboardCache.of(warmDir).flush { done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        stop(page)
        host.locations.clear()
        server.received.clear()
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
        settle(100)
        newPage().load(start)
        assertEquals("the new one is kept", "$base/other-dash", host.pageStarts.first())
    }

    /** Drawn already when the answer came, it waits a moment first. */
    private fun Page.awaitOther() = awaitMain("the other dashboard") {
        after(100)
        host.locations.lastOrNull() == "$base/other-dash/first" && vitroView(this).currentViewBuilt
    }

    @Test fun aDefaultChangedWhileThePanelRunsIsFollowedOnceNobodyIsUsingIt() {
        server.userData["core"] = JSONObject().put("default_panel", "wall-test")
        val page = newPage()
        page.load(start)
        page.at("wall-test/living")
        val view = vitroView(page)
        val now = SystemClock.uptimeMillis()
        page.view.dispatchTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 5f, 5f, 0))
        assertTrue("a finger is on it", view.session!!.stateDraws.fingerOn)
        server.pushDefaultPanel("user", "other-dash")
        settle(150)
        after(RootPanel.SETTLE_MS + 500)
        settle(150)
        assertEquals("$base/wall-test/living", host.locations.last())
        page.view.dispatchTouchEvent(MotionEvent.obtain(now, now + 50, MotionEvent.ACTION_UP, 5f, 5f, 0))
        after(RootPanel.LOOK_MS + 500)
        page.at("other-dash/first")
        assertFalse(page.canGoBack)
        neverOverview()
    }

    @Test fun aDefaultGoneForAMomentMovesNothing() {
        server.userData["core"] = JSONObject().put("default_panel", "wall-test")
        val page = newPage()
        page.load(start)
        page.at("wall-test/living")
        val all = server.dashboards
        server.dashboards = org.json.JSONArray()
        server.pushPanelsUpdated()
        settle(150)
        server.dashboards = all
        server.pushPanelsUpdated()
        settle(150)
        after(RootPanel.LOOK_MS * 2)
        settle(150)
        assertEquals("$base/wall-test/living", host.locations.last())
        assertFalse("Home wasn't opened", host.locations.any { it.orEmpty().startsWith("$base/home") })
    }

    @Test fun aPageSomebodyMovedOnFromGoesThereWithTheReturnToTheDashboard() {
        server.userData["core"] = JSONObject().put("default_panel", "wall-test")
        val page = newPage()
        page.load(start)
        page.at("wall-test/living")
        page.load("$base/wall-test/kitchen")
        page.at("wall-test/kitchen")
        server.pushDefaultPanel("user", "other-dash")
        settle(150)
        after(RootPanel.LOOK_MS + 500)
        settle(150)
        assertEquals("not under their hands", "$base/wall-test/kitchen", host.locations.last())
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
        settle(100)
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

    @Test fun homeAssistantsPageLeadsBackToVitroWhenTheDefaultChangedMeanwhile() {
        for ((default, location) in listOf("home" to "home/overview", "wall-test" to "wall-test/living")) {
            WarmDashboardCache.forgetShared()
            HaPageData.forgetWarmStart(activity.applicationContext.cacheDir)
            server.userData["core"] = JSONObject().put("default_panel", "map")
            val first = RecordingEngine()
            newPage(first).also { page ->
                page.load(start)
                awaitMain("Map") { first.fallbackLoads().isNotEmpty() }
                settle(100)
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
        settle(150)
        after(RootPanel.LOOK_MS * 2)
        settle(150)
        assertEquals("$base/wall-test/living", host.locations.last())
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
        after(RootPanel.LOOK_MS)
        settle(150)
        assertFalse(host.locations.toString(), host.locations.any { it.orEmpty().startsWith("$base/home") })
        server.dashboards = all
        server.haConfig.put("state", "RUNNING")
        stop(page)
        host.pageStarts.clear()
        newPage().load(start)
        assertEquals("$base/wall-test", host.pageStarts.first())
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
