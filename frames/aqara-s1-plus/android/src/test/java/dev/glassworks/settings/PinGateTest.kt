/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.app.Notification
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkInfo
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.KioskPrefs
import dev.glassworks.KioskService
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.glassworks
import dev.glassworks.s1.KioskApp
import dev.glassworks.setup.LoadingOverlay
import dev.glassworks.setup.OfflineText
import dev.glassworks.setup.SetupFlow
import dev.glassworks.setup.SetupOverlay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowNetworkInfo

/** With a PIN set, every way into the settings menu asks for it, in the app's real activity. Made-up PINs. */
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
class PinGateTest {
    private val lock get() = RuntimeEnvironment.getApplication().let { it.glassworks.pinLock(it) }

    private fun panel(pin: String? = "2580", start: Intent? = null, f: (GeckoPinHarness) -> Unit) = GeckoPinHarness(start, prefs = { p: KioskPrefs ->
        p.urlSetting = "http://homeassistant.local:8123/lovelace/0"
        if (pin == null) lock.clear() else assertEquals(null, lock.set(pin))
    }).use(f)

    private fun views(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i)))
    }

    private val GeckoPinHarness.menuOrNull get() = rootChildren().filterIsInstance<KioskSettingsOverlay>().singleOrNull()
    private val GeckoPinHarness.menu get() = menuOrNull!!
    private val GeckoPinHarness.setup get() = rootChildren().filterIsInstance<SetupOverlay>().single()
    private fun GeckoPinHarness.words() = views(menu).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList()
    private fun GeckoPinHarness.setupWords() = views(setup).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }.toList()

    private fun goOffline() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.getSystemService(ConnectivityManager::class.java)).apply {
            clearAllNetworks()
            setActiveNetworkInfo(null)
        }
    }

    private fun clickText(root: View, text: String) {
        var v: View? = views(root).filterIsInstance<TextView>().first { it.isShown && it.text.toString() == text }
        while (v != null && !v.isClickable) v = v.parent as? View
        assertTrue("clickable view for $text", v != null)
        v!!.performClick()
    }

    private fun GeckoPinHarness.openWifiSetupThroughPin(pin: String = "2580") {
        cornerTaps()
        asks("offline corner taps")
        type(pin)
        opened("unlocked offline settings")
        openWifiRow()
    }

    private fun GeckoPinHarness.openWifiRow() {
        clickText(menu, "Network")
        advance(200)
        assertTrue("Network shows Set up Wi-Fi: ${words()}", "Set up Wi-Fi" in words())
        clickText(menu, "Open")
        advance(500)
        assertFalse("menu closed", menu.isShowing)
        assertTrue("Wi-Fi setup opened", setup.isShowing)
        assertEquals(SetupFlow.WIFI, setup.model?.step)
    }

    private fun GeckoPinHarness.asks(how: String) {
        advance(500)
        val w = words()
        assertTrue("$how asks: $w", menu.isShowing && "Enter the PIN" in w)
        assertFalse("$how shows nothing of the menu: $w", w.any { it == "Overview" || it == "Security" || it == "Done" })
    }

    private fun GeckoPinHarness.opened(how: String) {
        advance(500)
        val w = words()
        assertTrue("$how: $w", menu.isShowing && "Security" in w && "Enter the PIN" !in w)
    }

    private fun GeckoPinHarness.type(pin: String) {
        for (d in pin) views(menu).filterIsInstance<TextView>().first { it.isShown && it.text.toString() == d.toString() }.performClick()
        views(menu).first { it.isShown && it.contentDescription == "Done" }.performClick()
        val until = System.currentTimeMillis() + 10_000
        do { idle(); Thread.sleep(5) } while ("Checking…" in words() && System.currentTimeMillis() < until)
        advance(300)
    }

    private fun GeckoPinHarness.cornerTaps() = repeat(SettingsMenu.CORNER_TAPS) {
        val t = SystemClock.uptimeMillis()
        for (a in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(t, t, a, 5f, 5f, 0).let { activity.dispatchTouchEvent(it); it.recycle() }
        advance(50)
    }

    @Test fun theCornerTapsAsk() = panel { h ->
        h.cornerTaps()
        h.asks("the corner")
        h.type("1111")
        h.asks("a wrong PIN")
        assertTrue(h.words().toString(), "Wrong PIN. 4 tries left." in h.words())
        h.type("2580")
        h.opened("the right PIN")
    }

    @Test fun theNotificationAsks() = panel { h ->
        val service = Robolectric.buildService(KioskService::class.java).get()
        val n = KioskService::class.java.getDeclaredMethod("buildNotification").apply { isAccessible = true }.invoke(service) as Notification
        h.newIntent(Intent(shadowOf(n.contentIntent).savedIntent))
        h.asks("the notification")
    }

    @Test fun theIntentExtrasAsk() = panel { h ->
        for (extra in listOf(SettingsMenu.EXTRA, SettingsMenu.LEGACY_EXTRA)) {
            h.newIntent(Intent().putExtra(extra, true))
            h.asks(extra)
            // Asked for again while the keypad is up, it stays up.
            h.newIntent(Intent().putExtra(extra, true))
            h.asks("$extra again")
            h.activity.onBackPressed()
            h.advance(500)
            assertFalse("Back closes it", h.menu.isShowing)
        }
    }

    @Test fun aColdStartAsks() = panel(start = Intent().putExtra(SettingsMenu.EXTRA, true)) { h -> h.asks("a cold start") }

    @Test fun closingTheMenuLocksItAgain() = panel { h ->
        h.cornerTaps(); h.advance(500)
        h.type("2580")
        h.opened("the right PIN")
        h.activity.onBackPressed()
        h.advance(500)
        assertFalse(h.menu.isShowing)
        h.cornerTaps()
        h.asks("the next time")
    }

    @Test fun aNewActivityAsks() = panel { h ->
        h.cornerTaps(); h.advance(500)
        h.type("2580")
        h.opened("the right PIN")
        h.controller.recreate()
        h.advance(500)
        assertEquals("not built after recreate", null, h.menuOrNull)
        h.cornerTaps()
        h.asks("after it")
    }

    @Test fun leftAloneTheKeypadAndTheMenuClose() = panel { h ->
        h.cornerTaps(); h.advance(500)
        h.asks("the corner")
        h.advance(20_000)
        assertTrue(h.menu.isShowing)
        h.advance(15_000)
        assertFalse("the keypad", h.menu.isShowing)
        h.cornerTaps(); h.advance(500)
        h.type("2580")
        h.opened("the right PIN")
        h.advance(4 * 60_000L)
        assertTrue(h.menu.isShowing)
        h.advance(70_000)
        assertFalse("the menu", h.menu.isShowing)
        h.cornerTaps()
        h.asks("after it")
    }

    /** The screen turns off with the menu open, and the panel sleeps: whoever wakes it finds it locked. */
    @Test fun aMenuLeftOpenOverASleepIsClosed() = panel { h ->
        h.cornerTaps(); h.advance(500)
        h.type("2580")
        h.opened("the right PIN")
        h.controller.pause()
        org.robolectric.shadows.ShadowSystemClock.simulateDeepSleep(java.time.Duration.ofHours(3))
        h.controller.resume()
        assertFalse("at once, not at the next tick", h.menu.isShowing)
        h.cornerTaps()
        h.asks("after it")
    }

    @Test fun withoutAPinNothingChanges() = panel(pin = null) { h ->
        h.cornerTaps()
        h.opened("no PIN")
        h.advance(20 * 60_000L)
        assertTrue("and it stays open", h.menu.isShowing)
    }

    @Test fun theWaitShowsAndASecondOpeningDoesntResetIt() = panel { h ->
        h.cornerTaps(); h.advance(500)
        repeat(5) { h.type("1111") }
        assertTrue(h.words().toString(), h.words().any { it.startsWith("Too many wrong tries. Try again in 0:") })
        h.activity.onBackPressed()
        h.advance(500)
        h.cornerTaps(); h.advance(500)
        assertTrue(h.words().toString(), h.words().any { it.startsWith("Too many wrong tries.") })
        h.type("2580") // no key takes it
        h.asks("a wait")
        h.advance(10_000)
        assertTrue("it counts down: ${h.words()}", h.words().any { Regex("Too many wrong tries\\. Try again in 0:1\\d\\.").matches(it) })
        h.newIntent(Intent().putExtra("nothing", true))
        h.activity.onBackPressed()
        h.advance(20_000)
        h.cornerTaps(); h.advance(500)
        h.type("2580")
        h.opened("after the wait")
    }

    /** Closed while the PIN is checked: the answer opens nothing. */
    @Test fun anAnswerAfterTheKeypadClosedOpensNothing() = panel { h ->
        h.cornerTaps(); h.advance(500)
        val pad = views(h.menu).filterIsInstance<TextView>().toList()
        for (d in "2580") pad.first { it.isShown && it.text.toString() == d.toString() }.performClick()
        pad.first { it.isShown && it.contentDescription == "Done" }.performClick()
        h.menu.hide()
        Thread.sleep(2_000)
        h.advance(1_000)
        assertFalse(h.menu.isShowing)
        h.cornerTaps()
        h.asks("the next opening")
    }

    @Test fun theDigitsNeverShowAndAreNeverSpoken() = panel(pin = "7777") { h ->
        h.cornerTaps(); h.advance(500)
        fun all() = views(h.menu).filter { it.isShown }.flatMap { listOf((it as? TextView)?.text?.toString(), it.contentDescription?.toString()) }.filterNotNull().toList()
        val before = all()
        val seven = views(h.menu).filterIsInstance<TextView>().first { it.isShown && it.text.toString() == "7" }
        repeat(3) { seven.performClick() }
        h.idle()
        val new = all() - before.toSet()
        assertEquals("only how many", listOf("3 digits typed"), new)
    }

    /** A keyboard types it too. */
    @Test fun aKeyboardWorks() = panel { h ->
        h.cornerTaps(); h.advance(500)
        for (k in listOf(KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_5, KeyEvent.KEYCODE_9, KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_NUMPAD_8, KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_ENTER)) {
            h.menu.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, k)); h.menu.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, k))
        }
        val until = System.currentTimeMillis() + 10_000
        do { h.idle(); Thread.sleep(5) } while ("Checking…" in h.words() && System.currentTimeMillis() < until)
        h.opened("typed on a keyboard")
    }

    @Suppress("DEPRECATION")
    private fun mobileData(withWifi: Boolean = false) {
        val cm = RuntimeEnvironment.getApplication().getSystemService(ConnectivityManager::class.java)
        val mobile = ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED,
            ConnectivityManager.TYPE_MOBILE, 0, true, NetworkInfo.State.CONNECTED)
        shadowOf(cm).run {
            clearAllNetworks()
            addNetwork(ShadowNetwork.newInstance(7), mobile)
            setActiveNetworkInfo(mobile)
            setNetworkCapabilities(checkNotNull(cm.activeNetwork), ShadowNetworkCapabilities.newInstance().also {
                shadowOf(it).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                shadowOf(it).addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            })
            if (withWifi) {
                // Local Wi-Fi has no internet. Mobile data stays the default route.
                val wifi = ShadowNetwork.newInstance(9)
                addNetwork(wifi, ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED,
                    ConnectivityManager.TYPE_WIFI, 0, true, NetworkInfo.State.CONNECTED))
                setNetworkCapabilities(wifi, ShadowNetworkCapabilities.newInstance().also {
                    shadowOf(it).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                })
            }
        }
    }

    @Test fun mobileDataDoesNotUnlockOrDismissWifiSetupButLocalWifiRelocksIt() {
        mobileData()
        GeckoPinHarness(prefs = {
            it.urlSetting = "http://homeassistant.local:8123/lovelace/0"
            it.haSeen = true
            assertEquals(null, lock.set("2580"))
        }).use { h ->
            h.advance(35_000)
            assertTrue("no setup before the PIN", h.rootChildren().none { it is SetupOverlay && it.isShowing })
            h.openWifiSetupThroughPin()
            h.advance(3_000)
            assertEquals(SetupFlow.WIFI, h.setup.model?.step)
            assertTrue(h.setup.isShowing)
            mobileData(withWifi = true)
            h.advance(5_000)
            assertFalse("no Wi-Fi setup on the local network", h.setup.isShowing && h.setup.model?.step == SetupFlow.WIFI)
            goOffline()
            h.advance(35_000)
            assertFalse("locked again after losing Wi-Fi", h.setup.isShowing)
        }
    }

    private fun wifiSetupOnMobileWithoutPin(block: (GeckoPinHarness) -> Unit) {
        mobileData()
        GeckoPinHarness(prefs = {
            it.urlSetting = "http://homeassistant.local:8123/lovelace/0"
            it.haSeen = true
            lock.clear()
        }).use { h ->
            h.advance(35_000)
            assertTrue("no automatic setup over the dashboard", h.rootChildren().none { it is SetupOverlay && it.isShowing })
            h.cornerTaps()
            h.opened("settings")
            h.openWifiRow()
            h.advance(3_000)
            assertTrue(h.setup.isShowing)
            assertEquals(SetupFlow.WIFI, h.setup.model?.step)
            block(h)
        }
    }

    @Test fun withoutAPinMobileDataKeepsTheDashboardAndWifiSetupOpensOnlyOnRequest() = wifiSetupOnMobileWithoutPin { h ->
        @Suppress("DEPRECATION")
        h.activity.onBackPressed()
        h.advance(35_000)
        assertFalse("mobile data still works after closing setup", h.setup.isShowing)
    }

    @Test fun mobileDashboardWithoutPinHasACloseButton() = wifiSetupOnMobileWithoutPin { h ->
        assertTrue("Close is visible without a PIN", "Close" in h.setupWords())
        clickText(h.setup, "Close")
        h.advance(35_000)
        assertFalse("Close returns to the dashboard", h.setup.isShowing)
    }

    @Test fun mobileDashboardWithoutPinReturnsAfterIdle() = wifiSetupOnMobileWithoutPin { h ->
        h.advance(KioskSettingsOverlay.IDLE_MS + 5_000)
        assertFalse("idle timeout returns to the dashboard", h.setup.isShowing)
    }

    @Test fun losingMobileDataWithoutPinKeepsWifiRecoveryOpen() = wifiSetupOnMobileWithoutPin { h ->
        goOffline()
        h.advance(5_000)
        assertFalse("no Close while offline", "Close" in h.setupWords())
        h.advance(KioskSettingsOverlay.IDLE_MS + 5_000)
        assertTrue("offline recovery stays open", h.setup.isShowing)
        assertEquals(SetupFlow.WIFI, h.setup.model?.step)
    }

    @Test fun offlinePanelWithPinStaysNeutralAndOpensWifiSetupBehindPin() {
        goOffline()
        GeckoPinHarness(prefs = { p: KioskPrefs ->
            p.urlSetting = "http://homeassistant.local:8123/lovelace/0"
            p.haSeen = true
            assertEquals(null, lock.set("2580"))
        }).use { h ->
            h.progress.onPageStart(h.session, "http://homeassistant.local:8123/lovelace/0")
            h.progress.onPageStop(h.session, false)
            h.advance(60_000)
            assertTrue("a touch frame locks Wi-Fi before setup is built", h.rootChildren().none { it is SetupOverlay })
            assertTrue("loading screen stays neutral", h.loading.state is LoadingOverlay.State.Connecting)
            assertEquals("${OfflineText.CONNECTING_TITLE} · ${OfflineText.CONNECTING_DETAIL}", h.loading.lineText)
            assertFalse("no Set up Wi-Fi button", views(h.loading).filterIsInstance<TextView>().any { it.isShown && it.text.toString() == OfflineText.SETUP_ACTION })

            h.openWifiSetupThroughPin()
            assertTrue("Close button shown: ${h.setupWords()}", "Close" in h.setupWords())
            views(h.setup).filterIsInstance<TextView>().first { it.isShown && it.text.toString() == "Close" }.performClick()
            h.advance(500)
            assertFalse("Close hides and re-locks Wi-Fi setup", h.setup.isShowing)
            h.advance(60_000)
            assertFalse("stays hidden past grace after closing", h.setup.isShowing)
        }
    }

    @Test fun unlockedWifiSetupRelocksOnBackIdleAndScreenOff() {
        goOffline()
        GeckoPinHarness(prefs = { p: KioskPrefs ->
            p.urlSetting = "http://homeassistant.local:8123/lovelace/0"
            p.haSeen = true
            assertEquals(null, lock.set("2580"))
        }).use { h ->
            h.advance(5_000)
            h.openWifiSetupThroughPin()
            @Suppress("DEPRECATION")
            h.activity.onBackPressed()
            h.advance(500)
            assertFalse("Back closes Wi-Fi setup", h.setup.isShowing)

            h.openWifiSetupThroughPin()
            h.advance(KioskSettingsOverlay.IDLE_MS + 5_000)
            assertFalse("idle timeout closes Wi-Fi setup", h.setup.isShowing)

            h.openWifiSetupThroughPin()
            h.app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            h.idle()
            assertFalse("screen off closes Wi-Fi setup at once", h.setup.isShowing)
            assertEquals(View.GONE, h.setup.visibility)
        }
    }

    @Test fun offlinePanelWithoutPinStillOpensWifiSetupAfterGrace() {
        goOffline()
        GeckoPinHarness(prefs = { p: KioskPrefs ->
            p.urlSetting = "http://homeassistant.local:8123/lovelace/0"
            p.haSeen = true
            lock.clear()
        }).use { h ->
            h.advance(35_000)
            assertTrue("without a PIN, offline past grace opens Wi-Fi setup as before", h.setup.isShowing)
            assertEquals(SetupFlow.WIFI, h.setup.model?.step)
        }
    }
}
