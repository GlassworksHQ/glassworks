/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.app.Notification
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.KioskPrefs
import dev.glassworks.KioskService
import dev.glassworks.MainActivity
import dev.glassworks.OverlayHost
import dev.glassworks.auth.HaAuth
import dev.glassworks.auth.SignInServer
import dev.glassworks.auth.ThreadJoin
import dev.glassworks.camera.CameraDot
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.glassworks
import dev.glassworks.i18n.Catalog
import dev.glassworks.i18n.Language
import dev.glassworks.pane.LocalRelay
import dev.glassworks.pane.LocalRelays
import dev.glassworks.pane.Pane
import dev.glassworks.relays.OfflineRelayScreen
import dev.glassworks.s1.KioskApp
import dev.glassworks.setup.SetupOverlay
import dev.glassworks.setup.SetupSignals
import dev.glassworks.setup.ThreadJoinOverlay
import dev.glassworks.theme.Themes
import dev.glassworks.VoiceOverlay
import dev.glassworks.notifications.NotificationOverlay
import dev.glassworks.TimerOverlay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * #4655 step 2 PR 1: [KioskSettingsOverlay] is built on first opening, never during startup or passive queries,
 * and opens cleanly from every entry point.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    application = KioskApp::class,
    qualifiers = "w960dp-h480dp-land-hdpi",
    instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
    ],
)
class LazySettingsOverlayTest {
    private val ha = "http://homeassistant.local:8123"
    private val dash = "$ha/lovelace/0"

    private fun GeckoPinHarness.menuOrNull(): KioskSettingsOverlay? =
        rootChildren().filterIsInstance<KioskSettingsOverlay>().singleOrNull()

    private fun GeckoPinHarness.setup(): SetupOverlay =
        rootChildren().filterIsInstance<SetupOverlay>().single()

    private fun GeckoPinHarness.threadJoin(): ThreadJoinOverlay =
        rootChildren().filterIsInstance<ThreadJoinOverlay>().single()

    private fun GeckoPinHarness.cameraDot(): CameraDot =
        rootChildren().filterIsInstance<CameraDot>().single()

