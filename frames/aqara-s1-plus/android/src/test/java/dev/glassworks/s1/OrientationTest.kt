package dev.glassworks.s1

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import dev.glassworks.KioskPrefs
import dev.glassworks.MainActivity
import dev.glassworks.device.PanelDevice
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.EntityCategory
import dev.glassworks.esphome.ProtoMessage
import dev.glassworks.esphome.ProtoWriter
import dev.glassworks.esphome.SelectEntity
import dev.glassworks.frame.Orientation
import dev.glassworks.platform.AppBuild
import dev.glassworks.screen.ScreenRotation
import dev.glassworks.settings.CoreSettings
import dev.glassworks.settings.S1Settings
import dev.glassworks.testing.RepoFiles
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild
import dev.glassworks.engine.gecko.GeckoPinHarness
import dev.glassworks.engine.gecko.GeckoShadows
import dev.glassworks.glassworksRuntime

/**
 * MainActivity takes its orientation from the frame when it starts. The S1 stays exactly as it was: landscape either way
 * up, as its manifest asks. A device with a frame stands as its frame says. Any other turns as Android says, so a
 * tablet whose screen is portrait at rotation 0 isn't held portrait.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    application = KioskApp::class,
    instrumentedPackages = ["org.mozilla.geckoview"],
    shadows = [
        GeckoShadows.ShadowRuntime::class, GeckoShadows.ShadowExtensionController::class,
        GeckoShadows.ShadowSessionController::class, GeckoShadows.ShadowSession::class, GeckoShadows.ShadowView::class,
    ],
)
class OrientationTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @After fun tearDown() = ShadowBuild.reset()

    private fun requested(): Int = GeckoPinHarness().use { it.activity.requestedOrientation }

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun theS1StaysLandscapeEitherWayUpAsItsManifestAsks() {
        ShadowBuild.setHardware("sun50iw10p1")
        val manifest = RepoFiles.file("frames/aqara-s1-plus/android/src/main/AndroidManifest.xml").readText()
        val main = manifest.substringAfter("android:name=\"sh.edm.s1kiosk.MainActivity\"").substringBefore(">")
        assertTrue("the manifest, unchanged: $main", "android:screenOrientation=\"sensorLandscape\"" in main)
        assertEquals("the S1's frame", "aqara-s1-plus", app.glassworksRuntime.frame.board)
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, requested())
    }

    /** Robolectric's screen is a phone's, portrait at rotation 0, as the Pixel Tablet's 1600x2560 is. On its dock it's landscape. */
    @Test @Config(qualifiers = "w800dp-h1280dp-port-xhdpi")
    fun aPixelTabletIsLandscapeThoughItsScreenIsPortraitAtRotation0() {
        ShadowBuild.setManufacturer("Google")
        ShadowBuild.setModel("Pixel Tablet")
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, requested())
    }

    @Test @Config(qualifiers = "w800dp-h1280dp-port-xhdpi")
    fun anUnknownTabletTurnsWithAutoRotateOrThePersonsChoice() {
        ShadowBuild.setManufacturer("Example")
        ShadowBuild.setModel("Example Tab 10")
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_FULL_USER, requested())
    }

    /**
     * The Mirror's model alone ("MSM8916 for arm64", which other MSM8916 devices share) isn't a frame: the device turns
     * as Android says. A real Mirror carries its frame's mark and asks for portrait itself (#686, the generic app's
     * MirrorOrientationTest).
     */
    @Test @Config(qualifiers = "w540dp-h960dp-port-xhdpi")
    fun theMirrorsModelAloneStandsAsItsAndroidDoes() {
        ShadowBuild.setModel("MSM8916 for arm64")
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_FULL_USER, requested())
    }

    /**
     * Both apps' manifests take a turn as a config change, so the activity and its page stay. Robolectric's package
     * manager reads no manifest attributes here: the test gives it the ones it checked.
     */
    @Test @Config(qualifiers = "w800dp-h1280dp-port-xhdpi")
    fun aTabletTurnsWithoutLosingItsActivityOrItsPage() {
        val turn = mapOf(
            "orientation" to ActivityInfo.CONFIG_ORIENTATION, "screenSize" to ActivityInfo.CONFIG_SCREEN_SIZE,
            "screenLayout" to ActivityInfo.CONFIG_SCREEN_LAYOUT, "smallestScreenSize" to ActivityInfo.CONFIG_SMALLEST_SCREEN_SIZE,
        )
        for (path in listOf("frames/aqara-s1-plus/android/src/main/AndroidManifest.xml", "frames/generic-android/android/src/main/AndroidManifest.xml")) {
            val main = RepoFiles.file(path).readText().split("<activity").first { "MainActivity\"" in it.substringBefore(">") }.substringBefore(">")
            val handled = main.substringAfter("android:configChanges=\"").substringBefore("\"").split("|")
            assertTrue("$path: $handled", handled.containsAll(turn.keys))
        }
        GeckoPinHarness().use { h ->
            val info = app.packageManager.getActivityInfo(h.activity.componentName, 0)
            shadowOf(app.packageManager).addOrUpdateActivity(info.apply { configChanges = turn.values.reduce(Int::or) })
            val before = h.activity
            val sessions = GeckoShadows.sessions.toList()
            val events = h.eventsDuring {
                RuntimeEnvironment.setQualifiers("w1280dp-h800dp-land-xhdpi")
                h.controller.configurationChange(app.resources.configuration)
            }
            assertSame("not recreated", before, h.activity)
            assertFalse(h.activity.isFinishing)
            assertEquals(Configuration.ORIENTATION_LANDSCAPE, h.activity.resources.configuration.orientation)
            assertEquals("the same page", sessions, GeckoShadows.sessions.toList())
            assertTrue("no page closed or reloaded: $events", events.none { it.endsWith(".close") || it.endsWith(".open") || ".load " in it || it.endsWith(".reload") })
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_FULL_USER, h.activity.requestedOrientation)
        }
    }

    @Test fun screenRotationOverridesEveryFrameOrientation() {
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, MainActivity.screenOrientation(Orientation.LANDSCAPE, ScreenRotation.DEFAULT))
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_FULL_USER, MainActivity.screenOrientation(Orientation.ANY, ScreenRotation.DEFAULT))
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, MainActivity.screenOrientation(Orientation.PORTRAIT_FIXED, ScreenRotation.DEFAULT))

        for (frameOrientation in Orientation.entries) {
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR, MainActivity.screenOrientation(frameOrientation, ScreenRotation.AUTO, autoRotate = true))
            assertEquals(MainActivity.screenOrientation(frameOrientation), MainActivity.screenOrientation(frameOrientation, ScreenRotation.AUTO, autoRotate = false))
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, MainActivity.screenOrientation(frameOrientation, ScreenRotation.LANDSCAPE))
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE, MainActivity.screenOrientation(frameOrientation, ScreenRotation.LANDSCAPE_FLIPPED))
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, MainActivity.screenOrientation(frameOrientation, ScreenRotation.PORTRAIT))
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT, MainActivity.screenOrientation(frameOrientation, ScreenRotation.PORTRAIT_FLIPPED))
        }
    }

    @Test fun screenRotationParsesIdsLabelsAndFallsBackToDefault() {
        assertEquals(ScreenRotation.DEFAULT, ScreenRotation.of(null))
        assertEquals(ScreenRotation.DEFAULT, ScreenRotation.of("nonsense"))
        for (r in ScreenRotation.entries) {
            assertEquals(r, ScreenRotation.of(r.id))
            assertEquals(r, ScreenRotation.fromLabel(r.label))
            assertEquals(r, ScreenRotation.parse(r.id))
            assertEquals(r, ScreenRotation.parse(r.label))
            assertEquals(r, ScreenRotation.parse(r.label.uppercase()))
        }
        assertEquals(null, ScreenRotation.fromLabel("Upside down"))
        assertEquals(null, ScreenRotation.parse("  "))
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun savedRotationAppliesAtColdStartAndChangesLiveWithoutReload() {
        ShadowBuild.setHardware("sun50iw10p1")
        val prefs = KioskPrefs(app)
        prefs.screenRotation = ScreenRotation.PORTRAIT
        GeckoPinHarness().use { h ->
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, h.activity.requestedOrientation)

            // Live change through Screen settings (S1Settings → commandSink → applyIntent) updates orientation without reloading Gecko.
            val runtime = app.glassworksRuntime
            val screen = S1Settings.model(runtime, prefs, runtime.paneDefinitions(app), deviceSettings = false, fullScreen = {}, context = app)
                .sections.single { it.id == CoreSettings.SCREEN }
            val row = screen.items.filterIsInstance<dev.glassworks.pane.SettingsItem.Choice>().single { it.title == CoreSettings.ROTATION_TITLE }
            assertEquals("portrait", row.value())
            val events = h.eventsDuring {
                var problem: String? = "unset"
                row.save("landscape_flipped") { problem = it }
                assertEquals(null, problem)
            }
            assertEquals(ScreenRotation.LANDSCAPE_FLIPPED, prefs.screenRotation)
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE, h.activity.requestedOrientation)
            assertTrue("no page closed or reloaded: $events", events.none { it.endsWith(".close") || it.endsWith(".open") || ".load " in it || it.endsWith(".reload") })

            // Back to Default restores the frame's orientation (S1's sensorLandscape).
            row.save("default") {}
            assertEquals(ScreenRotation.DEFAULT, prefs.screenRotation)
            assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, h.activity.requestedOrientation)
        }
    }

    @Test @Config(qualifiers = "w800dp-h1280dp-port-xhdpi")
    fun aPixelTabletCanOverrideLandscapeToPortrait() {
        ShadowBuild.setManufacturer("Google")
        ShadowBuild.setModel("Pixel Tablet")
        KioskPrefs(app).screenRotation = ScreenRotation.PORTRAIT_FLIPPED
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT, requested())
    }

    @Test @Config(qualifiers = "w960dp-h480dp-land-hdpi")
    fun homeAssistantScreenRotationEntityIsDisabledByDefaultAndAppliesLive() {
        ShadowBuild.setHardware("sun50iw10p1")
        val prefs = KioskPrefs(app)
        val runtime = KioskApp.runtime(dev.glassworks.s1.frame.AqaraS1Plus(), build = AppBuild("1.0.0", 10000, debug = false))
        val received = ArrayList<Intent>()
        runtime.commandSink = { received += it }
        val device = PanelDevice(app, runtime, runtime::devicePanes)
        try {
            device.initEntities(
                DeviceIdentity(
                    name = "test-000001", friendlyName = "Test", macAddress = "02:00:00:00:00:01",
                    esphomeVersion = PanelDevice.ESPHOME_VERSION, compilationTime = "test", manufacturer = "Test",
                    model = "Test", voiceFeatures = PanelDevice.VOICE_FEATURES,
                ),
            )
            val entity = device.entityList().single { it.objectId == "screen_rotation" } as SelectEntity
            assertEquals("Screen rotation", entity.name)
            assertEquals(EntityCategory.CONFIG, entity.category)
            assertTrue("disabled by default in Home Assistant", entity.disabledByDefault)
            assertFalse(entity.authOnly)
            assertEquals(ScreenRotation.labels(autoRotate = false), ProtoMessage(entity.info().toByteArray()).strings(6))
            assertEquals("Default", ProtoMessage(entity.state().toByteArray()).string(2))

            entity.command(ProtoMessage(ProtoWriter().fixed32(1, entity.key, true).string(2, "Portrait").toByteArray()))
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals(ScreenRotation.PORTRAIT, prefs.screenRotation)
            assertEquals("Portrait", ProtoMessage(entity.state().toByteArray()).string(2))
            assertEquals(1, received.size)
            assertEquals("portrait", received.single().getStringExtra("screen_rotation"))

            // Auto and unknown options from HA are ignored safely on a frame without an accelerometer.
            entity.command(ProtoMessage(ProtoWriter().fixed32(1, entity.key, true).string(2, "Auto").toByteArray()))
            entity.command(ProtoMessage(ProtoWriter().fixed32(1, entity.key, true).string(2, "Diagonal").toByteArray()))
            assertEquals(ScreenRotation.PORTRAIT, prefs.screenRotation)
        } finally {
            device.stop()
        }
    }

    @Test @Config(qualifiers = "w800dp-h1280dp-port-xhdpi")
    fun homeAssistantScreenRotationIncludesAutoWithAFunctioningAccelerometer() {
        val accel = org.robolectric.shadows.ShadowSensor.newInstance(android.hardware.Sensor.TYPE_ACCELEROMETER)
        shadowOf(accel).setMaximumRange(19.6f)
        shadowOf(app.getSystemService(android.hardware.SensorManager::class.java)).addSensor(accel)
        val prefs = KioskPrefs(app)
        val runtime = KioskApp.runtime(dev.glassworks.frame.GenericAndroid(app), build = AppBuild("1.0.0", 10000, debug = false))
        val received = ArrayList<Intent>()
        runtime.commandSink = { received += it }
        val device = PanelDevice(app, runtime, runtime::devicePanes)
        try {
            device.initEntities(
                DeviceIdentity(
                    name = "test-000001", friendlyName = "Test", macAddress = "02:00:00:00:00:01",
                    esphomeVersion = PanelDevice.ESPHOME_VERSION, compilationTime = "test", manufacturer = "Test",
                    model = "Test", voiceFeatures = PanelDevice.VOICE_FEATURES,
                ),
            )
            val entity = device.entityList().single { it.objectId == "screen_rotation" } as SelectEntity
            assertEquals(ScreenRotation.labels(autoRotate = true), ProtoMessage(entity.info().toByteArray()).strings(6))

            entity.command(ProtoMessage(ProtoWriter().fixed32(1, entity.key, true).string(2, "Auto").toByteArray()))
            shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals(ScreenRotation.AUTO, prefs.screenRotation)
            assertEquals("Auto", ProtoMessage(entity.state().toByteArray()).string(2))
            assertEquals("auto", received.single().getStringExtra("screen_rotation"))
        } finally {
            device.stop()
        }
    }
}
