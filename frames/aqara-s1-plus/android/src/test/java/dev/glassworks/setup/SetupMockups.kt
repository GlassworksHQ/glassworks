package dev.glassworks.setup

import dev.glassworks.frame.Capability
import dev.glassworks.frame.Frame
import dev.glassworks.s1.frame.TestFrames
import android.app.Application
import android.content.Context
import dev.glassworks.frame.Input
import dev.glassworks.pane.PaneChoice
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import dev.glassworks.improv.ImprovState
import dev.glassworks.radio.FixedReadout
import dev.glassworks.radio.HelperFacts
import dev.glassworks.radio.RadioDefinition
import dev.glassworks.radio.RadioMode
import dev.glassworks.radio.ThreadRouterState
import dev.glassworks.radio.ZigbeeStack
import dev.glassworks.radio.radioDefinition
import dev.glassworks.radio.ui.RadioFollowUp
import dev.glassworks.ui.Mockup
import dev.glassworks.update.SilentUpdates
import dev.glassworks.update.SilentUpdatesStep

/**
 * Mock-ups of every step of the setup screen and of the connecting screen (#63), rendered at the
 * panel's 1440x720 px. Illustrative values only. Skipped unless asked:
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*SetupMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SetupMockups {

    @Before fun interFromSources() = Mockup.interFromSources()

    private val ha = "http://homeassistant.local:8123"
    private val ip = "192.0.2.10"
    private val offline = WifiSetupStatus.Snapshot(WifiSetupStatus.State.NOT_CONNECTED)
    private val online = WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Example-WiFi")

    private val flow = SetupFlow.ids(true, listOf("radio"))

    private fun model(
        step: String, wifi: WifiSetupStatus.Snapshot = online, haUrl: String? = ha,
        improv: ImprovFacts = ImprovFacts(), installer: InstallerWifi? = null, preview: Boolean = false,
        done: Set<String> = flow.takeWhile { it != step }.toSet(), panelIp: String? = ip,
        hotspot: dev.glassworks.setup.HotspotStep.Card? = null, signedIn: Boolean = false, haChecking: Boolean = false,
        signinChecking: Boolean = false,
    ) = SetupOverlay.Model(
        step = step, done = done, wifi = wifi, haUrl = haUrl, haSource = "mdns", panelIp = panelIp,
        signedIn = signedIn, improv = WifiStep.improv(improv), installer = installer, preview = preview, hotspot = hotspot,
        haChecking = haChecking, signinChecking = signinChecking,
    )

    /** The setup hotspot's states (#197), with a made-up network. */
    private object Spot {
        private val net = dev.glassworks.platform.HotspotNetwork("Example-Setup", "abcdefghjkmn")
        private val ready = dev.glassworks.setup.HotspotPermission.Step.Ready
        private fun card(v: dev.glassworks.setup.SetupHotspot.View, p: dev.glassworks.setup.HotspotPermission.Step = ready, url: String? = "http://192.0.2.1:8099/setup") =
            dev.glassworks.setup.HotspotStep.card(v, p, url)
        val on = card(dev.glassworks.setup.SetupHotspot.View.On(net, 14 * 60_000L, asked = false))
        val offer = card(dev.glassworks.setup.SetupHotspot.View.Off(null, null))
        val permission = card(
            dev.glassworks.setup.SetupHotspot.View.Off(null, dev.glassworks.platform.HotspotFailure.NO_PERMISSION),
            dev.glassworks.setup.HotspotPermission.step(dev.glassworks.platform.PlatformApi(34), { false }, askedBefore = false) { false },
        )
        val failed = card(dev.glassworks.setup.SetupHotspot.View.Off(dev.glassworks.setup.SetupHotspotPolicy.Stop.FAILED, dev.glassworks.platform.HotspotFailure.TETHERING_ON))
        val wifiOff = card(dev.glassworks.setup.SetupHotspot.View.Off(null, dev.glassworks.platform.HotspotFailure.WIFI_OFF))
        // #460: the card at once after Set up from a phone, the setup page once a phone is on it, and a failed ask.
        val starting = card(dev.glassworks.setup.SetupHotspot.View.Starting)
        val phone = card(dev.glassworks.setup.SetupHotspot.View.On(net, 13 * 60_000L, asked = true, phone = true))
        val askedFailed = dev.glassworks.setup.HotspotStep.card(
            dev.glassworks.setup.SetupHotspot.View.Off(dev.glassworks.setup.SetupHotspotPolicy.Stop.FAILED, dev.glassworks.platform.HotspotFailure.TETHERING_ON),
            ready, null, asked = true,
        )
    }

    /** Without touch: signed in from the setup page, waiting for Home Assistant to add the panel (#484). */
    private val addWait get() = model(SetupFlow.HA, done = setOf(SetupFlow.WIFI, SetupFlow.SIGNIN), signedIn = true)

    private fun facts(mode: RadioMode, status: String, thread: ThreadRouterState? = null) =
        RadioFollowUp.Facts(mode, status, HelperFacts(true, 4), ZigbeeStack.AQARA, if (thread != null) false else null, thread, ha, ip)

    /**
     * The panes [frame] can run: voice and music on, and on the S1 the wall base on and the radio as [radio] (its
     * follow-up open when [followUp]).
     */
    private fun panes(a: Context, frame: Frame, radio: RadioFollowUp.Facts?, followUp: Boolean = false): List<SetupPane> {
        val def: RadioDefinition = radioDefinition(a, FixedReadout(radio, mode = radio?.mode ?: RadioMode.OFF, haBase = ha, panelIp = ip))
        def.followUpOpen = followUp
        return listOfNotNull(
            SetupPane(PaneChoice("Voice", "Assist and timers", on = { true }, apply = { null }), emptyList()),
            SetupPane(PaneChoice("Music", "A Sendspin speaker", on = { true }, apply = { null }), emptyList()),
            SetupPane(def.setupChoice, def.setupSteps).takeIf { Capability.SILABS_RADIO in frame.provides },
            SetupPane(PaneChoice("Bluetooth proxy", "For BLE sensors", on = { false }, apply = { null }), emptyList()),
            SetupPane(PaneChoice("Wall base", "The S1's wired base", on = { true }, apply = { null }), emptyList())
                .takeIf { Capability.S1_WALL_BASE in frame.provides },
        )
    }

    private fun shot(
        name: String, m: SetupOverlay.Model, radio: RadioFollowUp.Facts? = null, followUp: Boolean = false,
        frame: (Context) -> Frame = { TestFrames.s1() }, then: (SetupOverlay) -> Unit = {},
    ) {
        val a = Mockup.activity()
        val f = frame(a)
        val s = SetupOverlay(a, f, panes(a, f, radio, followUp))
        a.setContentView(s, android.view.ViewGroup.LayoutParams(-1, -1))
        s.render(m)
        then(s)
        Mockup.idle()
        Mockup.save(name, s)
    }

    private fun connecting(name: String, state: LoadingOverlay.State, phase: Float? = null) {
        val a = Mockup.activity()
        val o = LoadingOverlay(a)
        a.setContentView(o, android.view.ViewGroup.LayoutParams(-1, -1))
        o.show(state)
        phase?.let(o::previewPhase)
        Mockup.idle()
        Mockup.save(name, o)
    }

    @Test @Config(qualifiers = Mockup.PORTRAIT)
    fun portraitFit() = stepsFit()

    @Test @Config(qualifiers = Mockup.LANDSCAPE)
    fun landscapeFit() = stepsFit()

    private fun stepsFit() {
        val a = Mockup.activity()
        val frame = TestFrames.s1()
        val coordinator = facts(RadioMode.ZIGBEE_TCP, "ok Zigbee coordinator (TCP): listening on :6638 for Home Assistant (192.0.2.20)")
        val s = SetupOverlay(a, frame, panes(a, frame, coordinator))
        a.setContentView(s)
        val allow = ImprovFacts(running = true, advertising = true, clients = 1, state = ImprovState.AUTHORIZATION_REQUIRED)
        for ((name, state) in listOf(
            "wifi" to model(SetupFlow.WIFI, wifi = offline, improv = allow),
            "hotspot-error" to model(SetupFlow.WIFI, wifi = offline, hotspot = Spot.askedFailed),
            "hotspot" to model(SetupFlow.WIFI, wifi = offline, hotspot = Spot.on),
            "find" to model(SetupFlow.HA, haUrl = null),
            "ha" to model(SetupFlow.HA),
            "signin" to model(SetupFlow.SIGNIN),
            "panes" to model(SetupFlow.PANES),
            "radio" to model("radio"),
        )) {
            s.render(state)
            Mockup.assertFits("setup-$name", s)
        }
        val follow = SetupOverlay(a, frame, panes(a, frame, coordinator, followUp = true))
        a.setContentView(follow)
        follow.render(model("radio"))
        Mockup.idle()
        Mockup.assertFits("setup-radio-details", follow)
        if (a.resources.configuration.screenWidthDp == 500) {
            // A scroll viewport can hide the code and serial path even when the row itself fits.
            val path = Mockup.label(follow, "socket://$ip:6638")
            val visible = android.graphics.Rect()
            check(path.getGlobalVisibleRect(visible) && visible.height() == path.height) {
                "Serial path below the QR code is clipped in portrait: $visible"
            }
        }

        val device = ThisDeviceStep({ ThisDeviceStep.Grants(false, false) }, { false }, {}, { false }, { false })
        val updates = SilentUpdatesStep({ SilentUpdates.TargetTooLow("14", 34, 33) }, { false }, {})
        val own = listOf(device, updates)
        val tablet = SetupOverlay(a, TestFrames.tablet(a), emptyList(), own)
        a.setContentView(tablet)
        val steps = SetupFlow.ids(true, emptyList(), own.map { it.id })
        for (step in own) {
            tablet.render(model(step.id, signedIn = true, done = steps.takeWhile { it != step.id }.toSet()))
            if (step === device) Mockup.label(tablet, ThisDeviceStep.MAKE_HOME).performClick()
            Mockup.assertFits("setup-${step.id}", tablet)
        }

        val loading = LoadingOverlay(a, scaleFloor = if (a.resources.configuration.screenWidthDp == 500) 1.5f else 0f)
        a.setContentView(loading)
        for (state in listOf(
            LoadingOverlay.State.Connecting(LoadingOverlay.CONNECTING, "homeassistant.local"),
            LoadingOverlay.State.Offline(OfflineText.WIFI_OFF_TITLE, OfflineText.SETUP_HINT, OfflineText.SETUP_ACTION),
            LoadingOverlay.State.Offline(OfflineText.NO_NETWORK_TITLE, OfflineText.noBluetooth("Bluetooth didn't start", "Aqara settings"), OfflineText.SETUP_ACTION),
            LoadingOverlay.State.Unreachable("homeassistant.local", android.os.SystemClock.elapsedRealtime() + 60_000),
            LoadingOverlay.State.Unreachable("homeassistant.local", android.os.SystemClock.elapsedRealtime() + 60_000, other = true),
        )) {
            loading.show(state)
            Mockup.idle()
            Mockup.assertFits("loading-${state.javaClass.simpleName}", loading)
        }
    }

    @Test
    fun mockups() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)

        connecting("connecting-01", LoadingOverlay.State.Connecting(LoadingOverlay.CONNECTING, "homeassistant.local"), phase = 0.62f)
        connecting("connecting-02-wifi-off", LoadingOverlay.State.Offline(OfflineText.WIFI_OFF_TITLE, OfflineText.SETUP_HINT, OfflineText.SETUP_ACTION))
        connecting("connecting-02b-no-bluetooth", LoadingOverlay.State.Offline(OfflineText.NO_NETWORK_TITLE, OfflineText.noBluetooth("Bluetooth didn't start", "Aqara settings"), OfflineText.SETUP_ACTION))
        connecting("connecting-03-unreachable", LoadingOverlay.State.Unreachable("homeassistant.local", retryAt = android.os.SystemClock.elapsedRealtime() + 4_000))
        connecting("connecting-04-joining-wifi", LoadingOverlay.State.Connecting(OfflineText.CONNECTING_TITLE, OfflineText.CONNECTING_DETAIL, host = false), phase = 0.3f)

        val coordinator = facts(RadioMode.ZIGBEE_TCP, "ok Zigbee coordinator (TCP): listening on :6638 for Home Assistant (192.0.2.20). ZHA: radio type EZSP, serial path socket://$ip:6638")
        val threadRouter = facts(RadioMode.THREAD_ROUTER, "ok Thread router (repeater): no dataset yet", thread = ThreadRouterState(false, null, null))

        shot("setup-01-wifi-allow", model(
            SetupFlow.WIFI, wifi = offline,
            improv = ImprovFacts(running = true, advertising = true, clients = 1, state = ImprovState.AUTHORIZATION_REQUIRED),
        ))
        shot("setup-02-wifi-connected", model(SetupFlow.WIFI, done = setOf(SetupFlow.WIFI), preview = true))
        shot("setup-03-ha-add", model(SetupFlow.HA))
        // #665: signed in, and Home Assistant may still connect on its own within its grace.
        shot("setup-03b-ha-checking", model(SetupFlow.HA, signedIn = true, haChecking = true))
        // after the app's restart that applies Home Assistant's address: no sign-in asked before the page says (#621)
        shot("setup-02c-signin-checking", model(SetupFlow.SIGNIN, signinChecking = true))
        shot("setup-04-ha-added", model(SetupFlow.HA, done = setOf(SetupFlow.WIFI, SetupFlow.HA), preview = true))
        shot("setup-05-ha-looking", model(SetupFlow.HA, haUrl = null))
        shot("setup-06-signin", model(SetupFlow.SIGNIN))
        shot("setup-07-signed-in", model(SetupFlow.SIGNIN, done = setOf(SetupFlow.WIFI, SetupFlow.HA, SetupFlow.SIGNIN), preview = true))
        shot("setup-08-panes", model(SetupFlow.PANES))
        shot("setup-08b-panes-scrolled", model(SetupFlow.PANES)) { s ->
            // The list scrolls above Continue once the cards don't fit (#121): its end, once the
            // pending layout passes have run at the panel's size (scrollTo clamps to the end).
            Mockup.idle()
            Mockup.layout(s)
            generateSequence(Mockup.label(s, "Voice") as android.view.View) { it.parent as? android.view.View }
                .firstOrNull { it is android.widget.ScrollView }?.scrollTo(0, 100_000)
        }
        shot("setup-09-radio-mode", model("radio"), radio = coordinator) // turned on in Panes, the mode offered
        shot("setup-10-radio-coordinator-next", model("radio"), radio = coordinator, followUp = true)
        shot("setup-11-radio-thread-router-next", model("radio"), radio = threadRouter, followUp = true)
        shot("setup-12-preview", model(SetupFlow.WIFI, preview = true))
        shot("setup-13-done", model(SetupFlow.PANES)) { it.finish(holdMs = 60_000) {} }
        shot("setup-14-done-preview", model(SetupFlow.PANES, preview = true)) { it.finish {} }

        // A frame without touch (the Mirror's, #34) at the S1's size: set up from a computer; nothing on the screen takes a tap.
        // A pane's step without touch: CameraMockups' camera-portrait-06 (the radio is the S1's alone).
        shot("setup-15-no-touch-wifi", model(SetupFlow.WIFI, wifi = offline, panelIp = null), frame = TestFrames::mirror)
        shot("setup-16-no-touch-ha", model(SetupFlow.HA), frame = TestFrames::mirror)
        shot("setup-17-no-touch-signin", model(SetupFlow.SIGNIN), frame = TestFrames::mirror)

        // The setup hotspot (#197): no Wi-Fi works, so the panel opens its own; a phone joins it and opens the setup page.
        val idle = ImprovFacts()
        shot("setup-19-hotspot-offer", model(SetupFlow.WIFI, wifi = offline, improv = idle, hotspot = Spot.offer))
        shot("setup-20-hotspot-permission", model(SetupFlow.WIFI, wifi = offline, improv = idle, hotspot = Spot.permission))
        shot("setup-21-hotspot-on", model(SetupFlow.WIFI, wifi = offline, hotspot = Spot.on))
        shot("setup-22-hotspot-failed", model(SetupFlow.WIFI, wifi = offline, improv = idle, hotspot = Spot.failed))
        shot("setup-23-no-touch-hotspot-on", model(SetupFlow.WIFI, wifi = offline, panelIp = null, hotspot = Spot.on), frame = TestFrames::mirror)
        shot("setup-24-hotspot-wifi-off", model(SetupFlow.WIFI, wifi = offline, improv = idle, hotspot = Spot.wifiOff))
        shot("setup-25-no-touch-wifi-off", model(SetupFlow.WIFI, wifi = offline, panelIp = null, hotspot = Spot.wifiOff), frame = TestFrames::mirror)
        shot("setup-26-hotspot-starting", model(SetupFlow.WIFI, wifi = offline, improv = idle, hotspot = Spot.starting))
        shot("setup-27-hotspot-phone-joined", model(SetupFlow.WIFI, wifi = offline, hotspot = Spot.phone))
        shot("setup-28-hotspot-asked-failed", model(SetupFlow.WIFI, wifi = offline, improv = idle, hotspot = Spot.askedFailed))
        // #484: the setup page signed it in; only Home Assistant's add is left.
        shot("setup-29-no-touch-ha-waiting", addWait, frame = TestFrames::mirror)
        shot("setup-29b-no-touch-ha-checking", addWait.copy(haChecking = true), frame = TestFrames::mirror)
    }

    /**
     * A screen that stands portrait and takes no tap: the lululemon Mirror's 1080x1920 glass (#198), which the app now
     * fills portrait (GenericAndroid.orientation) and sets up from a computer (Input.NONE).
     *   ./gradlew :kiosk:testDebugUnitTest --tests '*SetupMockups.portraitWithoutTouch' -Ps1MockupDir=<dir>
     */
    @Test
    @Config(qualifiers = "w540dp-h960dp-port-xhdpi")
    fun portraitWithoutTouch() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        for ((name, m) in listOf(
            "portrait-01-no-touch-wifi" to model(SetupFlow.WIFI, wifi = offline, panelIp = null),
            "portrait-02-no-touch-ha" to model(SetupFlow.HA),
            "portrait-03-no-touch-signin" to model(SetupFlow.SIGNIN),
            "portrait-03c-no-touch-signin-checking" to model(SetupFlow.SIGNIN, signinChecking = true),
            "portrait-05-no-touch-hotspot-on" to model(SetupFlow.WIFI, wifi = offline, panelIp = null, hotspot = Spot.on),
            "portrait-06-no-touch-hotspot-starting" to model(SetupFlow.WIFI, wifi = offline, panelIp = null, hotspot = Spot.starting),
            "portrait-07-no-touch-hotspot-phone-joined" to model(SetupFlow.WIFI, wifi = offline, panelIp = null, hotspot = Spot.phone),
            "portrait-08-no-touch-ha-waiting" to addWait,
        )) {
            val a = Mockup.activity()
            val mirror = TestFrames.mirror(a)
            val s = SetupOverlay(a, mirror, panes(a, mirror, null))
            a.setContentView(s, android.view.ViewGroup.LayoutParams(-1, -1))
            s.render(m)
            Mockup.idle()
            Mockup.save(name, s, 1080, 1920)
        }
        val a = Mockup.activity()
        val o = LoadingOverlay(a)
        a.setContentView(o, android.view.ViewGroup.LayoutParams(-1, -1))
        o.show(LoadingOverlay.State.Connecting(LoadingOverlay.CONNECTING, "homeassistant.local"))
        o.previewPhase(0.62f)
        Mockup.idle()
        Mockup.save("portrait-04-connecting", o, 1080, 1920)
        // #448: no network and nothing to join. The loading screen's text has no button here; the Wi-Fi step
        // (portrait-01) covers it at the next setup tick.
        val stuck = OfflineText.Facts(wifiEnabled = true, savedNetwork = null, joining = false, wasOnlineBefore = false, offlineForMs = 5_000)
        val t = OfflineText.decide(stuck, 30_000, Input.NONE)
        val b = Mockup.activity()
        val n = LoadingOverlay(b)
        b.setContentView(n, android.view.ViewGroup.LayoutParams(-1, -1))
        n.show(LoadingOverlay.State.Offline(t.title, t.detail, t.action))
        Mockup.idle()
        Mockup.save("portrait-05-no-touch-no-network", n, 1080, 1920)
    }

    /** Every touch step at a phone's size (360x640 dp, xhdpi): the generic app on a phone, either way up. */
    private fun phone(prefix: String, w: Int, h: Int) {
        val idle = ImprovFacts()
        for ((name, m) in listOf(
            "01-wifi-allow" to model(SetupFlow.WIFI, wifi = offline,
                improv = ImprovFacts(running = true, advertising = true, clients = 1, state = ImprovState.AUTHORIZATION_REQUIRED)),
            "02-wifi-connected" to model(SetupFlow.WIFI, done = setOf(SetupFlow.WIFI), preview = true),
            "03-ha-add" to model(SetupFlow.HA),
            "04-ha-looking" to model(SetupFlow.HA, haUrl = null),
            "05-signin" to model(SetupFlow.SIGNIN),
            "06-panes" to model(SetupFlow.PANES),
            "07-hotspot-offer" to model(SetupFlow.WIFI, wifi = offline, improv = idle, hotspot = Spot.offer),
            "08-hotspot-on" to model(SetupFlow.WIFI, wifi = offline, hotspot = Spot.on),
            "09-hotspot-failed" to model(SetupFlow.WIFI, wifi = offline, improv = idle, hotspot = Spot.failed),
            "10-preview" to model(SetupFlow.WIFI, preview = true),
        )) {
            val a = Mockup.activity()
            val f = dev.glassworks.s1.frame.TestFrames.phone(a)
            val s = SetupOverlay(a, f, panes(a, f, null))
            a.setContentView(s, android.view.ViewGroup.LayoutParams(-1, -1))
            s.render(m)
            Mockup.idle()
            Mockup.save("$prefix-$name", s, w, h)
        }
        val a = Mockup.activity()
        val s = SetupOverlay(a, dev.glassworks.s1.frame.TestFrames.phone(a), emptyList())
        a.setContentView(s, android.view.ViewGroup.LayoutParams(-1, -1))
        s.render(model(SetupFlow.PANES))
        s.finish(holdMs = 60_000) {}
        Mockup.idle()
        Mockup.save("$prefix-11-done", s, w, h)
        for ((name, state) in listOf(
            "12-connecting" to LoadingOverlay.State.Connecting(LoadingOverlay.CONNECTING, "homeassistant.local"),
            "13-unreachable" to LoadingOverlay.State.Unreachable("homeassistant.local", retryAt = android.os.SystemClock.elapsedRealtime() + 4_000),
            "14-wifi-off" to LoadingOverlay.State.Offline(OfflineText.WIFI_OFF_TITLE, OfflineText.SETUP_HINT, OfflineText.SETUP_ACTION),
        )) {
            val b = Mockup.activity()
            val o = LoadingOverlay(b)
            b.setContentView(o, android.view.ViewGroup.LayoutParams(-1, -1))
            o.show(state)
            o.previewPhase(0.62f)
            Mockup.idle()
            Mockup.save("$prefix-$name", o, w, h)
        }
    }

    /**   ./gradlew :kiosk:testDebugUnitTest --tests '*SetupMockups.phone*' -Ps1MockupDir=<dir> */
    @Test
    @Config(qualifiers = "w360dp-h640dp-port-xhdpi")
    fun phonePortrait() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        phone("phone", 720, 1280)
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land-xhdpi")
    fun phoneLandscape() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        phone("phone-land", 1280, 720)
    }
}
