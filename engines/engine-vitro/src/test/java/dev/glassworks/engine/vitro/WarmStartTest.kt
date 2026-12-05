/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.view.ViewGroup
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.WarmDashboardCache
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.theme.ThemeCatalog
import dev.glassworks.engine.vitro.ui.VitroMetrics
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.web.HaPageData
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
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

    private fun engine(warm: Boolean = true, token: String = TOKEN) = VitroEngine(
        fallback = RecordingEngine(),
        settings = {
            EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false, dashboard = dashboardUrl)
        },
        tokenProvider = { _, done -> done(token) },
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
        page.javaClass.getMethod("dispose").invoke(page)
        closeClient(page)
        idle()
    }

    private fun liveThemes() = ThemeCatalog.parse(server.themes, server.haVersion)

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
    fun theKeptLookIsOnTheFirstFrameBeforeAnyAnswer() {
        firstStart()
        // Nothing of what the first frame needs comes from HA this time, not even who the user is.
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

        // The same sign-in is no longer an administrator, and HA takes its time to say so.
        server.currentUser = JSONObject("""{"id": "wall-user", "name": "Wall Panel", "is_owner": false, "is_admin": false}""")
        server.holdTypes += "auth/current_user"
        val builds = CopyOnWriteArrayList<VitroMetrics>()
        val engine = engine()
        val page = open(engine, builds)
        val vv = vitroView(page)
        var painted = false
        page.load(dashboardUrl)
        awaitMain("the kept look applied") {
            if (vv.dashboard != null) painted = true
            vv.themeCatalog == liveThemes()
        }
        repeat(30) {
            idle()
            if (vv.dashboard != null) painted = true
            Thread.sleep(10)
        }
        assertFalse("the kept dashboard waits for HA to say who the user is", painted)

        server.release("auth/current_user")
        val fallback = engine.fallback as RecordingEngine
        awaitMain("HA's frontend takes the refused dashboard") {
            if (vv.dashboard != null) painted = true
            fallback.pages.any { p -> p.loads.isNotEmpty() }
        }
        settle()
        assertFalse("never drawn, before or after the check", painted || vv.dashboard != null)
        assertTrue(builds.isEmpty())

        // Not this user's to see: no start draws it from disk again.
        flushCache()
        kept = null
        WarmDashboardCache(warmDir, io = { it.run() }).load(WarmDashboardCache.Key.of(base, SIGN_IN)!!, "admin-only") { kept = it }
        assertNull(kept!!.config)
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
        assertEquals("nor its themes", ThemeCatalog(), vv.themeCatalog)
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
