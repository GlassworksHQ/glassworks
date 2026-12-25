package dev.glassworks.setup

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.ViewGroup
import dev.glassworks.PanelExtensions
import dev.glassworks.camera.CameraDefinition
import dev.glassworks.frame.Frame
import dev.glassworks.improv.ImprovState
import dev.glassworks.pane.PaneChoice
import dev.glassworks.radio.FixedReadout
import dev.glassworks.radio.RadioMode
import dev.glassworks.radio.radioDefinition
import dev.glassworks.s1.PanePrefs
import dev.glassworks.s1.frame.TestFrames
import dev.glassworks.ui.Mockup
import dev.glassworks.ui.SetupLight
import dev.glassworks.update.SilentUpdates
import dev.glassworks.update.SilentUpdatesStep
import java.io.File
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Every scene of the panel's setup (#1878), from "Let's get you online" to the dashboard, in each shape it has a layout
 * for. Made-up home and names. Skipped unless asked:
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*SetupScenesMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SetupScenesMockups {
    private val online = WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTED, "Maple Street")
    private val offline = WifiSetupStatus.Snapshot(WifiSetupStatus.State.NOT_CONNECTED)
    private val light = SetupLight.of("#fbbf6b", "#2dd4bf")

    @Before fun ready() {
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", Mockup.dir != null)
        Mockup.interFromSources()
    }

    @After fun reset() { RuntimeEnvironment.setFontScale(1f); SetupLight.now = SetupLight.BRAND }

    private inner class Set(val w: Int, val h: Int, val prefix: String, frame: (Context) -> Frame) {
        private val a = Mockup.activity()
        private val f = frame(a)
        private val camera = CameraDefinition(PanePrefs(a).paneFile("camera"), granted = { false }).apply { switch.on = true }
        private val radio = radioDefinition(a, FixedReadout(null, mode = RadioMode.OFF, haBase = "http://homeassistant.local:8123", panelIp = "192.0.2.10"))
        private val panes = listOf(
            SetupPane(PaneChoice("Voice", "Assist and timers", on = { true }, apply = { null }, icon = "mdi:microphone"), emptyList()),
            SetupPane(PaneChoice("Music", "Play on this panel", on = { true }, apply = { null }, icon = "mdi:music"), emptyList()),
            SetupPane(PaneChoice("Bluetooth proxy", "For BLE sensors", on = { false }, apply = { null }, icon = "mdi:bluetooth"), emptyList()),
            SetupPane(camera.setupChoice!!, camera.setupSteps, "camera"),
            SetupPane(radio.setupChoice, radio.setupSteps, "radio"),
        )
        private val dashboards = DashboardStep({ DashboardChoices("vitro", listOf("Home", "Kitchen", "Energy"), "Home", mapOf("Home" to 0)) }, { false }, {}) { _, _ -> null }
        private val updates = SilentUpdatesStep({ SilentUpdates.UnknownAppsOff }, { false }, {})
        private val device = ThisDeviceStep({ ThisDeviceStep.Grants(home = true, admin = false) }, { false }, {}, { true }, { true }, updates)
        private val shards = ShardsInSetup({ listOf(PanelExtensions.Offer("photos", "Photos", "", emptyList()), PanelExtensions.Offer("intercom", "Intercom", "", emptyList())) }, { _, _ -> })
        private val own = listOf(ShardsStep(shards, { false }, {}), device, dashboards)
        val s = SetupOverlay(a, f, panes, own, shards = shards).also { a.setContentView(it, ViewGroup.LayoutParams(-1, -1)) }
        private val flow = SetupFlow.ids(true, listOf("camera", "radio"), own.map { it.id })
        private val bluetooth = WifiStep.improv(ImprovFacts(running = true, advertising = true, state = ImprovState.AUTHORIZATION_REQUIRED))
        private val spot = HotspotStep.card(SetupHotspot.View.Off(null, null), HotspotPermission.Step.Ready, null)

        fun at(step: String, wifi: WifiSetupStatus.Snapshot = online, haUrl: String? = "http://homeassistant.local:8123") = SetupOverlay.Model(
            step = step, done = flow.takeWhile { it != step }.toSet(), wifi = wifi, haUrl = haUrl, haSource = "mdns",
            panelIp = "192.0.2.10", signedIn = flow.indexOf(step) > flow.indexOf(SetupFlow.SIGNIN), improv = bluetooth, hotspot = spot,
        )

        fun save(name: String) { Mockup.idle(); Mockup.save("$prefix-$name", s, w, h) }
        fun show(name: String, m: SetupOverlay.Model) { s.render(m); save(name) }

        fun all() {
            show("01-wifi", at(SetupFlow.WIFI, wifi = offline, haUrl = null))
            show("02-wifi-joining", at(SetupFlow.WIFI, wifi = WifiSetupStatus.Snapshot(WifiSetupStatus.State.CONNECTING, "Maple Street"), haUrl = null))
            show("03-find", at(SetupFlow.SIGNIN, haUrl = null))
            show("04-found", at(SetupFlow.SIGNIN))
            SetupEyes.tap(s, "That's my home")
            save("05-signin")
            // Signed in: the second plate lands, and it says hi until its time is over.
            s.greet("Alex Rivera", light)
            s.render(at(SetupFlow.HA))
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1_800))
            Mockup.save("$prefix-06-hello", s, w, h)
            Mockup.idle()
            save("07-add")
            show("08-panes", at(SetupFlow.PANES))
            show("09-camera", at("camera"))
            show("10-radio", at("radio"))
            show("10b-shards", at(ShardsStep.ID))
            SetupEyes.tap(s, "Photos")
            save("10c-shards-picked")
            show("11-device", at(ThisDeviceStep.ID))
            show("12-engine", at("dashboard"))
            SetupEyes.tap(s, "Continue")
            save("13-dashboard")
            s.finish(holdMs = 60_000) {}
            save("14-opening")
        }
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi") fun s1() = Set(1440, 720, "s1") { TestFrames.s1() }.all()
    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") fun tablet() = Set(1280, 800, "1280x800") { TestFrames.tablet(it) }.all()
    @Test @Config(qualifiers = "w1024dp-h600dp-land-mdpi") fun small() = Set(1024, 600, "1024x600") { TestFrames.tablet(it) }.all()
    @Test @Config(qualifiers = "w480dp-h480dp-land-mdpi") fun square480() = Set(480, 480, "480x480") { TestFrames.tablet(it) }.all()
    @Test @Config(qualifiers = "w480dp-h480dp-land-hdpi") fun square720() = Set(720, 720, "720x720") { TestFrames.tablet(it) }.all()
    @Test @Config(qualifiers = Mockup.PORTRAIT) fun nspanel() = Set(750, 1334, "750x1334") { TestFrames.tablet(it) }.all()
    @Test @Config(qualifiers = "w360dp-h800dp-port-xhdpi") fun phone() = Set(720, 1600, "phone") { TestFrames.phone(it) }.all()
    @Test @Config(qualifiers = "w800dp-h1280dp-port-mdpi") fun tabletUpright() = Set(800, 1280, "800x1280") { TestFrames.tablet(it) }.all()

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi") fun s1Large() { RuntimeEnvironment.setFontScale(2f); Set(1440, 720, "s1-200") { TestFrames.s1() }.all() }
    @Test @Config(qualifiers = "w360dp-h800dp-port-xhdpi") fun phoneLarge() { RuntimeEnvironment.setFontScale(2f); Set(720, 1600, "phone-200") { TestFrames.phone(it) }.all() }

    /** The last plate on its way to being the dashboard: the stage alone, stopped at each moment. */
    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun unfolding() {
        val shot = Mockup.dir!!.let { File(it, "page.png") }.takeIf { it.exists() }?.let { android.graphics.BitmapFactory.decodeFile(it.path) }
        val a = Mockup.activity()
        val stage = SetupStage(a)
        val sky = SetupSky(a.resources.displayMetrics.density)
        a.setContentView(android.widget.FrameLayout(a).apply { background = sky; addView(stage, ViewGroup.LayoutParams(-1, -1)) })
        Mockup.idle()
        light?.let { stage.turnTo(it); sky.turnTo(it); sky.mix = 1f }
        stage.place(1440 * 0.2514f - 60 * 3.066f, 720 * 0.478f - 60 * 3.066f, 3.066f)
        stage.tiles(5)
        stage.show(3, land = false)
        stage.turnOn(booleanArrayOf(true, true, false, true, true), land = false)
        Mockup.layout(stage)
        for (ms in listOf(0f, 200f, 400f, 550f, 700f, 850f, 1_060f)) {
            stage.previewUnfold(shot, ms)
            Mockup.layout(stage)
            val b = Bitmap.createBitmap(1440, 720, Bitmap.Config.ARGB_8888)
            val c = Canvas(b)
            sky.setBounds(0, 0, 1440, 720)
            sky.draw(c)
            stage.draw(c)
            File(Mockup.dir!!, "unfold-${ms.toInt().toString().padStart(4, '0')}.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
