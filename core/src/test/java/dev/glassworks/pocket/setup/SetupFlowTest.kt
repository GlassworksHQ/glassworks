/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket.setup

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import dev.glassworks.AdminReceiver
import dev.glassworks.AppComponents
import dev.glassworks.AppParts
import dev.glassworks.GlassworksApp
import dev.glassworks.GlassworksRuntime
import dev.glassworks.KioskPrefs
import dev.glassworks.KioskService
import dev.glassworks.MainActivity
import dev.glassworks.OverlayHost
import dev.glassworks.auth.HaAuth
import dev.glassworks.auth.HaTokenClient
import dev.glassworks.auth.HttpPoster
import dev.glassworks.auth.OAuth
import dev.glassworks.auth.SignInServer
import dev.glassworks.auth.StoredAuth
import dev.glassworks.device.DeviceHost
import dev.glassworks.engine.Engine
import dev.glassworks.engine.EngineSettings
import dev.glassworks.engine.Page
import dev.glassworks.engine.PageHost
import dev.glassworks.frame.GenericAndroid
import dev.glassworks.manage.ManagePage
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneDefinition
import dev.glassworks.platform.AppBuild
import dev.glassworks.pocket.FirstRun
import dev.glassworks.pocket.PocketActivity
import dev.glassworks.pocket.PocketMode
import dev.glassworks.pocket.PocketParts
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Inter
import dev.glassworks.update.ReleaseLine
import dev.glassworks.update.UpdateInstallReceiver
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import java.net.URI
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** An app that can be Glassworks Pocket, with a browser that only notes what it's told to load. */
class SetupFlowApp : Application(), GlassworksApp {
    override val pocket = PocketParts(PocketActivity::class.java, panelEntry = "dev.glassworks.Panel", pocketEntry = "dev.glassworks.Pocket")
    override val glassworks: GlassworksRuntime by lazy {
        GlassworksRuntime(GenericAndroid(this), AppBuild("1.3.0", 10300, debug = true), NotingEngine, Parts(), releases = ReleaseLine.GENERIC_ANDROID)
    }

    object NotingEngine : Engine {
        val loads = CopyOnWriteArrayList<String>()
        lateinit var host: PageHost
        override val started: EngineSettings? = null
        override fun isContentProcess(processName: String) = false
        override fun open(activity: Activity, host: PageHost, background: Int): Page {
            this.host = host
            return object : Page {
                override val view = View(activity)
                override fun load(url: String) { loads += url }
                override fun reload() = Unit
                override fun goBack() = Unit
                override fun restart() = Unit
                override fun post(message: JSONObject) = Unit
            }
        }
    }

    private inner class Parts : AppParts {
        override val pocket = this@SetupFlowApp.pocket
        override val components = AppComponents(MainActivity::class.java, KioskService::class.java, AdminReceiver::class.java, UpdateInstallReceiver::class.java)
        override fun paneDefinitions(context: Context, runtime: GlassworksRuntime, frameDefinitions: List<PaneDefinition>) = emptyList<PaneDefinition>()
        override fun devicePanes(runtime: GlassworksRuntime, host: DeviceHost): List<Pane> = error("no panel here")
        override fun overlays(runtime: GlassworksRuntime, host: OverlayHost) = error("no panel here")
        override fun paneFile(context: Context, namespace: String): SharedPreferences = error("no panel here")
        override fun managePage(context: Context, runtime: GlassworksRuntime, signIn: SignInServer, tokens: HaTokenClient, prefs: KioskPrefs): ManagePage = error("no panel here")
    }
}

