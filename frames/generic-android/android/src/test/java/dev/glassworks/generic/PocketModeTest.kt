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
}
