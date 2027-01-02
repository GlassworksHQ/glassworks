/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.generic

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.WindowManager
import dev.glassworks.BootReceiver
import dev.glassworks.KioskPrefs
import dev.glassworks.KioskService
import dev.glassworks.MainActivity
import dev.glassworks.auth.HaAuth
import dev.glassworks.auth.StoredAuth
import dev.glassworks.device.PanelDevice
import dev.glassworks.discovery.HaService
import dev.glassworks.engine.PageHost
import dev.glassworks.engine.PagePort
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.engine.vitro.VitroEngine
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.data.HaToken
import dev.glassworks.engine.vitro.camera.CameraStreamFactories
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import dev.glassworks.glassworksRuntime
import dev.glassworks.pocket.HomeAddress
import dev.glassworks.pocket.HomeRoute
import dev.glassworks.pocket.Where
import dev.glassworks.pocket.HomeFacts
import dev.glassworks.pocket.HomeNear
import dev.glassworks.pocket.HomeNetwork
import dev.glassworks.pocket.HomeProof
import dev.glassworks.pocket.HomeReach
import dev.glassworks.pocket.PocketActivity
import dev.glassworks.pocket.PocketMode
import dev.glassworks.pocket.setup.PocketSetupActivity
import dev.glassworks.provisioning.ImprovActivity
import dev.glassworks.testing.LoopbackNetwork
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Uplight
import dev.glassworks.web.HaPageStorage
import dev.glassworks.web.HttpResponse
import dev.glassworks.web.HttpServer
import dev.glassworks.web.WebSocketStreams
import java.net.InetAddress
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoSession
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowNetwork

