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
import dev.glassworks.frame.GenericAndroid
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pocket.FirstRun
import dev.glassworks.pocket.PocketActivity
import dev.glassworks.pocket.PocketMode
import dev.glassworks.pocket.setup.PocketSetupActivity
import dev.glassworks.settings.KioskSettingsOverlay
import dev.glassworks.settings.S1Settings
import dev.glassworks.setup.SetupPrefs
import dev.glassworks.testing.RepoFiles
import dev.glassworks.ui.Uplight
import dev.glassworks.web.HaPageStorage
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
 * "How will you use Glassworks?" (#1878) comes up for someone who opens the app by hand while nobody has set it up yet, also
 * after an update or an earlier start (#5530), and nowhere else: every wall panel there is starts as it always did. The real activities run, started as Android's launcher, Kiln and a boot start them.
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
    private val bakeOn = Uplight.bakeOn
    private val open = ArrayList<ActivityController<*>>()

    @Before fun aPhoneWithAFreshInstall() {
        Uplight.bakeOn = { it.run() }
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
        HaPageStorage.closed = false // a reset's clear() closes it until the process ends: the next test starts open
        open.reversed().forEach { runCatching { it.pause().stop().destroy() } }
        ShadowChoreographer.setPaused(false)
        KioskPrefs(app).auth = null
        Thread.setDefaultUncaughtExceptionHandler(handler)
        CameraStreamFactories.unregister(CameraStreamKind.WEB_RTC)
        Uplight.bakeOn = bakeOn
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

    /** Not on a fresh install, nor once an app from before was updated. [offered]: the settings still have the way to Pocket. */
    private fun neverAsked(offered: Boolean = false) {
        assertFalse("fresh", tapIcon())
        for (before in listOf(null, "settled")) {
            ranBefore(before)
            assertFalse("updated, $before before", tapIcon())
        }
        assertEquals("in the settings", offered, FirstRun.offers(app))
    }

    /**
     * An earlier version was started, which found Home Assistant by itself and nothing more, and then it was updated. [firstRun]:
     * what it wrote, "settled" from 1.3.0-beta.1 and nothing from 1.2.0.
     */
    private fun ranBefore(firstRun: String?, found: Boolean = true) {
        clearStorage()
        KioskPrefs(app).deviceStepsMigrated = true
        SetupPrefs(app).run { thisDeviceMigrated = true; dashboardAnswered = false; extrasAnswered = false; this.firstRun = firstRun }
        if (found) KioskPrefs(app).setHaUrl(base, HaDiscovery.SOURCE_MDNS)
        update()
    }

    /** Used as a panel on 1.2.0, with an address it found by itself and no sign-in the app knows of: each of these is enough. */
    @Test fun aPanelInUseBeforeTheUpdateIsNeverAsked() {
        val kiosk = { KioskPrefs(app) }
        val signs = mapOf<String, () -> Unit>(
            "setup finished" to { kiosk().armCornerHint() },
            "the way to its settings" to { kiosk().cornerHintDone() },
            "a screen that turns off" to { kiosk().screenMode = "presence" },
            "after a while" to { kiosk().idleOffSec = 300 },
            "a screensaver" to { kiosk().screensaver = "photos" },
            "full screen" to { kiosk().hideHeader = false },
            "a theme" to { kiosk().overlayTheme = "glassworks/light" },
            "a rotation" to { kiosk().screenRotation = dev.glassworks.screen.ScreenRotation.PORTRAIT },
            "Vitro" to { kiosk().vitroEnabled = true },
            "its Manage page" to { java.io.File(app.filesDir, "manage/sessions.json").apply { parentFile!!.mkdirs(); writeText("[]") } },
        )
        for ((what, used) in signs) {
            ranBefore(null)
            used()
            assertFalse(what, tapIcon())
            assertFalse("$what, nor later", tapIcon())
            java.io.File(app.filesDir, "manage").deleteRecursively()
        }
        // What 1.2.0 writes by itself wherever it runs.
        ranBefore(null)
        kiosk().run { wifiSeen = true; deviceMac = "02:00:00:00:00:01"; checkCornerHint(setUpBefore = false); takeSetupUpAtRestart(); armLanSetup() }
        assertTrue("an app that was only installed", tapIcon())
    }

    @Test fun kilnsGrantIsEnough() {
        shadowOf(app).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS) // opened by hand before Kiln got to starting it
        neverAsked(offered = true)
    }

    @Test fun theHomeScreenNeverIs() {
        shadowOf(roles).addHeldRole(RoleManager.ROLE_HOME)
        neverAsked(offered = true)
    }

    @Test fun aDeviceAdminNeverIs() {
        shadowOf(app.getSystemService(DevicePolicyManager::class.java)).setActiveAdmin(ComponentName(app, dev.glassworks.AdminReceiver::class.java))
        neverAsked(offered = true)
    }

    @Test fun anUpdatedAppThatNobodyOpenedIsAsked() {
        update()
        assertTrue(tapIcon())
        assertEquals("its icons are as they were", listOf(0, 0), entries())
    }

    /** #5530: the phone started as a wall panel once, and nobody did anything there. */
    @Test fun anAppThatRanAndWasNeverSetUpIsAsked() {
        for (before in listOf(null, "settled")) for (found in listOf(true, false)) {
            ranBefore(before, found)
            BootReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
            assertNull("nothing starts by itself meanwhile", shadowOf(app).nextStartedService)
            assertTrue("$before, found: $found", tapIcon())
            assertEquals("the question changes nothing", if (found) base else null, KioskPrefs(app).haBase)
            FirstRun.pickPocket(app, true)
            assertNull("Pocket's setup looks for a home, and takes none for picked", KioskPrefs(app).haBase)
        }
    }

    /**
     * The settings as a release leaves them on a phone it was opened on once, by their names on disk: 1.2.0, or 1.3.0-beta.1
     * over it. It found Home Assistant on the network by itself, and its login page is up behind setup. Of beta.1's own,
     * `extras_answered` is true then: it took the found address for a panel that was set up.
     */
    private fun leftBy(version: String) {
        clearStorage()
        val beta = version == "1.3.0-beta.1"
        app.getSharedPreferences("kiosk", 0).edit().run {
            putString("ha_url", base); putString("ha_url_source", "mdns"); if (beta) { putString("ha_url_id", "made-up-id"); putBoolean("ha_url_chosen", false) }
            putBoolean("wifi_seen", true); putBoolean("corner_hint_checked", true); putBoolean("setup_device_steps_migrated", true)
            putString("device_mac", "02:00:00:A1:B2:C3"); commit()
        }
        app.getSharedPreferences("setup", 0).edit().run {
            putBoolean("this_device_migrated", true); putBoolean("dashboard_answered", false)
            if (beta) { putBoolean("extras_answered", true); putString("first_run", "settled") }
            commit()
        }
        update()
    }
    private val releases = listOf("1.2.0", "1.3.0-beta.1")
    private fun stored() = app.getSharedPreferences("kiosk", 0).all.filterKeys { it.startsWith("ha_url") || it.startsWith("overlay_") || it == "dashboards" }

    @Test fun aPhoneThatOnlyFoundHomeAssistantIsAsked() {
        for (release in releases) {
            leftBy(release)
            val had = stored()
            assertTrue(release, tapIcon())
            assertTrue("$release: again until it's answered", tapIcon())
            assertEquals("$release: and nothing goes meanwhile", had, stored())
        }
    }

    /**
     * Someone signed in inside Home Assistant's own page, or it's a trusted network. Home Assistant was in touch once, so
     * setup never asked to add the panel: it shows its dashboard for good, and the app has a found address, no sign-in and
     * nothing of setup. What it does have is what the page told it, once it was connected.
     */
    @Test fun aPanelThatIsSignedInOnlyInItsPageIsNeverAsked() {
        val page = mapOf("overlay_ha_dark" to "dark", "overlay_ha_colors" to "#03a9f4,#ff9800,#111111", "dashboards" to """[{"url_path":"hall","title":"Hall"}]""")
        for (release in releases) for (told in listOf(page.keys) + page.keys.map(::setOf)) {
            leftBy(release)
            app.getSharedPreferences("kiosk", 0).edit().run { told.forEach { putString(it, page.getValue(it)) }; commit() }
            val had = stored()
            BootReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
            assertEquals("$release, $told: it comes back by itself", KioskService::class.java.name, shadowOf(app).nextStartedService?.component?.className)
            assertFalse("$release, $told", tapIcon())
            assertEquals("$release, $told: with its address", had, stored())
            assertTrue("it may still be Pocket", FirstRun.offers(app))
        }
    }

    /** Home Assistant has no dashboards but its own: an empty list says as little as none. */
    @Test fun anEmptyListOfDashboardsIsNoTrace() {
        leftBy("1.2.0")
        app.getSharedPreferences("kiosk", 0).edit().putString("dashboards", "[]").commit()
        assertTrue(tapIcon())
    }

    /** What the app found by itself is nobody's work: "Wall panel" goes on with it and has nothing to warn about. */
    @Test fun aFoundAddressIsNothingToGiveUp() {
        for (release in releases) {
            leftBy(release)
            assertTrue(tapIcon())
            setup() // made again, as after a restart of the phone
            val a = setup()
            tap(a, "Wall panel")
            assertTrue("$release: no second question", a.isFinishing)
            assertEquals("$release: the panel keeps it", base, KioskPrefs(app).haBase)
            assertFalse(tapIcon())
        }
    }

    /** One that someone picked in Pocket's setup is their work, also after Back and once the app was ended. */
    @Test fun aPickedHomeDoesntGoWithoutAWord() {
        assertTrue(tapIcon())
        FirstRun.pickPocket(app, true)
        assertTrue(KioskPrefs(app).setHaUrl(base, HaDiscovery.SOURCE_MDNS, chosen = true)) // as the setup keeps it
        FirstRun.pickPocket(app, false)
        assertTrue(tapIcon())
        val a = setup()
        tap(a, "Wall panel")
        idle(700)
        assertTrue(texts(a).toString(), "Start again as a wall panel?" in texts(a))
        tap(a, "Use as a wall panel")
        assertNull(KioskPrefs(app).haBase)
        assertFalse(tapIcon())
    }

    /** Kiln comes along while the question waits: a found address doesn't hold it up, and stays the panel's. */
    @Test fun aFoundAddressDoesntKeepTheQuestionOnAPreparedPanel() {
        leftBy("1.2.0")
        assertTrue(tapIcon())
        shadowOf(app).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS)
        assertFalse(tapIcon())
        assertEquals(base, KioskPrefs(app).haBase)
    }

    /** #5530, as it happened: an older version was a panel, its storage was cleared, and the new one was installed over it. */
    @Test fun clearedAndThenUpdatedIsAsked() {
        ranBefore(null)
        KioskPrefs(app).setHaUrl(base, HaDiscovery.SOURCE_MANUAL)
        KioskPrefs(app).haSeen = true
        clearStorage()
        update()
        assertTrue(tapIcon())
        assertTrue("again until it's answered", tapIcon())
    }

    /** The other way round: Android keeps the times of the install and of the update through "Clear storage". */
    @Test fun updatedAndThenClearedIsAsked() {
        for (before in listOf(null, "settled", "told")) {
            ranBefore(before)
            KioskPrefs(app).setHaUrl(base, HaDiscovery.SOURCE_MANUAL)
            KioskPrefs(app).haSeen = true
            assertFalse("$before: a panel until then", tapIcon())
            clearStorage()
            assertTrue("$before", tapIcon())
        }
    }

    /** What a person did, or Home Assistant, each on its own: it's a panel, and stays as it is. */
    @Test fun anyTraceOfASetupMakesItAPanel() {
        val auth = StoredAuth(base, "$base/glassworks/", "made-up-refresh")
        val traces = mapOf<String, (KioskPrefs) -> Unit>(
            "a typed address" to { it.setHaUrl(base, HaDiscovery.SOURCE_MANUAL) },
            "a picked one" to { it.setHaUrl(base, HaDiscovery.SOURCE_MDNS, chosen = true) },
            "one Home Assistant came from" to { it.setHaUrl(base, HaDiscovery.SOURCE_ESPHOME) },
            "a dashboard" to { it.urlSetting = "$base/lovelace/0" },
            "signed in" to { it.auth = auth },
            "added to Home Assistant" to { it.haSeen = true },
            "a key" to { it.apiEncryption = true },
            "skipped" to { it.haSetupSkipped = true },
            "a PIN" to { app.getSharedPreferences("kiosk", 0).edit().putString(dev.glassworks.settings.PinLock.PIN, "made up").commit() },
        )
        for (before in listOf(null, "settled")) for ((why, trace) in traces) {
            ranBefore(before)
            trace(KioskPrefs(app))
            val had = app.getSharedPreferences("kiosk", 0).all
            assertFalse("$before: $why", FirstRun.open(app))
            assertEquals("$why: nothing of it goes", had, app.getSharedPreferences("kiosk", 0).all)
            if (why == "signed in") assertEquals(auth, KioskPrefs(app).auth)
            assertTrue("$why: it may still be Pocket", FirstRun.offers(app))
        }
    }

    @Test fun aPanelThatIsSetUpAndUpdatedStaysOneThroughAFactoryReset() {
        ranBefore("settled")
        KioskPrefs(app).haSeen = true
        assertFalse(tapIcon())
        assertTrue(S1Settings.clearSettings(KioskPrefs(app), app))
        assertFalse(tapIcon())
    }

    @Test fun aWallPanelPickedIsNotAskedAgainAfterAnUpdate() {
        assertTrue(tapIcon())
        tap(setup(), "Wall panel")
        KioskPrefs(app).setHaUrl(base, HaDiscovery.SOURCE_MDNS)
        update()
        assertFalse(tapIcon())
    }

    @Test fun anUpdatedPanelThatAdbStartsIsAPanelForGood() {
        ranBefore("settled")
        assertFalse(main(Intent(app, MainActivity::class.java)))
        assertEquals("it keeps what it found", base, KioskPrefs(app).haBase)
        assertFalse(tapIcon())
    }

    private fun update() = shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName).run { firstInstallTime = 1_000; lastUpdateTime = 2_000 }
    /** The panel's launcher entry and Pocket's, as Android has them: 0 untouched, 1 on, 2 off. */
    private fun entries() = listOf(GenericParts.LAUNCHER, GenericParts.POCKET).map { app.packageManager.getComponentEnabledSetting(ComponentName(app.packageName, it)) }
    /** Android's "Clear storage": every setting goes, and what's on the launcher stays. */
    private fun clearStorage() = listOf("kiosk", "auth", "setup").forEach { app.getSharedPreferences(it, 0).edit().clear().commit() }

    @Test fun aPanelThatIsSetUpNeverIs() {
        KioskPrefs(app).setHaUrl(base, HaDiscovery.SOURCE_MANUAL)
        assertFalse(tapIcon())
        assertEquals("and keeps what it has", base, KioskPrefs(app).haBase)
    }

    @Test fun aScreenWithoutTouchNeverIs() {
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_TOUCHSCREEN, false)
        neverAsked()
    }

    @Test fun aTelevisionNeverIs() {
        shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, true)
        neverAsked()
    }

    @Test @Config(qualifiers = "television") fun nothingInTelevisionModeIs() = neverAsked()

    @Test fun aTabletWithAFrameNeverIs() {
        for (model in GenericAndroid.KNOWN.keys) {
            org.robolectric.shadows.ShadowBuild.setModel(model)
            clearStorage()
            neverAsked(offered = true)
        }
    }

    /** Picked by hand there it's Pocket all the same, and back at the question with nothing kept it's a panel again. */
    @Test fun aTabletWithAFrameCanStillBePocket() {
        org.robolectric.shadows.ShadowBuild.setModel("Pixel Tablet")
        assertEquals(PocketSetupActivity::class.java, use(pocketRow(panel())!!))
        assertTrue(tapIcon())
        FirstRun.pickPocket(app, false)
        assertFalse(tapIcon())
    }

    @Test fun aWallPanelWithAnAppOfItsOwnNeverIs() {
        org.robolectric.shadows.ShadowBuild.setBrand("Shelly")
        neverAsked()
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

    /** "Wall panel" was a slip: its setup leads back, for as long as nobody has signed in. */
    @Test fun aWallPanelPickedByMistakeLeadsBackToTheApp() {
        for (found in listOf(null, HaDiscovery.SOURCE_MDNS, HaDiscovery.SOURCE_ESPHOME)) {
            clearStorage()
            assertTrue(tapIcon())
            if (found == HaDiscovery.SOURCE_MDNS) KioskPrefs(app).setHaUrl(base, found)
            tap(setup(), "Wall panel")
            val a = panel()
            val use = MainActivity::class.java.declaredMethods.single { it.name == "setup" && it.parameterCount == 1 }.apply { isAccessible = true }.invoke(a, null) as dev.glassworks.setup.SetupOverlay
            assertTrue("found: $found", use.mayUseAsApp())
            use.onUseAsApp!!.invoke()
            assertFalse("not before the app goes", FirstRun.pocketPicked(app))
            if (found != null) KioskPrefs(app).setHaUrl(base, found) // it comes in while the app is on its way out
            assertEquals(PocketSetupActivity::class.java, next(a))
            assertNull("nobody picked the home it found", KioskPrefs(app).haBase)
            assertTrue("the icon goes on with Pocket", tapIcon())
            assertFalse("and it isn't Pocket before its setup is done", PocketMode.on(app))
        }
    }

    /** What [MainActivity] starts the app with again. */
    private fun next(a: MainActivity) = MainActivity::class.java.getDeclaredMethod("nextStart").apply { isAccessible = true }.invoke(a)

    /** A phone added the panel, or Kiln prepared it, while setup was open on its screen. */
    @Test fun setupThatIsOpenHearsThatItIsAPanelByNow() {
        val meanwhile = mapOf<String, () -> Unit>(
            "added from a phone" to { KioskPrefs(app).haSeen = true },
            "a PIN from Manage" to { app.getSharedPreferences("kiosk", 0).edit().putString(dev.glassworks.settings.PinLock.PIN, "made up").commit() },
            "signed in, and out again" to { SetupPrefs(app).signedInOnce = true },
            "Kiln" to { shadowOf(app).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS) },
        )
        for ((why, set) in meanwhile) {
            clearStorage()
            assertTrue(tapIcon())
            tap(setup(), "Wall panel")
            val a = panel()
            val screen = MainActivity::class.java.declaredMethods.single { it.name == "setup" && it.parameterCount == 1 }.apply { isAccessible = true }.invoke(a, null) as dev.glassworks.setup.SetupOverlay
            assertTrue(why, screen.mayUseAsApp())
            set()
            assertFalse("$why: at the next draw", screen.mayUseAsApp())
            screen.onUseAsApp!!.invoke()
            assertEquals("$why: nor for a finger that was quicker", MainActivity::class.java, next(a))
            assertFalse(FirstRun.pocketPicked(app))
        }
    }

    @Test fun aPanelThatIsOneHasNoWayBackInItsSetup() {
        val auth = StoredAuth(base, "$base/glassworks/", "made-up-refresh")
        val panels = mapOf<String, () -> Unit>(
            "signed in" to { KioskPrefs(app).setHaUrl(base, HaDiscovery.SOURCE_MANUAL); KioskPrefs(app).auth = auth },
            "added to Home Assistant" to { KioskPrefs(app).haSeen = true },
            "a dashboard before, and signed out" to { app.getSharedPreferences("kiosk", 0).edit().putString("overlay_ha_dark", "dark").commit() },
            "Kiln's" to { shadowOf(app).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS) },
        )
        for ((why, make) in panels) {
            clearStorage()
            assertTrue(tapIcon())
            tap(setup(), "Wall panel")
            assertTrue("$why: until then", FirstRun.mayStartOver(app))
            make()
            assertFalse(why, FirstRun.mayStartOver(app))
        }
        shadowOf(app).denyPermissions(Manifest.permission.WRITE_SECURE_SETTINGS)
        clearStorage()
        assertTrue(FirstRun.mayStartOver(app))
        org.robolectric.shadows.ShadowBuild.setBrand("Shelly")
        assertFalse("a wall panel's own hardware", FirstRun.mayStartOver(app))
    }

    /** Android's questions come after its setup, with the reason, also where Pocket becomes a panel without one. */
    @Test fun aNewPanelExplainsWhatItAsksAndroidFor() {
        assertTrue(tapIcon())
        assertFalse(SetupPrefs(app).explainsPermissions)
        tap(setup(), "Wall panel")
        assertTrue(SetupPrefs(app).explainsPermissions)
        clearStorage()
        KioskPrefs(app).setHaUrl(base, HaDiscovery.SOURCE_MANUAL)
        assertTrue(PocketMode.choose(app, app.glassworks, pocket = true))
        assertFalse(SetupPrefs(app).explainsPermissions)
        assertTrue(PocketMode.choose(app, app.glassworks, pocket = false))
        assertTrue(SetupPrefs(app).explainsPermissions)
        clearStorage()
        ranBefore("settled")
        KioskPrefs(app).haSeen = true
        assertFalse(tapIcon())
        assertFalse("not one that was set up and updated", SetupPrefs(app).explainsPermissions)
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
        PocketMode.syncEntries(app, app.glassworks.app.pocket) // as Pocket's start does
        assertEquals(listOf(2, 1), entries())
        update()
        clearStorage()
    }

    @Test fun aWallPanelPickedAfterThatIsOne() {
        wasPocketAndUpdated()
        tap(setup(), "Wall panel")
        assertFalse(tapIcon())
        assertEquals("the panel's own entry is back, and it's how it can be the home screen", listOf(1, 2), entries())
        clearStorage()
        assertTrue("with everything gone, nobody has set it up", tapIcon())
    }

    @Test fun aPanelThatWasPocketOnceIsAPanel() {
        KioskPrefs(app).setHaUrl(base, HaDiscovery.SOURCE_MANUAL)
        assertTrue(PocketMode.choose(app, app.glassworks, pocket = true))
        assertTrue(PocketMode.choose(app, app.glassworks, pocket = false))
        KioskPrefs(app).setHaUrl("", "") // and even with no Home Assistant
        update()
        assertFalse(tapIcon())
    }

    // ---- "Use as Glassworks Pocket" in the panel's settings

    /** The row as the panel's own menu has it, from the running activity, or null. */
    private fun pocketRow(a: MainActivity): SettingsItem.Action? {
        MainActivity::class.java.getDeclaredMethod("showSettings").apply { isAccessible = true }.invoke(a)
        val model = MainActivity::class.java.getDeclaredMethod("settingsModel").apply { isAccessible = true }.invoke(a) as KioskSettingsOverlay.Model
        val rows = model.sections.flatMap { sec -> sec.items.map { sec.id to it } }.filter { (_, i) -> (i as? SettingsItem.Action)?.title == "Use as Glassworks Pocket" }
        assertTrue("on the Device page", rows.all { it.first == GenericAndroid.DEVICE } && rows.size <= 1)
        return rows.firstOrNull()?.second as SettingsItem.Action?
    }

    /** Confirmed there. What the app starts with next, as [MainActivity]'s restart picks it. */
    private fun use(row: SettingsItem.Action): Class<*> {
        var said: String? = "nothing"
        row.run { said = it }
        assertNull(said)
        return PocketMode.next(app, app.glassworks)
    }

    private fun panel(): MainActivity {
        assertFalse(main(Intent(app, MainActivity::class.java)))
        return open.last().get() as MainActivity
    }

    @Test fun aPanelBecomesPocketWithItsHomeAndItsSignIn() {
        val auth = StoredAuth(base, "$base/glassworks/", "made-up-refresh")
        KioskPrefs(app).urlSetting = "$base/lovelace/hall"
        KioskPrefs(app).auth = auth
        val row = pocketRow(panel())!!
        assertEquals("Use as Glassworks Pocket?", row.confirm!!.title)
        assertTrue("Your dashboard and your sign-in stay." in row.confirm!!.detail)
        assertEquals(PocketActivity::class.java, use(row))
        assertTrue(PocketMode.on(app))
        assertEquals("$base/lovelace/hall", KioskPrefs(app).urlSetting)
        assertEquals(auth, KioskPrefs(app).auth)
        assertEquals("the icons wait for the restart", listOf(0, 0), entries())
        assertFalse(FirstRun.open(app))
    }

    /** Pocket has no screen that asks for an address, but its setup does. */
    @Test fun withoutAHomeItGoesToPocketsSetup() {
        val row = pocketRow(panel())!!
        assertTrue("It asks for your Home Assistant first." in row.confirm!!.detail)
        assertEquals(PocketSetupActivity::class.java, use(row))
        assertFalse("not yet", PocketMode.on(app))
        assertTrue("its icon leads there too", tapIcon())
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertNull("no panel meanwhile", shadowOf(app).nextStartedService)
        val a = setup()
        assertFalse("not the question, that's answered", "How will you use Glassworks?" in texts(a))
        @Suppress("DEPRECATION") a.onBackPressed()
        idle(700)
        tap(a, "Wall panel")
        assertEquals("and back", MainActivity::class.java, PocketMode.next(app, app.glassworks))
        assertFalse(tapIcon())
    }

    private fun admin() = shadowOf(app.getSystemService(DevicePolicyManager::class.java)).setActiveAdmin(ComponentName(app, dev.glassworks.AdminReceiver::class.java))
    private val homeScreen = "As Glassworks Pocket it isn't the home screen anymore: this device's own comes back."
    private val deviceAdmin = "It stays a device admin until you turn that off in Android's settings, under “Device admin”."

    /** Someone has to go there and confirm it, so a panel that Kiln prepared has the row too, and it says what that changes. */
    @Test fun onAPreparedPanelTheRowSaysWhatElseChanges() {
        KioskPrefs(app).setHaUrl(base, HaDiscovery.SOURCE_MANUAL)
        val a = panel()
        fun said() = pocketRow(a)!!.confirm!!.detail
        assertFalse(homeScreen in said() || deviceAdmin in said())
        shadowOf(app).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS)
        assertFalse(homeScreen in said() || deviceAdmin in said())
        shadowOf(roles).addHeldRole(RoleManager.ROLE_HOME)
        assertTrue(homeScreen in said() && deviceAdmin !in said())
        admin()
        assertTrue(homeScreen in said() && deviceAdmin in said())
        assertEquals(PocketActivity::class.java, use(pocketRow(a)!!))
        PocketMode.syncEntries(app, app.glassworks.app.pocket)
        assertEquals("the panel's entry goes, and the home screen with it", listOf(2, 1), entries())
        assertTrue(PocketMode.choose(app, app.glassworks, pocket = false))
        assertFalse(tapIcon())
        assertEquals("and back", listOf(1, 2), entries())
    }

    /** What Kiln did doesn't undo what someone picked by hand since. */
    @Test fun aPreparedPanelWithoutAHomeGoesToPocketsSetupToo() {
        shadowOf(app).grantPermissions(Manifest.permission.WRITE_SECURE_SETTINGS)
        shadowOf(roles).addHeldRole(RoleManager.ROLE_HOME)
        admin()
        assertEquals(PocketSetupActivity::class.java, use(pocketRow(panel())!!))
        assertTrue(tapIcon())
        val a = setup()
        assertFalse(a.isFinishing)
        KioskPrefs(app).setHaUrl(base, HaDiscovery.SOURCE_MANUAL) // picked there
        FirstRun.pickPocket(app, false) // and back at the question
        assertTrue("what's kept there doesn't go unasked", FirstRun.open(app))
        assertEquals(base, KioskPrefs(app).haBase)
        KioskPrefs(app).setHaUrl("", "")
        assertFalse("with nothing kept it's the panel it was", tapIcon())
    }

    @Test fun aWallDeviceHasNoSuchRow() {
        KioskPrefs(app).setHaUrl(base, HaDiscovery.SOURCE_MANUAL)
        val a = panel()
        assertTrue(pocketRow(a) != null)
        org.robolectric.shadows.ShadowBuild.setBrand("Shelly")
        assertNull(pocketRow(a))
    }

    /** Pocket is for whoever holds the device: nobody switches it from a browser. */
    @Test fun theManagePageHasNoSuchRow() {
        val model = S1Settings.model(app.glassworks, KioskPrefs(app), emptyList(), deviceSettings = false, fullScreen = {}, context = app)
        assertTrue(model.sections.none { sec -> sec.items.any { (it as? SettingsItem.Action)?.title == "Use as Glassworks Pocket" } })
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
