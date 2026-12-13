package dev.glassworks.nspanel120

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import dev.glassworks.GlassworksRuntime
import dev.glassworks.frame.GenericAndroid
import dev.glassworks.frame.NoAgent
import dev.glassworks.frame.Orientation
import dev.glassworks.nspanel120.frame.NsPanelFrame
import dev.glassworks.panel.PanelParts
import dev.glassworks.panel.panelEngine
import dev.glassworks.platform.AppBuild
import dev.glassworks.testing.RepoFiles
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [27], application = Application::class)
class NsPanelAppTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val json by lazy { JSONObject(RepoFiles.file("frames/sonoff-nspanel-pro-120/design/frame.json").readText()) }

    @Test fun rockchipDeviceNameAloneDoesNotIdentifyThe120() {
        for (version in listOf("", "NSPanelP_3.7.0", "NSPanel120P_", "NSPanel120P_3.7.0-extra")) {
            val frame = NsPanelApp.frame(app, "px30_evb", version)
            assertTrue(frame is GenericAndroid)
            assertSame(NoAgent, frame.agent)
        }
        assertTrue(NsPanelApp.frame(app, "other", "NSPanel120P_3.7.0") is GenericAndroid)
    }

    @Test fun the120MatchesItsProfileWithoutAnAgent() {
        val frame = NsPanelApp.frame(app, "px30_evb", "NSPanel120P_3.7.0")
        assertTrue(frame is NsPanelFrame)
        assertEquals(json.getString("id"), frame.board)
        assertEquals(json.getString("name"), frame.displayName)
        val provides = json.getJSONArray("provides")
        assertEquals((0 until provides.length()).map(provides::getString).toSet(), frame.provides.map { it.id }.toSet())
        assertEquals(Orientation.PORTRAIT_FIXED, frame.orientation)
        assertFalse(frame.mayAutoRotate)
        assertFalse(frame.mayHaveBattery)
        assertEquals("soc-thermal", frame.cpuThermalZone)
        assertNull(frame.agent.version())
        assertNotNull(frame.agent.radio)
        assertFalse(frame.agent.offers(dev.glassworks.frame.AgentCapability.RADIO_MODE))
        // no loader stamp off a panel: the frame release asks for a Kiln install before any bundle
        assertEquals(NsPanelFrame.ID, frame.frameRelease?.id)
        assertNull(frame.frameRelease?.stamp)
        assertEquals(NsPanelFrame.NEEDS_KILN, frame.frameRelease?.install)
        val build = AppBuild("0.1.0", 1, debug = true)
        val runtime = GlassworksRuntime(frame, build, panelEngine(build), NsPanelParts(), releases = NsPanelApp.RELEASES)
        assertEquals(listOf("assist", "sendspin", "notifications", "video", "bluetooth-proxy", "radio", "diagnostics"),
            runtime.paneDefinitions(app).map { it.id })
    }

    @Test fun bootReceiverLeavesStockHomeAlone() {
        val pm = app.packageManager
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val stock = android.content.pm.ResolveInfo().apply {
            activityInfo = android.content.pm.ActivityInfo().apply {
                packageName = "com.eWeLinkControlPanel"
                name = "com.eWeLinkControlPanel.MainActivity"
                applicationInfo = android.content.pm.ApplicationInfo()
            }
            isDefault = true
        }
        org.robolectric.Shadows.shadowOf(pm).setResolveInfosForIntent(home, listOf(stock))
        assertEquals(stock.activityInfo.name, pm.resolveActivity(home, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.name)
        NsPanelBootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertNull(org.robolectric.Shadows.shadowOf(app).nextStartedActivity)
        assertNull(org.robolectric.Shadows.shadowOf(app).nextStartedService)
    }

    @Test fun launcherAndAdminMatchTheInstallerAndDirectSettingsAreProtected() {
        val info = json.getJSONObject("app")
        assertEquals(info.getString("id"), app.packageName)
        val pm = app.packageManager
        for (category in listOf(Intent.CATEGORY_HOME, Intent.CATEGORY_LAUNCHER)) {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(category).setPackage(app.packageName)
            val alias = pm.queryIntentActivities(intent, 0).single().activityInfo
            assertEquals(info.getString("home"), alias.name)
            assertEquals(info.getString("activity"), alias.targetActivity)
            assertNull(alias.permission)
        }
        val activity = pm.getActivityInfo(ComponentName(app.packageName, info.getString("activity")), 0)
        assertEquals("android.permission.WRITE_SECURE_SETTINGS", activity.permission)
        val admin = pm.getReceiverInfo(ComponentName(app.packageName, info.getString("admin")), 0)
        assertEquals("android.permission.BIND_DEVICE_ADMIN", admin.permission)
        assertNull(NsPanelApp.RELEASES.tagVersion("shelly-wall-display-xl-v1.0.0"))
        assertNull(NsPanelApp.RELEASES.tagVersion("v1.0.0"))
    }
}
