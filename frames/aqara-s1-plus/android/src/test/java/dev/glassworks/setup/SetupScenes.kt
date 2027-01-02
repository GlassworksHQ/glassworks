package dev.glassworks.setup

import android.content.Context
import android.os.Looper
import android.view.ViewGroup
import dev.glassworks.PanelExtensions
import dev.glassworks.camera.CameraDefinition
import dev.glassworks.frame.Frame
import dev.glassworks.auth.SignInServer
import dev.glassworks.discovery.HaDiscovery
import dev.glassworks.discovery.NoHome
import dev.glassworks.improv.ImprovState
import dev.glassworks.improv.WifiProvisioner
import dev.glassworks.pane.PaneChoice
import dev.glassworks.platform.HotspotNetwork
import dev.glassworks.radio.FixedReadout
import dev.glassworks.radio.RadioMode
import dev.glassworks.radio.radioDefinition
import dev.glassworks.s1.PanePrefs
import dev.glassworks.ui.Mockup
import dev.glassworks.ui.SetupLight
import dev.glassworks.update.SilentUpdates
import dev.glassworks.update.SilentUpdatesStep
import java.time.Duration
import org.robolectric.Shadows.shadowOf

/** Setup on a screen of one shape, walked through every scene with a made-up home: its pictures and its tests. */
internal class SetupScenes(val w: Int, val h: Int, frame: (Context) -> Frame, private val light: SetupLight? = SetupLight.of("#fbbf6b", "#2dd4bf"), private val each: (name: String, s: SetupOverlay) -> Unit) {
    private val online = WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Maple Street")
    private val offline = WifiSetupStatus.Snapshot(WifiSetupStatus.State.NOT_CONNECTED)
    private val a = Mockup.activity()
    private val f = frame(a)
    private val camera = CameraDefinition(PanePrefs(a).paneFile("camera"), granted = { false }).apply { switch.on = true }
    private val radio = radioDefinition(a, FixedReadout(null, mode = RadioMode.OFF, haBase = "http://homeassistant.local:8123", panelIp = "192.0.2.10"), dev.glassworks.auth.ThreadKnown.THERE)
    /** The panes an S1 has, in the language there is. */
    private fun pane(title: String, detail: String, icon: String, on: Boolean): SetupPane {
        val c = dev.glassworks.i18n.Catalog(title.substringBefore('.'))
        return SetupPane(PaneChoice(c(title), c(detail), on = { on }, apply = { null }, icon = icon), emptyList())
    }

    private val panes = listOf(
        pane("assist.title", "assist.detail", "mdi:microphone", on = true), pane("sendspin.title", "sendspin.detail", "mdi:music", on = true),
        pane("notifications.title", "notifications.detail", "mdi:bell-outline", on = true),
        pane("bluetooth-proxy.setup.title", "bluetooth-proxy.detail", "mdi:bluetooth", on = false), pane("wallbase.title", "wallbase.detail", "mdi:light-switch", on = true),
        SetupPane(camera.setupChoice!!, camera.setupSteps, "camera"),
        SetupPane(radio.setupChoice, radio.setupSteps, "radio"),
    )
    private val dashboards = DashboardStep({ DashboardChoices("browser", listOf("Home", "Kitchen", "Energy"), "Home", mapOf("Home" to 0), mapOf("Home" to MadeUp.TABLET, "Kitchen" to MadeUp.MUSIC, "Energy" to MadeUp.ENERGY)) }, { false }, {}) { _, _ -> null }
    private val updates = SilentUpdatesStep({ SilentUpdates.UnknownAppsOff }, { false }, {})
    private val device = ThisDeviceStep({ ThisDeviceStep.Grants(home = true, admin = false) }, { false }, {}, { true }, { true }, updates)
    private val shards = ShardsInSetup({ listOf(PanelExtensions.Offer("photos", "Photos", "", listOf("network")), PanelExtensions.Offer("intercom", "Intercom", "", listOf("network", "microphone", "speaker")),
        PanelExtensions.Offer("aquarium", "Aquarium", "A quiet tank of fish for the evening.", listOf("network"), by = "Harbour Labs")) }, { _, _ -> })
    private val answer = PanesStep(panes, start = { r, _ -> r.run() })
    private val own = listOf(ShardsStep(shards, { false }, {}), device, dashboards)
    val overlay get() = s