/**
 * Glassworks Pocket (#1878), the app's other mode: what picking it changes, that a wall panel never meets it, and that
 * its activity is an ordinary app's. The real activities run, with GeckoShadows for GeckoView.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    application = GenericApp::class,
    instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
        GeckoShadows.ShadowStorageController::class, GeckoShadows.ShadowPreferences::class,
    ],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PocketModeTest {
    private val app get() = RuntimeEnvironment.getApplication() as GenericApp
    private val base = "http://192.0.2.10:8123"
    private var opened: ActivityController<PocketActivity>? = null

    /** Vitro's crash guard installs itself as the default handler: the next test gets the old one back. */
    private val handler = Thread.getDefaultUncaughtExceptionHandler()
    private val bakeOn = Uplight.bakeOn

    @Before fun setUp() {
        Uplight.bakeOn = { it.run() }
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        GeckoShadows.reset()
        HaAuth.init(app)
        // HaAuth keeps the first test's prefs for the process.
        HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(HaAuth, KioskPrefs(app))
        nobodyAnswers()
        KioskPrefs(app).auth = null
        on("home")
        exit.set(null, { throw AssertionError("the app ended itself: that's for countingEnds") })
        listen.set(null, { _: android.content.Context, heard: (HaService) -> Unit -> listens++; announced = heard; { announced = null } })
    }

    /**
     * No test here asks a real address. Tokens come one after the other, each try may wait ten seconds for an answer, and so
     * does a test: on a network where these addresses say nothing, not even no, the next token came too late. So whoever is
     * asked anywhere else than on this machine isn't there, at once. A test that needs a Home Assistant brings its own.
     */
    private fun nobodyAnswers() {
        val real = dev.glassworks.auth.UrlConnectionPoster()
        fun here(url: String) = java.net.URI(url).host.let { it == "127.0.0.1" || it == "localhost" }
        haAuth("http").set(null, object : dev.glassworks.auth.HttpPoster {
            override fun postForm(url: String, body: String) = if (here(url)) real.postForm(url, body) else -1 to ""
            override fun get(url: String, maxBytes: Int) = if (here(url)) real.get(url, maxBytes) else -1 to ""
        })
        for (ask in asks) haAuth(ask).set(null, { _: String, _: String -> null })
        // Another class's request may still be waiting on the thread that tokens come from.
        haAuth("exec").set(HaAuth, HaAuth::class.java.getDeclaredMethod("authThread").apply { isAccessible = true }.invoke(HaAuth))
    }
    private fun haAuth(name: String) = HaAuth::class.java.getDeclaredField(name).apply { isAccessible = true }
    private val asks = listOf("dashboardClient", "homeFactsClient", "homeProofClient")
    private val realHaAuth = (asks + "http").associateWith { haAuth(it).get(null) }

    /** The app starts again in a new process. Here that would end the tests, and Gradle calls it a success. */
    private val exit = PocketActivity::class.java.getDeclaredField("exit").apply { isAccessible = true }
    private val realExit = exit.get(null)

    /** The phone's network, by what it looks like; null is mobile data. */
    private fun on(look: String?, vpn: Boolean = false, portal: Boolean = false, which: Long = look.hashCode().toLong()) {
        val net = HomeNetwork(any = true, local = look != null, look = look, vpn = vpn, portal = portal, which = which,
            routes = if (vpn) listOf(HomeNetwork.Route("192.0.2.0", 24)) else emptyList())
        network.set(null, { _: android.content.Context -> net })
    }
    private val network = HomeNetwork::class.java.getDeclaredField("read").apply { isAccessible = true }
    private val realNetwork = network.get(null)

    /** Hears what's announced on the network, while the app listens. */
    private var announced: ((HaService) -> Unit)? = null
    private var listens = 0
    private val listen = HomeNear::class.java.getDeclaredField("listen").apply { isAccessible = true }
    private val realListen = listen.get(null)

    @After fun tearDown() {
        opened?.pause()?.stop()?.destroy()
        network.set(null, realNetwork)
        exit.set(null, realExit)
        listen.set(null, realListen)
        // HaAuth lives as long as the process, as here it doesn't between two tests: a home refused in this one isn't in the next.
        KioskPrefs(app).homeId?.let(HaAuth::openHome)
        ShadowChoreographer.setPaused(false)
        KioskPrefs(app).auth = null
        Thread.setDefaultUncaughtExceptionHandler(handler)
        CameraStreamFactories.unregister(CameraStreamKind.WEB_RTC)
        dev.glassworks.testing.FakeAndroidKeyStore.uninstall() // only one test has it, and signs in with it
        for ((name, real) in realHaAuth) haAuth(name).set(null, real)
        Uplight.bakeOn = bakeOn
    }

    /** Frame by frame: the loading screen draws for as long as a page takes, which Robolectric's own clock would never get past. */
    private fun pass(ms: Long) = repeat((ms / 16).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

    /** Long enough for whatever slides or fades. */
    private fun idle() = pass(480)
    private fun entry(name: String) = app.packageManager.getComponentEnabledSetting(ComponentName(app.packageName, name))
    private fun choose(pocket: Boolean) = PocketMode.choose(app, app.glassworksRuntime, pocket)
    private fun loads() = GeckoShadows.events.filter { ".load " in it }.map { it.substringAfter(".load ") }
    private fun started() = generateSequence { shadowOf(app).nextStartedActivity }.map { it.component?.className }.toList()

    /** On screen for the first time: Robolectric never draws a window, and the loading screen starts once it has drawn. */
    private fun ActivityController<PocketActivity>.seen() = apply { get().window.decorView.draw(Canvas(Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888))) }

    /** In Pocket on GeckoView alone (the shadows'), signed in to [base] unless [signedIn] is false. */
    private fun pocket(signedIn: Boolean = true, intent: Intent = Intent(app, PocketActivity::class.java)): PocketActivity {
        val prefs = KioskPrefs(app)
        prefs.urlSetting = "$base/lovelace/0"
        assertTrue(choose(pocket = true))
        prefs.vitroEnabled = false
        if (signedIn) prefs.auth = StoredAuth(base, "$base/glassworks/", "made-up-refresh")
        val c = Robolectric.buildActivity(PocketActivity::class.java, intent).setup()
        opened = c
        pass(48)
        c.seen()
        idle()
        return c.get()
    }

    private val session get() = GeckoShadows.sessions.last()
    /** Pocket's loading screen, over all of the window. */
    private fun loading(a: Activity): android.view.ViewGroup =
        views(a.window.decorView).single { it.javaClass.simpleName == "PocketLoading" } as android.view.ViewGroup
    private fun covered(a: Activity) = loading(a).let { it.javaClass.getMethod("isShowing").invoke(it) as Boolean }

    // ---- the mode

    @Test fun aPanelNeverMeetsIt() {
        assertFalse(PocketMode.on(app))
        assertEquals(MainActivity::class.java, PocketMode.activity(app, app.glassworksRuntime))
        assertFalse("already a panel", choose(pocket = false))
        for (e in listOf(GenericParts.LAUNCHER, GenericParts.POCKET)) {
            assertEquals("$e is as the manifest has it", PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, entry(e))
        }
        val launcher = app.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(app.packageName), 0)
        assertEquals("one icon, the panel's", listOf(GenericParts.LAUNCHER), launcher.map { it.activityInfo.name })
    }

    @Test fun thePanelCannotTakeTheLocalSignInOnAnotherNetwork() {
        val prefs = KioskPrefs(app)
        val local = "http://homeassistant.local:8123"
        val away = "https://harbour.example"
        val signed = StoredAuth(local, "$local/glassworks/", "made-up-refresh")
        prefs.urlSetting = "$local/lovelace/0"
        prefs.auth = signed
        assertTrue(choose(pocket = true))
        val homes = prefs.homes!!
        val id = prefs.homeId!!
        assertTrue(homes.change(id) {
            HomeReach.learnt(it, HomeNetwork.now(app)).copy(
                alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress(away, "manual", checked = true))))
        })
        on("cafe")
        assertEquals(away, prefs.haBase)
        assertFalse(choose(pocket = false))
        assertTrue(prefs.pocket)
        assertEquals(signed, homes.signIn(id))
        assertFalse(app.getSharedPreferences("auth", 0).contains("refresh_token"))

        on("home")
        assertTrue(choose(pocket = false))
        assertEquals(local, prefs.haBase)
        assertEquals(signed, prefs.auth)
    }

    @Test fun aSignedLinkAloneCannotGiveThePanelAnHttpSignIn() {
        val prefs = KioskPrefs(app)
        prefs.urlSetting = "$base/"
        assertTrue(choose(pocket = true))
        val signed = StoredAuth(base, "$base/glassworks/", "made-up-refresh")
        prefs.auth = signed
        val here = HomeNetwork.now(app)
        assertTrue(prefs.homes!!.change(prefs.homeId!!) { HomeReach.learnt(it, here, byLink = true) })
        assertFalse(choose(pocket = false))
        assertEquals(signed, prefs.auth)
        assertTrue(HaAuth.imHome(here))
        assertTrue(choose(pocket = false))
        assertEquals(signed, prefs.auth)
    }

    @Test fun thePanelCanStillTakeAnHttpsSignInAwayFromHome() {
        val prefs = KioskPrefs(app)
        val secure = "https://harbour.example"
        val signed = StoredAuth(secure, "$secure/glassworks/", "made-up-refresh")
        prefs.urlSetting = "$secure/"
        prefs.auth = signed
        assertTrue(choose(pocket = true))
        on(null)
        assertTrue(choose(pocket = false))
        assertEquals(signed, prefs.auth)
    }

    @Test fun pickingItSwitchesTheLauncherEntriesAndBack() {
        KioskPrefs(app).urlSetting = "$base/"
        assertTrue(choose(pocket = true))
        assertEquals(PocketActivity::class.java, PocketMode.activity(app, app.glassworksRuntime))
        // Android would end the panel's task, in which the app may still wait before it restarts.
        assertEquals("not before the restart", listOf(0, 0), listOf(GenericParts.LAUNCHER, GenericParts.POCKET).map(::entry))
        pocketStarts()
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, entry(GenericParts.POCKET))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, entry(GenericParts.LAUNCHER))
        assertTrue(choose(pocket = false))
        assertEquals("not before the restart", PackageManager.COMPONENT_ENABLED_STATE_ENABLED, entry(GenericParts.POCKET))
        val c = Robolectric.buildActivity(MainActivity::class.java, Intent(app, MainActivity::class.java)).create()
        assertFalse(c.get().isFinishing)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, entry(GenericParts.POCKET))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, entry(GenericParts.LAUNCHER))
        c.destroy()
    }

    private fun pocketStarts() { opened = Robolectric.buildActivity(PocketActivity::class.java, Intent(app, PocketActivity::class.java)).create() }

    /** The app was ended after the mode was written and before Pocket had started: the old icon leads to Pocket, and then goes. */
    @Test fun anIconLeftFromTheOtherModeIsPutRightAtTheNextStart() {
        KioskPrefs(app).urlSetting = "$base/"
        assertTrue(choose(pocket = true))
        val old = Robolectric.buildActivity(MainActivity::class.java, Intent(Intent.ACTION_MAIN).setClassName(app.packageName, GenericParts.LAUNCHER)).create()
        assertEquals(listOf(PocketActivity::class.java.name), started())
        old.destroy()
        pocketStarts()
        assertEquals(listOf(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.COMPONENT_ENABLED_STATE_ENABLED), listOf(GenericParts.LAUNCHER, GenericParts.POCKET).map(::entry))
    }

    @Test fun itNeedsHomeAssistantsAddress() {
        assertNull(KioskPrefs(app).haBase)
        assertFalse(choose(pocket = true))
        assertFalse(PocketMode.on(app))
    }

    @Test fun theLegacyBuildHasNone() {
        fun runtime(id: String) = GenericApp.runtime(app.glassworks.frame, app.build, applicationId = id)
        fun parts(id: String) = runtime(id).app.pocket
        KioskPrefs(app).urlSetting = "$base/"
        choose(pocket = true)
        assertEquals("a panel even with the setting on", MainActivity::class.java, PocketMode.activity(app, runtime(GenericApp.LEGACY_APPLICATION_ID)))
        assertNull(parts(GenericApp.LEGACY_APPLICATION_ID))
        assertNull(parts("${GenericApp.LEGACY_APPLICATION_ID}.debug"))
        assertEquals(PocketActivity::class.java, parts(GenericApp.PLAY_APPLICATION_ID)?.activity)
        val manifest = RepoFiles.file("frames/generic-android/android/src/legacy/AndroidManifest.xml").readText()
        for (name in listOf(PocketActivity::class.java.name, GenericParts.POCKET)) {
            assertTrue(name, Regex("""android:name="${Regex.escape(name)}"\s+tools:node="remove"""").containsMatchIn(manifest))
        }
    }

    @Test fun eachModeHasItsOwnRenderer() {
        val prefs = KioskPrefs(app)
        prefs.urlSetting = "$base/"
        assertFalse(prefs.vitroEnabled)
        choose(pocket = true)
        assertTrue("Vitro, until someone turns it off", prefs.vitroEnabled)
        prefs.turnVitroOffAfterCrashes("made up", 0L)
        assertFalse("the crash guard turns it off in Pocket too", prefs.vitroEnabled)
        choose(pocket = false)
        assertFalse(prefs.vitroEnabled)
        assertNull("Pocket's crashes say nothing about the panel", prefs.vitroTurnedOff)
        prefs.vitroEnabled = true
        choose(pocket = true)
        assertFalse("still as it was in Pocket", prefs.vitroEnabled)
    }

    // ---- nothing in the background

    // Glassworks is the only launcher in this manifest. Returning to the panel must start its HOME task.
    private fun assertPanelHome() {
        val home = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_MAIN, home.action)
        assertTrue(home.hasCategory(Intent.CATEGORY_HOME))
        assertEquals(app.packageName, home.`package`)
        assertNull(home.component)
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun nothingStartsWithTheDevice() {
        KioskPrefs(app).urlSetting = "$base/"
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertEquals("a panel's service", KioskService::class.java.name, shadowOf(app).nextStartedService?.component?.className)
        assertPanelHome()

        choose(pocket = true)
        for (action in listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) BootReceiver().onReceive(app, Intent(action))
        KioskService.start(app)
        assertNull(shadowOf(app).nextStartedService)
        assertEquals(emptyList<String?>(), started())
    }

    @Test fun theServiceOfAPanelThatsUpStops() {
        KioskPrefs(app).urlSetting = "$base/"
        app.glassworksRuntime.device = GeckoShadows.allocate(PanelDevice::class.java) // as KioskService leaves it once it's up
        choose(pocket = true)
        app.glassworksRuntime.device = null
        assertEquals(KioskService::class.java.name, shadowOf(app).nextStoppedService?.component?.className)
    }

    /** Android ends an app whose service stops between startForegroundService and startForeground. */
    @Test fun aServiceStillOnItsWayKeepsItsPromiseAndEnds() {
        KioskPrefs(app).urlSetting = "$base/"
        choose(pocket = true)
        assertNull("not stopped before it's in the foreground", shadowOf(app).nextStoppedService)
        val c = Robolectric.buildService(KioskService::class.java).create()
        assertNotNull("in the foreground first", shadowOf(c.get()).lastForegroundNotification)
        assertTrue(shadowOf(c.get()).isStoppedBySelf)
        assertNull("no panel's device", app.glassworksRuntime.device)
        c.destroy()
    }

    @Test fun thePanelsActivityOpensPocketAndNothingElse() {
        KioskPrefs(app).urlSetting = "$base/"
        choose(pocket = true)
        val c = Robolectric.buildActivity(MainActivity::class.java, Intent(app, MainActivity::class.java).putExtra("mode", "panel")).create()
        assertTrue(c.get().isFinishing)
        val next = shadowOf(app).nextStartedActivity
        assertEquals(PocketActivity::class.java.name, next.component?.className)
        assertEquals("what adb asked for goes along", "panel", next.getStringExtra("mode"))
        assertNull(shadowOf(app).nextStartedService)
        assertEquals("no page of its own", 0, GeckoShadows.sessions.size)
        c.destroy()
    }

    @Test fun aStaleIconOpensThePanel() {
        val c = Robolectric.buildActivity(PocketActivity::class.java).create()
        assertTrue(c.get().isFinishing)
        assertPanelHome()
        assertEquals("the panel's icon never went", PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, entry(GenericParts.LAUNCHER))
        c.destroy()
    }

    // ---- an ordinary app

    @Test fun itsWindowIsAndroidsOwn() {
        val a = pocket()
        val flags = a.window.attributes.flags
        assertEquals("the screen sleeps as always", 0, flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        assertEquals("the status bar stays", 0, flags and WindowManager.LayoutParams.FLAG_FULLSCREEN)
        assertEquals("it turns as the phone does", ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, a.requestedOrientation)
        assertNull("no permission is asked for at start", shadowOf(a).lastRequestedPermission)
        assertNull("no service", shadowOf(app).nextStartedService)
    }

    @Test fun signedInItOpensTheDashboardWithHomeAssistantsHeaderAndSidebar() {
        pocket()
        assertEquals(listOf("$base/lovelace/0?external_auth=1"), loads())
        val port = GeckoShadows.FakePort("$base/lovelace/0", true)
        GeckoShadows.messageDelegate!!.onConnect(port)
        idle()
        val config = port.posted.single { it.optString("type") == "config" }.getJSONObject("config")
        assertFalse(config.getBoolean("hideHeader"))
        assertFalse(config.getBoolean("hideSidebar"))
    }

    /** The browser is told the homes' addresses, and says what it was told: not in a phone's log. */
    @Test fun thePhonesLogDoesntNameTheHomesTheBrowserKnows() {
        org.robolectric.shadows.ShadowLog.clear()
        pocket()
        val config = org.robolectric.shadows.ShadowLog.getLogs().map { it.msg.orEmpty() }.last { it.startsWith("Gecko config") }
        assertTrue(config, "layout." in config || "dom." in config)
        assertFalse(config, "192.0.2.10" in config)
        assertTrue("and it still has them", "192.0.2.10" in java.io.File(app.filesDir, "geckoview-config.yaml").readText())
    }

    @Test fun signedOutItOpensHomeAssistantsLoginPage() {
        pocket(signedIn = false)
        assertTrue(loads().toString(), loads().single().startsWith("$base/auth/authorize?"))
    }

    @Test fun afterSigningInBackNeverReachesTheLoginPage() {
        val a = pocket(signedIn = false)
        val login = session
        login.navigationDelegate!!.onCanGoBack(login, true)
        KioskPrefs(app).auth = StoredAuth(base, "$base/glassworks/", "made-up-refresh")
        HaAuth.signInStored("test")
        idle()
        assertEquals("$base/lovelace/0?external_auth=1", loads().last())
        assertTrue("a page of its own", login !== session)
        @Suppress("DEPRECATION") a.onBackPressed()
        assertTrue(shadowOf(a).isTaskMovedToBack)
    }

    @Test fun backGoesThroughThePageAndThenOutOfTheApp() {
        val a = pocket()
        session.navigationDelegate!!.onCanGoBack(session, true)
        @Suppress("DEPRECATION") a.onBackPressed()
        idle()
        assertTrue(GeckoShadows.events.toString(), GeckoShadows.events.any { it.endsWith("goBack") })
        assertFalse("still in the app", shadowOf(a).isTaskMovedToBack)

        session.navigationDelegate!!.onCanGoBack(session, false)
        @Suppress("DEPRECATION") a.onBackPressed()
        assertTrue(shadowOf(a).isTaskMovedToBack)
        assertFalse("kept warm, not closed", a.isFinishing)
    }

    @Test fun aFailedLoadIsTriedAgainOnlyWhileSomeoneIsLooking() {
        val a = pocket()
        session.progressDelegate!!.onPageStart(session, "$base/lovelace/0?external_auth=1")
        session.progressDelegate!!.onPageStop(session, false)
        idle()
        assertTrue(covered(a))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(11))
        assertEquals("again after its wait", 2, loads().size)

        session.progressDelegate!!.onPageStart(session, "$base/lovelace/0?external_auth=1")
        session.progressDelegate!!.onPageStop(session, false)
        idle()
        opened!!.pause().stop()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(5))
        assertEquals("not in the background", 2, loads().size)
        opened!!.restart().resume() // restart() starts it too
        idle()
        assertEquals("at once when it's back", 3, loads().size)
    }

    /** Vitro's own connection tries again after 1, 2, 4 and 8 seconds, and says each time that it failed. */
    @Test fun theCountdownGoesOnWhileVitroFailsAgain() {
        val a = pocket()
        session.progressDelegate!!.onPageStart(session, "$base/lovelace/0?external_auth=1")
        session.progressDelegate!!.onPageStop(session, false)
        fun left() = texts(a).single { it.startsWith("Trying again") }.filter(Char::isDigit).toInt()
        pass(3_000)
        val before = left()
        assertTrue("$before", before in 7..8)
        session.progressDelegate!!.onPageStop(session, false)
        pass(1_000)
        assertEquals("it never jumps back up", before - 1, left())
        pass(7_000)
        assertEquals("and the try comes when it said", 2, loads().size)
    }

    @Test fun tryNowTriesAtOnceOnAPageOfItsOwn() {
        val a = pocket()
        val first = session
        first.progressDelegate!!.onPageStart(first, "$base/lovelace/0?external_auth=1")
        first.progressDelegate!!.onPageStop(first, false)
        idle()
        views(loading(a)).filterIsInstance<android.widget.TextView>().single { it.text.toString() == "Try now" }.performClick()
        idle()
        assertTrue("a new page: the old one's connection may be waiting", first !== session)
        assertEquals("$base/lovelace/0?external_auth=1", loads().last())
        assertEquals(2, loads().size)
        assertTrue(covered(a))
    }

    @Test fun aLoadThatFailsAfterLeavingWaitsForSomeoneToLook() {
        pocket()
        session.progressDelegate!!.onPageStart(session, "$base/lovelace/0?external_auth=1")
        opened!!.pause().stop()
        session.progressDelegate!!.onPageStop(session, false)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(5))
        assertEquals("not in the background", 1, loads().size)
        opened!!.restart().resume()
        idle()
        assertEquals("at once when it's back", 2, loads().size)
    }

    @Test fun aPageAndroidEndsInTheBackgroundComesBackOnlyWithTheApp() {
        pocket()
        val first = session
        opened!!.pause().stop()
        first.contentDelegate!!.onKill(first)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(5))
        assertEquals("not in the background", 1, loads().size)
        opened!!.restart().resume()
        idle()
        assertEquals("$base/lovelace/0?external_auth=1", loads().last())
        assertEquals(2, loads().size)
        assertTrue("a new page", first !== session)
    }

    /** The wait for a page that never says it's ready ran on after the page was gone, and showed the empty one for good. */
    @Test fun aPageEndedBeforeItWasReadyComesBackToo() {
        val a = pocket()
        val first = session
        first.progressDelegate!!.onPageStart(first, "$base/lovelace/0?external_auth=1")
        first.progressDelegate!!.onPageStop(first, true)
        idle()
        opened!!.pause().stop()
        first.contentDelegate!!.onKill(first)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(5))
        assertTrue("still covered", covered(a))
        opened!!.restart().resume()
        idle()
        assertTrue("a new page", first !== session)
        assertEquals(2, loads().size)
    }

    @Test fun aPageThatRecoversByItselfIsNotLoadedAgain() {
        val a = pocket()
        session.progressDelegate!!.onPageStart(session, "$base/lovelace/0?external_auth=1")
        session.progressDelegate!!.onPageStop(session, false)
        idle()
        val port = GeckoShadows.FakePort("$base/lovelace/0", true)
        GeckoShadows.messageDelegate!!.onConnect(port)
        port.delegate!!.onPortMessage(JSONObject().put("type", "ready").put("why", "drawn").put("settleMs", 0), port)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(30))
        assertFalse(covered(a))
        pass(1_500)
        assertEquals("gone, and nothing left over the page", android.view.View.GONE, loading(a).visibility)
        assertEquals("whatever someone opened meanwhile stays", 1, loads().size)
    }

    // ---- on Vitro, as Pocket starts out

    /** Vitro is picked as the process starts: the setting is there before the app makes its engine. */
    private fun vitroPocket(): PocketActivity {
        app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()
        KioskPrefs(app).urlSetting = "$base/lovelace/0"
        assertTrue(app.glassworks.engine is VitroEngine)
        val c = Robolectric.buildActivity(PocketActivity::class.java, Intent(app, PocketActivity::class.java)).setup()
        opened = c
        idle()
        return c.get()
    }

    @Test fun backOnTheFirstLoginPageAsksForAnotherAddress() {
        val a = vitroPocket()
        fun nativeShown() = views(a.window.decorView).any { it.javaClass.simpleName == "VitroView" && it.isShown }
        pass(15_000) // Vitro's own view waits over a page that never says it's ready
        assertFalse("the browser shows the login page", nativeShown())
        // Nobody ever signed in to it: another address, in the setup. Never the dashboard nobody is signed in to.
        started()
        @Suppress("DEPRECATION") a.onBackPressed()
        idle()
        assertTrue(setupOpened())
        assertNull("no dashboard that nobody is signed in to", app.glassworks.engine.drawing()?.shown)
    }

    @Test fun startingWithTheDeviceMakesNoEngine() {
        app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertNull("no start for the crash guard to count", KioskPrefs(app).vitroStart)
    }

    private fun views(v: android.view.View): List<android.view.View> =
        listOf(v) + ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } }.orEmpty())

    // ---- several homes

    /** Another home at [base]'s own address, as another house's `homeassistant.local` is, signed in to. */
    private fun secondHome() = KioskPrefs(app).homes!!.add(base, "manual", "The other house", signIn = StoredAuth(base, "$base/glassworks/", "made-up-second"))!!

    @Test fun makingTheSecondHomeAPanelKeepsItsCookiesAndCardData() {
        val first = StoredAuth(base, "$base/glassworks/", "made-up-first")
        val second = StoredAuth(base, "$base/glassworks/", "made-up-second")
        val space = "second-login"
        GeckoPinHarness(prefs = { prefs ->
            prefs.urlSetting = "$base/"
            prefs.auth = first
            prefs.haSeen = true
            assertTrue(choose(pocket = true))
            HaAuth.init(app)
            assertTrue(HaPageStorage.of(app).put(base, """{"tab":"first"}"""))
            val other = prefs.homes!!.add(base, "manual", signIn = second, space = space)!!
            assertTrue(HaAuth.openHome(other.id))
            assertTrue(HaPageStorage.of(app).put(base, """{"tab":"second"}"""))
            assertTrue(choose(pocket = false))
        }).use { panel ->
            val prefs = KioskPrefs(app)
            assertEquals(second, prefs.auth)
            assertNull(prefs.homeId)
            assertEquals(listOf(space, "second"), listOf(panel.session.settings.contextId, HaPageStorage.of(app).items(base)?.optString("tab")))
            assertEquals(first, prefs.homesFile.signIn(prefs.homesFile.all.first().id))
        }
    }

    @Test fun aPanelFromBeforePocketKeepsItsSignInAndDefaultStorage() {
        val signed = StoredAuth(base, "$base/glassworks/", "made-up-panel")
        GeckoPinHarness(prefs = { prefs ->
            prefs.urlSetting = "$base/"
            prefs.auth = signed
            prefs.haSeen = true
            app.getSharedPreferences("ha_page_storage", 0).edit()
                .putString("copy", """{"origin":"$base","items":{"tab":"panel"}}""").commit()
        }).use { panel ->
            assertEquals(signed, KioskPrefs(app).auth)
            assertNull(panel.session.settings.contextId)
            assertEquals("panel", HaPageStorage.of(app).items(base)?.optString("tab"))
            assertTrue(app.getSharedPreferences("homes", 0).all.isEmpty())
        }
    }

    @Test fun eachHomeHasCookiesAndPageStorageOfItsOwn() {
        fun again() {
            opened!!.pause().stop().destroy()
            opened = Robolectric.buildActivity(PocketActivity::class.java, Intent(app, PocketActivity::class.java)).setup()
            idle()
        }
        pocket()
        assertNull("the first home has what the app kept so far", session.settings.contextId)
        val second = secondHome()
        assertTrue(HaAuth.openHome(second.id))
        again()
        assertEquals("the same address, apart", second.id, session.settings.contextId)
        assertTrue(HaAuth.removeHome(second.id))
        again()
        assertNull(session.settings.contextId)
        assertTrue(GeckoShadows.events.toString(), "storage.clear ${second.id}" in GeckoShadows.events)
        fun left() = KioskPrefs(app).homes!!.spacesGone
        assertEquals("only asked so far", listOf(second.id), left())
        GeckoShadows.events.clear()
        again() // the app ended before Gecko got to it
        assertTrue("asked again", "storage.clear ${second.id}" in GeckoShadows.events)
        session.progressDelegate!!.onPageStop(session, true)
        assertEquals("a page has loaded: that was before it", emptyList<String>(), left())
        GeckoShadows.events.clear()
        again()
        assertFalse("done once", GeckoShadows.events.any { "storage.clear" in it })
    }

    /** Pocket's setup came up over it, to add a home. Once. */
    private fun setupOpened() = PocketSetupActivity::class.java.name in started()

    /** A second home drawn by the browser, as [pocket]'s is here. */
    private fun secondInBrowser() = secondHome().also { h -> KioskPrefs(app).homes!!.change(h.id) { it.copy(vitro = false) } }

    @Test fun pickingAnotherHomeOpensItsDashboard() {
        val a = pocket()
        val first = KioskPrefs(app).homeId
        settings()
        assertFalse("one home: no list of them", "The other house" in texts(a))
        @Suppress("DEPRECATION") a.onBackPressed()
        idle()
        val second = secondInBrowser()
        KioskPrefs(app).homes!!.change(second.id) { it.copy(dashboard = "$base/cabin") }
        val old = settings()
        val (oldSession, late) = session to session.progressDelegate!!
        tap(a, "192.0.2.10")
        tap(a, "The other house")
        assertEquals(second.id, KioskPrefs(app).homeId)
        assertEquals("$base/cabin?external_auth=1", loads().last())
        assertEquals(second.id, session.settings.contextId)
        assertFalse("the settings are gone", "Add a home" in anywhere(a))

        // What the last home's page still had to say.
        late.onPageStop(oldSession, false)
        pass(2_000)
        assertFalse(texts(a).toString(), texts(a).any { it.startsWith("Can't reach") })
        old.delegate!!.onPortMessage(JSONObject().put("type", "haTheme").put("dark", true), old)
        old.delegate!!.onPortMessage(JSONObject().put("type", "settings"), old)
        idle()
        assertNull(KioskPrefs(app).haDark)
        assertFalse("Add a home" in anywhere(a))
        assertTrue(HaAuth.openHome(first!!))
        assertNull("nor is it kept for its own", KioskPrefs(app).haDark)
    }

    /** [act] with the app's own end counted instead of taken. */
    private fun ends(act: () -> Unit): Int {
        val exit = PocketActivity::class.java.getDeclaredField("exit").apply { isAccessible = true }
        val real = exit.get(null)
        var ended = 0
        exit.set(null, { ended++; Unit })
        try { act(); pass(6_000) } finally { exit.set(null, real) }
        return ended
    }

    /** A home that came after the browser started: it learns the new address while it runs, and forgets one that went. */
    @Test fun aHomeAtANewAddressOpensWithoutAnotherStart() {
        val a = pocket()
        val there = "http://192.0.2.77:8123"
        val homes = KioskPrefs(app).homes!!
        val second = homes.add(there, "manual", "The other house", signIn = StoredAuth(there, "$there/glassworks/", "made-up-second"))!!
        homes.change(second.id) { it.copy(vitro = false) }
        fun prefs() = GeckoShadows.events.filter { it.startsWith("pref ") }
        assertEquals(emptyList<String>(), prefs())
        assertEquals(0, ends { settings(); tap(a, "192.0.2.10"); tap(a, "The other house") })
        assertEquals(second.id, KioskPrefs(app).homeId)
        assertEquals("$there/?external_auth=1", loads().last())
        assertEquals("both, as a start would have it", setOf("192.0.2.10", "192.0.2.77"), GeckoShadows.secureHosts.split(",").toSet())
        val order = GeckoShadows.events
        assertTrue("first the address, then the page", order.indexOfLast { it.startsWith("pref ") } < order.indexOfLast { ".load $there" in it })
        assertEquals(1, prefs().size)

        assertEquals("and back: it has both", 0, ends { HaAuth.openHome(homes.all.first { it.id != second.id }.id) })
        assertEquals(1, prefs().size)
    }

    /** On Vitro too, which Pocket starts out with. */
    @Test fun onVitroAHomeAtANewAddressNeedsNoOtherStartEither() {
        KioskPrefs(app).auth = StoredAuth(base, "$base/glassworks/", "made-up-refresh")
        val a = vitroPocket()
        val there = "http://192.0.2.77:8123"
        val second = KioskPrefs(app).homes!!.add(there, "manual", "The other house", signIn = StoredAuth(there, "$there/glassworks/", "made-up-second"))!!
        val changeHome = PocketActivity::class.java.getDeclaredMethod("changeHome", Function0::class.java).apply { isAccessible = true }
        assertEquals(0, ends { changeHome.invoke(a, { HaAuth.openHome(second.id); Unit }); idle() })
        assertEquals(second.id, KioskPrefs(app).homeId)
        assertTrue("192.0.2.77" in app.glassworks.engine.started!!.secureHosts)
    }

    private fun leavingAnHttpBackup(answer: String) = withHomeAssistant { ha ->
        ha.facts = null
        on("home")
        atHome(inside = remote, outside = null)
        drawn()
        val homes = KioskPrefs(app).homes!!
        val backup = HomeRoute(Where.AT_HOME, HomeAddress(local, "manual", checked = true))
        assertTrue(homes.change(homes.current!!.id) {
            it.copy(baseAt = Where.AWAY, alternatives = listOf(backup), baseIndex = 1, customOrder = true)
        })
        leaveAndComeBack { on("home") }
        assertTrue(loads().last(), loads().last().startsWith("$local/"))
        assertTrue("homeassistant.local" in GeckoShadows.secureHosts.split(","))
        drawn()
        val before = loads().size
        GeckoShadows.prefAnswer = answer
        val restarts = ends { on(null); networkSays() }
        assertFalse("homeassistant.local" in KioskPrefs(app).engineHosts())
        if (answer == "ok") {
            assertEquals(0, restarts)
            assertFalse("homeassistant.local" in GeckoShadows.secureHosts.split(","))
            assertEquals("$remote/lovelace/0?external_auth=1", loads().drop(before).single())
        } else {
            assertEquals("the browser must drop its old HTTP exception before loading HTTPS", 1, restarts)
            assertEquals("no page in the old runtime", before, loads().size)
        }
    }

    @Test fun aConfirmedHostRemovalOpensHttpsWithoutRestarting() = leavingAnHttpBackup("ok")

    @Test fun aFailedHostRemovalRequiresANewBrowser() = leavingAnHttpBackup("fail")

    @Test fun anUnconfirmedHostRemovalRequiresANewBrowser() = leavingAnHttpBackup("never")

    @Test fun aBrowserThatWontTakeTheAddressStartsTheAppAgain() {
        val a = pocket()
        val there = "http://192.0.2.77:8123"
        val homes = KioskPrefs(app).homes!!
        val second = homes.add(there, "manual", "The other house", signIn = StoredAuth(there, "$there/glassworks/", "made-up-second"))!!
        homes.change(second.id) { it.copy(vitro = false) }
        GeckoShadows.prefAnswer = "never"
        settings()
        tap(a, "192.0.2.10")
        val before = loads().size
        assertEquals(1, ends { tap(a, "The other house") })
        assertEquals("no page before that", before, loads().size)
    }

    /** adb moves a shown dashboard to an address the browser already takes for a safe one: nobody sees the empty page between. */
    @Test fun anotherAddressOverAdbIsCoveredUntilItsPageComes() {
        val a = pocket()
        drawn()
        pass(1_000)
        assertFalse(covered(a))
        val there = "https://ha.example"
        opened!!.newIntent(Intent(app, PocketActivity::class.java).putExtra("url", "$there/lovelace/0"))
        session.progressDelegate!!.onPageStart(session, "$there/lovelace/0")
        pass(100)
        assertTrue("the connecting screen", covered(a))
        assertTrue(loads().last(), loads().last().startsWith(there))
    }

    /** From one home to the next and on, as a swipe does it, before the browser has answered: only the last one opens. */
    @Test fun twoHomesFurtherWhileTheBrowserTakesItsTimeOpensOnlyTheSecond() {
        val a = pocket()
        val changeHome = PocketActivity::class.java.getDeclaredMethod("changeHome", Function0::class.java).apply { isAccessible = true }
        fun open(id: String) { changeHome.invoke(a, { HaAuth.openHome(id); Unit }); idle() }
        val homes = KioskPrefs(app).homes!!
        val (second, third) = listOf("192.0.2.77", "192.0.2.78").map { host ->
            homes.add("http://$host:8123", "manual", host, signIn = StoredAuth("http://$host:8123", "http://$host:8123/glassworks/", "made-up-$host"))!!
                .also { h -> homes.change(h.id) { it.copy(vitro = false) } }
        }
        GeckoShadows.prefAnswer = "never"
        val before = loads().size
        assertEquals(0, ends {
            open(second.id)
            assertTrue("the last home's page is gone meanwhile", GeckoShadows.events.last { it.endsWith(".close") || ".load " in it }.endsWith(".close"))
            GeckoShadows.prefAnswer = "ok"
            open(third.id)
        })
        assertEquals(listOf("http://192.0.2.78:8123/?external_auth=1"), loads().drop(before))
        assertEquals(third.id, KioskPrefs(app).homeId)
        assertEquals(setOf("192.0.2.10", "192.0.2.77", "192.0.2.78"), GeckoShadows.secureHosts.split(",").toSet())
    }

    /** Someone adds a home and backs out before the browser has answered: its address isn't left on the list. */
    @Test fun aHomeAddedAndGoneAgainLeavesNoAddressBehind() {
        val a = pocket()
        val changeHome = PocketActivity::class.java.getDeclaredMethod("changeHome", Function0::class.java).apply { isAccessible = true }
        fun open(id: String) { changeHome.invoke(a, { HaAuth.openHome(id); Unit }); idle() }
        val homes = KioskPrefs(app).homes!!
        val first = homes.current!!.id
        val second = homes.add("http://192.0.2.77:8123", "manual", "The other house")!!
        fun prefs() = GeckoShadows.events.filter { it.startsWith("pref ") }.map { it.substringAfter("=").split(",").toSet() }
        GeckoShadows.prefAnswer = "never"
        val before = loads().size
        assertEquals(0, ends {
            open(second.id)
            assertEquals(listOf(setOf("192.0.2.10", "192.0.2.77")), prefs())
            assertEquals("its page waits", before, loads().size)
            GeckoShadows.prefAnswer = "ok"
            open(first)
        })
        assertNull("nobody signed in to it: gone", KioskPrefs(app).homes!!.get(second.id))
        assertEquals("the browser was told again", setOf("192.0.2.10"), prefs().last())
        assertEquals("192.0.2.10", GeckoShadows.secureHosts)
    }

    @Test fun aHomeWithTheOtherRendererStartsTheAppAgain() {
        val a = pocket()
        secondHome() // Vitro's, as a home starts out
        val real = exit.get(null)
        var ended = 0
        exit.set(null, { ended++; Unit })
        try {
            settings()
            tap(a, "192.0.2.10")
            val before = loads().size
            tap(a, "The other house")
            pass(6_000) // Gecko saves its add-ons first
            assertEquals(1, ended)
            assertEquals("no page in the wrong one", before, loads().size)
        } finally {
            exit.set(null, real)
        }
    }

    /** Home Assistant ends the open home's sign-in ([refusing] answers for it), and the app hears it on its next token. */
    private fun endedAt(refusing: (String) -> Unit) {
        val server = dev.glassworks.web.HttpServer(0, { dev.glassworks.web.HttpResponse.text(400, """{"error":"invalid_grant"}""") }, java.net.InetAddress.getLoopbackAddress())
        server.start()
        try {
            refusing("http://127.0.0.1:${server.localPort}")
            val done = java.util.concurrent.CountDownLatch(1)
            HaAuth.accessToken(force = true) { done.countDown() }
            assertTrue(done.await(10, java.util.concurrent.TimeUnit.SECONDS))
            idle()
        } finally {
            server.stop()
        }
    }

    /** The open home, and with [shared] the second one too, at [at]. */
    private fun moveTo(at: String, second: String?, shared: Boolean) {
        val homes = KioskPrefs(app).homes!!
        for (h in homes.all) if (h.id != second || shared) {
            homes.change(h.id) { it.copy(dashboard = "$at/", address = null) }
            homes.keepSignIn(h.id, StoredAuth(at, "$at/glassworks/", "made-up-${h.id}"))
        }
    }

    private fun awaitLoginPage() {
        val end = System.nanoTime() + 10_000_000_000L
        while ("/auth/authorize?" !in loads().last() && System.nanoTime() < end) { Thread.sleep(10); idle() }
        assertTrue(loads().last(), "/auth/authorize?" in loads().last())
    }

    /** At a friend's, say, whose Home Assistant has the same address. Or the sign-in is over, and it's one tap to a new one. */
    @Test fun withOneHomeItAsksWhetherThisIsIt() {
        val a = pocket()
        val home = KioskPrefs(app).homeId!!
        endedAt { moveTo(it, second = null, shared = false) }
        assertTrue(texts(a).toString(), "Are you at 127.0.0.1?" in texts(a))
        assertFalse("nothing is said of another home", texts(a).any { "another home" in it })
        assertNotNull(KioskPrefs(app).homes!!.signIn(home))
        tap(a, "Sign in here again")
        awaitLoginPage()
        assertNull(KioskPrefs(app).homes!!.signIn(home))
    }

    @Test fun overHttpsARefusalOpensTheLoginPageAtOnceAlsoWithOtherHomes() {
        val a = pocket()
        val home = KioskPrefs(app).homeId!!
        val second = secondInBrowser()
        val http = HaAuth::class.java.getDeclaredField("http").apply { isAccessible = true }
        val real = http.get(null)
        http.set(null, object : dev.glassworks.auth.HttpPoster {
            override fun postForm(url: String, body: String) = 400 to """{"error":"invalid_grant"}"""
            override fun get(url: String, maxBytes: Int) = -1 to ""
        })
        try {
            endedAt { moveTo("https://ha.example", second.id, shared = false) }
        } finally {
            http.set(null, real)
        }
        awaitLoginPage()
        assertTrue(loads().toString(), loads().last().startsWith("https://ha.example/"))
        assertNull(KioskPrefs(app).homes!!.signIn(home))
        assertEquals("its own, not the other home", home, KioskPrefs(app).homeId)
        assertFalse(texts(a).toString(), "Which home are you in?" in texts(a))
    }

    @Test fun withTwoHomesAtTwoAddressesItAsksTheSame() {
        val a = pocket()
        val home = KioskPrefs(app).homeId!!
        val second = secondInBrowser()
        endedAt { moveTo(it, second.id, shared = false) }
        assertTrue(texts(a).toString(), "Which home are you in?" in texts(a))
        tap(a, "The other house")
        assertEquals(second.id, KioskPrefs(app).homeId)
        assertNotNull("kept", KioskPrefs(app).homes!!.signIn(home))
    }

    @Test fun withTwoHomesAtOneAddressItAsksWhichHouseThisIs() {
        val a = pocket()
        val first = KioskPrefs(app).homeId!!
        val second = secondInBrowser()
        endedAt { moveTo(it, second.id, shared = true) }
        val before = loads().size
        assertTrue(texts(a).toString(), "Which home are you in?" in texts(a) && "The other house" in texts(a))
        assertNotNull("kept until someone says", KioskPrefs(app).homes!!.signIn(first))
        assertEquals("no login page of a house nobody is in", before, loads().size)
        @Suppress("DEPRECATION") a.onBackPressed()
        assertFalse("not answered", "Sign in here again" in texts(a))
        assertTrue("and there's a way back to it", "Which home are you in?" in texts(a))
        tap(a, "Which home are you in?")
        assertTrue(texts(a).toString(), "Sign in here again" in texts(a))
        @Suppress("DEPRECATION") a.onBackPressed()
        opened!!.pause().stop().restart().resume()
        idle()
        assertTrue("asked again as the app comes back", "Sign in here again" in texts(a))
        assertEquals("and tried again, on a page that hasn't given up", before + 1, loads().size)
        tap(a, "Sign in here again")
        awaitLoginPage()
        assertNull(KioskPrefs(app).homes!!.signIn(first))
        assertEquals(first, KioskPrefs(app).homeId)
        assertFalse("Which home are you in?" in texts(a))
        assertNotNull("the other house's stays", KioskPrefs(app).homes!!.signIn(second.id))
    }

    /** Home again while someone is on the way to another one: the question behind that is no longer one. */
    @Test fun backClosesTheQuestionOnceItAnsweredItself() {
        val a = pocket()
        var here = false
        val server = dev.glassworks.web.HttpServer(0, {
            if (here) dev.glassworks.web.HttpResponse.text(200, """{"access_token":"made-up","expires_in":1800,"token_type":"Bearer"}""")
            else dev.glassworks.web.HttpResponse.text(400, """{"error":"invalid_grant"}""")
        }, java.net.InetAddress.getLoopbackAddress())
        server.start()
        fun token(force: Boolean) {
            val done = java.util.concurrent.CountDownLatch(1)
            HaAuth.accessToken(force) { done.countDown() }
            assertTrue(done.await(10, java.util.concurrent.TimeUnit.SECONDS))
            idle()
        }
        try {
            val away = KioskPrefs(app).homes!!.add("https://ha.example", "manual", "The office", signIn = StoredAuth("https://ha.example", "https://ha.example/glassworks/", "made-up-office"))!!
            moveTo("http://127.0.0.1:${server.localPort}", second = away.id, shared = false)
            token(force = true)
            started()
            tap(a, "Add a home")
            assertTrue(setupOpened())
            assertTrue("still to be answered", "Sign in here again" in texts(a))
            tap(a, "Open another home")
            assertTrue(texts(a).toString(), "The office" in texts(a))
            back(a)
            assertTrue("still to be answered", "Sign in here again" in texts(a))
            tap(a, "Open another home")
            here = true
            HaAuth.lookAgain()
            token(force = false)
            assertTrue("what someone is at stays", "The office" in texts(a))
            back(a)
            assertNull("no question whose answer does nothing", finder(a))
        } finally {
            server.stop()
        }
    }

    /** Someone may be home by now, and says so: that's no time to wait for the next look. */
    @Test fun tryNowAsksARefusedHomeAgainToo() {
        val a = pocket()
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val server = dev.glassworks.web.HttpServer(0, { asked.incrementAndGet(); dev.glassworks.web.HttpResponse.text(400, """{"error":"invalid_grant"}""") }, java.net.InetAddress.getLoopbackAddress())
        server.start()
        fun token(force: Boolean): Int {
            val done = java.util.concurrent.CountDownLatch(1)
            HaAuth.accessToken(force) { done.countDown() }
            assertTrue(done.await(10, java.util.concurrent.TimeUnit.SECONDS))
            idle()
            return asked.get()
        }
        try {
            moveTo("http://127.0.0.1:${server.localPort}", second = null, shared = false)
            val before = token(force = true)
            assertTrue("$before", before > 0)
            back(a)
            session.progressDelegate!!.onPageStart(session, loads().last())
            session.progressDelegate!!.onPageStop(session, false)
            pass(3_000)
            assertTrue(texts(a).toString(), "Not at this home?" in texts(a))
            assertEquals("it isn't asked over and over", before, token(force = false))
            tap(a, "Try now")
            assertTrue("at once", token(force = false) > before)
        } finally {
            server.stop()
        }
    }

    @Test fun signingOutGoesToAHomeThatsStillSignedIn() {
        pocket()
        val first = KioskPrefs(app).homeId!!
        val second = secondInBrowser()
        val done = java.util.concurrent.CountDownLatch(1)
        HaAuth.signOut("test") { done.countDown() }
        assertTrue(done.await(10, java.util.concurrent.TimeUnit.SECONDS))
        idle()
        assertEquals(second.id, KioskPrefs(app).homeId)
        assertEquals("$base/?external_auth=1", loads().last())
        assertNull("that one is signed out, and still there", KioskPrefs(app).homes!!.signIn(first))
        assertNotNull(KioskPrefs(app).homes!!.get(first))
    }

    @Test fun removingAHomeAsksFirstAndTheLastOneLeavesTheWayToANewOne() {
        val a = pocket()
        val first = KioskPrefs(app).homeId!!
        val second = secondInBrowser()
        settings()
        tap(a, "Remove this home")
        assertEquals("asked, not done", first, KioskPrefs(app).homeId)
        tap(a, "Remove")
        assertEquals(listOf(second.id), KioskPrefs(app).homes!!.all.map { it.id })
        assertEquals("$base/?external_auth=1", loads().last())
        settings()
        tap(a, "Remove this home")
        tap(a, "Remove")
        assertEquals(0, KioskPrefs(app).homes!!.all.size)
        assertTrue("on to a new one", setupOpened())
    }

    @Test fun aHomeThatsBeingAddedHasItsLoginPageApartAndBackForgetsIt() {
        val server = dev.glassworks.web.HttpServer(0, { dev.glassworks.web.HttpResponse.text(200, """{"name":"Home Assistant"}""") }, java.net.InetAddress.getLoopbackAddress())
        server.start()
        val a = pocket()
        val first = KioskPrefs(app).homeId!!
        settings()
        started()
        tap(a, "Add a home")
        assertTrue(setupOpened())
        val c = Robolectric.buildActivity(PocketSetupActivity::class.java, PocketSetupActivity.addHome(app)).setup()
        try {
            opened!!.pause().stop()
            pass(12_000)
            val s = c.get()
            fun said() = views(s.window.decorView).filterIsInstance<android.widget.TextView>().filter { it.isShown }
            await("the way to type") { said().firstOrNull { it.text.toString() in listOf("Type the address instead", "Type its address") } }.performClick()
            await("the address") { said().firstOrNull { it is android.widget.EditText } }
            said().filterIsInstance<android.widget.EditText>().single().setText("127.0.0.1:${server.localPort}")
            said().last { it.text.toString() == "Connect" }.performClick()
            val before = loads().size
            await("the login page") { true.takeIf { loads().size > before } }
            assertTrue(loads().last(), loads().last().startsWith("http://127.0.0.1:${server.localPort}/auth/authorize?"))
            val place = session.settings.contextId
            assertNotNull("not in the open home's cookies", place)
            assertTrue("the dashboard went first", a.isFinishing)
            assertFalse("it isn't cleared under someone's hands", "storage.clear $place" in GeckoShadows.events)
            assertEquals(listOf(first), KioskPrefs(app).homes!!.all.map { it.id })
            @Suppress("DEPRECATION") repeat(3) { s.onBackPressed(); idle() }
            assertEquals(listOf(PocketActivity::class.java.name), started())
            assertEquals("nobody signed in to it", listOf(first), KioskPrefs(app).homes!!.all.map { it.id })
            opened!!.destroy()
            opened = Robolectric.buildActivity(PocketActivity::class.java, Intent(app, PocketActivity::class.java)).setup()
            idle()
            assertEquals("$base/lovelace/0?external_auth=1", loads().last())
            assertNull(session.settings.contextId)
            assertTrue("what that page left goes", "storage.clear $place" in GeckoShadows.events)
        } finally {
            c.pause().stop().destroy()
            server.stop()
        }
    }

    @Test fun aHomeOutOfReachLeavesTheWayToTheOthers() {
        val a = pocket()
        fun fail() {
            session.progressDelegate!!.onPageStart(session, "$base/lovelace/0?external_auth=1")
            session.progressDelegate!!.onPageStop(session, false)
            pass(3_000) // the first start waits for its splash too
        }
        fail()
        assertFalse("one home: no other to open", "Open another home" in texts(a))
        started()
        tap(a, "Use another address")
        assertTrue(setupOpened())
        assertTrue("back where it was", "Use another address" in texts(a))
        session.progressDelegate!!.onPageStart(session, "$base/lovelace/0?external_auth=1")
        pass(3_000)
        assertFalse("it tries again", "Try now" in texts(a))
        assertTrue("which may take long, and there's still a way out", "Use another address" in texts(a))
        val second = secondInBrowser()
        fail()
        tap(a, "Open another home")
        tap(a, "The other house")
        assertEquals(second.id, KioskPrefs(app).homeId)
        assertEquals("$base/?external_auth=1", loads().last())
        assertFalse(texts(a).toString(), "Open another home" in texts(a))
    }

    // ---- its addresses

    /** The open home's Home Assistant, and what [there] answers at every other address: its own words, another's, or nothing. */
    private inner class HomeAssistant {
        val words = """{"latitude":52.5,"longitude":13.4,"location_name":"Harbour House","time_zone":"Europe/Berlin","version":"2026.12.0"}"""
        @Volatile var there: String? = words
        @Volatile var answers: (String) -> Boolean = { true }
        /** It still answers where the app has it. */
        @Volatile var up = true
        /** What it says of its addresses; null while it hasn't. */
        @Volatile var facts: HomeFacts? = HomeFacts(null, null, null, null)
        val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
        /** Where a sign-in went. */
        val sent = java.util.concurrent.CopyOnWriteArrayList<String>()
        private val before = listOf("http", "homeProofClient", "homeFactsClient").associateWith { haAuth(it).get(null) }

        init {
            haAuth("http").set(null, object : dev.glassworks.auth.HttpPoster {
                override fun postForm(url: String, body: String): Pair<Int, String> {
                    sent += url
                    return (if (up) 200 else -1) to """{"access_token":"made-up","refresh_token":"made-up-there","expires_in":1800,"token_type":"Bearer"}"""
                }
                override fun get(url: String, maxBytes: Int): Pair<Int, String> {
                    asked += url
                    if (!answers(url)) return -1 to ""
                    val words = there ?: return -1 to ""
                    return 200 to if (url.endsWith("/manifest.json")) """{"name":"Home Assistant"}""" else words
                }
            })
            haAuth("homeProofClient").set(null, { _: String, _: String -> if (up) HomeProof(HomeProof.mark(words)!!, "/api/config?authSig=made-up", localOnly = false) else null })
            haAuth("homeFactsClient").set(null, { _: String, _: String -> facts })
        }

        fun end() = before.forEach { (name, was) -> haAuth(name).set(null, was) }
    }
    /** One that says itself what [atHome]'s address for outside is. Else it's dropped, as one it no longer has. */
    private fun withBothAddresses(test: (HomeAssistant) -> Unit) = withHomeAssistant { ha -> ha.facts = HomeFacts(null, remote, null, null); test(ha) }
    private fun withHomeAssistant(test: (HomeAssistant) -> Unit) = HomeAssistant().let { try { test(it) } finally { it.end() } }

    private fun field(a: Activity) = views(front(a)).filterIsInstance<android.widget.EditText>().single()
    private fun type(a: Activity, words: String) { field(a).setText(words); tap(a, "Save") }
    private fun awaitText(a: Activity, words: String) = await("$words: ${texts(a)}") { idle(); true.takeIf { texts(a).any { it.startsWith(words) } } }

    /** [pocket], with a sign-in made at a name: one from [base], an IP address out on the internet, Home Assistant only takes there. */
    private fun signedInByName() = pocket().also {
        val homes = KioskPrefs(app).homes!!
        homes.keepSignIn(homes.current!!.id, StoredAuth(base, "http://homeassistant.local:8123/glassworks/", "made-up-refresh"))
    }

    @Test fun aSignInMadeAtAnIpAddressStaysThere() = withHomeAssistant {
        val a = pocket()
        settings()
        tap(a, "Addresses")
        tap(a, "Add an address")
        tap(a, "At home")
        type(a, "ha.example.com")
        awaitText(a, "Your sign-in only works at 192.0.2.10")
        assertTrue(KioskPrefs(app).homes!!.current!!.alternatives.isEmpty())
    }

    @Test fun bothAddressesShowAndCanBeChanged() = withHomeAssistant { ha ->
        ha.facts = null
        val a = signedInByName()
        val id = KioskPrefs(app).homeId!!
        fun other() = KioskPrefs(app).homes!!.get(id)!!.alternatives.firstOrNull()?.address
        settings()
        tap(a, "Addresses")
        assertTrue(texts(a).toString(), listOf("Add an address", "Away from home", base, "You signed in here").all { it in texts(a) })
        assertTrue("it says what plain http means", texts(a).any { it.startsWith("Without https") })
        fun ink(words: String) = views(front(a)).filterIsInstance<android.widget.TextView>().single { it.isShown && it.text.startsWith(words) }.currentTextColor
        assertEquals("quietly: the address works", ink("You signed in here"), ink("Without https"))
        assertTrue("not that there is none", texts(a).any { it.startsWith("Home Assistant hasn't said yet") })
        back(a)
        ha.facts = HomeFacts(null, null, null, null)
        settings()
        tap(a, "Addresses")
        awaitText(a, "This app connects over the internet")

        tap(a, "Add an address")
        tap(a, "At home")
        val title = views(front(a)).filterIsInstance<android.widget.TextView>().single { it.text.toString() == "At home" }
        assertEquals("TalkBack says what's in it, and what it's for", field(a).id, title.labelFor)
        assertNull(field(a).contentDescription)
        type(a, "not an address")
        assertTrue(texts(a).toString(), "That doesn't look like an address. Try something like homeassistant.local:8123." in texts(a))
        ha.there = ha.words.replace("Harbour House", "Cabin")
        type(a, "http://127.0.0.1:8123")
        awaitText(a, "That's a different Home Assistant")
        assertNull("nothing is kept", other())
        assertNotNull("and the sign-in is", KioskPrefs(app).homes!!.signIn(id))
        ha.there = ha.words
        type(a, "http://127.0.0.1:8123")
        await("kept") { idle(); other() }
        assertEquals("http://127.0.0.1:8123", KioskPrefs(app).homes!!.get(id)!!.atHome)
        assertTrue(other()!!.checked)
        assertTrue(texts(a).toString(), "You typed this" in texts(a) && "None yet" !in texts(a))
        assertEquals("the page is where it was", 1, loads().size)

        tap(a, "Away from home")
        assertFalse(KioskPrefs(app).homes!!.get(id)!!.address?.plain == true)
        KioskPrefs(app).homes!!.change(id) { it.copy(networks = emptyList(), sure = null) } // out: at home it would open at the new one there
        tap(a, "Allow HTTP away from home")
        await("their word for plain http") { idle(); true.takeIf { KioskPrefs(app).homes!!.get(id)!!.address?.plain == true } }
        settings()
        tap(a, "Addresses")
        tap(a, "Away from home")
        type(a, "192.168.1.10")
        assertTrue(texts(a).toString(), "That address only works at home." in texts(a))
        back(a)
        KioskPrefs(app).homes!!.change(id) { it.copy(alternatives = it.alternatives.map { route -> route.copy(address = route.address.copy(checked = false)) }) }
        idle()
        assertTrue(texts(a).toString(), texts(a).any { it.startsWith("Not checked yet") })
        tap(a, "At home")
        tap(a, "Forget this address")
        assertNull(other())
        assertTrue("At home" !in texts(a) && "Add an address" in texts(a))
        back(a)
        assertFalse("Addresses" in anywhere(a))
        assertFalse("still in the app", shadowOf(a).isTaskMovedToBack)
    }

    /** A name on the internet may lead nowhere but home: only whoever lives there knows. */
    @Test fun aNameCanBeTheOneAtHome() = withHomeAssistant {
        val a = signedInByName()
        settings()
        tap(a, "Addresses")
        tap(a, "Add an address")
        tap(a, "At home")
        type(a, "ha.example.com")
        await("kept") { idle(); KioskPrefs(app).homes!!.current!!.atHome?.takeIf { it == "https://ha.example.com" } }
        assertEquals(base, KioskPrefs(app).homes!!.current!!.away)
    }

    @Test fun nothingElseCanBeTypedWhileItsChecked() = withHomeAssistant {
        val a = signedInByName()
        settings()
        tap(a, "Addresses")
        tap(a, "Add an address")
        tap(a, "At home")
        field(a).setText("http://127.0.0.1:8123")
        views(front(a)).filterIsInstance<android.widget.TextView>().last { it.text.toString() == "Save" }.performClick()
        assertFalse(field(a).isEnabled)
        back(a)
        idle()
        assertTrue("gone back: nothing is kept, whatever came", KioskPrefs(app).homes!!.current!!.alternatives.isEmpty())
    }

    /** Runs [test] with this process's end counted instead. */
    private fun countingEnds(test: (ended: () -> Int) -> Unit) {
        val real = exit.get(null)
        var ended = 0
        exit.set(null, { ended++; Unit })
        try { test { ended } } finally { exit.set(null, real) }
    }

    /** The one the page is on: the app goes there, signed in as before. The browser learns a plain http one while it runs. */
    @Test fun theAddressItWasSignedInAtCanMove() = withHomeAssistant {
        countingEnds { ended ->
            val a = signedInByName()
            settings()
            tap(a, "Addresses")
            tap(a, "Away from home")
            type(a, "https://harbour.example")
            await("the page moved: ${loads()}") { idle(); true.takeIf { loads().last() == "https://harbour.example/lovelace/0?external_auth=1" } }
            assertEquals("https://harbour.example", KioskPrefs(app).auth?.haBase)
            assertEquals(0, ended())
            drawn()
            settings("https://harbour.example/lovelace/0")
            tap(a, "Addresses")
            assertTrue(texts(a).toString(), "You typed this" in texts(a) && "You signed in here" !in texts(a))
            tap(a, "Away from home")
            type(a, "http://harbour.example:8123")
            await("the page moved: ${loads()}") { idle(); true.takeIf { loads().last() == "http://harbour.example:8123/lovelace/0?external_auth=1" } }
            assertEquals("http://harbour.example:8123", KioskPrefs(app).haBase)
            assertTrue(GeckoShadows.secureHosts, "harbour.example" in GeckoShadows.secureHosts.split(","))
            val order = GeckoShadows.events
            assertTrue("first the address, then the page", order.indexOfLast { it.startsWith("pref ") } < order.indexOfLast { ".load http://harbour.example" in it })
            pass(6_000)
            assertEquals("the app never started again", 0, ended())
        }
    }

    /** A page waits for the browser to know its address, and someone goes to sign in at another one: that page doesn't come over it. */
    @Test fun theLoginPageAtANewAddressIsntCoveredByAPageThatWaited() {
        val a = pocket()
        val there = "http://192.0.2.77:8123"
        val homes = KioskPrefs(app).homes!!
        val second = homes.add(there, "manual", "The other house", signIn = StoredAuth(there, "$there/glassworks/", "made-up-second"))!!
        homes.change(second.id) { it.copy(vitro = false) }
        val changeHome = PocketActivity::class.java.getDeclaredMethod("changeHome", Function0::class.java).apply { isAccessible = true }
        val signInThere = PocketActivity::class.java.getDeclaredMethod("signInThere", HomeRoute::class.java, HomeRoute::class.java).apply { isAccessible = true }
        GeckoShadows.prefAnswer = "never"
        assertEquals(0, ends {
            changeHome.invoke(a, { HaAuth.openHome(second.id); Unit })
            signInThere.invoke(a, null, HomeRoute(Where.AWAY, HomeAddress("https://harbour.example", "manual")))
        })
        assertTrue(loads().last(), loads().last().startsWith("https://harbour.example/auth/authorize?"))
        assertEquals("the browser wasn't asked for that one", 1, GeckoShadows.events.count { it.startsWith("pref ") })
    }

    /** Nothing answers at the old address, so nothing can say whether it's the same one. No sign-in goes there: someone makes a new one. */
    @Test fun aHomeAssistantThatMovedAwayIsSignedInToAnew() = withHomeAssistant { ha ->
        val a = signedInByName()
        val before = KioskPrefs(app).auth
        ha.up = false
        settings()
        tap(a, "Addresses")
        tap(a, "Away from home")
        assertFalse("Sign in there" in texts(a))
        type(a, "https://harbour.example")
        awaitText(a, "Your Home Assistant no longer answers")
        tap(a, "Sign in there")
        assertTrue(loads().last(), loads().last().startsWith("https://harbour.example/auth/authorize?"))
        assertEquals("the home is as it was until then", before, KioskPrefs(app).auth)
        back(a)
        assertEquals("and Back leads there", "$base/lovelace/0?external_auth=1", loads().last())

        settings()
        tap(a, "Addresses")
        tap(a, "Away from home")
        type(a, "https://harbour.example")
        awaitText(a, "Your Home Assistant no longer answers")
        tap(a, "Sign in there")
        ha.up = true
        val state = loads().last().substringAfter("&state=").substringBefore('&')
        val callback = GeckoShadows.allocate(org.mozilla.geckoview.GeckoSession.NavigationDelegate.LoadRequest::class.java)
        fun set(name: String, value: Any) = GeckoShadows.setField(callback, callback.javaClass, name, value)
        set("uri", "https://harbour.example/glassworks/callback?code=made-up&state=$state")
        set("target", org.mozilla.geckoview.GeckoSession.NavigationDelegate.TARGET_WINDOW_CURRENT)
        session.navigationDelegate!!.onLoadRequest(session, callback)
        await("signed in there: ${loads()}") { idle(); true.takeIf { loads().last() == "https://harbour.example/lovelace/0?external_auth=1" } }
        assertEquals(StoredAuth("https://harbour.example", "https://harbour.example/glassworks/", "made-up-there"), KioskPrefs(app).auth)
        assertEquals("the same home", 1, KioskPrefs(app).homes!!.all.size)
    }

    // ---- three fingers

    private fun fingers(a: Activity) = dev.glassworks.testing.Fingers(a::dispatchTouchEvent)
    /** Too short a way for the next home to come, on this screen of 320 px. */
    private fun short(a: Activity) = a.window.decorView.width * 0.2f
    private fun page(a: Activity) = (loading(a).parent as android.view.ViewGroup).getChildAt(0)
    private fun homes(vararg names: String): List<String> {
        val homes = KioskPrefs(app).homes!!
        homes.change(homes.current!!.id) { it.copy(name = names[0]) }
        for (n in names.drop(1)) homes.add(base, "manual", n, signIn = StoredAuth(base, "$base/glassworks/", "made-up-$n"))!!.also { h -> homes.change(h.id) { it.copy(vitro = false) } }
        return homes.all.map { it.id }
    }

    @Test fun threeFingersGoFromHomeToHomeAndRound() {
        val a = pocket()
        val (one, two, three) = homes("Harbour House", "Cabin", "Workshop")
        drawn()
        val width = a.window.decorView.width.toFloat()
        val f = fingers(a).down(3).move(100f, 0f).move(width / 2, 0f)
        assertEquals("the page goes with them", width / 2, page(a).translationX, 1f)
        assertTrue("and the next one comes in from the left: ${anywhere(a)}", "Cabin" in anywhere(a))
        val coming = views(a.window.decorView).last { it.javaClass.name.endsWith("HomeSwipe\$Next") }
        assertEquals(width / 2 - width, coming.translationX, 1f)
        f.lift()
        pass(1_000)
        assertEquals(two, KioskPrefs(app).homeId)
        assertEquals(two, session.settings.contextId)
        assertEquals("nothing is left aside", 0f, page(a).translationX)
        assertFalse(views(a.window.decorView).any { it.javaClass.name.endsWith("HomeSwipe\$Next") })
        fingers(a).down(3).move(-100f, 0f).move(-width / 2, 0f).lift()
        pass(1_000)
        assertEquals("to the left, back", one, KioskPrefs(app).homeId)
        fingers(a).down(3).move(-100f, 0f).move(-width / 2, 0f).lift()
        pass(1_000)
        assertEquals("and before the first comes the last, also over the loading screen", three, KioskPrefs(app).homeId)
    }

    @Test fun letGoEarlyAndNothingHappened() {
        val a = pocket()
        val (one) = homes("Harbour House", "Cabin")
        drawn()
        val before = loads().size
        fingers(a).down(3).move(100f, 0f).move(short(a), 0f, steps = 40).lift() // slowly, and not far
        pass(1_000)
        assertEquals(one, KioskPrefs(app).homeId)
        assertEquals("the same page", before, loads().size)
        assertEquals(0f, page(a).translationX)
        assertFalse("Cabin" in anywhere(a))
        fingers(a).down(3).move(100f, 0f).move(200f, 0f)
        opened!!.pause().stop()
        assertEquals("the app left the screen meanwhile", 0f, page(a).translationX)
        assertFalse("Cabin" in anywhere(a))
    }

    private fun coming(a: Activity) = views(a.window.decorView).any { it.javaClass.name.endsWith("HomeSwipe\$Next") }

    @Test fun takenBackMidwayThePageGoesBack() {
        val a = pocket()
        val (one) = homes("Harbour House", "Cabin")
        drawn()
        for ((what, take) in listOf<Pair<String, dev.glassworks.testing.Fingers.() -> Unit>>("a fourth finger" to { add() }, "another window" to { cancel() }, "a hand" to { takeBack() })) {
            val f = fingers(a).down(3).move(100f, 0f).move(a.window.decorView.width * 0.6f, 0f)
            assertTrue(what, coming(a))
            f.take()
            pass(1_000)
            assertEquals(what, 0f, page(a).translationX)
            assertFalse(what, coming(a))
            assertEquals(what, one, KioskPrefs(app).homeId)
            if (what == "a fourth finger" || what == "a hand") f.lift()
            pass(1_000)
            assertEquals("$what, and letting go after it", one, KioskPrefs(app).homeId)
        }
        val f = fingers(a).down(3).move(100f, 0f).move(300f, 0f)
        opened!!.pause().stop()
        f.cancel()
        assertEquals("it comes after the app left the screen: nothing moves again", 0f, page(a).translationX)
        pass(100)
        assertEquals(0f, page(a).translationX)
        assertFalse(coming(a))
    }

    /** Someone doesn't wait for the page to be back in its place, or for the next home before the one after it. */
    @Test fun aTouchWhileItStillSlidesIsNotLost() {
        val a = pocket()
        val (one, two, three) = homes("Harbour House", "Cabin", "Workshop")
        drawn()
        val touches = ArrayList<Int>()
        val under = android.view.View(a).apply { setOnTouchListener { _, e -> touches += e.actionMasked; true } }
        (page(a) as android.view.ViewGroup).addView(under, android.widget.FrameLayout.LayoutParams(-1, -1))
        idle() // laid out: a touch finds it
        fingers(a).down(3).move(100f, 0f).move(short(a), 0f, steps = 40).lift()
        pass(32)
        assertTrue("on its way back", page(a).translationX > 0)
        touches.clear()
        fingers(a).down(1, x = 60f, y = 150f).lift()
        assertEquals("a tap", listOf(0, 1), touches)
        assertEquals("on the page where it belongs", 0f, page(a).translationX)
        assertEquals(one, KioskPrefs(app).homeId)
        fun flick() = fingers(a).down(3).move(100f, 0f).move(150f, 0f, steps = 3).lift()
        flick()
        pass(32)
        flick()
        pass(1_000)
        assertEquals("two on, not one", three, KioskPrefs(app).homeId)
        assertTrue(two != three)
        assertFalse(coming(a))
    }

    @Test fun whateverElseHappensToThePageEndsTheSwipe() {
        val a = pocket()
        homes("Harbour House", "Cabin")
        drawn()
        val f = fingers(a).down(3).move(100f, 0f).move(a.window.decorView.width * 0.6f, 0f)
        HaAuth.signInStored("test") // a new page for this home
        idle()
        assertEquals(0f, page(a).translationX)
        assertFalse(coming(a))
        val before = KioskPrefs(app).homeId
        f.move(200f, 0f).lift()
        pass(1_000)
        assertEquals("the fingers were for the page that's gone", before, KioskPrefs(app).homeId)
        assertEquals(0f, page(a).translationX)
    }

    @Test fun aHomeWithTheOtherRendererStartsTheAppAgainFromASwipeToo() {
        val a = pocket()
        KioskPrefs(app).homes!!.let { h -> h.change(h.current!!.id) { it.copy(name = "Harbour House") } }
        val second = secondHome() // Vitro's
        drawn()
        val real = exit.get(null)
        var ended = 0
        exit.set(null, { ended++; Unit })
        try {
            val before = loads().size
            fingers(a).down(3).move(100f, 0f).move(a.window.decorView.width * 0.6f, 0f).lift()
            pass(6_000) // Gecko saves its add-ons first
            assertEquals(1, ended)
            assertEquals(second.id, KioskPrefs(app).homeId)
            assertEquals("no page in the wrong one", before, loads().size)
        } finally {
            exit.set(null, real)
        }
    }

    @Test fun theKeyboardGoesWithThePageItWasFor() {
        val a = pocket()
        homes("Harbour House", "Cabin")
        drawn()
        val keyboard = shadowOf(app.getSystemService(android.view.inputmethod.InputMethodManager::class.java))
        val field = android.widget.EditText(a)
        (page(a) as android.view.ViewGroup).addView(field)
        field.requestFocus()
        app.getSystemService(android.view.inputmethod.InputMethodManager::class.java).showSoftInput(field, 0)
        assertTrue(keyboard.isSoftInputVisible)
        fingers(a).down(1).lift()
        assertTrue("a tap leaves it", keyboard.isSoftInputVisible)
        fingers(a).down(3).move(0f, -200f).lift()
        assertFalse(keyboard.isSoftInputVisible)
    }

    @Test fun theHintIsForWhoeverCanDoIt() {
        val a = pocket()
        homes("Harbour House", "Cabin")
        fun hint() = texts(a).any { "three fingers" in it }
        settings()
        tap(a, "Harbour House")
        assertTrue(texts(a).toString(), hint())
        back(a)
        val talkBack = shadowOf(app.getSystemService(android.view.accessibility.AccessibilityManager::class.java))
        talkBack.setEnabled(true); talkBack.setTouchExplorationEnabled(true)
        settings()
        tap(a, "Harbour House")
        assertFalse("TalkBack has its own", hint())
        talkBack.setTouchExplorationEnabled(false); talkBack.setEnabled(false)
    }

    @Test fun threeUpShowTheHomes() {
        val a = pocket()
        homes("Harbour House", "Cabin")
        drawn()
        fingers(a).down(3).move(0f, -200f).lift()
        idle()
        assertTrue(texts(a).toString(), "Open another home" in texts(a) && "Cabin" in texts(a))
        back(a)
        endedAt { moveTo(it, second = null, shared = false) }
        back(a)
        fingers(a).down(3).move(0f, -200f).lift()
        idle()
        assertTrue("where this is still isn't answered: ${texts(a)}", "Sign in here again" in texts(a))
        val before = KioskPrefs(app).homeId
        fingers(a).down(3).move(100f, 0f).move(600f, 0f).lift()
        pass(1_000)
        assertEquals("the list is open: they're not for the page under it", before, KioskPrefs(app).homeId)
    }

    @Test fun withOneHomeOrTalkBackEveryTouchIsThePages() {
        val a = pocket()
        drawn()
        val touches = ArrayList<Int>()
        val under = android.view.View(a).apply { setOnTouchListener { _, e -> touches += e.actionMasked; true } }
        (page(a) as android.view.ViewGroup).addView(under, android.widget.FrameLayout.LayoutParams(-1, -1))
        idle() // laid out: a touch finds it
        fun swipe() = touches.apply { clear(); fingers(a).down(3, x = 60f, y = 150f).move(100f, 0f).move(600f, 0f).lift(); pass(1_000) }.toList()
        val all = listOf(0, 5, 5, 2, 2, 6, 6, 1)
        assertEquals(all, swipe())
        homes("Harbour House", "Cabin")
        val talkBack = shadowOf(app.getSystemService(android.view.accessibility.AccessibilityManager::class.java))
        talkBack.setEnabled(true); talkBack.setTouchExplorationEnabled(true)
        assertEquals("TalkBack has three fingers of its own", all, swipe())
        talkBack.setTouchExplorationEnabled(false); talkBack.setEnabled(false)
        assertEquals("else the page hears that it's over, and no more", listOf(0, 5, 5, 3), swipe())
    }

    // ---- at home and out

    private val local = "http://homeassistant.local:8123"
    private val remote = "https://harbour.example"
    private val HOME = "home".hashCode().toLong()

    /** [pocket] at a home with an address of its own network, known by the look "home". */
    private fun atHome(outside: String? = remote, sure: Boolean = true, inside: String = local, wait: Long = 3_000): PocketActivity {
        val local = inside
        KioskPrefs(app).urlSetting = "$local/lovelace/0"
        assertTrue(choose(pocket = true))
        KioskPrefs(app).vitroEnabled = false
        KioskPrefs(app).auth = StoredAuth(local, "$local/glassworks/", "made-up-refresh")
        KioskPrefs(app).homes!!.change(KioskPrefs(app).homeId!!) { h ->
            h.copy(name = "Harbour House", networks = listOf("home"), sure = HOME.takeIf { sure }, baseAt = Where.AT_HOME, alternatives = listOfNotNull(outside?.let { HomeRoute(Where.AWAY, HomeAddress(it, "home_assistant", checked = true)) }))
        }
        val c = Robolectric.buildActivity(PocketActivity::class.java, Intent(app, PocketActivity::class.java)).setup()
        opened = c
        pass(48)
        c.seen()
        pass(wait) // the first start's words come once its picture stands
        return c.get()
    }
    private fun leaveAndComeBack(meanwhile: () -> Unit) { opened!!.pause().stop(); meanwhile(); opened!!.restart().resume(); idle() }

    @Test fun comingBackSomewhereElseGoesOnAtTheOtherAddressOnTheSamePage() {
        atHome()
        assertEquals(listOf("$local/lovelace/0?external_auth=1"), loads())
        drawn()
        session.navigationDelegate!!.onLocationChange(session, "$local/lovelace/garden?external_auth=1", emptyList(), false)
        val first = session
        leaveAndComeBack {}
        assertEquals("the same network: nothing loads again", 1, loads().size)
        leaveAndComeBack { on(null) }
        assertEquals("$remote/lovelace/garden?external_auth=1", loads().last())
        assertTrue("a page of its own", first !== session)
        assertEquals(2, loads().size)
        drawn()
        leaveAndComeBack { on("home") }
        assertTrue(loads().last(), loads().last().startsWith("$local/"))
    }

    @Test fun withNoAddressForOutsideItSaysSoAndLoadsNothing() {
        val a = atHome(outside = null)
        drawn()
        leaveAndComeBack { on(null) }
        assertEquals(1, loads().size)
        assertTrue(texts(a).toString(), "You're away from Harbour House" in texts(a) && "Add an address" in texts(a))
        assertFalse("one button: the other one would open the same", "Addresses" in texts(a))
        pass(12_000)
        assertEquals("nor by itself later", 1, loads().size)
        tap(a, "Add an address")
        assertTrue(texts(a).toString(), "Add an address" in texts(a))
        tap(a, "Add an address")
        assertTrue(texts(a).toString(), "Away from home" in texts(a))
        KioskPrefs(app).homes!!.change(KioskPrefs(app).homeId!!) { it.copy(alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress(remote, "manual", checked = true)))) }
        back(a) // the choice of address type
        back(a)
        assertEquals("there's a way now", "$remote/lovelace/0?external_auth=1", loads().last())
    }

    @Test fun onANewWifiItAsksOnce() = countingEnds { ended ->
        on("new")
        val a = atHome(outside = null)
        assertEquals("nothing goes out before", emptyList<String>(), loads())
        assertTrue(texts(a).toString(), "Are you at Harbour House?" in texts(a))
        val second = secondInBrowser()
        leaveAndComeBack {}
        tap(a, "I'm home here")
        assertEquals("$local/lovelace/0?external_auth=1", loads().last())
        drawn()
        leaveAndComeBack { on("elsewhere") }
        tap(a, "Open another home")
        tap(a, "The other house")
        assertEquals(second.id, KioskPrefs(app).homeId)
        assertTrue(loads().last(), loads().last().startsWith("$base/"))
        assertEquals("the browser learns that home's address", 0, ended())
    }

    private fun failsToLoad() { session.progressDelegate!!.onPageStart(session, loads().last()); session.progressDelegate!!.onPageStop(session, false); idle() }

    /** [tap] without the time around it. */
    private fun tapOnce(a: Activity, text: String) = views(front(a)).filterIsInstance<android.widget.TextView>().last { it.isShown && it.text.toString() == text }.performClick()

    @Test fun theQuestionGoesWithTheNetworkItWasAbout() = withBothAddresses {
        val a = atHome(sure = false)
        failsToLoad()
        pass(5_000)
        assertTrue("I'm home here" in texts(a))
        on("cafe")
        networkSays()
        pass(48)
        assertFalse(texts(a).toString(), "I'm home here" in texts(a))
        assertNull("nobody said so of this one", KioskPrefs(app).homes!!.current!!.sure)
    }

    /** What the stuck screen says and offers is about the network the phone is on, also when it's on another one by now. */
    @Test fun theStuckScreenFollowsTheNetwork() {
        on(null)
        val a = atHome(outside = null)
        assertTrue(texts(a).toString(), "You're away from Harbour House" in texts(a))
        on("cafe")
        networkSays()
        pass(1_300)
        assertTrue(texts(a).toString(), "Are you at Harbour House?" in texts(a))
        tapOnce(a, "I'm home here")
        assertEquals("that finger was on its way to Add an address", HOME, KioskPrefs(app).homes!!.current!!.sure)
        pass(1_100)
        on("cafe", which = 5) // the same Wi-Fi, connected again
        networkSays()
        pass(1_300)
        tapOnce(a, "I'm home here")
        assertEquals("nor one that was about the last network", HOME, KioskPrefs(app).homes!!.current!!.sure)
        pass(1_100)
        assertEquals(emptyList<String>(), loads())
        tap(a, "I'm home here")
        assertEquals("$local/lovelace/0?external_auth=1", loads().last())
        assertEquals(5L, KioskPrefs(app).homes!!.current!!.sure)
    }

    /** It comes up over a page someone is using. */
    @Test fun theSmallQuestionTakesNoTapThatWasMeantForThePage() = withBothAddresses {
        on(null)
        val a = atHome()
        drawn()
        on("cafe")
        networkSays()
        fun yes(): android.view.View? = views(a.window.decorView).filterIsInstance<android.widget.TextView>().singleOrNull { it.isShown && it.text.toString() == "Yes" }
            ?.let { v -> generateSequence<android.view.View>(v) { it.parent as? android.view.View }.first { it.hasOnClickListeners() } }
        await("the question: ${texts(a)}") { pass(16); yes() }.performClick()
        assertEquals(HOME, KioskPrefs(app).homes!!.current!!.sure)
        pass(1_100)
        yes()!!.performClick()
        assertEquals("cafe".hashCode().toLong(), KioskPrefs(app).homes!!.current!!.sure)
    }

    /** Nobody has signed in to it yet, so nothing says which network is its own: whoever has the address on the next one mustn't get what was typed. */
    @Test fun theLoginPageOfANewHomeStartsOverOnAnotherNetwork() {
        pocket(signedIn = false)
        val before = closes()
        networkSays()
        pass(1_500)
        assertEquals("the same network", before, closes())
        on("cafe")
        networkSays()
        pass(48)
        assertEquals(before + 1, closes())
        pass(1_500)
        assertTrue(loads().last(), loads().last().startsWith("$base/auth/authorize?"))
    }

    /** Someone signs in to their home where it is now. The address the app still has has nothing to do with that. */
    @Test fun theLoginPageAtANewAddressStaysOnAnotherNetwork() = withHomeAssistant { ha ->
        val a = signedInByName()
        KioskPrefs(app).homes!!.change(KioskPrefs(app).homeId!!) { it.copy(networks = listOf("home")) }
        ha.up = false
        settings()
        tap(a, "Addresses")
        tap(a, "Away from home")
        type(a, "https://harbour.example")
        awaitText(a, "Your Home Assistant no longer answers")
        tap(a, "Sign in there")
        val before = closes()
        on("cafe")
        networkSays()
        pass(1_500)
        assertEquals("it's https, and may stay", before, closes())
        leaveAndComeBack { on(null) }
        assertEquals("also with a look at another app", before, closes())
        assertTrue(loads().last(), loads().last().startsWith("https://harbour.example/auth/authorize?"))
    }

    /** Homes' internet comes and goes: what someone was looking at is still where they go on. */
    @Test fun eachTryIsForThePageSomeoneWasOn() {
        val a = atHome()
        drawn()
        session.navigationDelegate!!.onLocationChange(session, "$local/lovelace/garden?external_auth=1", emptyList(), false)
        leaveAndComeBack { on(null) }
        failsToLoad()
        pass(3_500)
        val tries = loads().size
        tap(a, "Try now")
        failsToLoad()
        pass(12_000)
        assertTrue("$tries: ${loads()}", loads().size >= tries + 2)
        assertEquals(setOf("$remote/lovelace/garden?external_auth=1"), loads().drop(1).toSet())
    }

    /** Android shows an app that it holds back no network at all, and says so again as it lets it out: maybe somewhere else. */
    @Test fun aPageDoesntGoOnWhileThereIsNoNetworkToBeSeen() {
        atHome()
        drawn()
        val before = closes()
        opened!!.pause().stop()
        network.set(null, { _: android.content.Context -> HomeNetwork(any = false) })
        networkSays()
        pass(48)
        assertEquals("nothing goes out without one", before, closes())
        opened!!.restart().resume()
        pass(48)
        assertEquals("a new page, which asks before it gets a token", before + 1, closes())
        on("cafe")
        val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
        shadowOf(cm).networkCallbacks.toList().forEach { it.onBlockedStatusChanged(cm.activeNetwork!!, false) }
        pass(1_500)
        assertTrue(loads().last(), loads().last().startsWith("$remote/"))
    }

    // The network looks like the home's, and nothing says that it is. Its Wi-Fi's name would, where someone allowed that: that's still to come.

    @Test fun onANetworkThatLooksLikeHomeAnHttpsAddressThereIsUsedAtOnce() {
        atHome(sure = false, inside = "https://ha.harbour.example")
        assertEquals(listOf("https://ha.harbour.example/lovelace/0?external_auth=1"), loads())
    }

    @Test fun onANetworkThatLooksLikeHomeItStartsOutsideAndMovesInOnceItsSure() = withBothAddresses { ha ->
        val a = atHome(sure = false, wait = 48) // it moves in by itself only for someone who just came
        assertEquals("$remote/lovelace/0?external_auth=1", loads().last())
        drawn(mayMove = true)
        awaitStill("sure") { KioskPrefs(app).homes!!.current!!.sure }
        awaitStill("moved in: ${loads()}") { true.takeIf { loads().last().startsWith("$local/") } }
        assertTrue("not before it was sure: ${ha.sent}", ha.sent.all { it.startsWith(remote) })
        assertFalse("nobody was asked", texts(a).any { it.startsWith("Are you at") })
        assertEquals(HOME, KioskPrefs(app).homes!!.current!!.sure)
        drawn()
        val there = loads().size
        leaveAndComeBack {}
        assertEquals("and it stays so on this Wi-Fi", there, loads().size)
    }

    @Test fun whoeverUsesThePageIsNotMovedInUntilTheNextTime() = withBothAddresses {
        val a = atHome(sure = false)
        a.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_CANCEL, 0f, 0f, 0))
        drawn()
        await("sure") { idle(); KioskPrefs(app).homes!!.current!!.sure }
        pass(1_000)
        assertTrue(loads().toString(), loads().none { it.startsWith(local) })
        leaveAndComeBack {}
        assertTrue("${loads()} ${KioskPrefs(app).homes!!.current}", loads().last().startsWith("$local/"))
    }

    @Test fun withNoInternetAtHomeOneTapSaysSo() = withBothAddresses { ha ->
        val a = atHome(sure = false)
        failsToLoad()
        pass(3_500)
        assertTrue(texts(a).toString(), texts(a).any { it.startsWith("Can't reach Harbour House over the internet. If you're there") } && "I'm home here" in texts(a) && "Try now" in texts(a) && "Use another address" in texts(a))
        tapOnce(a, "I'm home here")
        assertTrue("a finger that was on its way when it came up", loads().none { it.startsWith(local) })
        val tries = loads().size
        pass(8_000)
        assertEquals("the tries go on behind it", tries + 1, loads().size)
        failsToLoad()
        pass(1_000)
        assertTrue("nothing went to that address: ${ha.sent}", ha.sent.none { it.startsWith(local) } && loads().none { it.startsWith(local) })
        assertTrue("the question stays", "I'm home here" in texts(a))
        tap(a, "I'm home here")
        assertEquals("$local/lovelace/0?external_auth=1", loads().last())
        drawn()
        leaveAndComeBack {}
        assertFalse("asked once on this Wi-Fi", covered(a))
        leaveAndComeBack { on("home", which = 77) }
        assertTrue("and again only where it's needed: ${loads()}, sure of ${KioskPrefs(app).homes!!.current!!.sure}", loads().last().startsWith("$remote/"))
    }

    @Test fun confirmingHomeAfterAFailedLoadGivesTheRecoveredOutsideAddressAnotherTry() = withBothAddresses {
        val a = atHome(sure = false)
        failsToLoad()
        pass(5_000)
        tap(a, "I'm home here")
        assertTrue(loads().last().startsWith("$local/"))
        failsToLoad()
        assertEquals(listOf(remote, local, remote), loads().map { it.substringBefore("/lovelace") })
    }

    @Test fun theQuestionGoesOnceTheOutsideAnswersAgain() = withBothAddresses {
        val a = atHome(sure = false)
        failsToLoad()
        pass(4_000)
        assertTrue("I'm home here" in texts(a))
        pass(8_000)
        drawn()
        assertFalse(covered(a))
        assertFalse(texts(a).toString(), texts(a).any { "Are you there" in it } || "I'm home here" in texts(a))
    }

    /** The setup's picture covers the first start until there's something to see: that there's no way is something. */
    @Test fun theSetupsPictureDoesntHideThatThereIsNoWay() {
        val a = atHome(outside = null)
        PocketActivity::class.java.getDeclaredMethod("drawCurtain", android.view.View::class.java).apply { isAccessible = true }.invoke(a, android.view.View(a))
        val curtain = PocketActivity::class.java.getDeclaredField("curtain").apply { isAccessible = true }
        assertNotNull(curtain.get(a))
        leaveAndComeBack { on(null) }
        assertNull(curtain.get(a))
        assertTrue(texts(a).toString(), "You're away from Harbour House" in texts(a))
    }

    @Test fun withSeveralHomesAStuckOneStillLeadsToItsAddresses() {
        on(null)
        val a = atHome(outside = null)
        secondInBrowser()
        idle()
        tap(a, "Open another home")
        assertTrue(texts(a).toString(), "Addresses" in texts(a) && "The other house" in texts(a))
        tap(a, "Addresses")
        assertTrue(texts(a).toString(), "Add an address" in texts(a))
        tap(a, "Add an address")
        assertTrue(texts(a).toString(), "Away from home" in texts(a))
    }

    @Test fun aHomeWithOneAddressOpensThereAsBefore() {
        val a = atHome(outside = null, sure = false)
        assertEquals(listOf("$local/lovelace/0?external_auth=1"), loads())
        drawn()
        assertFalse(texts(a).any { it.startsWith("Are you at") })
    }

    /** At a friend's, whose router and Home Assistant have the same addresses as at home. */
    @Test fun anotherHouseThatLooksTheSameGetsNothing() = withBothAddresses { ha ->
        ha.there = ha.words.replace("Harbour House", "Someone's")
        val a = atHome(sure = false)
        drawn()
        await("asked who that is") { idle(); true.takeIf { ha.asked.any { it.startsWith("$local/api/config") } } }
        pass(2_000)
        failsToLoad()
        pass(20_000)
        assertTrue("no sign-in: ${ha.sent}", ha.sent.none { it.startsWith(local) })
        assertTrue("no page: ${loads()}", loads().none { it.startsWith(local) })
        assertNull(KioskPrefs(app).homes!!.current!!.sure)
        assertTrue(texts(a).toString(), "I'm home here" in texts(a))
    }

    @Test fun aWifiWithItsOwnSignInPageGetsNothing() {
        on("home", portal = true)
        val a = atHome(outside = null, sure = false)
        assertEquals(emptyList<String>(), loads())
        assertTrue(texts(a).toString(), "This Wi-Fi wants you to sign in first" in texts(a))
        on("home")
        tap(a, "Try now")
        assertEquals("$local/lovelace/0?external_auth=1", loads().last())
    }

    private fun activeHomeNetwork() {
        val here = HomeNetwork(any = true, local = true, look = "home", which = HOME, active = ShadowNetwork.newInstance(7))
        network.set(null, { _: android.content.Context -> here })
    }

    @Test fun aSingleEligibleAddressOpensWithoutAnExtraNetworkRequest() = withHomeAssistant { ha ->
        activeHomeNetwork()
        atHome(outside = null)
        assertEquals(listOf("$local/lovelace/0?external_auth=1"), loads())
        assertTrue(ha.asked.none { it.endsWith("/manifest.json") })
    }

    @Test fun theBrowserLearnsTheWinningHttpAlternateOnlyWhenOpeningIt() = withHomeAssistant { ha ->
        val other = "http://cabin.local:8123"
        ha.facts = null
        activeHomeNetwork()
        val answer = java.util.concurrent.CountDownLatch(1)
        ha.answers = { url ->
            if (url.endsWith("/manifest.json")) answer.await(10, TimeUnit.SECONDS)
            url.startsWith(other)
        }
        try {
            atHome(outside = other, wait = 0)
            awaitStill("both checks started") { true.takeIf { ha.asked.containsAll(listOf("$local/manifest.json", "$other/manifest.json")) } }
            assertFalse("cabin.local" in app.glassworks.engine.started!!.secureHosts)
        } finally {
            answer.countDown()
        }
        await("the backup opens") { loads().firstOrNull() }
        assertEquals(listOf("$other/lovelace/0?external_auth=1"), loads())
        assertTrue("cabin.local" in GeckoShadows.secureHosts.split(","))
        val events = GeckoShadows.events
        val changed = events.indexOfLast { it.startsWith("pref ") }
        assertTrue(changed >= 0 && changed < events.indexOfLast { ".load $other/" in it })
        on(null)
        networkSays()
        pass(3_000)
        assertEquals("no further dashboard can open here", 1, loads().size)
        assertFalse("cabin.local" in app.glassworks.engine.started!!.secureHosts)
    }

    @Test fun aWinningLocalReplyCannotFollowThePhoneOffWifi() = withBothAddresses { ha ->
        activeHomeNetwork()
        val reply = java.util.concurrent.CountDownLatch(1)
        ha.answers = { url ->
            if (url.endsWith("/manifest.json")) reply.await(10, java.util.concurrent.TimeUnit.SECONDS)
            url.startsWith(local)
        }
        try {
            atHome(wait = 0)
            awaitStill("both checks started") { true.takeIf { ha.asked.containsAll(listOf("$local/manifest.json", "$remote/manifest.json")) } }
            assertTrue(loads().isEmpty())
            on(null) // the old Wi-Fi is gone before either reply arrives
        } finally {
            reply.countDown()
        }
        awaitStill("only the address allowed on mobile data opens") { loads().firstOrNull() }
        assertEquals(listOf("$remote/lovelace/0?external_auth=1"), loads())
        assertTrue(ha.sent.none { it.startsWith(local) })
    }

    @Test fun theLocalAddressCanBeSilentWithoutLoadingADeadPage() = withBothAddresses { ha ->
        activeHomeNetwork()
        ha.answers = { !it.startsWith(local) }
        atHome(wait = 0)
        awaitStill("the first dashboard") { loads().firstOrNull() }
        assertTrue(ha.asked.containsAll(listOf("$local/manifest.json", "$remote/manifest.json")))
        assertEquals(listOf("$remote/lovelace/0?external_auth=1"), loads())
        pass(3_000)
        drawn()
        awaitHomeChecked()
        leaveAndComeBack {}
        assertEquals("the working dashboard stays", 1, loads().size)
        ha.answers = { true }
        leaveAndComeBack {}
        await("confirmed the local replacement") { loads().getOrNull(1) }
        assertTrue(ha.asked.any { it.startsWith("$local/api/config") })
        assertEquals("$local/lovelace/0?external_auth=1", loads().last())
    }

    @Test fun aPublicPageAloneCantDisplaceAWorkingDashboardAndTheNextChoiceStillGetsATurn() = withBothAddresses { ha ->
        activeHomeNetwork()
        ha.answers = { !it.startsWith(local) }
        atHome(wait = 0)
        awaitStill("the fallback opens") { loads().firstOrNull() }
        pass(3_000)
        drawn()
        awaitHomeChecked()
        val second = "https://second.example"
        val homes = KioskPrefs(app).homes!!
        assertEquals("$remote/lovelace/0?external_auth=1", loads().single())
        leaveAndComeBack {
            ha.asked.clear()
            ha.answers = { url ->
                when {
                    url.startsWith("$local/api/config") -> false
                    url.startsWith(second) -> ha.asked.any { it.startsWith("$local/api/config") }
                    else -> true
                }
            }
            val route = HomeRoute(Where.AWAY, HomeAddress(second, "manual", checked = true))
            assertTrue(homes.change(homes.current!!.id) { h ->
                h.copy(customOrder = true, alternatives = listOf(route) + h.alternatives)
            })
        }
        await("the second choice also proved it was this home") { loads().getOrNull(1) }
        assertTrue(ha.asked.any { it.startsWith("$local/api/config") })
        assertTrue(ha.asked.any { it.startsWith("$second/api/config") })
        assertEquals("$second/lovelace/0?external_auth=1", loads().last())
        assertTrue(loads().none { it.startsWith(local) })
    }

    @Test fun aConnectionLostWhileOfflineGetsAnotherChanceWhenTheNetworkReturns() = withBothAddresses { ha ->
        activeHomeNetwork()
        atHome(wait = 0)
        awaitStill("the local dashboard") { loads().firstOrNull() }
        pass(3_000)
        drawn()
        awaitHomeChecked()
        val port = GeckoShadows.FakePort("$local/lovelace/0", true)
        GeckoShadows.messageDelegate!!.onConnect(port)
        network.set(null, { _: android.content.Context -> HomeNetwork(any = false) })
        ha.asked.clear()
        port.delegate!!.onPortMessage(JSONObject().put("type", "dashboardConnection").put("connected", false), port)
        pass(3_000)
        assertEquals(1, loads().size)
        assertTrue(ha.asked.none { it.endsWith("/manifest.json") })
        activeHomeNetwork()
        val before = closes()
        networkSays()
        pass(1_500)
        awaitBackupSwitch(before)
        assertEquals(listOf(local, remote), loads().map { it.substringBefore("/lovelace") })
    }

    @Test fun aBriefDisconnectStaysInPlaceAndASustainedOneKeepsTheCurrentView() = withBothAddresses {
        activeHomeNetwork()
        atHome(wait = 0)
        awaitStill("the local dashboard") { loads().firstOrNull() }
        pass(3_000)
        drawn()
        session.navigationDelegate!!.onLocationChange(session, "$local/lovelace/garden?external_auth=1", emptyList(), false)
        val port = GeckoShadows.FakePort("$local/lovelace/garden", true)
        GeckoShadows.messageDelegate!!.onConnect(port)
        fun connected(up: Boolean) = port.delegate!!.onPortMessage(JSONObject().put("type", "dashboardConnection").put("connected", up), port)
        connected(false)
        pass(800)
        connected(true)
        pass(2_000)
        assertEquals("recovered in place", 1, loads().size)
        connected(false)
        pass(1_600)
        awaitStill("a backup answered") { loads().getOrNull(1) }
        assertEquals("$remote/lovelace/garden?external_auth=1", loads().last())
        val frame = GeckoShadows.captured.single()
        assertFalse("the dashboard stays visible while its replacement opens", frame.isRecycled)
        connected(false)
        drawn()
        assertTrue("the old frame is released when the new page draws", frame.isRecycled)
        pass(2_000)
        assertEquals("the old page no longer decides", 2, loads().size)
    }

    private fun loseDashboard(secure: Boolean = false): GeckoShadows.FakePort {
        activeHomeNetwork()
        val activity = atHome(wait = 0)
        if (secure) activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        awaitStill("the local dashboard") { loads().firstOrNull() }
        pass(3_000)
        drawn()
        awaitHomeChecked()
        session.navigationDelegate!!.onLocationChange(session, "$local/lovelace/garden", emptyList(), false)
        val port = GeckoShadows.FakePort("$local/lovelace/garden", true)
        GeckoShadows.messageDelegate!!.onConnect(port)
        port.delegate!!.onPortMessage(JSONObject().put("type", "dashboardConnection").put("connected", false), port)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_500))
        if (!secure) awaitStill("the capture request") { true.takeIf { GeckoShadows.captures > 0 } }
        return port
    }

    @Test fun aSecureWindowNeverProvidesAPictureForAnAddressChange() = withBothAddresses {
        loseDashboard(secure = true)
        awaitStill("the backup still loads") { loads().getOrNull(1) }
        assertEquals(0, GeckoShadows.captures)
    }

    @Test fun ifTheOldPageRecoversWhileWaitingForAPictureItStays() = withBothAddresses {
        GeckoShadows.capture = "never"
        val port = loseDashboard()
        port.delegate!!.onPortMessage(JSONObject().put("type", "dashboardConnection").put("connected", true), port)
        pass(1_000)
        assertEquals(1, loads().size)
        assertEquals(local, KioskPrefs(app).haBase)
    }

    @Test fun aCompositorThatNeverRepliesCannotHoldUpTheNextAddress() = withBothAddresses {
        GeckoShadows.capture = "never"
        loseDashboard()
        assertEquals(1, loads().size)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        assertEquals("$remote/lovelace/garden?external_auth=1", loads().last())
    }

    @Test fun pausingDropsTheOldDashboardEvenWhileTheReplacementIsStillOpening() = withBothAddresses {
        loseDashboard()
        awaitStill("the new page load") { loads().getOrNull(1) }
        val frame = GeckoShadows.captured.single()
        assertFalse(frame.isRecycled)
        opened!!.pause()
        assertTrue(frame.isRecycled)
        opened!!.resume()
    }

    @Test fun aPauseDuringCaptureDoesNotLoseTheReplacementWhenThePageReturns() = withBothAddresses {
        GeckoShadows.capture = "never"
        loseDashboard()
        opened!!.pause()
        pass(3_000)
        assertEquals(1, loads().size)
        opened!!.resume()
        awaitStill("recheck after the interrupted capture") { true.takeIf { GeckoShadows.captures == 2 } }
        pass(160)
        assertEquals("$remote/lovelace/garden?external_auth=1", loads().last())
    }

    @Test fun aLoginRedirectMustNotStayBehindAPictureOfTheDashboard() = withBothAddresses {
        loseDashboard()
        awaitStill("the replacement") { loads().getOrNull(1) }
        val frame = GeckoShadows.captured.single()
        assertFalse(frame.isRecycled)
        session.progressDelegate!!.onPageStart(session, "$remote/auth/authorize?client_id=test")
        assertTrue(frame.isRecycled)
    }

    @Test fun twoBrokenDashboardConnectionsDontBounceBetweenTwoWorkingWebServers() = withBothAddresses { ha ->
        loseDashboard()
        awaitStill("the backup") { loads().getOrNull(1) }
        drawn()
        val port = GeckoShadows.FakePort("$remote/lovelace/garden", true)
        GeckoShadows.messageDelegate!!.onConnect(port)
        ha.asked.clear()
        port.delegate!!.onPortMessage(JSONObject().put("type", "dashboardConnection").put("connected", false), port)
        val clock = shadowOf(Looper.getMainLooper())
        clock.idleFor(Duration.ofMillis(1_500)) // lost long enough to consider another address
        clock.idleFor(Duration.ofMillis(59_999))
        assertEquals("the browser keeps trying its own connection", 2, loads().size)
        assertFalse(ha.asked.contains("$local/manifest.json"))
        // Stop when the retry starts. Its worker runs in real time and gets a 2.5 s virtual deadline.
        clock.idleFor(Duration.ofMillis(1))
        awaitStill("the first address is checked again") { true.takeIf { ha.asked.contains("$local/manifest.json") } }
        awaitStill("the first address gets another chance") { loads().getOrNull(2) }
        assertTrue(loads().last().startsWith("$local/"))
    }

    @Test fun aSlowReplacementRevealsTheNormalConnectionScreen() = withBothAddresses {
        loseDashboard()
        awaitStill("the new page load") { loads().getOrNull(1) }
        val frame = GeckoShadows.captured.single()
        assertFalse(frame.isRecycled)
        pass(3_600)
        assertTrue(frame.isRecycled)
        assertTrue(covered(opened!!.get()))
    }

    @Test fun addingAndMovingAnotherRemoteAddressChangesTheNextConnection() = withBothAddresses { ha ->
        val a = atHome()
        val homes = KioskPrefs(app).homes!!
        val backup = "https://backup.example"
        val initial = homes.current!!
        val stored = homes.signIn(initial.id)
        settings("$local/lovelace/0")
        tap(a, "Addresses")
        assertTrue("In use" in texts(a))
        tap(a, "Add an address")
        tap(a, "Away from home")
        type(a, "$remote/")
        assertTrue("This address is already on the list." in texts(a))
        type(a, backup)
        await("the third address was checked") { idle(); homes.current!!.alternatives.firstOrNull { it.url == backup && it.address.checked } }
        assertTrue(ha.asked.any { it.startsWith("$backup/api/config") })
        assertEquals(listOf(local, remote, backup), homes.current!!.routes.map { it.url })
        repeat(2) {
            val up = views(front(a)).single { it.contentDescription == "Move $backup up" }
            assertTrue(up.performClick())
            idle()
        }
        assertEquals(listOf(backup, local, remote), homes.current!!.routes.map { it.url })
        assertEquals(stored, homes.signIn(initial.id))
        assertTrue("the dashboard stays put until Back", loads().single().startsWith("$local/"))
        back(a)
        assertEquals("$backup/lovelace/0?external_auth=1", loads().last())
        assertEquals(initial.id, homes.current!!.id)
        assertEquals(initial.base, homes.current!!.base)
    }

    private fun returnAfterAllAddressesFailed(working: String) = withBothAddresses { ha ->
        activeHomeNetwork()
        val a = atHome(wait = 0)
        awaitStill("the first address") { loads().firstOrNull() }
        pass(3_000)
        failsToLoad()
        failsToLoad()
        pass(3_000)
        assertEquals(listOf(local, remote), loads().map { it.substringBefore("/lovelace") })
        assertTrue("Try now" in texts(a))
        leaveAndComeBack {
            ha.asked.clear()
            ha.answers = { it.startsWith("$working/") }
        }
        awaitStill("a new attempt on return") { loads().getOrNull(2) }
        assertEquals("$working/lovelace/0?external_auth=1", loads().last())
        assertTrue("the previous failures are no longer used", ha.asked.contains("$working/manifest.json"))
    }

    @Test fun returningTriesTheRecoveredPreferredAddressImmediately() = returnAfterAllAddressesFailed(local)

    @Test fun returningStillFindsTheBackupWhenOnlyItRecovered() = returnAfterAllAddressesFailed(remote)

    @Test fun forgettingTheSignInAddressPromotesTheFirstVerifiedRowOnScreen() = withHomeAssistant { ha ->
        ha.facts = null
        val a = atHome()
        val homes = KioskPrefs(app).homes!!
        val other = "https://inside.home.arpa"
        assertTrue(homes.change(homes.current!!.id) { h ->
            h.copy(alternatives = h.alternatives + HomeRoute(Where.AT_HOME, HomeAddress(other, "manual", checked = true)))
        })
        settings("$local/lovelace/0")
        tap(a, "Addresses")
        val shown = homes.current!!
        assertEquals(listOf(remote, other), shown.alternatives.map { it.url })
        assertEquals(listOf(local, other, remote), shown.routes.map { it.url })
        tap(a, local)
        tap(a, "Forget this address")
        assertEquals(other, homes.current!!.base)
        assertEquals("$other/lovelace/0", homes.current!!.dashboard)
        assertEquals(listOf(other, remote), homes.current!!.routes.map { it.url })
    }

    // Add the verified backup after opening. Neither startup nor a refresh of HA's suggestions can probe it.
    private fun dashboardWithBackup(ha: HomeAssistant): PocketActivity {
        ha.facts = null
        activeHomeNetwork()
        val a = atHome(outside = null)
        drawn()
        val homes = KioskPrefs(app).homes!!
        val backup = HomeRoute(Where.AWAY, HomeAddress(remote, "manual", checked = true))
        assertTrue(homes.change(homes.current!!.id) { it.copy(alternatives = listOf(backup)) })
        return a
    }

    private fun awaitBackupSwitch(before: Int) {
        // The choice must happen now. Once the old session closes, let Gecko apply the new host list.
        awaitStill("switch without the minute-long retry") { true.takeIf { closes() > before } }
        await("the backup loads") { loads().getOrNull(1) }
    }

    private fun lossBehindOverlay(finderOpen: Boolean) = withHomeAssistant { ha ->
        val a = dashboardWithBackup(ha)
        val before = closes()
        val port = if (finderOpen) {
            homes("Harbour House", "Cabin")
            fingers(a).down(3).move(0f, -200f).lift()
            idle()
            assertTrue("Open another home" in texts(a))
            GeckoShadows.FakePort("$local/lovelace/0", true).also { GeckoShadows.messageDelegate!!.onConnect(it) }
        } else settings("$local/lovelace/0").also { assertTrue("Opens with" in texts(a)) }
        port.delegate!!.onPortMessage(JSONObject().put("type", "dashboardConnection").put("connected", false), port)
        pass(3_000)
        assertEquals("leave the open controls alone", 1, loads().size)
        back(a)
        assertFalse("the controls closed", (if (finderOpen) "Open another home" else "Opens with") in texts(a))
        awaitBackupSwitch(before)
        assertEquals("$remote/lovelace/0?external_auth=1", loads().last())
    }

    @Test fun closingSettingsResumesALostConnectionPromptly() = lossBehindOverlay(finderOpen = false)

    @Test fun closingTheFinderResumesALostConnectionPromptly() = lossBehindOverlay(finderOpen = true)

    @Test fun resizingAnOpenMenuResumesALostConnectionPromptly() = withHomeAssistant { ha ->
        val a = dashboardWithBackup(ha)
        val before = closes()
        val port = settings("$local/lovelace/0")
        val menu = views(a.window.decorView).single { it.javaClass.simpleName == "PocketMenu" }
        assertTrue("Opens with" in texts(a))
        port.delegate!!.onPortMessage(JSONObject().put("type", "dashboardConnection").put("connected", false), port)
        pass(3_000)
        assertEquals(1, loads().size)
        assertTrue(menu.width > 0)
        menu.layout(menu.left, menu.top, menu.right + 10, menu.bottom)
        idle()
        assertFalse("Opens with" in texts(a))
        awaitBackupSwitch(before)
        assertEquals(listOf(local, remote), loads().map { it.substringBefore("/lovelace") })
    }

    @Test fun anInFlightCheckAndAClosingMenuOpenTheBackupOnlyOnce() = withHomeAssistant { ha ->
        val a = dashboardWithBackup(ha)
        val before = closes()
        val page = PocketActivity::class.java.getDeclaredField("thisPage").apply { isAccessible = true }
            .get(a) as dev.glassworks.engine.PageHost
        val answer = java.util.concurrent.CountDownLatch(1)
        assertTrue("no startup probe", ha.asked.none { it.endsWith("/manifest.json") })
        ha.answers = { url -> !url.endsWith("/manifest.json") || answer.await(10, TimeUnit.SECONDS) }
        try {
            page.onDashboardConnection(false)
            pass(1_600)
            awaitStill("checking the backup") { true.takeIf { "$remote/manifest.json" in ha.asked } }
            settings("$local/lovelace/0")
            back(a)
            assertEquals(1, loads().size)
        } finally {
            answer.countDown()
        }
        awaitBackupSwitch(before)
        drawn()
        page.onDashboardConnection(false) // the native callback from the old page is stale
        pass(3_000)
        assertEquals(listOf(local, remote), loads().map { it.substringBefore("/lovelace") })
        assertEquals(1, ha.asked.count { it == "$remote/manifest.json" })
    }

    @Test fun aThirdAddressOpensTheSameDashboardBeforeTheUsualRetry() = withBothAddresses {
        val a = atHome()
        val backup = "https://backup.example"
        val homes = KioskPrefs(app).homes!!
        assertTrue(homes.change(homes.current!!.id) { h ->
            h.copy(alternatives = h.alternatives + HomeRoute(Where.AWAY, HomeAddress(backup, "manual", checked = true)))
        })
        fun fail() { session.progressDelegate!!.onPageStart(session, loads().last()); session.progressDelegate!!.onPageStop(session, false); idle() }
        fail()
        fail()
        assertEquals(listOf(local, remote, backup).map { "$it/lovelace/0?external_auth=1" }, loads())
        assertFalse("Try now" in texts(a))
        fail()
        pass(3_000)
        assertEquals(3, loads().size)
        assertTrue("Try now" in texts(a))
        tap(a, "Try now")
        assertEquals("$local/lovelace/0?external_auth=1", loads().last())
    }

    @Test fun whereNobodyAnswersAtHomeItTriesTheAddressForOutside() {
        val a = atHome()
        fun fail() { session.progressDelegate!!.onPageStart(session, loads().last()); session.progressDelegate!!.onPageStop(session, false); idle() }
        fail()
        assertEquals("$remote/lovelace/0?external_auth=1", loads().last())
        assertFalse(texts(a).toString(), "Try now" in texts(a))
        fail()
        pass(3_000)
        assertTrue("there neither", "Try now" in texts(a))
        tap(a, "Try now")
        assertTrue("then at home again: ${loads()}", loads().last().startsWith("$local/"))
    }

    /** Android says it while the app is in front; [HomeNetwork.Watch] waits a moment for the new network to settle. */
    @Test fun aPageStaysWhileItsStillGood() {
        val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
        fun changed() { shadowOf(cm).networkCallbacks.toList().forEach { it.onLost(cm.activeNetwork!!) }; pass(1_500) }
        on(null)
        atHome()
        drawn()
        pass(5_000) // someone who only just came would be moved in
        val there = loads().size
        assertTrue(loads().toString(), loads().last().startsWith("$remote/"))
        on("home")
        changed()
        assertEquals("someone is using it, and it works", there, loads().size)
        leaveAndComeBack {}
        assertTrue("the next time at home: ${loads()}", loads().last().startsWith("$local/"))
        drawn()
        on("cafe")
        changed()
        assertTrue("that one can't stay: ${loads()}", loads().last().startsWith("$remote/"))
        opened!!.pause().stop()
        assertEquals("it listens as long as there's a page", 1, shadowOf(cm).networkCallbacks.size)
        opened!!.destroy()
        assertEquals("and no longer", 0, shadowOf(cm).networkCallbacks.size)
        opened = null
    }

    private fun networkSays() { val cm = app.getSystemService(android.net.ConnectivityManager::class.java); shadowOf(cm).networkCallbacks.toList().forEach { it.onAvailable(cm.activeNetwork!!) } }
    private fun closes() = GeckoShadows.events.count { it.endsWith(".close") }

    /** The page has a token of its own, and would go on sending it to the address at home, wherever the phone is by then. */
    @Test fun aPageAtHomeClosesAlsoWhenSomethingAskedAboutAnotherHome() {
        atHome()
        drawn()
        val (_, cabin) = twoPlaces()
        KioskPrefs(app).homes!!.run { signInNow(get(cabin)!!) } // a check of the home that was open before, say
        val before = closes()
        on("cafe")
        networkSays()
        pass(48)
        assertEquals("${loads()}", before + 1, closes())
        pass(1_500)
        assertTrue(loads().toString(), loads().last().startsWith("$remote/"))
    }

    @Test fun aPageAtHomeClosesAsSoonAsThePhoneLeavesAlsoInTheBackground() {
        val a = atHome()
        drawn()
        session.navigationDelegate!!.onLocationChange(session, "$local/lovelace/garden?external_auth=1", emptyList(), false)
        opened!!.pause().stop()
        val before = closes()
        on("home")
        networkSays()
        pass(48)
        assertEquals("still there", before, closes())
        on(null)
        networkSays()
        pass(48)
        assertEquals("before the new network has settled", before + 1, closes())
        val loaded = loads().size
        pass(5_000)
        assertEquals("nothing opens in the background", loaded, loads().size)
        opened!!.restart().resume()
        idle()
        assertEquals("on the same page", "$remote/lovelace/garden?external_auth=1", loads().last())
        assertTrue(covered(a))
        failsToLoad()
        opened!!.pause().stop()
        on("home", which = 9)
        opened!!.restart().resume()
        idle()
        assertTrue("also when that one never came: ${loads()}", loads().last().endsWith("/lovelace/garden?external_auth=1"))
    }

    /** Home Assistant has no address for outside any more. A page that's still there gets no token, and would stand still. */
    @Test fun aPageAtAnAddressThatsGoneMovesToTheOneThereIs() {
        atHome(sure = false)
        drawn()
        session.navigationDelegate!!.onLocationChange(session, "$remote/lovelace/garden?external_auth=1", emptyList(), false)
        pass(6_000) // not only for someone who just came
        assertTrue(loads().toString(), loads().last().startsWith("$remote/"))
        KioskPrefs(app).homes!!.change(KioskPrefs(app).homeId!!) { it.copy(alternatives = emptyList()) }
        assertEquals("whoever asks first", local, KioskPrefs(app).haBase)
        pass(48)
        assertEquals("on the same page", "$local/lovelace/garden?external_auth=1", loads().last())
    }

    /** The question comes and goes with the Wi-Fi, also with the screen open. */
    @Test fun theAddressesFollowTheWifi() {
        val a = atHome()
        drawn()
        settings("$local/lovelace/0")
        tap(a, "Addresses")
        assertFalse("sure to be home", "I'm home here" in texts(a))
        on("cafe")
        networkSays()
        pass(1_300)
        assertTrue(texts(a).toString(), "I'm home here" in texts(a))
        on("elsewhere")
        networkSays()
        pass(1_300)
        tapOnce(a, "I'm home here")
        assertEquals("that finger was on its way for the last one", HOME, KioskPrefs(app).homes!!.current!!.sure)
        on(null)
        networkSays()
        pass(1_300)
        assertFalse("mobile data is nobody's home", "I'm home here" in texts(a))
    }

    /** The page is only at the address at home because of that word. */
    @Test fun aVpnThatNoLongerLeadsHomeTakesThePageWithIt() {
        val local = "http://192.0.2.10:8123"
        on(null, vpn = true)
        atHome(inside = local).finish()
        opened!!.pause().stop().destroy()
        KioskPrefs(app).homes!!.change(KioskPrefs(app).homeId!!) { it.copy(vpnHome = true) }
        val c = Robolectric.buildActivity(PocketActivity::class.java, Intent(app, PocketActivity::class.java)).setup()
        opened = c
        val a = c.get()
        pass(48)
        c.seen()
        pass(1_000)
        assertTrue(loads().last(), loads().last().startsWith("$local/"))
        drawn()
        settings("$local/lovelace/0")
        tap(a, "Addresses")
        val before = closes()
        tap(a, "My VPN leads home")
        assertEquals("at once", before + 1, closes())
        back(a)
        assertTrue(loads().last(), loads().last().startsWith("$remote/"))
    }

    /** Asked about one Wi-Fi, and on another by the tap: that one is asked about first. */
    @Test fun imHomeHereIsAboutTheWifiItWasAskedOn() {
        val a = atHome()
        drawn()
        settings("$local/lovelace/0")
        on("cafe")
        tap(a, "Addresses")
        assertTrue(texts(a).toString(), "I'm home here" in texts(a))
        on("elsewhere")
        tap(a, "I'm home here")
        assertEquals("nothing is noted", HOME, KioskPrefs(app).homes!!.current!!.sure)
        assertTrue("asked again", "I'm home here" in texts(a) && "Away from home" in texts(a))
        tap(a, "I'm home here")
        assertEquals("elsewhere".hashCode().toLong(), KioskPrefs(app).homes!!.current!!.sure)
    }

    @Test fun aPageOutsideStaysWhateverTheNetwork() {
        on(null)
        atHome()
        drawn()
        val before = closes()
        on("cafe")
        networkSays()
        pass(48)
        assertEquals(before, closes())
    }

    /** Vitro's connection, its pictures and its cameras go with its view. */
    @Test fun vitrosPageClosesTooWhenThePhoneLeaves() {
        app.getSharedPreferences("kiosk", 0).edit().putBoolean("pocket", true).commit()
        KioskPrefs(app).urlSetting = "$local/lovelace/0"
        KioskPrefs(app).auth = StoredAuth(local, "$local/glassworks/", "made-up-refresh")
        KioskPrefs(app).homes!!.change(KioskPrefs(app).homeId!!) { it.copy(networks = listOf("home"), sure = HOME) } // nobody answers here, and with a second address it would be there by now
        assertTrue(app.glassworks.engine is VitroEngine)
        val c = Robolectric.buildActivity(PocketActivity::class.java, Intent(app, PocketActivity::class.java)).setup()
        opened = c
        idle()
        fun shown() = app.glassworks.engine.drawing()?.shown
        fun vitro() = views(c.get().window.decorView).count { it.javaClass.simpleName == "VitroView" }
        assertEquals(1, vitro())
        c.pause().stop()
        on("cafe")
        networkSays()
        pass(48)
        assertEquals("gone with its connection: ${shown()} ${HaAuth.signedInBase} ${views(c.get().window.decorView).map { it.javaClass.simpleName }}", 0, vitro())
        c.restart().resume()
        idle()
        assertEquals(1, vitro())
    }

    /** At home its Home Assistant has an address that the browser, which started somewhere else, hasn't heard of. */
    private fun atHomeSomewhereNew() {
        on(null)
        atHome(outside = remote)
        drawn()
        KioskPrefs(app).homes!!.change(KioskPrefs(app).homeId!!) { it.copy(dashboard = "http://nas.local:8123/lovelace/0", alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress(remote, "manual", checked = true))), baseAt = Where.AT_HOME, sure = HOME) }
        KioskPrefs(app).homes!!.keepSignIn(KioskPrefs(app).homeId!!, StoredAuth("http://nas.local:8123", "http://nas.local:8123/glassworks/", "made-up-refresh"))
        KioskPrefs(app).homes!!.change(KioskPrefs(app).homeId!!) { it.copy(alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress(remote, "manual", checked = true)))) }
    }

    /** The browser has to know which plain http addresses are safe ones, for the microphone. */
    @Test fun movingInTheBrowserLearnsTheAddressFirstAndThenThePageComes() = countingEnds { ended ->
        atHomeSomewhereNew()
        leaveAndComeBack { on("home") }
        assertTrue(loads().last(), loads().last().startsWith("http://nas.local:8123/lovelace/0"))
        assertTrue(GeckoShadows.secureHosts, "nas.local" in GeckoShadows.secureHosts.split(","))
        val order = GeckoShadows.events
        assertTrue(order.indexOfLast { it.startsWith("pref ") } < order.indexOfLast { ".load http://nas.local" in it })
        pass(6_000)
        assertEquals(0, ended())
    }

    /** The phone goes on to another network while the browser still takes its time: only the page that's right there opens. */
    @Test fun aPageThatWaitsForTheBrowserGivesWayWhenThePhoneMovesOn() = countingEnds { ended ->
        atHomeSomewhereNew()
        GeckoShadows.prefAnswer = "never"
        leaveAndComeBack { on("home") }
        assertTrue("it waits", loads().none { "nas.local" in it })
        GeckoShadows.prefAnswer = "ok"
        on(null)
        networkSays()
        pass(1_300)
        assertTrue(loads().last(), loads().last().startsWith("$remote/"))
        pass(6_000)
        assertTrue(loads().toString(), loads().none { "nas.local" in it })
        assertEquals(0, ended())
    }

    /** Both WebSocket upgrades use the approved network. It goes away just before the second auth_required. */
    @Config(shadows = [LoopbackNetwork::class])
    @Test fun aVitroRetryCannotSendOnTheNextWifi() = withBothAddresses {
        val active = ShadowNetwork.newInstance(7)
        val lookup = Shadow.extract<LoopbackNetwork>(active)
        val approved = HomeNetwork(any = true, local = true, look = "home", which = HOME, active = active)
        network.set(null, { _: android.content.Context -> approved })
        val sent = LinkedBlockingQueue<Int>()
        val server = HttpServer(0, { req ->
            HttpResponse.webSocket(requireNotNull(WebSocketStreams.key(req)), 5_000) { ws ->
                val retry = lookup.names.size == 2
                if (retry) on("other")
                ws.output.write("""{"type":"auth_required"}""".toByteArray())
                ws.output.flush()
                val count = ws.input.read(ByteArray(1024))
                sent += count
                if (!retry) {
                    ws.output.write("""{"type":"auth_invalid"}""".toByteArray())
                    ws.output.flush()
                }
            }
        }, InetAddress.getLoopbackAddress())
        server.start()
        try {
            val address = "http://homeassistant.local:${server.localPort}"
            atHome(inside = address)
            val tokens = LinkedBlockingQueue<HaToken>()
            HaToken.panel(true) { tokens += it }
            val fresh = tokens.poll(10, TimeUnit.SECONDS) as HaToken.Ok
            val first = HaToken.Ok("expired", connection = requireNotNull(fresh.connection))
            val requested = CopyOnWriteArrayList<Boolean>()
            val client = HaDashboardClient(
                haBase = address,
                tokenProvider = { force, done -> requested += force; done(if (force) fresh else first) },
                store = EntityStore(),
                connect = { error("unbound socket") },
                listener = object : HaDashboardClient.Listener {},
            )
            try {
                client.start(null)
                assertTrue("first login", (sent.poll(10, TimeUnit.SECONDS) ?: -1) > 0)
                assertEquals("closed before sending the fresh token", -1, sent.poll(10, TimeUnit.SECONDS))
                assertEquals(listOf(false, true), requested.toList())
                assertEquals(listOf("homeassistant.local", "homeassistant.local"), lookup.names.toList())
                assertEquals(2, lookup.boundSocketCount())
            } finally {
                client.close()
            }
        } finally {
            server.stop()
        }
    }

    @Test fun aVpnWithoutARouteDoesNotOfferAButtonThatCannotOpenTheHome() {
        on(null, vpn = true)
        val a = atHome(outside = null)
        assertTrue(loads().isEmpty())
        assertFalse("My VPN leads home" in texts(a))
        tap(a, "Add an address")
        assertTrue("At home" in texts(a))
    }

    @Test fun aVpnLeadsHomeOnceSomeoneSaysSo() {
        val local = "http://192.0.2.10:8123"
        on(null, vpn = true)
        val a = atHome(inside = local)
        drawn()
        settings("$remote/lovelace/0")
        tap(a, "Addresses")
        tap(a, "My VPN leads home")
        assertTrue(KioskPrefs(app).homes!!.current!!.vpnHome)
        back(a)
        leaveAndComeBack {}
        assertTrue(loads().last(), loads().last().startsWith("$local/"))
    }

    // ---- the home the phone is at

    /** [atHome]'s, and a cabin with its own network, "cabin", in the browser too. */
    private fun twoPlaces(): Pair<String, String> {
        val homes = KioskPrefs(app).homes!!
        val cabin = homes.add("http://cabin.local:8123", "manual", "Cabin", signIn = StoredAuth("http://cabin.local:8123", "http://cabin.local:8123/glassworks/", "made-up-cabin"))!!
        homes.change(cabin.id) { it.copy(vitro = false, networks = listOf("cabin"), haId = "cabins", alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress("https://cabin.example", "manual", checked = true)))) }
        return homes.current!!.id to cabin.id
    }
    private val open get() = KioskPrefs(app).homeId

    @Test fun comingToAnotherHomeOpensItAndSaysSo() = countingEnds {
        val a = atHome()
        drawn()
        val (house, cabin) = twoPlaces()
        leaveAndComeBack { on(null) }
        assertEquals("mobile data: the one used last", house, open)
        drawn()
        leaveAndComeBack { on("cabin") }
        assertEquals(cabin, open)
        assertTrue("until it's sure, over https: ${loads().last()}", loads().last().startsWith("https://cabin.example/"))
        drawn()
        assertTrue(anywhere(a).toString(), "Cabin, you're on its Wi-Fi" in anywhere(a))
        pass(5_000)
        assertFalse("and it goes by itself", "Cabin, you're on its Wi-Fi" in anywhere(a))
    }

    @Test fun aHomeSomeoneChoseStaysUntilTheyGoSomewhereElse() = countingEnds {
        val a = atHome()
        drawn()
        val (house, cabin) = twoPlaces()
        settings("$local/lovelace/0")
        tap(a, "Harbour House")
        tap(a, "Cabin")
        assertEquals(cabin, open)
        assertTrue("out, so over https: ${loads().last()}", loads().last().startsWith("https://cabin.example/"))
        drawn()
        leaveAndComeBack {}
        assertEquals("still at the house, and still the one they chose", cabin, open)
        leaveAndComeBack { on(null) }
        assertEquals(cabin, open)
        leaveAndComeBack { on("home") }
        assertEquals("the same Wi-Fi a moment later", cabin, open)
        leaveAndComeBack { on("elsewhere") }
        leaveAndComeBack { on("home") }
        assertEquals("home again", house, open)
    }

    /** The app is in front for hours, and the Wi-Fi drops for a moment. */
    @Test fun aMomentWithoutTheWifiDoesntUndoWhatSomeoneChose() = countingEnds {
        val a = atHome()
        drawn()
        val (_, cabin) = twoPlaces()
        settings("$local/lovelace/0")
        tap(a, "Harbour House")
        tap(a, "Cabin")
        drawn()
        val homes = KioskPrefs(app).homes!!
        homes.pick(homes.picked!!.copy(seen = 0))
        pass(500)
        assertEquals("nothing is written while nothing happens", 0L, homes.picked!!.seen)
        on(null)
        networkSays()
        pass(1_300)
        val left = homes.picked!!
        assertTrue("until now", System.currentTimeMillis() - left.seen < 60_000)
        pass(500)
        assertEquals("once", left, homes.picked)
        on("home", which = 5)
        networkSays()
        pass(1_300)
        assertEquals(cabin, open)
        assertFalse(anywhere(a).toString(), "You're at Harbour House" in anywhere(a))
    }

    /** With a page in use it's a small offer, and once. */
    @Test fun whoeverUsesTheAppIsOnlyAsked() = countingEnds {
        val cm = app.getSystemService(android.net.ConnectivityManager::class.java)
        fun changed() { shadowOf(cm).networkCallbacks.toList().forEach { it.onLost(cm.activeNetwork!!) }; pass(1_500) }
        on(null)
        val a = atHome()
        drawn()
        val (house, cabin) = twoPlaces()
        pass(6_000) // or it would open by itself, for someone who only just came
        on("cabin")
        changed()
        assertEquals(house, open)
        assertTrue(anywhere(a).toString(), "You're at Cabin" in anywhere(a))
        pass(11_000)
        changed()
        assertFalse("not again", "You're at Cabin" in anywhere(a))
        on(null)
        changed()
        on("cabin", which = 4)
        changed()
        assertTrue("there again", "You're at Cabin" in anywhere(a))
        on(null)
        changed()
        idle()
        assertFalse("it goes when the phone does", "You're at Cabin" in anywhere(a))
        on("cabin", which = 5)
        changed()
        pass(1_100)
        views(a.window.decorView).filterIsInstance<android.widget.TextView>().last { it.isShown && it.text.toString() == "Open" }.performClick()
        idle()
        assertEquals(cabin, open)
    }

    /** On a network the app doesn't know, Home Assistant's own id says whose house it is. It vouches for nothing: https alone goes out. */
    @Test fun anAnnouncedHomeOpensAtItsOutsideAddress() = countingEnds {
        on("new")
        atHome()
        val first = session
        val (house, cabin) = twoPlaces()
        announced!!(HaService("stranger", "Someone's", listOf("http://192.0.2.77:8123")))
        pass(1_100)
        assertEquals(house, open)
        cabinSays()
        pass(1_100)
        assertEquals("nobody has got anywhere yet", cabin, open)
        assertTrue("the first one's page is closed: ${GeckoShadows.events}", GeckoShadows.events.any { it.endsWith("close") })
        first.progressDelegate!!.onPageStop(first, false)
        pass(4_000)
        assertFalse("and says nothing any more", texts(opened!!.get()).any { it.startsWith("Can't reach") || it.startsWith("Are you at") })
        assertTrue(loads().last(), loads().last().startsWith("https://cabin.example/"))
    }

    private fun cabinSays() = announced!!(HaService("cabins", "Cabin", listOf("http://cabin.local:8123")))

    /** A home from before homes had networks takes the first one for its own. Anyone may announce its id: only a person opens it. */
    @Test fun aHomeWithNoNetworkIsNotOpenedByItsId() = countingEnds {
        on("new")
        atHome()
        val (house, cabin) = twoPlaces()
        KioskPrefs(app).homes!!.change(cabin) { it.copy(networks = emptyList(), alternatives = emptyList()) }
        cabinSays()
        pass(3_000)
        assertEquals(house, open)
        assertTrue(loads().toString(), loads().none { "cabin" in it })
    }

    /** What was heard on one network gets here once the phone is on another one, or from a listener that was sent away. */
    @Test fun whatWasHeardSomewhereElseCountsForNothing() = countingEnds {
        on("new")
        atHome()
        val (house) = twoPlaces()
        val first = announced!!
        on("elsewhere")
        first(HaService("cabins", "Cabin", listOf("http://cabin.local:8123")))
        pass(1_500)
        assertEquals("on another Wi-Fi by now", house, open)
        on("new")
        leaveAndComeBack {}
        first(HaService("cabins", "Cabin", listOf("http://cabin.local:8123")))
        pass(1_500)
        assertEquals("the one from before", house, open)
        cabinSays()
        on("elsewhere")
        pass(1_500)
        assertEquals("gone before it was weighed", house, open)
    }

    @Test fun leavingTheWifiEndsTheListening() {
        on("new")
        atHome()
        assertNotNull(announced)
        on(null)
        networkSays()
        pass(48)
        assertNull(announced)
    }

    /** Two homes on one network that the app doesn't know: whichever is heard first, it's the one used last. */
    @Test fun ofTwoHomesThatAreAnnouncedTheOneUsedLastStays() = countingEnds {
        on("new")
        atHome()
        val (house, cabin) = twoPlaces()
        KioskPrefs(app).homes!!.change(house) { it.copy(haId = "ours") }
        cabinSays()
        pass(300)
        announced!!(HaService("ours", "Harbour House", listOf("http://192.0.2.10:8123")))
        pass(3_000)
        assertEquals(house, open)
        leaveAndComeBack { on("newer") }
        cabinSays()
        pass(1_100)
        assertEquals("the only one here", cabin, open)
        announced!!(HaService("ours", "Harbour House", listOf("http://192.0.2.10:8123")))
        pass(3_000)
        assertEquals("no way back by itself", cabin, open)
    }

    @Test fun itMovesByItselfOnceAndAnOfferTakenIsAChoice() = countingEnds {
        val came = android.os.SystemClock.elapsedRealtime()
        on("new")
        val a = atHome(wait = 48) // all of this within the five seconds in which it would move by itself
        val (_, cabin) = twoPlaces()
        val homes = KioskPrefs(app).homes!!
        val lake = homes.add("http://lake.local:8123", "manual", "Lake", signIn = StoredAuth("http://lake.local:8123", "http://lake.local:8123/glassworks/", "made-up-lake"))!!.id
        homes.change(lake) { it.copy(vitro = false, networks = listOf("lake"), haId = "lakes", alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress("https://lake.example", "manual", checked = true)))) }
        cabinSays()
        pass(1_100)
        assertEquals(cabin, open)
        drawn()
        // As if that one hadn't been heard: it would stay for that alone.
        for (name in listOf("announced", "gathered")) PocketActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.set(a, 0L to emptySet<String>())
        announced!!(HaService("lakes", "Lake", listOf("http://lake.local:8123")))
        pass(1_050)
        assertEquals("once for each time the phone comes there", cabin, open)
        assertTrue("later than that it wouldn't move anyway, and this would say nothing", android.os.SystemClock.elapsedRealtime() - came < 5_000)
        assertTrue(anywhere(a).toString(), "You're at Lake" in anywhere(a))
        pass(1_100)
        assertNull(homes.picked)
        views(a.window.decorView).filterIsInstance<android.widget.TextView>().last { it.isShown && it.text.toString() == "Open" }.performClick()
        idle()
        assertEquals(lake, open)
        assertNotNull("theirs from now on", homes.picked)
    }

    /** Someone copies the new address from another app and comes back. */
    @Test fun nobodyLosesWhatTheyAreTypingToAnotherHome() = countingEnds {
        val a = atHome()
        drawn()
        val (house) = twoPlaces()
        settings("$local/lovelace/0")
        tap(a, "Addresses")
        tap(a, "Away from home")
        field(a).setText("https://harbour.exa")
        leaveAndComeBack { on("cabin") }
        pass(3_000)
        assertEquals(house, open)
        assertEquals("https://harbour.exa", field(a).text.toString())
    }

    /** A stranger with the cabin's address, on a Wi-Fi like the cabin's, and the cabin's id copied. Harbour House is open meanwhile. */
    @Test fun aStrangerAtTheOtherHomesAddressGetsNothingEither() = countingEnds {
        on("new")
        atHome()
        val (house, cabin) = twoPlaces()
        KioskPrefs(app).homes!!.change(cabin) { it.copy(networks = listOf("new"), alternatives = emptyList()) }
        cabinSays()
        announced!!(HaService("stranger", "Someone's", listOf("http://cabin.local:8123")))
        pass(3_000)
        assertEquals(house, open)
        assertTrue(loads().toString(), loads().none { "cabin" in it })
        assertEquals("new".hashCode().toLong(), KioskPrefs(app).homes!!.get(cabin)!!.stranger)
    }

    /** The disk is full, say: the home that stays open is nobody's choice. */
    @Test fun aHomeThatWouldNotOpenIsNoChoice() = countingEnds {
        val a = atHome()
        drawn()
        val (house, cabin) = twoPlaces()
        settings("$local/lovelace/0")
        tap(a, "Harbour House")
        assertTrue(HaAuth.removeHome(cabin)) // gone as it's tapped
        tap(a, "Cabin")
        assertEquals(house, open)
        assertNull(KioskPrefs(app).homes!!.picked)
    }

    /** "You're at Cabin", and then the house says that it's here too. */
    @Test fun anOfferGoesOnceTheOpenHomeIsHeardToo() = countingEnds {
        on("new")
        val a = atHome()
        drawn()
        val (house) = twoPlaces()
        KioskPrefs(app).homes!!.change(house) { it.copy(haId = "ours") }
        a.onUserInteraction()
        cabinSays()
        pass(1_100)
        assertTrue(anywhere(a).toString(), "You're at Cabin" in anywhere(a))
        announced!!(HaService("ours", "Harbour House", listOf("http://192.0.2.10:8123")))
        pass(1_100)
        idle()
        assertFalse(anywhere(a).toString(), "You're at Cabin" in anywhere(a))
        assertEquals(house, open)
    }

    /** Someone is about to do something about it. */
    @Test fun whoeverUsesTheLoadingScreenIsNotTakenAway() = countingEnds {
        on(null)
        val a = atHome()
        val (house) = twoPlaces()
        failsToLoad()
        pass(1_000)
        a.onUserInteraction()
        on("cabin")
        networkSays()
        pass(1_300)
        assertEquals(house, open)
        assertTrue("it's offered over that screen", covered(a) && "You're at Cabin" in anywhere(a))
        val word = views(a.window.decorView).single { it.javaClass.simpleName == "HomeWord" }.parent as android.view.ViewGroup
        assertTrue(word.indexOfChild(views(a.window.decorView).single { it.javaClass.simpleName == "HomeWord" }) > word.indexOfChild(loading(a)))
    }

    /** At the house, using the page as the phone goes over to the cabin's Wi-Fi. The app closes that page, and nobody else did. [first]: what the app hears before Android says anything of the network. */
    private fun usingItAsTheWifiGoes(outside: String?, touches: Boolean = true, first: (house: String) -> Unit = {}): Pair<String, String> {
        val a = atHome(outside = outside)
        drawn()
        val places = twoPlaces()
        if (touches) a.onUserInteraction()
        pass(if (touches) 1_000 else 5_000)
        val before = closes()
        on("cabin")
        first(places.first)
        networkSays()
        pass(48)
        assertEquals("that page can't stay", before + 1, closes())
        pass(1_300)
        return places
    }

    @Test fun aPageInUseGoesOnOutsideAndTheOtherHomeIsOffered() = countingEnds {
        val (house) = usingItAsTheWifiGoes(outside = remote)
        assertEquals(house, open)
        assertTrue(loads().last(), loads().last().startsWith("$remote/"))
        assertTrue("You're at Cabin" in anywhere(opened!!.get()))
        drawn()
        networkSays()
        pass(1_300)
        assertEquals("nor once it's there again", house, open)
    }

    /** Nobody touches a page to read it. */
    @Test fun aPageSomeoneReadsGoesOnOutsideToo() = countingEnds {
        val (house) = usingItAsTheWifiGoes(outside = remote, touches = false)
        assertEquals(house, open)
        assertTrue(loads().last(), loads().last().startsWith("$remote/"))
        assertTrue("You're at Cabin" in anywhere(opened!!.get()))
    }

    /** The house has just said its name, or its colors changed: the app looks at the homes again, and is the first to see the other Wi-Fi. */
    @Test fun aPageSomeoneReadsGoesOnOutsideAlsoWhenAHomeIsSavedRightThen() = countingEnds {
        val (house) = usingItAsTheWifiGoes(outside = remote, touches = false) { id -> assertTrue(KioskPrefs(app).homes!!.change(id) { it.copy(dark = it.dark != true) }) }
        assertEquals(house, open)
        assertTrue(loads().last(), loads().last().startsWith("$remote/"))
        assertTrue("You're at Cabin" in anywhere(opened!!.get()))
    }

    /** On the cabin's Wi-Fi with the house's page from outside, which stays: the cabin is only offered. Then [goes] takes that page, and the homes are looked at again. */
    private fun readingAsThePageGoes(goes: (house: String) -> Unit): String {
        on(null)
        atHome()
        drawn()
        val (house) = twoPlaces()
        pass(5_000)
        on("cabin")
        networkSays()
        pass(1_300)
        assertEquals(house, open)
        assertFalse("the page stays", covered(opened!!.get()))
        goes(house)
        pass(48)
        assertTrue("that page went", covered(opened!!.get()))
        assertTrue(KioskPrefs(app).homes!!.change(house) { it.copy(dark = it.dark != true) })
        pass(1_300)
        assertEquals(house, open)
        return house
    }

    /** Home Assistant names another address, and nobody has shown yet that it's the same one there. That may take a while, or fail. */
    @Test fun aPageSomeoneReadsWaitsForItsHomesNewAddress() = countingEnds {
        val house = readingAsThePageGoes { house -> assertTrue(KioskPrefs(app).homes!!.change(house) { it.copy(alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress("https://pier.example", "home_assistant")))) }) }
        pass(20_000)
        assertTrue(KioskPrefs(app).homes!!.change(house) { it.copy(dark = it.dark != true) })
        pass(1_300)
        assertEquals("also once nothing more is heard", house, open)
        assertFalse(loads().toString(), loads().any { it.startsWith("https://pier.example/") })
        assertTrue(KioskPrefs(app).homes!!.change(house) { it.copy(alternatives = it.alternatives.map { route -> route.copy(address = route.address.copy(checked = true)) }) })
        pass(1_300)
        assertEquals(house, open)
        assertTrue(loads().last(), loads().last().startsWith("https://pier.example/"))
    }

    /** Another Home Assistant answers there, so that address is dropped, or someone takes it away: nothing is left to wait for. */
    @Test fun withNoAddressToWaitForThePageGivesWayToTheOtherHome() = countingEnds {
        val house = readingAsThePageGoes { house -> assertTrue(KioskPrefs(app).homes!!.change(house) { it.copy(alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress("https://pier.example", "home_assistant")))) }) }
        assertTrue(KioskPrefs(app).homes!!.change(house) { it.copy(alternatives = emptyList()) })
        pass(1_300)
        assertEquals("Cabin", KioskPrefs(app).homes!!.current!!.title)
    }

    @Test fun aPageSomeoneReadsGoesOnWhereItsHomeMovedTo() = countingEnds {
        readingAsThePageGoes { house -> assertTrue(KioskPrefs(app).homes!!.change(house) { it.copy(alternatives = listOf(HomeRoute(Where.AWAY, HomeAddress("https://pier.example", "home_assistant", checked = true)))) }) }
        assertTrue(loads().last(), loads().last().startsWith("https://pier.example/"))
    }

    @Test fun aPageThatCrashedUnderSomeoneOpensAgain() = countingEnds {
        val before = loads().size
        readingAsThePageGoes { session.contentDelegate!!.onCrash(session) }
        assertTrue(loads().toString(), loads().size > before + 1)
        assertTrue(loads().last(), loads().last().startsWith("$remote/"))
    }

    /** There's nothing left to interrupt. */
    @Test fun aPageInUseThatCantGoOnGivesWayToTheOtherHome() = countingEnds {
        val (_, cabin) = usingItAsTheWifiGoes(outside = null)
        assertEquals(cabin, open)
        drawn()
        assertTrue("Cabin, you're on its Wi-Fi" in anywhere(opened!!.get()))
    }

    /** A café's router may look like the cabin's. The sign-in for the cabin would go out over http there: its own id has to say so first. */
    @Test fun aHomeWithOnlyHttpWaitsToBeHeard() = countingEnds {
        on(null)
        atHome()
        drawn()
        val (house, cabin) = twoPlaces()
        KioskPrefs(app).homes!!.change(cabin) { it.copy(alternatives = emptyList()) }
        leaveAndComeBack { on("cabin") }
        assertEquals("by the look alone", house, open)
        cabinSays()
        pass(1_100)
        assertEquals(cabin, open)
        assertTrue(loads().last(), loads().last().startsWith("http://cabin.local:8123/"))
    }

    @Test fun andWhenNobodySaysItsNameItsOffered() = countingEnds {
        on(null)
        val a = atHome()
        drawn()
        val (house, cabin) = twoPlaces()
        val homes = KioskPrefs(app).homes!!
        homes.change(cabin) { it.copy(alternatives = emptyList()) }
        leaveAndComeBack { on("cabin") }
        pass(9_000)
        assertFalse("it may still be heard", "You're at Cabin" in anywhere(a))
        pass(1_500)
        assertEquals(house, open)
        assertTrue(anywhere(a).toString(), "You're at Cabin" in anywhere(a))
        assertTrue(loads().toString(), loads().none { "cabin" in it })
        pass(1_100)
        views(a.window.decorView).filterIsInstance<android.widget.TextView>().last { it.isShown && it.text.toString() == "Open" }.performClick()
        idle()
        assertEquals(cabin, open)
        assertNotNull("theirs from now on", homes.picked)
    }

    /** Both houses have the router they came with. */
    @Test fun ofTwoHomesThatLookTheSameItIsTheOneThatsAnnounced() = countingEnds {
        on(null)
        atHome(sure = false)
        drawn()
        val (house, cabin) = twoPlaces()
        val homes = KioskPrefs(app).homes!!
        for (id in listOf(house, cabin)) homes.change(id) { it.copy(networks = listOf("same")) }
        leaveAndComeBack { on("same") }
        assertEquals(house, open)
        cabinSays()
        pass(1_100)
        assertEquals(cabin, open)
    }

    /** With TalkBack nothing touches the screen, and no key is pressed. */
    @Test fun whoeverExploresWithTalkBackIsUsingIt() = usedWithTalkBack(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED)
    @Test fun whoeverTapsWithTalkBackIsUsingIt() = usedWithTalkBack(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_CLICKED)

    private fun usedWithTalkBack(kind: Int) = countingEnds {
        val talkBack = shadowOf(app.getSystemService(android.view.accessibility.AccessibilityManager::class.java))
        on(null)
        val a = atHome()
        drawn()
        val (house) = twoPlaces()
        leaveAndComeBack {}
        val view = page(a)
        talkBack.setEnabled(true)
        view.parent.requestSendAccessibilityEvent(view, android.view.accessibility.AccessibilityEvent.obtain(kind))
        talkBack.setEnabled(false)
        on("cabin")
        networkSays()
        pass(1_300)
        assertEquals(house, open)
        assertTrue(anywhere(a).toString(), "You're at Cabin" in anywhere(a))
    }

    /** With nobody answering, a new try comes every ten seconds. The radio needn't listen all that time. */
    @Test fun anUnreachableHomeDoesntListenAllTheTime() = withBothAddresses {
        atHome(sure = false)
        val before = listens
        repeat(11) { failsToLoad(); pass(10_500) }
        assertTrue("${listens - before} times in two minutes", listens - before in 1..2)
    }

    /** Anyone may say the same id. So the home's own, at its own address, makes the app sure of nothing. */
    @Test fun whoeverAnnouncesTheHomesIdGetsNoSignIn() {
        atHome(sure = false)
        KioskPrefs(app).homes!!.change(open!!) { it.copy(haId = "ours") }
        assertTrue(loads().toString(), loads().last().startsWith("$remote/"))
        for (look in listOf("home", "elsewhere")) {
            on(look)
            leaveAndComeBack {}
            announced!!(HaService("ours", "Harbour House", listOf(local)))
            pass(2_000)
            assertNull(KioskPrefs(app).homes!!.current!!.sure)
            assertTrue(loads().toString(), loads().none { it.startsWith("$local/") })
        }
    }

    /** Two houses with the same router and the same `homeassistant.local`. */
    @Test fun anotherHomeAssistantAtTheHomesAddressGetsNothingMore() {
        val a = atHome(outside = null)
        drawn()
        announced!!(HaService("ours", "Harbour House", listOf(local)))
        idle()
        assertEquals("ours", KioskPrefs(app).homes!!.current!!.haId)
        leaveAndComeBack {}
        assertEquals(1, loads().size)
        announced!!(HaService("another", "Someone's", listOf(local)))
        idle()
        assertTrue(texts(a).toString(), "Are you at Harbour House?" in texts(a))
        val done = java.util.concurrent.LinkedBlockingQueue<HaAuth.Access>()
        HaAuth.accessToken(force = true) { done += it }
        assertEquals(HaAuth.Access.Failed("not_at_home", signedOut = false), done.poll(10, java.util.concurrent.TimeUnit.SECONDS))
        pass(1_100) // the button takes no tap that was on its way as it came up
        tap(a, "I'm home here")
        assertNull("the one there now", KioskPrefs(app).homes!!.current!!.haId)
        assertTrue(loads().toString(), loads().last().startsWith("$local/"))
    }

    /** While [block] runs, nothing that the app saves reaches the disk, and Android says so. */
    private fun withAFullDisk(block: () -> Unit) {
        val (prefs, kept) = listOf("shared_prefs", "kept_prefs").map { java.io.File(app.dataDir, it) }
        assertTrue(prefs.renameTo(kept) && prefs.createNewFile())
        try { block() } finally { assertTrue(prefs.delete() && kept.renameTo(prefs)) }
    }

    @Test fun norWhenThatCantBeWrittenDown() {
        val a = atHome()
        drawn()
        val homes = KioskPrefs(app).homes!!
        homes.change(open!!) { it.copy(haId = "ours") }
        withAFullDisk {
            assertFalse("the disk is full", homes.change(open!!) { it.copy(name = "Lake") })
            announced!!(HaService("another", "Someone's", listOf(local)))
            pass(1_500)
        }
        assertNull("it isn't written", homes.current!!.stranger)
        assertEquals("$remote/lovelace/0?external_auth=1", loads().last())
        leaveAndComeBack {}
        assertTrue("also later on this connection: ${loads()}", loads().last().startsWith("$remote/"))
        leaveAndComeBack { on("home", which = 77) }
        homes.change(open!!) { it.copy(sure = 77) }
        leaveAndComeBack {}
        assertTrue("another connection is another matter: ${loads()}", loads().last().startsWith("$local/"))
        assertFalse(a.isFinishing)
    }

    // ---- a way out of every screen

    @Suppress("DEPRECATION") private fun back(a: Activity) { a.onBackPressed(); idle() }
    private fun signOut() {
        val done = java.util.concurrent.CountDownLatch(1)
        HaAuth.signOut("test") { done.countDown() }
        assertTrue(done.await(10, java.util.concurrent.TimeUnit.SECONDS))
        idle()
    }

    @Test fun backFromAWrongFirstAddressForgetsItAndAsksForAnother() {
        val a = pocket(signedIn = false)
        started()
        back(a)
        assertEquals(0, KioskPrefs(app).homes!!.all.size)
        assertTrue(setupOpened())
        assertFalse(shadowOf(a).isTaskMovedToBack)
    }

    @Test fun repeatedPocketSignOutAfterExpiryLoadsAgainEachTime() {
        val a = pocket()
        endedAt { moveTo(it, second = null, shared = false) }
        tap(a, "Sign in here again")
        awaitLoginPage()
        assertNull(KioskPrefs(app).auth)
        repeat(2) {
            val before = session
            val count = loads().size
            signOut()
            assertTrue(session !== before)
            assertEquals(dev.glassworks.web.WebContexts.current(app, ""), session.settings.contextId)
            assertTrue(loads().size > count && "/auth/authorize?" in loads().last())
        }
    }

    @Test fun lateCallbacksOfAClosedSessionChangeNothing() {
        val a = pocket()
        val gone = secondHome()
        assertTrue(HaAuth.removeHome(gone.id))
        fun left() = gone.id in KioskPrefs(app).homes!!.spacesGone
        val heard = mutableListOf<String>()
        val page = app.glassworks.engine.open(a, object : PageHost {
            override fun onPageStart(url: String) { heard += "start" }
            override fun onPageStop(success: Boolean) { heard += "stop" }
            override fun onFirstPaint() { heard += "paint" }
            override fun onLocationChange(url: String?) { heard += "location" }
            override fun redirect(url: String): String? = null.also { heard += "redirect" }
            override fun onContentGone(killed: Boolean) { heard += "gone" }
            override fun trusts(url: String) = true
            override fun onAndroidPermissions(permissions: List<String>, answer: (Boolean) -> Unit) = answer(false)
            override fun onConnect(port: PagePort) { heard += "connect" }
            override fun onPortMessage(port: PagePort, message: org.json.JSONObject) { heard += "message" }
        }, 0)
        val old = session
        val progress = old.progressDelegate!!
        val content = old.contentDelegate!!
        val navigation = old.navigationDelegate!!
        signOut()
        page.load("$base/auth/authorize?test=login")
        val now = session
        assertTrue(now !== old)
        assertTrue("to clear with the next page", left())
        val count = loads().size
        heard.clear()

        progress.onPageStart(old, "$base/old")
        progress.onPageStop(old, true)
        content.onCrash(old)
        content.onKill(old)
        navigation.onCanGoBack(old, true)
        navigation.onLocationChange(old, "$base/old", mutableListOf(), false)
        assertNull(navigation.onNewSession(old, "$base/window"))
        val request = GeckoShadows.allocate(GeckoSession.NavigationDelegate.LoadRequest::class.java)
        GeckoShadows.setField(request, request.javaClass, "uri", "$base/old")
        GeckoShadows.setField(request, request.javaClass, "target", GeckoSession.NavigationDelegate.TARGET_WINDOW_CURRENT)
        val answers = mutableListOf<AllowOrDeny?>()
        navigation.onLoadRequest(old, request)?.accept { answers += it }
        idle()
        assertEquals(emptyList<String>(), heard)
        assertEquals(listOf<AllowOrDeny?>(AllowOrDeny.DENY), answers)
        assertEquals("nothing loads", count, loads().size)
        assertFalse(page.canGoBack)
        assertTrue("the new page hasn't loaded yet", left())

        progress.onPageStop(now, true)
        assertEquals(listOf("stop"), heard)
        assertFalse(left())
        page.close()
    }

    @Test fun movingAnOpenHomeToAnotherAccountReopensEvenWithoutNotify() {
        pocket()
        val prefs = KioskPrefs(app)
        for (notify in listOf(false, true)) {
            val before = session
            val count = loads().size
            val next = if (notify) base else "http://192.0.2.20:8123"
            val signIn = StoredAuth(next, "$next/glassworks/", "made-up-$notify")
            assertTrue(HaAuth.moveHome(prefs.homeId!!, next, signIn, notify = notify))
            idle()
            assertTrue(session !== before)
            assertEquals(dev.glassworks.web.WebContexts.current(app, prefs.homeSpace), session.settings.contextId)
            assertTrue(loads().size > count && loads().last().startsWith("$next/"))
        }
    }

    @Test fun backFromTheLoginPageOfTheOnlyHomeLeadsOn() {
        val a = pocket()
        signOut()
        assertTrue("/auth/authorize?" in loads().last())
        back(a)
        assertTrue(texts(a).toString(), "Add a home" in texts(a) && "Sign in here" in texts(a))
        assertEquals("someone used it: it stays", 1, KioskPrefs(app).homes!!.all.size)
        tap(a, "Sign in here")
        assertFalse("its login page is right behind", "Add a home" in texts(a))
        back(a)
        back(a)
        assertTrue("Back twice still leaves the app", shadowOf(a).isTaskMovedToBack)
    }

    @Test fun withEveryHomeSignedOutEachCanBeSignedInToAgain() {
        val a = pocket()
        val first = KioskPrefs(app).homeId!!
        val second = secondInBrowser()
        signOut()
        assertEquals("the other one is still signed in", second.id, KioskPrefs(app).homeId)
        assertEquals(second.id, session.settings.contextId)
        signOut()
        assertEquals(second.id, KioskPrefs(app).homeId)
        val secondLogin = session.settings.contextId
        assertNotNull(secondLogin)
        assertTrue("the second home left its old storage", secondLogin != second.id)
        back(a)
        tap(a, "192.0.2.10") // the first home has no name of its own
        assertEquals(first, KioskPrefs(app).homeId)
        assertTrue(loads().last(), "/auth/authorize?" in loads().last())
        assertNotNull("the first home left the default context", session.settings.contextId)
        assertTrue("each login has its own browser storage", session.settings.contextId != secondLogin)
    }

    @Test fun aHomeNobodySignedInToIsGoneWhicheverWaySomeoneLeavesIt() {
        val a = pocket()
        val first = KioskPrefs(app).homeId!!
        KioskPrefs(app).homes!!.change(first) { it.copy(name = "Harbour House") }
        val added = KioskPrefs(app).homes!!.add("http://192.0.2.99:8123", "manual")!!
        settings()
        tap(a, "Harbour House")
        tap(a, "192.0.2.99")
        assertEquals(added.id, KioskPrefs(app).homeId)
        session.progressDelegate!!.onPageStart(session, loads().last())
        session.progressDelegate!!.onPageStop(session, false)
        pass(2_000)
        tap(a, "Open another home")
        tap(a, "Harbour House")
        assertEquals(listOf(first), KioskPrefs(app).homes!!.all.map { it.id })
    }

    @Test fun theOtherHomesAreOfferedAfterThreeSeconds() {
        val a = pocket()
        fun connecting(seconds: Long) {
            session.progressDelegate!!.onPageStart(session, "$base/lovelace/0?external_auth=1")
            pass(seconds * 1_000)
        }
        connecting(9)
        assertFalse("one home: only once it failed", "Use another address" in texts(a))
        secondInBrowser()
        KioskPrefs(app).homes!!.current!!.let { HaAuth.signInStored("test"); idle() } // a page of its own, and a new wait
        connecting(2)
        assertFalse(texts(a).toString(), "Open another home" in texts(a))
        connecting(2)
        assertTrue(texts(a).toString(), "Open another home" in texts(a))
        val port = GeckoShadows.FakePort("$base/lovelace/0", true)
        GeckoShadows.messageDelegate!!.onConnect(port)
        port.delegate!!.onPortMessage(JSONObject().put("type", "ready").put("why", "drawn").put("settleMs", 0), port)
        pass(5_000)
        assertFalse("not over the dashboard", "Open another home" in texts(a))
    }

    @Test fun theQuestionOffersOnlyHomesThatCanBeTheAnswer() {
        val a = pocket()
        val second = secondInBrowser()
        endedAt {
            moveTo(it, second.id, shared = false)
            KioskPrefs(app).homes!!.add("https://ha.example", "manual", "The office", signIn = StoredAuth("https://ha.example", "https://ha.example/glassworks/", "made-up-office"))
        }
        assertTrue(texts(a).toString(), "Which home are you in?" in texts(a) && "The other house" in texts(a))
        assertFalse("https says nothing of where someone is", "The office" in texts(a))
        started()
        tap(a, "None of these")
        assertTrue(setupOpened())
        assertTrue("the question waits", "None of these" in texts(a))
        back(a)
        assertTrue("and a way back to it from the page", "Which home are you in?" in texts(a) && "None of these" !in texts(a))
        // Home Assistant's own page gave up, and the app shows it.
        val port = GeckoShadows.FakePort(loads().last(), true)
        GeckoShadows.messageDelegate!!.onConnect(port)
        port.delegate!!.onPortMessage(JSONObject().put("type", "ready").put("why", "page").put("settleMs", 0), port)
        pass(2_000)
        assertFalse(covered(a))
        assertTrue("over that page too", "Which home are you in?" in texts(a))
        val button = views(a.window.decorView).filterIsInstance<android.widget.TextView>().single { it.isShown && it.text == "Which home are you in?" }
        val ground = ((button.background as android.graphics.drawable.LayerDrawable).getDrawable(0) as android.graphics.drawable.GradientDrawable).color!!.defaultColor
        assertEquals("on a ground of its own, whatever that page's color is", 255, android.graphics.Color.alpha(ground))
    }

    // ---- the finder

    /**
     * What a thread of the app's still has to do takes real time, and the app's own limits go by the test's clock, which each
     * try moves on by a second. So the tries slow down: a slow machine has seconds before the app gives up after 20 of its own.
     */
    private fun <T> await(what: String, get: () -> T?): T {
        val end = System.nanoTime() + 10_000_000_000L
        var tries = 0
        while (true) { get()?.let { return it }; assertTrue(what, System.nanoTime() < end); Thread.sleep(if (++tries < 5) 10 else 200); idle() }
    }

    /**
     * [await], with the test's clock standing still meanwhile. For what the app only does for someone who just came: that's five
     * seconds of that clock, and they mustn't be over because a thread of the app's needs longer on a slow machine (#4486).
     */
    private fun <T> awaitStill(what: String, get: () -> T?): T {
        val end = System.nanoTime() + 10_000_000_000L
        while (true) { get()?.let { return it }; assertTrue(what, System.nanoTime() < end); Thread.sleep(10); shadowOf(Looper.getMainLooper()).idle() }
    }

    /**
     * Once its first page is there, the app asks the home about itself and looks at its other addresses, on a thread of its
     * own (`HaAuth.ensureHomeName`). If the page moves before that has its token, the app asks again from the new address, and
     * then looks at the old one, at any moment. That request is the same as the one that looks for a better address for the
     * dashboard. So a test that says who is asked, and when, waits here after [drawn]: from then on it's only for the dashboard.
     */
    private fun awaitHomeChecked() = awaitStill("the home said what it knows, and its other addresses were looked at") {
        true.takeIf { HaAuth.heardFrom(KioskPrefs(app).homeId!!) && Thread.getAllStackTraces().keys.none { it.name == "ha-home-name" } }
    }

    /** The finder, over a home that can't be reached: "Open another home". */
    private fun withFinder(): PocketActivity {
        val a = pocket()
        secondInBrowser()
        session.progressDelegate!!.onPageStart(session, "$base/lovelace/0?external_auth=1")
        session.progressDelegate!!.onPageStop(session, false)
        pass(3_000)
        tap(a, "Open another home")
        return a
    }

    @Test fun withTheFinderOpenNothingBehindItIsReached() {
        val a = withFinder()
        val finder = finder(a)!!
        val frame = finder.parent as android.view.View
        val behind = (frame.parent as android.view.ViewGroup).let { p -> (0 until p.childCount).map(p::getChildAt).filter { it !== frame } }
        assertTrue(behind.isNotEmpty())
        for (v in behind) assertEquals("$v", android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, v.importantForAccessibility)
        assertFalse("no stop without a name", finder.isClickable || finder.isFocusable)
        assertEquals("Open another home", finder.accessibilityPaneTitle)
        assertTrue("a touch goes no further", finder.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, 5f, 900f, 0)))
        back(a)
        assertEquals(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_AUTO, loading(a).importantForAccessibility)

        // The page gets ready while the finder is open: it stays quiet until that closes, and speaks then.
        val page = behind.first { it !== loading(a) }
        session.progressDelegate!!.onPageStart(session, "$base/lovelace/0?external_auth=1")
        session.progressDelegate!!.onPageStop(session, false)
        pass(2_000)
        tap(a, "Open another home")
        drawn()
        val quiet = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        assertEquals("behind the finder", quiet, page.importantForAccessibility)

        // And the loading screen comes back under it: the finder is still the one that's spoken.
        session.progressDelegate!!.onPageStop(session, false)
        pass(3_000)
        assertTrue(covered(a))
        assertEquals(listOf(quiet, quiet), listOf(page, loading(a)).map { it.importantForAccessibility })
        assertFalse("what's in front", (finder(a)!!.parent as android.view.View).importantForAccessibility == quiet)
        drawn()
        assertEquals("behind the finder", quiet, page.importantForAccessibility)
        back(a)
        assertEquals("nothing is left silent", android.view.View.IMPORTANT_FOR_ACCESSIBILITY_AUTO, page.importantForAccessibility)

        // The rows say that they're buttons.
        endedAt { moveTo(it, second = null, shared = true) }
        val row = views(a.window.decorView).filterIsInstance<android.widget.TextView>().last { it.text == "The other house" }.parent as android.view.View
        assertEquals("android.widget.Button", row.createAccessibilityNodeInfo().className)
    }

    @Test fun aScreenDestroyedWithTheFinderOpenLeavesNothingBehind() {
        val a = withFinder()
        val frame = finder(a)!!.parent as android.view.View
        val behind = (frame.parent as android.view.ViewGroup).let { p -> (0 until p.childCount).map(p::getChildAt).filter { it !== frame } }
        fun quiet() = behind.count { it.importantForAccessibility == android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
        assertEquals(behind.size, quiet())
        opened!!.pause().stop().destroy()
        opened = null
        assertEquals("ended with the screen", 0, quiet())
    }

    // ---- who may change its settings

    @Test fun anotherAppsExtrasChangeNothing() {
        pocket(intent = Intent().setClassName(app.packageName, GenericParts.POCKET).putExtra("url", "http://192.0.2.66/").putExtra("mode", "panel"))
        assertEquals("$base/lovelace/0", KioskPrefs(app).urlSetting)
        opened!!.newIntent(Intent().setClassName(app.packageName, GenericParts.POCKET).putExtra("url", "http://192.0.2.66/"))
        idle()
        assertEquals("$base/lovelace/0", KioskPrefs(app).urlSetting)
        assertTrue(PocketMode.on(app))
        assertFalse(app.packageManager.getActivityInfo(ComponentName(app, PocketActivity::class.java), 0).exported)
    }

    @Test fun anAddressNobodyKnowsYetIsNotTaken() {
        pocket()
        opened!!.newIntent(Intent(app, PocketActivity::class.java).putExtra("url", "auto"))
        idle()
        assertEquals("$base/lovelace/0", KioskPrefs(app).urlSetting)
    }

    @Test fun improvStartsNoServiceInIt() {
        pocket()
        Robolectric.buildActivity(ImprovActivity::class.java, Intent().putExtra("improv", true)).create().destroy()
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test fun adbsWordChangesTheDashboard() {
        pocket()
        opened!!.newIntent(Intent(app, PocketActivity::class.java).putExtra("url", "$base/dashboard-phone/0"))
        idle()
        assertEquals("$base/dashboard-phone/0?external_auth=1", loads().last())
    }

    // ---- the settings and the Home Assistant app, in Home Assistant's sidebar

    private fun finder(a: Activity) = views(a.window.decorView).singleOrNull { it.javaClass.simpleName == "HomeFinder" }

    /**
     * What someone sees: the finder where it's open, else the loading screen while it covers the page, else the page. A view
     * under another one still says that it's shown.
     */
    private fun front(a: Activity): android.view.View {
        val finder = views(a.window.decorView).singleOrNull { it.javaClass.simpleName in listOf("HomeFinder", "HomeAddresses") } ?: return if (covered(a)) loading(a) else a.window.decorView
        val frame = finder.parent as android.view.View
        val all = loading(a).parent as android.view.ViewGroup
        assertTrue("the finder is over the loading screen", all.indexOfChild(frame) > all.indexOfChild(loading(a)))
        return frame
    }
    private fun texts(a: Activity) = views(front(a)).filterIsInstance<android.widget.TextView>().filter { it.isShown && it.alpha > 0.5f }.map { it.text.toString() }
    private fun tap(a: Activity, text: String) {
        val v = views(front(a)).filterIsInstance<android.widget.TextView>().last { it.isShown && it.alpha > 0.5f && it.text.toString() == text }
        assertTrue(text, generateSequence<android.view.View>(v) { it.parent as? android.view.View }.first { it.hasOnClickListeners() }.performClick())
        idle()
    }

    /** The words of every screen that's open, also of one under another. */
    private fun anywhere(a: Activity) = views(a.window.decorView).filterIsInstance<android.widget.TextView>().filter { it.isShown }.map { it.text.toString() }

    /**
     * The dashboard says that it's drawn, and the loading screen opens into it. [mayMove]: the app may be on its way to the
     * home's other address before this is over, and that page hasn't said anything yet.
     */
    private fun drawn(mayMove: Boolean = false) {
        // The app starts to hear a page a moment after it asks for it, and until then nothing is listening (#4486).
        await("the app hears the page: ${GeckoShadows.events}") { GeckoShadows.messageDelegate ?: null.also { pass(16) } }
        val port = GeckoShadows.FakePort("${KioskPrefs(app).haBase}/", true)
        val asked = loads().size
        GeckoShadows.messageDelegate!!.onConnect(port)
        port.delegate!!.onPortMessage(JSONObject().put("type", "ready").put("why", "drawn").put("settleMs", 0), port)
        pass(1_500)
        if (!mayMove || loads().size == asked) assertFalse("the page is on screen: ${GeckoShadows.events}", covered(opened!!.get()))
    }

    /** Home Assistant's own row for the app's settings, tapped on [url]'s page: there's none to tap before it's drawn. */
    private fun settings(url: String = "$base/lovelace/0", topLevel: Boolean = true): GeckoShadows.FakePort {
        if (covered(opened!!.get())) drawn()
        val port = GeckoShadows.FakePort(url, topLevel)
        GeckoShadows.messageDelegate!!.onConnect(port)
        port.delegate!!.onPortMessage(JSONObject().put("type", "settings"), port)
        idle()
        return port
    }

    @Test fun itsSettingsOpenFromHomeAssistantsPageAndBackClosesThemFirst() {
        val a = pocket()
        val port = settings()
        assertTrue(port.posted.single { it.optString("type") == "config" }.getJSONObject("config").getBoolean("settingsScreen"))
        assertTrue(texts(a).toString(), "Opens with" in texts(a))
        assertFalse("no app to open", "Home Assistant app" in texts(a))
        @Suppress("DEPRECATION") a.onBackPressed()
        idle()
        assertFalse("Opens with" in texts(a))
        assertFalse("still in the app", shadowOf(a).isTaskMovedToBack)
    }

    @Test fun noOtherPageOpensTheSettings() {
        val a = pocket()
        settings(url = "http://192.0.2.66/")
        settings(topLevel = false)
        assertFalse("Opens with" in texts(a))
    }

    @Test fun pickingADashboardOpensItAndKeepsIt() {
        val a = pocket()
        dev.glassworks.dashboard.Dashboards.report(listOf(dev.glassworks.dashboard.Dashboard("garden", "Garden")))
        settings()
        tap(a, "Opens with")
        tap(a, "Garden")
        assertEquals("$base/garden", KioskPrefs(app).urlSetting)
        assertEquals("$base/garden?external_auth=1", loads().last())
        assertFalse("the settings are gone", "Opens with" in anywhere(a))
        dev.glassworks.dashboard.Dashboards.clear()
    }

    @Test fun signingOutAndTheWallPanelAskFirst() {
        val a = pocket()
        settings()
        tap(a, "Use as a wall panel")
        assertTrue("still Pocket", KioskPrefs(app).pocket)
        tap(a, "Not now")
        assertTrue(KioskPrefs(app).pocket)
        assertFalse("Switch" in texts(a))
        tap(a, "Sign out")
        assertNotNull("still signed in", KioskPrefs(app).auth)
        tap(a, "Use as a wall panel")
        assertTrue("Switch" in texts(a)) // tapping it ends the process
    }

    @Test fun aWallPanelSetUpAwayFromHomeIsToldWhereToDoIt() {
        val a = atHome(sure = true)
        drawn()
        on("cafe")
        leaveAndComeBack {}
        drawn()
        settings("$remote/lovelace/0")
        tap(a, "Use as a wall panel")
        tap(a, "Switch")
        assertTrue("still Pocket", KioskPrefs(app).pocket)
        assertEquals("Connect to your home network, then try again. Your sign-in can only move to the wall panel from there.", toast())
    }

    private fun toast() = org.robolectric.shadows.ShadowToast.getTextOfLatestToast()

    // ---- what the page starts that isn't Home Assistant's

    private val elsewhere = "https://missing.example.com/help"
    private fun starts(url: String) = session.progressDelegate!!.onPageStart(session, url)
    private fun fails() = session.progressDelegate!!.onPageStop(session, false)

    @Test fun aLinkThatLeadsNowhereGoesBackToItsPageAndSaysNothingOfTheHome() = withBothAddresses { ha ->
        val a = atHome()
        drawn()
        session.navigationDelegate!!.onLocationChange(session, "$local/lovelace/kitchen", mutableListOf(), true)
        val before = loads().size
        val page = session
        starts(elsewhere)
        fails()
        pass(1_000)
        assertEquals("Check the link or your connection, then try again. That page didn't open.", toast())
        // Gecko may have left an empty page there (PageAsksTest).
        assertEquals("the same page, at the same address", listOf("$local/lovelace/kitchen?external_auth=1"), loads().drop(before))
        assertTrue(page === session)
        assertFalse("nothing is wrong with the home", anywhere(a).any { it.startsWith("Can't reach") || it.startsWith("Trying again") })
        drawn()
        pass(12_000)
        assertEquals("and that's all", before + 1, loads().size)
        assertFalse(covered(a))
        // The home itself is another matter, as ever.
        starts("$local/lovelace/1")
        fails()
        idle()
        assertTrue("its other address is tried: ${loads()}", loads().last().startsWith(remote))
    }

    @Test fun aHomeThatIsGoneAfterAFailedLinkIsFoundOutAsEver() {
        val a = pocket()
        drawn()
        starts(elsewhere)
        fails()
        pass(1_000)
        starts(loads().last())
        fails()
        pass(3_000)
        assertTrue(texts(a).toString(), "Can't reach 192.0.2.10" in texts(a))
    }

    @Test fun aLinkThatFailsWhileNobodyLooksOpensNothingUntilSomeoneDoes() {
        val a = pocket()
        drawn()
        session.navigationDelegate!!.onLocationChange(session, "$base/lovelace/kitchen", mutableListOf(), true)
        org.robolectric.shadows.ShadowToast.reset()
        val before = loads().size
        starts(elsewhere)
        opened!!.pause().stop()
        fails()
        pass(1_000)
        assertEquals("nothing loads behind another app", before, loads().size)
        assertNull("nor is anything said over it", toast())
        opened!!.restart().resume()
        idle()
        assertEquals(listOf("$base/lovelace/kitchen?external_auth=1"), loads().drop(before))
        drawn()
        assertFalse(covered(a))
    }

    /** The page's sign-in is for the address it's at: another address gets a page of its own, as everywhere. */
    @Test fun aLinkThatFailsAsTheHomeMovesOpensAPageAtItsNewAddress() = withBothAddresses {
        atHome()
        drawn()
        session.navigationDelegate!!.onLocationChange(session, "$local/lovelace/kitchen", mutableListOf(), true)
        val page = session
        starts(elsewhere)
        on(null)
        fails()
        pass(1_000)
        assertEquals("$remote/lovelace/kitchen?external_auth=1", loads().last())
        assertTrue("a page of its own", page !== session)
    }

    @Test fun thePageAfterAFailedLinkTakesItsPlace() {
        val a = pocket()
        drawn()
        val field = PocketActivity::class.java.getDeclaredField("page").apply { isAccessible = true }
        val real = field.get(a) as dev.glassworks.engine.Page
        val asked = mutableListOf<String>()
        field.set(a, object : dev.glassworks.engine.Page by real {
            override fun load(url: String) { asked += "load"; real.load(url) }
            override fun loadInstead(url: String) { asked += "instead"; real.loadInstead(url) }
        })
        starts(elsewhere)
        fails()
        pass(1_000)
        assertEquals(listOf("instead"), asked)
        starts(loads().last())
        fails()
        pass(12_000)
        assertEquals("only once", listOf("instead", "load"), asked.take(2))
    }

    @Test fun aSecondTapOnALinkIsNoFailure() {
        val a = pocket()
        drawn()
        org.robolectric.shadows.ShadowToast.reset()
        val before = loads().size
        starts(elsewhere)
        fails()
        starts(elsewhere)
        session.progressDelegate!!.onPageStop(session, true)
        pass(1_000)
        assertNull(toast())
        assertEquals(before, loads().size)
        assertFalse(covered(a))
    }

    /** Before a page is there, whatever fails is the home's way in: a proxy in front of it may send it elsewhere first. */
    @Test fun aWayInThatFailsElsewhereIsStillTriedAgain() {
        val a = pocket()
        starts(elsewhere)
        fails()
        pass(3_000) // its words come once the picture stands
        assertTrue(covered(a))
        assertTrue(texts(a).toString(), texts(a).any { it.startsWith("Can't reach") })
    }

    @Test fun aFileToSaveOrPickIsSentToABrowser() {
        val a = pocket()
        drawn()
        val prompt = GeckoShadows.allocate(GeckoSession.PromptDelegate.FilePrompt::class.java)
        assertNull("canceled, as without an answer", session.promptDelegate!!.onFilePrompt(session, prompt))
        assertEquals("Open Home Assistant in a regular browser to choose a file. This app can't do that.", toast())

        // What Gecko says of a download (PageAsksTest): a load that went well, with no page of its own.
        for (url in listOf("$base/api/backup/download/made-up", elsewhere)) {
            org.robolectric.shadows.ShadowToast.reset()
            starts(url)
            session.contentDelegate!!.onExternalResponse(session, org.mozilla.geckoview.WebResponse.Builder(url).build())
            session.progressDelegate!!.onPageStop(session, true)
            pass(12_000)
            assertEquals("Open Home Assistant in a regular browser to download that file. This app can't save files.", toast())
            assertEquals("once", 1, org.robolectric.shadows.ShadowToast.shownToastCount())
            assertFalse("the dashboard stays", covered(a))
        }
        starts("$base/lovelace/1")
        fails()
        idle()
        assertTrue("the home's own failure still counts", covered(a))
    }

    /** A panel's pages have the delegate they had: none. */
    @Test fun aHostThatHearsOfNoFilesLeavesGeckosPromptsAlone() {
        val a = pocket()
        val page = app.glassworks.engine.open(a, object : PageHost {
            override fun onPageStart(url: String) = Unit
            override fun onPageStop(success: Boolean) = Unit
            override fun onFirstPaint() = Unit
            override fun onLocationChange(url: String?) = Unit
            override fun redirect(url: String): String? = null
            override fun onContentGone(killed: Boolean) = Unit
            override fun trusts(url: String) = false
            override fun onAndroidPermissions(permissions: List<String>, answer: (Boolean) -> Unit) = answer(false)
            override fun onConnect(port: PagePort) = Unit
            override fun onPortMessage(port: PagePort, message: JSONObject) = Unit
        }, 0)
        assertNull(session.promptDelegate)
        session.contentDelegate!!.onFullScreen(session, true)
        session.contentDelegate!!.onExternalResponse(session, org.mozilla.geckoview.WebResponse.Builder("$base/file").build())
        page.close()
    }

    private fun leftFullScreen() = GeckoShadows.events.count { it.endsWith(".exitFullScreen") }

    @Test fun backLeavesAFullScreenCameraBeforeAnythingElse() {
        val a = pocket()
        drawn()
        session.navigationDelegate!!.onCanGoBack(session, true)
        session.contentDelegate!!.onFullScreen(session, true)
        back(a)
        assertEquals(1, leftFullScreen())
        assertFalse("not a page back", GeckoShadows.events.any { it.endsWith("goBack") })
        session.contentDelegate!!.onFullScreen(session, false)
        back(a)
        assertEquals("only once", 1, leftFullScreen())
        assertTrue(GeckoShadows.events.any { it.endsWith("goBack") })

        session.navigationDelegate!!.onCanGoBack(session, false)
        session.contentDelegate!!.onFullScreen(session, true)
        back(a)
        assertFalse("still in the app", shadowOf(a).isTaskMovedToBack)
        back(a)
        assertTrue("a page that doesn't answer keeps nobody in", shadowOf(a).isTaskMovedToBack)
    }

    @Test fun aCameraThatWentWithItsPageDoesntTakeBack() {
        val a = pocket()
        drawn()
        val first = session
        first.contentDelegate!!.onFullScreen(first, true)
        signOut() // a session of its own
        assertTrue(first !== session)
        session.contentDelegate!!.onFullScreen(first, true) // what the old one still says
        back(a)
        assertEquals(0, leftFullScreen())
    }

    @Test fun whatCouldntBeDoneIsSaid() {
        dev.glassworks.testing.FakeAndroidKeyStore.install()
        try {
            val a = pocket()
            settings()
            tap(a, "Use as a wall panel")
            dev.glassworks.testing.FakeAndroidKeyStore.down = true
            tap(a, "Switch")
            assertTrue("still Pocket", KioskPrefs(app).pocket)
            assertEquals("That didn't work. Try again.", org.robolectric.shadows.ShadowToast.getTextOfLatestToast())
        } finally {
            dev.glassworks.testing.FakeAndroidKeyStore.down = false
        }
    }

    @Test fun theHomeAssistantAppOpensOnTheSamePageOnTopOfItsOwnStart() {
        val id = "io.homeassistant.companion.android"
        val main = ComponentName(id, "Launch")
        shadowOf(app.packageManager).run {
            addActivityIfNotPresent(main)
            addIntentFilterForActivity(main, android.content.IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
        }
        val a = pocket()
        session.navigationDelegate!!.onLocationChange(session, "$base/lovelace/kitchen?external_auth=1", emptyList(), false)
        settings()
        tap(a, "Home Assistant app")
        val both = listOf(shadowOf(a).nextStartedActivity, shadowOf(a).nextStartedActivity)
        assertEquals(both.toString(), listOf(id, id), both.map { it.`package` ?: it.component?.packageName })
        assertTrue(both.toString(), both.any { it.action == Intent.ACTION_MAIN && it.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0 })
        assertEquals("the page without the app's own flag", listOf("homeassistant://navigate/lovelace/kitchen"), both.mapNotNull { it.dataString })
    }

    @Test fun theTipLeavesWhenSomeoneReachesForTheMenuItPointsAt() {
        val a = pocket()
        KioskPrefs(app).pocketTipShown.let { assertFalse("the browser's menu isn't Vitro's: no tip", it) }
        val root = (a.findViewById<android.view.ViewGroup>(android.R.id.content)).getChildAt(0) as android.view.ViewGroup
        val tips = { views(root).filter { it.javaClass.simpleName == "PocketTip" } }
        PocketActivity::class.java.getDeclaredMethod("addTip").apply { isAccessible = true }.invoke(a)
        assertEquals(1, tips().size)
        fun touch(y: Float) = a.dispatchTouchEvent(android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_DOWN, 20f, y, 0))
        touch(400f)
        pass(1_000)
        assertEquals("the page works meanwhile", 1, tips().size)
        touch(20f)
        pass(1_000)
        assertEquals(0, tips().size)
    }

    @Test fun theSettingsStayOpenAfterThePhoneWasTurnedWhileTheyWereClosed() {
        val a = pocket()
        fun wait() = pass(1_000)
        fun turn(qualifiers: String): Int {
            RuntimeEnvironment.setQualifiers(qualifiers)
            opened!!.configurationChange(app.resources.configuration)
            wait()
            return a.window.decorView.width
        }
        val upright = turn("+port")
        settings()
        wait()
        @Suppress("DEPRECATION") a.onBackPressed()
        wait()
        assertTrue("the window turned", turn("+land") != upright)
        settings()
        wait()
        assertTrue("Opens with" in texts(a))
        turn("+port")
        assertFalse("turned while open: closed, its sidebar may be another", "Opens with" in texts(a))
    }

    @Test fun theSettingsLeaveWithThePageUnderThem() {
        val a = pocket()
        settings()
        val page = (a.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as android.view.ViewGroup).getChildAt(0)
        assertEquals("no focus behind them", android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS, (page as android.view.ViewGroup).descendantFocusability)
        assertEquals(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, page.importantForAccessibility)
        session.progressDelegate!!.onPageStart(session, "$base/lovelace/0?external_auth=1")
        session.progressDelegate!!.onPageStop(session, false)
        idle()
        assertFalse("Opens with" in texts(a))
        assertEquals("the loading screen is read out", android.view.View.IMPORTANT_FOR_ACCESSIBILITY_AUTO, loading(a).importantForAccessibility)
        assertEquals(android.view.ViewGroup.FOCUS_BEFORE_DESCENDANTS, loading(a).descendantFocusability)
    }

    @Test fun accessDeniedShowsVisibleUiWayOutDropsPageSwitchesAccountAndRecovers() {
        val clockField = haAuth("clock")
        val realClock = clockField.get(HaAuth)
        var nowMs = 100_000L
        clockField.set(HaAuth, { nowMs })
        val firstAutoWaitMs = 5 * 60_000L
        val wakeCapMs = 10 * 60_000L
        val mode = java.util.concurrent.atomic.AtomicReference("denied")
        val hits = java.util.concurrent.atomic.AtomicInteger(0)
        val server = dev.glassworks.web.HttpServer(0, { req ->
            if (req.path == "/auth/token") {
                hits.incrementAndGet()
                when (mode.get()) {
                    "denied" -> dev.glassworks.web.HttpResponse.text(403, """{"error":"access_denied","error_description":"User is not active"}""")
                    else -> dev.glassworks.web.HttpResponse.text(200, """{"access_token":"ok-pocket","expires_in":1800}""")
                }
            } else {
                dev.glassworks.web.HttpResponse.text(200, "")
            }
        }, java.net.InetAddress.getLoopbackAddress())
        server.start()
        try {
            val a = pocket()
            val localBase = "http://127.0.0.1:${server.localPort}"
            moveTo(localBase, second = null, shared = false)
            secondInBrowser() // 2 homes so showWayOut() offers "Open another home"
            val activeSession = session
            val beforeSessions = GeckoShadows.sessions.size
            val keepAuth = KioskPrefs(app).auth

            // Trigger 403 access_denied via real HaAuth token refresh (as GeckoView getExternalAuth does).
            val done = java.util.concurrent.CountDownLatch(1)
            HaAuth.accessToken(force = true) { done.countDown() }
            assertTrue(done.await(10, java.util.concurrent.TimeUnit.SECONDS))
            pass(2_500)

            assertFalse("old GeckoView page closed to drop content & socket", activeSession.isOpen)
            assertTrue("close event recorded: ${GeckoShadows.events}", GeckoShadows.events.any { it.endsWith(".close") })
            assertTrue("Pocket loading screen covers page", covered(a))
            assertTrue("stored sign-in kept", HaAuth.signedIn)
            assertEquals("User is not active", HaAuth.accessDenied)
            val shown = texts(a)
            assertTrue("Not allowed visible: $shown", "Not allowed" in shown)
            assertTrue("reason visible: $shown", "This account is turned off in Home Assistant." in shown)
            assertTrue("Try again visible: $shown", "Try again" in shown)
            assertTrue("Use another account visible: $shown", "Use another account" in shown)
            assertTrue("showWayOut visible: $shown", "Open another home" in shown)

            // onStop cancels deniedRetry; returning onStart probes within 10-min wake cap.
            val hitsBeforeStop = hits.get()
            opened!!.pause().stop()
            nowMs += firstAutoWaitMs
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(firstAutoWaitMs))
            assertEquals("no background probing while stopped", hitsBeforeStop, hits.get())
            nowMs += wakeCapMs
            opened!!.start().resume()
            await("onStart probes once after wake gap") { true.takeIf { hits.get() > hitsBeforeStop } }

            // Wait past HomeWord.LATE_TAP_MS, then tap "Use another account": opens login page WITHOUT deleting stored sign-in.
            pass(1_500)
            tap(a, "Use another account")
            assertTrue("kept sign-in NOT deleted on Use another account", HaAuth.signedIn)
            assertEquals(keepAuth, KioskPrefs(app).auth)
            assertTrue("new page opened for login", GeckoShadows.sessions.size > beforeSessions)
            assertTrue("login page loaded: ${loads().last()}", loads().last().startsWith("$localBase/auth/authorize?"))
            // Pressing Back returns to Not allowed with the kept sign-in intact.
            back(a)
            pass(1_500)
            assertTrue("Back restores Not allowed: ${texts(a)}", "Not allowed" in texts(a))
            assertEquals(keepAuth, KioskPrefs(app).auth)

            // Recovery WITHOUT calling private functions: server returns 200 OK, tap visible "Try again".
            mode.set("ok")
            tap(a, "Try again")
            await("accessDenied cleared on recovery") { true.takeIf { HaAuth.accessDenied == null } }
            // The page is asked for on the main thread, after the token thread has cleared the above.
            await("dashboard reloaded: ${loads().last()}") { idle(); true.takeIf { "external_auth=1" in loads().last() } }
        } finally {
            clockField.set(HaAuth, realClock)
            server.stop()
        }
    }

    // ---- "Not allowed" (#4789), one thing at a time

    private var clockNow = 100_000L

    /** What Home Assistant says to a refresh of the kept sign-in, how often it was asked, and what was revoked. */
    @Volatile private var answer = NOT_ACTIVE
    /** And to the code from its login page. */
    @Volatile private var codeAnswer = 200 to """{"access_token":"made-up-new","refresh_token":"new-refresh","expires_in":1800}"""
    private val refreshes = java.util.concurrent.atomic.AtomicInteger()
    private val revoked = java.util.concurrent.CopyOnWriteArrayList<String>()

    /** [block] in Pocket at home, where it shows "Not allowed", on a clock of its own ([later]). */
    private fun denied(block: (PocketActivity) -> Unit) {
        val realClock = haAuth("clock").get(HaAuth)
        haAuth("clock").set(HaAuth, { clockNow })
        haAuth("http").set(null, object : dev.glassworks.auth.HttpPoster {
            override fun postForm(url: String, body: String): Pair<Int, String> = when {
                url.endsWith("/auth/revoke") -> { revoked += body; 200 to "" }
                "grant_type=authorization_code" in body -> codeAnswer
                "refresh_token=new-refresh" in body -> 200 to """{"access_token":"made-up-new","expires_in":1800}"""
                else -> { refreshes.incrementAndGet(); answer }
            }
            override fun get(url: String, maxBytes: Int) = -1 to ""
        })
        try {
            val a = atHome(outside = null)
            HaAuth.accessToken(force = true) {}
            awaitText(a, "Not allowed")
            assertEquals(1, refreshes.get())
            later(2_500)
            block(a)
        } finally {
            haAuth("clock").set(HaAuth, realClock)
        }
    }

    /** [ms] go by, and whatever the token thread was asked meanwhile is answered. */
    private fun later(ms: Long) {
        clockNow += ms
        if (ms > 5_000) shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)) else pass(ms)
        (haAuth("exec").get(HaAuth) as java.util.concurrent.ExecutorService).submit {}.get(5, java.util.concurrent.TimeUnit.SECONDS)
        idle()
    }

    private fun notAllowed(a: Activity) = "Not allowed" in texts(a)

    /** "Use another account", as far as Home Assistant's login page, on screen. */
    private fun switching(a: Activity) {
        later(1_500) // a tap that was on its way as the button came doesn't count
        tap(a, "Use another account")
        assertTrue(loads().last(), loads().last().startsWith("$local/auth/authorize?"))
        loginShows()
        assertFalse("nothing over the login page: ${texts(a)}", covered(a))
    }

    private fun loginShows() {
        val port = GeckoShadows.FakePort(loads().last(), true)
        GeckoShadows.messageDelegate!!.onConnect(port)
        port.delegate!!.onPortMessage(JSONObject().put("type", "ready").put("why", "login").put("settleMs", 0).put("signInPage", true), port)
        pass(1_500)
    }

    private fun backTo(a: Activity, why: String) {
        later(2_000)
        assertTrue("$why: ${texts(a)}", notAllowed(a))
        assertEquals("the kept sign-in is as it was", "made-up-refresh", KioskPrefs(app).auth?.refreshToken)
    }

    @Test fun deniedAsksEveryHalfMinuteWhileHomeAssistantDoesntAnswer() = denied {
        answer = -1 to ""
        later(5 * 60_000L)
        val before = refreshes.get()
        repeat(60) { later(10_000) }
        assertTrue("asked ${refreshes.get() - before} times in 10 minutes", refreshes.get() - before in 15..21)
        answer = NOT_ACTIVE
        later(31_000)
        val denied = refreshes.get()
        for (next in listOf(30 * 60_000L, 2 * 60 * 60_000L)) later(next)
        assertEquals("none of them was one of the three tries", denied + 2, refreshes.get())
    }

    /** Each of them counts toward Home Assistant's IP ban. */
    @Test fun deniedDoubleTapOnTryAgainAsksOnce() = denied { a ->
        later(1_500) // a tap that was on its way as the button came doesn't count
        repeat(3) {
            tap(a, "Try again")
            later(0)
        }
        assertEquals(2, refreshes.get())
        later(1_000)
        tap(a, "Try again")
        later(0)
        assertEquals("a second later it's another try", 3, refreshes.get())
    }

    /** A tap on a screen whose activity is gone asks for nothing, and doesn't use up the next one's. */
    @Test fun deniedTryAgainOnAnActivityThatsGoneLeavesNothingBehind() = denied { a ->
        later(1_500)
        val again = views(front(a)).filterIsInstance<android.widget.TextView>().last { it.isShown && it.text.toString() == "Try again" }
        opened!!.pause().stop().destroy()
        opened = null
        again.performClick()
        later(0)
        assertEquals(1, refreshes.get())
        assertTrue("the next screen's button works", HaAuth.retryNow())
        HaAuth.accessToken(force = true) {}
        later(0)
    }

    @Test fun deniedFirstSignInWithAnotherAccountGoesThrough() = denied { a ->
        switching(a)
        val login = android.net.Uri.parse(loads().last())
        val pages = GeckoShadows.sessions.size
        signsIn(login)
        await("the first one counts: ${loads().last()}") { idle(); true.takeIf { KioskPrefs(app).auth?.refreshToken == "new-refresh" && "external_auth=1" in loads().last() } }
        later(2_000)
        assertEquals("the dashboard, on one new page", pages + 1, GeckoShadows.sessions.size)
        await("the replaced sign-in is revoked, and only that: $revoked") { true.takeIf { revoked.size == 1 && "made-up-refresh" in revoked[0] } }
        assertFalse(notAllowed(a))
    }

    /** Home Assistant's login page sends the page back with a code. */
    private fun signsIn(login: android.net.Uri) {
        val back = GeckoShadows.allocate(org.mozilla.geckoview.GeckoSession.NavigationDelegate.LoadRequest::class.java)
        GeckoShadows.setField(back, back.javaClass, "uri", "${login.getQueryParameter("redirect_uri")}?code=made-up&state=${login.getQueryParameter("state")}")
        GeckoShadows.setField(back, back.javaClass, "target", org.mozilla.geckoview.GeckoSession.NavigationDelegate.TARGET_WINDOW_CURRENT)
        session.navigationDelegate!!.onLoadRequest(session, back)
    }

    /** The three minutes run out as Home Assistant sends the page back with a code, and that code is no good. */
    @Test fun deniedComesBackWhenTheSignInFailsAfterTheSwitchEnded() = denied { a ->
        switching(a)
        codeAnswer = 400 to """{"error":"invalid_request","error_description":"Invalid code"}"""
        signsIn(android.net.Uri.parse(loads().last())) // the trade is posted, and hasn't begun
        PocketActivity::class.java.getDeclaredMethod("cancelAccountSwitch").apply { isAccessible = true }.invoke(a)
        later(2_000)
        await<Boolean>("Not allowed, and not Connecting for good: ${texts(a)}") { idle(); true.takeIf { notAllowed(a) } }
        backTo(a, "the code was refused")
    }

    @Test fun deniedSwitchLeftAloneEndsAfterThreeMinutes() = denied { a ->
        switching(a)
        later(2 * 60_000L)
        a.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_A))
        later(2 * 60_000L)
        assertFalse("a key two minutes ago", notAllowed(a))
        // The keyboard on the screen: no touch and no key reaches the activity, only the page's host hears of it.
        (PocketActivity::class.java.getDeclaredField("pageHost").apply { isAccessible = true }.get(a) as dev.glassworks.engine.PageHost).onTyped()
        later(2 * 60_000L)
        assertFalse("typed two minutes ago", notAllowed(a))
        later(61_000)
        backTo(a, "three minutes")
    }

    @Test fun deniedSwitchGoesOnBehindAnotherApp() = denied { a ->
        switching(a)
        opened!!.pause().stop()
        later(60_000)
        opened!!.restart().resume()
        idle()
        assertFalse("back from a password manager", notAllowed(a))
        assertTrue("/auth/authorize?" in loads().last())
        // Left there for good, it ends, and nobody is asked while nobody looks.
        opened!!.pause().stop()
        val before = refreshes.get()
        repeat(60) {
            later(60_000)
            on(if (it % 2 == 0) "cafe" else "home")
            networkSays()
        }
        assertEquals("no tries in the background, whatever the Wi-Fi does", before, refreshes.get())
        opened!!.restart().resume()
        backTo(a, "an hour later")
    }

    @Test fun deniedSwitchEndsAsTheScreenGoesOff() = denied { a ->
        switching(a)
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        backTo(a, "screen off")
    }

    @Test fun deniedSwitchEndsWhenTheAccountIsAllowedAgain() = denied { a ->
        switching(a)
        answer = ALLOWED
        assertTrue(HaAuth.retryNow())
        HaAuth.accessToken(force = true) {}
        await<Boolean>("the dashboard: ${loads().last()}") { idle(); true.takeIf { HaAuth.accessDenied == null && "external_auth=1" in loads().last() } }
    }

    @Test fun deniedNewAddressShowsItsLoginPageAndEndsAsWell() = denied { a ->
        signsInAt(a, "https://harbour.example")
        assertFalse("nothing over the login page: ${texts(a)}", covered(a))
        later(3 * 60_000L + 1_000)
        backTo(a, "nobody signed in there")
        // Allowed again while someone is at the new address: back to the home as it is.
        signsInAt(a, "https://harbour.example")
        later(0) // let the denied probe from the expired switch finish before requesting a manual retry
        answer = ALLOWED
        assertTrue(HaAuth.retryNow())
        HaAuth.accessToken(force = true) {}
        await<Boolean>("the dashboard at the kept address: ${loads().last()}") { idle(); true.takeIf { HaAuth.accessDenied == null && loads().last().startsWith("$local/lovelace/0?external_auth=1") } }
    }

    private fun signsInAt(a: PocketActivity, url: String) {
        PocketActivity::class.java.getDeclaredMethod("signInThere", HomeRoute::class.java, HomeRoute::class.java)
            .apply { isAccessible = true }.invoke(a, null, HomeRoute(Where.AWAY, HomeAddress(url, "manual")))
        idle()
        assertTrue(loads().last(), loads().last().startsWith("$url/auth/authorize?"))
        loginShows()
    }

    @Test fun deniedComesBackWithThePhone() = denied { a ->
        on("cafe")
        networkSays()
        later(1_500)
        assertFalse("not at home: ${texts(a)}", notAllowed(a))
        on("home")
        networkSays()
        backTo(a, "home again")
        on("cafe")
        networkSays()
        later(1_500)
        on("home")
        networkSays()
        backTo(a, "and within ten minutes, when nobody may be asked again")
    }

    private companion object {
        val NOT_ACTIVE = 403 to """{"error":"access_denied","error_description":"User is not active"}"""
        val ALLOWED = 200 to """{"access_token":"made-up","expires_in":1800}"""
    }
}
