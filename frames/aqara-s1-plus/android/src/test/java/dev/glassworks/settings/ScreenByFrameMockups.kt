package dev.glassworks.settings

import dev.glassworks.s1.frame.TestFrames
import android.app.Application
import android.app.KeyguardManager
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.hardware.Sensor
import android.hardware.SensorManager
import dev.glassworks.frame.Frame
import dev.glassworks.frame.GenericAndroid
import dev.glassworks.manage.ManageFixture
import dev.glassworks.pane.BLUEPRINTS
import dev.glassworks.pane.Blueprint
import dev.glassworks.pane.BlueprintAccess
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.blueprintCard
import dev.glassworks.testing.RepoFiles
import dev.glassworks.platform.AppBuild
import dev.glassworks.screen.AmbientLight
import dev.glassworks.screen.ProximityPresence
import dev.glassworks.screen.ScreenHistory
import dev.glassworks.screen.ScreenHistory.Did
import dev.glassworks.screen.ScreenReason
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowBuild
import org.robolectric.shadows.ShadowSensor
import dev.glassworks.s1.KioskApp
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.HaTokenClient
import dev.glassworks.auth.HttpPoster
import dev.glassworks.auth.SignInServer
import dev.glassworks.s1.frame.AqaraS1Plus
import dev.glassworks.s1.manage.S1Manage
import dev.glassworks.ui.Mockup
import java.io.File
import org.junit.Rule
import dev.glassworks.ui.LightInPlace

