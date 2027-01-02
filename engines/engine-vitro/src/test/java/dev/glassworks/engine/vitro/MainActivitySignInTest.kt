/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import android.view.ViewGroup
import dev.glassworks.AdminReceiver
import dev.glassworks.platform.AppBuild
import dev.glassworks.AppComponents
import dev.glassworks.AppParts
import dev.glassworks.GlassworksApp
import dev.glassworks.GlassworksRuntime
import dev.glassworks.KioskPrefs
import dev.glassworks.KioskService
import dev.glassworks.MainActivity
import dev.glassworks.auth.HaAuth
import dev.glassworks.auth.HaTokenClient
import dev.glassworks.auth.HttpPoster
import dev.glassworks.auth.SignInServer
import dev.glassworks.auth.StoredAuth
import dev.glassworks.auth.TokenResult
import dev.glassworks.engine.Engine
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.ui.HaToast
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.OverlayHost
import dev.glassworks.PaneOverlay
import dev.glassworks.device.DeviceHost
import dev.glassworks.frame.GenericAndroid
import dev.glassworks.manage.ManagePage
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneDefinition
import dev.glassworks.update.ReleaseLine
import dev.glassworks.update.UpdateInstallReceiver
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Application wiring a real [MainActivity] to a real [VitroEngine] backed by [HaAuth] and [HaToken.panel]. */
class MainActivitySignInApp : Application(), GlassworksApp {
    override val glassworks: GlassworksRuntime by lazy {
        GlassworksRuntime(GenericAndroid(this), AppBuild("1.3.0", 10300, debug = true), engineProvider(), Parts(), releases = ReleaseLine.GENERIC_ANDROID)
    }

    private inner class Parts : AppParts {
        override val components = AppComponents(MainActivity::class.java, KioskService::class.java, AdminReceiver::class.java, UpdateInstallReceiver::class.java)
        override fun paneDefinitions(context: Context, runtime: GlassworksRuntime, frameDefinitions: List<PaneDefinition>) = emptyList<PaneDefinition>()
        override fun devicePanes(runtime: GlassworksRuntime, host: DeviceHost): List<Pane> = emptyList()
        override fun overlays(runtime: GlassworksRuntime, host: OverlayHost): List<PaneOverlay> = emptyList()
        override fun paneFile(context: Context, namespace: String): SharedPreferences = getSharedPreferences("pane_$namespace", MODE_PRIVATE)
        override fun managePage(context: Context, runtime: GlassworksRuntime, signIn: SignInServer, tokens: HaTokenClient, prefs: KioskPrefs): ManagePage = error("unused")
    }

    companion object {
        @Volatile var engineProvider: () -> Engine = { error("test must set engineProvider") }
    }
}

