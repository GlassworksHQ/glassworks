package dev.glassworks.settings

import dev.glassworks.s1.frame.TestFrames
import android.app.Application
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.hardware.Sensor
import android.hardware.SensorManager
import dev.glassworks.frame.Frame
import dev.glassworks.frame.GenericAndroid
import dev.glassworks.manage.ManageFixture
import dev.glassworks.pane.PaneDefinition
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.copyKey
import dev.glassworks.platform.AppBuild
import dev.glassworks.screen.AmbientLight
import dev.glassworks.screen.ProximityPresence
import dev.glassworks.screen.ScreenHardware
import dev.glassworks.screen.ScreenHardware.Presence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild
import org.robolectric.shadows.ShadowSensor
import dev.glassworks.s1.KioskApp
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.HaTokenClient
import dev.glassworks.auth.HttpPoster
import dev.glassworks.auth.SignInServer
import dev.glassworks.s1.frame.AqaraS1Plus
import dev.glassworks.s1.manage.S1Manage

/**
 * The Screen page shows only what the frame can back (#471), on the panel's settings and on the Manage page,
 * which read one model ([S1Settings.model]) and one answer to "what does this device have" ([ScreenHardware.of]).
 * The frames: the S1, a generic tablet with and without a proximity sensor, a light sensor or a camera, and
 * the lululemon Mirror (no touch).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ScreenByFrameTest {
    private val app = RuntimeEnvironment.getApplication()
    private val prefs = KioskPrefs(app)

    private fun sensor(type: Int, name: String, maxRange: Float = 5f) {
        val s = ShadowSensor.newInstance(type)
        shadowOf(s).setName(name)
        shadowOf(s).setMaximumRange(maxRange)
        shadowOf(app.getSystemService(SensorManager::class.java)).addSensor(s)
    }

    /** The frame's settings app opens, as on a real device, so the Manage page shows its link. */
    private fun settingsApp(frame: Frame) {
        val info = ResolveInfo().apply { activityInfo = ActivityInfo().apply { packageName = "com.example.settings"; name = "Settings" } }
        frame.systemSettingsIntents().forEach { shadowOf(app.packageManager).addResolveInfoForIntent(it, info) }
    }

    private fun camera() = shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, true)

    private fun generic() = GenericAndroid(app, presence = ProximityPresence("test"), light = AmbientLight("test"))

    private fun definitions(frame: Frame): List<PaneDefinition> =
        KioskApp.runtime(frame, build = AppBuild("1.0.0", 10000, debug = false)).paneDefinitions(app)

    private fun hardware(frame: Frame) = ScreenHardware.of(frame, definitions(frame), app)

    /** The Screen page's rows on the panel, and the same page's HTML on the Manage page. */
    private fun screen(frame: Frame): Pair<List<SettingsItem>, String> = page(frame, "screen")

    /** A settings section's rows on the panel, and the same page's HTML on the Manage page. */
    private fun page(frame: Frame, id: String): Pair<List<SettingsItem>, String> {
        settingsApp(frame)
        val runtime = KioskApp.runtime(frame, build = AppBuild("1.0.0", 10000, debug = false))
        val model = S1Settings.model(runtime, prefs, runtime.paneDefinitions(app), deviceSettings = true, fullScreen = {}, context = app)
        val tokens = HaTokenClient(object : HttpPoster {
            override fun postForm(url: String, body: String) = 0 to ""
            override fun get(url: String, maxBytes: Int) = 0 to ""
        })
        val m = S1Manage(app, runtime, SignInServer(0, { null }, tokens, { _, _ -> }), tokens, prefs)
        val browser = ManageFixture().apply { statusFn = { m.status() } }.Browser().also { it.signInWithHa() }
        return model.sections.single { it.id == id }.items to String(browser.get("/$id").body)
    }

    private fun List<SettingsItem>.titles() = map(SettingsChange::titleOf)
    private fun List<SettingsItem>.wake() = filterIsInstance<SettingsItem.Info>().single { it.title() == CoreSettings.WAKE_TITLE }.detail()
    private fun List<SettingsItem>.sleep() = filterIsInstance<SettingsItem.Choice>().single { it.title == SLEEP }
    private fun List<SettingsItem>.dimTo() = filterIsInstance<SettingsItem.Slider>().single { it.title == "Dim to" }

    @Test fun theS1HasItsSensorsAndTouch() {
        // No VI5300 listed, as while the sensor HAL starts late after boot or a restart: the frame declares its radar.
        assertEquals(ScreenHardware(Presence.Sensor(ranged = true), light = true, touch = true, autoRotate = false), hardware(AqaraS1Plus()))
        val (rows, html) = screen(AqaraS1Plus())
        assertEquals(
            listOf(SLEEP, "Presence range", CoreSettings.AUTO_BRIGHTNESS_TITLE, CoreSettings.MAX_AUTO_TITLE, CoreSettings.ROTATION_TITLE, "Right now"),
            rows.titles(),
        )
        assertTrue("its readings, on the Manage page too", "Right now" in html && "Someone near: no" in html)
        assertTrue("Sensor's current setting" in html)
        val (deviceRows, deviceHtml) = page(AqaraS1Plus(), "device")
        assertTrue(AqaraS1Plus.SETTINGS_TITLE in deviceRows.titles())
        assertTrue(AqaraS1Plus.SETTINGS_TITLE in deviceHtml)

        // Turning Auto brightness off reveals the manual Brightness slider on both panel and Manage.
        prefs.autoBrightness = false
        val (manualRows, manualHtml) = screen(AqaraS1Plus())
        assertEquals(
            listOf(SLEEP, "Presence range", CoreSettings.AUTO_BRIGHTNESS_TITLE, CoreSettings.MAX_AUTO_TITLE, CoreSettings.BRIGHTNESS_TITLE, CoreSettings.ROTATION_TITLE, "Right now"),
            manualRows.titles(),
        )
        assertTrue(CoreSettings.BRIGHTNESS_TITLE in manualHtml)
    }

    @Test fun aTabletWithNothingShowsNoPresenceLightOrRange() {
        val (rows, html) = screen(generic())
        assertEquals(ScreenHardware(Presence.None, light = false, touch = true, autoRotate = false), hardware(generic()))
        assertEquals(listOf(SLEEP, CoreSettings.BRIGHTNESS_TITLE, CoreSettings.ROTATION_TITLE, "Right now"), rows.titles())
        for (s in listOf("someone's near", "Presence range", "presence sensor", CoreSettings.AUTO_BRIGHTNESS_TITLE, "room's light")) assertFalse(s, s in html)
        val (deviceRows, deviceHtml) = page(generic(), "device")
        assertTrue(SettingsMenu.ANDROID_TITLE in deviceRows.titles())
        assertTrue(SettingsMenu.ANDROID_TITLE in deviceHtml)
    }

    @Test fun aProximitySensorWakesButHasNoRange() {
        prefs.screenMode = "presence"
        sensor(Sensor.TYPE_PROXIMITY, "Proximity")
        sensor(Sensor.TYPE_LIGHT, "Ambient Light")
        assertEquals(ScreenHardware(Presence.Sensor(ranged = false), light = true, touch = true, autoRotate = false), hardware(generic()))
        val (rows, html) = screen(generic())
        assertEquals(listOf(SLEEP, "Idle timeout", CoreSettings.WAKE_TITLE, CoreSettings.RETURN_TO_DASHBOARD, CoreSettings.AUTO_BRIGHTNESS_TITLE, CoreSettings.MAX_AUTO_TITLE, CoreSettings.ROTATION_TITLE, "Right now"), rows.titles())
        assertEquals("Uses the proximity sensor", rows.wake())
        assertTrue("Uses the proximity sensor" in html)
        assertFalse("Presence range" in html)
    }

    @Test fun aPhonesProximitySensorKeepsTheCameraPaneBesideIt() {
        // #1922: a phone's proximity sensor sees a hand, so the Camera pane watches for people beside it.
        prefs.screenMode = "dim"
        camera()
        sensor(Sensor.TYPE_PROXIMITY, "Proximity")
        val off = Presence.Pane("camera", "Camera", on = false)
        assertEquals(Presence.Sensor(ranged = false, pane = off), hardware(generic()).presence)
        assertEquals("Uses the proximity sensor", screen(generic()).first.wake())
        definitions(generic()).single { it.id == "camera" }.switch!!.on = true
        assertEquals(Presence.Sensor(ranged = false, pane = off.copy(on = true)), hardware(generic()).presence)
        val (rows, html) = screen(generic())
        assertEquals("Uses the Camera pane and the proximity sensor", rows.wake())
        assertTrue("Uses the Camera pane and the proximity sensor" in html)
        assertTrue(rows.none { it is SettingsItem.Slider && it.title == "Presence range" })
    }

    @Test fun autoRotationOnlyShowsWithAFunctioningAccelerometerOnFramesThatAllowIt() {
        fun rotationOptions(frame: Frame) = screen(frame).first
            .filterIsInstance<SettingsItem.Choice>().single { it.title == CoreSettings.ROTATION_TITLE }
            .options().map { it.first }

        // No accelerometer -> no Auto.
        assertFalse(hardware(generic()).autoRotate)
        assertFalse("auto" in rotationOptions(generic()))

        // Stub accelerometer (maxRange 0) -> no Auto.
        sensor(Sensor.TYPE_ACCELEROMETER, "Stub Accel", maxRange = 0f)
        assertFalse(hardware(generic()).autoRotate)
        assertFalse("auto" in rotationOptions(generic()))

        // Real accelerometer -> Auto on generic tablets, still hidden on fixed wall frames (S1, Mirror).
        shadowOf(app.getSystemService(SensorManager::class.java)).apply {
            getSensorList(Sensor.TYPE_ALL).forEach { removeSensor(it) }
        }
        sensor(Sensor.TYPE_ACCELEROMETER, "Accelerometer", maxRange = 19.6f)
        assertTrue(hardware(generic()).autoRotate)
        assertTrue("auto" in rotationOptions(generic()))
        assertFalse("S1 never offers Auto", hardware(AqaraS1Plus()).autoRotate)
        assertFalse("auto" in rotationOptions(AqaraS1Plus()))
        val mirror = TestFrames.mirror(app, ProximityPresence("test"), AmbientLight("test"))
        assertFalse("Mirror never offers Auto", hardware(mirror).autoRotate)
        assertFalse("auto" in rotationOptions(mirror))
    }

    @Test fun aStubProximitySensorIsNoPresence() {
        // Listed with a range of 0 it can never read near: no wake row it can't back, and the camera can stand in.
        sensor(Sensor.TYPE_PROXIMITY, "Proximity", maxRange = 0f)
        assertEquals(Presence.None, hardware(generic()).presence)
        camera()
        assertEquals(Presence.Pane("camera", "Camera", on = false), hardware(generic()).presence)
    }

    @Test fun aCameraWithItsPaneOffSaysWhatTurnsPresenceOn() {
        camera()
        sensor(Sensor.TYPE_LIGHT, "Ambient Light") // the Pixel Tablet: a light sensor and a camera, no proximity sensor
        assertEquals(ScreenHardware(Presence.Pane("camera", "Camera", on = false), light = true, touch = true), hardware(generic()))
        val (rows, html) = screen(generic())
        val link = rows.filterIsInstance<SettingsItem.Link>().first()
        assertEquals(CoreSettings.WAKE_TITLE, link.title)
        assertEquals("Turn on the Camera pane to use it", link.detail)
        assertEquals("opens the camera's page", "camera", link.section)
        assertTrue("on the Manage page, a link to it", """href="/camera"""" in html && "Turn on the Camera pane to use it" in html)
        assertFalse("Presence range" in html)
    }

    @Test fun aCameraWithItsPaneOnWakesTheScreen() {
        prefs.screenMode = "presence"
        camera()
        definitions(generic()).single { it.id == "camera" }.switch!!.on = true
        assertEquals(Presence.Pane("camera", "Camera", on = true), hardware(generic()).presence)
        val (rows, html) = screen(generic())
        assertEquals("Uses the Camera pane", rows.wake())
        assertTrue("Uses the Camera pane" in html)
        assertTrue(rows.none { it is SettingsItem.Slider && it.title == "Presence range" })
    }

    @Test fun theMirrorHasNoLinkToAndroidsSettings() {
        camera()
        assertTrue("a tablet has it, on Device", SettingsMenu.ANDROID_TITLE in page(generic(), "device").second)
        val mirror = TestFrames.mirror(app, ProximityPresence("test"), AmbientLight("test"))
        assertFalse(hardware(mirror).touch)
        val (rows, html) = screen(mirror)
        val (deviceRows, deviceHtml) = page(mirror, "device")
        assertFalse(deviceRows.titles().toString(), SettingsMenu.ANDROID_TITLE in deviceRows.titles())
        assertFalse(SettingsMenu.ANDROID_TITLE in deviceHtml)
        assertFalse(SettingsMenu.ANDROID_TITLE in html)
        assertEquals("presence from its camera, as on a tablet", "camera", rows.filterIsInstance<SettingsItem.Link>().first().section)
    }

    @Test fun returnToDashboardIsOnByDefaultAndCanBeTurnedOffWithoutChangingTheTimeout() {
        prefs.screenMode = "presence"
        prefs.idleOffSec = 60
        val (rows, html) = screen(generic())
        val title = "Return to dashboard when idle"
        val detail = "Open the starting view only if an idle timeout is set"
        val toggle = rows.filterIsInstance<SettingsItem.Switch>().single { it.title == title }
        assertEquals(detail, toggle.detail)
        assertTrue(detail in html)
        assertTrue(title in html)
        assertTrue(toggle.value())
        toggle.save(false) {}
        assertFalse(screen(generic()).first.filterIsInstance<SettingsItem.Switch>().single { it.title == title }.value())
        assertEquals("presence", prefs.screenMode)
        assertEquals(60, prefs.idleOffSec)
    }

    /** #5399: what a panel had before Sleep mode is what it shows, and reading the page changes nothing. */
    @Test fun sleepModeShowsWhatAPanelAlreadyDid() {
        sensor(Sensor.TYPE_PROXIMITY, "vi5300 Proximity Sensor")
        for ((mode, idle, shown) in listOf(Triple("always", 120, "none"), Triple("always", 0, "none"), Triple("presence", 300, "off"), Triple("presence", 0, "none"))) {
            prefs.screenMode = mode; prefs.idleOffSec = idle
            val rows = screen(AqaraS1Plus()).first
            assertEquals("$mode, $idle", shown, rows.sleep().value())
            for (row in listOf("Idle timeout", CoreSettings.RETURN_TO_DASHBOARD)) assertEquals("$row only while it sleeps", shown == "off", row in rows.titles())
            assertFalse("Dim to" in rows.titles())
            assertEquals(mode to idle, prefs.screenMode to prefs.idleOffSec)
        }
    }

    @Test fun eachSleepModeSetsTheScreenModeHomeAssistantHas() {
        prefs.screenMode = "always"; prefs.idleOffSec = 0; prefs.wakeOnApproach = false
        fun sleep() = screen(AqaraS1Plus()).first.sleep()
        assertEquals(listOf("Screen off", "Dim", "Stay on"), sleep().options().map { it.second })
        sleep().save("dim") {}
        assertEquals("dim", prefs.screenMode)
        assertEquals("it had none: the panel's own", 120, prefs.idleOffSec)
        assertTrue(prefs.approachWakes)
        val rows = screen(AqaraS1Plus()).first
        assertEquals(listOf(SLEEP, "Idle timeout", "Dim to"), rows.titles().take(3))
        rows.filterIsInstance<SettingsItem.Duration>().first().save(60) {}
        assertEquals("dim" to 60, prefs.screenMode to prefs.idleOffSec)
        sleep().save("off") {}
        assertEquals("presence" to 60, prefs.screenMode to prefs.idleOffSec)
        sleep().save("none") {}
        assertEquals("always" to 60, prefs.screenMode to prefs.idleOffSec)
    }

    @Test fun dimGoesDownToBlackButNotOnTheMirrorWhoseOffIsThat() {
        prefs.screenMode = "dim"
        val s1 = screen(AqaraS1Plus()).first
        s1.dimTo().run {
            assertEquals(listOf(0f, 50f, 5f), listOf(min, max, step))
            assertEquals("not every backlight goes off at 0", "Black screen", shown(0f))
            assertEquals("5 %", shown(value()))
            save(0f) {}
        }
        val line = s1.sleep().cards!!
        assertEquals("The screen goes black when nobody's there", line("dim"))
        assertEquals("The screen turns off when nobody's there", line("off"))
        assertEquals("The screen stays on", line("none"))
        val (rows, html) = screen(TestFrames.mirror(app, ProximityPresence("test"), AmbientLight("test")))
        assertEquals("the same choices", s1.sleep().options(), rows.sleep().options())
        assertEquals(10f to 10f, rows.dimTo().min to rows.dimTo().value())
        assertEquals("The backlight turns off when nobody's there", rows.sleep().cards!!("off"))
        assertEquals("The dashboard stays visible, but dimmed, when nobody's there", rows.sleep().cards!!("dim"))
        assertTrue("The backlight turns off when nobody&#39;s there" in html || "The backlight turns off when nobody's there" in html)
    }

    /** The keys the Manage API, a backup and an older panel use reach Manage, though the page doesn't show them (what they do: SettingsLanguageTest). */
    @Test fun theOldKeysReachManage() {
        sensor(Sensor.TYPE_PROXIMITY, "vi5300 Proximity Sensor")
        val runtime = KioskApp.runtime(AqaraS1Plus(), build = AppBuild("1.0.0", 10000, debug = false))
        val tokens = HaTokenClient(object : HttpPoster {
            override fun postForm(url: String, body: String) = 0 to ""
            override fun get(url: String, maxBytes: Int) = 0 to ""
        })
        val status = S1Manage(app, runtime, SignInServer(0, { null }, tokens, { _, _ -> }), tokens, prefs).status()
        assertEquals("a screensaver's rows too, where one is installed (BackupTruthTest)", listOf("Turn off when idle", "Wake when someone's near", "Return to dashboard when idle", "dim_brightness"), status.apiRows.getValue("screen").map { it.copyKey })
    }

    private fun lock(secure: Boolean) = shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(secure)

    @Test fun noScreenLockNoNote() {
        lock(false)
        val (rows, html) = screen(generic())
        assertFalse(rows.titles().toString(), CoreSettings.LOCK_TITLE in rows.titles())
        assertFalse("screen lock" in html)
    }

    @Test fun aScreenLockIsAnAmberNoteOnThePanelAndOnManage() {
        lock(true)
        val (rows, html) = screen(generic())
        assertEquals(listOf(SLEEP, CoreSettings.LOCK_TITLE, CoreSettings.BRIGHTNESS_TITLE, CoreSettings.ROTATION_TITLE, "Right now"), rows.titles())
        val note = rows.filterIsInstance<SettingsItem.Info>().single { it.title() == CoreSettings.LOCK_TITLE }
        assertTrue("amber, as the Device page's Silent updates", note.fixable())
        assertEquals("a fresh panel stays on (#522): only the lock is left to fix", CoreSettings.LOCK_ALWAYS_ON, note.detail())
        assertTrue(html, """<span class="fix">${CoreSettings.LOCK_ALWAYS_ON}</span>""" in html)

        rows.sleep().save("dim") {}
        assertEquals("nor does a dimmed one", CoreSettings.LOCK_ALWAYS_ON, note.detail())
        rows.sleep().save("off") {}
        assertEquals("a screen that turns off by itself: both ways out", CoreSettings.LOCK_TURNS_OFF, note.detail())
        assertTrue("""<span class="fix">${CoreSettings.LOCK_TURNS_OFF}</span>""" in screen(generic()).second)
    }

    @Test fun aScreenLockShowsBesideAPresenceSensorToo() {
        lock(true)
        sensor(Sensor.TYPE_PROXIMITY, "vi5300 Proximity Sensor")
        prefs.screenMode = "presence"; prefs.idleOffSec = 300
        val rows = screen(AqaraS1Plus()).first
        assertEquals(CoreSettings.LOCK_TURNS_OFF, rows.filterIsInstance<SettingsItem.Info>().single { it.title() == CoreSettings.LOCK_TITLE }.detail())
    }

    private fun notifications(on: Boolean) = shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(on)

    /** #1930: on a Samsung, notifications off mean nothing can wake the screen: first on the page, amber, on both surfaces. */
    @Test fun aSamsungWithNotificationsOffSaysTheScreenCantWakeOnThePanelAndOnManage() {
        ShadowBuild.setManufacturer("samsung")
        notifications(false)
        val (rows, html) = screen(generic())
        assertEquals(CoreSettings.WAKE_BLOCKED_TITLE, rows.titles().first())
        val note = rows.filterIsInstance<SettingsItem.Info>().single { it.title() == CoreSettings.WAKE_BLOCKED_TITLE }
        assertTrue("amber: the person can fix it", note.fixable())
        assertEquals(CoreSettings.wakeBlockedDetail(AppBuild.PRODUCT), note.detail())
        assertTrue("Apps → ${AppBuild.PRODUCT} → Notifications" in note.detail())
        assertTrue(html, """<span class="fix">${note.detail()}</span>""" in html)
    }

    @Test fun aSamsungWithNotificationsOnHasNoNote() {
        ShadowBuild.setManufacturer("samsung")
        notifications(true)
        val (rows, html) = screen(generic())
        assertFalse(rows.titles().toString(), CoreSettings.WAKE_BLOCKED_TITLE in rows.titles())
        assertFalse(CoreSettings.WAKE_BLOCKED_TITLE in html)
    }

    /** Elsewhere notifications off hide the app's notification, but the screen still wakes: nothing to say. */
    @Test fun anotherMakersDeviceWithNotificationsOffHasNoNote() {
        ShadowBuild.setManufacturer("Google")
        notifications(false)
        assertFalse(CoreSettings.WAKE_BLOCKED_TITLE in screen(generic()).first.titles())
        assertFalse(CoreSettings.WAKE_BLOCKED_TITLE in screen(AqaraS1Plus()).first.titles())
    }

    /** ...but for where to allow it: whoever said no to Android's question after setup finds the way back here. */
    @Test fun anotherMakersDeviceSaysWhereToAllowThem() {
        ShadowBuild.setManufacturer("Google")
        notifications(false)
        val note = screen(generic()).first.filterIsInstance<SettingsItem.Info>().single { it.title() == "Notifications are off" }
        assertTrue(note.detail(), "Apps → ${AppBuild.PRODUCT} → Notifications" in note.detail())
        assertFalse("nothing is broken", note.fixable())
        notifications(true)
        assertFalse("Notifications are off" in screen(generic()).first.titles())
    }

    @Test @Config(sdk = [32]) fun beforeAndroid13NobodyWasAsked() {
        ShadowBuild.setManufacturer("Google")
        notifications(false)
        assertFalse("Notifications are off" in screen(generic()).first.titles())
    }

    private companion object {
        const val SLEEP = "Sleep mode"
    }
}
