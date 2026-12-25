/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.generic

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Looper
import android.view.WindowManager
import dev.glassworks.BootReceiver
import dev.glassworks.KioskPrefs
import dev.glassworks.KioskService
import dev.glassworks.MainActivity
import dev.glassworks.auth.HaAuth
import dev.glassworks.auth.StoredAuth
import dev.glassworks.device.PanelDevice
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.engine.vitro.VitroEngine
import dev.glassworks.engine.vitro.camera.CameraStreamFactories
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import dev.glassworks.glassworksRuntime
import dev.glassworks.pocket.PocketActivity
import dev.glassworks.pocket.PocketMode
import dev.glassworks.provisioning.ImprovActivity
import dev.glassworks.setup.LoadingOverlay
import dev.glassworks.testing.RepoFiles
import java.time.Duration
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
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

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
        GeckoShadows.ShadowStorageController::class,
    ],
)
class PocketModeTest {
    private val app get() = RuntimeEnvironment.getApplication() as GenericApp
    private val base = "http://192.0.2.10:8123"
    private var opened: ActivityController<PocketActivity>? = null

    /** Vitro's crash guard installs itself as the default handler: the next test gets the old one back. */
    private val handler = Thread.getDefaultUncaughtExceptionHandler()

    @Before fun setUp() {
        GeckoShadows.reset()
        HaAuth.init(app)
        // HaAuth keeps the first test's prefs for the process.
        HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(HaAuth, KioskPrefs(app))
        KioskPrefs(app).auth = null
    }

