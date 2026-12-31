/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.KioskPrefs
import dev.glassworks.MainActivity
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.glassworks
import dev.glassworks.improv.ImprovSession
import dev.glassworks.improv.ImprovState
import dev.glassworks.platform.Hotspot
import dev.glassworks.platform.HotspotNetwork
import dev.glassworks.provisioning.ImprovController
import dev.glassworks.s1.KioskApp
import dev.glassworks.screen.ScreenReason
import dev.glassworks.setup.HotspotStep
import dev.glassworks.setup.InstallerWifi
import dev.glassworks.setup.OfflineText
import dev.glassworks.setup.SetupEyes
import dev.glassworks.setup.SetupFlow
import dev.glassworks.setup.SetupHotspot
import dev.glassworks.setup.SetupOverlay
import dev.glassworks.setup.SetupPrefs
import dev.glassworks.setup.WifiStep
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities

/**
 * The ways around the settings PIN into offline Wi-Fi setup (#4426), in the app's real activity: a setup screen that is
 * already up, what Wi-Fi setup leaves running, and answers that come late. Made-up PIN and networks.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [29],
    application = KioskApp::class,
    qualifiers = "w960dp-h480dp-land-hdpi",
    instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
        GeckoShadows.ShadowPreferences::class,
    ],
)
class WifiSetupLockTest {
    private val app = RuntimeEnvironment.getApplication()
    private val cm = app.getSystemService(ConnectivityManager::class.java)

    private var now = 0L
    private val hotspot = SetupHotspot(
        object : Hotspot {
            override fun start(onEvent: (Hotspot.Event) -> Unit) = onEvent(Hotspot.Event.Started(HotspotNetwork("Glassworks_Example", "example-pass")))
            override fun stop() {}
        },
        connected = { cm.activeNetwork != null }, clock = { now }, schedule = { _, _ -> {} }, autoStart = { false },
    )

    @After fun tearDown() {
        installer(null)
        ImprovController.stop("test over")
        ImprovController.shutdown()
        app.glassworks.setupHotspot = null
    }

    private fun panel(pin: String? = "2580", before: (KioskPrefs) -> Unit = {}, f: (GeckoPinHarness) -> Unit) = GeckoPinHarness(prefs = { p: KioskPrefs ->
        p.urlSetting = "http://homeassistant.local:8123/lovelace/0"
        p.haSeen = true
        app.glassworks.pinLock(app).let { if (pin == null) it.clear() else assertEquals(null, it.set(pin)) }
        app.glassworks.setupHotspot = hotspot
        ImprovController.init(app)
        before(p)
    }).use(f)

    private fun offline() = shadowOf(cm).run { clearAllNetworks(); setActiveNetworkInfo(null) }

    @Suppress("DEPRECATION")
    private fun online() {
        val network = ShadowNetwork.newInstance(7)
        val info = org.robolectric.shadows.ShadowNetworkInfo.newInstance(
            android.net.NetworkInfo.DetailedState.CONNECTED, ConnectivityManager.TYPE_WIFI, 0, true, android.net.NetworkInfo.State.CONNECTED)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(cm).run {
            clearAllNetworks()
            addNetwork(network, info)
            setActiveNetworkInfo(info)
            cm.activeNetwork?.let { setNetworkCapabilities(it, caps) }
        }
        assertTrue("a network for the test", cm.activeNetwork != null)
    }

    private fun views(v: View): Sequence<View> = sequence {
        yield(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) yieldAll(views(v.getChildAt(i)))
    }

    private val GeckoPinHarness.setupShowing get() = rootChildren().filterIsInstance<SetupOverlay>().any { it.isShowing }

    /** Exercise the callbacks a screen left behind, including when the lock would prevent it opening now. */
    private fun GeckoPinHarness.prepareCallbacks() {
        if (rootChildren().any { it is SetupOverlay }) return
        newIntent(Intent().putExtra("show_setup", true).putExtra("setup_step", "wifi"))
        newIntent(Intent().putExtra("show_setup", false))
        advance(500)
    }

    private val GeckoPinHarness.setup get() = rootChildren().filterIsInstance<SetupOverlay>().single()
    private val GeckoPinHarness.menu get() = rootChildren().filterIsInstance<KioskSettingsOverlay>().single()

    private fun set(name: String, to: Any?, on: Any) = generateSequence(on.javaClass as Class<*>?) { it.superclass }
        .firstNotNullOf { c -> c.declaredFields.firstOrNull { it.name == name } }.apply { isAccessible = true }.set(on, to)

    private fun <T> get(name: String, on: Any): T = generateSequence(on.javaClass as Class<*>?) { it.superclass }
        .firstNotNullOf { c -> c.declaredFields.firstOrNull { it.name == name } }.apply { isAccessible = true }.get(on) as T

    private fun installer(w: InstallerWifi?) = set("installerWifi", w, ImprovController)

    /** Past the PIN, as Settings → Network → Set up Wi-Fi opens it ([PinGateTest] goes through the keypad). */
    private fun GeckoPinHarness.unlock() {
        MainActivity::class.java.getDeclaredMethod("openWifiSetup").apply { isAccessible = true }.invoke(activity)
        advance(500)
        assertTrue("Wi-Fi setup opened", setup.isShowing)
        assertEquals(SetupFlow.WIFI, setup.model?.step)
    }

    private fun GeckoPinHarness.startBluetooth() {
        setup.onImprovAction!!(WifiStep.Action.START)
        idle()
        assertTrue("Bluetooth setup runs", ImprovController.active)
    }

    @Test fun aSetupScreenThatIsUpDoesntTurnIntoWifiSetup() {
        online()
        panel { h ->
            set("signedOutHere", true, h.activity)
            h.advance(3_000)
            assertTrue(h.setup.isShowing)
            assertEquals(SetupFlow.SIGNIN, h.setup.model?.step)

            offline()
            h.advance(3_000)
            assertFalse("offline, Sign in goes away", h.setupShowing)
            h.advance(5 * 60_000L)
            assertFalse("and stays away", h.setupShowing)

            online()
            h.advance(3_000)
            assertTrue("back online, it is up again", h.setup.isShowing)
            assertEquals(SetupFlow.SIGNIN, h.setup.model?.step)
        }
    }

    @Test fun nothingOnTheSetupScreenStartsWifiSetupBehindThePin() {
        offline()
        panel { h ->
            h.advance(3_000)
            h.prepareCallbacks()
            h.setup.onHotspotAction!!(HotspotStep.Action.OPEN)
            h.advance(500)
            assertFalse(hotspot.isOn)
            assertTrue("it asks for the PIN", h.menu.isShowing)
            h.menu.hide()
            for (a in listOf(WifiStep.Action.START, WifiStep.Action.RETRY)) h.setup.onImprovAction!!(a)
            h.advance(500)
            assertFalse(ImprovController.active)
        }
    }

    @Test fun aPermissionGrantedAfterTheLockStartsNoHotspot() {
        offline()
        panel { h ->
            val hotspotRequest = MainActivity::class.java.getDeclaredField("REQ_HOTSPOT").apply { isAccessible = true }.getInt(null)
            val granted = intArrayOf(PackageManager.PERMISSION_GRANTED)
            h.activity.onRequestPermissionsResult(hotspotRequest, arrayOf("example"), granted)
            h.idle()
            assertFalse("locked", hotspot.isOn)
            h.unlock()
            h.activity.onRequestPermissionsResult(hotspotRequest, arrayOf("example"), granted)
            h.idle()
            assertTrue("unlocked", hotspot.isOn)
        }
    }

    @Test fun aFailedJoinDoesntBringWifiSetupBackAfterClose() {
        offline()
        panel { h ->
            h.unlock()
            installer(InstallerWifi("Garden Shed", InstallerWifi.Phase.FAILED, "wrong password"))
            h.advance(3_000)
            assertTrue("why it failed shows to who is past the PIN", h.setup.isShowing)
            h.setup.onClose!!()
            h.advance(60_000)
            assertFalse(h.setupShowing)
        }
    }

    @Test fun theScreenOffDuringAJoinLocksItOnceThatFails() {
        offline()
        panel { h ->
            h.unlock()
            h.startBluetooth()
            val session: ImprovSession = get("session", ImprovController)
            set("state", ImprovState.PROVISIONING, session)
            h.app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            h.idle()
            assertTrue("the join goes on", ImprovController.active)
            session.onWifiResult(false, null, android.os.SystemClock.elapsedRealtime())
            h.app.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
            h.advance(3_000)
            assertFalse("Bluetooth setup ended", ImprovController.active)
            assertFalse(h.setupShowing)
        }
    }

    @Test fun bluetoothSetupEndsWhenTheNetworkComesBack() {
        offline()
        panel { h ->
            h.unlock()
            h.startBluetooth()
            online()
            h.advance(3_000)
            assertFalse(ImprovController.active)
            offline()
            h.advance(60_000)
            assertFalse("and the next loss is behind the PIN", h.setupShowing)
        }
    }

    @Test fun aNewActivityTakesNothingOver() {
        offline()
        panel { h ->
            h.unlock()
            h.startBluetooth()
            h.setup.onHotspotAction!!(HotspotStep.Action.OPEN)
            hotspot.ask()
            assertTrue(hotspot.isOn)
            h.controller.recreate()
            h.advance(3_000)
            assertFalse(ImprovController.active)
            assertFalse(hotspot.isOn)
            assertFalse(h.setupShowing)
        }
    }

    /** Without [GeckoShadows.ShadowPreferences] Gecko refuses it, and the app restarts a minute later: that ends the tests' process. */
    private fun GeckoPinHarness.takesTheAddress() = assertFalse("Gecko takes the new address", logs("Glassworks").any { "restart deferred" in it })

    /** A new dashboard address counts as setup's start again (#4411), and is no way past the PIN. */
    @Test fun aNewAddressDoesntCarryTheUnlockedSetupAcross() {
        offline()
        panel { h ->
            h.unlock()
            h.newIntent(Intent().putExtra("url", "http://192.0.2.30:8123/lovelace/0"))
            h.advance(1_000)
            h.takesTheAddress()
            h.controller.recreate()
            h.advance(3_000)
            assertFalse("locked", h.setupShowing)
            h.advance(5 * 60_000L)
            assertFalse("and it stays so", h.setupShowing)
        }
    }

    @Test fun withoutAPinTheNextActivityCarriesSetupOn() {
        offline()
        panel(pin = null) { h ->
            h.unlock()
            h.newIntent(Intent().putExtra("url", "http://192.0.2.30:8123/lovelace/0"))
            h.advance(1_000)
            h.takesTheAddress()
            h.controller.recreate()
            h.advance(3_000) // well before a lost network opens it by itself
            assertTrue(h.setup.isShowing)
            assertEquals(SetupFlow.WIFI, h.setup.model?.step)
        }
    }

    @Test fun bluetoothSetupFromHomeAssistantGoesOnButOpensNoWifiSetup() {
        offline()
        panel { h ->
            ImprovController.startOnDemand("Home Assistant button")
            h.advance(3_000)
            assertTrue(ImprovController.active)
            assertFalse(h.setupShowing)
        }
    }

    @Test fun theScreenStaysOnAndSetupOpenWhileItsHotspotRuns() {
        offline()
        // The waiting dots draw every frame, and this waits 13 minutes of them.
        android.provider.Settings.Global.putFloat(app.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        panel { h ->
            h.unlock()
            hotspot.ask()
            h.advance(KioskSettingsOverlay.IDLE_MS + 60_000)
            assertTrue("still open for who is on their phone", h.setup.isShowing && hotspot.isOn)
            val stays: Set<ScreenReason> = get("stays", h.app.glassworks.screen)
            assertTrue("$stays", ScreenReason.SETUP_HOTSPOT in stays)
            // Off, by itself or because the phone sent the Wi-Fi: five minutes from there.
            hotspot.configured()
            h.advance(60_000)
            assertTrue("time to read what happened", h.setup.isShowing)
            assertFalse("$stays", ScreenReason.SETUP_HOTSPOT in stays)
            h.advance(KioskSettingsOverlay.IDLE_MS)
            assertFalse(h.setupShowing)
        }
    }

    /** While it asks for Wi-Fi the panel listens for a phone by itself. Nobody uses it for that, so its five minutes go on. */
    @Test fun listeningForAPhoneDoesntKeepItOpen() {
        offline()
        panel { h ->
            h.unlock()
            h.advance(3_000)
            assertTrue("it listens, and nobody asked it to", ImprovController.active && ImprovController.onlyListens)
            h.advance(KioskSettingsOverlay.IDLE_MS + 3_000)
            assertFalse("closed again", h.setupShowing)
            assertFalse("and it no longer listens", ImprovController.active)
        }
    }

    /** Whoever started Bluetooth setup here waits for their phone: that does keep it open. */
    @Test fun bluetoothSetupSomebodyStartedKeepsItOpen() {
        offline()
        panel { h ->
            h.unlock()
            h.startBluetooth()
            assertFalse(ImprovController.onlyListens)
            h.advance(KioskSettingsOverlay.IDLE_MS + 3_000)
            assertTrue(h.setup.isShowing)
        }
    }

    // ---- the panel's own setup and its welcome (#1878)

    /** Everything the setup screen could start or show without the PIN, a minute and more after it was locked. */
    private fun GeckoPinHarness.staysLocked() {
        for (ms in listOf(3_000L, 60_000L, 5 * 60_000L)) {
            advance(ms)
            assertFalse("no setup screen", setupShowing)
            assertFalse("no welcome", rootChildren().filterIsInstance<SetupOverlay>().any { it.welcoming })
        }
        prepareCallbacks()
        setup.onHotspotAction!!(HotspotStep.Action.OPEN)
        setup.onImprovAction!!(WifiStep.Action.START)
        setup.onChooseNetwork!!()
        setup.onJoinNetwork!!("Garden Shed", "example-pass")
        setup.onTurnOnWifi!!()
        assertEquals("no join", null, ImprovController.installerWifi)
        advance(500)
        assertFalse("no hotspot", hotspot.isOn)
        assertFalse("no Bluetooth setup", ImprovController.active)
        assertTrue("it asks for the PIN", menu.isShowing)
        menu.hide()
    }

    /** The PIN opens it, and its Close locks it again. */
    private fun GeckoPinHarness.opensWithThePin() {
        unlock()
        assertTrue(SetupEyes.texts(setup).toString(), SetupEyes.sees(setup, "Let's get you online"))
        setup.onHotspotAction!!(HotspotStep.Action.OPEN)
        hotspot.ask()
        assertTrue("the phone's way", hotspot.isOn)
        SetupEyes.button(setup, "Close").performClick()
        advance(1_000)
        assertFalse(setup.isShowing)
        assertFalse(hotspot.isOn)
    }

    @Test fun aPinAloneKeepsWifiSetupLocked() {
        offline()
        // A panel needs a home to set its PIN. Forgetting the address later must not lift it.
        panel(before = { it.urlSetting = KioskPrefs.AUTO; it.haSeen = false }) { h ->
            assertEquals(null, KioskPrefs(app).haBase)
            assertTrue(app.glassworks.pinLock(app).isSet)
            h.staysLocked()
            h.opensWithThePin()
            h.staysLocked()
        }
    }

    @Test fun setupThatGoesOnAfterARestartIsBehindThePin() {
        offline()
        panel(before = { it.markSetupUpAtRestart(true) }) { h ->
            h.staysLocked()
            h.opensWithThePin()
            h.staysLocked()
        }
    }

    /** The arrow back leads to the Wi-Fi page while online: another network is behind the PIN all the same. */
    @Test fun theWayBackToTheWifiPageAsksForThePin() {
        online()
        panel { h ->
            set("signedOutHere", true, h.activity)
            h.advance(3_000)
            assertEquals(SetupFlow.SIGNIN, h.setup.model?.step)
            SetupEyes.button(h.setup, "Back").performClick()
            h.advance(1_000)
            SetupEyes.button(h.setup, "Use another network").performClick()
            h.advance(500)
            assertTrue("it asks for the PIN", h.menu.isShowing)
            h.menu.hide()
            offline()
            h.staysLocked()
        }
    }

    /** Not for a moment either, before the lock's next look puts it away. */
    private fun GeckoPinHarness.neverWelcomed() = assertFalse("a welcome came up", logs("Glassworks").any { "Welcome to Glassworks" in it })

    /** Setup's first scene is due (its answers were forgotten), on a panel that was set up and has a PIN. */
    @Test fun theWelcomeIsNoWayAroundThePin() {
        offline()
        panel(before = { SetupPrefs(app).reset() }) { h ->
            h.neverWelcomed()
            h.staysLocked()
            h.neverWelcomed()
            val texts = h.loadingTexts()
            assertTrue("the connecting screen isn't held for it: $texts", texts.any { it.startsWith(OfflineText.CONNECTING_TITLE) })
            h.opensWithThePin()
            assertFalse(h.setup.welcoming)
            h.staysLocked()
        }
    }

    @Test fun onlineAWelcomeThatIsDueStaysAwayBehindThePinToo() {
        online()
        panel(before = { SetupPrefs(app).reset() }) { h ->
            set("signedOutHere", true, h.activity)
            h.advance(3_000)
            h.neverWelcomed()
            offline()
            h.staysLocked()
        }
    }

    /** A PIN set from the Manage page in the middle of it: the welcome goes, and leads to no Wi-Fi page. */
    @Test fun aWelcomeThatIsUpGoesOnceThereIsAPin() {
        offline()
        panel(pin = null, before = { SetupPrefs(app).reset() }) { h ->
            assertTrue("it is up", h.setup.isShowing && h.setup.welcoming)
            assertEquals(null, app.glassworks.pinLock(app).set("2580"))
            h.staysLocked()
        }
    }

    @Test fun aPinSetDuringTheWelcomeOnlineLeavesTheNextStepInPlace() {
        online()
        panel(pin = null, before = { SetupPrefs(app).reset() }) { h ->
            set("signedOutHere", true, h.activity)
            h.advance(3_000)
            assertTrue(h.setup.welcoming)
            assertEquals(null, app.glassworks.pinLock(app).set("2580"))
            h.advance(3_000)
            assertFalse(h.setup.welcoming)
            assertTrue(h.setup.isShowing)
            assertEquals(SetupFlow.SIGNIN, h.setup.model?.step)
            offline()
            h.staysLocked()
        }
    }

    @Test fun norDoesItComeBackInTheNextActivity() {
        offline()
        panel(pin = null, before = { SetupPrefs(app).reset() }) { h ->
            assertTrue("it is up", h.setup.isShowing && h.setup.welcoming)
            assertEquals(null, app.glassworks.pinLock(app).set("2580"))
            h.controller.recreate()
            h.staysLocked()
        }
    }

    /** Half a minute after the start Bluetooth setup begins by itself if there's no network. Setup is listening by then: that stays quiet. */
    @Test fun theCheckAfterTheStartDoesntMakeListeningLoud() {
        offline()
        panel(pin = null, before = { it.haSeen = false; it.urlSetting = KioskPrefs.AUTO }) { h ->
            h.advance(3_000)
            assertTrue("it listens, and nobody asked it to", ImprovController.active && ImprovController.onlyListens)
            (ImprovController::class.java.getDeclaredField("bootCheck").apply { isAccessible = true }.get(ImprovController) as Runnable).run()
            assertTrue(ImprovController.active && ImprovController.onlyListens)
        }
    }
}
