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
import dev.glassworks.OpenDecoders
import dev.glassworks.KioskService
import dev.glassworks.MainActivity
import dev.glassworks.OverlayHost
import dev.glassworks.RestartActivity
import dev.glassworks.auth.HaAuth
import dev.glassworks.auth.HaTokenClient
import dev.glassworks.auth.HttpPoster
import dev.glassworks.auth.OAuth
import dev.glassworks.auth.SignInServer
import dev.glassworks.auth.StoredAuth
import dev.glassworks.device.DeviceHost
import dev.glassworks.discovery.HaDiscovery
import dev.glassworks.discovery.NoHome
import dev.glassworks.engine.Drawing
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
import dev.glassworks.pocket.HomeConnection
import dev.glassworks.pocket.HomeNetwork
import dev.glassworks.pocket.PocketActivity
import dev.glassworks.pocket.PocketMode
import dev.glassworks.pocket.PocketParts
import dev.glassworks.welcome.WelcomeSeen
import dev.glassworks.testing.FreshFrames
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Inter
import dev.glassworks.ui.Uplight
import dev.glassworks.setup.SetupTimes
import dev.glassworks.update.ReleaseLine
import dev.glassworks.update.UpdateInstallReceiver
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
import org.robolectric.shadows.ShadowChoreographer
import java.io.IOException
import java.net.URI
import java.net.UnknownHostException
import java.security.cert.CertificateException
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException

/** An app that can be Glassworks Pocket, with a browser that only notes what it's told to load. */
class SetupFlowApp : Application(), GlassworksApp {
    override val pocket = PocketParts(PocketActivity::class.java, panelEntry = "dev.glassworks.Panel", pocketEntry = "dev.glassworks.Pocket")
    override val glassworks: GlassworksRuntime by lazy {
        GlassworksRuntime(GenericAndroid(this), AppBuild("1.3.0", 10300, debug = true), NotingEngine, Parts(), releases = ReleaseLine.GENERIC_ANDROID)
    }

    object NotingEngine : Engine {
        val loads = CopyOnWriteArrayList<String>()
        lateinit var host: PageHost

        /** The hosts of the pages that are open. */
        val pages = CopyOnWriteArrayList<PageHost>()
        override var started: EngineSettings? = null