    @After fun tearDown() {
        opened?.pause()?.stop()?.destroy()
        KioskPrefs(app).auth = null
        Thread.setDefaultUncaughtExceptionHandler(handler)
        CameraStreamFactories.unregister(CameraStreamKind.WEB_RTC)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun entry(name: String) = app.packageManager.getComponentEnabledSetting(ComponentName(app.packageName, name))
    private fun choose(pocket: Boolean) = PocketMode.choose(app, app.glassworksRuntime, pocket)
    private fun loads() = GeckoShadows.events.filter { ".load " in it }.map { it.substringAfter(".load ") }
    private fun started() = generateSequence { shadowOf(app).nextStartedActivity }.map { it.component?.className }.toList()

    /** In Pocket on GeckoView alone (the shadows'), signed in to [base] unless [signedIn] is false. */
    private fun pocket(signedIn: Boolean = true, intent: Intent = Intent(app, PocketActivity::class.java)): PocketActivity {
        val prefs = KioskPrefs(app)
        prefs.urlSetting = "$base/lovelace/0"
        assertTrue(choose(pocket = true))
        prefs.vitroEnabled = false
        if (signedIn) prefs.auth = StoredAuth(base, "$base/glassworks/", "made-up-refresh")
        val c = Robolectric.buildActivity(PocketActivity::class.java, intent).setup()
        opened = c
        idle()
        return c.get()
    }

    private val session get() = GeckoShadows.sessions.last()
    private fun loading(a: Activity): LoadingOverlay {
        val root = (a.findViewById<android.view.ViewGroup>(android.R.id.content)).getChildAt(0) as android.view.ViewGroup
        return (0 until root.childCount).map(root::getChildAt).filterIsInstance<LoadingOverlay>().single()
    }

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

    @Test fun pickingItSwitchesTheLauncherEntriesAndBack() {
        KioskPrefs(app).urlSetting = "$base/"
        assertTrue(choose(pocket = true))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, entry(GenericParts.POCKET))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, entry(GenericParts.LAUNCHER))
        assertEquals(PocketActivity::class.java, PocketMode.activity(app, app.glassworksRuntime))
        assertTrue(choose(pocket = false))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, entry(GenericParts.POCKET))
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, entry(GenericParts.LAUNCHER))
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

    @Test fun nothingStartsWithTheDevice() {
        KioskPrefs(app).urlSetting = "$base/"
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertEquals("a panel's service", KioskService::class.java.name, shadowOf(app).nextStartedService?.component?.className)
        assertEquals("and its activity", listOf(MainActivity::class.java.name), started())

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
        assertEquals(listOf(MainActivity::class.java.name), started())
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, entry(GenericParts.LAUNCHER))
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
        assertTrue(loading(a).isShowing)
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
        assertTrue("still covered", loading(a).isShowing)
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
        assertFalse(loading(a).isShowing)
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

    @Test fun backOnTheLoginPageLeavesTheAppAndKeepsThePage() {
        val a = vitroPocket()
        fun nativeShown() = views(a.window.decorView).any { it.javaClass.simpleName == "VitroView" && it.isShown }
        assertFalse("the browser shows the login page", nativeShown())
        @Suppress("DEPRECATION") a.onBackPressed()
        idle()
        assertTrue("out of the app", shadowOf(a).isTaskMovedToBack)
        assertFalse("no dashboard that nobody is signed in to", nativeShown())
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
        assertEquals("cleared once", emptyList<String>(), KioskPrefs(app).homes!!.spacesGone)
    }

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
        tap(a, "192.0.2.10")
        tap(a, "The other house")
        assertEquals(second.id, KioskPrefs(app).homeId)
        assertEquals("$base/cabin?external_auth=1", loads().last())
        assertEquals(second.id, session.settings.contextId)
        assertFalse("the settings are gone", "Add a home" in texts(a))

        // What the last home's page still had to say.
        old.delegate!!.onPortMessage(JSONObject().put("type", "haTheme").put("dark", true), old)
        old.delegate!!.onPortMessage(JSONObject().put("type", "settings"), old)
        idle()
        assertNull(KioskPrefs(app).haDark)
        assertFalse("Add a home" in texts(a))
        assertTrue(HaAuth.openHome(first!!))
        assertNull("nor is it kept for its own", KioskPrefs(app).haDark)
    }

    @Test fun aHomeWithTheOtherRendererStartsTheAppAgain() {
        val a = pocket()
        secondHome() // Vitro's, as a home starts out
        val exit = PocketActivity::class.java.getDeclaredField("exit").apply { isAccessible = true }
        val real = exit.get(null)
        var ended = 0
        exit.set(null, { ended++; Unit })
        try {
            settings()
            tap(a, "192.0.2.10")
            val before = loads().size
            tap(a, "The other house")
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6)) // Gecko saves its add-ons first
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
            homes.change(h.id) { it.copy(dashboard = "$at/", addresses = emptyList()) }
            homes.keepSignIn(h.id, StoredAuth(at, "$at/glassworks/", "made-up-${h.id}"))
        }
    }

    @Test fun aSignInHomeAssistantEndedLeadsToItsLoginPageAlsoWithOtherHomes() {
        pocket()
        endedAt { moveTo(it, second = null, shared = false) }
        assertTrue("one home: " + loads().last(), "/auth/authorize?" in loads().last())
        val second = secondInBrowser()
        endedAt { moveTo(it, second.id, shared = false) }
        assertTrue("two homes: " + loads().last(), "/auth/authorize?" in loads().last())
        assertFalse("its own, not the other home", KioskPrefs(app).homeId == second.id)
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
        assertFalse("not answered", "Which home are you in?" in texts(a))
        opened!!.pause().stop().restart().resume()
        idle()
        assertTrue("asked again as the app comes back", "Which home are you in?" in texts(a))
        assertEquals("and tried again, on a page that hasn't given up", before + 1, loads().size)
        tap(a, "Sign in here again")
        val end = System.nanoTime() + 10_000_000_000L
        while ("/auth/authorize?" !in loads().last() && System.nanoTime() < end) { Thread.sleep(10); idle() }
        assertTrue(loads().last(), "/auth/authorize?" in loads().last())
        assertNull(KioskPrefs(app).homes!!.signIn(first))
        assertEquals(first, KioskPrefs(app).homeId)
        assertFalse("Which home are you in?" in texts(a))
        assertNotNull("the other house's stays", KioskPrefs(app).homes!!.signIn(second.id))
    }

    @Test fun theLastHomeIsAskedAboutTooWhenARemovedOneHadItsAddress() {
        val a = pocket()
        val first = KioskPrefs(app).homeId!!
        val second = secondInBrowser()
        endedAt {
            moveTo(it, second.id, shared = true)
            assertTrue(HaAuth.removeHome(second.id))
        }
        assertTrue(texts(a).toString(), "Are you at 127.0.0.1?" in texts(a) && "Sign in here again" in texts(a))
        assertNotNull(KioskPrefs(app).homes!!.signIn(first))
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
        assertTrue(texts(a).toString(), "Add a home" in texts(a) && "Continue" in texts(a))
        @Suppress("DEPRECATION") a.onBackPressed()
        assertTrue("nothing to go back to", shadowOf(a).isTaskMovedToBack)
    }

    @Test fun anAddedHomeOpensHomeAssistantsLoginPageAndBackForgetsIt() {
        val server = dev.glassworks.web.HttpServer(0, { dev.glassworks.web.HttpResponse.text(200, """{"name":"Home Assistant"}""") }, java.net.InetAddress.getLoopbackAddress())
        server.start()
        try {
            val a = pocket()
            val first = KioskPrefs(app).homeId!!
            KioskPrefs(app).homes!!.change(first) { it.copy(vitro = false) }
            settings()
            tap(a, "Add a home")
            tap(a, "Continue")
            assertTrue("nothing typed", "That isn't an address." in texts(a))
            val field = views(a.window.decorView).filterIsInstance<android.widget.EditText>().single()
            field.setText("127.0.0.1:${server.localPort}")
            tap(a, "Continue")
            val end = System.nanoTime() + 10_000_000_000L
            while (KioskPrefs(app).homeId == first && System.nanoTime() < end) { Thread.sleep(10); idle() }
            val added = KioskPrefs(app).homes!!.current!!
            assertEquals("127.0.0.1", added.title)
            assertTrue(loads().last(), loads().last().startsWith("http://127.0.0.1:${server.localPort}/auth/authorize?"))
            assertEquals(added.id, session.settings.contextId)
            @Suppress("DEPRECATION") a.onBackPressed()
            idle()
            assertFalse("still in the app", shadowOf(a).isTaskMovedToBack)
            assertEquals("nobody signed in to it", listOf(first), KioskPrefs(app).homes!!.all.map { it.id })
            assertEquals("$base/lovelace/0?external_auth=1", loads().last())
        } finally {
            server.stop()
        }
    }

    @Test fun aHomeOutOfReachLeavesTheWayToTheOthers() {
        val a = pocket()
        fun fail() {
            session.progressDelegate!!.onPageStart(session, "$base/lovelace/0?external_auth=1")
            session.progressDelegate!!.onPageStop(session, false)
            idle()
        }
        fail()
        assertFalse("one home: nowhere else to go", "Open another home" in texts(a))
        val second = secondInBrowser()
        fail()
        tap(a, "Open another home")
        tap(a, "The other house")
        assertEquals(second.id, KioskPrefs(app).homeId)
        assertEquals("$base/?external_auth=1", loads().last())
        assertFalse(texts(a).toString(), "Open another home" in texts(a))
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

    private fun texts(a: Activity) = views(a.window.decorView).filterIsInstance<android.widget.TextView>().filter { it.isShown }.map { it.text.toString() }
    private fun tap(a: Activity, text: String) {
        val v = views(a.window.decorView).filterIsInstance<android.widget.TextView>().last { it.isShown && it.text.toString() == text }
        assertTrue(text, generateSequence<android.view.View>(v) { it.parent as? android.view.View }.first { it.hasOnClickListeners() }.performClick())
        idle()
    }

    /** Home Assistant's own row for the app's settings, tapped on [url]'s page. */
    private fun settings(url: String = "$base/lovelace/0", topLevel: Boolean = true): GeckoShadows.FakePort {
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
        assertFalse("the settings are gone", "Opens with" in texts(a))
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
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertEquals("the page works meanwhile", 1, tips().size)
        touch(20f)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertEquals(0, tips().size)
    }

    @Test fun theSettingsStayOpenAfterThePhoneWasTurnedWhileTheyWereClosed() {
        val a = pocket()
        fun wait() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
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
        assertEquals("no focus behind them", android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS, loading(a).descendantFocusability)
        assertEquals(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, loading(a).importantForAccessibility)
        session.progressDelegate!!.onPageStart(session, "$base/lovelace/0?external_auth=1")
        session.progressDelegate!!.onPageStop(session, false)
        idle()
        assertFalse("Opens with" in texts(a))
        assertEquals("the loading screen is read out", android.view.View.IMPORTANT_FOR_ACCESSIBILITY_AUTO, loading(a).importantForAccessibility)
        assertEquals(android.view.ViewGroup.FOCUS_BEFORE_DESCENDANTS, loading(a).descendantFocusability)
    }
}
