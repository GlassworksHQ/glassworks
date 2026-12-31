/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import android.view.MotionEvent
import android.view.ViewGroup
import dev.glassworks.KioskPrefs
import dev.glassworks.MainActivity
import dev.glassworks.auth.HaAuth
import dev.glassworks.auth.HttpPoster
import dev.glassworks.auth.StoredAuth
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.setup.SetupPrefs
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.time.Duration

/**
 * A panel set to Default through the real [MainActivity] and [VitroEngine]: where the Home key and the return when idle
 * lead once the default dashboard was changed in Home Assistant while the page is open (#5594).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = MainActivitySignInApp::class, qualifiers = "w800dp-h480dp-mdpi")
class MainActivityDefaultDashboardTest {
    @get:Rule val mainThread = MainThreadChecks()
    @get:Rule val noFrontendFetch = NoHaFrontendFetch()
    @get:Rule val lockOrder = LockOrderChecks()

    private val base = FakeHaServer.BASE
    private val server = FakeHaServer().apply {
        acceptedTokens = setOf(WarmStartTest.TOKEN)
        haConfig.put("state", "RUNNING")
        otherPanels = mapOf("home" to "home")
        dashboards = JSONArray("""[{"url_path": "wall-test", "title": "Wall"}, {"url_path": "other-dash", "title": "Other"}]""")
        fun view(path: String) = """{"path": "$path", "cards": [{"type": "markdown", "content": "$path"}]}"""
        dashboardConfigs = mapOf(
            "wall-test" to JSONObject("""{"title": "Wall", "views": [${view("living")}, ${view("kitchen")}]}"""),
            "other-dash" to JSONObject("""{"title": "Other", "views": [${view("first")}, ${view("second")}]}"""),
        )
        userData["core"] = JSONObject().put("default_panel", "wall-test")
        systemData["home"] = JSONObject().put("welcome_banner_dismissed", true)
    }
    private val httpField = HaAuth::class.java.getDeclaredField("http").apply { isAccessible = true }
    private lateinit var realHttp: HttpPoster
    private var realDashboards: ((String, String) -> List<dev.glassworks.dashboard.Dashboard>?)? = null
    private lateinit var app: MainActivitySignInApp
    private lateinit var controller: ActivityController<MainActivity>
    private var engine: VitroEngine? = null

    @Before fun setUp() {
        app = RuntimeEnvironment.getApplication() as MainActivitySignInApp
        realHttp = httpField.get(HaAuth) as HttpPoster
        realDashboards = HaAuth.dashboardClient
        HaAuth.dashboardClient = { _, _ -> null }
        httpField.set(HaAuth, object : HttpPoster {
            override fun postForm(url: String, body: String) = 200 to """{"access_token":"${WarmStartTest.TOKEN}","expires_in":1800}"""
            override fun get(url: String, maxBytes: Int) = -1 to ""
        })
        val prefs = KioskPrefs(app)
        prefs.setHaUrl(base, "mdns")
        prefs.urlSetting = KioskPrefs.AUTO
        prefs.haSeen = true
        prefs.vitroEnabled = true
        prefs.returnToDashboardOnIdle = true
        // Set up and online, or the setup screen comes over the dashboard after a while.
        SetupPrefs(app).apply { thisDeviceAnswered = true; dashboardAnswered = true; extrasAnswered = true }
        val cm = app.getSystemService(ConnectivityManager::class.java)
        cm.activeNetwork?.let { net ->
            shadowOf(cm).setNetworkCapabilities(net, ShadowNetworkCapabilities.newInstance().also {
                shadowOf(it).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                shadowOf(it).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            })
        }
        HaAuth.init(app)
        HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(HaAuth, prefs)
        prefs.auth = StoredAuth(base, "http://192.0.2.20:8099/", "rt-A")
        HaAuth.signInStored("initial")
        MainActivitySignInApp.engineProvider = {
            VitroEngine(
                fallback = RecordingEngine(),
                settings = { EngineSettings(secureHosts = listOf("192.0.2.10"), zoom = 1f, remoteDebugging = false, dashboard = "$base/") },
                enabled = { true }, tokenProvider = HaToken.panel, socketFactory = server::connect, testDashboard = { null },
            ).also { engine = it }
        }
        controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        at("wall-test/living")
        after(1_000)
    }

    @After fun tearDown() {
        runCatching { controller.pause().stop().destroy() }
        runCatching { engine?.islandServer?.stop() }
        httpField.set(HaAuth, realHttp)
        HaAuth.dashboardClient = realDashboards
        server.shutdown()
    }

    private fun field(name: String): Any? = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(controller.get())
    private val page get() = field("page") as Page
    private val location get() = field("currentUrl") as String?
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun after(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun settle() = repeat(20) { idle(); Thread.sleep(10) }

    private fun at(path: String) = awaitCondition(path, tick = { idle() }) {
        location.orEmpty().substringBefore('?') == "$base/$path" && ((page.view as ViewGroup).getChildAt(0) as VitroView).currentViewBuilt
    }

    /** Neither does anything under the setup screen, where the tests below would pass for nothing. */
    private fun nothingOver() = assertNotNull("the dashboard is in front",
        MainActivity::class.java.getDeclaredMethod("homeTarget").apply { isAccessible = true }.invoke(controller.get()))

    private fun home() {
        nothingOver()
        controller.newIntent(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
    }

    private fun idleReturn() {
        nothingOver()
        app.glassworks.screen.onIdleTimeout!!()
    }

    /** The default changes under the hands of somebody at the first view, who keeps it. */
    private fun changedWhileInUse() {
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) page.view.dispatchTouchEvent(MotionEvent.obtain(0, 0, action, 5f, 5f, 0))
        server.pushDefaultPanel("user", "other-dash")
        settle()
        after(1_000)
        at("wall-test/living")
    }

    /** Whether [what] opened the panel's dashboard, the same one again too, which asks Home Assistant for nothing. */
    private fun opens(what: () -> Unit): Boolean {
        after(1_000)
        val before = field("dashboardLoadAt")
        what()
        settle()
        return field("dashboardLoadAt") != before
    }

    @Test fun theHomeKeyOpensTheNewDefault() {
        changedWhileInUse()
        home()
        at("other-dash/first")
        assertFalse("then it's there", opens(::home))
    }

    @Test fun theReturnWhenIdleOpensTheNewDefault() {
        changedWhileInUse()
        idleReturn()
        at("other-dash/first")
        assertFalse("then it's there", opens(::idleReturn))
    }

    /** The page went to the new default by itself: it's on its first view, with nowhere to return to. */
    @Test fun aPageThatFollowedByItselfIsNotOpenedAgain() {
        after(RootPanel.ALONE_MS)
        server.pushDefaultPanel("user", "other-dash")
        at("other-dash/first")
        assertFalse("the return when idle", opens(::idleReturn))
        assertFalse("the Home key", opens(::home))
        page.load("$base/other-dash/second")
        at("other-dash/second")
        idleReturn()
        at("other-dash/first")
    }

    /** An integration reloads, and its dashboard is gone for a while: that's no reason to leave it. */
    @Test fun aDefaultThatIsOnlyGoneIsNotLeft() {
        val all = server.dashboards
        server.dashboards = JSONArray("""[{"url_path": "other-dash", "title": "Other"}]""")
        server.pushPanelsUpdated()
        settle()
        assertFalse(opens(::idleReturn))
        assertFalse(opens(::home))
        at("wall-test/living")
        server.dashboards = all
    }

    @Test fun withoutAChangeBothStayAsTheyWere() {
        assertFalse(opens(::idleReturn))
        assertFalse(opens(::home))
        page.load("$base/wall-test/kitchen")
        at("wall-test/kitchen")
        assertFalse("Home accepts any view of it", opens(::home))
        idleReturn()
        at("wall-test/living")
    }
}
