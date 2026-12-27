/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.generic

import android.Manifest
import android.app.admin.DevicePolicyManager
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Looper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.BootReceiver
import dev.glassworks.KioskPrefs
import dev.glassworks.KioskService
import dev.glassworks.MainActivity
import dev.glassworks.auth.HaAuth
import dev.glassworks.auth.StoredAuth
import dev.glassworks.discovery.HaDiscovery
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.engine.vitro.VitroEngine
import dev.glassworks.engine.vitro.camera.CameraStreamFactories
import dev.glassworks.engine.vitro.camera.CameraStreamKind
import dev.glassworks.pocket.FirstRun
import dev.glassworks.pocket.PocketActivity
import dev.glassworks.pocket.PocketMode
import dev.glassworks.pocket.setup.PocketSetupActivity
import dev.glassworks.settings.S1Settings
import dev.glassworks.setup.SetupPrefs
import dev.glassworks.testing.RepoFiles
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
import java.time.Duration

/**
 * "How will you use Glassworks?" (#1878) comes up on a fresh install opened by hand, and nowhere else: every wall panel
 * there is starts as it always did. The real activities run, started as Android's launcher, Kiln and a boot start them.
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
class FirstRunTest {
    private val app get() = RuntimeEnvironment.getApplication() as GenericApp
    private val base = "http://192.0.2.10:8123"
    private val handler = Thread.getDefaultUncaughtExceptionHandler()
    private val open = ArrayList<ActivityController<*>>()

    @Before fun aPhoneWithAFreshInstall() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        GeckoShadows.reset()
        HaAuth.init(app)
        HaAuth::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(HaAuth, KioskPrefs(app)) // kept for the process
        KioskPrefs(app).auth = null
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_TOUCHSCREEN, true)
        shadowOf(roles).addAvailableRole(RoleManager.ROLE_HOME) // held by the phone's own launcher
    }

    private val roles get() = app.getSystemService(RoleManager::class.java)

    @After fun tearDown() {
        open.reversed().forEach { runCatching { it.pause().stop().destroy() } }
        ShadowChoreographer.setPaused(false)
        KioskPrefs(app).auth = null
        Thread.setDefaultUncaughtExceptionHandler(handler)
        CameraStreamFactories.unregister(CameraStreamKind.WEB_RTC)
    }

    /** Frame by frame: what draws for as long as it's there would never let Robolectric's own clock past it. */
    private fun idle(ms: Long = 0) = repeat((ms / 16 + 1).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
    private fun started() = generateSequence { shadowOf(app).nextStartedActivity }.map { it.component?.className }.toList()

    /** Taps the app's icon: true when the question comes up. A panel's start makes its page and its service. */
    private fun tapIcon(): Boolean = main(Intent(Intent.ACTION_MAIN).setClassName(app.packageName, GenericParts.LAUNCHER))

    private fun main(intent: Intent): Boolean {
        val sessions = GeckoShadows.sessions.size
        val c = Robolectric.buildActivity(MainActivity::class.java, intent).create()
        open += c
        val asked = PocketSetupActivity::class.java.name in started()
        if (!asked) assertFalse("it stays", c.get().isFinishing)
        val service = shadowOf(app).nextStartedService?.component?.className
        if (asked) {
            assertNull("no service", service)
            assertEquals("no page", sessions, GeckoShadows.sessions.size)
        } else {
            assertEquals("a panel's service", KioskService::class.java.name, service)
            assertEquals("a panel's page", sessions + 1, GeckoShadows.sessions.size)
        }
        return asked
    }

    /**
     * From the launch picture into the setup, in a task of its own: nothing slides, no other launch picture comes, and the
     * first one stays until the setup covers it. It draws nothing itself, and nothing of a panel starts.
     */
    @Test fun theSetupTakesOverFromTheLaunchPicture() {
        val c = Robolectric.buildActivity(MainActivity::class.java, Intent(Intent.ACTION_MAIN).setClassName(app.packageName, GenericParts.LAUNCHER)).create()
        open += c
        val setup = generateSequence { shadowOf(app).nextStartedActivity }.single { it.component?.className == PocketSetupActivity::class.java.name }
        assertEquals(Intent.FLAG_ACTIVITY_NO_ANIMATION, setup.flags)
        val info = app.packageManager.getActivityInfo(setup.component!!, 0)
        val none = app.resources.newTheme().apply { applyStyle(info.themeResource, true) }.obtainStyledAttributes(intArrayOf(android.R.attr.windowDisablePreview))
        assertTrue(none.getBoolean(0, false))
        none.recycle()
        c.start().resume()
        assertTrue("it draws nothing over the launch picture", c.get().window.decorView.viewTreeObserver.dispatchOnPreDraw())
        assertFalse("not before it's covered", c.get().isFinishing)
        c.pause()
        c.saveInstanceState(android.os.Bundle()).stop()
        assertTrue(c.get().isFinishing)
        assertNull("no service", shadowOf(app).nextStartedService)
    }

    /** People tap an app that's starting: until the setup covers it nothing of a panel may be made, or be missing. */
    @Test fun whatIsTappedMeanwhileGoesNowhere() {
        val sessions = GeckoShadows.sessions.size
        val c = Robolectric.buildActivity(MainActivity::class.java, Intent(Intent.ACTION_MAIN).setClassName(app.packageName, GenericParts.LAUNCHER)).create()
        open += c
        val a = c.start().resume().get()
        a.onWindowFocusChanged(true)
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(0, 0, action, 50f, 50f, 0)
            assertTrue("a finger is swallowed", a.dispatchTouchEvent(e))
            e.recycle()
        }
        for (key in listOf(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_BACK)) for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) a.dispatchKeyEvent(KeyEvent(action, key))
        @Suppress("DEPRECATION") a.onBackPressed()
        idle()
        assertFalse("Back doesn't close it before it's covered", a.isFinishing)
        c.pause().stop()
        assertTrue(a.isFinishing)
        assertNull("no service", shadowOf(app).nextStartedService)
        assertEquals("no page", sessions, GeckoShadows.sessions.size)
        assertEquals("nothing of a panel", listOf(false), listOf("remoteTouch", "blackout", "darkPage").map { a.made(it) }.distinct())
    }

    /** Whether this lazy part of the panel's activity has been made. */
    private fun MainActivity.made(name: String): Boolean = (MainActivity::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }.get(this) as Lazy<*>).isInitialized()

    @Test fun theWallPanelComesWithoutASlide() {
        tap(setup(), "Wall panel")
        val panel = generateSequence { shadowOf(app).nextStartedActivity }.single { it.component?.className == MainActivity::class.java.name }
        assertEquals(Intent.FLAG_ACTIVITY_NO_ANIMATION, panel.flags)
    }

    private fun setup(): PocketSetupActivity {
        dev.glassworks.welcome.WelcomeSeen.seen(app)
        val c = Robolectric.buildActivity(PocketSetupActivity::class.java, Intent(app, PocketSetupActivity::class.java)).setup()
        open += c
        idle()
        return c.get()
    }

    private fun views(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } }.orEmpty())
    private fun texts(a: PocketSetupActivity) = views(a.window.decorView).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }
    private fun tap(a: PocketSetupActivity, text: String) {
        val v = views(a.window.decorView).filterIsInstance<TextView>().last { it.isShown && it.text.toString() == text }
        assertTrue(text, generateSequence<View>(v) { it.parent as? View }.first { it.hasOnClickListeners() }.performClick())
        idle(700)
    }

    // ---- who is asked

    @Test fun aFreshInstallOpenedByHandIsAsked() {
        assertTrue(tapIcon())
        assertNull("no engine, and no start for the crash guard to count", KioskPrefs(app).vitroStart)
        assertTrue("again until it's answered", tapIcon())
    }

    @Test fun aPanelKilnSetsUpNeverIs() {
        // Kiln installs, grants, then starts the activity by its name.
        assertFalse(main(Intent(app, MainActivity::class.java).putExtra("url", "$base/")))
        assertEquals("$base/", KioskPrefs(app).urlSetting)
        assertFalse("nor from its icon later", tapIcon())
    }

    @Test fun kilnsGrantIsEnough() {
        shadowOf(app).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS) // opened by hand before Kiln got to starting it
        assertFalse(tapIcon())
    }

    @Test fun theHomeScreenNeverIs() {
        shadowOf(roles).addHeldRole(RoleManager.ROLE_HOME)
        assertFalse(tapIcon())
    }

    @Test fun aDeviceAdminNeverIs() {
        shadowOf(app.getSystemService(DevicePolicyManager::class.java)).setActiveAdmin(ComponentName(app, dev.glassworks.AdminReceiver::class.java))
        assertFalse(tapIcon())
    }

    @Test fun anUpdatedAppNeverIs() {
        update()
        assertFalse(tapIcon())
        assertEquals("its icons are as they were", listOf(0, 0), entries())
    }

    private fun update() = shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName).run { firstInstallTime = 1_000; lastUpdateTime = 2_000 }
    /** The panel's launcher entry and Pocket's, as Android has them: 0 untouched, 1 on, 2 off. */
    private fun entries() = listOf(GenericParts.LAUNCHER, GenericParts.POCKET).map { app.packageManager.getComponentEnabledSetting(ComponentName(app.packageName, it)) }
    /** Android's "Clear storage": every setting goes, and what's on the launcher stays. */
    private fun clearStorage() = listOf("kiosk", "auth", "setup").forEach { app.getSharedPreferences(it, 0).edit().clear().commit() }

    @Test fun aPanelThatRanBeforeNeverIs() {
        KioskPrefs(app).deviceStepsMigrated = true // left by every version's first start, set up or not
        assertFalse(tapIcon())
    }

    @Test fun aPanelThatIsSetUpNeverIs() {
        KioskPrefs(app).setHaUrl(base, HaDiscovery.SOURCE_MDNS)
        assertFalse(tapIcon())
        assertEquals("and keeps what it has", base, KioskPrefs(app).haBase)
    }

    @Test fun aScreenWithoutTouchNeverIs() {
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_TOUCHSCREEN, false)
        assertFalse(tapIcon())
    }

    @Test fun aTelevisionNeverIs() {
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, true)
        assertFalse(tapIcon())
    }

    @Test @Config(qualifiers = "television") fun nothingInTelevisionModeIs() = assertFalse(tapIcon())

    @Test fun aRecognizedFrameNeverIs() {
        org.robolectric.shadows.ShadowBuild.setModel("Pixel Tablet")
        assertFalse(tapIcon())
    }

    @Test fun aWallPanelWithAnAppOfItsOwnNeverIs() {
        org.robolectric.shadows.ShadowBuild.setBrand("Shelly")
        assertFalse(tapIcon())
    }

    @Test fun theLegacyBuildHasNoSuchScreen() {
        val manifest = RepoFiles.file("frames/generic-android/android/src/legacy/AndroidManifest.xml").readText()
        assertTrue(Regex("""android:name="${Regex.escape(PocketSetupActivity::class.java.name)}"\s+tools:node="remove"""").containsMatchIn(manifest))
        assertEquals("the others do", GenericParts.POCKET, app.pocket?.pocketEntry)
        assertFalse(GenericApp.offersPocket(GenericApp.LEGACY_APPLICATION_ID))
        assertFalse(GenericApp.offersPocket("${GenericApp.LEGACY_APPLICATION_ID}.debug"))
        assertTrue(GenericApp.offersPocket(GenericApp.PLAY_APPLICATION_ID))
    }

    @Test fun aPanelThatStartsOverIsStillAPanel() {
        assertFalse(main(Intent(app, MainActivity::class.java)))
        assertTrue(S1Settings.clearSettings(KioskPrefs(app), app))
        assertFalse(tapIcon())
    }

    // ---- while nobody has answered

    @Test fun nothingOfAPanelRunsUntilItsAnswered() {
        assertTrue(tapIcon())
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertNull(shadowOf(app).nextStartedService)
        assertEquals(emptyList<String?>(), started())
        val c = Robolectric.buildService(KioskService::class.java).create()
        assertTrue(shadowOf(c.get()).isStoppedBySelf)
        c.destroy()
    }

    @Test fun kilnMayStillComeAlong() {
        assertTrue(tapIcon())
        FirstRun.pickPocket(app, true)
        KioskPrefs(app).setHaUrl(base, HaDiscovery.SOURCE_MANUAL)
        assertFalse(main(Intent(app, MainActivity::class.java)))
        assertNull("a panel starts its own setup from the beginning", KioskPrefs(app).haBase)
        assertFalse(SetupPrefs(app).thisDeviceAnswered)
    }

    // ---- the answers

    @Test fun aWallPanelGoesOnAsAlways() {
        assertTrue(tapIcon())
        val a = setup()
        assertTrue(texts(a).toString(), "How will you use Glassworks?" in texts(a))
        tap(a, "Wall panel")
        assertTrue(a.isFinishing)
        assertEquals(listOf(MainActivity::class.java.name), started())
        assertFalse(tapIcon())
        assertFalse("its own steps are still to come", SetupPrefs(app).thisDeviceAnswered || KioskPrefs(app).silentUpdatesAnswered)
        assertFalse(PocketMode.on(app))
    }

    @Test fun halfwayThroughPocketsSetupItGoesOnThere() {
        assertTrue(tapIcon())
        tap(setup(), "Glassworks Pocket")
        KioskPrefs(app).setHaUrl(base, HaDiscovery.SOURCE_MANUAL)
        KioskPrefs(app).auth = StoredAuth(base, "$base/glassworks/", "made-up-refresh")
        assertTrue("still a fresh install", tapIcon())
        assertFalse("and not Pocket yet", PocketMode.on(app))
        assertTrue("on Pocket's engine from its first page", app.glassworks.engine is VitroEngine)
    }

    @Test fun backTakesPocketBack() {
        assertTrue(tapIcon())
        val a = setup()
        tap(a, "Glassworks Pocket")
        assertTrue(FirstRun.pocketPicked(app))
        @Suppress("DEPRECATION") a.onBackPressed()
        idle(700)
        assertTrue("How will you use Glassworks?" in texts(a))
        assertFalse(FirstRun.pocketPicked(app))
        @Suppress("DEPRECATION") a.onBackPressed()
        assertTrue("out of the app", shadowOf(a).isTaskMovedToBack)
        assertFalse(a.isFinishing)
    }

    @Test @Config(qualifiers = "sw360dp-w360dp-h740dp") fun aPhoneListsPocketFirst() = order("Glassworks Pocket", "Wall panel")
    @Test @Config(qualifiers = "sw800dp-w1280dp-h800dp") fun aTabletListsTheWallPanelFirst() = order("Wall panel", "Glassworks Pocket")

    private fun order(vararg names: String) {
        assertTrue(tapIcon())
        assertEquals(names.toList(), texts(setup()).filter { it in names })
    }

    /** On a phone that was Pocket, and had an update since as every phone has: its icon is still Pocket's. */
    @Test fun clearedStorageAsksAgain() {
        wasPocketAndUpdated()
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertNull("a restart first makes it no panel", shadowOf(app).nextStartedService)
        val a = Robolectric.buildActivity(PocketActivity::class.java).also { open += it }.create().get()
        assertTrue(a.isFinishing)
        assertEquals(listOf(PocketSetupActivity::class.java.name), started())
    }

    private fun wasPocketAndUpdated() {
        KioskPrefs(app).setHaUrl(base, HaDiscovery.SOURCE_MANUAL)
        assertTrue(PocketMode.choose(app, app.glassworks, pocket = true))
        update()
        clearStorage()
    }

    @Test fun aWallPanelPickedAfterThatIsOneForGood() {
        wasPocketAndUpdated()
        tap(setup(), "Wall panel")
        assertEquals("the panel's own entry is back, and it's how it can be the home screen", listOf(1, 2), entries())
        clearStorage()
        assertFalse("an updated panel, cleared", tapIcon())
    }

    @Test fun aPanelThatWasPocketOnceIsAPanel() {
        KioskPrefs(app).setHaUrl(base, HaDiscovery.SOURCE_MANUAL)
        assertTrue(PocketMode.choose(app, app.glassworks, pocket = true))
        assertTrue(PocketMode.choose(app, app.glassworks, pocket = false))
        update()
        clearStorage()
        assertFalse(tapIcon())
    }

    @Test fun aScreenLeftOpenDoesntUndoAPanel() {
        assertTrue(tapIcon())
        val c = Robolectric.buildActivity(PocketSetupActivity::class.java, Intent(app, PocketSetupActivity::class.java)).setup().also { open += it }
        c.pause().stop()
        assertFalse(main(Intent(app, MainActivity::class.java))) // adb, by its name
        FirstRun.pickPocket(app, true)
        assertFalse(FirstRun.pocketPicked(app))
        c.restart().resume()
        idle()
        assertTrue(c.get().isFinishing)
        assertEquals(listOf(MainActivity::class.java.name), started())
    }

    /** Android ends the task that began at a launcher entry once that entry is off, and picking Pocket switches the panel's off. */
    @Test fun pocketAndItsSetupHaveATaskOfTheirOwn() {
        fun task(name: String) = app.packageManager.getActivityInfo(ComponentName(app.packageName, name), 0).taskAffinity
        assertEquals("${app.packageName}.pocket", task(PocketSetupActivity::class.java.name))
        assertEquals(task(PocketSetupActivity::class.java.name), task(PocketActivity::class.java.name))
        assertFalse(task(MainActivity::class.java.name) == task(PocketActivity::class.java.name))
    }

    @Test fun anOldEntryInRecentsOpensTheApp() {
        KioskPrefs(app).setHaUrl(base, HaDiscovery.SOURCE_MANUAL)
        assertTrue(PocketMode.choose(app, app.glassworks, pocket = true))
        val a = Robolectric.buildActivity(PocketSetupActivity::class.java).also { open += it }.create().get()
        assertTrue(a.isFinishing)
        assertEquals(listOf(PocketActivity::class.java.name), started())
        assertEquals("nothing of it is forgotten", base, KioskPrefs(app).haBase)
    }
}
