/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.generic

import android.Manifest
import android.content.pm.PackageManager
import android.hardware.input.InputManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.camera.CameraPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowInputDevice
import org.robolectric.shadows.ShadowNetworkCapabilities
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.glassworks
import dev.glassworks.assist.VoicePrefs
import dev.glassworks.setup.PermissionNote
import dev.glassworks.setup.SetupPrefs
import org.json.JSONObject

/**
 * #461 and #463: the real MainActivity under GenericApp asks Android at start only for what the panes that are on need,
 * and never on a screen without touch (the lululemon Mirror), where nobody could answer: Kiln grants there. A device
 * with a microphone, a speaker and a camera; nothing granted yet. Voice is on by default, the camera off.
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
class StartupPermissionsTest {
    private val app = RuntimeEnvironment.getApplication()

    @Before fun aTabletWithACamera() {
        val pm = shadowOf(app.packageManager)
        for (f in listOf(PackageManager.FEATURE_MICROPHONE, PackageManager.FEATURE_AUDIO_OUTPUT, PackageManager.FEATURE_CAMERA_ANY)) pm.setSystemFeature(f, true)
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
        // Allowed already: the tests below are about the panes'. The ones after them ask for notifications too (#1930).
        shadowOf(app).grantPermissions(notifications)
    }

    @Before fun online() {
        val cm = RuntimeEnvironment.getApplication().getSystemService(ConnectivityManager::class.java)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
    }

    private val notifications = Manifest.permission.POST_NOTIFICATIONS

    private fun cameraOn() = app.glassworks.paneFile(app, "camera").edit().putBoolean(CameraPrefs.KEY_ENABLED, true).commit()

    /** A panel that is set up, here from before permissions were asked about after setup, or [just] now. */
    private fun panel(just: Boolean = false, hint: Boolean = false) = GeckoPinHarness(prefs = {
        if (hint) { it.checkCornerHint(setUpBefore = false); it.armCornerHint() }
        it.urlSetting = "$HA/lovelace/0"
        it.haSeen = true
        if (just) SetupPrefs(app).explainsPermissions = true
    })

    /** Home Assistant says Hello, or is only known, and never adds the panel: setup isn't over, and isn't there either. */
    @Test fun theCardAlsoComesWhereHomeAssistantNeverAddsThePanel() {
        fun notAdded() = GeckoPinHarness(prefs = {
            it.urlSetting = "$HA/lovelace/0"
            it.deviceStepsMigrated = true
            SetupPrefs(app).run { thisDeviceMigrated = true; thisDeviceAnswered = true; dashboardAnswered = true; extrasAnswered = true; explainsPermissions = true }
            dev.glassworks.welcome.WelcomeSeen.seen(app)
        })
        // Pocket became a wall panel, and nobody adds the ESPHome device; Home Assistant's discovery said Hello.
        hello(true)
        try {
            notAdded().use { h -> h.dashboard(); assertEquals("Hello alone", "Continue", h.said()?.get(2)) }
        } finally { hello(false) }
        // The power went at "Add it in Home Assistant": the dashboard is back before setup is.
        notAdded().use { h -> h.dashboard(); assertEquals("after the power came back", "Continue", h.said()?.get(2)) }
    }

    private fun hello(said: Boolean) = dev.glassworks.setup.SetupSignals::class.java.getDeclaredField("haHello").apply { isAccessible = true }.setBoolean(dev.glassworks.setup.SetupSignals, said)

    private class Busy(context: android.content.Context) : View(context), dev.glassworks.IdleInterruption, dev.glassworks.CoversScreen {
        override var interruptsIdle = false
        override var coversScreen = false
    }

    private fun field(name: String) = dev.glassworks.MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }

    /** A call, a timer, the voice overlay or the screensaver has the dashboard: the card waits, and is there again after. */
    @Test fun theCardStepsAsideForWhatCannotWait() = panel(just = true, hint = true).use { h ->
        h.dashboard()
        assertTrue("the corner hint waits for the card", dev.glassworks.KioskPrefs(app).cornerHintArmed)
        val hint = { h.rootChildren().filterIsInstance<dev.glassworks.settings.CornerHint>().any { it.isShowing } }
        assertTrue("it lies under them all", h.note()!!.elevation < 6 * h.activity.resources.displayMetrics.density)
        val busy = Busy(h.activity)
        @Suppress("UNCHECKED_CAST") val panes = field("overlays").get(h.activity) as List<dev.glassworks.PaneOverlay>
        field("overlays").set(h.activity, panes + object : dev.glassworks.PaneOverlay {
            override val view = busy
            override val layoutParams = android.widget.FrameLayout.LayoutParams(1, 1)
        })
        val real = field("extensionLayer").get(h.activity) as dev.glassworks.PanelExtensions.Layer?
        var shard = false
        if (real != null) field("extensionLayer").set(h.activity, object : dev.glassworks.PanelExtensions.Layer by real { override val urgentShowing get() = shard })
        val what = mutableMapOf<String, (Boolean) -> Unit>("a timer that rings" to { busy.interruptsIdle = it }, "the voice overlay" to { busy.coversScreen = it })
        if (real != null) what["a shard's call"] = { shard = it }
        for ((name, now) in what) {
            now(true); h.advance(2_500)
            assertNull(name, h.note())
            assertFalse("$name: nor the corner hint in its place", hint())
            now(false); h.advance(2_500)
            assertEquals("after $name", "Continue", h.said()?.get(2))
        }
        if (real != null) field("extensionLayer").set(h.activity, real)
    }

    /** The app's own layer for its shards says so for a shard's full screen, as it does for the screensaver and a call. */
    @Test fun theCardIsNotOverAShardsFullScreen() = panel(just = true).use { h ->
        h.dashboard()
        val layer = field("extensionLayer").get(h.activity) as dev.glassworks.PanelExtensions.Layer
        assertFalse(layer.coversScreen)
        // Of the app that has the layer: its one full screen.
        val of = layer.javaClass.declaredFields.single { it.name == "this$0" }.apply { isAccessible = true }.get(layer)!!
        val screens = generateSequence<Class<*>>(of.javaClass) { it.superclass }.flatMap { it.declaredFields.toList() }.single { it.name == "fullScreens" }.apply { isAccessible = true }.get(of)!!
        val frame = screens.javaClass.getDeclaredField("frame").apply { isAccessible = true }
        frame.set(screens, android.widget.FrameLayout(h.activity))
        h.advance(2_500)
        assertNull("it has the screen", h.note())
        frame.set(screens, null)
        h.advance(2_500)
        assertEquals("Continue", h.said()?.get(2))
    }

    private fun GeckoPinHarness.dashboard() {
        signIn(HA)
        send(connect("$HA/lovelace/0"), JSONObject().put("type", "ready").put("why", "test"), replies = 0)
        advance(2_500)
    }

    private fun views(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } }.orEmpty())
    private fun GeckoPinHarness.note() = rootChildren().filterIsInstance<PermissionNote>().singleOrNull()?.takeIf { it.isShowing }
    private fun GeckoPinHarness.said() = note()?.let { n -> views(n).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() } }
    private fun GeckoPinHarness.tap(text: String) { assertTrue(views(note()!!).filterIsInstance<TextView>().single { it.text.toString() == text }.performClick()); idle() }
    private fun GeckoPinHarness.request() = shadowOf(activity).lastRequestedPermission?.requestedPermissions?.toList()

    /** In the middle of setup nobody would know what the microphone is for. */
    @Test fun nothingIsAskedWhileAFreshPanelIsSetUp() {
        shadowOf(app).denyPermissions(notifications)
        GeckoPinHarness().use { h ->
            h.advance(8_000)
            assertNull("no question over setup", h.request())
            assertNull("and no word of one", h.note())
        }
    }

    @Test fun afterSetupItSaysWhyAndANoLasts() {
        shadowOf(app).denyPermissions(notifications)
        panel(just = true).use { h ->
            h.advance(2_500)
            assertNull("not before the dashboard is there", h.request())
            h.dashboard()
            assertEquals(listOf("Android asks you about this next", "The microphone, so you can talk to your home.\nNotifications, for the one that opens this panel's settings.", "Continue", "Not now"), h.said())
            assertNull("only once somebody has read it", h.request())
            h.tap("Continue")
            assertEquals(listOf(Manifest.permission.RECORD_AUDIO, notifications), h.request())
            assertNull(h.note())
            h.permissionDialogAnswered()
            shadowOf(app.packageManager).setShouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO, true) // a real no
            h.activity.onRequestPermissionsResult(1, arrayOf(Manifest.permission.RECORD_AUDIO, notifications), intArrayOf(PackageManager.PERMISSION_DENIED, PackageManager.PERMISSION_GRANTED))
            shadowOf(app).grantPermissions(notifications)
            h.advance(4_500)
            assertNull("answered", h.note())
        }
        assertFalse(SetupPrefs(app).explainsPermissions)
        panel().use { h -> h.dashboard(); assertNull("a no lasts over a restart", h.request()); assertNull(h.note()) }
    }

    @Test fun notNowClosesItWithoutAndroidsQuestion() {
        panel(just = true).use { h ->
            h.dashboard()
            assertEquals("The microphone, so you can talk to your home.", h.said()!![1])
            h.tap("Not now")
            h.advance(4_500)
            assertNull(h.note())
            assertNull(h.request())
        }
        panel().use { h -> h.dashboard(); assertNull(h.request()); assertNull(h.note()) }
    }

    /** Setup restarts the app at its end: the note is still to come then. */
    @Test fun setupsOwnRestartKeepsWhatIsStillToAsk() {
        panel(just = true).use { h -> h.advance(2_500); assertNull(h.request()) }
        panel().use { h -> h.dashboard(); assertEquals("Continue", h.said()!![2]); assertNull(h.request()) }
    }

    @Test fun whatIsAllowedAlreadyIsNotAskedAfterSetup() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        panel(just = true).use { h -> h.dashboard(); assertNull(h.note()); assertNull(h.request()) }
        assertFalse(SetupPrefs(app).explainsPermissions)
    }

    /** Whoever turns Voice off and on again means it: from the next start on, it asks once more. */
    @Test fun aPaneTurnedOffAndOnForgetsTheNo() {
        fun voice(on: Boolean) = app.glassworks.paneFile(app, "assist").edit().putBoolean(VoicePrefs.KEY_ENABLED, on).commit()
        panel().use { h ->
            refuse(h, Manifest.permission.RECORD_AUDIO)
            voice(false); h.advance(2_500)
            voice(true); h.advance(2_500)
        }
        assertEquals(listOf(Manifest.permission.RECORD_AUDIO), asked())
    }

    private fun asked(block: (GeckoPinHarness) -> Unit = {}): List<String>? = panel().use { h ->
        block(h)
        shadowOf(h.activity).lastRequestedPermission?.requestedPermissions?.toList()
    }

    @Test fun theCameraPaneOffAsksForTheMicrophoneOnly() {
        assertEquals(listOf(Manifest.permission.RECORD_AUDIO), asked())
    }

    @Test fun theCameraPaneOnAsksForBothOnce() {
        cameraOn()
        assertEquals(listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA), asked())
    }

    /** CodeRabbit on #463: Voice off at start, then on from Home Assistant: the next setup tick asks, once. */
    @Test fun aPaneTurnedOnLaterAsksOnce() {
        app.glassworks.paneFile(app, "assist").edit().putBoolean(VoicePrefs.KEY_ENABLED, false).commit()
        panel().use { h ->
            assertNull("Voice off: nothing at start", shadowOf(h.activity).lastRequestedPermission)
            app.glassworks.paneFile(app, "assist").edit().putBoolean(VoicePrefs.KEY_ENABLED, true).commit()
            h.advance(2_500)
            val asked = shadowOf(h.activity).lastRequestedPermission
            assertEquals(listOf(Manifest.permission.RECORD_AUDIO), asked?.requestedPermissions?.toList())
            refuse(h, Manifest.permission.RECORD_AUDIO)
            h.advance(6_000)
            assertSame("not asked again in this run", asked, shadowOf(h.activity).lastRequestedPermission)
        }
    }

    /** Verifier on #463: turned on while another screen is in front (Android's settings), it asks once the panel is back. */
    @Test fun aStoppedActivityAsksWhenItIsBack() {
        app.glassworks.paneFile(app, "assist").edit().putBoolean(VoicePrefs.KEY_ENABLED, false).commit()
        panel().use { h ->
            h.controller.pause().stop()
            app.glassworks.paneFile(app, "assist").edit().putBoolean(VoicePrefs.KEY_ENABLED, true).commit()
            h.advance(6_000)
            assertNull("not over another screen", shadowOf(h.activity).lastRequestedPermission)
            h.controller.start().resume()
            h.idle()
            assertEquals(listOf(Manifest.permission.RECORD_AUDIO), shadowOf(h.activity).lastRequestedPermission?.requestedPermissions?.toList())
        }
    }

    /** Android cancels a request when another is open (an empty answer): that isn't an answer, so it asks again. */
    @Test fun aCancelledAskIsAskedAgain() = panel().use { h ->
        val first = shadowOf(h.activity).lastRequestedPermission
        assertEquals(listOf(Manifest.permission.RECORD_AUDIO), first?.requestedPermissions?.toList())
        h.advance(2_500)
        assertSame("one request at a time", first, shadowOf(h.activity).lastRequestedPermission)
        h.permissionDialogAnswered()
        h.activity.onRequestPermissionsResult(1, emptyArray(), IntArray(0))
        h.advance(2_500)
        val again = shadowOf(h.activity).lastRequestedPermission
        assertNotSame(first, again)
        assertEquals(listOf(Manifest.permission.RECORD_AUDIO), again?.requestedPermissions?.toList())
    }

    /** The person says no: Android's dialog closes with a refusal. */
    private fun refuse(h: GeckoPinHarness, permission: String) {
        h.permissionDialogAnswered()
        shadowOf(app.packageManager).setShouldShowRequestPermissionRationale(permission, true)
        h.activity.onRequestPermissionsResult(1, arrayOf(permission), intArrayOf(PackageManager.PERMISSION_DENIED))
    }

    @Test fun withoutTouchAndroidIsNeverAsked() {
        cameraOn()
        shadowOf(app.getSystemService(InputManager::class.java)).addInputDevice(ShadowInputDevice.makeInputDeviceNamed("gpio-keys"))
        assertNull("no dialog nobody could answer", asked())
    }

    /** #1930: Android 13+ keeps notifications off until the app asks, and a Samsung then won't let it wake the screen. */
    @Test fun notificationsAreAskedAfterThePanes() {
        shadowOf(app).denyPermissions(notifications)
        assertEquals(listOf(Manifest.permission.RECORD_AUDIO, notifications), asked())
    }

    @Test fun notificationsAreAskedWithNoPaneOn() {
        shadowOf(app).denyPermissions(notifications)
        app.glassworks.paneFile(app, "assist").edit().putBoolean(VoicePrefs.KEY_ENABLED, false).commit()
        assertEquals(listOf(notifications), asked())
    }

    /** Refused, it isn't asked again in this run: the Screen page says what that means on a Samsung. */
    @Test fun refusedNotificationsAreNotAskedAgain() {
        shadowOf(app).denyPermissions(notifications)
        panel().use { h ->
            val asked = shadowOf(h.activity).lastRequestedPermission
            assertEquals(listOf(Manifest.permission.RECORD_AUDIO, notifications), asked?.requestedPermissions?.toList())
            h.permissionDialogAnswered()
            h.activity.onRequestPermissionsResult(1, arrayOf(Manifest.permission.RECORD_AUDIO, notifications),
                intArrayOf(PackageManager.PERMISSION_DENIED, PackageManager.PERMISSION_DENIED))
            h.advance(6_000)
            assertSame("not asked again in this run", asked, shadowOf(h.activity).lastRequestedPermission)
        }
    }

    @Test fun withoutTouchNotificationsAreLeftToKiln() {
        shadowOf(app).denyPermissions(notifications)
        shadowOf(app.getSystemService(InputManager::class.java)).addInputDevice(ShadowInputDevice.makeInputDeviceNamed("gpio-keys"))
        assertNull(asked())
    }

    /** Setup's Bluetooth asks Android on a tap, every time, and remembers nothing that the proxy's question would trip over. */
    @Test fun setupsBluetoothAsksOnEveryTapAndOpensSettingsOnlyWhereAndroidShowsNothing() {
        val adv = Manifest.permission.BLUETOOTH_ADVERTISE
        val conn = Manifest.permission.BLUETOOTH_CONNECT
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        shadowOf(app).denyPermissions(adv, conn)
        panel().use { h ->
            assertNull("not asked at startup", h.request())
            val action = dev.glassworks.MainActivity::class.java.getDeclaredMethod("onImprovAction", dev.glassworks.setup.WifiStep.Action::class.java).apply { isAccessible = true }
            fun tap() { h.permissionDialogAnswered(); action.invoke(h.activity, dev.glassworks.setup.WifiStep.Action.START) }
            /** Android's question has the focus until after its answer. */
            fun denied(shown: Boolean) {
                h.advance(3_000)
                h.controller.windowFocusChanged(!shown)
                h.activity.onRequestPermissionsResult(4, arrayOf(adv, conn), intArrayOf(PackageManager.PERMISSION_DENIED, PackageManager.PERMISSION_DENIED))
                h.controller.windowFocusChanged(true)
            }
            fun settings() = shadowOf(h.activity).nextStartedActivity?.takeIf { it.action == android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS }
            tap()
            assertEquals(listOf(adv, conn), h.request())
            val first = shadowOf(h.activity).lastRequestedPermission
            denied(shown = true) // Back
            assertNull(settings())
            tap()
            assertNotSame("asked again", first, shadowOf(h.activity).lastRequestedPermission)
            denied(shown = true)
            assertNull("nor after a second Back", settings())
            SetupPrefs(app).run { assertEquals("the proxy's question hasn't been closed once", emptySet<String>(), closedPermissions + refusedPermissions) }
            tap()
            denied(shown = false)
            assertEquals("package:${app.packageName}", settings()?.dataString)
        }
    }

    private companion object { const val HA = "http://192.0.2.10:8123" }
}
