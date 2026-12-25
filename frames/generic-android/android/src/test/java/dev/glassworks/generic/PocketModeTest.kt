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
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.engine.vitro.VitroEngine
import dev.glassworks.engine.vitro.camera.CameraStreamFactories
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import dev.glassworks.glassworksRuntime
import dev.glassworks.pocket.PocketActivity
import dev.glassworks.pocket.PocketMode
import dev.glassworks.provisioning.ImprovActivity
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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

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
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PocketModeTest {
    private val app get() = RuntimeEnvironment.getApplication() as GenericApp
    private val base = "http://192.0.2.10:8123"
    private var opened: ActivityController<PocketActivity>? = null

    /** Vitro's crash guard installs itself as the default handler: the next test gets the old one back. */
    private val handler = Thread.getDefaultUncaughtExceptionHandler()

    @Before fun setUp() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        GeckoShadows.reset()
        HaAuth.init(app)
        // HaAuth keeps the first test's prefs for the process.
        HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(HaAuth, KioskPrefs(app))
        KioskPrefs(app).auth = null
    }

    @After fun tearDown() {
        opened?.pause()?.stop()?.destroy()
        ShadowChoreographer.setPaused(false)
        KioskPrefs(app).auth = null
        Thread.setDefaultUncaughtExceptionHandler(handler)
        CameraStreamFactories.unregister(CameraStreamKind.WEB_RTC)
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

    @Test fun backOnTheLoginPageLeavesTheAppAndKeepsThePage() {
        val a = vitroPocket()
        fun nativeShown() = views(a.window.decorView).any { it.javaClass.simpleName == "VitroView" && it.isShown }
        pass(15_000) // Vitro's own view waits over a page that never says it's ready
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
}
