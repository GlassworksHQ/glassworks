/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.generic

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.generic_android.BuildConfig
import dev.glassworks.platform.AppBuild
import dev.glassworks.screen.AmbientLight
import dev.glassworks.screen.ProximityPresence
import java.net.InetAddress
import java.util.concurrent.Executors
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBuild
import dev.glassworks.GlassworksRuntime
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.HaTokenClient
import dev.glassworks.auth.HttpPoster
import dev.glassworks.auth.SignInServer
import dev.glassworks.device.MdnsAdvertiser
import dev.glassworks.device.PanelDevice
import dev.glassworks.manage.AppManage

/** GlassHouse: the generic Android app on the core, with Vitro and the Gecko engine behind it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GenericAppTest {
    private val app = RuntimeEnvironment.getApplication()
    private val build = AppBuild("1.0.0", 10000, debug = false, product = GenericApp.PRODUCT)
    private val devices = ArrayList<PanelDevice>()
    private val exec = Executors.newSingleThreadScheduledExecutor()

    private fun features(vararg on: String) {
        val pm = shadowOf(app.packageManager)
        for (f in listOf(PackageManager.FEATURE_MICROPHONE, PackageManager.FEATURE_AUDIO_OUTPUT, PackageManager.FEATURE_BLUETOOTH_LE, PackageManager.FEATURE_CAMERA_ANY)) {
            pm.setSystemFeature(f, f in on)
        }
    }

    @Before fun aPixelTablet() {
        ShadowBuild.setManufacturer("Google")
        ShadowBuild.setModel("Pixel Tablet")
        ShadowBuild.setHardware("tangorpro")
        features(PackageManager.FEATURE_MICROPHONE, PackageManager.FEATURE_AUDIO_OUTPUT, PackageManager.FEATURE_BLUETOOTH_LE, PackageManager.FEATURE_CAMERA_ANY)
        KioskPrefs(app).deviceMac = "02:00:00:A1:B2:C3"
    }

    @After fun tearDown() {
        devices.forEach { runCatching { it.stop() } }
        exec.shutdownNow()
    }

    private fun runtime() = GenericApp.runtime(GenericApp.frame(app), build)

    private fun run(runtime: GlassworksRuntime): Pair<DeviceIdentity, PanelDevice> {
        val announced = ArrayList<DeviceIdentity>()
        val mdns = object : MdnsAdvertiser {
            override fun start(identity: DeviceIdentity, port: Int, encrypted: Boolean, provisionable: Boolean) { announced += identity }
            override fun stop() {}
        }
        val device = PanelDevice(app, runtime, runtime::devicePanes, onApiHello = { _, _ -> }, exec = exec, mdns = mdns, apiPort = 0,
            apiBindAddress = InetAddress.getLoopbackAddress())
        devices += device
        device.startInternal()
        return announced.single() to device
    }

    private fun manage(runtime: GlassworksRuntime): AppManage {
        val tokens = HaTokenClient(object : HttpPoster {
            override fun postForm(url: String, body: String) = 0 to ""
            override fun get(url: String, maxBytes: Int) = 0 to ""
        })
        return AppManage(app, runtime, SignInServer(0, { null }, tokens, { _, _ -> }), tokens, KioskPrefs(app))
    }

    @Test fun itHasItsOwnApplicationId() {
        assertTrue(BuildConfig.APPLICATION_ID, BuildConfig.APPLICATION_ID.startsWith("com.tpn.glasshouse"))
    }

    @Test fun theManifestRunsTheCoresShellAndCanBeTheHomeApp() {
        val pm = app.packageManager
        for (category in listOf(Intent.CATEGORY_HOME, Intent.CATEGORY_LAUNCHER)) {
            val found = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(category).setPackage(app.packageName), 0)
            assertEquals(category, listOf(GenericParts.LAUNCHER), found.map { it.activityInfo.name })
        }
        val info = pm.getPackageInfo(app.packageName, PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or PackageManager.GET_ACTIVITIES)
        assertTrue(info.services.orEmpty().any { it.name == "dev.glassworks.KioskService" })
        assertTrue(info.receivers.orEmpty().map { it.name }.contains("dev.glassworks.BootReceiver"))
        val main = info.activities.orEmpty().single { it.name == "dev.glassworks.MainActivity" }
        assertEquals("other apps can't start it with settings in its extras", "android.permission.WRITE_SECURE_SETTINGS", main.permission)
    }

    @Test fun onlyAdbAndTheAppItselfChangeSettingsWithExtras() {
        val parts = GenericParts()
        fun start(cls: String) = Intent().setClassName(app.packageName, cls).putExtra("url", "http://192.0.2.66/").putExtra("api_encryption", false)
        val viaLauncher = start(GenericParts.LAUNCHER)
        assertTrue("dropped", dev.glassworks.MainActivity.screenExtras(viaLauncher, parts::trustsExtras))
        assertNull(viaLauncher.extras)
        val direct = start("dev.glassworks.MainActivity")
        assertFalse("kept", dev.glassworks.MainActivity.screenExtras(direct, parts::trustsExtras))
        assertEquals("http://192.0.2.66/", direct.getStringExtra("url"))
    }

    @Test fun theEngineStartsWithTheDashboard() {
        val prefs = KioskPrefs(app)
        prefs.url = "http://192.0.2.10:8123/lovelace/0"
        assertEquals("http://192.0.2.10:8123/lovelace/0", GenericApp.engineSettings(app, build).dashboard)
        prefs.url = ""
        assertNull("none set up yet", GenericApp.engineSettings(app, build).dashboard)
    }

    @Test fun aNewAndroidIsNotAskedForTheLogs() {
        val requested = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty().toList()
        assertFalse("android.permission.READ_LOGS" in requested)
        assertFalse("android.permission.MANAGE_USB" in requested)
    }

    @Test fun theFrameReadsAndroidsStandardSensors() {
        val frame = GenericApp.frame(app)
        assertEquals("generic-android", frame.board)
        assertTrue(frame.presence is ProximityPresence)
        assertTrue(frame.light is AmbientLight)
        assertNotNull(runtime().screen)
    }

    @Test fun aPixelTabletHasTheDockedSensor() {
        val (_, device) = run(runtime())
        val docked = device.entityList().single { it.objectId == "docked" }
        assertEquals("Docked", docked.name)
        assertFalse("on by default", docked.disabledByDefault)
    }

    @Test fun anOrdinaryTabletHasNoDockedSensor() {
        ShadowBuild.setModel("Lenovo TB-X606F")
        val (_, device) = run(runtime())
        assertTrue(device.entityList().none { it.objectId == "docked" })
    }

    @Test fun theManagePageNamesTheApp() {
        val diagnostics = manage(runtime()).diagnostics()
        assertTrue(diagnostics, diagnostics.lineSequence().first().startsWith("Version: "))
        assertFalse("no root side here", "Root side" in diagnostics)
    }
}