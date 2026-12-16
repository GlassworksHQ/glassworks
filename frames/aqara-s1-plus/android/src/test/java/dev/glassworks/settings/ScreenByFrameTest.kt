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
    private fun List<SettingsItem>.wake() = filterIsInstance<SettingsItem.Switch>().single { it.title == CoreSettings.WAKE_TITLE }

    @Test fun theS1HasItsSensorsAndTouch() {
        // No VI5300 listed, as while the sensor HAL starts late after boot or a restart: the frame declares its radar.
        assertEquals(ScreenHardware(Presence.Sensor(ranged = true), light = true, touch = true, autoRotate = false), hardware(AqaraS1Plus()))
        val (rows, html) = screen(AqaraS1Plus())
        assertEquals(
            listOf(CoreSettings.WAKE_TITLE, "Presence range", "Turn off when idle", CoreSettings.SCREEN_OFF_TITLE, CoreSettings.AUTO_BRIGHTNESS_TITLE, CoreSettings.ROTATION_TITLE),
            rows.titles(),
        )
        assertEquals("Uses the presence sensor", rows.wake().detail)
        for (s in listOf("Uses the presence sensor", "Sensor's current setting", "Follows the room's light")) assertTrue(s, s in html)
        val (deviceRows, deviceHtml) = page(AqaraS1Plus(), "device")
        assertTrue(AqaraS1Plus.SETTINGS_TITLE in deviceRows.titles())
        assertTrue(AqaraS1Plus.SETTINGS_TITLE in deviceHtml)

        // Turning Auto brightness off reveals the manual Brightness slider on both panel and Manage.
        prefs.autoBrightness = false
        val (manualRows, manualHtml) = screen(AqaraS1Plus())
        assertEquals(
            listOf(CoreSettings.WAKE_TITLE, "Presence range", "Turn off when idle", CoreSettings.SCREEN_OFF_TITLE, CoreSettings.AUTO_BRIGHTNESS_TITLE, CoreSettings.BRIGHTNESS_TITLE, CoreSettings.ROTATION_TITLE),
            manualRows.titles(),
        )
        assertTrue(CoreSettings.BRIGHTNESS_TITLE in manualHtml)
    }

    @Test fun aTabletWithNothingShowsNoPresenceLightOrRange() {
        val (rows, html) = screen(generic())
        assertEquals(ScreenHardware(Presence.None, light = false, touch = true, autoRotate = false), hardware(generic()))
        assertEquals(listOf("Turn off when idle", CoreSettings.SCREEN_OFF_TITLE, CoreSettings.BRIGHTNESS_TITLE, CoreSettings.ROTATION_TITLE), rows.titles())
        for (s in listOf("someone's near", "Presence range", "presence sensor", CoreSettings.AUTO_BRIGHTNESS_TITLE, "room's light")) assertFalse(s, s in html)
        val (deviceRows, deviceHtml) = page(generic(), "device")
        assertTrue(SettingsMenu.ANDROID_TITLE in deviceRows.titles())
        assertTrue(SettingsMenu.ANDROID_TITLE in deviceHtml)
    }

    @Test fun aProximitySensorWakesButHasNoRange() {
        sensor(Sensor.TYPE_PROXIMITY, "Proximity")
        sensor(Sensor.TYPE_LIGHT, "Ambient Light")
        assertEquals(ScreenHardware(Presence.Sensor(ranged = false), light = true, touch = true, autoRotate = false), hardware(generic()))
        val (rows, html) = screen(generic())
        assertEquals(listOf(CoreSettings.WAKE_TITLE, "Turn off when idle", CoreSettings.SCREEN_OFF_TITLE, CoreSettings.AUTO_BRIGHTNESS_TITLE, CoreSettings.ROTATION_TITLE), rows.titles())
        assertEquals("Uses the proximity sensor", rows.wake().detail)
        assertTrue("Uses the proximity sensor" in html)
        assertFalse("Presence range" in html)
    }

    @Test fun aPhonesProximitySensorKeepsTheCameraPaneBesideIt() {
        // #1922: a phone's proximity sensor sees a hand, so the Camera pane watches for people beside it.
        camera()
        sensor(Sensor.TYPE_PROXIMITY, "Proximity")
        val off = Presence.Pane("camera", "Camera", on = false)
        assertEquals(Presence.Sensor(ranged = false, pane = off), hardware(generic()).presence)
        assertEquals("Uses the proximity sensor", screen(generic()).first.wake().detail)
        definitions(generic()).single { it.id == "camera" }.switch!!.on = true
        assertEquals(Presence.Sensor(ranged = false, pane = off.copy(on = true)), hardware(generic()).presence)
        val (rows, html) = screen(generic())
        assertEquals("Uses the Camera pane and the proximity sensor", rows.wake().detail)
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
        val link = rows.first() as SettingsItem.Link
        assertEquals(CoreSettings.WAKE_TITLE, link.title)
        assertEquals("Turn on the Camera pane to use it", link.detail)
        assertEquals("opens the camera's page", "camera", link.section)
        assertTrue("on the Manage page, a link to it", """href="/camera"""" in html && "Turn on the Camera pane to use it" in html)
        assertFalse("Presence range" in html)
    }

    @Test fun aCameraWithItsPaneOnWakesTheScreen() {
        camera()
        definitions(generic()).single { it.id == "camera" }.switch!!.on = true
        assertEquals(Presence.Pane("camera", "Camera", on = true), hardware(generic()).presence)
        val (rows, html) = screen(generic())
        assertEquals("Uses the Camera pane", rows.wake().detail)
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
        assertEquals("presence from its camera, as on a tablet", "camera", (rows.first() as SettingsItem.Link).section)
    }

    @Test fun withoutPresenceTurnOffWhenIdleIsTheScreensOnlyOnOff() {
        // Home Assistant's Screen mode "always" keeps the screen on: the row says Never, and a choice puts the mode back.
        prefs.screenMode = "always"; prefs.idleOffSec = 300
        val idle = screen(generic()).first.filterIsInstance<SettingsItem.Duration>().first { it.title == "Turn off when idle" }
        assertEquals("Never", idle.shown(idle.value()))
        idle.save(0) {}
        assertEquals("Never leaves it always on, also at night (CodeRabbit on #475)", "always", prefs.screenMode)
        idle.save(120) {}
        assertEquals("presence", prefs.screenMode)
        assertEquals(120, prefs.idleOffSec)
        assertEquals("After 2 minutes", idle.shown(idle.value()))
    }

    @Test fun withPresenceTooAPickedTimeTurnsTheScreenOffWhenIdle() {
        // #522: "always" is the default, so a time picked on the S1 must put the mode back, or it would do nothing.
        sensor(Sensor.TYPE_PROXIMITY, "vi5300 Proximity Sensor")
        prefs.screenMode = "always"; prefs.idleOffSec = 300
        val rows = screen(AqaraS1Plus()).first
        val idle = rows.filterIsInstance<SettingsItem.Duration>().first { it.title == "Turn off when idle" }
        assertEquals("the screen stays on: the row says so", "Never", idle.shown(idle.value()))
        idle.save(120) {}
        assertEquals("presence", prefs.screenMode)
        assertEquals("After 2 minutes", idle.shown(idle.value()))
        assertTrue("so the wake switch reads on", rows.wake().value())
        idle.save(0) {}
        assertEquals("presence", prefs.screenMode)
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
        assertEquals(listOf("Turn off when idle", CoreSettings.SCREEN_OFF_TITLE, CoreSettings.LOCK_TITLE, CoreSettings.BRIGHTNESS_TITLE, CoreSettings.ROTATION_TITLE), rows.titles())
        val note = rows.filterIsInstance<SettingsItem.Info>().single()
        assertTrue("amber, as the Device page's Silent updates", note.fixable())
        assertEquals("a fresh panel stays on (#522): only the lock is left to fix", CoreSettings.LOCK_ALWAYS_ON, note.detail())
        assertTrue(html, """<span class="fix">${CoreSettings.LOCK_ALWAYS_ON}</span>""" in html)

        rows.filterIsInstance<SettingsItem.Duration>().single().save(120) {}
        assertEquals("a screen that turns off by itself: both ways out", CoreSettings.LOCK_TURNS_OFF, note.detail())
        assertTrue("""<span class="fix">${CoreSettings.LOCK_TURNS_OFF}</span>""" in screen(generic()).second)
    }

    @Test fun aScreenLockShowsBesideAPresenceSensorToo() {
        lock(true)
        sensor(Sensor.TYPE_PROXIMITY, "vi5300 Proximity Sensor")
        prefs.screenMode = "presence"; prefs.idleOffSec = 300
        val rows = screen(AqaraS1Plus()).first
        assertEquals(CoreSettings.LOCK_TURNS_OFF, rows.filterIsInstance<SettingsItem.Info>().single().detail())
    }

    private fun List<SettingsItem>.screenOff() =
        filterIsInstance<SettingsItem.Choice>().single { it.title == CoreSettings.SCREEN_OFF_TITLE }

    /**
     * A touch monitor that can't wake Android once its display is off (a NUC running LineageOS): Screen off picks a black
     * screen a tap wakes, on the panel and on the Manage page, as two cards. Android's display off stays the default.
     */
    @Test fun aTouchFrameOffersABlackScreenOnThePanelAndOnManage() {
        assertTrue(hardware(generic()).blackSleepChoice)
        val (rows, html) = screen(generic())
        val choice = rows.screenOff()
        assertEquals(CoreSettings.SCREEN_OFF_DISPLAY, choice.value())
        assertEquals(listOf(CoreSettings.SCREEN_OFF_DISPLAY, CoreSettings.SCREEN_OFF_BLACK), choice.options().map { it.first })
        assertTrue("cards on the Manage page", CoreSettings.SCREEN_OFF_BLACK_LINE in html && "Black screen" in html)

        var error: String? = "unset"
        choice.save(CoreSettings.SCREEN_OFF_BLACK) { error = it }
        assertEquals(null, error)
        assertTrue(prefs.blackSleep)
        assertEquals(CoreSettings.SCREEN_OFF_BLACK, choice.value())
        choice.save("off") { error = it }
        assertTrue("an unknown id changes nothing", error != null && prefs.blackSleep)
        choice.save(CoreSettings.SCREEN_OFF_DISPLAY) { error = it }
        assertFalse(prefs.blackSleep)
    }

    /** The Mirror always sleeps black, with no touch to end it: nothing to pick. */
    @Test fun theMirrorHasNoScreenOffChoice() {
        val mirror = TestFrames.mirror(app, ProximityPresence("test"), AmbientLight("test"))
        assertFalse(hardware(mirror).blackSleepChoice)
        val (rows, html) = screen(mirror)
        assertFalse(rows.titles().toString(), CoreSettings.SCREEN_OFF_TITLE in rows.titles())
        assertFalse(CoreSettings.SCREEN_OFF_BLACK_LINE in html)
    }

    /** A black screen never turns Android's display off, so the screen lock note stops saying it locks when idle. */
    @Test fun aBlackScreenChangesWhatTheScreenLockNoteSays() {
        lock(true)
        prefs.screenMode = "presence"; prefs.idleOffSec = 300
        val rows = screen(generic()).first
        val note = rows.filterIsInstance<SettingsItem.Info>().single()
        assertEquals(CoreSettings.LOCK_TURNS_OFF, note.detail())
        rows.screenOff().save(CoreSettings.SCREEN_OFF_BLACK) {}
        assertEquals(CoreSettings.LOCK_BLACK, note.detail())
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
}
