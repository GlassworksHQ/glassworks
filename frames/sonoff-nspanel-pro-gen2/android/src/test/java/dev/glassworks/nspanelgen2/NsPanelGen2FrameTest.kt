/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.nspanelgen2

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import dev.glassworks.GlassworksRuntime
import dev.glassworks.KioskPrefs
import dev.glassworks.frame.AgentCapability
import dev.glassworks.frame.GenericAndroid
import dev.glassworks.frame.NoAgent
import dev.glassworks.frame.Orientation
import dev.glassworks.manage.AdbComputers
import dev.glassworks.manage.AdbKey
import dev.glassworks.manage.AgentAdbComputers
import dev.glassworks.manage.NetworkAdb
import dev.glassworks.nspanelgen2.frame.NsPanelGen2Agent
import dev.glassworks.nspanelgen2.frame.NsPanelGen2Frame
import dev.glassworks.panel.panelEngine
import dev.glassworks.platform.AppBuild
import dev.glassworks.radio.RadioMode
import dev.glassworks.testing.RepoFiles
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.Base64
import kotlin.concurrent.thread
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class)
class NsPanelGen2FrameTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val json by lazy { JSONObject(RepoFiles.file("frames/sonoff-nspanel-pro-gen2/design/frame.json").readText()) }

    @Test fun matchesOnlyGen2DeviceAndProductPrefix() {
        assertTrue(NsPanelGen2App.frame(app, "PX30_Android11", "ns_relay_4.7.0") is NsPanelGen2Frame)
        assertTrue(NsPanelGen2App.frame(app, "PX30_Android11", "ns_relay_5.0.0") is NsPanelGen2Frame)
        for (version in listOf("", "NSPanel120P_3.7.0", "NSPanelP_4.7.0", "other_4.7.0")) {
            val frame = NsPanelGen2App.frame(app, "PX30_Android11", version)
            assertTrue("expected GenericAndroid for $version", frame is GenericAndroid)
            assertSame(NoAgent, frame.agent)
        }
        assertTrue(NsPanelGen2App.frame(app, "px30_evb", "ns_relay_4.7.0") is GenericAndroid)
        assertTrue(NsPanelGen2App.frame(app, "Cally", "ns_relay_4.7.0") is GenericAndroid)
    }

    @Test fun frameMatchesFrameJsonAndExposesExpectedPanes() {
        val frame = NsPanelGen2App.frame(app, "PX30_Android11", "ns_relay_4.7.0")
        assertTrue(frame is NsPanelGen2Frame)
        assertEquals(json.getString("id"), frame.board)
        assertEquals(json.getString("name"), frame.displayName)
        assertEquals("SONOFF", frame.hardware.manufacturer)
        assertEquals("NSPanel Pro (Gen 2)", frame.hardware.model)
        val provides = json.getJSONArray("provides")
        assertEquals((0 until provides.length()).map(provides::getString).toSet(), frame.provides.map { it.id }.toSet())
        val agentCaps = json.getJSONObject("agent").getJSONArray("capabilities")
        assertEquals((0 until agentCaps.length()).map(agentCaps::getString).toSet(), frame.agent.declared.map { it.id }.toSet())
        assertEquals(Orientation.PORTRAIT_FIXED, frame.orientation)
        assertFalse(frame.mayAutoRotate)
        assertFalse(frame.mayHaveBattery)
        assertEquals("soc-thermal", frame.cpuThermalZone)
        assertNull(frame.agent.version())
        assertNotNull(frame.agent.radio)
        assertFalse(frame.agent.offers(AgentCapability.RADIO_MODE))
        // CONTRACT = 2 offers Off + Zigbee TCP; CONTRACT >= 3 unlocks all 5 single-protocol Zigbee & Thread roles.
        assertEquals(setOf(RadioMode.OFF, RadioMode.ZIGBEE_TCP), NsPanelGen2Frame.radioModes(2))
        assertEquals(setOf(RadioMode.OFF, RadioMode.ZIGBEE_TCP), NsPanelGen2Frame.radioModes(null))
        assertEquals(RadioMode.entries.toSet(), NsPanelGen2Frame.radioModes(3))
        // No loader stamp off a panel: frameRelease asks for a Kiln install first.
        assertEquals(NsPanelGen2Frame.ID, frame.frameRelease?.id)
        assertNull(frame.frameRelease?.stamp)
        assertEquals(NsPanelGen2Frame.NEEDS_KILN, frame.frameRelease?.install)

        val build = AppBuild("0.1.0", 1, debug = true)
        val runtime = GlassworksRuntime(frame, build, panelEngine(build), NsPanelGen2Parts(), releases = NsPanelGen2App.RELEASES)
        assertEquals(
            listOf("assist", "sendspin", "notifications", "video", "bluetooth-proxy", "radio", "relay", "diagnostics"),
            runtime.paneDefinitions(app).map { it.id },
        )
    }

    @Test fun usesDefaultWebEngineInsteadOfForcingVitro() {
        // 2 GB RAM panel: default engine is Web (GeckoView), not forced Vitro.
        assertFalse(KioskPrefs(app).vitroEnabled)
    }

    @Test fun bootReceiverLeavesStockHomeAlone() {
        val pm = app.packageManager
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val stock = ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = "com.eWeLinkControlPanel"
                name = "com.eWeLinkControlPanel.MainActivity"
                applicationInfo = ApplicationInfo()
            }
            isDefault = true
        }
        Shadows.shadowOf(pm).setResolveInfosForIntent(home, listOf(stock))
        assertEquals(stock.activityInfo.name, pm.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.name)
        NsPanelGen2BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertNull(Shadows.shadowOf(app).nextStartedActivity)
        assertNull(Shadows.shadowOf(app).nextStartedService)
    }

    @Test fun launcherAndAdminMatchFrameJsonAndReleasesRejectOtherFrames() {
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
        assertEquals("1.2.3", NsPanelGen2App.RELEASES.tagVersion("sonoff-nspanel-pro-gen2-v1.2.3")?.toString())
        assertNull(NsPanelGen2App.RELEASES.tagVersion("sonoff-nspanel-pro-120-v1.0.0"))
        assertNull(NsPanelGen2App.RELEASES.tagVersion("shelly-wall-display-x1i-v1.0.0"))
        assertNull(NsPanelGen2App.RELEASES.tagVersion("v1.0.0"))
    }

    @Test fun manageWiresRootDiagnosticsLogSourcesAndAdb() {
        val pub = Files.createTempDirectory("gen2-manage-pub").toFile()
        val manageDir = Files.createTempDirectory("gen2-manage-dir").toFile()
        val props = mutableMapOf(
            "ro.glassworks.frame.id" to NsPanelGen2Frame.ID,
            "ro.glassworks.frame.version" to "0.1.0",
            NsPanelGen2Agent.VERSION to "2",
            NsPanelGen2Agent.AGENT_SOURCE to "boot",
            NsPanelGen2Agent.ADB_STATUS to "ok",
            NsPanelGen2Agent.ADB_AUTH to "on",
            NsPanelGen2Agent.ADB_NETWORK to "off",
            "ro.adb.secure" to "1",
            "service.adb.tcp.port" to "-1",
            NsPanelGen2Agent.PORTAL_STATUS to "off",
            NsPanelGen2Agent.HOTSPOT_NAME_STATUS to "glassworks",
            NsPanelGen2Agent.STATUS to "ok Etc/UTC",
            NsPanelGen2Agent.UPDATE_VERSION to "1",
            NsPanelGen2Agent.BUNDLE_STATE_PROP to "ok 0.1.0",
            NsPanelGen2Agent.COMPILE_STATUS to "ok: speed-profile",
            NsPanelGen2Agent.RADIO_MODE_PROP to "off",
            NsPanelGen2Agent.RADIO_STATUS to "ok off",
        )
        val own = NsPanelGen2Parts.manage(prop = { props[it].orEmpty() }, pubDir = pub)

        val diag = buildString { own.diagnostics(this) }
        assertTrue(diag.contains("Root side:"))
        for ((k, v) in props) assertTrue("missing $k = $v in:\n$diag", diag.contains("  $k = $v"))

        assertEquals("Radio", own.logSource("Glassworks.Radio"))
        assertEquals("Relay", own.logSource("Glassworks.Relay"))
        assertEquals("Time zone", own.logSource("Glassworks.TimeZone"))
        assertNull(own.logSource("Glassworks.Other"))

        val usb = own.usb!!.invoke(app, manageDir) {} as AgentAdbComputers
        val installer = fakeAdbKey(1, "kiln@test")
        File(pub, "adb-keys").writeText("installer ${installer.fingerprint} ${installer.base64} ${installer.name}\n")
        File(pub, "adb-net").writeText("off 0 none 0 0\n")
        assertEquals(listOf(installer.fingerprint), usb.list().map { it.key.fingerprint })
        assertEquals(NetworkAdb.State.Off, usb.networkAdb.state())

        val requestFile = File(app.filesDir, AgentAdbComputers.REQUEST)
        val seenRequests = mutableListOf<String>()
        val t = thread(isDaemon = true) {
            val deadline = System.currentTimeMillis() + 5_000
            while (!requestFile.isFile && System.currentTimeMillis() < deadline) Thread.sleep(10)
            val line = requestFile.readText().trim()
            requestFile.delete()
            seenRequests += line
            File(pub, "adb-result").writeText("${line.substringBefore(' ')} ok removed\n")
        }
        assertEquals(AdbComputers.Removed.DONE, usb.remove(installer.fingerprint, who = "Admin"))
        t.join(5_000)
        assertTrue(seenRequests.single().endsWith(" remove ${installer.fingerprint}"))
    }

    @Test fun proximityPresenceTreatsZeroAsFarAndOneAsNear() {
        val sm = app.getSystemService(android.content.Context.SENSOR_SERVICE) as android.hardware.SensorManager
        val sensor = org.robolectric.shadows.ShadowSensor.newInstance(android.hardware.Sensor.TYPE_PROXIMITY).also {
            Shadows.shadowOf(it).setMaximumRange(9f)
            Shadows.shadowOf(sm).addSensor(it)
        }
        val frame = NsPanelGen2Frame(app, bootScaleFloor = 1.1f)
        val seen = mutableListOf<Pair<Boolean, Float>>()
        frame.presence.start(app) { near, raw -> seen += near to raw }
        fun send(v: Float) = Shadows.shadowOf(sm).sendSensorEventToListeners(
            org.robolectric.shadows.SensorEventBuilder.newBuilder().setSensor(sensor).setValues(floatArrayOf(v)).setTimestamp(1).build(),
        )
        send(0f)
        send(1f)
        send(0f)
        assertEquals(listOf(false to 0f, true to 1f, false to 0f), seen)
        frame.presence.stop(app)
    }

    private fun fakeAdbKey(seed: Int, name: String): AdbKey {
        val b = Random(seed).nextBytes(524)
        b[0] = 64; b[1] = 0; b[2] = 0; b[3] = 0
        return AdbKey.parse("${Base64.getEncoder().encodeToString(b)} $name")!!
    }
}