    private fun views(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i)))
    }

    private fun GeckoPinHarness.words(v: View): List<String> =
        views(v).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList()

    private fun GeckoPinHarness.cornerTaps() = repeat(SettingsMenu.CORNER_TAPS) {
        val t = SystemClock.uptimeMillis()
        for (a in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            MotionEvent.obtain(t, t, a, 5f, 5f, 0).let { activity.dispatchTouchEvent(it); it.recycle() }
        }
        advance(50)
    }

    private fun field(name: String, on: Any): Any? = generateSequence(on.javaClass as Class<*>?) { it.superclass }
        .firstNotNullOf { c -> c.declaredFields.firstOrNull { it.name == name } }
        .apply { isAccessible = true }.get(on)

    private fun call(name: String, on: Any): Any? = generateSequence(on.javaClass as Class<*>?) { it.superclass }
        .firstNotNullOf { c -> c.declaredMethods.firstOrNull { it.name == name && it.parameterCount == 0 } }
        .apply { isAccessible = true }.invoke(on)

    private fun goOffline() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).apply {
            clearAllNetworks()
            @Suppress("DEPRECATION")
            setActiveNetworkInfo(null)
        }
    }

    @Test
    fun neverOpenedNeverBuiltAcrossPassiveQueriesAndLifecycle() = GeckoPinHarness(prefs = {
        it.urlSetting = dash
        it.haSeen = true
    }).use { h ->
        val previousLang = Language.profile
        try {
            h.signIn(ha)
            assertNull("not built at start", h.menuOrNull())
            assertNull("no setup screen on a configured start", field("setupOverlay", h.activity))

            // Back, home intent, screen off/on, and idle ticks must not build it.
            @Suppress("DEPRECATION")
            h.activity.onBackPressed()
            h.newIntent(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
            h.app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            h.advance(2_500)

            // Language and theme changes before first opening must not build it.
            Language.setProfile("de")
            KioskPrefs(h.app).overlayTheme = "aurora/dark"
            h.idle()

            // Pending sign-in / approval signals must not build it.
            SetupSignals.onPhone(SignInServer.Phone.OPENED)
            SetupSignals.changed()
            h.advance(2_500)
            SetupSignals.onPhone(null)

            // Overlay host hideMenu, private-screen checks, and homeTarget must not build it.
            (field("overlayHost", h.activity) as OverlayHost).hideMenu()
            assertFalse("not private while unbuilt", call("ownPrivate", h.activity) as Boolean)
            assertNotNull("homeTarget still works", call("homeTarget", h.activity))

            // ThreadJoin events must not build it.
            val showThreadJoin = MainActivity::class.java.getDeclaredMethod("showThreadJoin", ThreadJoin.State::class.java)
                .apply { isAccessible = true }
            showThreadJoin.invoke(h.activity, ThreadJoin.State.NeedsAdmin(SystemClock.elapsedRealtime() + 60_000, "test"))
            showThreadJoin.invoke(h.activity, ThreadJoin.State.Joined("Home"))
            showThreadJoin.invoke(h.activity, ThreadJoin.State.Idle)
            h.idle()

            // Returning from Android settings (pause/resume) must not build it.
            h.controller.pause()
            h.controller.resume()
            h.idle()

            assertNull("no setup during the dashboard session", field("setupOverlay", h.activity))

            // Saving state and recreating (rotation / locale) must not build it.
            val saved = Bundle()
            h.controller.saveInstanceState(saved)
            h.controller.recreate()
            h.advance(2_500)

            assertNull("still never built", h.menuOrNull())
            assertNull("no setup screen after passive queries or recreation", field("setupOverlay", h.activity))
        } finally {
            SetupSignals.onPhone(null)
            Language.setProfile(previousLang)
        }
    }

    @Test
    fun opensFromCornerGestureAndReusesSingleInstance() = GeckoPinHarness(prefs = {
        it.urlSetting = dash
        it.haSeen = true
    }).use { h ->
        h.signIn(ha)
        assertNull(h.menuOrNull())

        h.cornerTaps()
        h.advance(300)
        val first = h.menuOrNull()
        assertNotNull("built on first corner gesture", first)
        assertTrue("showing", first!!.isShowing)
        assertTrue("marked private while shown", call("ownPrivate", h.activity) as Boolean)

        @Suppress("DEPRECATION")
        h.activity.onBackPressed()
        h.advance(300)
        assertFalse("closed on Back", first.isShowing)

        h.cornerTaps()
        h.advance(300)
        val second = h.menuOrNull()
        assertSame("reuses the single instance", first, second)
        assertTrue("reopened", second!!.isShowing)
    }

    @Test
    fun opensFromColdStartExtraLegacyExtraAndNotificationLink() {
        // Cold start with SettingsMenu.EXTRA.
        GeckoPinHarness(startIntent = Intent().putExtra(SettingsMenu.EXTRA, true), prefs = {
            it.urlSetting = dash
            it.haSeen = true
        }).use { h ->
            h.advance(300)
            val menu = h.menuOrNull()
            assertNotNull("built on cold-start extra", menu)
            assertTrue("showing on cold start", menu!!.isShowing)
        }

        // New intent with legacy extra.
        GeckoPinHarness(prefs = { it.urlSetting = dash; it.haSeen = true }).use { h ->
            assertNull(h.menuOrNull())
            h.newIntent(Intent().putExtra(SettingsMenu.LEGACY_EXTRA, true))
            h.advance(300)
            assertTrue("showing on legacy extra", h.menuOrNull()?.isShowing == true)
        }

        // Notification PendingIntent from KioskService.
        GeckoPinHarness(prefs = { it.urlSetting = dash; it.haSeen = true }).use { h ->
            assertNull(h.menuOrNull())
            val service = Robolectric.buildService(KioskService::class.java).get()
            val n = KioskService::class.java.getDeclaredMethod("buildNotification")
                .apply { isAccessible = true }.invoke(service) as Notification
            h.newIntent(Intent(shadowOf(n.contentIntent).savedIntent))
            h.advance(300)
            assertTrue("showing from notification", h.menuOrNull()?.isShowing == true)
        }
    }

    @Test
    fun opensFromOfflineRelaysButton() {
        goOffline()
        GeckoPinHarness(prefs = {
            it.urlSetting = dash
            it.haSeen = true
            it.haSetupSkipped = true
        }).use { h ->
            val relayPane = object : Pane, LocalRelays {
                override val id = "test-relays"
                override val localRelays = listOf(LocalRelay(1, { false }, { true }))
            }
            h.signIn(ha)
            h.app.glassworks.panes = listOf(relayPane)
            // OfflineRelays shows after HomeAssistantReach.FAILURES checks over GRACE_MS (10 s) while offline.
            repeat(7) { h.advance(2_100) }

            val screen = h.rootChildren().filterIsInstance<OfflineRelayScreen>().single()
            assertTrue("offline relays screen is covering", screen.covers)
            assertNull("settings not built while offline screen covers", h.menuOrNull())

            val label = Catalog("panel")("panel.service.panel_settings")
            val button = views(screen).single { it.isShown && it.contentDescription?.toString() == label }
            button.performClick()
            h.advance(300)

            val menu = h.menuOrNull()
            assertNotNull("built from offline screen settings button", menu)
            assertTrue("showing", menu!!.isShowing)
            assertTrue("above OfflineRelayScreen", menu.elevation > screen.elevation)
            assertTrue("above SetupOverlay when present", h.rootChildren().filterIsInstance<SetupOverlay>().all { menu.elevation > it.elevation })
            assertTrue("below ThreadJoinOverlay", menu.elevation < h.threadJoin().elevation)
            assertTrue("below CameraDot", h.threadJoin().elevation < h.cameraDot().elevation)
        }
    }

    @Test
    fun opensOverSetupBeforeAnyDashboardAndKeepsElevationOrder() = GeckoPinHarness(prefs = {}).use { h ->
        h.advance(500)
        assertTrue("setup is showing", h.setup().isShowing)
        assertNull("settings not built while setup shows", h.menuOrNull())

        h.cornerTaps()
        h.advance(300)
        val menu = h.menuOrNull()
        assertNotNull("built over setup", menu)
        assertTrue("showing over setup", menu!!.isShowing)
        assertFalse("setup yields input while settings is open", h.setup().mayTakeInput())
        assertTrue("above setup", menu.elevation > h.setup().elevation)
        assertTrue("below ThreadJoin", menu.elevation < h.threadJoin().elevation)
        assertTrue("ThreadJoin below CameraDot", h.threadJoin().elevation < h.cameraDot().elevation)
    }

    @Test
    fun pinSetAfterStartAndLockedWifiActionBuildAtKeypad() {
        goOffline()
        val app = RuntimeEnvironment.getApplication()
        val lock = app.glassworks.pinLock(app)
        try {
            lock.clear()
            GeckoPinHarness(prefs = { p ->
                p.urlSetting = dash
                p.haSeen = true
            }).use { h ->
                assertNull("not built at start", h.menuOrNull())
                h.newIntent(Intent().putExtra("show_setup", true).putExtra("setup_step", "wifi"))
                h.newIntent(Intent().putExtra("show_setup", false))
                // PIN is set after launch (e.g. from Manage) before Settings was ever opened.
                assertEquals(null, lock.set("2580"))
                // Locked Wi-Fi action on Setup routes to showSettings() -> builds at PIN keypad.
                h.setup().onTurnOnWifi?.invoke()
                h.advance(500)
                val menu = h.menuOrNull()
                assertNotNull("built on locked Wi-Fi action", menu)
                assertTrue("showing keypad", menu!!.isShowing)
                assertTrue("asks for PIN: ${h.words(menu)}", "Enter the PIN" in h.words(menu))
            }
        } finally {
            lock.clear()
        }
    }

    @Test
    fun themeAndLanguageChangedBeforeFirstOpenApplyOnFirstOpen() = GeckoPinHarness(prefs = {
        it.urlSetting = dash
        it.haSeen = true
    }).use { h ->
        val previousLang = Language.profile
        try {
            Language.setProfile("de")
            KioskPrefs(h.app).overlayTheme = "aurora/dark"
            h.idle()
            assertNull("changes alone do not build it", h.menuOrNull())

            h.newIntent(Intent().putExtra(SettingsMenu.EXTRA, true))
            h.advance(300)
            val menu = h.menuOrNull()!!
            assertEquals("picks up current theme", Themes.pick("aurora/dark").theme.id, menu.theme?.invoke()?.id)
            assertTrue("uses updated language: ${h.words(menu)}", "Fertig" in h.words(menu))
        } finally {
            Language.setProfile(previousLang)
        }
    }

    @Test
    fun returningFromAndroidSettingsAndRecreatedStateWork() {
        val app = RuntimeEnvironment.getApplication()
        val lock = app.glassworks.pinLock(app)
        try {
            GeckoPinHarness(prefs = {
                it.urlSetting = dash
                it.haSeen = true
                assertEquals(null, lock.set("2580"))
            }).use { h ->
                // Returning from Android settings before Settings was ever opened keeps it unbuilt.
                h.controller.pause()
                h.controller.resume()
                assertNull("stays unbuilt on resume", h.menuOrNull())

                // Once opened, returning from Android settings after deep sleep refreshes and locks it.
                h.newIntent(Intent().putExtra(SettingsMenu.EXTRA, true))
                h.advance(300)
                val menu = h.menuOrNull()!!
                assertTrue("open at keypad", menu.isShowing)
                h.controller.pause()
                org.robolectric.shadows.ShadowSystemClock.simulateDeepSleep(Duration.ofMinutes(10))
                h.controller.resume()
                assertFalse("refreshed and closed after sleep", menu.isShowing)

                // After rotation / recreate, Settings starts unbuilt again and opens cleanly on first use.
                h.controller.recreate()
                h.advance(300)
                assertNull("unbuilt after recreate", h.menuOrNull())
                h.newIntent(Intent().putExtra(SettingsMenu.EXTRA, true))
                h.advance(300)
                assertTrue("opens cleanly after recreate", h.menuOrNull()?.isShowing == true)
            }
        } finally {
            lock.clear()
        }
    }

    @Test
    fun restoredInstanceStateWithDifferentPidLeavesSettingsUnbuiltUntilOpened() {
        val saved = Bundle().apply {
            putInt("dev.glassworks.pid", -1) // simulated process restore after update/kill
            putBoolean("dev.glassworks.setup_up", false)
        }
        val app = RuntimeEnvironment.getApplication()
        val main = app.glassworks.components.mainActivity
        GeckoShadows.reset()
        KioskPrefs(app).apply { urlSetting = dash; haSeen = true }
        val controller = Robolectric.buildActivity(main).create(saved).start().resume().visible()
        try {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            val content = controller.get().findViewById<ViewGroup>(android.R.id.content)
            val root = content.getChildAt(0) as ViewGroup
            val kidsBefore = (0 until root.childCount).map { root.getChildAt(it) }
            assertTrue("not built on restored state", kidsBefore.filterIsInstance<KioskSettingsOverlay>().isEmpty())

            controller.newIntent(Intent(app, main).putExtra(SettingsMenu.EXTRA, true))
            shadowOf(android.os.Looper.getMainLooper()).idle()
            val kidsAfter = (0 until root.childCount).map { root.getChildAt(it) }
            val menu = kidsAfter.filterIsInstance<KioskSettingsOverlay>().single()
            assertTrue("opens on first use after restore", menu.isShowing)
        } finally {
            controller.pause().stop().destroy()
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun openedSettingsSitsAboveCoveredLayersAndBelowThreadJoinAndCameraDot() = GeckoPinHarness(prefs = {
        it.urlSetting = dash
        it.haSeen = true
    }).use { h ->
        assertNull(h.menuOrNull())
        h.newIntent(Intent().putExtra(SettingsMenu.EXTRA, true))
        h.advance(300)
        val menu = h.menuOrNull()
        assertNotNull("built on real opening", menu)
        assertTrue("showing", menu!!.isShowing)

        val kids = h.rootChildren()
        val timers = kids.filterIsInstance<TimerOverlay>().single()
        val notifications = kids.filterIsInstance<NotificationOverlay>().single()
        val voice = kids.filterIsInstance<VoiceOverlay>().single()
        assertTrue("above TimerOverlay", menu.elevation > timers.elevation)
        assertTrue("above NotificationOverlay", menu.elevation > notifications.elevation)
        assertTrue("above VoiceOverlay", menu.elevation > voice.elevation)
        assertTrue("no setup needed for Settings", kids.none { it is SetupOverlay })
        h.newIntent(Intent().putExtra("show_setup", true).putExtra("setup_step", "wifi"))
        // Showing setup calls bringToFront(). Elevation still puts it between the panes and Settings.
        assertTrue("setup above the panes", h.setup().elevation > voice.elevation)
        assertTrue("above SetupOverlay", menu.elevation > h.setup().elevation)
        h.newIntent(Intent().putExtra("show_setup", false))
        assertTrue("below ThreadJoinOverlay", menu.elevation < h.threadJoin().elevation)
        assertTrue("ThreadJoinOverlay below CameraDot", h.threadJoin().elevation < h.cameraDot().elevation)

        // When ThreadJoin arrives over open Settings, Settings hides and ThreadJoin takes the top.
        val showThreadJoin = MainActivity::class.java.getDeclaredMethod("showThreadJoin", ThreadJoin.State::class.java)
            .apply { isAccessible = true }
        showThreadJoin.invoke(h.activity, ThreadJoin.State.Joined("Home"))
        h.advance(300)
        assertFalse("Settings hides for ThreadJoin", menu.isShowing)
        assertTrue("ThreadJoin is on top", h.threadJoin().isShowing)
    }

    @Test
    fun firstOpeningWiresManageOverviewWhenAvailable() = GeckoPinHarness(prefs = {
        it.urlSetting = dash
        it.haSeen = true
    }).use { h ->
        assertNull(h.menuOrNull())
        h.newIntent(Intent().putExtra(SettingsMenu.EXTRA, true))
        h.advance(300)
        val menu = h.menuOrNull()!!
        assertTrue(menu.isShowing)
        assertEquals("overview matches HaAuth.manage availability", HaAuth.manage != null, menu.overview != null)
        assertNotNull("reload wired", menu.reload)
        assertNotNull("onRestart wired", menu.onRestart)
        assertNotNull("lock wired", menu.lock)
        assertNotNull("theme wired", menu.theme)
    }

    @Test
    fun openingAndClosingSettingsCoversAndUncoversThePage() = GeckoPinHarness(prefs = {
        it.urlSetting = dash
        it.haSeen = true
    }).use { h ->
        val pageView = h.rootChildren().first()
        val wasA11y = pageView.importantForAccessibility
        val cover = field("cover", h.activity)!!
        fun isCovered(): Boolean = field("covered", cover) as Boolean
        assertFalse("not covered before settings opens", isCovered())

        h.newIntent(Intent().putExtra(SettingsMenu.EXTRA, true))
        h.advance(300)
        val menu = h.menuOrNull()!!
        assertTrue("showing", menu.isShowing)
        assertTrue("covered while settings is open", isCovered())
        assertEquals("hidden from TalkBack while settings covers it", View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, pageView.importantForAccessibility)

        @Suppress("DEPRECATION")
        h.activity.onBackPressed()
        // Uncovers immediately when hide() begins, before the 200 ms fade-out finishes.
        assertFalse("uncovered before fade-out finishes", isCovered())
        assertEquals("TalkBack restored", wasA11y, pageView.importantForAccessibility)
    }

    @Test
    fun settledOpaqueSettingsOccludesLowerRootChildrenDuringDrawAndRestoresOnHide() = GeckoPinHarness(prefs = {
        it.urlSetting = dash
        it.haSeen = true
    }).use { h ->
        val root = field("root", h.activity) as ViewGroup
        val pageView = h.rootChildren().first()
        val drawChild = ViewGroup::class.java.getDeclaredMethod("drawChild", android.graphics.Canvas::class.java, View::class.java, Long::class.javaPrimitiveType)
            .apply { isAccessible = true }
        val bmp = android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bmp)
        var pageDraws = 0
        val probe = object : View(h.activity) {
            override fun onDraw(c: android.graphics.Canvas) { pageDraws++ }
        }
        root.addView(probe, 0, ViewGroup.LayoutParams(16, 16))
        root.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 1280, 800)

        h.newIntent(Intent().putExtra(SettingsMenu.EXTRA, true))
        h.advance(300)
        val menu = h.menuOrNull()!!
        root.measure(View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 1280, 800)
        menu.alpha = 1f
        assertTrue("menu fills root and is opaque", menu.isOpaqueCover)
        assertNull("full-screen overlay casts no offscreen elevation shadow", menu.outlineProvider)

        pageDraws = 0
        drawChild.invoke(root, canvas, probe, 0L)
        assertEquals("lower child skipped while settings is settled opaque", 0, pageDraws)

        // While fading (alpha < 1) or once hide() begins, lower children draw again for smooth fade parity.
        menu.alpha = 0.5f
        drawChild.invoke(root, canvas, probe, 0L)
        assertEquals("lower child draws during fade", 1, pageDraws)

        menu.alpha = 1f
        @Suppress("DEPRECATION")
        h.activity.onBackPressed()
        assertFalse("not opaque cover once hide begins", menu.isOpaqueCover)
        drawChild.invoke(root, canvas, probe, 0L)
        assertEquals("lower child draws immediately when hide begins", 2, pageDraws)
        assertNotNull("page view untouched", pageView)
        bmp.recycle()
    }
}