    /** Runs right after a scene is drawn for, before anything has moved. */
    var watch: () -> Unit = {}
    private val s = SetupOverlay(a, f, panes, own, answer, shards).also { a.setContentView(it, ViewGroup.LayoutParams(-1, -1)); SetupEyes.stage(it).inPlace = true }
    private val flow = SetupFlow.ids(true, listOf("camera", "radio"), own.map { it.id })
    private val bluetooth = WifiStep.improv(ImprovFacts(running = true, advertising = true, state = ImprovState.AUTHORIZATION_REQUIRED))
    private val spot = HotspotStep.card(SetupHotspot.View.Off(null, null), HotspotPermission.Step.Ready, null)

    private fun at(step: String, wifi: WifiSetupStatus.Snapshot = online, haUrl: String? = "http://homeassistant.local:8123") = SetupOverlay.Model(
        step = step, done = flow.takeWhile { it != step }.toSet(), wifi = wifi, haUrl = haUrl, haSource = "mdns",
        panelIp = "192.0.2.10", signedIn = flow.indexOf(step) > flow.indexOf(SetupFlow.SIGNIN), improv = bluetooth, hotspot = spot,
        signinTip = true,
    )

    private fun save(name: String) {
        Mockup.idle()
        Mockup.layout(s, w, h)
        each(name, s)
    }

    private fun show(name: String, m: SetupOverlay.Model) { s.render(m); watch(); save(name) }

    private val around = Networks(listOf(WifiNetwork("Harbour", -48, true, "WPA2"), WifiNetwork("Harbour Guest", -52, false, "NO"), WifiNetwork("Lighthouse", -61, true, "WPA2/WPA3"),
        WifiNetwork("Dockside", -70, true, "WPA2"), WifiNetwork("Sail Loft and Boat Yard 5 GHz", -74, true, "WPA2"), WifiNetwork("Gull's Rest", -81, true, "WPA2 EAP")))

    private fun words(key: String, vararg args: Pair<String, Any?>) = dev.glassworks.i18n.Catalog("onboarding")(key, *args)

    /** The Wi-Fi step where the panel joins a network by itself: every scene of it. */
    fun wifiHere() {
        fun m(networks: Networks? = around, installer: InstallerWifi? = null, spot: HotspotStep.Card? = this.spot) =
            at(SetupFlow.WIFI, wifi = offline, haUrl = null).copy(networks = networks, installer = installer, hotspot = spot)
        fun mine(phase: InstallerWifi.Phase, why: String? = null) = InstallerWifi("Harbour", phase, why, via = dev.glassworks.provisioning.ImprovDone.Via.PANEL)
        show("02a-wifi-looking", m(Networks(looking = true)))
        show("02b-wifi-none", m(Networks()))
        show("02c-wifi-off", m(Networks(off = true)))
        show("02d-wifi-list", m())
        SetupEyes.tap(s, words("onboarding.more"))
        save("02e-wifi-other-ways")
        SetupEyes.tap(s, words("onboarding.close"))
        SetupEyes.tap(s, words("onboarding.wifi.more_networks"))
        save("02f-wifi-more")
        SetupEyes.tap(s, "Gull's Rest")
        save("02g-wifi-user-name")
        check(s.back())
        SetupEyes.tap(s, "Harbour")
        save("02h-wifi-password")
        SetupEyes.views(s).filterIsInstance<android.widget.EditText>().first { it.isShown }.setText("harbour-lights")
        show("02i-wifi-join", m(installer = mine(InstallerWifi.Phase.CONNECTING)))
        show("02j-wifi-wrong", m(installer = mine(InstallerWifi.Phase.FAILED, WifiProvisioner.WRONG_PASSWORD)))
        show("02k-wifi-far", m(installer = mine(InstallerWifi.Phase.FAILED, WifiProvisioner.TIMED_OUT)))
        show("02l-wifi-failed", m(installer = mine(InstallerWifi.Phase.FAILED, WifiProvisioner.NOT_RECORDED)))
        SetupEyes.tap(s, words("onboarding.wifi.other"))
        val asks = HotspotStep.card(SetupHotspot.View.Off(null, null), HotspotPermission.Step.Explain("android.permission.NEARBY_WIFI_DEVICES", words("onboarding.permission.nearby.explain")), null)
        show("02m-wifi-list-again", m(spot = asks))
        SetupEyes.tap(s, words("onboarding.wifi.phone"))
        save("02n-wifi-phone-permission")
        check(s.back())
    }

    private val homes = listOf(HaDiscovery.Found("Harbour House", "http://homeassistant.local:8123"), HaDiscovery.Found("Boat House", "http://192.0.2.40:8123"))