/** From the home to the dashboard with the real activity, against made-up Home Assistants: what comes twice, late, or while nobody looks. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = SetupFlowApp::class, qualifiers = "w360dp-h740dp-xhdpi")
class SetupFlowTest {
    private val app = RuntimeEnvironment.getApplication() as SetupFlowApp
    private val engine = SetupFlowApp.NotingEngine
    private val three = "http://192.168.1.20:8123"
    private val one = "http://192.168.1.21:8123"
    private val ended = LinkedBlockingQueue<StoredAuth>()
    private val realRevoke = SetupHome.revoke
    private val realHttp = PocketSetupActivity.http
    private val realConnect = PocketSetupActivity.connect

    /** The exchange of a code for a sign-in waits here while it's closed. */
    private var exchange = CountDownLatch(0)
    private val exchanged = ConcurrentHashMap<String, Int>()
    private lateinit var controller: ActivityController<PocketSetupActivity>
    private val activity get() = controller.get()

    private val http = object : HttpPoster {
        override fun get(url: String, maxBytes: Int) = 200 to """{"name":"Home Assistant"}"""
        override fun postForm(url: String, body: String): Pair<Int, String> {
            val base = url.removeSuffix("/auth/token")
            if ("grant_type=authorization_code" !in body) return 200 to """{"access_token":"made-up","expires_in":1800,"token_type":"Bearer"}"""
            exchanged.merge(base, 1, Int::plus)
            exchange.await(20, TimeUnit.SECONDS)
            return 200 to """{"access_token":"made-up","refresh_token":"made-up-refresh","expires_in":1800,"token_type":"Bearer"}"""
        }
    }

    private fun answers(vararg dashboards: String) = HaAnswers(mapOf(
        "auth/current_user" to JSONObject().put("name", "Alex Example"),
        "get_config" to JSONObject().put("location_name", "Maple Street"),
        "frontend/get_user_data core" to JSONObject().put("value", JSONObject().put("default_panel", dashboards.first())),
        "get_panels" to JSONObject().apply { dashboards.forEach { put(it, JSONObject().put("title", it).put("component_name", "lovelace")) } },
    ))

    @Before fun setUp() {
        val font = RepoFiles.inModule("src/main/res/font/inter.ttf")
        Inter.load = { font.readBytes() }
        shadowOf(app.packageManager).run {
            setSystemFeature(PackageManager.FEATURE_TOUCHSCREEN, true)
            for (name in listOf(app.pocket.panelEntry, app.pocket.pocketEntry)) addActivityIfNotPresent(ComponentName(app.packageName, name))
        }
        HaAuth.init(app)
        HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(HaAuth, KioskPrefs(app)) // kept for the process
        engine.loads.clear()
        PocketSetupActivity.http = { http }
        PocketSetupActivity.connect = { url -> if ("192.168.1.21" in url) answers("cabin") else answers("main", "upstairs", "energy") }
        SetupHome.revoke = { ended += it }
        animated = false
    }

    @After fun tearDown() {
        exchange.countDown()
        animated = false
        runCatching { controller.pause().stop().destroy() }
        PocketSetupActivity.takeCurtain(app)
        PocketSetupActivity.http = realHttp
        PocketSetupActivity.connect = realConnect
        SetupHome.revoke = realRevoke
        KioskPrefs(app).auth = null
    }

    // ---- hands

    /** Animations run, frame by frame, instead of being off. */
    private var animated = false
        set(v) {
            field = v
            Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, if (v) 1f else 0f)
            ShadowChoreographer.setPaused(v)
            if (v) ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        }
    private fun idle(ms: Long = 50) = shadowOf(Looper.getMainLooper()).run {
        if (animated) repeat((ms / 16 + 1).toInt()) { idleFor(Duration.ofMillis(16)) } else idleFor(Duration.ofMillis(ms))
    }
    private fun views(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } }.orEmpty())
    private fun texts() = views(activity.window.decorView).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }

    /** Other threads answer too: lets them, without running the clock past what someone would have seen. */
    private fun until(what: String, ms: Long = 20, yes: () -> Boolean) {
        repeat(400) { if (yes()) return; Thread.sleep(5); idle(ms) }
        throw AssertionError("$what never came: ${texts()}")
    }
    private fun see(text: String) = until(text) { text in texts() }
    private fun tap(text: String) {
        val v = views(activity.window.decorView).filterIsInstance<TextView>().last { it.isShown && it.text.toString() == text }
        assertTrue(text, generateSequence<View>(v) { it.parent as? View }.first { it.hasOnClickListeners() }.performClick())
        idle()
    }
    @Suppress("DEPRECATION") private fun back() { activity.onBackPressed(); idle() }
    private fun started() = generateSequence { shadowOf(app).nextStartedActivity }.map { it.component?.className ?: it.dataString }.toList()

    /** On a phone where Pocket was picked: no home answers on the network, so its address is typed. */
    private fun open() {
        assertTrue(FirstRun.open(app))
        FirstRun.pickPocket(app, true)
        controller = Robolectric.buildActivity(PocketSetupActivity::class.java, Intent(app, PocketSetupActivity::class.java))
        controller.get().setTheme(android.R.style.Theme_Material_NoActionBar)
        controller.setup()
    }
    private fun type(address: String) {
        until("the address field", ms = 500) { "Where's your home?" in texts() }
        views(activity.window.decorView).filterIsInstance<EditText>().last { it.isShown }.setText(address)
        val before = engine.loads.size
        tap("Continue")
        until("the login page") { engine.loads.size > before }
    }
    private fun callback(at: String): String {
        val login = engine.loads.last { it.startsWith("$at/auth/authorize") }
        return "$at/glassworks/callback?code=made-up&state=${OAuth.enc(OAuth.parseQuery(URI(login).rawQuery).getValue("state"))}"
    }
    private fun logIn(at: String) { assertEquals("about:blank", engine.host.redirect(callback(at))); idle() }

    // ---- the sign-in

    @Test fun signingInLeadsToTheDashboards() {
        open(); type(three); logIn(three)
        see("Hi, Alex")
        see("Which one opens first?")
        assertEquals("made-up-refresh", KioskPrefs(app).auth?.refreshToken)
        assertTrue("still a fresh install", FirstRun.open(app))
        tap("Open main")
        assertEquals(listOf(PocketActivity::class.java.name), started())
        assertTrue(PocketMode.on(app))
        assertEquals("$three/main", KioskPrefs(app).url)
    }

    @Test fun theSameCallbackTwiceIsOneSignIn() {
        exchange = CountDownLatch(1)
        open(); type(three)
        val back = callback(three)
        engine.host.redirect(back); idle()
        engine.host.redirect(back); idle()
        until("the exchange") { exchanged[three] == 1 }
        exchange.countDown()
        see("Hi, Alex")
        idle(500)
        assertEquals(1, exchanged[three])
        assertFalse("That sign-in didn't work." in texts())
        assertTrue("nothing to end", ended.isEmpty())
    }

    @Test fun aSignInNobodyWaitsForAnyMoreIsEnded() {
        exchange = CountDownLatch(1)
        open(); type(three); logIn(three)
        until("the exchange") { exchanged[three] == 1 }
        back()
        assertTrue("Where's your home?" in texts())
        exchange.countDown()
        until("its end") { ended.isNotEmpty() }
        assertEquals("made-up-refresh", ended.poll()!!.refreshToken)
        assertNull(KioskPrefs(app).auth)
        assertTrue("Where's your home?" in texts())
    }

    @Test fun aSlowSignInNeverShowsTheEmptyPageUnderIt() {
        exchange = CountDownLatch(1)
        open(); type(three)
        engine.host.onFirstPaint(); idle()
        assertFalse("the page itself", texts().any { it.startsWith("Opening") })
        logIn(three)
        engine.host.onLocationChange("about:blank")
        engine.host.onPageStart("about:blank")
        engine.host.onFirstPaint()
        engine.host.onPageStop(true)
        idle(5_000)
        assertTrue(texts().toString(), "Signing you in…" in texts())
        engine.host.onPageStop(false)
        idle()
        assertTrue(texts().toString(), "Signing you in…" in texts())
        assertTrue("whose page it was", "192.168.1.20" in texts())
        exchange.countDown()
        see("Hi, Alex")
    }

    @Test fun theSheetSaysWhosePageItIs() {
        open(); type(three)
        val lock = { views(activity.window.decorView).filterIsInstance<SignInSheet>().single().let { s -> views(s).single { it.javaClass.simpleName == "Lock" }.visibility == View.VISIBLE } }
        assertTrue("192.168.1.20" in texts())
        assertFalse(lock())
        engine.host.onLocationChange("https://sso.example.com/login?next=1")
        assertTrue(texts().toString(), "sso.example.com" in texts())
        assertFalse("192.168.1.20" in texts())
        assertTrue(lock())
        engine.host.onLocationChange("about:blank")
        assertTrue("nothing between two pages", "sso.example.com" in texts())
        engine.host.onLocationChange("$three/auth/authorize")
        assertTrue("192.168.1.20" in texts())
        assertFalse(lock())

        shadowOf(app.packageManager).run {
            val browser = ComponentName("org.example.browser", "Main")
            addActivityIfNotPresent(browser)
            addIntentFilterForActivity(browser, android.content.IntentFilter(Intent.ACTION_VIEW).apply { addCategory(Intent.CATEGORY_DEFAULT); addDataScheme("https") })
        }
        assertTrue("a new window is the phone's browser's", engine.host.opensWindow("https://www.home-assistant.io/docs/locked_out/"))
        assertEquals(listOf("https://www.home-assistant.io/docs/locked_out/"), started())
        assertFalse(engine.host.opensWindow("javascript:alert(1)"))
        assertEquals(emptyList<String?>(), started())
    }

    // ---- another home

    @Test fun aSecondHomeWithFewerDashboardsOpensItsOwn() {
        open(); type(three); logIn(three)
        see("Which one opens first?")
        views(activity.window.decorView).filterIsInstance<CardRow>().last().card(2).performClick()
        idle()
        back()
        type(one); logIn(one)
        until("the dashboard", ms = 200) { FirstRun.open(app).not() }
        assertEquals("$one/cabin", KioskPrefs(app).url)
        assertEquals(listOf(PocketActivity::class.java.name), started())
        assertEquals("the first home's sign-in", three, ended.poll(5, TimeUnit.SECONDS)?.haBase)
    }

    // ---- nobody looks

    @Test fun leavingAtHelloWaitsForSomeoneToComeBack() = leaveAnd(one) { see("Hi, Alex") }

    @Test fun leavingWhileItUnfoldsWaitsToo() {
        animated = true
        leaveAnd(three) {
            until("the dashboards", ms = 100) { "Which one opens first?" in texts() }
            idle(1_000)
            tap("Open main")
            idle(500)
            assertEquals("still on its way", emptyList<String?>(), started())
        }
    }

    private fun leaveAnd(at: String, upTo: () -> Unit) {
        open(); type(at); logIn(at)
        upTo()
        controller.pause().stop()
        idle(20_000)
        assertEquals("Android would refuse it", emptyList<String?>(), started())
        assertTrue("and nothing says it's done", FirstRun.open(app))
        controller.restart().resume()
        until("the dashboard", ms = 200) { !FirstRun.open(app) }
        assertEquals(listOf(PocketActivity::class.java.name), started())
        controller.pause().stop()
        assertTrue("covered, it leaves", activity.isFinishing)
    }

    @Test fun aSearchThatEndedStartsAgain() {
        // Nothing answers either time; the second one has to ask at all.
        assertTrue(FirstRun.open(app))
        controller = Robolectric.buildActivity(PocketSetupActivity::class.java, Intent(app, PocketSetupActivity::class.java))
        controller.get().setTheme(android.R.style.Theme_Material_NoActionBar)
        controller.setup()
        val search = PocketSetupActivity::class.java.getDeclaredField("search").apply { isAccessible = true }
        val first = search.get(activity) as dev.glassworks.discovery.HaDiscovery
        val browse = dev.glassworks.discovery.HaDiscovery::class.java.getDeclaredField("browse").apply { isAccessible = true }
        until("the search") { browse.get(first) != null }
        dev.glassworks.discovery.HaDiscovery::class.java.getDeclaredMethod("stopBrowse").apply { isAccessible = true }.invoke(first) // its minute is over
        tap("Glassworks Pocket")
        until("another one", ms = 5) { browse.get(search.get(activity)) != null }
    }
}