        /** The addresses it was told while it ran, and what it says to that. */
        val told = CopyOnWriteArrayList<Set<String>>()
        var takes = true
        private fun settings(context: Context) = EngineSettings(KioskPrefs(context).engineHosts(), 0f, false, KioskPrefs(context).url)
        override fun readdress(context: Context, done: (Boolean) -> Unit) {
            val now = settings(context)
            told += now.secureHosts.toSet()
            if (takes) started = now
            done(takes)
        }
        override fun isContentProcess(processName: String) = false
        override fun drawing() = Drawing(null) // Vitro's, as Pocket starts out
        override fun open(activity: Activity, host: PageHost, background: Int): Page {
            if (started == null) started = settings(activity) // once, as every engine
            this.host = host
            pages += host
            return object : Page {
                override val view = View(activity)
                override fun close() { pages -= host }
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
    @get:Rule val frames = FreshFrames()
    private val app = RuntimeEnvironment.getApplication() as SetupFlowApp
    private val engine = SetupFlowApp.NotingEngine
    private val three = "http://192.168.1.20:8123"
    private val one = "http://192.168.1.21:8123"
    private val ended = LinkedBlockingQueue<StoredAuth>()
    private val realRevoke = SetupHome.revoke
    private val realHttp = PocketSetupActivity.http
    private val realConnect = PocketSetupActivity.connect
    private lateinit var haAuth: HaAuthForATest
    private val realExit = PocketSetupActivity.exit
    private val realPocketExit = PocketActivity.exit
    private val adder = PocketSetupActivity::class.java.getDeclaredField("adder").apply { isAccessible = true }
    private val engineMade = PocketSetupActivity::class.java.getDeclaredField("engineMade").apply { isAccessible = true }
    private val declined = PocketSetupActivity::class.java.getDeclaredField("declined").apply { isAccessible = true }
    private var dashboard: ActivityController<PocketActivity>? = null

    /** How often the app ended itself to start again. The real one would end the tests, and Gradle calls that a success. */
    private var ends = 0

    /** The exchange of a code for a sign-in waits here while it's closed. */
    private var exchange = CountDownLatch(0)
    private val exchanged = ConcurrentHashMap<String, Int>()
    private lateinit var controller: ActivityController<PocketSetupActivity>
    private val activity get() = controller.get()

    /** What goes wrong at every address, while it's set. */
    @Volatile private var wrong: IOException? = null

    /** What every address answers instead of Home Assistant, while it's set. */
    @Volatile private var page: Pair<Int, String>? = null

    /** An address that's asked answers once this is open. */
    @Volatile private var asking = CountDownLatch(0)

    private val http = object : HttpPoster {
        override fun get(url: String, maxBytes: Int) = page ?: (200 to """{"name":"Home Assistant"}""")
        override fun getOrThrow(url: String, maxBytes: Int): Pair<Int, String> {
            asking.await(20, TimeUnit.SECONDS)
            return wrong?.let { throw it } ?: get(url, maxBytes)
        }
        override fun postForm(url: String, body: String): Pair<Int, String> = error("unbound setup request")
        override fun on(connection: HomeConnection) = object : HttpPoster {
            override fun get(url: String, maxBytes: Int) = error("no probe")
            override fun postForm(url: String, body: String): Pair<Int, String> {
                connection.checkHttp(url)
                return answer(url, body)
            }
        }

        private fun answer(url: String, body: String): Pair<Int, String> {
            val base = url.removeSuffix("/auth/token")
            if ("grant_type=authorization_code" !in body) refreshed += base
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

    private val bakeOn = Uplight.bakeOn

    @Before fun setUp() {
        Uplight.bakeOn = { it.run() }
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val font = RepoFiles.inModule("src/main/res/font/inter.ttf")
        Inter.load = { font.readBytes() }
        shadowOf(app.packageManager).run {
            setSystemFeature(PackageManager.FEATURE_TOUCHSCREEN, true)
            for (name in listOf(app.pocket.panelEntry, app.pocket.pocketEntry)) addActivityIfNotPresent(ComponentName(app.packageName, name))
        }
        haAuth = HaAuthForATest(app)
        engine.loads.clear()
        engine.pages.clear()
        engine.told.clear()
        engine.started = null
        engine.takes = true
        adder.set(null, null)
        engineMade.set(null, false) // on a device it ends with the process
        declined.set(null, null)
        PocketSetupActivity.exit = { ends++ }
        WelcomeSeen.seen(app) // but for the tests about it
        PocketSetupActivity.http = { http }
        PocketSetupActivity.connect = { url, connection ->
            connection.checkSocket(url)
            if ("192.168.1.21" in url || "cabin.example" in url) answers("cabin") else answers("main", "upstairs", "energy")
        }
        SetupHome.revoke = { auth, connection ->
            connection.checkHttp("${auth.haBase}/auth/revoke")
            ended += auth
        }
        animated = false
        HomeNetwork.read = { net }
        wifi(true)
    }

    /** The phone's network. */
    @Volatile private var net = HomeNetwork(any = true, local = true, look = "home", which = 1)
    private val cafe = HomeNetwork(any = true, local = true, look = "cafe", which = 2)
    private val realNetwork = HomeNetwork.read

    /** Where a refresh token went. */
    private val refreshed = java.util.concurrent.CopyOnWriteArrayList<String>()

    @After fun tearDown() {
        exchange.countDown()
        animated = false
        animatorScale(1f)
        HomeNetwork.read = realNetwork
        runCatching { controller.pause().stop().destroy() }
        closeDashboard()
        ShadowChoreographer.setPaused(false)
        PocketSetupActivity.exit = realExit
        PocketActivity.exit = realPocketExit
        OpenDecoders.forgetForTests()
        PocketSetupActivity.takeCurtain(app)
        PocketSetupActivity.http = realHttp
        PocketSetupActivity.connect = realConnect
        SetupHome.revoke = realRevoke
        haAuth.end()
        Uplight.bakeOn = bakeOn
    }

    // ---- hands

    /** Animations run, frame by frame, instead of being off. */
    private var animated = false
        set(v) {
            field = v
            Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, if (v) 1f else 0f)
        }
    private fun idle(ms: Long = 50) = repeat((ms / 16 + 1).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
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

    /** To the field an address is typed in, from wherever the search is. */
    private fun toAddress() {
        fun field() = views(activity.window.decorView).filterIsInstance<EditText>().any { it.isShown }
        val links = listOf("Type the address instead", "Type its address")
        until("a way to type an address") { field() || links.any { it in texts() } }
        if (!field()) tap(links.first { it in texts() })
        until("the address field") { field() }
    }
    private fun type(address: String) {
        toAddress()
        this.address.setText(address)
        val before = engine.loads.size
        tap("Connect")
        until("the login page") { engine.loads.size > before }
    }
    private val address get() = views(activity.window.decorView).filterIsInstance<EditText>().last { it.isShown }
    private val untrusted get() = SSLHandshakeException("no").apply { initCause(CertificateException("Trust anchor for certification path not found.")) }

    @Test fun aPastedDashboardStaysEditableWithoutStartingLogin() {
        open()
        toAddress()
        val paste = "https://homeassistant.local/lovelace/0"
        address.setText(paste)
        tap("Connect")
        see(requireNotNull(TypedAddress.serverHint(paste)))
        assertEquals(paste, address.text.toString())
        assertTrue(engine.loads.isEmpty())
    }

    /** The address that does stood under Connect, where the keyboard is. */
    @Test fun theAddressThatDoesIsRightUnderWhatWasWrongAndGoesOn() {
        open()
        toAddress()
        address.setText("https://homeassistant.local/lovelace/0")
        tap("Connect")
        see(requireNotNull(TypedAddress.serverHint("https://homeassistant.local/lovelace/0")))
        fun top(text: String) = IntArray(2).also { at -> views(activity.window.decorView).filterIsInstance<TextView>().last { it.isShown && it.text.toString() == text }.getLocationInWindow(at) }[1]
        assertTrue("over Connect", top("https://homeassistant.local") < top("Connect"))
        tap("https://homeassistant.local")
        until("the login page") { engine.loads.isNotEmpty() }
        assertTrue(engine.loads.single(), engine.loads.single().startsWith("https://homeassistant.local/auth/authorize"))
    }

    // ---- a login page that isn't Home Assistant's

    private val covered get() = views(activity.window.decorView).filterIsInstance<TextView>().any { it.isShown && it.text.toString() in listOf("Opening Home Assistant\u2026", "Try again") }

    /** A proxy's error page is a page to the browser, and an empty one left the sheet empty for good. */
    @Test fun anErrorInsteadOfTheLoginPageIsSaidAndCanBeTriedAgain() {
        for ((answer, says) in listOf((502 to "") to NoHome.UNAVAILABLE, (500 to "<h1>Oops</h1>") to NoHome.OTHER)) {
            open()
            type(three)
            page = answer
            engine.host.onPageStop(true)
            engine.host.onFirstPaint()
            see(says.text)
            idle(3_000)
            assertTrue("it stays: ${texts()}", says.text in texts() && "Try again" in texts())
            page = null
            val before = engine.loads.size
            tap("Try again")
            until("the login page again") { engine.loads.size > before }
            engine.host.onPageStop(true)
            until("the page itself") { !covered }
            controller.pause().stop().destroy()
            FirstRun.pickPocket(app, false)
            KioskPrefs(app).setHaUrl("", "")
        }
    }

    /** The address may take its time. Whoever has signed in by then is through. */
    @Test fun aSlowAddressDoesntHoldUpASignIn() {
        open()
        type(three)
        asking = CountDownLatch(1)
        engine.host.onFirstPaint()
        until("the page itself") { !covered }
        logIn(three)
        until("signed in") { exchanged[three] == 1 }
        see("Hi, Alex")
        asking.countDown()
    }

    /** Only an answer that isn't Home Assistant's counts: what the app can't ask, the browser may still have got. */
    @Test fun noAnswerSaysNothingOfThePageThatIsThere() {
        for (e in listOf(IOException("gone"), untrusted, java.net.SocketException("Connection reset"), java.io.EOFException(), java.net.ProtocolException("unexpected end of stream"), SSLHandshakeException("closed"))) {
            open()
            type(three)
            wrong = e
            engine.host.onFirstPaint()
            assertTrue("not before it was asked about", covered)
            until("the page itself") { !covered }
            wrong = null
            controller.pause().stop().destroy()
            FirstRun.pickPocket(app, false)
            KioskPrefs(app).setHaUrl("", "")
        }
    }

    @Test fun anAddressThatDoesntWorkSaysWhyAndStaysToCorrect() {
        open()
        toAddress()
        address.setText("home.example")
        for ((e, says) in listOf(untrusted to NoHome.UNTRUSTED, UnknownHostException() to NoHome.NAME)) {
            wrong = e
            tap("Connect")
            see(says.text)
            assertEquals("there to correct", "home.example", address.text.toString())
            assertTrue(engine.loads.isEmpty())
        }
        wrong = null
        tap("Connect")
        until("the login page") { engine.loads.isNotEmpty() }
    }

    /** Android asks for names in .local itself from 12 on. Before, that's what to say of one it can't find, and only then. */
    @Test @Config(sdk = [30]) fun aLocalNameOnAnOldAndroid() {
        open()
        toAddress()
        address.setText("homeassistant.local")
        wrong = UnknownHostException()
        tap("Connect")
        see("This Android can't look up names that end in .local. Type the IP address, something like 192.168.1.20.")
        wrong = untrusted
        tap("Connect")
        see(NoHome.UNTRUSTED.text)
    }

    // ---- "Use as a wall panel instead"

    private val instead = "Use as a wall panel instead"
    private val question = "How will you use Glassworks?"
    private val leaves = "Start again as a wall panel?"

    @Test fun theSearchAndTheAddressLeadBackToTheQuestion() {
        wifi(true)
        open()
        see("Looking for your home")
        tap(instead)
        see(question)
        assertFalse(FirstRun.pocketPicked(app))
        tap("Glassworks Pocket")
        tap("Type the address instead")
        back()
        tap(instead)
        see(question)
        tap("Wall panel")
        assertTrue("nothing was typed: no second question", activity.isFinishing)
        assertEquals(listOf(MainActivity::class.java.name), started())
    }

    @Test fun whatWasTypedIsStillThere() {
        open()
        toAddress()
        address.setText("home.exam")
        back()
        tap(instead)
        see(question)
        tap("Wall panel")
        see(leaves)
        assertTrue("A wall panel has its own setup. The address from here isn't kept." in texts())
        back()
        see(question)
        tap("Wall panel")
        see(leaves)
        tap("Stay with Glassworks Pocket")
        assertTrue(FirstRun.pocketPicked(app))
        toAddress()
        assertEquals("home.exam", address.text.toString())
    }

    /** Signed in, and all the way back: Pocket goes on with it, and a wall panel first says that it goes. */
    private fun signedInAndBack() {
        open(); type(three); logIn(three)
        see("Hi, Alex")
        back()
        see("Where's your home?")
        assertEquals("there to correct", three, address.text.toString())
        back()
        tap(instead)
        see(question)
    }

    @Test fun aSignInIsStillThere() {
        signedInAndBack()
        tap("Glassworks Pocket")
        until("the dashboards") { "Hi, Alex" in texts() || "upstairs" in texts() }
        assertTrue(ended.isEmpty())
        assertEquals("one sign-in", 1, exchanged[three])
    }

    @Test fun alsoOnceAndroidEndedTheApp() {
        signedInAndBack()
        controller.pause().stop().destroy()
        controller = Robolectric.buildActivity(PocketSetupActivity::class.java, Intent(app, PocketSetupActivity::class.java))
        controller.get().setTheme(android.R.style.Theme_Material_NoActionBar)
        controller.setup()
        see(question)
        tap("Glassworks Pocket")
        see("Hi, Alex")
        assertTrue(ended.isEmpty())
    }

    @Test fun aSignInDoesntGoWithoutAWord() {
        signedInAndBack()
        tap("Wall panel")
        see(leaves)
        assertTrue("A wall panel has its own setup. Your sign-in from here isn't kept, and you choose your Home Assistant again there." in texts())
        assertTrue("not yet", ended.isEmpty() && KioskPrefs(app).hasAuth)
        tap("Use as a wall panel")
        assertFalse(KioskPrefs(app).hasAuth)
        assertEquals(three, ended.poll(10, TimeUnit.SECONDS)?.haBase)
        assertFalse(FirstRun.open(app))
        assertEquals("in a new process: this one has made Pocket's engine", listOf(RestartActivity::class.java.name), started())
    }

    private fun callback(at: String): String {
        val login = engine.loads.last { it.startsWith("$at/auth/authorize") }
        return "$at/glassworks/callback?code=made-up&state=${OAuth.enc(OAuth.parseQuery(URI(login).rawQuery).getValue("state"))}"
    }
    private fun logIn(at: String) { assertEquals("about:blank", engine.host.redirect(callback(at))); idle() }

    // ---- "Welcome to Glassworks"

    /** The app's first start: nobody has seen or answered anything. */
    private fun firstStart(saved: android.os.Bundle? = null) {
        assertTrue(FirstRun.open(app))
        controller = Robolectric.buildActivity(PocketSetupActivity::class.java, Intent(app, PocketSetupActivity::class.java))
        controller.get().setTheme(android.R.style.Theme_Material_NoActionBar)
        if (saved == null) controller.setup() else controller.setup(saved)
        idle(200)
    }
    private fun unseen() { app.getSharedPreferences("setup", 0).edit().remove(WelcomeSeen.KEY).commit() }
    private fun welcomes() = views(activity.window.decorView).filterIsInstance<dev.glassworks.welcome.WelcomeScene>().any { it.isShown }
    private fun wifi(on: Boolean) {
        val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
        val caps = org.robolectric.shadows.ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addTransportType(if (on) android.net.NetworkCapabilities.TRANSPORT_WIFI else android.net.NetworkCapabilities.TRANSPORT_CELLULAR)
        cm.allNetworks.forEach { shadowOf(cm).setNetworkCapabilities(it, caps) }
    }

    @Test fun theWelcomeIsTheFirstPageAndLeadsToTheQuestion() {
        wifi(true)
        unseen()
        firstStart()
        assertTrue(welcomes())
        assertFalse("nothing under it yet", "How will you use Glassworks?" in texts())
        assertTrue("with animations off its words are there at once", "Get started" in texts())
        assertFalse("not again", WelcomeSeen.due(app) { false })
        tap("Get started")
        assertFalse(welcomes())
        assertTrue(texts().toString(), "How will you use Glassworks?" in texts())
        tap("Glassworks Pocket")
        assertTrue(texts().toString(), "Looking for your home" in texts())
        back()
        assertTrue("How will you use Glassworks?" in texts())
        back()
        assertTrue("out of the app, not to the welcome", shadowOf(activity).isTaskMovedToBack)
    }

    @Test fun itsNotShownAgainAfterAndroidEndedTheApp() {
        unseen()
        firstStart()
        controller.pause().stop().destroy()
        firstStart()
        assertFalse(welcomes())
        assertTrue("How will you use Glassworks?" in texts())
    }

    @Test fun aWallPanelPickedAfterItHasNoneOfItsOwn() {
        unseen()
        firstStart()
        tap("Get started"); tap("Wall panel")
        assertFalse("the panel's setup asks the same", WelcomeSeen.due(app) { false })
    }

    @Test fun withoutWiFiTheSearchIsLeftOut() {
        wifi(false)
        firstStart()
        tap("Glassworks Pocket")
        assertTrue(texts().toString(), "Where's your home?" in texts() && texts().any { it.startsWith("You're not on Wi-Fi.") })
    }

    @Test fun typingAnAddressHidesTheLampUntilTheKeyboardCloses() = typeWithKeyboard(motion = false)
    @Test fun theLineFadesOutAndBackInWithTheKeyboard() = typeWithKeyboard(motion = true)

    private fun typeWithKeyboard(motion: Boolean) {
        animated = motion
        wifi(false)
        firstStart()
        tap("Glassworks Pocket")
        toAddress()
        if (motion) idle(1_200)
        val field = views(activity.window.decorView).filterIsInstance<EditText>().single { it.isShown }
        assertTrue(field.requestFocus())
        field.setText("homeassistant.local")
        fun keyboard(height: Int) {
            val insets = android.view.WindowInsets.Builder()
                .setInsets(android.view.WindowInsets.Type.ime(), android.graphics.Insets.of(0, 0, 0, height)).build()
            stage.dispatchApplyWindowInsets(insets)
            idle(80)
            if (motion) {
                val line = stage.sky.lamp.shows
                assertTrue("the line is fading at keyboard height $height", line > 0f && line < 1f)
                idle(if (height > 0) 220 else 1_000)
            }
            assertTrue(field.isFocused)
            assertEquals("homeassistant.local", field.text.toString())
        }
        assertEquals(1f, stage.sky.lamp.shows, 0f)
        keyboard(500)
        assertEquals(0f, stage.sky.lamp.shows, 0f)
        keyboard(0)
        assertEquals(1f, stage.sky.lamp.shows, 0f)
    }

    @Test fun pocketAlreadyPickedGoesStraightFromWelcomeToTheAddressWithoutWiFi() {
        wifi(false)
        unseen()
        assertTrue(FirstRun.open(app))
        FirstRun.pickPocket(app, true)
        firstStart()
        tap("Get started")
        assertTrue(texts().toString(), "Where's your home?" in texts() && texts().any { it.startsWith("You're not on Wi-Fi.") })
    }

    /** Someone picked Pocket with the Wi-Fi off, and turns it on while reading that it is. */
    @Test fun withoutWiFiItStillListens() {
        wifi(false)
        firstStart()
        endTheSearch()
        tap("Glassworks Pocket")
        assertTrue(texts().toString(), "Where's your home?" in texts())
        until("another search", ms = 5) { browse.get(search.get(activity)) != null }
        hears("Cabin", one)
        assertTrue(texts().toString(), "There it is" in texts() && "Cabin" in texts())
    }

    @Test fun aHomeThatAnsweredBeforeTheWiFiWentIsThere() {
        wifi(false)
        firstStart()
        hears("Cabin", one)
        assertTrue("not before Pocket is picked", "How will you use Glassworks?" in texts())
        tap("Glassworks Pocket")
        assertTrue(texts().toString(), "There it is" in texts() && "Cabin" in texts())
    }

    private val button get() = views(activity.window.decorView).filterIsInstance<TextView>().single { it.text.toString() == "Get started" }
    private val scenes get() = views(activity.window.decorView).filterIsInstance<SetupScene>()
    private val plates get() = views(activity.window.decorView).filterIsInstance<dev.glassworks.setup.SetupStage>().single()

    /** "Get started" was tapped [ms] ago, on a phone whose animations run. */
    private fun leaving(ms: Long? = 200) {
        animated = true
        unseen()
        firstStart()
        until("its words", ms = 100) { button.alpha == 1f }
        assertTrue(button.performClick())
        ms?.let(::idle)
        assertTrue("on its way", welcomes())
    }

    /** One scene, there to be read and used, and nothing of the welcome. */
    private fun onlyThe(title: String) {
        assertEquals(emptyList<View>(), views(activity.window.decorView).filterIsInstance<dev.glassworks.welcome.WelcomeScene>())
        assertEquals(listOf(title), scenes.map { it.title })
        assertEquals(1f, scenes.single().alpha, 0f)
        // Android 11 and 12 can keep AUTO on a titled pane. Check what it exposes to accessibility.
        assertTrue("TalkBack can reach the pane", scenes.single().isImportantForAccessibility)
        assertEquals(title, scenes.single().accessibilityPaneTitle)
        assertEquals(ViewGroup.FOCUS_AFTER_DESCENDANTS, scenes.single().descendantFocusability)
        assertEquals(1f, plates.alpha, 0f)
        assertEquals("its plates are there", 1f, plates.glassUp, 0f)
    }

    /** The welcome's screen as it begins, before a frame has been drawn or a clock has moved. */
    private fun first(): dev.glassworks.ui.StackView {
        animated = true
        unseen()
        assertTrue(FirstRun.open(app))
        controller = Robolectric.buildActivity(PocketSetupActivity::class.java, Intent(app, PocketSetupActivity::class.java))
        controller.get().setTheme(android.R.style.Theme_Material_NoActionBar)
        controller.setup()
        return views(activity.window.decorView).filterIsInstance<dev.glassworks.ui.StackView>().single()
    }
    private val stage get() = views(activity.window.decorView).filterIsInstance<SetupStage>().single()
    private val lights get() = stage.sky.lights

    /** Android's launch picture is the mark in the middle of the window, 200 dp for its box, on the plain night. */
    @Test fun theFirstPictureIsTheLaunchPicture() {
        val mark = first()
        val decor = activity.window.decorView
        val dp = app.resources.displayMetrics.density
        assertEquals(1f, mark.alpha, 0f)
        assertEquals("no light of the sky's yet", 0f, lights, 0f)
        idle(0) // its first layout
        assertEquals(listOf((200 * dp).toInt(), (200 * dp).toInt()), listOf(mark.width, mark.height))
        // Its box is 9.2 dp under the middle, and its plates are lifted: the drawable of values-v31/themes.xml has both.
        assertEquals(listOf(decor.width / 2, decor.height / 2 + (9.18f * dp).toInt()), listOf((mark.left + mark.right) / 2, (mark.top + mark.bottom) / 2))
        assertTrue("as the launch picture draws it", mark.viewBox && mark.lifts.contentEquals(floatArrayOf(7.16f, 4.46f, 3.86f)) && mark.glow == 0.9f)
        idle(600)
        assertEquals("they come with the welcome's own first pictures", 1f, lights, 0f)
        assertEquals(emptyList<View>(), views(decor).filterIsInstance<dev.glassworks.ui.StackView>())
    }

    @Test fun theGlassRevealsTheSkyWithoutTheLaunchMark() {
        val mark = first()
        val welcome = views(activity.window.decorView).filterIsInstance<dev.glassworks.welcome.WelcomeScene>().single()
        // Robolectric has no glass. Signal the moment the renderer lets the background through.
        welcome.onBehind?.invoke()
        assertNull(mark.parent)
        assertEquals(1f, lights, 0f)
        assertEquals("only the wash until the plates land", 0f, stage.sky.lamp.shows, 0f)
        welcome.onLamp?.invoke(true)
        idle(50)
        assertEquals(1f, stage.sky.lamp.shows, 0f)
    }

    @Test fun theWelcomeWaitsWhileTheAppIsOutOfSight() {
        animated = true
        unseen()
        firstStart()
        controller.pause().stop()
        idle(6_000)
        assertFalse("no button yet", "Get started" in texts())
        controller.restart().start().resume()
        until("its words", ms = 100) { button.alpha == 1f }
        assertEquals(1f, lights, 0f)
        assertEquals("after early sleep the lamp is on at once", 1f, stage.sky.lamp.shows, 0f)
        tap("Get started")
        until("the question", ms = 50) { !welcomes() }
        idle(600)
        onlyThe("How will you use Glassworks?")
    }

    /** Before Android 12 the launch picture is the night alone. */
    @Config(sdk = [29])
    @Test fun withoutAMarkInTheLaunchPictureItComesUp() {
        assertEquals(0f, first().alpha, 0f)
        idle(600)
        assertEquals(1f, lights, 0f)
    }

    /** The plain welcome has no glass over the question: its words have gone before the question's come. */
    @Test fun theQuestionsWordsWaitForTheWelcomes() {
        leaving(null)
        fun word(text: String) = views(activity.window.decorView).filterIsInstance<TextView>().filter { it.text.toString() == text }
        var came = false
        repeat(120) {
            idle(0)
            val gone = !welcomes() || (word("Welcome to\nGlassworks") + word("Get started")).all { it.alpha == 0f || it.visibility != View.VISIBLE }
            if ((scenes.singleOrNull()?.alpha ?: 0f) > 0f) { came = true; assertTrue("both at once", gone) }
        }
        assertTrue(came)
        onlyThe("How will you use Glassworks?")
    }

    /** Its glass covers what's under it for half a second after the question's words begin to come. */
    @Test fun theQuestionComesInOverTheWelcome() {
        leaving()
        val stage = scenes.single().parent as ViewGroup
        val order = (0 until stage.childCount).map { stage.getChildAt(it).javaClass.simpleName }
        assertEquals(listOf("SetupStage", "WelcomeScene", "SetupScene", "SignInSheet"), order.takeLast(4))
        assertEquals("TalkBack waits", View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, scenes.single().importantForAccessibility)
        until("the question", ms = 50) { !welcomes() }
        idle(600)
        onlyThe("How will you use Glassworks?")
    }

    @Test fun getStartedCountsWhileItStillFadesIn() {
        animated = true
        unseen()
        firstStart()
        until("half of it", ms = 1) { button.alpha >= 0.5f }
        assertTrue("${button.alpha}", button.alpha < 1f)
        tap("Get started")
        until("the question", ms = 50) { !welcomes() }
        idle(600)
        onlyThe("How will you use Glassworks?")
    }

    /** The app is left, and come back to, while the mark flies. */
    @Test fun leftAndComeBackToOnItsWay() {
        leaving()
        controller.pause().stop()
        idle(3_000)
        controller.restart().start().resume()
        idle(3_000)
        onlyThe("How will you use Glassworks?")
    }

    @Test fun endedOnItsWayNothingOfItIsLeft() {
        leaving()
        val decor = activity.window.decorView
        controller.pause().stop().destroy()
        idle(3_000)
        assertEquals(emptyList<View>(), views(decor).filterIsInstance<dev.glassworks.welcome.WelcomeScene>())
        firstStart()
        idle(3_000)
        onlyThe("How will you use Glassworks?")
    }

    /** Another screen while the mark flies, and before the question has even been laid out. */
    @Test fun anotherScreenOnItsWay() {
        for (ms in listOf(200L, null)) {
            leaving(ms)
            PocketSetupActivity::class.java.getDeclaredMethod("find").apply { isAccessible = true }.invoke(activity)
            idle(3_000)
            onlyThe("Looking for your home")
            controller.pause().stop().destroy()
        }
    }

    /** Moving: the question is laid out first, and comes in once, where it stands. */
    @Test fun theMarkGoesToWhereTheQuestionHasItsPlates() {
        animated = true
        unseen()
        firstStart()
        assertTrue(welcomes())
        until("its words", ms = 100) { views(activity.window.decorView).filterIsInstance<TextView>().any { it.text.toString() == "Get started" && it.alpha == 1f } }
        tap("Get started")
        until("the question", ms = 50) { !welcomes() }
        idle(600)
        val scenes = views(activity.window.decorView).filterIsInstance<SetupScene>()
        assertEquals("one scene, the question", listOf("How will you use Glassworks?"), scenes.map { it.title })
        assertEquals(1f, scenes.single().alpha, 0f)
        assertEquals(1f, plates.alpha, 0f)
        assertEquals(1f, plates.glassUp, 0f)
    }

    /** "Get started" is about where the question has its last answer, which is for good. */
    @Test @Config(sdk = [30, 34]) fun aSecondTapOnGetStartedAnswersNothing() {
        animated = true
        unseen()
        firstStart()
        val decor = activity.window.decorView
        until("its words", ms = 100) { views(decor).filterIsInstance<TextView>().any { it.text.toString() == "Get started" && it.alpha == 1f } }
        tap("Get started")
        idle(200)
        assertTrue("on its way", welcomes())
        val scene = views(decor).filterIsInstance<SetupScene>().single()
        fun touch() {
            val at = IntArray(2)
            val answer = views(scene).filterIsInstance<TextView>().single { it.text.toString() == "Wall panel" }.also { it.getLocationInWindow(at) }
            for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                val e = android.view.MotionEvent.obtain(0, 0, action, at[0] + answer.width / 2f, at[1] + answer.height / 2f, 0)
                decor.dispatchTouchEvent(e); e.recycle()
            }
            idle(100)
        }
        touch()
        assertTrue("still a fresh install", FirstRun.open(app))
        assertEquals(emptyList<String?>(), started())
        until("the question", ms = 50) { !welcomes() }
        assertTrue("TalkBack reads it now", scene.isImportantForAccessibility)
        assertEquals(scene.title, scene.accessibilityPaneTitle)
        touch()
        assertEquals("and a finger reaches it", listOf(dev.glassworks.MainActivity::class.java.name), started())
    }

    private fun turnPhone() {
        val decor = activity.window.decorView
        val (w, h) = decor.height to decor.width
        decor.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, w, h)
    }

    @Test fun afterWelcomeTheLampIsWithThePlatesOnTheFirstFrameOfATurn() {
        leaving()
        until("the question") { !welcomes() }
        idle(1_200)
        val lamp = stage.sky.lamp
        fun together() {
            assertEquals(1f, lamp.shows, 0f)
            assertEquals(plates.now.run { left + 60 * unit }, lamp.x, 1f)
            assertTrue(lamp.y in 1f..stage.height.toFloat())
        }
        together()
        turnPhone()
        assertTrue(stage.beside)
        together()
        stage.screen(false)
        together()
        stage.screen(true)
        turnPhone()
        assertFalse(stage.beside)
        together()
        idle(1_200)
        together()
    }

    /** Turned as the mark is on its way, and before that. */
    @Test @Config(sdk = [30, 34]) fun aTurnedPhoneLaysItOutAgain() {
        animated = true
        unseen()
        firstStart()
        val decor = activity.window.decorView
        turnPhone(); idle(100)
        val scene = views(decor).filterIsInstance<dev.glassworks.welcome.WelcomeScene>().single()
        assertEquals(listOf(decor.width, decor.height), listOf(scene.width, scene.height))
        until("its words", ms = 100) { views(decor).filterIsInstance<TextView>().any { it.text.toString() == "Get started" && it.alpha == 1f } }
        tap("Get started")
        // A phone's bars change sides with it, which moves the plates there: by then they stand there already.
        decor.dispatchApplyWindowInsets(android.view.WindowInsets.Builder().setInsets(android.view.WindowInsets.Type.systemBars(), android.graphics.Insets.of(0, 60, 96, 0)).build())
        turnPhone(); idle(100)
        assertFalse(welcomes())
        fun stand() = plates.now.run { listOf(left, top, unit) }
        val there = stand()
        val lamp = stage.sky.lamp
        assertEquals("the line is there on the turned phone", 1f, lamp.shows, 0f)
        assertEquals("lamp stays with the turned stack", there[0] + 60 * there[2], lamp.x, 1f)
        assertTrue(lamp.y in 1f..stage.height.toFloat())
        assertFalse("nothing moves", plates.running)
        idle(2_000)
        assertEquals(there, stand())
        onlyThe("How will you use Glassworks?")
    }

    /** A small phone with the largest letters: no room for the plates, so the mark goes where it is. */
    @Config(qualifiers = "w320dp-h568dp-xhdpi")
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE) // or text has no real size
    @Test fun withoutRoomForThePlatesTheMarkFliesNowhere() {
        RuntimeEnvironment.setFontScale(2f)
        leaving()
        val welcome = views(activity.window.decorView).filterIsInstance<dev.glassworks.welcome.WelcomeScene>().single()
        assertTrue("the words take it all: ${scenes.single().contentTop} of ${scenes.single().height}", scenes.single().contentTop < 60)
        assertNull(dev.glassworks.welcome.WelcomeScene::class.java.getDeclaredField("target").apply { isAccessible = true }.get(welcome))
        idle(3_000)
        assertFalse(welcomes())
        assertEquals(listOf("How will you use Glassworks?"), scenes.map { it.title })
    }

    @Test fun oneMoreHomeHasNoWelcome() {
        pocket()
        unseen()
        add()
        assertFalse(welcomes())
        assertTrue("Looking for your home" in texts())
    }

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

    @Test fun evenAnHttpsLoginMustStartAgainAfterTheNetworkChanges() {
        open(); type(away)
        net = cafe
        logIn(away)
        see("That sign-in didn't work.")
        assertFalse(exchanged.containsKey(away))
        assertNull(KioskPrefs(app).auth)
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

    /** By then the phone is on another Wi-Fi, where somebody else may have that address. */
    @Test fun butNotOnAnotherNetwork() {
        exchange = CountDownLatch(1)
        open(); type(three); logIn(three)
        until("the exchange") { exchanged[three] == 1 }
        back()
        net = cafe
        exchange.countDown()
        repeat(200) { Thread.sleep(5); idle(20) }
        assertTrue("whoever has it there gets no token", ended.isEmpty())
        assertNull(KioskPrefs(app).auth)
    }

    @Test fun aSlowSignInNeverShowsTheEmptyPageUnderIt() {
        exchange = CountDownLatch(1)
        open(); type(three)
        engine.host.onFirstPaint()
        // Its address is asked first, on another thread, whether that's Home Assistant.
        until("the page itself") { texts().none { it.startsWith("Opening") } }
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

    /** TalkBack says what it is: "Try again, button". */
    @Test fun theSheetsTryAgainIsAButton() {
        open(); type(three)
        engine.host.onPageStop(false); idle()
        val again = views(activity.window.decorView).filterIsInstance<TextView>().last { it.isShown && it.text.toString() == "Try again" }
        assertEquals("android.widget.Button", again.createAccessibilityNodeInfo().className)
    }

    // ---- the app starts again

    /** With a video that never says it's gone: the start is on its way first, and the process ends within the limit. */
    @Test fun aRestartFromTheSetupOrFromPocketLetsVideosGoFirst() {
        open()
        val setup = activity
        restartsOnce { PocketSetupActivity::class.java.getDeclaredMethod("restart", Class::class.java).apply { isAccessible = true }.invoke(setup, PocketActivity::class.java) }
        type(one); logIn(one)
        until("the dashboard") { FirstRun.open(app).not() }
        val pocket = show(PocketActivity::class.java)
        PocketActivity.exit = { ends++ }
        restartsOnce { PocketActivity::class.java.getDeclaredMethod("restart").apply { isAccessible = true }.invoke(pocket) }
    }

    private fun restartsOnce(restart: () -> Unit) {
        ends = 0
        OpenDecoders.opened("camera") { }
        started()
        restart()
        restart() // asked again meanwhile
        assertEquals("on its way before the video is gone", listOf("dev.glassworks.RestartActivity"), started())
        assertEquals("it waits for the video", 0, ends)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(OpenDecoders.LIMIT_MS))
        assertEquals(1, ends)
        OpenDecoders.forgetForTests()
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
        show(PocketActivity::class.java)
        assertEquals("the browser learns the second one's address, and forgets the first", setOf("192.168.1.21"), engine.told.last())
        assertEquals(0, ends)
        assertEquals("exactly one home", 1, homes.all.size)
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

    // ---- the dashboard's way onto the stack and open, whatever becomes of the animations

    private val stack get() = views(activity.window.decorView).filterIsInstance<dev.glassworks.setup.SetupStage>().single()
    private val leaf get() = views(activity.window.decorView).filterIsInstance<DashboardLeaf>().singleOrNull()

    /** Android ends the stack's frames, once. */
    private fun framesEnd() = (dev.glassworks.setup.SetupStage::class.java.getDeclaredField("frames").apply { isAccessible = true }.get(stack) as android.animation.ValueAnimator).cancel()

    /** What a battery saver may do to this process alone, whatever the setting says. */
    private fun animatorScale(scale: Float) = android.animation.ValueAnimator::class.java.getMethod("setDurationScale", Float::class.java).invoke(null, scale)

    /** Up to where someone picks a dashboard. */
    private fun toThePick() {
        animated = true
        open(); type(three); logIn(three)
        until("the dashboards", ms = 100) { "Which one opens first?" in texts() }
        idle(1_000)
    }

    /** Someone picks it, and it's halfway down to the stack, or halfway open. */
    private fun halfway(opening: Boolean) {
        toThePick()
        tap("Open main")
        until("the dashboard on its way", ms = 1) { leaf?.let { it.isShown && if (opening) it.arrive in .3f.. .6f else it.place != null } == true }
        if (!opening) idle(300)
        assertEquals("opening", opening, leaf!!.arrive < 1f)
        assertEquals("still on its way", emptyList<String?>(), started())
    }

    /** Setup is over, and the dashboard was opened once. */
    private fun opensOnce(within: Long = 6_000) {
        idle(within)
        assertEquals(listOf(PocketActivity::class.java.name), started())
        assertFalse(FirstRun.open(app))
        assertTrue(PocketMode.on(app))
        assertEquals("$three/main", KioskPrefs(app).url)
        idle(6_000)
        assertEquals("once", emptyList<String?>(), started())
    }

    @Test fun itOpensAlsoWhenItsLandingLosesItsFrames() { halfway(opening = false); framesEnd(); opensOnce() }
    @Test fun itOpensAlsoWhenItsOpeningLosesItsFrames() { halfway(opening = true); framesEnd(); opensOnce() }

    @Test fun itOpensWithAnimationsOff() { toThePick(); animated = false; animatorScale(0f); tap("Open main"); opensOnce() }
    @Test fun itOpensWithoutAnimatorsWhateverTheSettingSays() { toThePick(); animatorScale(0f); tap("Open main"); opensOnce() }
    @Test fun itOpensWhenAnimationsGoOffAsItLands() { halfway(opening = false); animated = false; animatorScale(0f); opensOnce() }
    @Test fun itOpensWhenAnimationsGoOffAsItOpens() { halfway(opening = true); animated = false; animatorScale(0f); opensOnce() }
    @Test fun itOpensWhenABatterySaverComesAsItLands() { halfway(opening = false); animatorScale(0f); opensOnce() }
    @Test fun itOpensWhenABatterySaverComesAsItOpens() { halfway(opening = true); animatorScale(0f); opensOnce() }

    private fun screenOffAndOn(opening: Boolean) {
        halfway(opening)
        controller.pause().stop()
        idle(20_000)
        assertEquals("nobody looks", emptyList<String?>(), started())
        assertTrue(FirstRun.open(app))
        controller.restart().start().resume()
        opensOnce()
    }
    @Test fun itWaitsForTheScreenAsItLands() = screenOffAndOn(opening = false)
    @Test fun itWaitsForTheScreenAsItOpens() = screenOffAndOn(opening = true)

    private fun destroyed(opening: Boolean, dark: Long) {
        halfway(opening)
        controller.pause().stop()
        idle(dark)
        controller.destroy()
        idle(20_000)
        assertEquals("it's gone", emptyList<String?>(), started())
        assertTrue("nothing says it's done", FirstRun.open(app))
    }
    @Test fun endedAsItLandsItOpensNothing() = destroyed(opening = false, dark = 0)
    @Test fun endedAsItOpensItOpensNothing() = destroyed(opening = true, dark = 0)
    @Test fun endedInTheDarkItOpensNothing() = destroyed(opening = false, dark = 5_000)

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

    private val search = PocketSetupActivity::class.java.getDeclaredField("search").apply { isAccessible = true }
    private val browse = HaDiscovery::class.java.getDeclaredField("browse").apply { isAccessible = true }

    /** Its minute is over. */
    private fun endTheSearch() {
        val first = search.get(activity) as HaDiscovery
        until("the search") { browse.get(first) != null }
        HaDiscovery::class.java.getDeclaredMethod("stopBrowse").apply { isAccessible = true }.invoke(first)
        assertNull(browse.get(first))
    }

    @Test fun aSearchThatEndedStartsAgain() {
        // Nothing answers either time; the second one has to ask at all.
        assertTrue(FirstRun.open(app))
        controller = Robolectric.buildActivity(PocketSetupActivity::class.java, Intent(app, PocketSetupActivity::class.java))
        controller.get().setTheme(android.R.style.Theme_Material_NoActionBar)
        controller.setup()
        endTheSearch()
        tap("Glassworks Pocket")
        until("another one", ms = 5) { browse.get(search.get(activity)) != null }
    }

    // ---- a home more, in an app that's Pocket already

    private val away = "https://cabin.example"
    private val homes get() = KioskPrefs(app).homes!!

    /** What Home Assistant hears of a home's sign-in that ends. */
    private val revoked = LinkedBlockingQueue<String>()

    /** Pocket, with [three] open and its dashboard up. */
    private fun pocket() {
        HaAuth.http = object : HttpPoster {
            override fun get(url: String, maxBytes: Int) = -1 to ""
            override fun postForm(url: String, body: String): Pair<Int, String> {
                if ("revoke" in body || "revoke" in url) { revoked += url; return 200 to "" }
                return 200 to """{"access_token":"made-up","expires_in":1800,"token_type":"Bearer"}"""
            }
        }
        val home = SetupHome(three, "manual", "Maple Street", StoredAuth(three, "$three/glassworks/", "made-up-first"), "main")
        assertTrue(SetupHome.becomePocket(app, app.glassworks, home))
        show(PocketActivity::class.java)
        assertEquals(1, homes.all.size)
        assertEquals(1, engine.pages.size)
    }

    /** Android has one of it at a time (the manifest's singleTask): one left behind would hear of every sign-in, and open pages. */
    private fun closeDashboard() {
        dashboard?.takeUnless { it.get().isDestroyed }?.let { c ->
            runCatching { c.pause() } // it may be there already
            runCatching { c.stop() }
            c.destroy()
        }
        dashboard = null
    }

    private fun show(type: Class<PocketActivity>): PocketActivity {
        closeDashboard()
        val c = Robolectric.buildActivity(type, Intent(app, type))
        c.get().setTheme(android.R.style.Theme_Material_NoActionBar)
        c.setup()
        idle()
        dashboard = c
        return c.get()
    }

    /** "Add a home", over the dashboard. */
    private fun add(saved: android.os.Bundle? = null) {
        controller = Robolectric.buildActivity(PocketSetupActivity::class.java, PocketSetupActivity.addHome(app))
        controller.get().setTheme(android.R.style.Theme_Material_NoActionBar)
        if (saved == null) controller.setup() else controller.setup(saved)
        dashboard?.pause()?.stop()
        idle()
    }

    /** The process ends with the setup in front. What Android keeps of it: */
    private fun killed(): android.os.Bundle {
        val kept = android.os.Bundle()
        controller.pause().stop().saveInstanceState(kept).destroy()
        closeDashboard()
        adder.set(null, null)
        declined.set(null, null)
        engine.loads.clear()
        return kept
    }

    @Test fun aHomeMoreOpensAndTheFirstStaysSignedIn() {
        pocket()
        val first = homes.current!!.id
        add()
        assertFalse("it waits while someone only looks", dashboard!!.get().isFinishing)
        type(away)
        assertTrue("one page at a time, and the icon mustn't end the login", dashboard!!.get().isFinishing)
        assertEquals("the login page alone", 1, engine.pages.size)
        assertFalse("not in the open home's cookies", homes.pageSpace.isEmpty())
        val space = homes.pageSpace
        assertEquals("nothing is added yet", 1, homes.all.size)
        logIn(away)
        see("Hi, Alex")
        assertEquals("added, not open", first, homes.current!!.id)
        until("the dashboard") { homes.current!!.id != first }
        assertEquals(listOf(PocketActivity::class.java.name), started())
        val now = homes.current!!
        assertEquals("$away/cabin", KioskPrefs(app).url)
        assertEquals("Maple Street", now.title)
        assertEquals(space, now.space)
        assertEquals("", homes.pageSpace.removePrefix(space))
        assertEquals("made-up-first", homes.signIn(first)?.refreshToken)
        assertEquals("made-up-refresh", homes.signIn(now.id)?.refreshToken)
        assertTrue(ended.isEmpty() && revoked.isEmpty())
        show(PocketActivity::class.java)
        assertTrue(engine.loads.last(), engine.loads.last().startsWith("$away/cabin"))
        controller.pause().stop()
        assertTrue(activity.isFinishing)
    }

    /** The browser started without its plain http address: it learns it before the dashboard loads, in the same process. */
    @Test fun aNewHttpHomeOpensInTheSameProcess() {
        pocket()
        add(); type(one); logIn(one)
        until("the dashboard") { KioskPrefs(app).url == "$one/cabin" }
        assertEquals(2, homes.all.size)
        assertEquals("not for the login page", emptyList<Set<String>>(), engine.told)
        show(PocketActivity::class.java)
        assertEquals(listOf(setOf("192.168.1.20", "192.168.1.21")), engine.told)
        assertTrue(engine.loads.last(), engine.loads.last().startsWith("$one/cabin"))
        assertEquals(0, ends)
    }

    /** A plain http address out on the internet counts only with someone's own "http://" ([dev.glassworks.pocket.HomeAddress.plain]). */
    @Test fun whetherSomeoneTypedHttpGoesAlongOnAFirstRun() {
        val plain = "http://harbour.example:8123"
        open(); type(plain); logIn(plain)
        see("Which one opens first?")
        tap("Open main")
        assertEquals(plain, homes.current!!.base)
        assertTrue(homes.current!!.address!!.plain)
    }

    @Test fun andWithOneMoreHome() {
        val plain = "http://cabin.example:8123"
        pocket()
        assertFalse("nobody typed the first one's", homes.current!!.address!!.plain)
        add(); type(plain); logIn(plain)
        until("the dashboard") { homes.current!!.base == plain }
        assertTrue(homes.current!!.address!!.plain)
    }

    /** Signed in at home, called away, and opened again in a café, where somebody else may have that address. */
    @Test fun aHomeThatWasNeverOpenedGetsNoTokenElsewhere() {
        pocket()
        add(); type(one); logIn(one)
        see("Hi, Alex")
        killed()
        refreshed.clear()
        net = cafe
        add()
        until("that there's no answer") { texts().any { "192.168.1.21" in it } }
        assertEquals(emptyList<String>(), refreshed.toList())
        net = net.copy(look = "home", which = 3)
        tap("Try again")
        until("home again") { refreshed.isNotEmpty() }
        assertEquals(listOf(one), refreshed.toList())
    }

    /** It waited its turn behind something else, and the phone left meanwhile. */
    @Test fun norOnceThePhoneLeftWhileItWaited() {
        pocket()
        add(); type(one); logIn(one)
        see("Hi, Alex")
        killed()
        refreshed.clear()
        HomeNetwork.read = { if (Looper.myLooper() == Looper.getMainLooper()) net else cafe }
        add()
        until("that there's no answer") { texts().any { "192.168.1.21" in it } }
        assertEquals(emptyList<String>(), refreshed.toList())
    }

    @Test fun norDoesAFirstRunThatGoesOnElsewhere() {
        open(); type(three); logIn(three)
        see("Hi, Alex")
        controller.pause().stop().destroy()
        refreshed.clear()
        net = cafe
        open()
        until("that there's no answer") { texts().any { "192.168.1.20" in it } }
        assertEquals(emptyList<String>(), refreshed.toList())
    }

    /** A password typed there would go to whoever has that address on the other network. */
    @Test fun theLoginPageClosesAsThePhoneLeaves() {
        open(); type(three)
        assertEquals(1, engine.pages.size)
        net = cafe
        val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
        shadowOf(cm).networkCallbacks.toList().forEach { it.onAvailable(cm.activeNetwork!!) }
        idle()
        assertTrue(engine.pages.isEmpty())
    }

    @Test fun anAddressTwoHousesShareIsAskedAbout() {
        pocket()
        val first = homes.current!!.id
        fun typeSame() {
            toAddress()
            views(activity.window.decorView).filterIsInstance<EditText>().last { it.isShown }.setText(three)
            tap("Connect")
            see("You have this address already")
        }
        add()
        typeSame()
        assertTrue(texts().toString(), "Maple Street" in texts())
        back()
        assertTrue("Where's your home?" in texts())
        typeSame()
        val before = engine.loads.size
        tap("Add another home")
        until("the login page") { engine.loads.size > before }
        logIn(three)
        see("Which one opens first?")
        tap("Open upstairs".takeIf { it in texts() } ?: "Open main")
        assertEquals(2, homes.all.size)
        assertNotEquals(first, homes.current!!.id)
        assertEquals(listOf(three, three), homes.all.map { it.base })
        assertEquals("made-up-first", homes.signIn(first)?.refreshToken)
        assertEquals("cookies apart", 2, homes.all.map { it.space }.distinct().size)
    }

    @Test fun orItsTheHomeSomeoneMeant() {
        pocket()
        val second = homes.add(away, "manual", "Cabin", signIn = StoredAuth(away, "$away/glassworks/", "made-up-second"))!!
        add()
        toAddress()
        views(activity.window.decorView).filterIsInstance<EditText>().last { it.isShown }.setText("cabin.example")
        tap("Connect")
        see("You have this address already")
        tap("Cabin")
        assertEquals(second.id, homes.current!!.id)
        assertTrue("its page first", dashboard!!.get().isFinishing && engine.pages.isEmpty())
        assertEquals(listOf(PocketActivity::class.java.name), started())
        assertEquals(2, homes.all.size)
    }

    @Test fun backLeadsOutOneStepAtATime() {
        pocket()
        val first = homes.current!!.id
        add()
        assertTrue("Looking for your home" in texts())
        back()
        assertTrue("to the dashboard, as it was", activity.isFinishing && !dashboard!!.get().isFinishing)
        assertEquals(emptyList<String?>(), started())
        controller.pause().stop().destroy()

        add(); type(away)
        back()
        assertTrue("Where's your home?" in texts())
        assertTrue("the login page closed", engine.pages.isEmpty())
        type(away); logIn(away)
        see("Hi, Alex")
        assertEquals(2, homes.all.size)
        back()
        assertTrue("Where's your home?" in texts())
        assertEquals("still signed in, should they go on", 2, homes.all.size)
        back(); back()
        assertEquals("nobody wants it", listOf(first), homes.all.map { it.id })
        until("its end") { revoked.isNotEmpty() }
        assertTrue(revoked.poll()!!.startsWith(away))
        assertEquals(first, homes.current!!.id)
        assertEquals("the dashboard again", listOf(PocketActivity::class.java.name), started())
        assertEquals("the login page's cookies are to go", 2, homes.spacesGone.size)
    }

    @Test fun theIconLeadsBackToTheLogin() {
        pocket()
        add(); type(away)
        controller.pause().stop()
        val a = show(PocketActivity::class.java)
        assertTrue(a.isFinishing)
        assertEquals(listOf(PocketSetupActivity::class.java.name), started())
        assertEquals("the login page is as it was", 1, engine.pages.size)
        back(); back(); back()
        assertTrue("and not once it's over", adder.get(null) == null)
    }

    @Test fun killedAtTheLoginPageItGoesOnThere() {
        pocket()
        add(); type(away)
        val kept = killed()
        assertEquals(1, homes.all.size)
        add(kept)
        until("the login page") { engine.loads.any { it.startsWith("$away/auth/authorize") } }
        logIn(away)
        until("the dashboard") { homes.current!!.base == away }
        assertEquals(2, homes.all.size)
    }

    /** As a first run does. Whoever signed in and was called away finds it there, and isn't left with a home they never saw. */
    @Test fun killedOnceSignedInTheIconGoesOnWithIt() {
        pocket()
        val first = homes.current!!.id
        add(); type(away); logIn(away)
        see("Hi, Alex")
        val kept = killed()
        assertTrue("nothing of it in what Android keeps", kept.keySet().none { "cabin.example" in kept.get(it).toString() || "made-up" in kept.get(it).toString() })
        assertEquals("the one that was open still is", first, homes.current!!.id)
        started()
        assertTrue(show(PocketActivity::class.java).isFinishing)
        assertEquals(listOf(PocketSetupActivity::class.java.name), started())
        dashboard = null
        add()
        see("Hi, Alex")
        until("the dashboard") { homes.current!!.id != first }
        assertEquals("the same one, not a third", 2, homes.all.size)
        assertFalse(homes.current!!.adding)
        controller.pause().stop().destroy()
        assertFalse("and the icon opens it from here on", show(PocketActivity::class.java).isFinishing)
    }

    @Test fun orItGoesIfNobodyWantsIt() {
        pocket()
        val first = homes.current!!.id
        add(); type(away); logIn(away)
        see("Hi, Alex")
        killed()
        add()
        back(); back(); back() // to its address, the search, and out
        assertEquals(listOf(first), homes.all.map { it.id })
        until("its end") { revoked.isNotEmpty() }
    }

    /** Signed in to another home, killed, and opened since: [use] says how. Then "Add a home" brings back what Android kept. */
    private fun usedSince(use: (String) -> Unit): String {
        pocket()
        val first = homes.current!!.id
        add(); type(away); logIn(away)
        see("Hi, Alex")
        val kept = killed()
        val second = homes.all.single { it.id != first }.id
        use(second)
        started()
        add(kept)
        assertTrue(texts().toString(), "Looking for your home" in texts())
        return second
    }

    @Test fun aHomeInUseIsNotGivenUpByAnOldSetup() {
        val second = usedSince { assertTrue(HaAuth.openHome(it)) }
        back(); back()
        assertEquals(2, homes.all.size)
        assertEquals(second, homes.current!!.id)
        assertEquals("made-up-refresh", homes.signIn(second)?.refreshToken)
        assertTrue("its sign-in too", revoked.isEmpty() && ended.isEmpty())
    }

    @Test fun norByPickingAThird() {
        val second = usedSince { assertTrue(HaAuth.openHome(it)) }
        type(one); logIn(one)
        until("the third") { homes.all.size == 3 }
        assertEquals("made-up-refresh", homes.signIn(second)?.refreshToken)
        assertTrue(revoked.isEmpty() && ended.isEmpty())
    }

    /** The same with the setup still there, in the background. */
    @Test fun norWhileItWaitsInTheBackground() {
        pocket()
        add(); type(away); logIn(away)
        see("Hi, Alex")
        back()
        controller.pause().stop()
        val second = homes.all.last().id
        assertTrue(HaAuth.openHome(second))
        controller.restart().resume()
        idle()
        assertTrue(texts().toString(), "Looking for your home" in texts())
        back()
        assertEquals(second, homes.current!!.id)
        assertTrue(revoked.isEmpty())
    }

    /** The app is Pocket already: its own settings have the way back to a wall panel. */
    @Test fun oneMoreHomeHasNoWallPanelInstead() {
        pocket()
        wifi(true)
        add()
        assertFalse(instead in texts())
        idle(SetupTimes.FIND_NOTHING_MS + 100)
        assertTrue("Look again" in texts())
        assertFalse(instead in texts())
    }

    @Test fun addAHomeStartsFreshAndTheIconGoesOn() {
        pocket()
        add(); type(away)
        val kept = killed()
        assertFalse("nobody signed in: the dashboard", show(PocketActivity::class.java).isFinishing)
        dashboard!!.pause().stop()
        started()
        PocketSetupActivity.addAnother(dashboard!!.get())
        assertEquals(listOf(PocketSetupActivity::class.java.name), started())
        val pages = engine.loads.size
        add(kept)
        assertTrue(texts().toString(), "Looking for your home" in texts())
        idle(2_000)
        assertEquals("no login page from another time", pages, engine.loads.size)
        assertFalse("the dashboard waits", dashboard!!.get().isFinishing)

        // One that is still there, and not made again.
        type(away)
        PocketSetupActivity.addAnother(activity)
        controller.newIntent(PocketSetupActivity.addHome(app))
        idle()
        assertTrue(texts().toString(), "Looking for your home" in texts())
        assertTrue("its page is closed", engine.pages.isEmpty())
    }

    /** With the key store out it can't be removed: the dashboard comes all the same, and it's asked about next time. */
    @Test fun aHomeThatCantGoNowIsOfferedLater() {
        pocket()
        add(); type(away); logIn(away)
        see("Hi, Alex")
        declined.set(null, homes.all.last().id) // as dropAdded does when it can't be removed
        activity.finish()
        controller.pause().stop().destroy()
        assertFalse("not over and over", show(PocketActivity::class.java).isFinishing)
        declined.set(null, null) // the next start
        assertTrue(show(PocketActivity::class.java).isFinishing)
    }

    /** The answer was on its way as Android took the screen down. */
    @Test fun aSignInThatComesAsTheScreenGoesIsEnded() {
        exchange = CountDownLatch(1)
        open(); type(three); logIn(three)
        until("the exchange") { exchanged[three] == 1 }
        exchange.countDown()
        Thread.sleep(500) // it's there now, and nobody has read it
        controller.pause().stop().destroy()
        until("its end") { ended.isNotEmpty() }
        assertEquals("made-up-refresh", ended.poll()!!.refreshToken)
        assertNull(KioskPrefs(app).auth)
    }

    @Test fun tryAgainSavesAlsoWithoutAnAnswer() {
        pocket()
        val first = homes.current!!.id
        PocketSetupActivity.connect = { _, _ -> throw java.io.IOException("nobody") }
        add(); type(away); logIn(away)
        see("Home Assistant didn't answer")
        val file = app.getSharedPreferences("homes", 0)
        val disk = file.all.filterValues { it is String }
        assertTrue(HaAuth.removeHome(homes.all.last().id)) // the disk is full, say
        tap("Open my default dashboard")
        assertTrue(texts().toString(), "That home couldn't be saved" in texts())
        assertEquals(emptyList<String?>(), started())
        file.edit().apply { disk.forEach { (k, v) -> putString(k, v as String) } }.commit()
        tap("Try again")
        assertNotEquals(first, homes.current!!.id)
        assertEquals(listOf(PocketActivity::class.java.name), started())
    }

    @Test fun aHomeThatWontOpenIsSaid() {
        pocket()
        val second = homes.add(away, "manual", "Cabin", signIn = StoredAuth(away, "$away/glassworks/", "made-up-second"))!!
        add()
        toAddress()
        views(activity.window.decorView).filterIsInstance<EditText>().last { it.isShown }.setText("cabin.example")
        tap("Connect")
        see("You have this address already")
        assertTrue(HaAuth.removeHome(second.id))
        tap("Cabin")
        assertEquals("That didn't work. Try again.", org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
        assertEquals(emptyList<String?>(), started())
    }

    private fun hears(name: String, url: String, wait: Long = 3_000) {
        PocketSetupActivity::class.java.getDeclaredMethod("heard", HaDiscovery.Found::class.java).apply { isAccessible = true }.invoke(activity, HaDiscovery.Found(name, url))
        idle(wait)
    }

    // ---- the search, step by step as a wall panel's

    private val network get() = "There's no Home Assistant on this network. Check that it's on, and that it uses the same network as this device. If you're out, use the address that works from anywhere."

    @Test fun itLooksAsLongAndSaysTheSameAsAWallPanel() {
        open()
        assertTrue(texts().toString(), "Looking for your home" in texts() && "Type the address instead" in texts() && instead in texts())
        idle(SetupTimes.FIND_STILL_MS - 500)
        assertTrue(texts().toString(), "Looking for your home" in texts())
        idle(1_000)
        assertTrue(texts().toString(), "Still looking" in texts() && "Home Assistant can take a moment to answer." in texts())
        idle(SetupTimes.FIND_NOTHING_MS - SetupTimes.FIND_STILL_MS)
        assertEquals(listOf("Where's your home?", network, "Look again", "Type its address", "Change Wi-Fi", instead), texts())
        tap("Look again")
        assertTrue(texts().toString(), "Looking for your home" in texts())
        idle(SetupTimes.FIND_NOTHING_MS + 100)
        assertTrue(texts().toString(), network in texts())
    }

    @Test fun aLateHomeComesByItself() {
        open()
        idle(SetupTimes.FIND_NOTHING_MS + 100)
        hears("Cabin", one, wait = 50)
        assertTrue(texts().toString(), "There it is" in texts() && "Cabin" in texts() && "192.168.1.21:8123" in texts())
        tap("Use a different one")
        hears("Cabin", one)
        assertTrue("the one they didn't want doesn't come back", "Type the address you open Home Assistant with." in texts())
        back()
        assertTrue(texts().toString(), "There it is" in texts())
    }

    @Test fun anEmptyFieldGivesWayAndATypedOneStays() {
        open(); toAddress()
        hears("Cabin", one)
        assertTrue(texts().toString(), "There it is" in texts())
        tap("Use a different one")
        address.setText("home.ex")
        val field = address
        assertTrue(field.requestFocus())
        hears("Maple Street", three)
        assertSame("the same field", field, address)
        assertTrue(field.isFocused && field.text.toString() == "home.ex")
        back()
        assertTrue(texts().toString(), "Which one is yours?" in texts() && "Cabin" in texts() && "Maple Street" in texts())
        tap("Maple Street")
        until("the login page") { engine.loads.isNotEmpty() }
        assertTrue(engine.loads.last().startsWith(three))
        back()
        assertTrue(texts().toString(), "Which one is yours?" in texts())
    }

    /** Two that answer in the same moment are one question. */
    @Test fun aSecondHomeIsWaitedFor() {
        open()
        hears("Cabin", one, wait = 200)
        assertTrue(texts().toString(), "Looking for your home" in texts())
        hears("Maple Street", three, wait = 100)
        assertFalse("There it is" in texts())
        idle(400)
        assertTrue(texts().toString(), "Which one is yours?" in texts())
    }

    @Test fun aHomeHeardDuringTheQuestionIsThereAtOnce() {
        firstStart()
        hears("Cabin", one)
        tap("Glassworks Pocket")
        assertTrue(texts().toString(), "There it is" in texts() && "Cabin" in texts())
    }

    @Test fun aTypedAddressIsAskedInItsOwnScene() {
        open(); toAddress()
        tap("Connect")
        assertTrue("nothing typed, nothing asked", "Type the address you open Home Assistant with." in texts())
        address.setText("192.168.1.21")
        asking = CountDownLatch(1)
        tap("Connect")
        assertEquals("Connecting to 192.168.1.21", texts().first())
        back()
        assertEquals("called off", "192.168.1.21", address.text.toString())
        asking.countDown()
        repeat(20) { Thread.sleep(5); idle() }
        assertTrue("its answer is nobody's", engine.loads.isEmpty())
        asking = CountDownLatch(1)
        tap("Connect")
        controller.pause().stop().start().resume() // out of the app, whose question ends then
        idle()
        assertEquals("there to be asked again", "192.168.1.21", address.text.toString())
        asking.countDown()
        tap("Connect")
        until("the login page") { engine.loads.isNotEmpty() }
    }

    /** A home answered, and while a second one is waited for someone asks for the address field: that's what they get. */
    @Test fun whoeverChoseToTypeStaysThere() {
        open()
        hears("Cabin", one, wait = 200)
        tap("Type the address instead")
        assertTrue(address.requestFocus())
        idle(1_000)
        assertTrue(texts().toString(), "Type the address you open Home Assistant with." in texts())
        assertTrue("with the cursor in it", address.isFocused)
        back()
        assertTrue("the home is one step back", "There it is" in texts() && "Cabin" in texts())
    }

    @Test fun aHomeHeardJustBeforeSomeoneLeftIsThereOnReturn() {
        open()
        hears("Cabin", one, wait = 100)
        controller.pause().stop()
        idle(1_000)
        controller.start().resume()
        idle()
        assertTrue(texts().toString(), "There it is" in texts() && "Cabin" in texts())
    }

    /** The answer comes while the app is out of sight: it's dropped, as one that comes after someone is back. */
    @Test fun anAddressIsntFollowedInTheBackground() {
        open(); toAddress()
        address.setText("192.168.1.21")
        asking = CountDownLatch(1)
        tap("Connect")
        controller.pause().stop()
        asking.countDown()
        repeat(40) { Thread.sleep(5); idle() }
        assertNull("nothing is kept", SetupHome.saved(app))
        controller.start().resume()
        repeat(20) { Thread.sleep(5); idle() }
        assertTrue("no login page", engine.loads.isEmpty())
        assertEquals("there to be asked again", "192.168.1.21", address.text.toString())
        tap("Connect")
        until("the login page") { engine.loads.isNotEmpty() }
    }

    private fun keyboard(height: Int) {
        stage.dispatchApplyWindowInsets(android.view.WindowInsets.Builder()
            .setInsets(android.view.WindowInsets.Type.ime(), android.graphics.Insets.of(0, 0, 0, height)).build())
        idle()
    }
    private val keys get() = shadowOf(app.getSystemService(android.view.inputmethod.InputMethodManager::class.java))

    @Test fun afterAWrongAddressTheCursorAndTheKeyboardAreBack() {
        open(); toAddress()
        address.setText("home.example")
        wrong = untrusted
        tap("Connect"); see(NoHome.UNTRUSTED.text)
        assertFalse("nobody was typing", address.isFocused || keys.isSoftInputVisible)
        assertTrue(address.requestFocus())
        tap("Connect"); see(NoHome.UNTRUSTED.text); idle()
        assertTrue("the cursor", address.isFocused)
        assertFalse("there was no keyboard", keys.isSoftInputVisible)
        keyboard(500)
        tap("Connect"); see(NoHome.UNTRUSTED.text); idle()
        assertTrue("and the keyboard", address.isFocused && keys.isSoftInputVisible)
    }

    @Test fun whatWasWrongWithAnAddressIsntSaidOfAHomeThatAnswers() {
        open(); toAddress()
        address.setText("home.example")
        wrong = untrusted
        tap("Connect"); see(NoHome.UNTRUSTED.text)
        address.setText("")
        wrong = null
        hears("Cabin", one)
        assertTrue(texts().toString(), "There it is" in texts() && "Cabin" in texts())
        assertFalse(texts().toString(), NoHome.UNTRUSTED.text in texts())
    }

    /** The scene comes with it: a live region alone says only what changes in it later. */
    @Test fun talkBackHearsWhatWasWrong() {
        shadowOf(app.getSystemService(android.view.accessibility.AccessibilityManager::class.java)).setEnabled(true)
        open(); toAddress()
        val said = ArrayList<String>()
        stage.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onRequestSendAccessibilityEvent(host: ViewGroup, child: View, event: android.view.accessibility.AccessibilityEvent): Boolean {
                if (event.eventType == android.view.accessibility.AccessibilityEvent.TYPE_ANNOUNCEMENT) said += event.text.joinToString()
                return super.onRequestSendAccessibilityEvent(host, child, event)
            }
        }
        address.setText("home.example")
        wrong = untrusted
        tap("Connect"); see(NoHome.UNTRUSTED.text); idle(1_000)
        assertEquals(listOf(NoHome.UNTRUSTED.text), said)
    }

    @Test fun oneSearchForEachLook() {
        var made = 0
        PocketSetupActivity.http = { ms -> if (ms == 4_000) made++; http }
        open(); idle()
        assertEquals(1, made)
        controller.pause().stop().start().resume(); idle()
        assertEquals("back", 2, made)
        idle(SetupTimes.FIND_NOTHING_MS + 100)
        tap("Look again")
        assertEquals(3, made)
        tap("Type the address instead")
        address.setText("192.168.1.21")
        tap("Connect")
        until("the login page") { engine.loads.isNotEmpty() }
        assertEquals("the address is asked by the one there is", 3, made)
        back()
        assertEquals("back from the login page", 4, made)
    }

    @Test fun wifiIsChangedInAndroidsSettingsAndTheSearchStartsAgain() {
        wifi(false)
        open()
        assertTrue(texts().toString(), texts().any { it.startsWith("You're not on Wi-Fi.") } && instead in texts())
        tap("Look again")
        assertTrue("it's seen to look", "Looking for your home" in texts())
        idle(SetupTimes.FIND_NO_USE_MS + 100)
        assertTrue(texts().toString(), texts().any { it.startsWith("You're not on Wi-Fi.") })
        tap("Change Wi-Fi")
        assertEquals(Settings.ACTION_WIFI_SETTINGS, shadowOf(activity).nextStartedActivity.action)
        controller.pause().stop()
        wifi(true)
        controller.start().resume()
        idle()
        assertTrue(texts().toString(), "Looking for your home" in texts())
    }

    /** Wi-Fi comes on from the quick settings: the app never left the screen. */
    @Test fun wifiThatComesOnIsNoticed() {
        wifi(false)
        open()
        idle(SetupTimes.FIND_NOTHING_MS + 100)
        assertTrue(texts().any { it.startsWith("You're not on Wi-Fi.") })
        wifi(true)
        idle(5_100)
        assertTrue(texts().toString(), network in texts())
    }

    @Test fun theHomeSomeoneHasIsntFoundAgain() {
        pocket()
        add()
        hears("Maple Street", three)
        assertTrue(texts().toString(), "You have the Home Assistant on this Wi-Fi already. For another home, type its address." in texts())
        hears("Cabin", one)
        assertTrue(texts().toString(), "There it is" in texts() && "Cabin" in texts())
        assertFalse("Maple Street" in texts())
        (PocketSetupActivity::class.java.getDeclaredField("homes").apply { isAccessible = true }.get(activity) as MutableMap<*, *>).clear() // as another look does
        hears("Harbour House", three) // another house's, at the same address
        assertTrue(texts().toString(), "Harbour House" in texts())
        tap("That's my home")
        assertTrue("You have this address already" in texts())
    }

    @Test fun withNoHomeLeftItsTheWayToOne() {
        pocket()
        assertTrue(HaAuth.removeHome(homes.current!!.id))
        dashboard!!.pause().stop().destroy()
        val a = show(PocketActivity::class.java)
        assertEquals(listOf(PocketSetupActivity::class.java.name), started())
        assertFalse(a.isFinishing)
        add()
        back()
        assertTrue("out of the app: nothing is behind it", shadowOf(activity).isTaskMovedToBack && !activity.isFinishing)
        type(three); logIn(three)
        see("Which one opens first?")
        tap("Open main")
        assertEquals(1, homes.all.size)
        assertEquals("$three/main", KioskPrefs(app).url)
    }

    @Test fun aHomeThatCouldntBeSavedIsSaid() {
        pocket()
        add(); type(three.replace("20", "22")); logIn(three.replace("20", "22"))
        see("Which one opens first?")
        assertTrue(HaAuth.removeHome(homes.all.last().id)) // the disk is full, say
        tap("Open main")
        assertTrue(texts().toString(), "That home couldn't be saved" in texts())
        assertTrue("Try again" in texts())
        assertEquals(emptyList<String?>(), started())
        back()
        assertTrue("Where's your home?" in texts())
    }
}
