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

    private val base = FakeHaServer.BASE
    private val living = "$base/wall-test/living"
    private val fallback = RecordingEngine()
    private val server = FakeHaServer()
    private lateinit var realHttp: HttpPoster
    private lateinit var realDashboards: (String, String) -> List<dev.glassworks.dashboard.Dashboard>?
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
        prefs.vitroEnabled = true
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

    @Test fun accessDeniedShowsNotAllowedOverlayWithoutDeletingSignInAndRecoversOnRetry() {
        val authA = StoredAuth(base, "http://192.0.2.20:8099/", "refresh-A")
        val deny = java.util.concurrent.atomic.AtomicBoolean(false)
        setHaHttp(object : HttpPoster {
            override fun postForm(url: String, body: String): Pair<Int, String> = when {
                url.endsWith("/auth/revoke") -> 200 to ""
                deny.get() -> 403 to """{"error":"access_denied","error_description":"User is not active"}"""
                else -> 200 to """{"access_token":"tok-A","expires_in":1800,"token_type":"Bearer"}"""
            }
            override fun get(url: String, maxBytes: Int) = -1 to ""
        })
        server.acceptedTokens = setOf("tok-A")
        prefs.auth = authA
        HaAuth.signInStored("initial")

        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().also { controller = it }.get()
        val p = pageOf(activity)
        val vv = vitroViewOf(p)
        val deniedField = MainActivity::class.java.getDeclaredField("deniedShown").apply { isAccessible = true }
        awaitMain("dashboard ready") { vv.dashboard != null && vv.contentHost.childCount > 0 }

        // HA responds 403 access_denied: clears dashboard, keeps sign-in, shows "Not allowed" overlay (no /auth/authorize).
        deny.set(true)
        val deniedDone = CountDownLatch(1)
        HaAuth.accessToken(force = true) { deniedDone.countDown() }
        assertTrue(deniedDone.await(5, TimeUnit.SECONDS))
        awaitMain("dashboard cleared and denied overlay shown") {
            vv.dashboard == null && HaAuth.accessDenied == "User is not active" && deniedField.getBoolean(activity)
        }
        assertTrue("stored sign-in kept on 403", HaAuth.signedIn)
        assertTrue("no /auth/authorize opened in fallback", fallback.pages.none { page -> page.loads.any { "/auth/authorize" in it } })

        // Account re-enabled + network change / retry: overlay clears and dashboard reloads.
        deny.set(false)
        HaAuth.onNetworkChanged()
        val probeMethod = MainActivity::class.java.getDeclaredMethod("probeDenied").apply { isAccessible = true }
        probeMethod.invoke(activity)
        awaitMain("dashboard restored after recovery") {
            HaAuth.accessDenied == null && !deniedField.getBoolean(activity) && vv.dashboard != null && vv.contentHost.childCount > 0
        }
    }
}