    /** Looking for Home Assistant, what to do when there's none, and more than one of it. */
    fun find() {
        val m = at(SetupFlow.SIGNIN, wifi = online.copy(ssid = "Harbour"), haUrl = null)
        fun later(ms: Long) = org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMillis(ms))
        show("03-find", m)
        later(SetupTimes.FIND_STILL_MS)
        show("03b-find-still", m)
        later(SetupTimes.FIND_NOTHING_MS)
        show("03c-find-nothing", m)
        SetupEyes.tap(s, words("onboarding.find.type"))
        save("03d-find-address")
        reasons()
        check(s.back())
        show("03f-find-which", at(SetupFlow.SIGNIN).copy(homes = homes))
    }

    /** The only one there is. */
    fun found() = show("04-found", at(SetupFlow.SIGNIN).copy(homes = homes.take(1)))

    /** The address that was typed, and each reason it can have for not being the one. [find] goes on from here. */
    private fun reasons() {
        SetupEyes.views(s).filterIsInstance<android.widget.EditText>().first { it.isShown }.setText("homeassistant.local")
        SetupEyes.tap(s, words("onboarding.find.connect"))
        save("03g-find-connecting")
        s.manualResult(words("onboarding.address.none"))
        save("03e-find-none")
        for (why in NoHome.values()) {
            s.manualResult(why.text)
            save("03e-find-${why.name.lowercase()}")
        }
    }

    fun approval() {
        // Use the same home and the same point in the instructions as the original 07-add capture.
        s.render(at(SetupFlow.SIGNIN).copy(homeChosen = true))
        s.greet("Alex Rivera", light)
        val steps = at(SetupFlow.HA)
        s.render(steps)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_800))
        Mockup.layout(s, w, h)
        Mockup.idle()
        save("steps")
        show("different", steps.copy(differentEntry = "Garden light"))
        show("working", steps.copy(adding = true))
        show("added", at(SetupFlow.PANES))
    }

    fun all() {
        show("01-wifi", at(SetupFlow.WIFI, wifi = offline, haUrl = null))
        show("02-wifi-joining", at(SetupFlow.WIFI, wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTING, "Maple Street"), haUrl = null))
        wifiHere()
        find()
        found()
        SetupEyes.tap(s, words("onboarding.found.go"))
        save("05-signin")
        for ((n, did) in listOf("05b-signin-phone" to SignInServer.Phone.OPENED, "05c-signin-expired" to SignInServer.Phone.RAN_OUT, "05d-signin-failed" to SignInServer.Phone.FAILED))
            show(n, at(SetupFlow.SIGNIN).copy(phone = SetupSignals.PhoneSignIn(did, android.os.SystemClock.elapsedRealtime())))
        show("05e-signin-moved", at(SetupFlow.SIGNIN).copy(signinMoved = true))
        s.page = { SetupOverlay.PageState.STUCK }
        show("05f-signin-no-answer", at(SetupFlow.SIGNIN).copy(homes = homes.take(1)))
        s.page = { SetupOverlay.PageState.READY }
        s.render(at(SetupFlow.SIGNIN))
        // Signed in: the second plate lands, and it says hi until its time is over.
        s.greet("Alex Rivera", light)
        watch()
        s.render(at(SetupFlow.HA))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_800))
        Mockup.layout(s, w, h)
        each("06-hello", s)
        Mockup.idle()
        save("07-add")
        show("08-panes", at(SetupFlow.PANES))
        check(answer.apply(booleanArrayOf(true, true, true, false, true, true, true)) == null) { "the panes applied" }
        show("09-camera", at("camera"))
        show("10-radio", at("radio"))
        show("10b-shards", at(ShardsStep.ID))
        SetupEyes.tap(s, "Aquarium")
        save("10c-shards-picked")
        show("11-device", at(ThisDeviceStep.ID))
        show("12-engine", at("dashboard"))
        SetupEyes.tap(s, words("onboarding.continue"))
        save("13-dashboard")
        s.finish(holdMs = 60_000) {}
        save("14-opening")
    }

    /** Its Wi-Fi went after the sign-in, and its own network is up for a phone: a small line says how long. In the home's light. */
    fun ownNetwork() {
        val on = SetupHotspot.View.On(HotspotNetwork("Glassworks_Example", "example-pass"), 9 * 60_000L, asked = true)
        show("15-own-network", at(SetupFlow.WIFI, wifi = offline).copy(hotspot = HotspotStep.card(on, HotspotPermission.Step.Ready, null)))
    }

    companion object {
        /** How many scenes [all] has. */
        const val COUNT = 51
    }
}