/**
 * The Screen page on each frame (#471), on the panel and on the Manage page, from the real settings model:
 * the S1 (its VI5300 and light sensor), a Pixel Tablet (a light sensor and a camera, no proximity sensor),
 * a bare tablet (neither) and the lululemon Mirror (portrait, no touch; a camera, sensors unknown, drawn
 * without). Each page also scrolled to its Blueprints card (`-end`): Panel night mode (#473), for an administrator. A Pixel
 * Tablet with a PIN at its own size (`tablet-pin`, #522): the screen-lock note, as a fresh panel has it (always on) and with
 * a timeout (`-timeout`). Skipped unless asked:
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*ScreenByFrameMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "w960dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenByFrameMockups {
    @get:Rule val light = LightInPlace()
    private val app = RuntimeEnvironment.getApplication()

    @Before fun fonts() {
        Mockup.interFromSources()
        KioskPrefs(app).urlSetting = "http://homeassistant.local:8123/lovelace/panel"
    }

    private fun sensor(type: Int, name: String) {
        val s = ShadowSensor.newInstance(type)
        shadowOf(s).setName(name)
        shadowOf(app.getSystemService(SensorManager::class.java)).addSensor(s)
    }

    /** The frame's settings app opens, as on a real device, so the Manage page shows its link. */
    private fun settingsApp(frame: Frame) {
        val info = ResolveInfo().apply { activityInfo = ActivityInfo().apply { packageName = "com.example.settings"; name = "Settings" } }
        frame.systemSettingsIntents().forEach { shadowOf(app.packageManager).addResolveInfoForIntent(it, info) }
    }

    private fun features(vararg f: String) = f.forEach { shadowOf(app.packageManager).setSystemFeature(it, true) }

    private fun tablet(model: String) {
        ShadowBuild.setManufacturer("Google")
        ShadowBuild.setModel(model)
    }

    /** The app's real blueprint list, for an administrator whose Home Assistant has none of them yet. */
    private fun card(id: String): SettingsItem.Blueprints? {
        val list = Blueprint.parse(File(RepoFiles.root, "core/src/main/assets/${Blueprint.ASSET}").readText()).filter { it.pane == id }
        if (list.isEmpty()) return null
        val ha = "http://homeassistant.local:8123"
        return SettingsItem.Blueprints(list, { s -> blueprintCard(list, s, BlueprintAccess.Admin(emptyList()), ha, "v0.5.0") }, {})
    }

    private fun generic(): GenericAndroid = GenericAndroid(app, presence = ProximityPresence("test"), light = AmbientLight("test"))

    private fun shoot(name: String, frame: Frame, w: Int, h: Int, did: List<Pair<Long, Pair<Did, ScreenReason>>> = emptyList(), at: String? = null) {
        settingsApp(frame)
        val runtime = KioskApp.runtime(frame, build = AppBuild("1.0.0", 10000, debug = false))
        val prefs = KioskPrefs(app)
        if (frame.sleepMode == dev.glassworks.frame.SleepMode.BACKLIGHT_OFF) {
            runtime.screen.start(app)
            runtime.screen.setManualBrightness(0.05f)
        }
        val model = S1Settings.model(runtime, prefs, runtime.paneDefinitions(app), deviceSettings = true, fullScreen = {}, blueprints = ::card, context = app)
        val o = Mockup.show(KioskSettingsOverlay(Mockup.activity()))
        o.show(model)
        o.previewSection("screen")
        Mockup.idle()
        Mockup.save("screen-$name", o, w, h)
        Mockup.layout(o, w, h)
        o.previewScrollTo(Mockup.label(o, BLUEPRINTS))
        Mockup.idle()
        Mockup.save("screen-$name-end", o, w, h)
        if (at != null) {
            o.previewScrollTo(Mockup.label(o, at), alignBottom = false)
            Mockup.idle()
            Mockup.save("screen-$name-at", o, w, h)
        }
        val tokens = HaTokenClient(object : HttpPoster {
            override fun postForm(url: String, body: String) = 0 to ""
            override fun get(url: String, maxBytes: Int) = 0 to ""
        })
        val m = S1Manage(app, runtime, SignInServer(0, { null }, tokens, { _, _ -> }), tokens, prefs)
        // The app's assets aren't on Robolectric's class path, so S1Manage's own blueprint list is empty here: the
        // panel's model, with the card, stands in for its sections.
        val f = ManageFixture()
        val history = did.map { (ago, what) -> ScreenHistory.Entry(what.first, what.second.why, f.now - ago * 60_000, what.second.seconds) }
        f.statusFn = { m.status().copy(sections = model.sections, screenDid = history) }
        val browser = f.Browser().also { it.signInWithHa() }
        File(Mockup.dir!!, "manage").mkdirs()
        File(Mockup.dir!!, "manage/screen-$name.html").writeBytes(browser.get("/screen").body)
        runtime.screen.stop()
    }

    @Test fun s1() {
        assumeTrue(Mockup.dir != null)
        sensor(Sensor.TYPE_PROXIMITY, "vi5300 Proximity Sensor")
        sensor(Sensor.TYPE_LIGHT, "mk6212 Ambient Light Sensor")
        features(PackageManager.FEATURE_MICROPHONE, PackageManager.FEATURE_AUDIO_OUTPUT, PackageManager.FEATURE_BLUETOOTH_LE)
        shoot("s1", AqaraS1Plus(), Mockup.W, Mockup.H)
    }

    @Test fun s1ManualBrightness() {
        assumeTrue(Mockup.dir != null)
        sensor(Sensor.TYPE_PROXIMITY, "vi5300 Proximity Sensor")
        sensor(Sensor.TYPE_LIGHT, "mk6212 Ambient Light Sensor")
        features(PackageManager.FEATURE_MICROPHONE, PackageManager.FEATURE_AUDIO_OUTPUT, PackageManager.FEATURE_BLUETOOTH_LE)
        KioskPrefs(app).apply { autoBrightness = false; manualBrightness = 0.65f }
        shoot("s1-manual-brightness", AqaraS1Plus(), Mockup.W, Mockup.H)
    }

    /** Sleep mode (#5399): each choice, and Dim down at its lowest step. */
    @Test fun s1SleepModes() {
        assumeTrue(Mockup.dir != null)
        sensor(Sensor.TYPE_PROXIMITY, "vi5300 Proximity Sensor")
        sensor(Sensor.TYPE_LIGHT, "mk6212 Ambient Light Sensor")
        features(PackageManager.FEATURE_MICROPHONE, PackageManager.FEATURE_AUDIO_OUTPUT, PackageManager.FEATURE_BLUETOOTH_LE)
        val prefs = KioskPrefs(app)
        for ((name, mode, level) in listOf(Triple("none", "always", 0.05f), Triple("off", "presence", 0.05f), Triple("dim", "dim", 0.05f), Triple("dim-black", "dim", 0f))) {
            prefs.screenMode = mode
            prefs.dimBrightness = level
            shoot("s1-sleep-$name", AqaraS1Plus(), Mockup.W, Mockup.H)
        }
    }

    /** *Screen history* (#5421) on the Manage page: on Off, on Dim, and what did not change the screen. Minutes ago. */
    @Test fun s1ScreenHistory() {
        assumeTrue(Mockup.dir != null)
        sensor(Sensor.TYPE_PROXIMITY, "vi5300 Proximity Sensor")
        sensor(Sensor.TYPE_LIGHT, "mk6212 Ambient Light Sensor")
        val prefs = KioskPrefs(app)
        val idle = ScreenReason.idle(120)
        prefs.screenMode = "presence"
        shoot("s1-history-off", AqaraS1Plus(), Mockup.W, Mockup.H, listOf(
            3L to (Did.ON to ScreenReason.APPROACH), 31L to (Did.OFF to idle), 33L to (Did.STAYED to ScreenReason.NOTIFICATION),
            40L to (Did.ON to ScreenReason.NOTIFICATION), 55L to (Did.OFF to idle), 57L to (Did.ON to ScreenReason.TIMER),
            90L to (Did.OFF to ScreenReason.HOME_ASSISTANT), 92L to (Did.ON to ScreenReason.HOME_ASSISTANT),
            1_500L to (Did.OFF to idle), 1_502L to (Did.ON to ScreenReason.TOUCH)))
        prefs.screenMode = "dim"
        shoot("s1-history-dim", AqaraS1Plus(), Mockup.W, Mockup.H, listOf(
            3L to (Did.BRIGHT to ScreenReason.APPROACH), 31L to (Did.DIMMED to idle), 33L to (Did.STAYED to ScreenReason.VOICE),
            39L to (Did.BRIGHT to ScreenReason.VOICE), 70L to (Did.DIMMED to idle), 72L to (Did.ON to ScreenReason.POWER),
            1_500L to (Did.OFF to ScreenReason.POWER)))
        prefs.screenMode = "always"
        shoot("s1-history-refused", AqaraS1Plus(), Mockup.W, Mockup.H, listOf(
            3L to (Did.ON to ScreenReason.HOME_ASSISTANT), 17L to (Did.REFUSED to ScreenReason.APPROACH),
            95L to (Did.REFUSED to ScreenReason.SHARD), 1_500L to (Did.OFF to ScreenReason.HOME_ASSISTANT)))
        shoot("s1-history-none", AqaraS1Plus(), Mockup.W, Mockup.H)
    }

    @Test fun pixelTablet() {
        assumeTrue(Mockup.dir != null)
        tablet("Pixel Tablet")
        sensor(Sensor.TYPE_LIGHT, "Ambient Light")
        features(PackageManager.FEATURE_MICROPHONE, PackageManager.FEATURE_AUDIO_OUTPUT, PackageManager.FEATURE_BLUETOOTH_LE, PackageManager.FEATURE_CAMERA_ANY)
        shoot("generic", generic(), Mockup.W, Mockup.H)
    }

    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun pixelTabletWithAPin() {
        assumeTrue(Mockup.dir != null)
        tablet("Pixel Tablet")
        sensor(Sensor.TYPE_LIGHT, "Ambient Light")
        features(PackageManager.FEATURE_MICROPHONE, PackageManager.FEATURE_AUDIO_OUTPUT, PackageManager.FEATURE_BLUETOOTH_LE, PackageManager.FEATURE_CAMERA_ANY)
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        shoot("tablet-pin", generic(), 1280, 800)
        KioskPrefs(app).apply { screenMode = "presence"; idleOffSec = 120 }
        shoot("tablet-pin-timeout", generic(), 1280, 800)
    }

    /** Auto brightness, with the most it may make of the screen under it: a small square and a tablet, on and off. */
    private fun maxAuto(name: String, w: Int, h: Int) {
        assumeTrue(Mockup.dir != null)
        tablet("Tablet")
        sensor(Sensor.TYPE_LIGHT, "Ambient Light")
        val auto = CoreSettings.AUTO_BRIGHTNESS_TITLE
        KioskPrefs(app).maxBrightness = 0.6f
        shoot("max-auto-$name", generic(), w, h, at = auto)
        KioskPrefs(app).autoBrightness = false
        shoot("max-auto-$name-off", generic(), w, h, at = auto)
    }

    @Test @Config(qualifiers = "w480dp-h480dp-mdpi") fun maxAutoSquare() = maxAuto("square", 480, 480)
    @Test @Config(qualifiers = "w1280dp-h800dp-land-mdpi") fun maxAutoTablet() = maxAuto("tablet", 1280, 800)

    @Test fun bareTablet() {
        assumeTrue(Mockup.dir != null)
        tablet("Tablet")
        features(PackageManager.FEATURE_AUDIO_OUTPUT)
        shoot("generic-bare", generic(), Mockup.W, Mockup.H)
    }

    @Test @Config(qualifiers = "w480dp-h960dp-port-hdpi")
    fun mirror() {
        assumeTrue(Mockup.dir != null)
        features(PackageManager.FEATURE_MICROPHONE, PackageManager.FEATURE_AUDIO_OUTPUT, PackageManager.FEATURE_CAMERA_ANY)
        shoot("mirror", TestFrames.mirror(app, ProximityPresence("test"), AmbientLight("test")), Mockup.H, Mockup.W)
        for ((name, mode) in listOf("off" to "presence", "dim" to "dim")) {
            KioskPrefs(app).screenMode = mode
            shoot("mirror-sleep-$name", TestFrames.mirror(app, ProximityPresence("test"), AmbientLight("test")), Mockup.H, Mockup.W)
        }
    }
}