/**
 * End-to-end tests through the real [MainActivity.authListener], real [HaAuth], and real [VitroEngine] (#4789):
 * ordinary start and installer restore keep the dashboard intact, Manage replacement and sign-out tear down the old
 * user's dashboard immediately while the next asynchronous lookup is still in flight, and no double teardown runs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = MainActivitySignInApp::class, qualifiers = "w800dp-h480dp-mdpi")
class MainActivitySignInTest {
    @get:Rule val mainThread = MainThreadChecks()
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()
    @get:Rule val lockOrder = LockOrderChecks()
    @get:Rule val noSignInLeft = NoSignInLeft()

    private val base = FakeHaServer.BASE
    private val living = "$base/wall-test/living"
    private val fallback = RecordingEngine()
    private val server = FakeHaServer()
    private lateinit var realHttp: HttpPoster
    private var realDashboards: ((String, String) -> List<dev.glassworks.dashboard.Dashboard>?)? = null
    private lateinit var app: MainActivitySignInApp
    private lateinit var prefs: KioskPrefs
    private var controller: ActivityController<MainActivity>? = null
    private var engine: VitroEngine? = null

    private val httpField = HaAuth::class.java.getDeclaredField("http").apply { isAccessible = true }
    private fun setHaHttp(poster: HttpPoster) = httpField.set(HaAuth, poster)

    @Before fun setUp() {
        app = RuntimeEnvironment.getApplication() as MainActivitySignInApp
        realHttp = httpField.get(HaAuth) as HttpPoster
        realDashboards = HaAuth.dashboardClient
        HaAuth.dashboardClient = { _, _ -> null }
        prefs = KioskPrefs(app)
        prefs.setHaUrl(base, "mdns")
        prefs.urlSetting = living
        prefs.haSeen = true
        prefs.vitroEnabled = true
        val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
        cm?.activeNetwork?.let { net ->
            shadowOf(cm).setNetworkCapabilities(
                net,
                org.robolectric.shadows.ShadowNetworkCapabilities.newInstance().also {
                    shadowOf(it).addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    shadowOf(it).addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI)
                },
            )
        }
        HaAuth.init(app)
        HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(HaAuth, prefs)
        MainActivitySignInApp.engineProvider = {
            VitroEngine(
                fallback = fallback,
                settings = { EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false, dashboard = living) },
                enabled = { true },
                tokenProvider = HaToken.panel,
                socketFactory = server::connect,
                testDashboard = { null },
            ).also { engine = it }
        }
    }

    @After fun tearDown() {
        runCatching { controller?.pause()?.stop()?.destroy() }
        runCatching { engine?.islandServer?.stop() }
        setHaHttp(realHttp)
        HaAuth.dashboardClient = realDashboards
        server.shutdown()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun awaitMain(message: String, timeoutMs: Long = 10_000, cond: () -> Boolean) =
        awaitCondition(message, timeoutMs = timeoutMs, tick = { idle() }, cond = cond)

    private fun pageOf(activity: MainActivity): Page =
        MainActivity::class.java.getDeclaredField("page").apply { isAccessible = true }.get(activity) as Page

    private fun clientOf(p: Page): HaDashboardClient? =
        p.javaClass.getDeclaredField("client").apply { isAccessible = true }.get(p) as HaDashboardClient?

    private fun vitroViewOf(p: Page): VitroView = (p.view as ViewGroup).getChildAt(0) as VitroView

    private fun storeOf(p: Page): EntityStore =
        p.javaClass.getDeclaredField("store").apply { isAccessible = true }.get(p) as EntityStore

    private fun visibleTexts(activity: MainActivity): List<android.widget.TextView> {
        val out = ArrayList<android.widget.TextView>()
        fun walk(v: android.view.View) {
            if (v.visibility != android.view.View.VISIBLE || v.alpha <= 0.05f) return
            if (v is android.widget.TextView && v.text.isNotEmpty()) out += v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(activity.window.decorView)
        return out
    }

    private fun loadingOverlayOf(activity: MainActivity): dev.glassworks.setup.LoadingOverlay =
        MainActivity::class.java.getDeclaredField("loadingOverlay").apply { isAccessible = true }.get(activity) as dev.glassworks.setup.LoadingOverlay

    private fun idleFor(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))

    @Test fun productionAuthListenerHandlesStartRestoreReplacementAndSignOut() {
        val holdBRefresh = AtomicReference<CountDownLatch?>(null)
        val bRefreshStarted = AtomicReference<CountDownLatch?>(null)
        setHaHttp(object : HttpPoster {
            override fun postForm(url: String, body: String): Pair<Int, String> {
                if (url.endsWith("/auth/revoke")) return 200 to ""
                return when {
                    body.contains("refresh_token=rt-A") -> 200 to """{"access_token":"tok-A","expires_in":1800}"""
                    body.contains("refresh_token=rt-B") -> {
                        bRefreshStarted.get()?.countDown()
                        holdBRefresh.get()?.await(5, TimeUnit.SECONDS)
                        200 to """{"access_token":"tok-B","expires_in":1800}"""
                    }
                    else -> 400 to """{"error":"invalid_grant"}"""
                }
            }
            override fun get(url: String, maxBytes: Int) = -1 to ""
        })
        server.acceptedTokens = setOf("tok-A", "tok-B")
        val authA = StoredAuth(base, "http://192.0.2.20:8099/", "rt-A")
        val authB = StoredAuth(base, "http://192.0.2.20:8099/", "rt-B")
        prefs.auth = authA
        HaAuth.signInStored("initial")

        // 1. Ordinary app start: dashboard loads once with user A, no teardown.
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().also { controller = it }.get()
        val p = pageOf(activity)
        val vv = vitroViewOf(p)
        awaitMain("user A dashboard ready") { vv.dashboard != null && vv.contentHost.childCount > 0 && storeOf(p)["light.lounge_lamp"] != null }
        val clientA = clientOf(p)!!
        val connectsAfterStart = server.connectUrls.size
        assertEquals("ordinary start connects once", 1, connectsAfterStart)

        // 2. Installer restore of the exact same refresh token: no teardown, same client stays.
        prefs.dashboardsJson = """[{"url_path":"wall-test","title":"Wall"}]"""
        HaAuth.signInStored("Sign-in carried over by the installer", restored = true)
        idle()
        assertSame("restore of same sign-in must not tear down client", clientA, clientOf(p))
        assertNotNull("restore keeps shown dashboard", vv.dashboard)
        assertEquals("restore does not reconnect", connectsAfterStart, server.connectUrls.size)

        // 3. Manage replacement (A -> B via HaAuth.onSignedIn) while BOTH B's dashboard lookup AND B's token refresh
        //    are HELD: teardown must be announced IMMEDIATELY before the 2s dashboard lookup finishes (#4789).
        val sessionA = vv.session!!
        val dashLookupStarted = CountDownLatch(1)
        val releaseDashLookup = CountDownLatch(1)
        HaAuth.dashboardClient = { _, _ ->
            dashLookupStarted.countDown()
            releaseDashLookup.await(5, TimeUnit.SECONDS)
            null
        }
        val gateB = CountDownLatch(1)
        val startedB = CountDownLatch(1)
        holdBRefresh.set(gateB)
        bRefreshStarted.set(startedB)
        val onSignedIn = HaAuth::class.java.getDeclaredMethod("onSignedIn", StoredAuth::class.java, TokenResult.Ok::class.java).apply { isAccessible = true }
        val manageThread = Thread {
            onSignedIn.invoke(HaAuth, authB, TokenResult.Ok("tok-B", 0, authB.refreshToken))
        }.apply { isDaemon = true; start() }
        try {
            assertTrue("B's dashboard lookup started and is held", dashLookupStarted.await(5, TimeUnit.SECONDS))
            awaitMain("A's dashboard torn down BEFORE B's dashboard lookup finishes") {
                vv.dashboard == null && vv.contentHost.childCount == 0 && storeOf(p)["light.lounge_lamp"] == null
            }
            assertEquals("A's saved dashboard list cleared on replacement", "", prefs.dashboardsJson)
            assertTrue("B's async refresh started", startedB.await(5, TimeUnit.SECONDS))
        } finally {
            releaseDashLookup.countDown()
            manageThread.join(5_000)
            HaAuth.dashboardClient = { _, _ -> null }
        }

        // Release B's refresh: B connects once (no double teardown).
        gateB.countDown()
        awaitMain("user B dashboard ready") { vv.dashboard != null && server.commands("auth").lastOrNull()?.optString("access_token") == "tok-B" }
        assertEquals("exactly one new connection for B (no double teardown)", connectsAfterStart + 1, server.connectUrls.size)

        // 3b. Stale session from A (bridge / delayed error toast): resolving client+signIn together drops calls & delayed toasts over B.
        val serviceCallsBefore = server.commands("call_service").size
        sessionA.callService("lock", "unlock", org.json.JSONObject().put("entity_id", "lock.front"), null)
        var wsOk = true
        sessionA.callWs(org.json.JSONObject().put("type", "get_states")) { ok, _, _ -> wsOk = ok }
        assertFalse("A's stale session callWs must fail immediately without touching B's client", wsOk)
        sessionA.showToast(HaToast("A's delayed update install failed", durationMs = 10_000L))
        idle()
        assertEquals("A's stale session must never send a service call on B's client", serviceCallsBefore, server.commands("call_service").size)
        assertTrue("A's delayed error toast must not appear over B's dashboard", vv.toastMessages.isEmpty())

        // 4. Sign-out through HaAuth.signOut -> real MainActivity.authListener(false): clears views, store, toasts, dashboards immediately.
        vv.showToast(HaToast("Old user error", durationMs = 10_000L))
        idle()
        assertEquals(listOf("Old user error"), vv.toastMessages)
        val signedOutDone = CountDownLatch(1)
        HaAuth.signOut("test") { signedOutDone.countDown() }
        assertTrue(signedOutDone.await(5, TimeUnit.SECONDS))
        idle()
        assertNull("dashboard cleared immediately on sign-out", vv.dashboard)
        assertEquals("views dropped immediately on sign-out", 0, vv.contentHost.childCount)
        assertNull("store cleared immediately on sign-out", storeOf(p)["light.lounge_lamp"])
        assertTrue("open toasts dismissed on sign-out", vv.toastMessages.isEmpty())
        assertEquals("saved dashboard list cleared on sign-out", "", prefs.dashboardsJson)
        assertFalse("panel is signed out", HaAuth.signedIn)
    }

    /** The sign-in ends with the place: from that moment Vitro has no token for the address, and its page is gone. */
    @Test fun whenThePlaceEndsVitroHasNoTokenLeft() {
        val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
        setHaHttp(object : HttpPoster {
            override fun postForm(url: String, body: String) = (200 to """{"access_token":"tok-A","expires_in":1800}""").also { asked += url }
            override fun get(url: String, maxBytes: Int) = -1 to ""
        })
        server.acceptedTokens = setOf("tok-A")
        prefs.setHaUrl(base, "mdns", "id-home")
        prefs.urlSetting = KioskPrefs.AUTO
        prefs.apiEncryption = true
        prefs.auth = StoredAuth(base, "http://192.0.2.20:8099/", "rt-A")
        HaAuth.signInStored("initial")
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().also { controller = it }.get()
        val vv = vitroViewOf(pageOf(activity))
        awaitMain("the dashboard") { vv.session?.accessToken?.invoke() == "tok-A" && server.commands("auth").isNotEmpty() }
        val session = vv.session!!
        val moves = dev.glassworks.discovery.HomeMoves(prefs)
        assertTrue(prefs.setHaUrl(base, "mdns", "id-other", also = moves.sameAddress("id-other")))
        asked.clear()
        val auths = server.commands("auth").size
        assertTrue(prefs.answerLeftHome(another = true))
        assertNull("for a picture, a stream or a card's page", session.accessToken())
        awaitMain("its page is gone") { vv.session !== session }
        session.http.let { h -> h.javaClass.declaredMethods.single { it.name.startsWith("token") }.apply { isAccessible = true }.invoke(h, "$base/api/image/1") }.let { assertNull(it) }
        idleFor(5_000)
        assertEquals("none went out", auths, server.commands("auth").size)
        assertEquals(emptyList<String>(), asked.toList())
    }

    /** The test's own Home Assistant gets no token of the panel's, so the engine doesn't see the sign-in change by itself (#5393). */
    @Test fun aSignOutUnderATestsDashboardOpensItsWebCardAgainInTheNewContext() {
        class Opened(val page: Page, val background: Int, val context: String)
        val opened = java.util.concurrent.CopyOnWriteArrayList<Opened>()
        val browser = object : Engine by fallback {
            override fun open(activity: android.app.Activity, host: dev.glassworks.engine.PageHost, background: Int): Page =
                fallback.open(activity, host, background).also { opened += Opened(it, background, dev.glassworks.web.WebContexts.current(app, prefs.homeSpace)) }
        }
        fun cards() = opened.filter { it.background == android.graphics.Color.TRANSPARENT && !(it.page as RecordingPage).closed }
        MainActivitySignInApp.engineProvider = {
            VitroEngine(
                fallback = browser,
                settings = { EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false, dashboard = living) },
                enabled = { true },
                tokenProvider = HaToken.panel,
                socketFactory = server::connect,
            ).also { engine = it }
        }
        setHaHttp(object : HttpPoster {
            override fun postForm(url: String, body: String) = if (url.endsWith("/auth/revoke")) 200 to "" else 200 to """{"access_token":"tok-A","expires_in":1800}"""
            override fun get(url: String, maxBytes: Int) = -1 to ""
        })
        server.acceptedTokens = setOf("tok-A", "")
        prefs.auth = StoredAuth(base, "http://192.0.2.20:8099/", "rt-A")
        HaAuth.signInStored("initial")
        val screen = app.glassworks.screen
        val test = "http://127.0.0.1:8089/wall-test/wall"
        screen.testHold(app, 1_800)
        try {
            screen.setTestDashboard(app, test)
            controller = Robolectric.buildActivity(MainActivity::class.java).setup()
            awaitMain("the test's web card") { cards().size == 1 }
            val before = cards().single()
            val done = CountDownLatch(1)
            HaAuth.signOut("test") { done.countDown() }
            assertTrue(done.await(5, TimeUnit.SECONDS))
            val now = dev.glassworks.web.WebContexts.current(app, prefs.homeSpace)
            assertTrue("the sign-out gave it another context", now != before.context)
            awaitMain("the card again") { cards().any { it !== before } }
            assertEquals("in the new context", listOf(now), cards().map { it.context })
            assertEquals("the hold goes on", test, screen.testDashboard)
        } finally {
            screen.testHold(app, 0)
        }
    }

    @Test fun accessDeniedOnVitroShowsVisibleUiSurvivesRecreateCapsRetriesAndRecovers() {
        val clockField = HaAuth::class.java.getDeclaredField("clock").apply { isAccessible = true }
        val realClock = clockField.get(HaAuth)
        var nowMs = 100_000L
        clockField.set(HaAuth, { nowMs })
        val authWaitsMs = longArrayOf(5 * 60_000L, 30 * 60_000L, 2 * 60 * 60_000L)
        val mode = AtomicReference("ok")
        val tokenHits = java.util.concurrent.atomic.AtomicInteger(0)
        setHaHttp(object : HttpPoster {
            override fun postForm(url: String, body: String): Pair<Int, String> {
                if (url.endsWith("/auth/revoke")) return 200 to ""
                tokenHits.incrementAndGet()
                return when (mode.get()) {
                    "denied" -> 403 to """{"error":"access_denied","error_description":"User is not active"}"""
                    else -> 200 to """{"access_token":"tok-A","expires_in":1800}"""
                }
            }
            override fun get(url: String, maxBytes: Int) = -1 to ""
        })
        server.acceptedTokens = setOf("tok-A")
        val authA = StoredAuth(base, "http://192.0.2.20:8099/", "rt-A")
        prefs.auth = authA
        HaAuth.signInStored("initial")

        try {
            // 1. Start signed in and render dashboard.
            var activity = Robolectric.buildActivity(MainActivity::class.java).setup().also { controller = it }.get()
            val p = pageOf(activity)
            val vv = vitroViewOf(p)
            awaitMain("dashboard ready") { vv.dashboard != null && vv.contentHost.childCount > 0 }

            // 2. HA denies access (403 access_denied): Vitro session clears, visible "Not allowed" screen appears with both buttons.
            mode.set("denied")
            val deniedAsked = CountDownLatch(1)
            HaAuth.accessToken(force = true) { deniedAsked.countDown() }
            assertTrue(deniedAsked.await(5, TimeUnit.SECONDS))
            idleFor(3_000)
            assertTrue("sign-in stays stored", HaAuth.signedIn)
            assertEquals("User is not active", HaAuth.accessDenied)
            assertNull("Vitro dashboard cleared on denial", vv.dashboard)
            assertEquals("Vitro views cleared on denial", 0, vv.contentHost.childCount)
            val texts = visibleTexts(activity).map { it.text.toString() }
            assertTrue("title & reason visible: $texts", "Not allowed" in texts && HaAuth.deniedMessage("User is not active") in texts)
            assertTrue("Try again visible: $texts", "Try again" in texts)
            assertTrue("Use another account visible: $texts", "Use another account" in texts)

            // 3. Offline relay strip shares the exact same action handler (retries denial, does not open Wi-Fi settings).
            val statusMethod = MainActivity::class.java.getDeclaredMethod("offlineStatus").apply { isAccessible = true }
            val relayStatus = statusMethod.invoke(activity) as dev.glassworks.relays.OfflineStatus
            assertEquals("Not allowed", relayStatus.problem)
            assertEquals("Try again", relayStatus.action?.label)
            val hitsBeforeRelay = tokenHits.get()
            relayStatus.action!!.run()
            awaitMain("relay Try again probes /auth/token") { tokenHits.get() > hitsBeforeRelay }
            assertNull("relay Try again did not open Wi-Fi settings", shadowOf(activity).nextStartedActivity)

            // 4. Test dashboard active while denied: does not cover test dashboard; once ended, denied screen returns.
            app.glassworks.screen.testHold(app, 1800)
            app.glassworks.screen.setTestDashboard(app, "http://127.0.0.1:8123/test/dash")
            idleFor(2_500)
            assertFalse("denied overlay pauses for test dashboard", visibleTexts(activity).any { "Try again" == it.text.toString() })
            app.glassworks.screen.setTestDashboard(app, "")
            app.glassworks.screen.testHold(app, 0)
            idleFor(2_500)
            val afterTest = visibleTexts(activity).map { it.text.toString() }
            assertTrue("denied returns after test dashboard: $afterTest", "Not allowed" in afterTest && HaAuth.deniedMessage("User is not active") in afterTest)
            assertTrue("Try again returns: $afterTest", "Try again" in afterTest)

            // 5. Activity recreated while denied: shows visible "Not allowed" immediately (not replaced by Connecting).
            controller!!.pause().stop().destroy()
            controller = Robolectric.buildActivity(MainActivity::class.java).setup()
            activity = controller!!.get()
            idleFor(2_000)
            val recreatedTexts = visibleTexts(activity).map { it.text.toString() }
            assertTrue("recreated activity shows Not allowed: $recreatedTexts", "Not allowed" in recreatedTexts && HaAuth.deniedMessage("User is not active") in recreatedTexts)
            assertTrue("recreated activity shows Try again: $recreatedTexts", "Try again" in recreatedTexts)
            assertTrue("recreated activity shows Use another account: $recreatedTexts", "Use another account" in recreatedTexts)
            assertFalse("recreated activity must not show Connecting", recreatedTexts.any { "Connecting" in it })

            // 6. 3-tries IP-ban cap with fake clock + onStop/onResume wake cap.
            // Reset to a fresh denial: Vitro's reconnect on signInStored triggers the initial 403 hit,
            // followed by 3 automatic retries at 5 min, 30 min, 2 h.
            val failuresField = HaAuth::class.java.getDeclaredField("authFailures").apply { isAccessible = true }
            val inFlightField = HaAuth::class.java.getDeclaredField("refreshing").apply { isAccessible = true }
            tokenHits.set(0)
            val authA2 = StoredAuth(base, "http://192.0.2.20:8099/", "rt-A2")
            prefs.auth = authA2
            HaAuth.signInStored("reset-for-cap")
            awaitMain("initial 403 hit after signInStored") {
                tokenHits.get() == 1 &&
                    (failuresField.get(HaAuth) as Int) == 1 &&
                    inFlightField.get(HaAuth) == null &&
                    HaAuth.accessDenied == "User is not active"
            }
            idleFor(2_000)
            assertEquals("initial 403 hit", 1, tokenHits.get())

            // Auto retry 1 (5 min), 2 (30 min), 3 (2 h).
            for ((idx, waitMs) in authWaitsMs.withIndex()) {
                val before = tokenHits.get()
                nowMs += waitMs
                idleFor(waitMs)
                awaitMain("auto retry ${idx + 1}") {
                    tokenHits.get() == before + 1 &&
                        (failuresField.get(HaAuth) as Int) == idx + 2 &&
                        inFlightField.get(HaAuth) == null
                }
                idle()
            }
            assertEquals("initial + 3 auto retries = 4 hits", 4, tokenHits.get())
            // Exhausted: advancing 24 hours makes ZERO additional requests.
            nowMs += 24 * 60 * 60_000L
            idleFor(60 * 60_000L)
            assertEquals("no more automatic retries after 3", 4, tokenHits.get())

            // onStop -> onResume returning from background probes once (within 10-min wake cap).
            controller!!.pause().stop()
            controller!!.start().resume()
            awaitMain("onResume returning from stop probes once") { tokenHits.get() == 5 }
            // A second stop/resume within 10 minutes must NOT probe again.
            nowMs += 60_000L
            controller!!.pause().stop()
            controller!!.start().resume()
            idleFor(2_000)
            assertEquals("wake retry capped to once per 10 min", 5, tokenHits.get())

            // 7. Tapping visible "Use another account" opens login page WITHOUT clearing the stored sign-in; Back returns to denied.
            val switchBtn = visibleTexts(activity).first { it.text.toString() == "Use another account" }
            switchBtn.performClick()
            idle()
            assertTrue("kept sign-in NOT deleted by Use another account", HaAuth.signedIn)
            assertEquals(authA2, prefs.auth)
            assertTrue("login page loaded on fallback", fallback.pages.lastOrNull()?.loads?.lastOrNull()?.startsWith("$base/auth/authorize?") == true)
            @Suppress("DEPRECATION") activity.onBackPressed()
            idleFor(2_000)
            val afterBack = visibleTexts(activity).map { it.text.toString() }
            assertTrue("Back restores Not allowed: $afterBack", afterBack.any { "Not allowed" in it })
            assertEquals("kept sign-in still intact after Back", authA2, prefs.auth)

            // 8. Recovery WITHOUT calling private functions: server returns 200 OK, tap visible "Try again".
            mode.set("ok")
            val retryBtn = visibleTexts(activity).first { it.text.toString() == "Try again" }
            retryBtn.performClick()
            val vv2 = vitroViewOf(pageOf(activity))
            awaitMain("dashboard recovered via visible Try again button") { vv2.dashboard != null && vv2.contentHost.childCount > 0 }
            assertNull("accessDenied cleared on recovery", HaAuth.accessDenied)
            assertFalse("loading overlay hidden on recovery", loadingOverlayOf(activity).isShowing)
        } finally {
            clockField.set(HaAuth, realClock)
            app.glassworks.screen.setTestDashboard(app, "")
            app.glassworks.screen.testHold(app, 0)
            val cleanup = CountDownLatch(1)
            HaAuth.signOut("test-cleanup") { cleanup.countDown() }
            cleanup.await(5, TimeUnit.SECONDS)
        }
    }

    @Test fun accessDeniedOnWebPageStaysVisibleDropsSessionAndBlocksDismiss() {
        val webEngine = RecordingEngine(paints = false)
        MainActivitySignInApp.engineProvider = { webEngine }
        setHaHttp(object : HttpPoster {
            override fun postForm(url: String, body: String): Pair<Int, String> =
                403 to """{"error":"access_denied","error_description":"User is not active"}"""
            override fun get(url: String, maxBytes: Int) = -1 to ""
        })
        val authA = StoredAuth(base, "http://192.0.2.20:8099/", "rt-web")
        prefs.auth = authA
        prefs.vitroEnabled = false
        HaAuth.signInStored("initial-web")

        try {
            val activity = Robolectric.buildActivity(MainActivity::class.java).setup().also { controller = it }.get()
            val opened = webEngine.opens.single()
            val recPage = webEngine.pages.single()
            // Simulate web page asking for external auth token via PageMessages -> PageAuth.accessToken.
            val replies = java.util.concurrent.CopyOnWriteArrayList<org.json.JSONObject>()
            val port = object : dev.glassworks.engine.PagePort {
                override val url = "$base/wall-test/living?external_auth=1"
                override val topLevel = true
                override fun post(message: org.json.JSONObject) { replies += message }
            }
            opened.host.onConnect(port)
            opened.host.onPortMessage(port, org.json.JSONObject().put("type", "getExternalAuth").put("id", 1).put("force", true))
            awaitMain("getExternalAuth reply received") { replies.any { it.optString("type") == "reply" && it.optInt("id") == 1 } }
            val authReply = replies.first { it.optString("type") == "reply" && it.optInt("id") == 1 }
            assertFalse("token request failed: $authReply", authReply.optBoolean("success", true))

            // Even after PageAuth's stopWaiting, an in-flight ready, and the 15s hideLoading fallback, Not allowed stays visible!
            opened.host.onPortMessage(port, org.json.JSONObject().put("type", "ready"))
            opened.host.onPageStop(true)
            idleFor(20_000)

            assertTrue("GeckoView session restarted to drop content & socket", recPage.restarts >= 1)
            assertTrue("loading overlay stays showing", loadingOverlayOf(activity).isShowing)
            val texts = visibleTexts(activity).map { it.text.toString() }
            assertTrue("Not allowed & reason stay visible: $texts", "Not allowed" in texts && HaAuth.deniedMessage("User is not active") in texts)
            assertTrue("Try again stays visible: $texts", "Try again" in texts)
            assertTrue("Use another account stays visible: $texts", "Use another account" in texts)
        } finally {
            val cleanup = CountDownLatch(1)
            HaAuth.signOut("test-cleanup-web") { cleanup.countDown() }
            cleanup.await(5, TimeUnit.SECONDS)
        }
    }

    // ---- "Not allowed" (#4789), one thing at a time

    private val clockField = HaAuth::class.java.getDeclaredField("clock").apply { isAccessible = true }
    private var now = 100_000L
    private val kept = StoredAuth(base, "http://192.0.2.20:8099/", "rt-kept")

    /** What Home Assistant says to a refresh of the kept sign-in, how often it was asked, and what was revoked. */
    @Volatile private var answer = NOT_ACTIVE
    /** And to the code from its login page. */
    @Volatile private var codeAnswer = 200 to """{"access_token":"tok-new","refresh_token":"rt-new","expires_in":1800}"""
    private val asked = java.util.concurrent.atomic.AtomicInteger()
    private val revoked = java.util.concurrent.CopyOnWriteArrayList<String>()

    /** [block] on a panel that shows "Not allowed", on a clock of its own ([later]). [web]: the page is that engine's, without Vitro. */
    private fun denied(web: RecordingEngine? = null, block: (MainActivity) -> Unit) {
        val realClock = clockField.get(HaAuth)
        clockField.set(HaAuth, { now })
        setHaHttp(object : HttpPoster {
            override fun postForm(url: String, body: String): Pair<Int, String> = when {
                url.endsWith("/auth/revoke") -> { revoked += body; 200 to "" }
                "grant_type=authorization_code" in body -> codeAnswer
                "refresh_token=rt-new" in body -> 200 to """{"access_token":"tok-new","expires_in":1800}"""
                else -> { asked.incrementAndGet(); answer }
            }
            override fun get(url: String, maxBytes: Int) = -1 to ""
        })
        server.acceptedTokens = setOf("tok-kept", "tok-new")
        if (web != null) {
            prefs.vitroEnabled = false
            MainActivitySignInApp.engineProvider = { web }
        }
        prefs.auth = kept
        HaAuth.signInStored("test")
        try {
            val activity = Robolectric.buildActivity(MainActivity::class.java).setup().also { controller = it }.get()
            if (web != null) HaAuth.accessToken(force = true) {}
            awaitMain("Not allowed") { notAllowed(activity) && visibleTexts(activity).any { it.text.toString() == SWITCH } }
            assertEquals(1, asked.get())
            later(2_500)
            block(activity)
        } finally {
            app.glassworks.pinLock(app).clear()
            val done = CountDownLatch(1)
            HaAuth.signOut("test") { done.countDown() }
            done.await(5, TimeUnit.SECONDS)
            clockField.set(HaAuth, realClock)
        }
    }

    /** [ms] go by, and whatever the token thread was asked meanwhile is answered. */
    private fun later(ms: Long) {
        now += ms
        idleFor(ms)
        tokensAnswered()
    }

    private fun tokensAnswered() {
        val thread = HaAuth::class.java.getDeclaredField("exec").apply { isAccessible = true }.get(HaAuth) as java.util.concurrent.ExecutorService
        thread.submit {}.get(5, TimeUnit.SECONDS)
        idle()
    }

    private fun notAllowed(activity: MainActivity) = visibleTexts(activity).any { it.text.startsWith("Not allowed") }
    private fun tap(activity: MainActivity, words: String) { visibleTexts(activity).first { it.text.toString() == words }.performClick(); idle() }
    private fun atLogin() = fallback.pages.lastOrNull()?.loads?.lastOrNull()?.startsWith("$base/auth/authorize?") == true

    /** "Use another account", as far as Home Assistant's login page. */
    private fun switching(activity: MainActivity) {
        tap(activity, SWITCH)
        assertTrue("the login page: ${fallback.pages.lastOrNull()?.loads}", atLogin())
        later(1_500)
        assertFalse("nothing over it", notAllowed(activity))
    }

    private fun back(activity: MainActivity, why: String) {
        later(2_000)
        assertTrue("$why: Not allowed again", notAllowed(activity))
        assertTrue("both ways on", visibleTexts(activity).any { it.text.toString() == SWITCH })
        assertEquals("the kept sign-in is as it was", kept, prefs.auth)
    }

    /** Someone signs in on Home Assistant's login page, which sends the page back with a code. */
    private fun signsIn() {
        val login = android.net.Uri.parse(fallback.pages.last().loads.last())
        assertEquals("about:blank", fallback.opens.last().host.redirect("${login.getQueryParameter("redirect_uri")}?code=made-up&state=${login.getQueryParameter("state")}"))
    }

    @Test fun deniedAsksEveryHalfMinuteWhileHomeAssistantDoesntAnswer() = denied {
        answer = NO_ANSWER
        later(5 * 60_000L)
        val before = asked.get()
        repeat(60) { later(10_000) }
        assertTrue("asked ${asked.get() - before} times in 10 minutes", asked.get() - before in 15..21)
        // None of them was one of the three tries: those still come, half an hour and two hours apart.
        answer = NOT_ACTIVE
        later(30_000)
        val denied = asked.get()
        for (next in listOf(30 * 60_000L, 2 * 60 * 60_000L)) later(next)
        assertEquals("the second and the third try", denied + 2, asked.get())
        repeat(12) { later(60 * 60_000L) }
        assertEquals("and no more", denied + 2, asked.get())
    }

    @Test fun deniedTapsLeaveTheAutomaticTries() = denied { activity ->
        repeat(3) {
            tap(activity, "Try again")
            tokensAnswered()
            later(1_000)
        }
        assertEquals("one request a tap", 4, asked.get())
        for (next in listOf(5 * 60_000L, 30 * 60_000L, 2 * 60 * 60_000L)) later(next)
        assertEquals("and all three tries", 7, asked.get())
    }

    private fun button(activity: MainActivity, words: String) = visibleTexts(activity).first { it.text.toString() == words }
    private fun logins() = fallback.pages.flatMap { it.loads }.count { it.startsWith("$base/auth/authorize?") }

    /** The screen takes 760 ms to go: a second login page would make the first one's answer worth nothing. */
    @Test fun deniedDoubleTapOpensOneLoginPage() = denied { activity ->
        val switch = button(activity, SWITCH)
        repeat(8) {
            switch.performClick()
            idleFor(100)
        }
        assertEquals(1, logins())
    }

    /** What's left of the screen offers no Wi-Fi settings, and asks nobody for anything. */
    @Test fun deniedTryAgainIsOverOnceItIsLeft() = denied { activity ->
        fun nothingOpened(why: String) {
            assertNull(why, shadowOf(activity).nextStartedActivity)
            assertTrue(why, (MainActivity::class.java.getDeclaredField("settingsOverlay").apply { isAccessible = true }.get(activity) as dev.glassworks.settings.KioskSettingsOverlay?)?.isShowing != true)
        }
        val again = button(activity, "Try again")
        tap(activity, SWITCH)
        again.performClick()
        later(100)
        nothingOpened("after Use another account")
        assertEquals(1, asked.get())
        @Suppress("DEPRECATION") activity.onBackPressed()
        later(3_000)
        // And as the account is allowed again.
        answer = ALLOWED
        val before = asked.get()
        val (retry, switch) = button(activity, "Try again") to button(activity, SWITCH)
        val login = logins()
        retry.performClick()
        // The screen hasn't heard of it: that's still to come on the main thread.
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (HaAuth.accessDenied != null && System.nanoTime() < end) Thread.sleep(2)
        assertNull("allowed", HaAuth.accessDenied)
        retry.performClick()
        switch.performClick()
        later(200)
        nothingOpened("as it's allowed again")
        assertEquals("no login page either", login, logins())
        assertEquals(before + 1, asked.get())
    }

    /** Each of them counts toward Home Assistant's IP ban. */
    @Test fun deniedDoubleTapOnTryAgainAsksOnce() = denied { activity ->
        repeat(3) {
            tap(activity, "Try again")
            tokensAnswered()
        }
        assertEquals(2, asked.get())
        later(1_000)
        tap(activity, "Try again")
        tokensAnswered()
        assertEquals("a second later it's another try", 3, asked.get())
    }

    /** A tap on a screen whose activity is gone asks for nothing, and doesn't use up the next one's. */
    @Test fun deniedTryAgainOnAnActivityThatsGoneLeavesNothingBehind() = denied { activity ->
        val again = button(activity, "Try again")
        controller!!.pause().stop().destroy()
        controller = null
        again.performClick()
        tokensAnswered()
        assertEquals(1, asked.get())
        assertTrue("the next screen's button works", HaAuth.retryNow())
    }

    private class Lies(context: Context) : android.view.View(context), dev.glassworks.IdleInterruption, dev.glassworks.CoversScreen {
        override var interruptsIdle = false
        override var coversScreen = false
    }

    private class Shards : dev.glassworks.PanelExtensions.Layer {
        override var screensaverShowing = false
        override var coversScreen = false
        override var urgentShowing = false
        override fun bindIdle(prefs: KioskPrefs) {}
        override fun pause() {}
        override fun dismiss() {}
        override fun consume(action: Int) = false
        override fun back() = false
        override fun languageChanged() {}
        override fun detach() {}
    }

    /** Assist, a call, a doorbell's card, a timer or a shard may have the focus as the refusal comes: it leaves it there. */
    @Test fun deniedKnowsWhatLiesOverIt() = denied { activity ->
        fun field(name: String) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
        val screen = field("loadingOverlay").get(activity) as dev.glassworks.setup.LoadingOverlay
        val pane = Lies(activity)
        val shards = Shards()
        val (panes, own) = field("overlays").get(activity) to field("extensionLayer").get(activity)
        field("overlays").set(activity, listOf(object : PaneOverlay {
            override val view = pane
            override val layoutParams = android.widget.FrameLayout.LayoutParams(1, 1)
        }))
        field("extensionLayer").set(activity, shards)
        try {
            val all = mapOf<String, (Boolean) -> Unit>(
                "Assist, a video" to { pane.coversScreen = it }, "a notification, a timer" to { pane.interruptsIdle = it },
                "a small call" to { shards.urgentShowing = it }, "a shard's screen" to { shards.coversScreen = it }, "the screensaver" to { shards.screensaverShowing = it },
            )
            for ((what, shows) in all) {
                assertFalse("before $what", screen.covered())
                shows(true)
                assertTrue(what, screen.covered())
                shows(false)
            }
            assertFalse(screen.covered())
        } finally {
            field("overlays").set(activity, panes)
            field("extensionLayer").set(activity, own)
        }
    }

    @Test fun deniedFollowsTheLanguage() = denied { activity ->
        try {
            dev.glassworks.i18n.Language.setProfile("de")
            later(1_000)
            val texts = visibleTexts(activity).map { it.text.toString() }
            for (words in listOf(HaAuth.deniedTitle(), HaAuth.deniedMessage("User is not active"), HaAuth.deniedRetry(), HaAuth.deniedSwitchAccount())) assertTrue("$words: $texts", words in texts)
            assertFalse("$texts", "Not allowed" in texts)
        } finally {
            dev.glassworks.i18n.Language.reset()
        }
    }

    @Test fun deniedLetsTheScreenSleep() = denied {
        val stays = dev.glassworks.screen.ScreenPolicy::class.java.getDeclaredField("stays").apply { isAccessible = true }.get(app.glassworks.screen) as Set<*>
        assertFalse("on without a presence sensor: $stays", dev.glassworks.screen.ScreenReason.NOT_READY in stays)
    }

    @Test fun deniedSwitchLeftAloneEndsAfterThreeMinutes() = denied { activity ->
        switching(activity)
        later(2 * 60_000L)
        val touch = android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, 10f, 10f, 0)
        activity.dispatchTouchEvent(touch)
        touch.recycle()
        later(2 * 60_000L)
        assertFalse("touched two minutes ago", notAllowed(activity))
        fallback.opens.last().host.onTyped() // the keyboard on the screen: no touch and no key reaches the activity
        later(2 * 60_000L)
        assertFalse("typed two minutes ago", notAllowed(activity))
        later(61_000)
        back(activity, "three minutes")
    }

    @Test fun deniedSwitchGoesOnBehindAnotherApp() = denied { activity ->
        switching(activity)
        controller!!.pause().stop()
        later(60_000)
        controller!!.restart().resume()
        later(1_000)
        assertFalse("back from a password manager", notAllowed(activity))
        assertTrue(atLogin())
        // Left there for good, it ends, and nobody is asked while nobody looks.
        controller!!.pause().stop()
        val before = asked.get()
        repeat(60) {
            later(60_000)
            newNetwork(activity)
        }
        assertEquals("no tries in the background, whatever the Wi-Fi does", before, asked.get())
        controller!!.restart().resume()
        back(activity, "an hour later")
    }

    @Test fun deniedSwitchEndsAsTheScreenGoesOff() = denied { activity ->
        switching(activity)
        app.sendBroadcast(android.content.Intent(android.content.Intent.ACTION_SCREEN_OFF))
        back(activity, "screen off")
    }

    @Test fun deniedSwitchEndsWithTheHomeKey() = denied { activity ->
        switching(activity)
        controller!!.newIntent(android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME))
        back(activity, "Home key")
    }

    @Test fun deniedSwitchEndsWhenTheAccountIsAllowedAgain() = denied { activity ->
        switching(activity)
        answer = ALLOWED
        assertTrue(HaAuth.retryNow())
        HaAuth.accessToken(force = true) {}
        val vitro = vitroViewOf(pageOf(activity))
        awaitMain("the dashboard") { HaAuth.accessDenied == null && vitro.dashboard != null && vitro.contentHost.childCount > 0 }
        assertEquals(kept, prefs.auth)
    }

    @Test fun deniedSwitchAsksForThePin() = denied { activity ->
        // The fixture's address isn't one on this network, which the panel itself wants before it takes a PIN.
        assertNull(dev.glassworks.settings.PinLock(app.getSharedPreferences("kiosk", Context.MODE_PRIVATE), home = { prefs.haBase }).set("1234"))
        fun keypad() = (MainActivity::class.java.getDeclaredField("settingsOverlay").apply { isAccessible = true }.get(activity) as dev.glassworks.settings.KioskSettingsOverlay?)
        fun enter() = listOf(android.view.KeyEvent.KEYCODE_1, android.view.KeyEvent.KEYCODE_2, android.view.KeyEvent.KEYCODE_3, android.view.KeyEvent.KEYCODE_4, android.view.KeyEvent.KEYCODE_ENTER)
            .forEach { keypad()!!.onKeyDown(it, android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, it)) }
        tap(activity, SWITCH)
        assertTrue("the keypad", keypad()?.isShowing == true)
        assertFalse("no login page before the PIN", atLogin())
        @Suppress("DEPRECATION") activity.onBackPressed()
        later(500)
        assertFalse(keypad()!!.isShowing)
        assertFalse("nor after Back", atLogin())
        tap(activity, SWITCH)
        enter()
        awaitMain("the login page, and no menu") { atLogin() && !keypad()!!.isShowing }
    }

    @Test fun deniedNewSignInReplacesTheKeptOneAndLoadsOnce() = denied { activity ->
        switching(activity)
        val connections = server.connectUrls.size
        signsIn()
        val vitro = vitroViewOf(pageOf(activity))
        awaitMain("the new account's dashboard") { prefs.auth?.refreshToken == "rt-new" && vitro.dashboard != null && vitro.contentHost.childCount > 0 }
        later(2_000)
        assertEquals("one load", connections + 1, server.connectUrls.size)
        assertEquals("the replaced sign-in is revoked, and only that: $revoked", listOf(true), revoked.map { "rt-kept" in it })
        assertFalse(notAllowed(activity))
    }

    private var networks = 100

    /** Another network comes up, as the watch of the denied screen hears it. */
    private fun newNetwork(activity: MainActivity) {
        val watch = MainActivity::class.java.getDeclaredField("deniedNetCallback").apply { isAccessible = true }.get(activity) as android.net.ConnectivityManager.NetworkCallback?
        watch?.onAvailable(org.robolectric.shadows.ShadowNetwork.newInstance(networks++))
        idle()
        tokensAnswered()
    }

    @Test fun deniedAsksOnANewNetworkInFront() = denied { activity ->
        newNetwork(activity)
        assertEquals(2, asked.get())
    }

    /** The three minutes run out as Home Assistant sends the page back with a code, and that code is no good. */
    @Test fun deniedComesBackWhenTheSignInFailsAfterTheSwitchEnded() = denied { activity ->
        switching(activity)
        codeAnswer = 400 to """{"error":"invalid_request","error_description":"Invalid code"}"""
        signsIn() // the trade is posted, and hasn't begun
        MainActivity::class.java.getDeclaredMethod("cancelAccountSwitch").apply { isAccessible = true }.invoke(activity)
        idle()
        assertTrue("on its way: ${loadingOverlayOf(activity).lineText}", loadingOverlayOf(activity).isShowing)
        later(2_000)
        awaitMain("Not allowed, and not Connecting for good: ${loadingOverlayOf(activity).state}") { idleFor(500); notAllowed(activity) }
        back(activity, "the code was refused")
    }

    @Test fun deniedNoLoginPageUnderneathWhenItEndedMeanwhile() = denied { activity ->
        switching(activity)
        app.sendBroadcast(android.content.Intent(android.content.Intent.ACTION_SCREEN_OFF))
        later(1_000)
        val before = fallback.pages.sumOf { it.loads.size }
        val around = MainActivity::class.java.getDeclaredField("pageAround").apply { isAccessible = true }.get(activity)
        around.javaClass.getMethod("signInFailed", String::class.java).apply { isAccessible = true }.invoke(around, "$base/auth/authorize?late")
        assertEquals("the sign-in that failed too late", before, fallback.pages.sumOf { it.loads.size })
        back(activity, "still")
    }

    @Test fun refusedClientIdIsNotAllowedToo() {
        answer = 400 to """{"error":"invalid_request","error_description":"Invalid client id"}"""
        denied { activity ->
            assertTrue(visibleTexts(activity).any { "Invalid client id" in it.text })
            assertEquals(kept, prefs.auth)
            for (next in listOf(5 * 60_000L, 30 * 60_000L, 2 * 60 * 60_000L)) later(next)
            assertEquals("the same three tries", 4, asked.get())
        }
    }

    @Test fun deniedHomeAssistantMovedAndItsLoginPageShows() {
        val web = RecordingEngine(paints = false)
        denied(web) { activity ->
            val moved = "http://192.0.2.99:8123"
            prefs.setHaUrl(moved, "manual")
            prefs.urlSetting = "$moved/lovelace/0"
            assertTrue(HaAuth.movedAway)
            MainActivity::class.java.getDeclaredMethod("onUsePanelLogin").apply { isAccessible = true }.invoke(activity) // "Sign in on this panel"
            idle()
            val page = web.pages.last()
            assertTrue("its login page: ${page.loads}", page.loads.last().startsWith("$moved/auth/authorize?"))
            val port = object : dev.glassworks.engine.PagePort {
                override val url = page.loads.last()
                override val topLevel = true
                override fun post(message: org.json.JSONObject) = Unit
            }
            web.opens.last().host.onConnect(port)
            web.opens.last().host.onPortMessage(port, org.json.JSONObject().put("type", "ready").put("signInPage", true))
            later(2_000)
            assertFalse("nothing over it", loadingOverlayOf(activity).isShowing)
        }
    }

    private companion object {
        const val SWITCH = "Use another account"
        val NOT_ACTIVE = 403 to """{"error":"access_denied","error_description":"User is not active"}"""
        val ALLOWED = 200 to """{"access_token":"tok-kept","expires_in":1800}"""
        val NO_ANSWER = -1 to ""
    }
}
